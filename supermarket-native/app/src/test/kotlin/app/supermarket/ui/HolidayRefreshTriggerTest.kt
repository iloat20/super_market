package app.supermarket.ui

import androidx.lifecycle.viewModelScope
import app.supermarket.common.BEIJING_ZONE
import app.supermarket.common.Market
import app.supermarket.common.MarketHolidays
import app.supermarket.common.TradingDay
import app.supermarket.feed.FakeClock
import app.supermarket.feed.FakeHttp
import app.supermarket.feed.FakeSource
import app.supermarket.feed.PollingEngine
import app.supermarket.model.StockConfig
import app.supermarket.net.HttpRawResponse
import app.supermarket.store.HolidayRepository
import app.supermarket.store.HolidayUpdateStatus
import app.supermarket.store.KlineLoader
import app.supermarket.store.MemoryKeyValueStore
import app.supermarket.store.SymbolDirectory
import app.supermarket.store.SymbolFetcher
import app.supermarket.store.WatchlistRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * ViewModel 侧的节假日刷新触发（F7 接入点）。
 *
 * 钉三条：
 * 1. 冷启动 `init` 非阻塞触发一次 `ensureFresh`（缺失年份 2028 → 拉取并装入 overlay）；
 * 2. 回前台 `onResume` 会再调一次，但已覆盖时仓库单飞/短路 → **零额外请求**；
 * 3. 节假日拉取与报价轮询是两条独立的网络线：节假日成功不会让引擎多发一轮报价。
 *
 * 不传 `holidays` 的 4 参构造（既有测试）不在此重复覆盖，见 `QuoteListFlowTest`。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class HolidayRefreshTriggerTest {

    private val dispatcher = StandardTestDispatcher()
    private val sz = StockConfig(code = "000651", name = "格力电器", region = "SZ")
    private var vm: QuoteListViewModel? = null

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        vm?.let {
            it.onPause()
            it.viewModelScope.cancel()
        }
        vm = null
        Dispatchers.resetMain()
        MarketHolidays.resetOverlay()
    }

    private fun ok(body: String): HttpRawResponse = HttpRawResponse(200, body.toByteArray(Charsets.UTF_8))

    /** 与内置/真实源同结构的 2028 A 股报文：2028-01-03 起 16 个工作日。 */
    private fun timor2028(): String {
        val days = mutableListOf<Int>()
        var d = LocalDate(2028, 1, 3)
        while (days.size < 16) {
            if (!TradingDay.isWeekend(d)) days += MarketHolidays.keyOf(d)
            d = d.plus(1, DateTimeUnit.DAY)
        }
        val entries = days.joinToString(",") { key ->
            val date = MarketHolidays.dateOf(key).toString()
            "\"${date.substring(5)}\":{\"holiday\":true,\"name\":\"休市\",\"date\":\"$date\"}"
        }
        return """{"code":0,"holiday":{$entries}}"""
    }

    /** 港股 2028 报文（14 个工作日，含農曆年初一）。 */
    private fun nager2028(): String = """
        [
          {"date":"2028-01-26","localName":"農曆年初一","name":"Lunar New Year"},
          {"date":"2028-01-27","localName":"農曆年初二","name":"Second day of Lunar New Year"},
          {"date":"2028-01-28","localName":"農曆年初三","name":"Third day of Lunar New Year"},
          {"date":"2028-04-04","localName":"清明節","name":"Ching Ming Festival"},
          {"date":"2028-04-14","localName":"耶穌受難節","name":"Good Friday"},
          {"date":"2028-04-17","localName":"復活節星期一","name":"Easter Monday"},
          {"date":"2028-05-01","localName":"勞動節","name":"Labour Day"},
          {"date":"2028-05-02","localName":"佛誕","name":"Buddha's Birthday"},
          {"date":"2028-05-29","localName":"端午節","name":"Dragon Boat Festival"},
          {"date":"2028-10-02","localName":"中華人民共和國國慶日","name":"National Day"},
          {"date":"2028-10-04","localName":"中秋節翌日","name":"Day following the Mid-Autumn Festival"},
          {"date":"2028-10-26","localName":"重陽節","name":"Chung Yeung Festival"},
          {"date":"2028-12-25","localName":"聖誕節","name":"Christmas Day"},
          {"date":"2028-12-26","localName":"聖誕節翌日","name":"Boxing Day"}
        ]
    """.trimIndent()

    @Test
    fun `init triggers holiday refresh and onResume does not refetch when covered`() = runTest(dispatcher) {
        val store = MemoryKeyValueStore()
        store.write(WatchlistRepository.STORAGE_KEY, WatchlistRepository.encode(listOf(sz)))

        val quoteHttp = FakeHttp().apply { handler = { FakeHttp.ok() } }
        val engine = PollingEngine(
            chain = listOf(FakeSource()),
            regionBackup = null,
            http = quoteHttp,
            clock = FakeClock(2_000_000_000_000L),
            scope = backgroundScope,
        )
        val holidayHttp = FakeHttp().apply {
            handler = { uri ->
                when (uri.host) {
                    "timor.tech" -> ok(timor2028())
                    "date.nager.at" -> ok(nager2028())
                    else -> throw AssertionError("unexpected holiday host: ${uri.host}")
                }
            }
        }
        val clock = FakeClock(
            LocalDateTime(2028, 1, 5, 9, 0).toInstant(BEIJING_ZONE).toEpochMilliseconds(),
        )
        val repo = HolidayRepository(holidayHttp, MemoryKeyValueStore(), clock)

        val viewModel = QuoteListViewModel(
            watchlist = WatchlistRepository(store),
            engine = engine,
            directory = SymbolDirectory(store = MemoryKeyValueStore(), fetcher = SymbolFetcher { emptyList() }),
            klineLoader = KlineLoader(http = FakeHttp()),
            holidays = repo,
        ).also { vm = it }

        // init 里 launch 的 ensureFresh 与引擎首轮都由 runCurrent 推进（虚拟时间不前进，目录预热 delay 不触发）
        runCurrent()

        assertEquals("冷启动应拉 timor + nager 各一次", 2, holidayHttp.calls.size)
        assertEquals(2, holidayHttp.calls.map { it.host }.toSet().size)
        assertTrue("overlay 已覆盖 2028", MarketHolidays.coversYear(2028))
        assertTrue(MarketHolidays.isClosedOn(LocalDate(2028, 1, 3), Market.SH))
        assertEquals(HolidayUpdateStatus.Updated(setOf(2028)), repo.status.value)

        // 节假日拉取不应触发额外报价请求：此时只有引擎启动自带的 1 轮
        val quoteCallsAfterInit = quoteHttp.calls.size
        assertTrue("引擎至少首发一轮", quoteCallsAfterInit >= 1)

        // 回前台：再调一次 ensureFresh，但已覆盖 → 零额外节假日请求、零写盘
        viewModel.onResume()
        runCurrent()
        assertEquals("回前台已覆盖 → 不得重复拉取", 2, holidayHttp.calls.size)
        assertEquals(HolidayUpdateStatus.UpToDate, repo.status.value)
        // 报价侧只多了 resume 自带的 1 轮（不因节假日更新多出来）
        assertEquals(quoteCallsAfterInit + 1, quoteHttp.calls.size)
    }

    @Test
    fun `holiday fetch failure does not block quote polling or crash`() = runTest(dispatcher) {
        val store = MemoryKeyValueStore()
        store.write(WatchlistRepository.STORAGE_KEY, WatchlistRepository.encode(listOf(sz)))

        val quoteHttp = FakeHttp().apply { handler = { FakeHttp.ok() } }
        val engine = PollingEngine(
            chain = listOf(FakeSource()),
            regionBackup = null,
            http = quoteHttp,
            clock = FakeClock(2_000_000_000_000L),
            scope = backgroundScope,
        )
        val holidayHttp = FakeHttp().apply { handler = { FakeHttp.http500() } }
        val clock = FakeClock(
            LocalDateTime(2028, 1, 5, 9, 0).toInstant(BEIJING_ZONE).toEpochMilliseconds(),
        )
        val repo = HolidayRepository(holidayHttp, MemoryKeyValueStore(), clock)

        val viewModel = QuoteListViewModel(
            watchlist = WatchlistRepository(store),
            engine = engine,
            directory = SymbolDirectory(store = MemoryKeyValueStore(), fetcher = SymbolFetcher { emptyList() }),
            klineLoader = KlineLoader(http = FakeHttp()),
            holidays = repo,
        ).also { vm = it }

        runCurrent()

        // 节假日源全挂：仓库吞掉并报 Unavailable；A 股/港股未覆盖（降级为按交易日），美股规则照常
        assertEquals(2, holidayHttp.calls.size)
        assertTrue(repo.status.value is HolidayUpdateStatus.Unavailable)
        assertTrue(MarketHolidays.overlay.covers(Market.US, 2028))
        assertTrue("报价轮询照常出数（不被节假日失败挡住）", viewModel.quotes.value.containsKey(sz.key))

        // 冷却内回前台：不再打节假日源
        viewModel.onResume()
        runCurrent()
        assertEquals(2, holidayHttp.calls.size)
    }
}