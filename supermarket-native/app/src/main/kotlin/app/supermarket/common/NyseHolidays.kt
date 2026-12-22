package app.supermarket.common

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus

/**
 * NYSE 全日 / 半日休市规则（纯本地计算，**零网络**）。
 *
 * 为什么美股不用第三方日历（Nager）：它的 US 表含 Columbus Day / Veterans Day /
 * Lincoln's Birthday 这些**非 NYSE 假日**，还会把 2027-12-31 误标成 New Year 补休——
 * NYSE 规则是「元旦逢周六不提前休市，12/31 照常开市」。与其写一堆剔除补丁，不如
 * 直接按 NYSE 公布的规则算：年份任意、离线可用、没有第三方可用性风险。
 *
 * 规则（2026-12-22 与内置 `usDays` / `usHalfDays` 逐条核对通过，见 `NyseHolidaysTest`）：
 *
 * | 节日 | 规则 |
 * | --- | --- |
 * | New Year's Day | 1/1；周日 → 顺延周一；**周六 → 不补休** |
 * | Martin Luther King, Jr. Day | 1 月第 3 个周一 |
 * | Washington's Birthday | 2 月第 3 个周一 |
 * | Good Friday | 复活节前的星期五（匿名格里高利算法算 Easter） |
 * | Memorial Day | 5 月最后一个周一 |
 * | Juneteenth | 6/19；周六 → 周五，周日 → 周一 |
 * | Independence Day | 7/4；周六 → 周五，周日 → 周一 |
 * | Labor Day | 9 月第 1 个周一 |
 * | Thanksgiving | 11 月第 4 个周四 |
 * | Christmas | 12/25；周六 → 周五，周日 → 周一 |
 *
 * 半日市（13:00 ET 收盘）：感恩节次日；12/24（工作日且非全天休市；12/25 逢周六时
 * 12/24 已是全天休市，不再重复算半日）。
 *
 * ⚠️ 局限：交易所**临时公告**（国葬、极端天气、技术故障等临时休市 / 临时半日市）
 * 规则算不出来，也拿不到——遇到时只能按交易日处理（界面显示「交易中」但无行情，
 * 报价停留在旧价）。这是静态规则法的天花板，已在 `docs/AUTO-HOLIDAY-UPDATE-2026-12-22.md` 注明。
 */
object NyseHolidays {

    /** 某年的全天休市键表（只含工作日，升序）。 */
    fun fullDays(year: Int): Set<Int> {
        val days = mutableListOf<LocalDate>()
        // New Year's Day：周日顺延周一；周六不补休（12/31 照常开市）
        val newYear = LocalDate(year, 1, 1)
        when (newYear.dayOfWeek) {
            DayOfWeek.SATURDAY -> Unit
            DayOfWeek.SUNDAY -> days += newYear.plus(1, DateTimeUnit.DAY)
            else -> days += newYear
        }
        days += nthWeekday(year, 1, DayOfWeek.MONDAY, 3) // MLK
        days += nthWeekday(year, 2, DayOfWeek.MONDAY, 3) // Washington's Birthday
        days += easterSunday(year).plus(-2, DateTimeUnit.DAY) // Good Friday
        days += lastWeekday(year, 5, DayOfWeek.MONDAY) // Memorial Day
        days += observedNearestWeekday(LocalDate(year, 6, 19)) // Juneteenth
        days += observedNearestWeekday(LocalDate(year, 7, 4)) // Independence Day
        days += nthWeekday(year, 9, DayOfWeek.MONDAY, 1) // Labor Day
        days += thanksgiving(year)
        days += observedNearestWeekday(LocalDate(year, 12, 25)) // Christmas
        return days
            .filterNot { TradingDay.isWeekend(it) }
            .map { MarketHolidays.keyOf(it) }
            .toSortedSet()
    }

    /** 某年的半日市键表：感恩节次日 + 12/24（工作日且非全天休市）。 */
    fun halfDays(year: Int, fullDays: Set<Int> = fullDays(year)): Set<Int> {
        val out = sortedSetOf<Int>()
        fun consider(date: LocalDate) {
            if (TradingDay.isWeekend(date)) return
            val key = MarketHolidays.keyOf(date)
            if (key !in fullDays) out += key
        }
        consider(thanksgiving(year).plus(1, DateTimeUnit.DAY))
        consider(LocalDate(year, 12, 24))
        return out
    }

    /** 复活节主日（匿名格里高利算法 Meeus/Jones/Butcher）。 */
    internal fun easterSunday(year: Int): LocalDate {
        val a = year % 19
        val b = year / 100
        val c = year % 100
        val d = b / 4
        val e = b % 4
        val f = (b + 8) / 25
        val g = (b - f + 1) / 3
        val h = (19 * a + b - d - g + 15) % 30
        val i = c / 4
        val k = c % 4
        val l = (32 + 2 * e + 2 * i - h - k) % 7
        val m = (a + 11 * h + 22 * l) / 451
        val month = (h + l - 7 * m + 114) / 31
        val day = (h + l - 7 * m + 114) % 31 + 1
        return LocalDate(year, month, day)
    }

    private fun thanksgiving(year: Int): LocalDate =
        nthWeekday(year, 11, DayOfWeek.THURSDAY, 4)

    /** 第 [n] 个 [dayOfWeek]（n 从 1 起）。 */
    private fun nthWeekday(year: Int, month: Int, dayOfWeek: DayOfWeek, n: Int): LocalDate {
        val first = LocalDate(year, month, 1)
        val offset = (dayOfWeek.ordinal - first.dayOfWeek.ordinal + 7) % 7
        return first.plus(offset + 7 * (n - 1), DateTimeUnit.DAY)
    }

    /** 某月最后一个 [dayOfWeek]。 */
    private fun lastWeekday(year: Int, month: Int, dayOfWeek: DayOfWeek): LocalDate {
        val nextMonthFirst = LocalDate(year, month, 1).plus(1, DateTimeUnit.MONTH)
        val last = nextMonthFirst.plus(-1, DateTimeUnit.DAY)
        val offset = (last.dayOfWeek.ordinal - dayOfWeek.ordinal + 7) % 7
        return last.plus(-offset, DateTimeUnit.DAY)
    }

    /** 周末顺延：周六 → 周五、周日 → 周一、工作日原样（Juneteenth / 独立日 / 圣诞）。 */
    private fun observedNearestWeekday(date: LocalDate): LocalDate = when (date.dayOfWeek) {
        DayOfWeek.SATURDAY -> date.plus(-1, DateTimeUnit.DAY)
        DayOfWeek.SUNDAY -> date.plus(1, DateTimeUnit.DAY)
        else -> date
    }
}