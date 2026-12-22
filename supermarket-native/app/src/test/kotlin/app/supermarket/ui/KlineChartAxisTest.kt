package app.supermarket.ui

import app.supermarket.model.IntradayPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 走势图坐标轴（W39）。
 *
 * 这组用例守的是「横轴不许说谎」：标签上的时间必须和数据落在同一个位置。
 * 之前分时按点数均分、标签一个没画，图上既有没标注的横线，也说不清那条线
 * 走到几点。
 */
class KlineChartAxisTest {

    private fun point(time: String, price: Double = 10.0) =
        IntradayPoint(time = time, price = price, volume = 1.0, avgPrice = price)

    @Test
    fun minuteOfDayParsesClock() {
        assertEquals(570, minuteOfDay("09:30"))
        assertEquals(690, minuteOfDay("11:30"))
        assertEquals(780, minuteOfDay("13:00"))
        assertEquals(570, minuteOfDay("09:30:00"))
        assertEquals(570, minuteOfDay(" 09:30 "))
    }

    @Test
    fun minuteOfDayIgnoresDatePrefix() {
        assertEquals(570, minuteOfDay("2026-12-15 09:30"))
        assertEquals(900, minuteOfDay("2026-12-15T15:00:00"))
        assertEquals("10:30", clockLabel("2026-12-15 10:30:00"))
    }

    @Test
    fun minuteOfDayRejectsGarbage() {
        assertNull(minuteOfDay(""))
        assertNull(minuteOfDay("930"))
        assertNull(minuteOfDay("25:00"))
        assertNull(minuteOfDay("09:70"))
        assertNull(minuteOfDay("abcde"))
    }

    @Test
    fun fullDayCollapsesLunch() {
        val points = listOf(
            point("09:30"), point("10:30"), point("11:30"),
            point("13:00"), point("14:00"), point("15:00"),
        )
        val f = intradayFractions(points)
        assertEquals(0f, f.first(), 1e-4f)
        assertEquals(1f, f.last(), 1e-4f)
        // 11:30 与 13:00 折叠到同一个 x（全天 240 分钟的中点）
        assertEquals(0.5f, f[2], 1e-4f)
        assertEquals(0.5f, f[3], 1e-4f)
        // 10:30 = 交易第 60 分钟 / 240 = 0.25
        assertEquals(0.25f, f[1], 1e-4f)
    }

    @Test
    fun morningOnlyStopsAtNoonInsteadOfStretching() {
        // §47：09:30–09:57 只能占整天横轴的左 11%，不能把上午这点数据拉满整宽
        val points = listOf(point("09:30"), point("10:30"), point("11:30"))
        val f = intradayFractions(points)
        assertEquals(0f, f.first(), 1e-4f)
        assertEquals(0.25f, f[1], 1e-4f)
        assertEquals(0.5f, f[2], 1e-4f)
    }

    @Test
    fun earlyMorningLineStaysNearLeftEdge() {
        // 截图那一刻：09:31 → 09:57，只该走到 (597-570)/240 ≈ 0.11
        val points = listOf(point("09:30"), point("09:44"), point("09:57"))
        val f = intradayFractions(points)
        assertEquals(0f, f.first(), 1e-4f)
        assertEquals(14f / 240f, f[1], 1e-4f)
        assertEquals(27f / 240f, f[2], 1e-4f)
    }

    @Test
    fun hongKongSessionEndsAtFour() {
        // 最晚点过了 15:00 → 港股时段 09:30–12:00 / 13:00–16:00（共 330 分钟）
        val points = listOf(point("09:30"), point("12:00"), point("13:00"), point("16:00"))
        val f = intradayFractions(points)
        assertEquals(0f, f.first(), 1e-4f)
        assertEquals(150f / 330f, f[1], 1e-4f)
        assertEquals(150f / 330f, f[2], 1e-4f)
        assertEquals(1f, f.last(), 1e-4f)
    }

    @Test
    fun unparsableTimesFallBackToEvenSpacing() {
        val points = listOf(point("—"), point("—"), point("—"))
        val f = intradayFractions(points)
        assertEquals(listOf(0f, 0.5f, 1f), f)
    }

    @Test
    fun intradayLabelsAreFixedFullDay() {
        // 标签写的是「一天」的框架：09:30 / 11:30 / 15:00，不跟着数据走到哪儿改到哪儿
        val morningOnly = listOf(point("09:30"), point("10:30"), point("11:30"))
        val labels = intradayTimeLabels(morningOnly)
        assertEquals(listOf(0f, 0.5f, 1f), labels.map { it.first })
        assertEquals(listOf("09:30", "11:30", "15:00"), labels.map { it.second })

        val hk = listOf(point("09:30"), point("12:00"), point("16:00"))
        val hkLabels = intradayTimeLabels(hk)
        assertEquals(listOf("09:30", "12:00", "16:00"), hkLabels.map { it.second })
        assertEquals(150f / 330f, hkLabels[1].first, 1e-4f)
    }

    @Test
    fun singlePointSitsAtLeft() {
        assertEquals(listOf(0f), intradayFractions(listOf(point("09:30"))))
    }

    @Test
    fun axisDayTrimsToMonthDay() {
        assertEquals("12-05", axisDay("2026-12-05"))
        assertEquals("12-05", axisDay("20261205"))
        assertEquals("12-05", axisDay("2026-12-05 00:00"))
        assertEquals("2026", axisDay("2026"))
        assertEquals("", axisDay("  "))
    }

    @Test
    fun priceBoundsPadsAndProtectsPrevClose() {
        val (lo, hi) = priceBounds(19.80, 20.16, 20.04)
        assertTrue("上界要包住昨收", hi > 20.16)
        assertTrue("下界要低于最低价", lo < 19.80)
        // 昨收贴着上界时会被撑开，不会压在边框上
        assertTrue("昨收须落在区间内且不贴边", (hi - 20.16) > 0 && (hi - 20.04) > (hi - 20.16) * 0.5)

        val flat = priceBounds(20.0, 20.0, 20.0)
        assertTrue("全平也要有区间", flat.second > flat.first)
    }

    @Test
    fun percentLabelUsesPreviousClose() {
        // 截图里那组数：云铝 19.92 / 昨收 20.04
        assertEquals("-0.60%", percentLabel(20.04, 19.92))
        assertEquals("0.00%", percentLabel(20.04, 20.04))
        assertEquals("+1.28%", percentLabel(39.72, 40.23))
    }

    @Test
    fun percentLabelNeedsFrameOfReference() {
        assertNull("没有昨收就没有涨跌幅口径", percentLabel(0.0, 19.92))
        assertNull("没有现价也不编百分比", percentLabel(20.04, 0.0))
    }

    @Test
    fun cursorSnapsToNearestPoint() {
        val fractions = listOf(0f, 0.5f, 1f)
        assertEquals(1, nearestFractionIndex(fractions, 0.62f))
        assertEquals(0, nearestFractionIndex(fractions, 0.0f))
        assertEquals(2, nearestFractionIndex(fractions, 1.4f))
        assertNull(nearestFractionIndex(emptyList(), 0.3f))
    }
}