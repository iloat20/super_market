package app.supermarket.common

import kotlinx.datetime.DayOfWeek

/**
 * 动态节假日数据的**可信度校验**（纯函数）。
 *
 * 为什么需要它：自动更新把第三方报文直接落到一个会决定「今天是不是休市」的表上。
 * 半截报文（JSON 被截断、源只给了前几条）或字段漂移（周末也塞进来、键编码错位）
 * 一旦进表，界面会静默地把节假日说成「交易中」、轮询也会在休市日空转——比没更新更糟。
 * 所以**不合格的报文整份拒收，绝不覆盖已有好数据**（见 `HolidayRepository`）。
 *
 * 数量区间（`built-in 2026 / 2027` 实测为锚）：
 *
 * | 市场 | 内置实测 | 下限 | 上限 | 说明 |
 * | --- | --- | --- | --- | --- |
 * | A 股（SH/SZ） | 17 / 18 | 14 | 24 | 春节/国庆落在周末会少 1–2 天；下限留 3 天余量，半截表（≤9）必被拒 |
 * | 港股 | 14 / 13 | 11 | 20 | 同上，留 2–3 天余量 |
 * | 美股 | 10 / 10 | 9 | 12 | NYSE 规则年 9–11 天（元旦逢周六不补休的年份少 1 天） |
 * | 半日市 | HK 3/3、US 2/1 | — | HK 3、US 2 | 只校验上限与不重叠 |
 */
object HolidayRules {

    private val MIN_FULL: Map<Market, Int> = mapOf(
        Market.SH to 14,
        Market.SZ to 14,
        Market.HK to 11,
        Market.US to 9,
    )

    private val MAX_FULL: Map<Market, Int> = mapOf(
        Market.SH to 24,
        Market.SZ to 24,
        Market.HK to 20,
        Market.US to 12,
    )

    private val MAX_HALF: Map<Market, Int> = mapOf(
        Market.SH to 0,
        Market.SZ to 0,
        Market.HK to 3,
        Market.US to 2,
    )

    fun minFullDays(market: Market): Int = MIN_FULL.getValue(market)

    fun maxFullDays(market: Market): Int = MAX_FULL.getValue(market)

    fun maxHalfDays(market: Market): Int = MAX_HALF.getValue(market)

    /**
     * 校验某市场某一年的「全天休市」键表。合法返回 `null`，否则返回一句原因。
     *
     * 校验项（顺序即报错优先级）：键表升序且去重 → 每个键属于 [year] →
     * 是真实存在的日历日（2/31 这类直接拒）→ 落在周一到周五 → 数量在 [min, max]。
     */
    fun validateFullDays(market: Market, year: Int, keys: List<Int>): String? {
        basicShape(year, keys)?.let { return it }
        val min = minFullDays(market)
        val max = maxFullDays(market)
        if (keys.size !in min..max) {
            return "$market $year 全天休市 ${keys.size} 天，不在可信区间 [$min, $max]"
        }
        return null
    }

    /**
     * 校验「半日市」键表（可为空；上限按市场；不得与同年的全天休市表重叠）。
     * 合法返回 `null`。
     */
    fun validateHalfDays(market: Market, year: Int, half: List<Int>, full: List<Int>): String? {
        basicShape(year, half)?.let { return it }
        val max = maxHalfDays(market)
        if (half.size > max) return "$market $year 半日市 ${half.size} 天，超过上限 $max"
        val overlap = half.firstOrNull { it in full }
        if (overlap != null) return "$market $year 半日市与全天休市重叠：$overlap"
        return null
    }

    private fun basicShape(year: Int, keys: List<Int>): String? {
        if (keys != keys.sorted() || keys.distinct().size != keys.size) return "键表必须升序且去重"
        for (key in keys) {
            if (key / 10000 != year) return "键 $key 不属于 $year 年"
            val date = try {
                MarketHolidays.dateOf(key)
            } catch (_: IllegalArgumentException) {
                return "键 $key 不是真实日期"
            }
            if (MarketHolidays.keyOf(date) != key) return "键 $key 与解码后的日期不一致"
            if (date.dayOfWeek == DayOfWeek.SATURDAY || date.dayOfWeek == DayOfWeek.SUNDAY) {
                return "键 $key 落在周末"
            }
        }
        return null
    }
}