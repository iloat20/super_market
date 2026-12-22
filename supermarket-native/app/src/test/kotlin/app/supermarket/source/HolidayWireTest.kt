package app.supermarket.source

import app.supermarket.common.Market
import app.supermarket.common.MarketHolidays
import app.supermarket.common.TradingDay
import kotlinx.datetime.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 节假日数据源协议解析（[HolidayWire]）：真实报文样例 + 拒绝策略。
 *
 * 两个源都是 2026-12-22 用真实 HTTPS 请求抓下来的原文（见各常量注释）：
 * - timor.tech：A 股；2027 有数据（18 个工作日节假日 + 若干调休补班 + 周末），
 *   2028 返回 `{"code":0,"holiday":{}}`（国务院尚未公布 → **未发布**，不是「无节假日」）；
 * - date.nager.at：港股；2026/2027 过滤周末后与内置 HKEX 表逐条相等，半日市靠推导。
 *
 * 测试**不访问网络**：报文以常量内嵌。
 */
class HolidayWireTest {

    // ── 真实报文样例 ─────────────────────────────────────────

    /** `GET https://timor.tech/api/holiday/year/2027`（2026-12-22 抓取，原文 682 字节）。 */
    private val timor2027 = """{"code":0,"holiday":{"01-01":{"holiday":true,"name":"元旦","wage":3,"date":"2027-01-01","rest":21},"01-02":{"holiday":true,"name":"元旦","wage":2,"date":"2027-01-02","rest":1},"01-03":{"holiday":true,"name":"元旦","wage":2,"date":"2027-01-03","rest":1},"01-31":{"holiday":false,"name":"春节前补班","wage":1,"after":false,"target":"春节","date":"2027-01-31","rest":28},"02-05":{"holiday":true,"name":"除夕","wage":3,"date":"2027-02-05","rest":33},"02-06":{"holiday":true,"name":"初一","wage":3,"date":"2027-02-06","rest":1},"02-07":{"holiday":true,"name":"初二","wage":3,"date":"2027-02-07","rest":1},"02-08":{"holiday":true,"name":"初三","wage":3,"date":"2027-02-08"},"02-09":{"holiday":true,"name":"初四","wage":2,"date":"2027-02-09"},"02-10":{"holiday":true,"name":"初五","wage":2,"date":"2027-02-10"},"02-11":{"holiday":true,"name":"初六","wage":2,"date":"2027-02-11","rest":1},"02-12":{"holiday":true,"name":"初七","wage":2,"date":"2027-02-12","rest":1},"02-13":{"holiday":true,"name":"初八","wage":2,"date":"2027-02-13"},"02-14":{"holiday":false,"name":"春节后补班","wage":1,"after":true,"target":"春节","date":"2027-02-14"},"04-03":{"holiday":true,"name":"清明节","wage":2,"date":"2027-04-03","rest":41},"04-04":{"holiday":true,"name":"清明节","wage":2,"date":"2027-04-04"},"04-05":{"holiday":true,"name":"清明节","wage":3,"date":"2027-04-05"},"05-01":{"holiday":true,"name":"劳动节","wage":3,"date":"2027-05-01"},"05-02":{"holiday":true,"name":"劳动节","wage":3,"date":"2027-05-02"},"05-03":{"holiday":true,"name":"劳动节","wage":2,"date":"2027-05-03"},"05-04":{"holiday":true,"name":"劳动节","wage":2,"date":"2027-05-04"},"05-05":{"holiday":true,"name":"劳动节","wage":2,"date":"2027-05-05"},"05-08":{"holiday":false,"name":"劳动节后补班","wage":1,"after":true,"target":"劳动节","date":"2027-05-08"},"06-09":{"holiday":true,"name":"端午节","wage":3,"date":"2027-06-09"},"09-15":{"holiday":true,"name":"中秋节","wage":3,"date":"2027-09-15","rest":92},"09-26":{"holiday":false,"name":"国庆节前补班","wage":1,"after":false,"target":"国庆节","date":"2027-09-26","rest":6},"10-01":{"holiday":true,"name":"国庆节","wage":3,"date":"2027-10-01","rest":11},"10-02":{"holiday":true,"name":"国庆节","wage":3,"date":"2027-10-02"},"10-03":{"holiday":true,"name":"国庆节","wage":3,"date":"2027-10-03"},"10-04":{"holiday":true,"name":"国庆节","wage":2,"date":"2027-10-04"},"10-05":{"holiday":true,"name":"国庆节","wage":2,"date":"2027-10-05"},"10-06":{"holiday":true,"name":"国庆节","wage":2,"date":"2027-10-06"},"10-07":{"holiday":true,"name":"国庆节","wage":2,"date":"2027-10-07"},"10-09":{"holiday":false,"name":"国庆节后补班","wage":1,"after":true,"target":"国庆节","date":"2027-10-09"}}}"""

    /** `GET https://timor.tech/api/holiday/year/2028`（2026-12-22 抓取）：国务院未公布 → 空 map。 */
    private val timor2028 = """{"code":0,"holiday":{}}"""

    /** `GET https://date.nager.at/api/v3/PublicHolidays/2026/HK`（2026-12-22 抓取）。 */
    private val nager2026 = """[{"date":"2026-01-01","localName":"元旦新年","name":"New Year's Day","countryCode":"HK","fixed":false,"global":true,"counties":null,"launchYear":null,"types":["Public"]},{"date":"2026-02-17","localName":"農曆年初一","name":"Lunar New Year","countryCode":"HK","fixed":false,"global":true,"counties":null,"launchYear":null,"types":["Public"]},{"date":"2026-02-18","localName":"農曆年初二","name":"Second day of Lunar New Year","countryCode":"HK","fixed":false,"global":true,"counties":null,"launchYear":null,"types":["Public"]},{"date":"2026-02-19","localName":"農曆年初三","name":"Third day of Lunar New Year","countryCode":"HK","fixed":false,"global":true,"counties":null,"launchYear":null,"types":["Public"]},{"date":"2026-04-03","localName":"耶穌受難節","name":"Good Friday","countryCode":"HK","fixed":false,"global":true,"counties":null,"launchYear":null,"types":["Public"]},{"date":"2026-04-04","localName":"耶穌受難節翌日","name":"Holy Saturday","countryCode":"HK","fixed":false,"global":true,"counties":null,"launchYear":null,"types":["Public"]},{"date":"2026-04-06","localName":"清明節","name":"Ching Ming Festival","countryCode":"HK","fixed":false,"global":true,"counties":null,"launchYear":null,"types":["Public"]},{"date":"2026-04-07","localName":"復活節星期一","name":"Easter Monday","countryCode":"HK","fixed":false,"global":true,"counties":null,"launchYear":null,"types":["Public"]},{"date":"2026-05-01","localName":"勞動節","name":"Labour Day","countryCode":"HK","fixed":false,"global":true,"counties":null,"launchYear":null,"types":["Public"]},{"date":"2026-05-25","localName":"佛誕","name":"Buddha's Birthday","countryCode":"HK","fixed":false,"global":true,"counties":null,"launchYear":null,"types":["Public"]},{"date":"2026-06-19","localName":"端午節","name":"Dragon Boat Festival","countryCode":"HK","fixed":false,"global":true,"counties":null,"launchYear":null,"types":["Public"]},{"date":"2026-07-01","localName":"香港特別行政區成立紀念日","name":"Hong Kong Special Administrative Region Establishment Day","countryCode":"HK","fixed":false,"global":true,"counties":null,"launchYear":null,"types":["Public"]},{"date":"2026-09-26","localName":"中秋節翌日","name":"Day following the Mid-Autumn Festival","countryCode":"HK","fixed":false,"global":true,"counties":null,"launchYear":null,"types":["Public"]},{"date":"2026-10-01","localName":"中華人民共和國國慶日","name":"National Day","countryCode":"HK","fixed":false,"global":true,"counties":null,"launchYear":null,"types":["Public"]},{"date":"2026-10-19","localName":"重陽節","name":"Chung Yeung Festival","countryCode":"HK","fixed":false,"global":true,"counties":null,"launchYear":null,"types":["Public"]},{"date":"2026-12-25","localName":"聖誕節","name":"Christmas Day","countryCode":"HK","fixed":false,"global":true,"counties":null,"launchYear":null,"types":["Public"]},{"date":"2026-12-26","localName":"聖誕節翌日","name":"Boxing Day","countryCode":"HK","fixed":false,"global":true,"counties":null,"launchYear":null,"types":["Public"]}]"""

    /** `GET https://date.nager.at/api/v3/PublicHolidays/2027/HK`（2026-12-22 抓取）。 */
    private val nager2027 = """[{"date":"2027-01-01","localName":"元旦新年","name":"New Year's Day","countryCode":"HK","fixed":false,"global":true,"counties":null,"launchYear":null,"types":["Public"]},{"date":"2027-02-06","localName":"農曆年初一","name":"Lunar New Year","countryCode":"HK","fixed":false,"global":true,"counties":null,"launchYear":null,"types":["Public"]},{"date":"2027-02-08","localName":"農曆年初二","name":"Second day of Lunar New Year","countryCode":"HK","fixed":false,"global":true,"counties":null,"launchYear":null,"types":["Public"]},{"date":"2027-02-09","localName":"農曆年初三","name":"Third day of Lunar New Year","countryCode":"HK","fixed":false,"global":true,"counties":null,"launchYear":null,"types":["Public"]},{"date":"2027-03-26","localName":"耶穌受難節","name":"Good Friday","countryCode":"HK","fixed":false,"global":true,"counties":null,"launchYear":null,"types":["Public"]},{"date":"2027-03-27","localName":"耶穌受難節翌日","name":"Holy Saturday","countryCode":"HK","fixed":false,"global":true,"counties":null,"launchYear":null,"types":["Public"]},{"date":"2027-03-29","localName":"復活節星期一","name":"Easter Monday","countryCode":"HK","fixed":false,"global":true,"counties":null,"launchYear":null,"types":["Public"]},{"date":"2027-04-05","localName":"清明節","name":"Ching Ming Festival","countryCode":"HK","fixed":false,"global":true,"counties":null,"launchYear":null,"types":["Public"]},{"date":"2027-05-01","localName":"勞動節","name":"Labour Day","countryCode":"HK","fixed":false,"global":true,"counties":null,"launchYear":null,"types":["Public"]},{"date":"2027-05-13","localName":"佛誕","name":"Buddha's Birthday","countryCode":"HK","fixed":false,"global":true,"counties":null,"launchYear":null,"types":["Public"]},{"date":"2027-06-09","localName":"端午節","name":"Dragon Boat Festival","countryCode":"HK","fixed":false,"global":true,"counties":null,"launchYear":null,"types":["Public"]},{"date":"2027-07-01","localName":"香港特別行政區成立紀念日","name":"Hong Kong Special Administrative Region Establishment Day","countryCode":"HK","fixed":false,"global":true,"counties":null,"launchYear":null,"types":["Public"]},{"date":"2027-09-16","localName":"中秋節翌日","name":"Day following the Mid-Autumn Festival","countryCode":"HK","fixed":false,"global":true,"counties":null,"launchYear":null,"types":["Public"]},{"date":"2027-10-01","localName":"中華人民共和國國慶日","name":"National Day","countryCode":"HK","fixed":false,"global":true,"counties":null,"launchYear":null,"types":["Public"]},{"date":"2027-10-08","localName":"重陽節","name":"Chung Yeung Festival","countryCode":"HK","fixed":false,"global":true,"counties":null,"launchYear":null,"types":["Public"]},{"date":"2027-12-25","localName":"聖誕節","name":"Christmas Day","countryCode":"HK","fixed":false,"global":true,"counties":null,"launchYear":null,"types":["Public"]},{"date":"2027-12-27","localName":"聖誕節翌日","name":"Boxing Day","countryCode":"HK","fixed":false,"global":true,"counties":null,"launchYear":null,"types":["Public"]}]"""

    /** `GET https://date.nager.at/api/v3/PublicHolidays/2028/HK`（2026-12-22 抓取；Nager 已给出 2028 数据）。 */
    private val nager2028 = """[{"date":"2028-01-01","localName":"元旦新年","name":"New Year's Day","countryCode":"HK","fixed":false,"global":true,"counties":null,"launchYear":null,"types":["Public"]},{"date":"2028-01-26","localName":"農曆年初一","name":"Lunar New Year","countryCode":"HK","fixed":false,"global":true,"counties":null,"launchYear":null,"types":["Public"]},{"date":"2028-01-27","localName":"農曆年初二","name":"Second day of Lunar New Year","countryCode":"HK","fixed":false,"global":true,"counties":null,"launchYear":null,"types":["Public"]},{"date":"2028-01-28","localName":"農曆年初三","name":"Third day of Lunar New Year","countryCode":"HK","fixed":false,"global":true,"counties":null,"launchYear":null,"types":["Public"]},{"date":"2028-04-04","localName":"清明節","name":"Ching Ming Festival","countryCode":"HK","fixed":false,"global":true,"counties":null,"launchYear":null,"types":["Public"]},{"date":"2028-04-14","localName":"耶穌受難節","name":"Good Friday","countryCode":"HK","fixed":false,"global":true,"counties":null,"launchYear":null,"types":["Public"]},{"date":"2028-04-15","localName":"耶穌受難節翌日","name":"Holy Saturday","countryCode":"HK","fixed":false,"global":true,"counties":null,"launchYear":null,"types":["Public"]},{"date":"2028-04-17","localName":"復活節星期一","name":"Easter Monday","countryCode":"HK","fixed":false,"global":true,"counties":null,"launchYear":null,"types":["Public"]},{"date":"2028-05-01","localName":"勞動節","name":"Labour Day","countryCode":"HK","fixed":false,"global":true,"counties":null,"launchYear":null,"types":["Public"]},{"date":"2028-05-02","localName":"佛誕","name":"Buddha's Birthday","countryCode":"HK","fixed":false,"global":true,"counties":null,"launchYear":null,"types":["Public"]},{"date":"2028-05-29","localName":"端午節","name":"Dragon Boat Festival","countryCode":"HK","fixed":false,"global":true,"counties":null,"launchYear":null,"types":["Public"]},{"date":"2028-07-01","localName":"香港特別行政區成立紀念日","name":"Hong Kong Special Administrative Region Establishment Day","countryCode":"HK","fixed":false,"global":true,"counties":null,"launchYear":null,"types":["Public"]},{"date":"2028-10-02","localName":"中華人民共和國國慶日","name":"National Day","countryCode":"HK","fixed":false,"global":true,"counties":null,"launchYear":null,"types":["Public"]},{"date":"2028-10-04","localName":"中秋節翌日","name":"Day following the Mid-Autumn Festival","countryCode":"HK","fixed":false,"global":true,"counties":null,"launchYear":null,"types":["Public"]},{"date":"2028-10-26","localName":"重陽節","name":"Chung Yeung Festival","countryCode":"HK","fixed":false,"global":true,"counties":null,"launchYear":null,"types":["Public"]},{"date":"2028-12-25","localName":"聖誕節","name":"Christmas Day","countryCode":"HK","fixed":false,"global":true,"counties":null,"launchYear":null,"types":["Public"]},{"date":"2028-12-26","localName":"聖誕節翌日","name":"Boxing Day","countryCode":"HK","fixed":false,"global":true,"counties":null,"launchYear":null,"types":["Public"]}]"""

    private fun builtInFull(market: Market, year: Int): List<Int> =
        MarketHolidays.byMarket.getValue(market).filter { it / 10000 == year }.sorted()

    private fun builtInHalf(market: Market, year: Int): List<Int> =
        MarketHolidays.halfDays.getValue(market).orEmpty().filter { it / 10000 == year }.sorted()

    // ── A 股（timor.tech）────────────────────────────────────

    @Test
    fun `timor 2027 real payload parses to the built in A share table`() {
        val parsed = HolidayWire.parseTimorA(2027, timor2027)
        assertTrue("真实 2027 报文必须解析成功：$parsed", parsed is HolidayYearParse.Ok)
        parsed as HolidayYearParse.Ok
        assertEquals(builtInFull(Market.SH, 2027), parsed.full.toList())
        assertEquals("A 股没有半日市", emptySet<Int>(), parsed.half)
        // 调休补班（holiday:false）不是休市：它们都是周末上班日，既不在解析结果里，也不被日历当成休市
        for (workday in listOf(20270131, 20270214, 20270508, 20270926, 20271009)) {
            assertTrue("补班日 $workday 不该出现在休市表", workday !in parsed.full)
            assertTrue("$workday 是周末补班日", TradingDay.isWeekend(MarketHolidays.dateOf(workday)))
            assertFalse(
                "补班日 $workday 不是休市日",
                MarketHolidays.isClosedOn(MarketHolidays.dateOf(workday), Market.SH),
            )
        }
        // 周末（01-02/01-03 等）被过滤
        for (key in parsed.full) {
            assertTrue("$key 不该落在周末", !TradingDay.isWeekend(MarketHolidays.dateOf(key)))
        }
    }

    @Test
    fun `timor empty holiday map means not published`() {
        assertEquals(HolidayYearParse.NotPublished, HolidayWire.parseTimorA(2028, timor2028))
    }

    @Test
    fun `timor rejects error codes malformed and short payloads`() {
        fun isInvalid(raw: String, year: Int = 2027) = HolidayWire.parseTimorA(year, raw) as? HolidayYearParse.Invalid

        assertTrue(isInvalid("not json") != null)
        assertTrue(isInvalid("[]") != null)
        assertTrue(isInvalid("""{"code":-1,"holiday":{}}""")?.reason?.contains("code") == true)
        assertTrue(isInvalid("""{"code":0}""") != null) // 缺 holiday 对象
        assertTrue(isInvalid("""{"code":0,"holiday":{"01-01":123}}""") != null) // 条目不是对象
        assertTrue(isInvalid("""{"code":0,"holiday":{"01-01":{"date":"2027-01-01"}}}""") != null) // 缺 holiday 布尔
        assertTrue(isInvalid("""{"code":0,"holiday":{"01-01":{"holiday":true}}}""") != null) // 缺 date
        assertTrue(isInvalid("""{"code":0,"holiday":{"01-01":{"holiday":true,"date":"2027-02-30"}}}""") != null) // 假日期
        // 日期年份不符（把 2026 的日期塞进 2027 报文）
        assertTrue(
            isInvalid("""{"code":0,"holiday":{"01-01":{"holiday":true,"date":"2026-01-01"}}}""")?.reason
                ?.contains("不属于") == true,
        )
        // 只有周末：过滤后为空 → 无效
        val weekendOnly = """{"code":0,"holiday":{"01-02":{"holiday":true,"date":"2027-01-02"},"01-03":{"holiday":true,"date":"2027-01-03"}}}"""
        assertTrue(isInvalid(weekendOnly) != null)
        // 半截报文：只有 2 个工作日 → 数量低于 A 股下限 14
        val short = """{"code":0,"holiday":{"01-01":{"holiday":true,"date":"2027-01-01"},"01-04":{"holiday":true,"date":"2027-01-04"}}}"""
        assertTrue(isInvalid(short)?.reason?.contains("区间") == true)
    }

    // ── 港股（date.nager.at）─────────────────────────────────

    @Test
    fun `nager 2026 real payload matches the built in HK table and half days`() {
        val parsed = HolidayWire.parseNagerHk(2026, nager2026)
        assertTrue("真实 2026 报文必须解析成功：$parsed", parsed is HolidayYearParse.Ok)
        parsed as HolidayYearParse.Ok
        assertEquals(builtInFull(Market.HK, 2026), parsed.full.toList())
        assertEquals("推导半日市必须与内置 2026 半日表逐条相等", builtInHalf(Market.HK, 2026), parsed.half.toList())
        // 2026-09-26 是周六（中秋节翌日）→ 被过滤，不在表里
        assertTrue(20260926 !in parsed.full)
        // 2026-04-04 周六（受难节翌日）→ 被过滤；4/6、4/7 工作日保留
        assertTrue(20260404 !in parsed.full)
        assertTrue(20260406 in parsed.full && 20260407 in parsed.full)
    }

    @Test
    fun `nager 2027 real payload matches the built in HK table and half days`() {
        val parsed = HolidayWire.parseNagerHk(2027, nager2027)
        assertTrue("真实 2027 报文必须解析成功：$parsed", parsed is HolidayYearParse.Ok)
        parsed as HolidayYearParse.Ok
        assertEquals(builtInFull(Market.HK, 2027), parsed.full.toList())
        assertEquals("推导半日市必须与内置 2027 半日表逐条相等", builtInHalf(Market.HK, 2027), parsed.half.toList())
        // 农历年初一 2027-02-06 是周六（被过滤）→ 但它仍在报文里，半日市推导据此得到 2/5
        assertTrue(20270206 !in parsed.full)
        assertTrue(20270205 in parsed.half)
        // 12/24 是周五，不是全天休市；12/25 周六被过滤 → 12/24 推到半日；12/27 是全天
        assertTrue(20271224 in parsed.half)
        assertTrue(20271227 in parsed.full)
        assertTrue(20271231 in parsed.half)
    }

    @Test
    fun `nager 2028 real payload filters weekends and derives half days`() {
        val parsed = HolidayWire.parseNagerHk(2028, nager2028)
        assertTrue("真实 2028 报文必须解析成功：$parsed", parsed is HolidayYearParse.Ok)
        parsed as HolidayYearParse.Ok
        assertEquals(
            listOf(
                20280126, 20280127, 20280128, // 农历年初一~初三（周三~周五）
                20280404, 20280414, 20280417, // 清明、受难节、复活节星期一
                20280501, 20280502, 20280529, // 劳动节、佛诞、端午
                20281002, 20281004, 20281026, // 国庆、中秋翌日、重阳
                20281225, 20281226, // 圣诞、圣诞翌日
            ),
            parsed.full.toList(),
        )
        // 2028-01-01、2028-07-01、2028-04-15 都是周六 → 过滤
        assertTrue(20280101 !in parsed.full)
        assertTrue(20280701 !in parsed.full)
        assertTrue(20280415 !in parsed.full)
        // 半日市：只推 2028-01-25（年初一前一天）；12/24、12/31 都是周日
        assertEquals(setOf(20280125), parsed.half)
        assertEquals(2028, parsed.full.first() / 10000)
    }

    @Test
    fun `nager rejects empty malformed and short payloads`() {
        assertEquals(HolidayYearParse.NotPublished, HolidayWire.parseNagerHk(2028, "[]"))
        fun invalid(raw: String): HolidayYearParse.Invalid? =
            HolidayWire.parseNagerHk(2028, raw) as? HolidayYearParse.Invalid

        assertTrue(invalid("not json") != null)
        assertTrue(invalid("{}") != null)
        assertTrue(invalid("[123]") != null)
        assertTrue(invalid("""[{"localName":"x"}]""") != null) // 缺 date
        assertTrue(invalid("""[{"date":"2028-13-40"}]""") != null) // 非法日期
        assertTrue(invalid("""[{"date":"2027-01-01"}]""") != null) // 年份不符
        // 只有周末 → 过滤后为空 → 低于下限
        assertTrue(invalid("""[{"date":"2028-01-01"},{"date":"2028-01-02"},{"date":"2028-01-08"}]""") != null)
        // 半截报文：只有 5 个工作日 → 低于港股下限 11
        val short = (1..5).joinToString(",", "[", "]") { i -> """{"date":"2028-03-0${i + 1}"}""" }
        assertTrue("5 天必须被拒：$short", invalid(short) != null)
    }

    // ── 港股半日市推导规则 ───────────────────────────────────

    @Test
    fun `half day derivation rules`() {
        // 年初一在周六（2027-02-06）→ 前一天周五（2/5）是半日
        assertEquals(
            setOf(20270205, 20271224, 20271231),
            HolidayWire.deriveHkHalfDays(2027, setOf(20270101, 20270208, 20270209), LocalDate(2027, 2, 6)),
        )
        // 前一天已是全天休市 → 不再算半日
        assertEquals(
            setOf(20271224, 20271231),
            HolidayWire.deriveHkHalfDays(2027, setOf(20270205, 20270208), LocalDate(2027, 2, 6)),
        )
        // 12/24 落在周末（2028-12-24 周日）→ 不推；12/31 周日 → 不推；只剩年初一前一天
        assertEquals(
            setOf(20280125),
            HolidayWire.deriveHkHalfDays(2028, setOf(20280126), LocalDate(2028, 1, 26)),
        )
        // 12/24 已是全天休市（如 2027 圣诞补休）→ 不算半日；12/31 仍是半日
        assertEquals(
            setOf(20271231),
            HolidayWire.deriveHkHalfDays(2027, setOf(20271224), LocalDate(2027, 2, 14)),
        )
        // 找不到年初一条目（null）→ 只推 12/24、12/31，不炸
        assertEquals(
            setOf(20271224, 20271231),
            HolidayWire.deriveHkHalfDays(2027, emptySet(), null),
        )
    }

    // ── URL：https 直达（OkHttp 不跟重定向）──────────────────

    @Test
    fun `year uris are direct https endpoints`() {
        assertEquals("https://timor.tech/api/holiday/year/2028", HolidayWire.timorYearUri(2028).toString())
        assertEquals(
            "https://date.nager.at/api/v3/PublicHolidays/2028/HK",
            HolidayWire.nagerHolidaysUri(2028).toString(),
        )
        assertEquals("https", HolidayWire.timorYearUri(2027).scheme)
        assertEquals("https", HolidayWire.nagerHolidaysUri(2027).scheme)
        assertEquals("timor.tech", HolidayWire.timorYearUri(2027).host)
        assertEquals("date.nager.at", HolidayWire.nagerHolidaysUri(2027).host)
    }
}