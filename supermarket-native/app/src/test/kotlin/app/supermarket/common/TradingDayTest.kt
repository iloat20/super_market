package app.supermarket.common

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.toInstant
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.time.Instant

/**
 * 「瞬间 → 交易日」的表驱动测试。
 *
 * 这一组存在的理由：日期键一旦被就地算出来（取 `Quote.timestampMillis` 的年月日），
 * 美股的误差是**恒定一天**，而且不抛异常、不崩，只是图上多一根 / 末根画的是昨天。
 * 折算规则抽成纯函数之后，夏令时、跨零点、非交易时段这些边界才有地方被钉住。
 */
class TradingDayTest {

    /** 北京挂钟字段 → 挂钟瞬间（北京无夏令时，构造永远无歧义）。 */
    private fun beijing(y: Int, mo: Int, d: Int, h: Int = 0, mi: Int = 0): Instant =
        LocalDateTime(y, mo, d, h, mi).toInstant(BEIJING_ZONE)

    private data class DayCase(
        val name: String,
        val instant: Instant,
        val region: String,
        val expected: LocalDate,
    )

    private data class WallCase(
        val name: String,
        val instant: Instant,
        val expected: LocalDateTime,
    )

    private data class BoolCase(
        val name: String,
        val date: LocalDate,
        val market: Market,
        val expected: Boolean,
    )

    // ── tradingDayOf：瞬间 → 交易日 ─────────────────────────

    @Test
    fun `trading day follows the market local calendar`() {
        val cases = listOf(
            // A 股 / 港股：与北京挂钟同一日历日（同时区、同日历日，不需要折算）
            DayCase("SH 盘中", beijing(2026, 11, 3, 10, 45), "SH", LocalDate(2026, 11, 3)),
            DayCase("SZ 午后", beijing(2026, 11, 3, 14, 0), "SZ", LocalDate(2026, 11, 3)),
            DayCase("HK 盘中", beijing(2026, 11, 3, 13, 43), "HK", LocalDate(2026, 11, 3)),

            // 美股跨日：北京凌晨的瞬间属于**前一个**美东日历日
            DayCase(
                "US 冬令时北京凌晨 = ET 前一日盘中",
                beijing(2026, 11, 4, 3, 0), "US", LocalDate(2026, 11, 3),
            ), // ET 11-03 14:00，盘中
            DayCase(
                "US 冬令时北京 00:30 = ET 前一日 11:30",
                beijing(2026, 11, 4, 0, 30), "US", LocalDate(2026, 11, 3),
            ),
            DayCase(
                "US 夏令时北京凌晨 = ET 前一日盘中",
                beijing(2026, 6, 16, 3, 0), "US", LocalDate(2026, 6, 15),
            ), // ET 06-15 15:00

            // 美股北京晚间开盘后仍是同一个日历日
            DayCase(
                "US 冬令时北京 22:30 开盘当日",
                beijing(2026, 11, 4, 22, 30), "US", LocalDate(2026, 11, 4),
            ), // ET 09:30
            DayCase(
                "US 夏令时北京 21:30 开盘当日",
                beijing(2026, 6, 16, 21, 30), "US", LocalDate(2026, 6, 16),
            ), // ET 09:30

            // 北京 12:00–13:00 是唯一「-12 与 -13 得到不同日期」的窗口：
            // 收盘后的陈旧报文可能落在这里，写死偏移会算错一天。
            DayCase(
                "US 夏令时北京 12:30 不许写死 -13h",
                beijing(2026, 6, 15, 12, 30), "US", LocalDate(2026, 6, 15),
            ), // ET 06-15 00:30；写死 -13h 会得到 06-14
            DayCase(
                "US 冬令时北京 12:30 不许写死 -12h",
                beijing(2026, 11, 4, 12, 30), "US", LocalDate(2026, 11, 3),
            ), // ET 11-03 23:30；写死 -12h 会得到 11-04

            // 空 / 未知 region：老报文没有 r 字段，落回北京挂钟同日口径
            DayCase("空 region", beijing(2026, 11, 4, 3, 0), "", LocalDate(2026, 11, 4)),
            DayCase("未知 region", beijing(2026, 11, 4, 3, 0), "NASDAQ", LocalDate(2026, 11, 4)),
        )
        for (c in cases) {
            assertEquals(c.name, c.expected, TradingDay.tradingDayOf(c.instant, c.region))
        }
    }

    @Test
    fun `market mapping falls back to A share for unknown regions`() {
        val cases = listOf(
            "SH" to Market.SH,
            "SZ" to Market.SZ,
            "HK" to Market.HK,
            "US" to Market.US,
            "us" to Market.US, // 大小写不敏感
            "" to Market.SH, // 老报文没有 r 字段
            "NASDAQ" to Market.SH, // 未知值落回 A 股口径（与节假日归组一致）
        )
        for ((region, expected) in cases) {
            assertEquals("region=$region", expected, Market.fromRegion(region))
        }
    }

    // ── 美东夏令时边界（3 月第二周日 / 11 月第一周日切换前后）──

    @Test
    fun `us dst switch boundaries`() {
        // 换制瞬间：2026-03-08 07:00 UTC（ET 02:00 EST → 03:00 EDT）、
        //           2026-11-01 06:00 UTC（ET 02:00 EDT → 01:00 EST）。
        // 换制日两侧都用北京 12:30 这个「偏移选错就跨日」的窗口来验。
        val cases = listOf(
            DayCase(
                "3 月换制日前一天",
                beijing(2026, 3, 7, 12, 30), "US", LocalDate(2026, 3, 6),
            ), // EST → 03-06 23:30
            DayCase(
                "3 月第二周日 12:30 仍是 EST（换制在北京 15:00）",
                beijing(2026, 3, 8, 12, 30), "US", LocalDate(2026, 3, 7),
            ), // → 03-07 23:30；此时点还没换制
            DayCase(
                "3 月第二周日 14:30（换制前半小时）",
                beijing(2026, 3, 8, 14, 30), "US", LocalDate(2026, 3, 8),
            ), // EST → 03-08 01:30
            DayCase(
                "3 月第二周日 15:30（换制后半小时）",
                beijing(2026, 3, 8, 15, 30), "US", LocalDate(2026, 3, 8),
            ), // EDT → 03-08 03:30
            DayCase(
                "3 月换制次日",
                beijing(2026, 3, 9, 12, 30), "US", LocalDate(2026, 3, 9),
            ), // EDT → 03-09 00:30
            DayCase(
                "11 月第一周日 12:30 仍是 EDT（换制在北京 14:00）",
                beijing(2026, 11, 1, 12, 30), "US", LocalDate(2026, 11, 1),
            ), // → 11-01 00:30
            DayCase(
                "11 月第一周日 15:30（换制后）",
                beijing(2026, 11, 1, 15, 30), "US", LocalDate(2026, 11, 1),
            ), // EST → 11-01 02:30
            DayCase(
                "11 月换制次日",
                beijing(2026, 11, 2, 12, 30), "US", LocalDate(2026, 11, 1),
            ), // EST → 11-01 23:30
            DayCase(
                "11 月换制后第二天",
                beijing(2026, 11, 3, 12, 30), "US", LocalDate(2026, 11, 2),
            ), // EST → 11-02 23:30
        )
        for (c in cases) {
            assertEquals(c.name, c.expected, TradingDay.tradingDayOf(c.instant, c.region))
        }
    }

    @Test
    fun `eastern wall clock uses tzdb dst not a hand written offset`() {
        // 挂钟字段折算（Dart `easternWallClock` 的等价物）：换制时刻附近
        // 字段跳 1 小时，这是 tzdb 生效的直接证据（手写 _inUsDst 被替代）。
        val cases = listOf(
            WallCase("冬令时 -13h", beijing(2026, 11, 2, 21, 0), LocalDateTime(2026, 11, 2, 8, 0)),
            WallCase("夏令时 -12h", beijing(2026, 6, 15, 21, 0), LocalDateTime(2026, 6, 15, 9, 0)),
            WallCase(
                "折算跨回前一天（冬令时）",
                beijing(2026, 11, 4, 3, 0), LocalDateTime(2026, 11, 3, 14, 0),
            ),
            WallCase(
                "折算跨回前一天（夏令时）",
                beijing(2026, 6, 16, 3, 0), LocalDateTime(2026, 6, 15, 15, 0),
            ),
            WallCase(
                "3 月换制前（北京 14:30 = ET 01:30 EST）",
                beijing(2026, 3, 8, 14, 30), LocalDateTime(2026, 3, 8, 1, 30),
            ),
            WallCase(
                "3 月换制后（北京 15:30 = ET 03:30 EDT，字段跳 2 小时）",
                beijing(2026, 3, 8, 15, 30), LocalDateTime(2026, 3, 8, 3, 30),
            ),
            WallCase(
                "11 月换制前（北京 13:30 = ET 01:30 EDT）",
                beijing(2026, 11, 1, 13, 30), LocalDateTime(2026, 11, 1, 1, 30),
            ),
            WallCase(
                "11 月换制后（北京 15:30 = ET 02:30 EST，字段跳回 1 小时）",
                beijing(2026, 11, 1, 15, 30), LocalDateTime(2026, 11, 1, 2, 30),
            ),
        )
        for (c in cases) {
            assertEquals(c.name, c.expected, TradingDay.wallClockOf(c.instant, Market.US))
        }
    }

    // ── 两种时间语义：timestampMillis 是挂钟瞬间 ─────────────

    @Test
    fun `quote timestamp millis overload keeps the instant semantics`() {
        // 用具名 4 元组而不是 Triple（Triple 只有 3 个分量）。
        // expected 是 **kotlinx.datetime.LocalDate**（tradingDayOf 的返回类型）。
        data class Case(val name: String, val instant: Instant, val region: String, val expected: LocalDate)
        val cases = listOf(
            Case("北京 11-04 03:00", beijing(2026, 11, 4, 3, 0), "US", LocalDate(2026, 11, 3)),
            Case("北京 06-16 03:00", beijing(2026, 6, 16, 3, 0), "US", LocalDate(2026, 6, 15)),
            Case("北京 11-04 03:00", beijing(2026, 11, 4, 3, 0), "SH", LocalDate(2026, 11, 4)),
        )
        for ((name, instant, region, expected) in cases) {
            assertEquals(
                "$name / $region",
                expected,
                TradingDay.tradingDayOf(instant.toEpochMilliseconds(), region),
            )
        }
    }

    // ── isTradingDay：周末 / 节假日 / 半日市 ─────────────────

    @Test
    fun `is trading day table`() {
        val cases = listOf(
            BoolCase("普通工作日", LocalDate(2026, 11, 3), Market.SH, true),
            BoolCase("周六", LocalDate(2026, 11, 7), Market.SH, false),
            BoolCase("周日", LocalDate(2026, 11, 8), Market.SH, false),
            BoolCase("春节（调休工作日但休市）", LocalDate(2026, 2, 17), Market.SH, false),
            BoolCase("春节 SZ 同表", LocalDate(2026, 2, 17), Market.SZ, false),
            BoolCase("春节最后一天", LocalDate(2026, 2, 23), Market.SH, false),
            BoolCase("节后首日", LocalDate(2026, 2, 24), Market.SH, true),
            BoolCase("节前最后交易日", LocalDate(2026, 2, 13), Market.SH, true),
            BoolCase("港股半日市算交易日", LocalDate(2026, 12, 24), Market.HK, true),
            BoolCase("港股圣诞休市", LocalDate(2026, 12, 25), Market.HK, false),
            BoolCase("美股感恩节休市", LocalDate(2026, 11, 26), Market.US, false),
            BoolCase("美股半日市算交易日", LocalDate(2026, 11, 27), Market.US, true),
            BoolCase("美股周六", LocalDate(2026, 11, 28), Market.US, false),
        )
        for (c in cases) {
            assertEquals(c.name, c.expected, TradingDay.isTradingDay(c.date, c.market))
        }
    }
}
