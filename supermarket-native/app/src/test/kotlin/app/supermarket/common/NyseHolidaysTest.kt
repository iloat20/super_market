package app.supermarket.common

import app.supermarket.feed.SessionAwareCadence
import app.supermarket.model.StockConfig
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.toInstant
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration.Companion.minutes

/**
 * NYSE 规则（[NyseHolidays]）+ overlay 接入时段状态机 / 交易日 / 下一窗口 / 节律。
 *
 * 为什么美股不用第三方日历：Nager 的 US 数据混有非 NYSE 假日（Columbus Day /
 * Veterans Day / Lincoln 等），且 2028 会把 2027-12-31 误标成 New Year 补休——
 * NYSE 规则是「元旦逢周六不提前休市」。这里用 2026/2027 内置表做逐条对照，
 * 并把 2028 的预期钉死（防规则实现悄悄漂移）。
 */
class NyseHolidaysTest {

    @After
    fun tearDown() {
        MarketHolidays.resetOverlay()
    }

    private fun builtInUsFull(year: Int): List<Int> =
        MarketHolidays.byMarket.getValue(Market.US).filter { it / 10000 == year }.sorted()

    private fun builtInUsHalf(year: Int): List<Int> =
        MarketHolidays.halfDays.getValue(Market.US).filter { it / 10000 == year }.sorted()

    @Test
    fun `rule output equals built in tables for 2026 and 2027 entry by entry`() {
        for (year in listOf(2026, 2027)) {
            val full = NyseHolidays.fullDays(year)
            val half = NyseHolidays.halfDays(year)
            assertEquals("US 全天 $year 必须与内置表逐条相等", builtInUsFull(year), full.toList())
            assertEquals("US 半日 $year 必须与内置表逐条相等", builtInUsHalf(year), half.toList())
            // 规则产物本身也必须通过动态数据校验（阈值不是为规则开后门）
            assertNull(HolidayRules.validateFullDays(Market.US, year, full.toList()))
            assertNull(HolidayRules.validateHalfDays(Market.US, year, half.toList(), full.toList()))
        }
    }

    @Test
    fun `2028 expectations are pinned`() {
        val full = NyseHolidays.fullDays(2028)
        val half = NyseHolidays.halfDays(2028)

        // 2028-01-01 是周六：元旦不补休，2027-12-31 照常开市（12 月预取次年时这一点很关键）
        assertEquals(
            listOf(
                20280117, // MLK（第 3 个周一）
                20280221, // Washington's Birthday（第 3 个周一）
                20280414, // Good Friday（Easter 4/16）
                20280529, // Memorial Day（5 月最后一个周一）
                20280619, // Juneteenth（周一）
                20280704, // Independence（周二）
                20280904, // Labor Day（9 月第 1 个周一）
                20281123, // Thanksgiving（11 月第 4 个周四）
                20281225, // Christmas（周一）
            ),
            full.toList(),
        )
        // 半日市：感恩节次日 11/24；12/24 是周日 → 不推半日市
        assertEquals(setOf(20281124), half)

        assertFalse("元旦逢周六不入表（周末不补休）", 20280101 in full)
        assertFalse("NYSE 不在 12/31 提前休市", 20271231 in full)
        assertTrue("2027-12-31 周五正常开市", TradingDay.isTradingDay(LocalDate(2027, 12, 31), Market.US))
        assertFalse(MarketHolidays.isClosedOn(LocalDate(2027, 12, 31), Market.US))
        assertTrue(20281123 in full)
        assertTrue(20281124 in half)
        assertFalse(20281224 in half)
        assertFalse(20281224 in full)

        // 全部是工作日；校验通过
        for (key in full + half) {
            assertFalse("$key 落在周末", TradingDay.isWeekend(MarketHolidays.dateOf(key)))
        }
        assertNull(HolidayRules.validateFullDays(Market.US, 2028, full.toList()))
        assertNull(HolidayRules.validateHalfDays(Market.US, 2028, half.toList(), full.toList()))
    }

    @Test
    fun `good friday comes from the gregorian easter computus`() {
        // 已知复活节主日（公历）：2026-04-05、2027-03-28、2028-04-16、2029-04-01
        assertEquals(LocalDate(2026, 4, 5), NyseHolidays.easterSunday(2026))
        assertEquals(LocalDate(2027, 3, 28), NyseHolidays.easterSunday(2027))
        assertEquals(LocalDate(2028, 4, 16), NyseHolidays.easterSunday(2028))
        assertEquals(LocalDate(2029, 4, 1), NyseHolidays.easterSunday(2029))
        // Good Friday = 复活节前两天
        assertTrue(20260403 in NyseHolidays.fullDays(2026))
        assertTrue(20270326 in NyseHolidays.fullDays(2027))
        assertTrue(20280414 in NyseHolidays.fullDays(2028))
    }

    @Test
    fun `weekend observation rules for juneteenth independence and christmas`() {
        // 2026：7/4 周六 → 提前到 7/3（周五）；6/19 周五原样；12/25 周五原样
        assertTrue(20260703 in NyseHolidays.fullDays(2026))
        assertFalse(20260704 in NyseHolidays.fullDays(2026))
        assertTrue(20260619 in NyseHolidays.fullDays(2026))
        assertTrue(20261225 in NyseHolidays.fullDays(2026))
        assertEquals(listOf(20261127, 20261224), NyseHolidays.halfDays(2026).toList())

        // 2027：7/4 周日 → 顺延 7/5；6/19 周六 → 提前 6/18；12/25 周六 → 提前 12/24（全天）
        // 于是 12/24 不再是半日市，半日市只剩感恩节次日 11/26
        assertTrue(20270705 in NyseHolidays.fullDays(2027))
        assertTrue(20270618 in NyseHolidays.fullDays(2027))
        assertTrue(20271224 in NyseHolidays.fullDays(2027))
        assertFalse(20271224 in NyseHolidays.halfDays(2027))
        assertEquals(listOf(20271126), NyseHolidays.halfDays(2027).toList())
        // 感恩节次日永远是半日市（11 月第 4 个周四 + 1 天）
        assertTrue(20271125 in NyseHolidays.fullDays(2027))
        assertTrue(20271126 in NyseHolidays.halfDays(2027))
    }

    @Test
    fun `overlay takes effect in MarketSession TradingDay nextWindowStart and cadence`() {
        val usFull = NyseHolidays.fullDays(2028)
        val usHalf = NyseHolidays.halfDays(2028)
        val overlay = HolidayOverlay.of(
            fullDays = mapOf(
                Market.SH to setOf(20280103), // 周一：动态 A 股节假日
                Market.HK to setOf(20280126),
                Market.US to usFull,
            ),
            halfDays = mapOf(
                Market.HK to setOf(20280125),
                Market.US to usHalf,
            ),
        )
        try {
            MarketHolidays.installOverlay(overlay)

            // ① 2028-01-03（周一）10:00 北京：A 股假期 → Rest.Holiday（不是「交易中」）
            val holidayMorning = LocalDateTime(2028, 1, 3, 10, 0).toInstant(BEIJING_ZONE)
            assertEquals(MarketSession.Rest.Holiday, MarketSession.of(holidayMorning, Market.SH))
            assertEquals(MarketSession.Rest.Holiday, MarketSession.of(holidayMorning, Market.SZ))
            assertFalse(TradingDay.isTradingDay(LocalDate(2028, 1, 3), Market.SH))
            assertFalse(TradingDay.isTradingDay(LocalDate(2028, 1, 3), Market.SZ))
            assertTrue(MarketSession.tradingWindows(LocalDate(2028, 1, 3), Market.SH).isEmpty())
            // 相邻的 1/4（周二）照常：不是整周休市
            assertEquals(
                MarketSession.Trading,
                MarketSession.of(LocalDateTime(2028, 1, 4, 10, 0).toInstant(BEIJING_ZONE), Market.SH),
            )

            // ② nextWindowStart 跳过 overlay 里的节假日：1/3 凌晨 → 1/4 09:15（北京）
            val from = LocalDateTime(2028, 1, 3, 0, 5).toInstant(BEIJING_ZONE)
            val expectedNext = LocalDateTime(2028, 1, 4, 9, 15).toInstant(BEIJING_ZONE)
            assertEquals(expectedNext, MarketSession.nextWindowStart(from, listOf(Market.SH)))

            // ③ 休市日 0 轮询：节律直接睡到下一窗口（不是 3s，也不是 30s 退避上限）
            val stock = StockConfig(code = "000651", name = "格力电器", region = "SZ")
            val wait = SessionAwareCadence.intervalFor(listOf(stock), holidayMorning)
            assertEquals(expectedNext - holidayMorning, wait)
            assertTrue("休市应睡长定时器（> 5 分钟）", wait > 5.minutes)

            // ④ 港股半日市：12:30 已收盘（12:10 收市竞价结束）
            val hkHalfNoon = LocalDateTime(2028, 1, 25, 12, 30).toInstant(BEIJING_ZONE)
            assertEquals(MarketSession.Closed, MarketSession.of(hkHalfNoon, Market.HK))
            // 同一天 10:00 仍交易中
            assertEquals(
                MarketSession.Trading,
                MarketSession.of(LocalDateTime(2028, 1, 25, 10, 0).toInstant(BEIJING_ZONE), Market.HK),
            )

            // ⑤ 美股：2028-01-17 MLK（北京 23:00 = 美东 10:00）→ Rest.Holiday
            val usHoliday = LocalDateTime(2028, 1, 17, 23, 0).toInstant(BEIJING_ZONE)
            assertEquals(MarketSession.Rest.Holiday, MarketSession.of(usHoliday, Market.US))
            // 感恩节次日半日市：美东 14:00（北京次日 03:00，冬令时 +13h）→ Closed（13:00 收盘）
            val usHalfAfternoon = LocalDateTime(2028, 11, 25, 3, 0).toInstant(BEIJING_ZONE) // ET 11/24 14:00
            assertEquals(MarketSession.Closed, MarketSession.of(usHalfAfternoon, Market.US))
        } finally {
            MarketHolidays.resetOverlay()
        }
    }
}