package app.supermarket.source

import app.supermarket.common.HolidayRules
import app.supermarket.common.Market
import app.supermarket.common.MarketHolidays
import app.supermarket.common.TradingDay
import app.supermarket.net.requireHttps
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import java.net.URI

/**
 * 一次「年度节假日」报文解析的结果（纯函数，零 I/O）。
 */
sealed interface HolidayYearParse {
    /**
     * 解析成功且通过 [HolidayRules] 校验。
     * @param full 全天休市键（升序、去重、只含工作日）
     * @param half 半日市键（升序、去重、只含工作日，且与 [full] 不重叠）
     */
    data class Ok(val full: Set<Int>, val half: Set<Int> = emptySet()) : HolidayYearParse

    /** 数据源正常应答，但该年数据**尚未发布**（空表）——不得当成功写入缓存。 */
    data object NotPublished : HolidayYearParse

    /** 报文畸形 / 字段漂移 / 数量不在可信区间——整份拒收。 */
    data class Invalid(val reason: String) : HolidayYearParse
}

/**
 * 动态节假日的数据源协议（纯解析，无网络、无状态）。
 *
 * 两个源都实测过 OkHttp 语义（`OkHttpGet` 关闭了重定向跟随，必须直达 200）：
 *
 * | 市场 | 源 | 地址 | 说明 |
 * | --- | --- | --- | --- |
 * | A 股（SH/SZ 共用） | timor.tech | `https://timor.tech/api/holiday/year/{year}` | 返回 `{"code":0,"holiday":{"MM-DD":{"holiday":true,"date":"YYYY-MM-DD",...}}}`；`holiday:false` 是调休补班，不是休市；`holiday:{}` = 国务院尚未公布 |
 * | 港股 | date.nager.at | `https://date.nager.at/api/v3/PublicHolidays/{year}/HK` | 返回 JSON 数组，每项 `{date, localName, name, ...}`；含周末条目（需过滤）；**不含半日市** |
 * | 美股 | 本地规则 | [app.supermarket.common.NyseHolidays] | 不走网络（Nager 的 US 数据混有非 NYSE 假日且补休规则不对） |
 *
 * ### 港股半日市推导（Nager 不给）
 *
 * 按港交所规则只推三天——**农历年初一前一天**、**12/24**、**12/31**——且只在
 * 「周一到周五 且 不是全天休市」时算半日：
 * - 农历年初一从 Nager 的 `localName`（`農曆年初一`）/ `name`（`Lunar New Year`）条目里找
 *   （该条目即使是周六也在数组里，所以 2027 这种「初一落在周六」的年份也能推出 2/05）；
 * - 12/24、12/31 直接按年构造；
 * - 找不到「年初一」条目时只跳过除夕半日（不整份拒收），全天表仍然可用。
 *
 * 实测对照（`HolidayWireTest` 钉死）：2026 / 2027 过滤周末后的全天表与内置
 * `hkDays` 逐条相等；推导出的半日市与内置 `hkHalfDays` 逐条相等。
 */
object HolidayWire {

    const val TIMOR_YEAR_PREFIX: String = "https://timor.tech/api/holiday/year/"
    const val NAGER_HOLIDAYS_PREFIX: String = "https://date.nager.at/api/v3/PublicHolidays/"

    /** A 股年度休市（Timor）URL。必须是 https，且直达 200（OkHttp 不跟重定向）。 */
    fun timorYearUri(year: Int): URI = requireHttps(URI("$TIMOR_YEAR_PREFIX$year"))

    /** 港股年度公众假期（Nager）URL；`country = "HK"`。 */
    fun nagerHolidaysUri(year: Int, country: String = "HK"): URI =
        requireHttps(URI("$NAGER_HOLIDAYS_PREFIX$year/$country"))

    /**
     * 解析 Timor `GET /api/holiday/year/{year}` 报文 → A 股（SH/SZ 共用）全天休市。
     *
     * - `code != 0` → Invalid；
     * - `holiday` 为空对象 → [HolidayYearParse.NotPublished]（2028 实测就是 `{}`）；
     * - 只取 `holiday == true`；`holiday == false` 是调休**补班**（要开市），跳过；
     * - 过滤周末；日期必须属于 [year] 且真实存在；
     * - 过滤后数量须落在 [HolidayRules] 的 A 股区间内。
     */
    fun parseTimorA(year: Int, raw: String): HolidayYearParse {
        val root = runCatching { json.parseToJsonElement(raw) }.getOrNull() as? JsonObject
            ?: return HolidayYearParse.Invalid("timor: 不是 JSON 对象")
        val code = (root["code"] as? JsonPrimitive)?.intOrNull
        if (code != 0) return HolidayYearParse.Invalid("timor: code=${(root["code"] as? JsonPrimitive)?.contentOrNull}")
        val holiday = root["holiday"] as? JsonObject
            ?: return HolidayYearParse.Invalid("timor: 缺少 holiday 对象")
        if (holiday.isEmpty()) return HolidayYearParse.NotPublished

        val days = sortedSetOf<Int>()
        for ((_, value) in holiday) {
            val entry = value as? JsonObject
                ?: return HolidayYearParse.Invalid("timor: holiday 条目不是对象")
            val isHoliday = (entry["holiday"] as? JsonPrimitive)?.booleanOrNull
                ?: return HolidayYearParse.Invalid("timor: 条目缺少 holiday 布尔值")
            if (!isHoliday) continue
            val dateText = (entry["date"] as? JsonPrimitive)?.contentOrNull
                ?: return HolidayYearParse.Invalid("timor: 节假日条目缺少 date")
            val date = parseIsoDate(dateText)
                ?: return HolidayYearParse.Invalid("timor: 非法日期 $dateText")
            if (date.year != year) return HolidayYearParse.Invalid("timor: 日期 $dateText 不属于 $year 年")
            if (TradingDay.isWeekend(date)) continue
            days += MarketHolidays.keyOf(date)
        }
        val keys = days.toList()
        HolidayRules.validateFullDays(Market.SH, year, keys)?.let {
            return HolidayYearParse.Invalid("timor: $it")
        }
        return HolidayYearParse.Ok(full = days)
    }

    /**
     * 解析 Nager `GET /api/v3/PublicHolidays/{year}/HK` 报文 → 港股全天 + 推导半日市。
     *
     * - 空数组 → [HolidayYearParse.NotPublished]；
     * - 每一项必须带合法 `date` 且属于 [year]；过滤周末；
     * - 全天表数量须落在 [HolidayRules] 的港股区间内；
     * - 半日市按 [deriveHkHalfDays] 推导并校验（上限 3、不得与全天重叠）。
     */
    fun parseNagerHk(year: Int, raw: String): HolidayYearParse {
        val root = runCatching { json.parseToJsonElement(raw) }.getOrNull() as? JsonArray
            ?: return HolidayYearParse.Invalid("nager: 不是 JSON 数组")
        if (root.isEmpty()) return HolidayYearParse.NotPublished

        val full = sortedSetOf<Int>()
        var lunarNewYear: LocalDate? = null
        for (el in root) {
            val entry = el as? JsonObject
                ?: return HolidayYearParse.Invalid("nager: 条目不是对象")
            val dateText = (entry["date"] as? JsonPrimitive)?.contentOrNull
                ?: return HolidayYearParse.Invalid("nager: 条目缺少 date")
            val date = parseIsoDate(dateText)
                ?: return HolidayYearParse.Invalid("nager: 非法日期 $dateText")
            if (date.year != year) return HolidayYearParse.Invalid("nager: 日期 $dateText 不属于 $year 年")
            val localName = (entry["localName"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val name = (entry["name"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            if (localName.contains("年初一") || name == "Lunar New Year") lunarNewYear = date
            if (TradingDay.isWeekend(date)) continue
            full += MarketHolidays.keyOf(date)
        }
        val fullKeys = full.toList()
        HolidayRules.validateFullDays(Market.HK, year, fullKeys)?.let {
            return HolidayYearParse.Invalid("nager: $it")
        }
        val half = deriveHkHalfDays(year, full, lunarNewYear)
        HolidayRules.validateHalfDays(Market.HK, year, half.toList(), fullKeys)?.let {
            return HolidayYearParse.Invalid("nager: $it")
        }
        return HolidayYearParse.Ok(full = full, half = half)
    }

    /**
     * 港股半日市推导：农历年初一前一天、12/24、12/31 —— 只取「工作日、且不是全天休市」。
     * 结果升序去重。
     */
    internal fun deriveHkHalfDays(
        year: Int,
        fullDays: Set<Int>,
        lunarNewYear: LocalDate?,
    ): Set<Int> {
        val out = sortedSetOf<Int>()
        fun consider(date: LocalDate) {
            // 年初一在 1/1 时「前一天」落在上一年，不属于本年度表
            if (date.year != year) return
            if (TradingDay.isWeekend(date)) return
            val key = MarketHolidays.keyOf(date)
            if (key !in fullDays) out += key
        }
        lunarNewYear?.let { consider(it.plus(-1, DateTimeUnit.DAY)) }
        consider(LocalDate(year, 12, 24))
        consider(LocalDate(year, 12, 31))
        return out
    }

    private fun parseIsoDate(text: String): LocalDate? =
        try {
            LocalDate.parse(text.trim())
        } catch (_: Exception) {
            null
        }

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }
}