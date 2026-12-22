package app.supermarket.common

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 动态节假日 overlay + 报文校验（[HolidayRules]）的表结构不变量。
 *
 * 重点钉三件事：
 * 1. 内置 2026–2027 基线**永远不被 overlay 改写**（overlay 只收 `year > lastCoveredYear`）；
 * 2. SH/SZ 共用同一个 Set 实例（与内置表同一条编码决定），查询 / 覆盖口径一致；
 * 3. 校验器把「半截表 / 周末 / 假日期 / 乱序重复 / 超额 / 半日与全天重叠」全挡在门外，
 *    同时内置 2026/2027 表必须全部通过（证明阈值不是拍脑袋放的）。
 */
class HolidayOverlayTest {

    @After
    fun tearDown() {
        MarketHolidays.resetOverlay()
    }

    /** 生成 [count] 个连续工作日键（升序），从 [month]/[day] 起找。 */
    private fun weekdayKeys(
        year: Int,
        count: Int,
        month: Int = 1,
        day: Int = 3,
    ): List<Int> {
        val out = mutableListOf<Int>()
        var d = LocalDate(year, month, day)
        while (out.size < count) {
            if (!TradingDay.isWeekend(d)) out += MarketHolidays.keyOf(d)
            d = d.plus(1, DateTimeUnit.DAY)
        }
        return out
    }

    // ── overlay 规范化与查询 ─────────────────────────────────

    @Test
    fun `overlay never overrides built in years`() {
        val overlay = HolidayOverlay.of(
            fullDays = mapOf(
                Market.SH to setOf(20260217, 20271231, 20280103),
                Market.HK to setOf(20271231),
                Market.US to setOf(20271231),
            ),
            halfDays = mapOf(Market.HK to setOf(20260618, 20281226)),
        )
        // 2026/2027 的键被过滤掉（内置基线优先），只留 2028
        assertEquals(setOf(20280103), overlay.fullDays[Market.SH])
        assertEquals(setOf(20280103), overlay.fullDays[Market.SZ])
        assertSame(overlay.fullDays[Market.SH], overlay.fullDays[Market.SZ])
        assertNull(overlay.fullDays[Market.HK])
        assertNull(overlay.fullDays[Market.US])
        assertEquals(setOf(20281226), overlay.halfDays[Market.HK])
        // 内置表查询不受影响：2026-02-17 是 A 股春节（内置），2026-06-18 不在内置半日表里
        assertTrue(MarketHolidays.isClosedOn(LocalDate(2026, 2, 17), Market.SH))
        assertFalse(MarketHolidays.isHalfDayOn(LocalDate(2026, 6, 18), Market.HK))
        assertTrue(MarketHolidays.isHalfDayOn(LocalDate(2026, 12, 31), Market.HK))
        assertTrue(MarketHolidays.coversYear(2026))
        assertTrue(MarketHolidays.coversYear(2027))
    }

    @Test
    fun `empty overlay after filtering is the shared EMPTY instance`() {
        assertSame(HolidayOverlay.EMPTY, HolidayOverlay.of())
        assertSame(HolidayOverlay.EMPTY, HolidayOverlay.of(fullDays = mapOf(Market.SH to setOf(20260217))))
        assertTrue(HolidayOverlay.EMPTY.isEmpty)
        assertFalse(HolidayOverlay.EMPTY.coversYear(2028))
        assertTrue(HolidayOverlay.of(fullDays = mapOf(Market.SH to setOf(20280103))).isEmpty.not())
    }

    @Test
    fun `queries and coverage follow the overlay data`() {
        val overlay = HolidayOverlay.of(
            fullDays = mapOf(
                Market.SH to setOf(20280103, 20280104),
                Market.HK to setOf(20280126, 20280127),
                Market.US to setOf(20280117),
            ),
            halfDays = mapOf(
                Market.HK to setOf(20280125),
                Market.US to setOf(20281124),
            ),
        )
        assertTrue(overlay.covers(Market.SH, 2028))
        assertTrue(overlay.covers(Market.SZ, 2028))
        assertTrue(overlay.covers(Market.HK, 2028))
        assertTrue(overlay.covers(Market.US, 2028))
        assertFalse(overlay.covers(Market.SH, 2029))
        assertTrue(overlay.coversYear(2028))
        assertFalse(overlay.coversYear(2029))
        assertEquals(setOf(2028), overlay.years())

        assertTrue(overlay.isClosedOn(20280103, Market.SH))
        assertTrue(overlay.isClosedOn(20280103, Market.SZ))
        assertFalse(overlay.isClosedOn(20280105, Market.SH))
        assertTrue(overlay.isHalfDayOn(20280125, Market.HK))
        assertFalse(overlay.isHalfDayOn(20280126, Market.HK))
        assertTrue(overlay.isHalfDayOn(20281124, Market.US))

        // 少一个市场（没有 US）→ 不算整年覆盖
        val partial = HolidayOverlay.of(
            fullDays = mapOf(Market.SH to setOf(20280103), Market.HK to setOf(20280126)),
        )
        assertFalse(partial.coversYear(2028))

        // 只有 SZ 提供时也镜像成 SH/SZ 共用实例
        val szOnly = HolidayOverlay.of(fullDays = mapOf(Market.SZ to setOf(20280103)))
        assertSame(szOnly.fullDays[Market.SH], szOnly.fullDays[Market.SZ])
        assertTrue(szOnly.isClosedOn(20280103, Market.SH))
    }

    @Test
    fun `withMarketYear replaces only that market and year`() {
        val base = HolidayOverlay.of(
            fullDays = mapOf(
                Market.SH to setOf(20280103, 20280104),
                Market.HK to setOf(20280126),
            ),
            halfDays = mapOf(Market.HK to setOf(20280125)),
        )
        val next = base.withMarketYear(
            market = Market.HK,
            year = 2028,
            full = setOf(20280127, 20280128),
            half = setOf(20280124),
        )
        // HK 2028 被整体替换
        assertEquals(setOf(20280127, 20280128), next.fullDays[Market.HK])
        assertEquals(setOf(20280124), next.halfDays[Market.HK])
        // SH 2028 原样保留，且 SH/SZ 仍然共享
        assertEquals(setOf(20280103, 20280104), next.fullDays[Market.SH])
        assertSame(next.fullDays[Market.SH], next.fullDays[Market.SZ])
        // 原实例不变（不可变）
        assertEquals(setOf(20280126), base.fullDays[Market.HK])
        assertEquals(setOf(20280125), base.halfDays[Market.HK])

        // 加一个 2029 的 SH 表：不会动 2028 的 SH，SZ 同步镜像
        val with2029 = next.withMarketYear(
            market = Market.SH,
            year = 2029,
            full = setOf(20290102),
            half = emptySet(),
        )
        assertEquals(setOf(20280103, 20280104, 20290102), with2029.fullDays[Market.SH])
        assertSame(with2029.fullDays[Market.SH], with2029.fullDays[Market.SZ])
        assertEquals(setOf(2028, 2029), with2029.years())

        // 传空表 = 清掉该市场该年
        val cleared = next.withMarketYear(Market.HK, 2028, emptySet(), emptySet())
        assertNull(cleared.fullDays[Market.HK])
        assertNull(cleared.halfDays[Market.HK])
    }

    @Test
    fun `installOverlay swaps atomically and bumps revision only on real change`() {
        val rev0 = MarketHolidays.revision.value
        val a = HolidayOverlay.of(fullDays = mapOf(Market.SH to setOf(20280103)))
        val b = HolidayOverlay.of(fullDays = mapOf(Market.SH to setOf(20280104)))

        assertTrue(MarketHolidays.installOverlay(a))
        assertEquals(rev0 + 1, MarketHolidays.revision.value)
        assertSame(a, MarketHolidays.overlay)
        assertTrue(MarketHolidays.isClosedOn(LocalDate(2028, 1, 3), Market.SH))

        // 等值 overlay：不替换、不递增版本
        assertFalse(MarketHolidays.installOverlay(HolidayOverlay.of(fullDays = mapOf(Market.SH to setOf(20280103)))))
        assertEquals(rev0 + 1, MarketHolidays.revision.value)

        assertTrue(MarketHolidays.installOverlay(b))
        assertEquals(rev0 + 2, MarketHolidays.revision.value)
        assertFalse(MarketHolidays.isClosedOn(LocalDate(2028, 1, 3), Market.SH))
        assertTrue(MarketHolidays.isClosedOn(LocalDate(2028, 1, 4), Market.SH))

        MarketHolidays.resetOverlay()
        assertEquals(rev0 + 3, MarketHolidays.revision.value)
        assertSame(HolidayOverlay.EMPTY, MarketHolidays.overlay)
        assertFalse(MarketHolidays.coversYear(2028))
    }

    @Test
    fun `overlay changes flow through MarketHolidays queries for all markets`() {
        val overlay = HolidayOverlay.of(
            fullDays = mapOf(
                Market.SH to setOf(20280103),
                Market.HK to setOf(20280126),
                Market.US to setOf(20280117),
            ),
            halfDays = mapOf(Market.HK to setOf(20280125), Market.US to setOf(20281124)),
        )
        try {
            MarketHolidays.installOverlay(overlay)
            assertTrue(MarketHolidays.coversYear(2028))
            assertTrue(MarketHolidays.isClosedOn(LocalDate(2028, 1, 3), Market.SH))
            assertTrue(MarketHolidays.isClosedOn(LocalDate(2028, 1, 3), Market.SZ))
            assertTrue(MarketHolidays.isClosedOn(LocalDate(2028, 1, 26), Market.HK))
            assertTrue(MarketHolidays.isHalfDayOn(LocalDate(2028, 1, 25), Market.HK))
            assertTrue(MarketHolidays.isClosedOn(LocalDate(2028, 1, 17), Market.US))
            assertTrue(MarketHolidays.isHalfDayOn(LocalDate(2028, 11, 24), Market.US))
            // 未知市场归组在 Market.fromRegion 已落回 SH，与 overlay 无关：口径仍一致
            assertTrue(MarketHolidays.isClosedOn(LocalDate(2028, 1, 3), Market.fromRegion("")))
            assertTrue(MarketHolidays.isClosedOn(LocalDate(2028, 1, 3), Market.fromRegion("UNKNOWN")))
            assertFalse(MarketHolidays.isClosedOn(LocalDate(2028, 1, 4), Market.SH))
        } finally {
            MarketHolidays.resetOverlay()
        }
        // 复位后回到未覆盖（降级：按交易日）
        assertFalse(MarketHolidays.coversYear(2028))
        assertFalse(MarketHolidays.isClosedOn(LocalDate(2028, 1, 3), Market.SH))
    }

    // ── HolidayRules：内置表通过 + 阈值与形状校验 ────────────

    @Test
    fun `built in 2026 and 2027 tables pass the same validation`() {
        for (year in listOf(2026, 2027)) {
            for (market in listOf(Market.SH, Market.SZ, Market.HK, Market.US)) {
                val full = MarketHolidays.byMarket.getValue(market).filter { it / 10000 == year }.sorted()
                assertNull(
                    "$market $year 内置全天表没通过校验",
                    HolidayRules.validateFullDays(market, year, full),
                )
                val half = MarketHolidays.halfDays[market].orEmpty().filter { it / 10000 == year }.sorted()
                assertNull(
                    "$market $year 内置半日表没通过校验",
                    HolidayRules.validateHalfDays(market, year, half, full),
                )
            }
        }
    }

    @Test
    fun `thresholds are anchored on the built in sizes with margin`() {
        fun builtInFull(market: Market, year: Int) =
            MarketHolidays.byMarket.getValue(market).count { it / 10000 == year }
        fun builtInHalf(market: Market, year: Int) =
            MarketHolidays.halfDays[market].orEmpty().count { it / 10000 == year }

        // 下限低于内置实测最小值（留年度波动余量），上限高于内置最大值
        for (market in listOf(Market.SH, Market.HK, Market.US)) {
            for (year in listOf(2026, 2027)) {
                val n = builtInFull(market, year)
                assertTrue("$market $year 实测 $n 天，下限必须低于它", HolidayRules.minFullDays(market) < n)
                assertTrue("$market $year 实测 $n 天，上限必须高于它", HolidayRules.maxFullDays(market) > n)
                assertTrue(builtInHalf(market, year) <= HolidayRules.maxHalfDays(market))
            }
        }
        // 文档里写的具体数值
        assertEquals(14, HolidayRules.minFullDays(Market.SH))
        assertEquals(14, HolidayRules.minFullDays(Market.SZ))
        assertEquals(11, HolidayRules.minFullDays(Market.HK))
        assertEquals(9, HolidayRules.minFullDays(Market.US))
        assertEquals(24, HolidayRules.maxFullDays(Market.SH))
        assertEquals(20, HolidayRules.maxFullDays(Market.HK))
        assertEquals(12, HolidayRules.maxFullDays(Market.US))
        assertEquals(3, HolidayRules.maxHalfDays(Market.HK))
        assertEquals(2, HolidayRules.maxHalfDays(Market.US))
        assertEquals(0, HolidayRules.maxHalfDays(Market.SH))
    }

    @Test
    fun `valid synthetic 2028 tables pass`() {
        val sh = weekdayKeys(2028, 16)
        assertNull(HolidayRules.validateFullDays(Market.SH, 2028, sh))
        assertNull(HolidayRules.validateFullDays(Market.SZ, 2028, sh))
        val hk = weekdayKeys(2028, 13)
        assertNull(HolidayRules.validateFullDays(Market.HK, 2028, hk))
        val us = weekdayKeys(2028, 9)
        assertNull(HolidayRules.validateFullDays(Market.US, 2028, us))
        // 边界：刚好等于上下限都合法
        assertNull(HolidayRules.validateFullDays(Market.SH, 2028, weekdayKeys(2028, 14)))
        assertNull(HolidayRules.validateFullDays(Market.SH, 2028, weekdayKeys(2028, 24)))
        // 半日市合法（不与全天重叠）
        val hkHalf = weekdayKeys(2028, 2, month = 12, day = 24)
        assertNull(HolidayRules.validateHalfDays(Market.HK, 2028, hkHalf, hk))
    }

    @Test
    fun `malformed or short tables are rejected with a reason`() {
        // 空表 / 数量不足（半截报文）
        assertTrue(HolidayRules.validateFullDays(Market.SH, 2028, emptyList()) != null)
        assertTrue(HolidayRules.validateFullDays(Market.SH, 2028, weekdayKeys(2028, 13)) != null)
        assertTrue(HolidayRules.validateFullDays(Market.HK, 2028, weekdayKeys(2028, 10)) != null)
        assertTrue(HolidayRules.validateFullDays(Market.US, 2028, weekdayKeys(2028, 8)) != null)
        // 数量超上限（垃圾/重复灌入）
        assertTrue(HolidayRules.validateFullDays(Market.SH, 2028, weekdayKeys(2028, 25)) != null)
        assertTrue(HolidayRules.validateFullDays(Market.HK, 2028, weekdayKeys(2028, 21)) != null)
        assertTrue(HolidayRules.validateFullDays(Market.US, 2028, weekdayKeys(2028, 13)) != null)

        val valid = weekdayKeys(2028, 16)

        // 含周末（2028-01-01 周六）
        val withWeekend = (valid.dropLast(1) + 20280101).sorted()
        assertTrue(HolidayRules.validateFullDays(Market.SH, 2028, withWeekend)?.contains("周末") == true)

        // 不存在的日期（2/30）
        val badDate = (valid.dropLast(1) + 20280230).sorted()
        assertTrue(HolidayRules.validateFullDays(Market.SH, 2028, badDate)?.contains("真实日期") == true)

        // 不属于该年的键
        val wrongYear = (valid + 20270104).sorted()
        assertTrue(HolidayRules.validateFullDays(Market.SH, 2028, wrongYear)?.contains("不属于") == true)

        // 未升序 / 重复
        val unsorted = valid.reversed()
        assertTrue(HolidayRules.validateFullDays(Market.SH, 2028, unsorted)?.contains("升序") == true)
        val duplicated = (valid.dropLast(1) + valid.first()).sorted()
        assertTrue(HolidayRules.validateFullDays(Market.SH, 2028, duplicated)?.contains("去重") == true)

        // 半日市与全天重叠
        val halfOverlap = listOf(valid.first(), 20281226)
        val overlapMsg = HolidayRules.validateHalfDays(Market.HK, 2028, halfOverlap, valid)
        assertTrue("重叠必须报错：$overlapMsg", overlapMsg?.contains("重叠") == true)

        // 半日市超上限（US 最多 2 天）
        assertTrue(HolidayRules.validateHalfDays(Market.US, 2028, listOf(20280118, 20281124, 20281226), emptyList()) != null)
        // SH 不允许半日市
        assertTrue(HolidayRules.validateHalfDays(Market.SH, 2028, listOf(20280103), emptyList()) != null)
        // 半日市乱序
        assertTrue(HolidayRules.validateHalfDays(Market.HK, 2028, listOf(20281226, 20281224), emptyList()) != null)
    }
}