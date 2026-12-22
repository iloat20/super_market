package app.supermarket.store

import app.supermarket.common.HolidayOverlay
import app.supermarket.common.HolidayRules
import app.supermarket.common.Market
import app.supermarket.common.MarketHolidays
import app.supermarket.common.TradingDay
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `holiday_state.json` 编解码（[HolidayStateCodec]）：round-trip + 脏缓存拒收。
 *
 * 缓存是「离线可用」的唯一来源，同时也是「脏数据进表」的入口之一：
 * 磁盘被改坏 / 旧版本 schema / 半截写入都必须被识别并整条丢弃，
 * **绝不**让不合格的表覆盖已有好数据。
 */
class HolidayStateCodecTest {

    private fun weekdays(year: Int, count: Int, month: Int = 3, day: Int = 1): List<Int> {
        val out = mutableListOf<Int>()
        var d = LocalDate(year, month, day)
        while (out.size < count) {
            if (!TradingDay.isWeekend(d)) out += MarketHolidays.keyOf(d)
            d = d.plus(1, DateTimeUnit.DAY)
        }
        return out
    }

    private fun goodOverlay2028(): HolidayOverlay = HolidayOverlay.of(
        fullDays = mapOf(
            Market.SH to weekdays(2028, 16).toSet(),
            Market.HK to weekdays(2028, 13, month = 2).toSet(),
            Market.US to weekdays(2028, 9, month = 4).toSet(),
        ),
        halfDays = mapOf(
            Market.HK to weekdays(2028, 2, month = 12, day = 24).toSet(),
            Market.US to weekdays(2028, 1, month = 11, day = 24).toSet(),
        ),
    )

    @Test
    fun `encode then decode round trips overlay and timestamps`() {
        val overlay = goodOverlay2028()
        val raw = HolidayStateCodec.encode(overlay, lastFailureAt = 1_700_000_000_123L, savedAt = 1_700_000_000_456L)

        // schema 形状：版本号 / 年份 / 市场名 / lastFailureAt 数值
        assertTrue(raw.contains("\"version\":1"))
        assertTrue(raw.contains("\"savedAt\":1700000000456"))
        assertTrue(raw.contains("\"lastFailureAt\":1700000000123"))
        assertTrue(raw.contains("\"2028\""))
        assertTrue(raw.contains("\"SH\""))
        assertFalse("内置年份不该进缓存", raw.contains("\"2027\""))

        val decoded = HolidayStateCodec.decode(raw)
        assertNotNull(decoded)
        decoded!!
        assertEquals(overlay, decoded.overlay)
        assertEquals(1_700_000_000_123L, decoded.lastFailureAt)
        assertEquals(1_700_000_000_456L, decoded.savedAt)
        // SH/SZ 解码后仍共享同一张表
        assertEquals(decoded.overlay.fullDays[Market.SH], decoded.overlay.fullDays[Market.SZ])
        assertTrue(decoded.overlay.coversYear(2028))
    }

    @Test
    fun `no failure is encoded as zero and decoded back to null`() {
        val overlay = goodOverlay2028()
        val raw = HolidayStateCodec.encode(overlay, lastFailureAt = null, savedAt = 42L)
        assertTrue(raw.contains("\"lastFailureAt\":0"))
        val decoded = HolidayStateCodec.decode(raw)
        assertNotNull(decoded)
        assertNull(decoded!!.lastFailureAt)
        assertEquals(42L, decoded.savedAt)
    }

    @Test
    fun `empty overlay encodes and decodes to EMPTY`() {
        val raw = HolidayStateCodec.encode(HolidayOverlay.EMPTY, lastFailureAt = 99L, savedAt = 7L)
        val decoded = HolidayStateCodec.decode(raw)
        assertNotNull(decoded)
        assertTrue(decoded!!.overlay.isEmpty)
        assertEquals(99L, decoded.lastFailureAt)
    }

    @Test
    fun `malformed or wrong version payload decodes to null`() {
        assertNull(HolidayStateCodec.decode("not json"))
        assertNull(HolidayStateCodec.decode("[]"))
        assertNull(HolidayStateCodec.decode("{}"))
        assertNull(HolidayStateCodec.decode("""{"version":2,"savedAt":1,"years":{}}"""))
        assertNull(HolidayStateCodec.decode("""{"savedAt":1,"years":{}}"""))
        assertNull(HolidayStateCodec.decode("""{"version":1,"years":{}}""")) // 缺 savedAt
        assertNull(HolidayStateCodec.decode("""{"version":1,"savedAt":1}""")) // 缺 years
    }

    @Test
    fun `built in years in cache are ignored and never touch the baseline`() {
        // 2027（内置年份）被塞进 years，即使内容合法也不收
        val sh2027 = weekdays(2027, 16).joinToString(",")
        val raw = """{"version":1,"savedAt":1,"lastFailureAt":0,"years":{"2027":{"full":{"SH":[$sh2027]},"half":{}}}}"""
        val decoded = HolidayStateCodec.decode(raw)
        assertNotNull(decoded)
        assertTrue("内置年份必须被丢弃", decoded!!.overlay.isEmpty)
        assertFalse(MarketHolidays.isClosedOn(MarketHolidays.dateOf(weekdays(2027, 1).first()), Market.SH))
    }

    @Test
    fun `invalid market entries are dropped one by one while good ones survive`() {
        val goodSh = weekdays(2028, 16)
        val goodUs = weekdays(2028, 9, month = 4)
        val shortSh = weekdays(2028, 5) // 低于 A 股下限 14
        val shortHk2029 = weekdays(2029, 5, month = 2) // 低于港股下限 11
        val weekendHk = (weekdays(2028, 12, month = 2) + 20280101).sorted() // 2028-01-01 周六
        val overlapHalf = goodUs.first() // 与全天表重叠
        val raw = """
            {"version":1,"savedAt":1,"lastFailureAt":0,"years":{
              "2028":{
                "full":{"SH":[${shortSh.joinToString(",")}],"HK":[${weekendHk.joinToString(",")}],
                        "US":[${goodUs.joinToString(",")}],"XX":[1,2,3],"SZ":[${goodSh.joinToString(",")}]},
                "half":{"US":[$overlapHalf],"HK":[20281224],"SH":[${goodSh.first()}]}
              },
              "2029":{
                "full":{"SH":[${goodSh.map { it - 10000 }.joinToString(",")}],"HK":[${shortHk2029.joinToString(",")}],
                        "US":[20290101, 20290102, 20290103]},
                "half":{"HK":[20291224],"US":[20291123]}
              }
            }}
        """.trimIndent()
        val decoded = HolidayStateCodec.decode(raw)
        assertNotNull(decoded)
        val overlay = decoded!!.overlay
        // SH：2028 的短表被丢弃；SZ 键不单独收（SH/SZ 共用 SH）
        assertFalse("短表必须被丢弃", overlay.covers(Market.SH, 2028))
        // HK：含周末键被丢弃
        assertFalse(overlay.covers(Market.HK, 2028))
        // US 2028：全天表合法保留；重叠的半日被丢弃
        assertTrue(overlay.covers(Market.US, 2028))
        assertFalse(overlay.isHalfDayOn(goodUs.first(), Market.US))
        // HK 2028 没有有效全天表 → 它的半日也不收（半日必须跟着全天走）
        assertFalse(overlay.isHalfDayOn(20281224, Market.HK))
        // SH 不允许半日市
        assertTrue(overlay.halfDays[Market.SH].isNullOrEmpty())

        // 2029：SH 用 2027 键平移的日期不属年 → 丢弃；HK 数量不足 → 丢弃；US 3 天不足 → 丢弃
        assertFalse(overlay.covers(Market.SH, 2029))
        assertFalse(overlay.covers(Market.HK, 2029))
        assertFalse(overlay.covers(Market.US, 2029))
        assertFalse(overlay.coversYear(2028))
        assertTrue(overlay.coversYear(2029).not())
    }

    @Test
    fun `non integer array elements drop that market entry`() {
        val raw = """
            {"version":1,"savedAt":1,"lastFailureAt":0,"years":{"2028":{"full":{"SH":["20280103", 20280104]},"half":{}}}}
        """.trimIndent()
        val decoded = HolidayStateCodec.decode(raw)
        assertNotNull(decoded)
        assertTrue(decoded!!.overlay.isEmpty)
    }

    @Test
    fun `encoded cache always passes validation on re-decode`() {
        // 任何能 encode 出来的 overlay（只放 user 校验过的数据）decode 后内容等价
        val overlay = goodOverlay2028()
        for ((market, days) in overlay.fullDays) {
            val year = days.first() / 10000
            assertNull(
                "$market $year encode 前就应该合法",
                HolidayRules.validateFullDays(market, year, days.filter { it / 10000 == year }.sorted()),
            )
        }
        val decoded = HolidayStateCodec.decode(HolidayStateCodec.encode(overlay, null, 1L))!!
        assertEquals(overlay, decoded.overlay)
    }
}