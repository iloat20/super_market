package app.supermarket.ui

import app.supermarket.common.BEIJING_ZONE
import app.supermarket.model.IntradayPoint
import app.supermarket.model.Kline
import app.supermarket.model.Quote
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.toInstant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * 走势补丁的行为规格（W35 补齐）。
 *
 * 这两个函数此前**只有实现、没有调用方**，所以也没有测试：日 K 最后一根停在
 * 昨天、分时线尾最多滞后 60s，而头部价格一直在跳。把它们接回主路径的同时
 * 用这些断言钉住「同天覆盖 / 异天追加 / 更旧不补」三条边界。
 */
class QuoteDetailPatchTest {

    private fun beijing(y: Int, m: Int, d: Int, h: Int, min: Int): Long =
        LocalDateTime(y, m, d, h, min).toInstant(BEIJING_ZONE).toEpochMilliseconds()

    private fun quote(
        price: Double = 1700.0,
        open: Double = 1690.0,
        high: Double = 1710.0,
        low: Double = 1680.0,
        volume: Double = 1000.0,
        region: String = "SH",
        at: Long? = beijing(2026, 12, 11, 10, 30),
    ) = Quote(
        code = "600519",
        price = price,
        region = region,
        open = open,
        high = high,
        low = low,
        volume = volume,
        timestampMillis = at,
    )

    private fun bar(day: String, close: Double = 1695.0, high: Double = 1705.0, low: Double = 1682.0) =
        Kline(time = day, open = 1690.0, close = close, high = high, low = low, volume = 900.0)

    // ── 日 K ────────────────────────────────────────────────

    @Test
    fun `日线不含当日时追加今天这一根`() {
        val out = patchTodayBar(listOf(bar("2026-12-10")), quote())
        assertEquals(2, out.size)
        assertEquals("2026-12-11", out.last().time)
        assertEquals(1700.0, out.last().close, 1e-9)
        assertEquals(1690.0, out.last().open, 1e-9)
        assertEquals(1710.0, out.last().high, 1e-9)
        assertEquals(1680.0, out.last().low, 1e-9)
        assertEquals(1000.0, out.last().volume, 1e-9)
    }

    @Test
    fun `同日 bar 覆盖 close 与 volume，不追加第二根`() {
        val out = patchTodayBar(listOf(bar("2026-12-11")), quote())
        assertEquals(1, out.size)
        val last = out.single()
        assertEquals(1700.0, last.close, 1e-9)
        // 开盘价以 K 线为准（报价开盘价偶尔为 0）
        assertEquals(1690.0, last.open, 1e-9)
        // 最高/最低取并集：实时价可能已经越过 K 线快照的区间
        assertEquals(1710.0, last.high, 1e-9)
        assertEquals(1680.0, last.low, 1e-9)
    }

    @Test
    fun `前复权序列自带宽高，只刷 close`() {
        val out = patchTodayBar(listOf(bar("2026-12-11")), quote(), adjusted = true)
        val last = out.single()
        assertEquals(1700.0, last.close, 1e-9)
        assertEquals("前复权不能画出报价带来的假影线", 1705.0, last.high, 1e-9)
        assertEquals(1682.0, last.low, 1e-9)
    }

    @Test
    fun `更旧的报价不许倒着长一根`() {
        val bars = listOf(bar("2026-12-11"))
        val stale = quote(at = beijing(2026, 12, 10, 15, 0))
        assertSame(bars, patchTodayBar(bars, stale))
    }

    @Test
    fun `没有时间戳或没有价格时原样返回`() {
        val bars = listOf(bar("2026-12-10"))
        assertSame(bars, patchTodayBar(bars, quote(at = null)))
        assertSame(bars, patchTodayBar(bars, quote(price = 0.0)))
    }

    @Test
    fun `空序列补出唯一一根`() {
        val out = patchTodayBar(emptyList(), quote())
        assertEquals(1, out.size)
        assertEquals("2026-12-11", out.single().time)
    }

    @Test
    fun `美股按美东交易日算，不按北京日历日`() {
        // 北京 2026-12-11 03:00 = 美东 2026-12-10 14:00（盘中）
        val usQuote = quote(region = "US", at = beijing(2026, 12, 11, 3, 0))
        val out = patchTodayBar(listOf(bar("2026-12-09")), usQuote)
        assertEquals("2026-12-10", out.last().time)
    }

    // ── 分时 ────────────────────────────────────────────────

    private fun point(time: String, price: Double) = IntradayPoint(time = time, price = price)

    @Test
    fun `分时只改线尾，不改历史点`() {
        val points = listOf(point("09:31", 100.0), point("09:32", 101.0))
        val out = patchLatestPrice(points, quote(price = 105.0))
        assertEquals(2, out.size)
        assertEquals(100.0, out[0].price, 1e-9)
        assertEquals(105.0, out[1].price, 1e-9)
    }

    @Test
    fun `分时跨天不动（昨天收盘后打开不会画成今天的价）`() {
        val points = listOf(point("2026-12-10 15:00", 100.0))
        assertSame(points, patchLatestPrice(points, quote(price = 105.0)))
    }

    @Test
    fun `分时点位只有 HH-mm 时按同日处理`() {
        val points = listOf(point("09:31", 100.0), point("09:32", 101.0))
        val out = patchLatestPrice(points, quote(price = 106.0))
        assertEquals(106.0, out.last().price, 1e-9)
    }

    @Test
    fun `分时空序列或无效报价原样返回`() {
        val empty = emptyList<IntradayPoint>()
        assertSame(empty, patchLatestPrice(empty, quote()))
        val points = listOf(point("09:31", 100.0), point("09:32", 101.0))
        assertSame(points, patchLatestPrice(points, quote(price = 0.0)))
        assertSame(points, patchLatestPrice(points, quote(at = null)))
    }

    // ── 引用稳定（2026-12-22 性能：等值帧不许触发下游重组/重绘）──────────

    @Test
    fun `只有成交额与涨跌字段变化的帧，日线补丁原样返回同一列表`() {
        val first = patchTodayBar(listOf(bar("2026-12-11")), quote())
        val same = patchTodayBar(first, quote().copy(turnover = 9.9e9, changePercent = 6.66))
        assertSame("图表不进的字段变化不该重建列表", first, same)
    }

    @Test
    fun `价格或量变化的帧，日线补丁返回新列表`() {
        val first = patchTodayBar(listOf(bar("2026-12-11")), quote())
        val moved = patchTodayBar(first, quote(price = 1705.0))
        assertNotSame(first, moved)
        assertEquals(1705.0, moved.last().close, 1e-9)
    }

    @Test
    fun `分时尾价未变时原样返回同一列表`() {
        val points = listOf(point("09:31", 100.0), point("09:32", 105.0))
        assertSame(points, patchLatestPrice(points, quote(price = 105.0)))
        assertNotSame(points, patchLatestPrice(points, quote(price = 106.0)))
    }
}
