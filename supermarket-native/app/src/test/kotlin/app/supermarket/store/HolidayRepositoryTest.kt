package app.supermarket.store

import app.supermarket.AppConfig
import app.supermarket.common.BEIJING_ZONE
import app.supermarket.common.Market
import app.supermarket.common.MarketHolidays
import app.supermarket.common.TradingDay
import app.supermarket.feed.FakeClock
import app.supermarket.feed.FakeHttp
import app.supermarket.net.HttpRawResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.URI

/**
 * 节假日自动更新器（[HolidayRepository]）的行为契约。**全程假网络 + 内存存储**：
 * - 2028（内置表之外）→ 自动拉取并落盘；被覆盖后零请求；
 * - 缓存命中 → 离线冷启动零请求也能恢复 overlay；
 * - 12 月预取次年 → 跨年后第一次打开即使没网也有日历；
 * - 空表（未发布）/ 半截报文 / 畸形报文 → 拒收、不覆盖好数据、带 6h 冷却；
 * - 部分成功（SH 成 HK 败）→ 只重试缺的市场；
 * - 取消（CancellationException）→ 原样抛出、不记失败、不落盘；
 * - 写盘失败 / 缓存损坏 → 不崩，overlay 照常生效。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class HolidayRepositoryTest {

    @After
    fun tearDown() {
        MarketHolidays.resetOverlay()
    }

    // ── 夹具 ─────────────────────────────────────────────────

    private fun clockAt(y: Int, m: Int, d: Int, h: Int = 9, min: Int = 0): FakeClock =
        FakeClock(LocalDateTime(y, m, d, h, min).toInstant(BEIJING_ZONE).toEpochMilliseconds())

    /** 从 [month]/[day] 起取 [count] 个连续工作日键（升序）。 */
    private fun weekdays(year: Int, count: Int, month: Int = 1, day: Int = 1): List<Int> {
        val out = mutableListOf<Int>()
        var d = LocalDate(year, month, day)
        while (out.size < count) {
            if (!TradingDay.isWeekend(d)) out += MarketHolidays.keyOf(d)
            d = d.plus(1, DateTimeUnit.DAY)
        }
        return out
    }

    /** 合成一份「结构同 timor」的 A 股年度报文：从 1/1 起的前 [count] 个工作日休市。 */
    private fun timorPayload(year: Int, count: Int = 16): String {
        val entries = weekdays(year, count).joinToString(",") { key ->
            val date = MarketHolidays.dateOf(key).toString()
            val mmdd = date.substring(5)
            "\"$mmdd\":{\"holiday\":true,\"name\":\"测试休市\",\"date\":\"$date\",\"wage\":3}"
        }
        return """{"code":0,"holiday":{$entries}}"""
    }

    /** 结构同 Nager 的港股 2028 报文（14 个工作日，含農曆年初一 → 推 1/25 半日）。 */
    private fun nager2028Payload(): String = """
        [
          {"date":"2028-01-26","localName":"農曆年初一","name":"Lunar New Year","countryCode":"HK"},
          {"date":"2028-01-27","localName":"農曆年初二","name":"Second day of Lunar New Year","countryCode":"HK"},
          {"date":"2028-01-28","localName":"農曆年初三","name":"Third day of Lunar New Year","countryCode":"HK"},
          {"date":"2028-04-04","localName":"清明節","name":"Ching Ming Festival","countryCode":"HK"},
          {"date":"2028-04-14","localName":"耶穌受難節","name":"Good Friday","countryCode":"HK"},
          {"date":"2028-04-17","localName":"復活節星期一","name":"Easter Monday","countryCode":"HK"},
          {"date":"2028-05-01","localName":"勞動節","name":"Labour Day","countryCode":"HK"},
          {"date":"2028-05-02","localName":"佛誕","name":"Buddha's Birthday","countryCode":"HK"},
          {"date":"2028-05-29","localName":"端午節","name":"Dragon Boat Festival","countryCode":"HK"},
          {"date":"2028-10-02","localName":"中華人民共和國國慶日","name":"National Day","countryCode":"HK"},
          {"date":"2028-10-04","localName":"中秋節翌日","name":"Day following the Mid-Autumn Festival","countryCode":"HK"},
          {"date":"2028-10-26","localName":"重陽節","name":"Chung Yeung Festival","countryCode":"HK"},
          {"date":"2028-12-25","localName":"聖誕節","name":"Christmas Day","countryCode":"HK"},
          {"date":"2028-12-26","localName":"聖誕節翌日","name":"Boxing Day","countryCode":"HK"}
        ]
    """.trimIndent()

    private fun ok(body: String): HttpRawResponse = HttpRawResponse(200, body.toByteArray(Charsets.UTF_8))

    /** 按 host 分派的假节假日网络（只认 timor / nager，其它 host 直接炸）。 */
    private fun holidayHttp(
        timor: (Int) -> HttpRawResponse,
        nager: (Int) -> HttpRawResponse,
    ): FakeHttp = FakeHttp().apply {
        handler = { uri: URI ->
            when (uri.host) {
                "timor.tech" -> timor(uri.path.substringAfterLast('/').toInt())
                "date.nager.at" -> {
                    val seg = uri.path.trim('/').split('/')
                    nager(seg[seg.size - 2].toInt())
                }

                else -> throw AssertionError("unexpected host: ${uri.host}")
            }
        }
    }

    // ── 用例 ─────────────────────────────────────────────────

    @Test
    fun `2028 triggers fetch installs overlay and persists cache`() = runTest {
        val clock = clockAt(2028, 1, 5)
        val store = MemoryKeyValueStore()
        val http = holidayHttp(
            timor = { year -> assertEquals(2028, year); ok(timorPayload(2028)) },
            nager = { year -> assertEquals(2028, year); ok(nager2028Payload()) },
        )
        var callbacks = 0
        val repo = HolidayRepository(http, store, clock, onOverlayInstalled = { callbacks++ })
        assertEquals(HolidayUpdateStatus.Idle, repo.status.value)

        repo.ensureFresh()

        // 两个联网市场各一次请求，都是 https 直达 URL
        assertEquals(2, http.calls.size)
        assertEquals(setOf("timor.tech", "date.nager.at"), http.hosts().toSet())
        assertTrue(http.calls.all { it.scheme == "https" })
        assertEquals("https://timor.tech/api/holiday/year/2028", http.calls[0].toString())
        assertEquals("https://date.nager.at/api/v3/PublicHolidays/2028/HK", http.calls[1].toString())

        // overlay 生效：SH/SZ 共享、HK（含推导半日）、US（本地规则）
        assertTrue(MarketHolidays.coversYear(2028))
        assertTrue(MarketHolidays.isClosedOn(LocalDate(2028, 1, 3), Market.SH))
        assertTrue(MarketHolidays.isClosedOn(LocalDate(2028, 1, 3), Market.SZ))
        assertTrue(MarketHolidays.isClosedOn(LocalDate(2028, 1, 26), Market.HK))
        assertTrue(MarketHolidays.isHalfDayOn(LocalDate(2028, 1, 25), Market.HK))
        assertTrue(MarketHolidays.isClosedOn(LocalDate(2028, 1, 17), Market.US))
        assertTrue(MarketHolidays.isHalfDayOn(LocalDate(2028, 11, 24), Market.US))
        // NYSE 规则：2027-12-31（周五）照常开市，不能被误标成元旦补休
        assertFalse(MarketHolidays.isClosedOn(LocalDate(2027, 12, 31), Market.US))

        assertEquals(HolidayUpdateStatus.Updated(setOf(2028)), repo.status.value)
        assertEquals("overlay 变化必须通知引擎重算定时器一次", 1, callbacks)
        assertTrue("必须落盘缓存", store.writes >= 1)
        val saved = store.read(HolidayRepository.STORAGE_KEY)
        assertNotNull(saved)
        assertTrue(saved!!.contains("\"2028\""))
        val decoded = HolidayStateCodec.decode(saved)!!
        assertEquals(MarketHolidays.overlay, decoded.overlay)
        assertNull(decoded.lastFailureAt)

        // 已覆盖后再调：零请求、零写盘、不重复回调
        val writesBefore = store.writes
        repo.ensureFresh()
        assertEquals(2, http.calls.size)
        assertEquals(writesBefore, store.writes)
        assertEquals(1, callbacks)
        assertEquals(HolidayUpdateStatus.UpToDate, repo.status.value)
    }

    @Test
    fun `cache hit at cold start restores overlay with zero requests`() = runTest {
        val clock = clockAt(2028, 1, 5)
        val store = MemoryKeyValueStore()
        val seedHttp = holidayHttp(
            timor = { ok(timorPayload(2028)) },
            nager = { ok(nager2028Payload()) },
        )
        HolidayRepository(seedHttp, store, clock).ensureFresh()
        assertEquals(2, seedHttp.calls.size)
        val seededOverlay = MarketHolidays.overlay
        assertTrue(seededOverlay.coversYear(2028))
        MarketHolidays.resetOverlay()
        assertFalse(MarketHolidays.coversYear(2028))

        // 冷启动（新进程）：新仓库实例 + 同一份缓存；网络不可用
        val offlineHttp = FakeHttp().apply { handler = { error("离线冷启动不该发任何请求") } }
        var callbacks = 0
        val writesBefore = store.writes
        val repo = HolidayRepository(offlineHttp, store, clock, onOverlayInstalled = { callbacks++ })

        repo.ensureFresh()

        assertTrue("缓存命中必须零请求", offlineHttp.calls.isEmpty())
        assertEquals(HolidayUpdateStatus.UpToDate, repo.status.value)
        assertEquals("缓存装上 overlay 也要叫醒引擎", 1, callbacks)
        assertEquals(seededOverlay, MarketHolidays.overlay)
        assertTrue(MarketHolidays.coversYear(2028))
        assertTrue(MarketHolidays.isClosedOn(LocalDate(2028, 1, 3), Market.SH))
        assertTrue(MarketHolidays.isHalfDayOn(LocalDate(2028, 1, 25), Market.HK))
        assertEquals("缓存命中不该重写盘", writesBefore, store.writes)
    }

    @Test
    fun `december prefetches next year and new year opens offline`() = runTest {
        // 2027-12-15：内置表覆盖 2027；目标年 = 2027 + 2028 → 只拉 2028
        val decClock = clockAt(2027, 12, 15, 10, 0)
        val store = MemoryKeyValueStore()
        val http = holidayHttp(
            timor = { year -> ok(timorPayload(year)) },
            nager = { year -> assertEquals(2028, year); ok(nager2028Payload()) },
        )
        val repo = HolidayRepository(http, store, decClock)
        repo.ensureFresh()

        assertEquals(2, http.calls.size)
        assertTrue("内置的 2027 不该被联网重拉", http.calls.none { it.toString().contains("/2027") })
        assertEquals(HolidayUpdateStatus.Updated(setOf(2028)), repo.status.value)
        assertTrue(MarketHolidays.coversYear(2028))

        // 跨年：2028-01-05 新进程离线启动 → 零请求、2028 立即可用
        MarketHolidays.resetOverlay()
        val offline = FakeHttp().apply { handler = { error("跨年后不该再联网") } }
        val nextYearRepo = HolidayRepository(offline, store, clockAt(2028, 1, 5))
        nextYearRepo.ensureFresh()
        assertTrue(offline.calls.isEmpty())
        assertEquals(HolidayUpdateStatus.UpToDate, nextYearRepo.status.value)
        assertTrue(MarketHolidays.coversYear(2028))
        assertTrue(MarketHolidays.isClosedOn(LocalDate(2028, 1, 3), Market.SH))
    }

    @Test
    fun `target years include next year only from december in beijing time`() {
        fun targets(y: Int, m: Int, d: Int, h: Int, min: Int = 0): Set<Int> =
            HolidayRepository.targetYears(LocalDateTime(y, m, d, h, min).toInstant(BEIJING_ZONE))

        assertEquals(setOf(2027), targets(2027, 11, 30, 23, 59))
        // 北京 12/1 00:00 = UTC 11/30 16:00：按北京年判，已进入 12 月
        assertEquals(setOf(2027, 2028), targets(2027, 12, 1, 0, 0))
        assertEquals(setOf(2027, 2028), targets(2027, 12, 31, 23, 59))
        assertEquals(setOf(2028), targets(2028, 1, 1, 0, 0))
        assertEquals(setOf(2028), targets(2028, 7, 1, 12, 0))
    }

    @Test
    fun `built in years never trigger a request`() = runTest {
        val store = MemoryKeyValueStore()
        val http = FakeHttp().apply { handler = { error("内置年份覆盖内不该联网") } }
        // 2026-12：目标年 = 2026 + 2027，都在内置覆盖内 → 零请求、零写盘
        val repo = HolidayRepository(http, store, clockAt(2026, 12, 15, 10, 0))
        repo.ensureFresh()
        assertTrue(http.calls.isEmpty())
        assertEquals(HolidayUpdateStatus.UpToDate, repo.status.value)
        assertEquals(0, store.writes)
    }

    @Test
    fun `partial success cools down retries only missing market and rejects garbage without losing good data`() = runTest {
        val clock = clockAt(2028, 1, 5)
        val store = MemoryKeyValueStore()
        var nagerResponse: () -> HttpRawResponse = { FakeHttp.http500() }
        val http = holidayHttp(
            timor = { ok(timorPayload(2028)) },
            nager = { nagerResponse() },
        )
        val repo = HolidayRepository(http, store, clock)

        // ① 首轮：A 股成功、港股 500 → SH(+SZ) 与 US 已装入；HK 缺失；记失败
        repo.ensureFresh()
        assertEquals(2, http.calls.size)
        assertTrue(MarketHolidays.overlay.covers(Market.SH, 2028))
        assertTrue(MarketHolidays.overlay.covers(Market.SZ, 2028))
        assertFalse(MarketHolidays.overlay.covers(Market.HK, 2028))
        assertTrue(MarketHolidays.overlay.covers(Market.US, 2028))
        assertFalse("HK 缺 → 整年不算完整覆盖", MarketHolidays.coversYear(2028))
        val status1 = repo.status.value as HolidayUpdateStatus.Unavailable
        assertTrue(status1.reason.contains("HK 2028"))
        assertEquals(setOf(2028), status1.updatedYears)
        val stateAfter1 = HolidayStateCodec.decode(store.read(HolidayRepository.STORAGE_KEY)!!)!!
        assertNotNull(stateAfter1.lastFailureAt)
        assertEquals(clock.nowMillis(), stateAfter1.lastFailureAt)

        // ② 冷却期内（6h - 1ms）：零请求
        clock.advance(AppConfig.HOLIDAY_RETRY_COOLDOWN.inWholeMilliseconds - 1)
        repo.ensureFresh()
        assertEquals(2, http.calls.size)
        assertEquals(HolidayUpdateStatus.Unavailable("节假日拉取冷却中"), repo.status.value)

        // ③ 冷却到期（恰好 6h）：只重试仍缺的 HK（不再打 timor）；这次返回半截报文 → 拒收
        clock.advance(1)
        nagerResponse = { ok("""[{"date":"2028-01-26","localName":"農曆年初一","name":"Lunar New Year"}]""") }
        repo.ensureFresh()
        assertEquals(3, http.calls.size)
        assertEquals("date.nager.at", http.calls.last().host)
        assertTrue("好数据（SH）不能被覆盖", MarketHolidays.overlay.covers(Market.SH, 2028))
        assertTrue(MarketHolidays.isClosedOn(LocalDate(2028, 1, 3), Market.SH))
        assertFalse("半截报文不能进表", MarketHolidays.overlay.covers(Market.HK, 2028))
        val status3 = repo.status.value as HolidayUpdateStatus.Unavailable
        assertTrue(status3.reason.contains("HK 2028"))
        assertTrue(status3.updatedYears.isEmpty())
        val stateAfter3 = HolidayStateCodec.decode(store.read(HolidayRepository.STORAGE_KEY)!!)!!
        assertEquals(
            "缓存里仍是好的 SH 表",
            MarketHolidays.overlay.fullDays[Market.SH],
            stateAfter3.overlay.fullDays[Market.SH],
        )
        assertFalse(stateAfter3.overlay.covers(Market.HK, 2028))
        assertEquals("失败时刻刷新为本次重试时间", clock.nowMillis(), stateAfter3.lastFailureAt)

        // ④ 再等 6h：这次 HK 返回合格数据 → 整年补齐、清冷却
        clock.advance(AppConfig.HOLIDAY_RETRY_COOLDOWN.inWholeMilliseconds)
        nagerResponse = { ok(nager2028Payload()) }
        repo.ensureFresh()
        assertEquals(4, http.calls.size)
        assertEquals("date.nager.at", http.calls.last().host)
        assertTrue(MarketHolidays.coversYear(2028))
        assertTrue(MarketHolidays.isClosedOn(LocalDate(2028, 1, 26), Market.HK))
        assertTrue(MarketHolidays.isHalfDayOn(LocalDate(2028, 1, 25), Market.HK))
        assertEquals(HolidayUpdateStatus.Updated(setOf(2028)), repo.status.value)
        val stateAfter4 = HolidayStateCodec.decode(store.read(HolidayRepository.STORAGE_KEY)!!)!!
        assertNull("成功后清掉失败记录", stateAfter4.lastFailureAt)
        assertTrue(stateAfter4.overlay.coversYear(2028))

        // ⑤ 已齐全：再调（即使 force）零请求、无写盘
        val writesBefore = store.writes
        repo.ensureFresh(force = true)
        assertEquals(4, http.calls.size)
        assertEquals(writesBefore, store.writes)
        assertEquals(HolidayUpdateStatus.UpToDate, repo.status.value)
    }

    @Test
    fun `not published payloads are treated as missing with cooldown and retried later`() = runTest {
        val clock = clockAt(2028, 1, 5)
        val store = MemoryKeyValueStore()
        var timorBody = """{"code":0,"holiday":{}}"""
        var nagerBody = "[]"
        val http = holidayHttp(
            timor = { ok(timorBody) },
            nager = { ok(nagerBody) },
        )
        val repo = HolidayRepository(http, store, clock)

        repo.ensureFresh()
        assertEquals(2, http.calls.size)
        // 空表绝不能被当成「成功」：SH/HK 仍未覆盖，整年不算完整
        assertFalse(MarketHolidays.overlay.covers(Market.SH, 2028))
        assertFalse(MarketHolidays.overlay.covers(Market.HK, 2028))
        assertTrue("美股规则不依赖网络，照样装入", MarketHolidays.overlay.covers(Market.US, 2028))
        assertFalse(MarketHolidays.coversYear(2028))
        val status = repo.status.value as HolidayUpdateStatus.Unavailable
        assertTrue(status.reason.contains("SH 2028 数据源尚未发布"))
        assertTrue(status.reason.contains("HK 2028 数据源尚未发布"))
        assertEquals(setOf(2028), status.updatedYears)
        val cached = HolidayStateCodec.decode(store.read(HolidayRepository.STORAGE_KEY)!!)!!
        assertFalse("空表不写进缓存", cached.overlay.covers(Market.SH, 2028))
        assertFalse(cached.overlay.covers(Market.HK, 2028))
        assertEquals(clock.nowMillis(), cached.lastFailureAt)

        // 冷却内：零请求
        repo.ensureFresh()
        assertEquals(2, http.calls.size)
        assertEquals(HolidayUpdateStatus.Unavailable("节假日拉取冷却中"), repo.status.value)

        // 冷却过后数据源发布了 → 正常补齐，清冷却
        clock.advance(AppConfig.HOLIDAY_RETRY_COOLDOWN.inWholeMilliseconds)
        timorBody = timorPayload(2028)
        nagerBody = nager2028Payload()
        repo.ensureFresh()
        assertEquals(4, http.calls.size)
        assertTrue(MarketHolidays.coversYear(2028))
        assertEquals(HolidayUpdateStatus.Updated(setOf(2028)), repo.status.value)
        assertNull(HolidayStateCodec.decode(store.read(HolidayRepository.STORAGE_KEY)!!)!!.lastFailureAt)
    }

    @Test
    fun `network exception sets cooldown force bypasses it and backward clock is not stuck`() = runTest {
        val clock = clockAt(2028, 1, 5)
        val store = MemoryKeyValueStore()
        val http = FakeHttp().apply { handler = { throw IOException("boom") } }
        val repo = HolidayRepository(http, store, clock)

        repo.ensureFresh()
        assertEquals(2, http.calls.size)
        val s1 = repo.status.value as HolidayUpdateStatus.Unavailable
        assertTrue(s1.reason.contains("网络异常"))
        assertFalse(MarketHolidays.overlay.covers(Market.SH, 2028))
        assertTrue("美股规则不受网络失败影响", MarketHolidays.overlay.covers(Market.US, 2028))
        val failureAt = clock.nowMillis()
        assertEquals(failureAt, HolidayStateCodec.decode(store.read(HolidayRepository.STORAGE_KEY)!!)!!.lastFailureAt)

        // 冷却内普通调用：0 请求
        repo.ensureFresh()
        assertEquals(2, http.calls.size)

        // force 跳过冷却 → 立刻重试（仍失败）
        repo.ensureFresh(force = true)
        assertEquals(4, http.calls.size)

        // 设备时钟回拨（failureAt 在未来）：不能把失败当成永久冷却 → 视为可重试
        clock.set(failureAt - 60_000)
        repo.ensureFresh()
        assertEquals(6, http.calls.size)
    }

    @Test
    fun `cancellation propagates without recording a failure or cooldown`() = runTest {
        val clock = clockAt(2028, 1, 5)
        val store = MemoryKeyValueStore()
        val http = FakeHttp().apply { handler = { throw CancellationException("cancelled") } }
        val repo = HolidayRepository(http, store, clock)

        var thrown = false
        try {
            repo.ensureFresh()
        } catch (_: CancellationException) {
            thrown = true
        }
        assertTrue("取消必须原样抛出", thrown)
        assertEquals(1, http.calls.size)
        assertEquals("取消不写缓存（不设冷却、不落半截状态）", 0, store.writes)
        assertFalse(MarketHolidays.overlay.covers(Market.SH, 2028))
        assertFalse(MarketHolidays.overlay.covers(Market.US, 2028))

        // 下一次正常调用不受冷却影响
        val okHttp = holidayHttp(
            timor = { ok(timorPayload(2028)) },
            nager = { ok(nager2028Payload()) },
        )
        HolidayRepository(okHttp, store, clock).ensureFresh()
        assertEquals(2, okHttp.calls.size)
        assertTrue(MarketHolidays.coversYear(2028))
    }

    @Test
    fun `store write failure does not crash and overlay still takes effect`() = runTest {
        val clock = clockAt(2028, 1, 5)
        val brokenStore = object : KeyValueStore {
            override suspend fun read(key: String): String? = null
            override suspend fun write(key: String, value: String) {
                throw IOException("disk full")
            }

            override suspend fun remove(key: String) = Unit
        }
        val http = holidayHttp(
            timor = { ok(timorPayload(2028)) },
            nager = { ok(nager2028Payload()) },
        )
        val repo = HolidayRepository(http, brokenStore, clock)
        repo.ensureFresh()
        assertTrue(MarketHolidays.coversYear(2028))
        assertEquals(HolidayUpdateStatus.Updated(setOf(2028)), repo.status.value)
    }

    @Test
    fun `corrupt cache is ignored and healed by a fresh fetch`() = runTest {
        val clock = clockAt(2028, 1, 5)
        val store = MemoryKeyValueStore(mapOf(HolidayRepository.STORAGE_KEY to "{not json"))
        val http = holidayHttp(
            timor = { ok(timorPayload(2028)) },
            nager = { ok(nager2028Payload()) },
        )
        val repo = HolidayRepository(http, store, clock)
        repo.ensureFresh()
        assertEquals(2, http.calls.size)
        assertTrue(MarketHolidays.coversYear(2028))
        assertEquals(HolidayUpdateStatus.Updated(setOf(2028)), repo.status.value)
        assertNotNull(HolidayStateCodec.decode(store.read(HolidayRepository.STORAGE_KEY)!!))
    }
}