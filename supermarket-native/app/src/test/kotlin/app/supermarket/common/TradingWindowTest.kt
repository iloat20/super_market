package app.supermarket.common

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.toInstant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Instant

/**
 * 行情窗口（W36 新增的唯一「什么时候会跳价」定义）。
 *
 * 轮询节律与展示状态（`MarketSession.of`）都从这里取钟点；这份测试锁住的是
 * 「窗口 = 价格可能变的区间」：A 股含 09:15 集合竞价、港股含 09:00 与 16:00–16:10
 * 收市竞价、美股无午休但半日市 13:00 收盘。
 */
class TradingWindowTest {

    private fun at(y: Int, m: Int, d: Int, h: Int, min: Int, sec: Int = 0): Instant =
        LocalDateTime(y, m, d, h, min, sec).toInstant(BEIJING_ZONE)

    private fun t(h: Int, m: Int) = LocalTime(h, m)

    @Test
    fun `A 股两个窗口：09-15 到 11-30、13-00 到 15-00`() {
        assertEquals(
            listOf(t(9, 15) to t(11, 30), t(13, 0) to t(15, 0)),
            MarketSession.tradingWindows(LocalDate(2026, 12, 11), Market.SH),
        )
    }

    @Test
    fun `A 股法定节假日没有窗口`() {
        assertTrue(MarketSession.tradingWindows(LocalDate(2026, 10, 1), Market.SH).isEmpty())
        assertTrue(MarketSession.tradingWindows(LocalDate(2026, 12, 12), Market.SZ).isEmpty())
    }

    @Test
    fun `港股半日市只有一个窗口，到 12-10`() {
        assertEquals(
            listOf(t(9, 0) to t(12, 10)),
            MarketSession.tradingWindows(LocalDate(2026, 12, 24), Market.HK),
        )
    }

    @Test
    fun `美股半日市 13-00 收盘`() {
        assertEquals(
            listOf(t(9, 30) to t(13, 0)),
            MarketSession.tradingWindows(LocalDate(2026, 11, 27), Market.US),
        )
    }

    @Test
    fun `窗口左闭右开：开盘那一秒算场内，收盘那一秒不算`() {
        assertFalse(MarketSession.isInTradingWindow(at(2026, 12, 11, 9, 14, 59), Market.SH))
        assertTrue(MarketSession.isInTradingWindow(at(2026, 12, 11, 9, 15), Market.SH))
        assertTrue(MarketSession.isInTradingWindow(at(2026, 12, 11, 11, 29, 59), Market.SH))
        assertFalse(MarketSession.isInTradingWindow(at(2026, 12, 11, 11, 30), Market.SH))
        assertFalse(MarketSession.isInTradingWindow(at(2026, 12, 11, 12, 0), Market.SH))
        assertTrue(MarketSession.isInTradingWindow(at(2026, 12, 11, 13, 0), Market.SH))
        assertFalse(MarketSession.isInTradingWindow(at(2026, 12, 11, 15, 0), Market.SH))
    }

    @Test
    fun `港股 16-10 前收市竞价仍算场内`() {
        assertTrue(MarketSession.isInTradingWindow(at(2026, 12, 11, 16, 5), Market.HK))
        assertFalse(MarketSession.isInTradingWindow(at(2026, 12, 11, 16, 10), Market.HK))
    }

    @Test
    fun `午休时下一个窗口开始是今天 13-00`() {
        val next = MarketSession.nextWindowStart(at(2026, 12, 11, 12, 0), listOf(Market.SH))
        assertEquals(at(2026, 12, 11, 13, 0), next)
    }

    @Test
    fun `收盘后回看到今天的收盘，午休不算收盘`() {
        assertEquals(
            at(2026, 12, 11, 15, 0),
            MarketSession.lastCloseAtOrBefore(at(2026, 12, 11, 15, 30), listOf(Market.SH)),
        )
        // 午休：今天最后一个窗口 15:00 还没到，不能当成「刚收盘」
        assertNull(MarketSession.lastCloseAtOrBefore(at(2026, 12, 11, 12, 0), listOf(Market.SH)))
        assertNull(MarketSession.lastCloseAtOrBefore(at(2026, 12, 11, 9, 0), listOf(Market.SH)))
    }

    @Test
    fun `美股收盘后按美东日历回看，不按北京日历`() {
        // 北京 12-12 06:00 = 美东 12-11 17:00（周五收盘后一小时）。
        // 若按北京日历取「今天」（周六）会得到 null；按美东日历应回看到 16:00 ET
        // = 北京 12-12 05:00。
        assertEquals(
            at(2026, 12, 12, 5, 0),
            MarketSession.lastCloseAtOrBefore(at(2026, 12, 12, 6, 0), listOf(Market.US)),
        )
    }
}
