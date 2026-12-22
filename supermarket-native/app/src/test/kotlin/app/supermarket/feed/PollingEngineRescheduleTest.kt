package app.supermarket.feed

import app.supermarket.common.BEIJING_ZONE
import app.supermarket.common.HolidayOverlay
import app.supermarket.common.Market
import app.supermarket.common.MarketHolidays
import app.supermarket.model.StockConfig
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.toInstant
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * 节假日 overlay 更新后引擎的「重算定时器」契约（[PollingEngine.reschedule]）。
 *
 * 场景：引擎在 2028-01-03（周一）上午按「交易日」在 3s 轮询；启动后的非阻塞
 * 节假日拉取把这一天标成休市 → 仓库回调 `reschedule()`。期望：
 * 1. 引擎**不再发任何报价请求**（只是重算等待时长）；
 * 2. 等待时长立刻从 3s 变成「睡到下一个窗口 2028-01-04 09:15」；
 * 3. 原来拨好的短定时器不会再提前醒来；到下一个交易日 09:15 自动恢复 3s 轮询。
 *
 * 反向场景：引擎本来就睡在长等待里（凌晨等到 09:15），overlay 把当天标成休市
 * → reschedule 后等待顺延到次日 09:15，原定 09:15 **不醒**。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PollingEngineRescheduleTest {

    private val sz = StockConfig(code = "000651", name = "格力电器", region = "SZ")

    @After
    fun tearDown() {
        MarketHolidays.resetOverlay()
    }

    private fun beijingMs(y: Int, m: Int, d: Int, h: Int, min: Int, s: Int = 0): Long =
        LocalDateTime(y, m, d, h, min, s).toInstant(BEIJING_ZONE).toEpochMilliseconds()

    @Test
    fun `overlay update turns 3s polling into resting long wait without an extra quote request`() = runTest {
        val base = beijingMs(2028, 1, 3, 10, 0)
        val sched = testScheduler
        val clock = object : Clock {
            override fun now(): Instant = Instant.fromEpochMilliseconds(base + sched.currentTime)
        }
        val http = FakeHttp().apply { handler = { FakeHttp.ok() } }
        val engine = PollingEngine(
            chain = listOf(FakeSource()),
            regionBackup = null,
            http = http,
            clock = clock,
            scope = backgroundScope,
            cadence = SessionAwareCadence,
        )

        // ① 无 overlay：2028 未被覆盖 → 按交易日处理，10:00 在交易窗口内 → 3s 节律
        engine.start(listOf(sz))
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals("启动首轮", 1, http.calls.size)
        assertEquals("交易时段按 3s 节律", 3.seconds, engine.currentInterval)

        // ② 节假日拉取把 2028-01-03 标成 A 股休市（SH/SZ 共用）→ 通知引擎重算
        MarketHolidays.installOverlay(HolidayOverlay.of(fullDays = mapOf(Market.SH to setOf(20280103))))
        engine.reschedule()
        runCurrent()

        val nowMs = base + sched.currentTime // 10:00:01
        val nextOpen = beijingMs(2028, 1, 4, 9, 15)
        assertEquals("重算后必须睡到下一个交易日 09:15", (nextOpen - nowMs).milliseconds, engine.currentInterval)
        assertTrue("长等待应超过 5 分钟", engine.currentInterval > 5.minutes)
        assertEquals("reschedule 不得额外发报价请求", 1, http.calls.size)

        // ③ 原定的 3s 定时器不能再提前醒来：推进 60s 仍是 1 次请求
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals("旧的 3s 等待必须已被取消", 1, http.calls.size)

        // ④ 推进到次日 09:10（开盘前 5 分钟）仍 0 新请求
        advanceTimeBy(beijingMs(2028, 1, 4, 9, 10) - nowMs - 60_000)
        runCurrent()
        assertEquals("休市日 + 开盘前都不该轮询", 1, http.calls.size)

        // ⑤ 跨过次日 09:15：恢复 3s 轮询（1 分钟 ≥ 10 轮）
        advanceTimeBy(beijingMs(2028, 1, 4, 9, 16) - beijingMs(2028, 1, 4, 9, 10))
        runCurrent()
        val resumed = http.calls.size - 1
        assertTrue("下一个交易日开盘后必须恢复轮询，实际 $resumed 轮", resumed >= 10)
    }

    @Test
    fun `reschedule during a resting long wait postpones to the next trading day with zero requests`() = runTest {
        // 2028-01-03（周一）00:30 北京：未开盘，无 overlay 视作交易日 → 睡到当天 09:15（约 8h45m）
        val base = beijingMs(2028, 1, 3, 0, 30)
        val sched = testScheduler
        val clock = object : Clock {
            override fun now(): Instant = Instant.fromEpochMilliseconds(base + sched.currentTime)
        }
        val http = FakeHttp().apply { handler = { FakeHttp.ok() } }
        val engine = PollingEngine(
            chain = listOf(FakeSource()),
            regionBackup = null,
            http = http,
            clock = clock,
            scope = backgroundScope,
            cadence = SessionAwareCadence,
        )
        engine.start(listOf(sz))
        runCurrent()
        assertEquals("启动时补一轮（用户主动打开）", 1, http.calls.size)
        assertEquals((beijingMs(2028, 1, 3, 9, 15) - base).milliseconds, engine.currentInterval)

        // overlay 把当天标成休市 → 重算：从「今天 09:15」顺延到「明天 09:15」
        MarketHolidays.installOverlay(HolidayOverlay.of(fullDays = mapOf(Market.SH to setOf(20280103))))
        engine.reschedule()
        runCurrent()
        assertEquals((beijingMs(2028, 1, 4, 9, 15) - base).milliseconds, engine.currentInterval)
        assertEquals("reschedule 只改等待、不发请求", 1, http.calls.size)

        // 原定的 09:15 不再唤醒：推进到 09:30 仍是 1 次请求
        advanceTimeBy(9.hours.inWholeMilliseconds)
        runCurrent()
        assertEquals("被新 overlay 标成休市的 09:15 不能醒来轮询", 1, http.calls.size)

        // 到次日 09:16 恢复
        advanceTimeBy(beijingMs(2028, 1, 4, 9, 16) - beijingMs(2028, 1, 3, 9, 30))
        runCurrent()
        assertTrue("次日开盘应恢复轮询", http.calls.size > 1)
    }

    @Test
    fun `reschedule is a no-op when loop is not running`() = runTest {
        val http = FakeHttp().apply { handler = { FakeHttp.ok() } }
        val engine = PollingEngine(
            chain = listOf(FakeSource()),
            regionBackup = null,
            http = http,
            clock = FakeClock(),
            scope = backgroundScope,
            cadence = SessionAwareCadence,
        )
        // 未启动：no-op，不抛、不起循环
        engine.reschedule()
        runCurrent()
        assertTrue(http.calls.isEmpty())

        engine.start(listOf(sz))
        runCurrent()
        assertEquals(1, http.calls.size)

        // 暂停后：no-op；不恢复轮询、不发请求
        engine.pause()
        engine.reschedule()
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals("暂停后 reschedule 不得复活轮询", 1, http.calls.size)
        assertEquals(FeedStatus.Disconnected, engine.status.value)
    }
}