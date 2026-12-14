package app.supermarket.feed

import app.supermarket.AppConfig
import app.supermarket.common.BEIJING_ZONE
import app.supermarket.common.Market
import app.supermarket.common.MarketSession
import app.supermarket.common.TradingDay
import app.supermarket.model.StockConfig
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/**
 * 时段感知节律的契约（W36：休市 **0 请求**）。
 *
 * 这些断言是「休市不再空转」的唯一证据：肉眼在真机上分不出「3s 一次」和
 * 「一次都不发」，但服务器、流量与电池分得出。改节律前先想清楚：
 * 这个时刻属于哪个市场窗口？窗口外就应该是一个「睡到下一次开始」的长等待。
 */
class PollCadenceTest {

    private fun at(y: Int, m: Int, d: Int, h: Int, min: Int, sec: Int = 0): Instant =
        LocalDateTime(y, m, d, h, min, sec).toInstant(BEIJING_ZONE)

    private fun cadenceOf(instant: Instant, vararg regions: String): Duration =
        SessionAwareCadence.intervalFor(
            stocks = regions.mapIndexed { i, r ->
                StockConfig(code = (600000 + i).toString(), name = "S$i", region = r)
            },
            now = instant,
        )

    /** 期望值 = 「下一个窗口开始」与现在的差，避免手算时区/夏令时。 */
    private fun until(y: Int, m: Int, d: Int, h: Int, min: Int, from: Instant): Duration =
        LocalDateTime(y, m, d, h, min).toInstant(BEIJING_ZONE) - from

    // ── 窗口内：3s ─────────────────────────────────────────

    @Test
    fun `交易窗口内保持 3s`() {
        assertEquals(AppConfig.POLL_INTERVAL, cadenceOf(at(2026, 12, 11, 10, 0), "SH"))
        assertEquals(AppConfig.POLL_INTERVAL, cadenceOf(at(2026, 12, 11, 14, 59, 59), "SZ"))
        // 美股盘中：北京 23:00 = 美东 10:00
        assertEquals(AppConfig.POLL_INTERVAL, cadenceOf(at(2026, 12, 11, 23, 0), "US"))
    }

    @Test
    fun `开盘集合竞价从 09-15 起算 3s`() {
        assertEquals(AppConfig.POLL_INTERVAL, cadenceOf(at(2026, 12, 11, 9, 15), "SH"))
        assertEquals(AppConfig.POLL_INTERVAL, cadenceOf(at(2026, 12, 11, 9, 20), "SH"))
    }

    @Test
    fun `港股开市前竞价 09-00 起算 3s（角标仍显示未开盘）`() {
        assertEquals(AppConfig.POLL_INTERVAL, cadenceOf(at(2026, 12, 11, 9, 5), "HK"))
    }

    @Test
    fun `美股错位周末：北京周六凌晨仍在交易`() {
        // 北京 2026-12-12 03:00 = 美东 12-11 14:00（周五盘中）
        assertEquals(AppConfig.POLL_INTERVAL, cadenceOf(at(2026, 12, 12, 3, 0), "US"))
    }

    // ── 收盘 60s 宽限：还在抓官方收盘价 ─────────────────────

    @Test
    fun `收盘后 60s 内仍按 3s 收尾`() {
        assertEquals(AppConfig.POLL_INTERVAL, cadenceOf(at(2026, 12, 11, 15, 0, 30), "SH"))
        assertEquals(AppConfig.POLL_INTERVAL, cadenceOf(at(2026, 12, 11, 15, 0, 59), "SH"))
    }

    @Test
    fun `收盘 60s 之后彻底停到下一个窗口`() {
        val now = at(2026, 12, 11, 15, 2)
        // 周五收盘 → 下周一 09:15（周末不是交易日）
        assertEquals(until(2026, 12, 14, 9, 15, now), cadenceOf(now, "SH"))
    }

    // ── 窗口外：睡到下一个开始 ─────────────────────────────

    @Test
    fun `未开盘睡到 09-15`() {
        val now = at(2026, 12, 11, 9, 0)
        assertEquals(15.minutes, cadenceOf(now, "SH"))
    }

    @Test
    fun `午间休市睡到 13-00`() {
        val now = at(2026, 12, 11, 12, 0)
        assertEquals(1.hours, cadenceOf(now, "SH"))
        // 港股午休同样睡到 13:00
        assertEquals(1.hours, cadenceOf(now, "HK"))
    }

    @Test
    fun `整日休市睡到下一个交易日`() {
        // 周六 10:00 → 周一 09:15
        val sat = at(2026, 12, 12, 10, 0)
        assertEquals(until(2026, 12, 14, 9, 15, sat), cadenceOf(sat, "SH"))
        // 周日 22:00（美东周日 09:00）→ 周一 09:30 ET = 北京周一 22:30
        val sun = at(2026, 12, 13, 22, 0)
        assertEquals(until(2026, 12, 14, 22, 30, sun), cadenceOf(sun, "US"))
    }

    @Test
    fun `混合自选按并集：有一只还在窗口内就 3s`() {
        // A 股 15:30 已收盘，港股 15:30 仍在下午窗口（到 16:10）
        assertEquals(
            AppConfig.POLL_INTERVAL,
            cadenceOf(at(2026, 12, 11, 15, 30), "SH", "HK"),
        )
    }

    @Test
    fun `混合自选全在窗口外：睡到最近的下一个窗口`() {
        // 北京 16:00（A 收盘、港股也收盘）= 美东 03:00，美股窗口 09:30 ET 才开
        val now = at(2026, 12, 11, 16, 0)
        assertEquals(6.hours + 30.minutes, cadenceOf(now, "SH", "US"))
    }

    @Test
    fun `国庆长假直接睡到节后第一个交易日`() {
        // 2026-09-30（周三）收盘后 → 10-01/02 休、10-05/06/07 休 → 10-08（周四）09:15
        val now = at(2026, 9, 30, 16, 0)
        val gap = cadenceOf(now, "SH")
        val next = MarketSession.nextWindowStart(now, listOf(Market.SH))!!
        assertEquals(next - now, gap)
        assertTrue("国庆要一口气睡过整整一周，实际 $gap", gap > 7.days)
        val date = next.toLocalDateTime(BEIJING_ZONE).date
        assertTrue("落点必须是交易日：$date", TradingDay.isTradingDay(date, Market.SH))
    }

    @Test
    fun `长等待一定是正的，不会 0 或负数`() {
        listOf(
            at(2026, 12, 11, 15, 0),
            at(2026, 12, 12, 0, 0),
            at(2026, 12, 13, 3, 0),
        ).forEach { instant ->
            val d = cadenceOf(instant, "SH", "HK", "US")
            assertTrue("等待必须为正：$instant -> $d", d > Duration.ZERO)
        }
    }

    @Test
    fun `空自选回落到 3s（引擎此时不会启动循环）`() {
        assertEquals(
            AppConfig.POLL_INTERVAL,
            SessionAwareCadence.intervalFor(emptyList(), at(2026, 12, 12, 3, 0)),
        )
    }

    @Test
    fun `默认节律恒定 3s，不随时段变化`() {
        val fixed = fixedCadence()
        assertEquals(AppConfig.POLL_INTERVAL, fixed.intervalFor(emptyList(), at(2026, 12, 12, 3, 0)))
        assertEquals(
            AppConfig.POLL_INTERVAL,
            fixed.intervalFor(listOf(StockConfig("600519", "贵州茅台", "SH")), at(2026, 12, 12, 3, 0)),
        )
    }
}
