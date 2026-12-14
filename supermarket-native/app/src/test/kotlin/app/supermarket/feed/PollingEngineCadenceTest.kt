package app.supermarket.feed

import app.supermarket.common.BEIJING_ZONE
import app.supermarket.model.StockConfig
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.toInstant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * 节律真的被引擎用上了吗？（W35）
 *
 * [PollCadenceTest] 只证明「算出来的间隔对」，这里证明「引擎按它等」。
 * 两件事分开测，是因为以前的失败模式是「策略写好了，但 `delayOf()` 仍读常量」。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PollingEngineCadenceTest {

    private val sz = StockConfig(code = "000001", name = "PINGAN", region = "SZ")

    @Test
    fun `注入 60s 节律后 60s 内只发一轮`() = runTest {
        val http = FakeHttp()
        http.handler = { FakeHttp.ok() }
        val source = FakeSource()
        val engine = PollingEngine(
            chain = listOf(source),
            regionBackup = null,
            http = http,
            clock = FakeClock(),
            scope = backgroundScope,
            cadence = fixedCadence(60.seconds),
        )
        engine.start(listOf(sz))

        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(1, http.calls.size)
        assertEquals(60.seconds, engine.currentInterval)

        // 第一轮在 t≈1s 落地，下一轮最早 t≈61s
        advanceTimeBy(58_000)
        runCurrent()
        assertEquals("60s 节律内不该发第二轮", 1, http.calls.size)

        advanceTimeBy(2_000)
        runCurrent()
        assertEquals(2, http.calls.size)
    }

    @Test
    fun `休市期间一次请求都不发，开盘那一刻自动恢复`() = runTest {
        val http = FakeHttp()
        http.handler = { FakeHttp.ok() }
        val source = FakeSource()
        // 周五 20:00 起，**时钟跟着虚拟时间走**。
        // 早先用固定时钟测过一版：第二条请求确实来了，但那是因为睡完 61 小时
        // 又睡了一个 61 小时——时钟没动，节律永远算「还没开盘」。
        // 那种断言证明不了「到点恢复」，只证明了「长等待被遵守」。
        val base = LocalDateTime(2026, 12, 11, 20, 0).toInstant(BEIJING_ZONE).toEpochMilliseconds()
        val sched = testScheduler
        val clock = object : Clock {
            override fun now(): Instant = Instant.fromEpochMilliseconds(base + sched.currentTime)
        }
        val engine = PollingEngine(
            chain = listOf(source),
            regionBackup = null,
            http = http,
            clock = clock,
            scope = backgroundScope,
            cadence = SessionAwareCadence,
        )
        engine.start(listOf(sz))

        advanceTimeBy(1_000)
        runCurrent()
        assertEquals("启动时补一轮（用户主动打开）", 1, http.calls.size)

        advanceTimeBy(3_600_000)
        runCurrent()
        assertEquals("周五 21:00：休市一小时不该有任何请求", 1, http.calls.size)

        // 绝对时刻推进：相对推进容易算错（前面已经推过 1 小时），
        // 多推 1 小时就会在「开盘后 55 分钟」的断言里数出上千次请求。
        fun advanceTo(h: Int, min: Int) {
            val target = LocalDateTime(2026, 12, 14, h, min)
                .toInstant(BEIJING_ZONE).toEpochMilliseconds()
            advanceTimeBy(target - base - testScheduler.currentTime)
            runCurrent()
        }

        // 周五 20:00 → 周一 09:15 整整 61 小时 15 分；到 09:10 仍应只有启动那一发
        advanceTo(9, 10)
        assertEquals("周一 09:10：开盘前仍 0 请求", 1, http.calls.size)

        // 跨过 09:15：立刻恢复 3s 节律（15 分钟约 300 轮）
        advanceTo(9, 30)
        val resumed = http.calls.size - 1
        assertTrue("开盘后必须恢复轮询，实际 $resumed 轮", resumed >= 200)
    }

    @Test
    fun `收盘宽限内仍按 3s 收尾`() = runTest {
        val http = FakeHttp()
        http.handler = { FakeHttp.ok() }
        val source = FakeSource()
        val clock = FakeClock(
            LocalDateTime(2026, 12, 11, 15, 0, 10).toInstant(BEIJING_ZONE).toEpochMilliseconds(),
        )
        val engine = PollingEngine(
            chain = listOf(source),
            regionBackup = null,
            http = http,
            clock = clock,
            scope = backgroundScope,
            cadence = SessionAwareCadence,
        )
        engine.start(listOf(sz))

        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(1, http.calls.size)
        // 固定时钟停在 15:00:10：每轮 3s，推进 6s 会再发两轮（3s、6s）
        advanceTimeBy(6_000)
        runCurrent()
        assertEquals("宽限内应继续抓收盘价", 3, http.calls.size)
    }

    @Test
    fun `长节律不会被 30s 退避上限砍短`() = runTest {
        val http = FakeHttp()
        http.handler = { FakeHttp.http500() }
        val source = FakeSource(id = "only")
        val engine = PollingEngine(
            chain = listOf(source),
            regionBackup = null,
            http = http,
            clock = FakeClock(),
            scope = backgroundScope,
            cadence = fixedCadence(60.seconds),
        )
        engine.start(listOf(sz))

        // 连续失败把 backoffLevel 推到 1：间隔是 120s 被 cap 到 max(30s, 60s)=60s，
        // 绝不能掉回 30s（那等于「失败之后反而更勤快」）
        repeat(3) {
            advanceTimeBy(60_000)
            runCurrent()
        }
        assertEquals(60.seconds, engine.currentInterval)
    }
}
