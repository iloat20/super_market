package app.supermarket.common

import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * 交易日历的**表结构不变量** + 官方通知抽查。
 *
 * 为什么值得单独一组：表是手写的、每年手改一次。手写数据最容易出的错不是
 * 逻辑写错，而是**漏一天 / 多一天 / 把周末也抄进来 / 排序乱了看不出错位**，
 * 这些错在界面上表现为「某天莫名显示交易中」，靠肉眼看 80 行数字发现不了。
 */
class MarketHolidaysTest {

    /** 全部表（半日市带 `(half)` 后缀，只为断言消息好读）。 */
    private fun allTables(): Map<String, Set<Int>> = buildMap {
        for ((market, keys) in MarketHolidays.byMarket) put(market.name, keys)
        for ((market, keys) in MarketHolidays.halfDays) put("${market.name}(half)", keys)
    }

    /** 把表里三个独立的全天表（SH/SZ 共用一份）+ 两张半日表都过一遍。 */
    private fun distinctTables(): List<Pair<String, Set<Int>>> = listOf(
        "A(SH/SZ)" to MarketHolidays.byMarket.getValue(Market.SH),
        "HK" to MarketHolidays.byMarket.getValue(Market.HK),
        "US" to MarketHolidays.byMarket.getValue(Market.US),
        "HK(half)" to MarketHolidays.halfDays.getValue(Market.HK),
        "US(half)" to MarketHolidays.halfDays.getValue(Market.US),
    )

    // ── 表结构不变量 ─────────────────────────────────────────

    @Test
    fun `every key is a real weekday`() {
        for ((name, keys) in allTables()) {
            for (key in keys) {
                val date = MarketHolidays.dateOf(key)
                assertTrue(
                    "$name 的 $key 落在周末（${date.dayOfWeek}）",
                    date.dayOfWeek != DayOfWeek.SATURDAY && date.dayOfWeek != DayOfWeek.SUNDAY,
                )
                // 2 月 30 日这类会被顺延成 3 月，keyOf 就不再等于原值 —— 编码无错位
                assertEquals("$name 的 $key 不是真实存在的日期", key, MarketHolidays.keyOf(date))
            }
        }
    }

    @Test
    fun `every table is strictly ascending`() {
        for ((name, keys) in distinctTables()) {
            val list = keys.toList()
            assertEquals("$name 未按日期升序（乱序会把「重复/抄错」藏起来）", list.sorted(), list)
        }
    }

    @Test
    fun `all three markets cover 2026 and 2027`() {
        for (market in listOf(Market.SH, Market.HK, Market.US)) {
            val table = MarketHolidays.byMarket.getValue(market)
            for (year in listOf(2026, 2027)) {
                assertTrue("$market 没覆盖 $year 年", table.any { it / 10000 == year })
            }
        }
    }

    @Test
    fun `last covered year matches the max table year`() {
        var maxYear = 0
        for ((_, keys) in distinctTables()) {
            for (key in keys) {
                if (key / 10000 > maxYear) maxYear = key / 10000
            }
        }
        // 改表必须改声明，否则跨年红线会盯错年份
        assertEquals("lastCoveredYear 与表里最大的年份不一致", MarketHolidays.lastCoveredYear, maxYear)
    }

    @Test
    fun `calendar coverage gap is detected and closed by dynamic overlay`() {
        // 内置基线不变量（确定性的一半）：写到最后一年、不写后一年——缺口必须可被检测到。
        assertTrue(MarketHolidays.builtInCoversYear(MarketHolidays.lastCoveredYear))
        assertTrue(MarketHolidays.coversYear(MarketHolidays.lastCoveredYear))
        val firstUncovered = MarketHolidays.lastCoveredYear + 1
        assertFalse("内置表不该覆盖到 next year", MarketHolidays.builtInCoversYear(firstUncovered))

        // 没有 overlay 时：这一年「未知」→ 自动更新（HolidayRepository）据此触发拉取，未知日期按交易日降级。
        assertFalse(MarketHolidays.overlay.coversYear(firstUncovered))
        assertFalse(MarketHolidays.coversYear(firstUncovered))

        // 装上 overlay（模拟自动更新/缓存命中）后：缺口闭合，查询命中，版本号递增。
        val revBefore = MarketHolidays.revision.value
        val holiday = LocalDate(firstUncovered, 1, 3) // 2028-01-03 周一
        val overlay = HolidayOverlay.of(
            fullDays = mapOf(
                Market.SH to setOf(MarketHolidays.keyOf(holiday)),
                Market.HK to setOf(MarketHolidays.keyOf(holiday)),
                Market.US to setOf(MarketHolidays.keyOf(LocalDate(firstUncovered, 1, 17))),
            ),
        )
        try {
            assertTrue("首次安装 overlay 必须生效", MarketHolidays.installOverlay(overlay))
            assertTrue("overlay 版本号必须递增（UI/引擎据此重判）", MarketHolidays.revision.value > revBefore)
            assertTrue(MarketHolidays.coversYear(firstUncovered))
            assertTrue(MarketHolidays.isClosedOn(holiday, Market.SH))
            assertTrue("SH/SZ 共用同一张动态表", MarketHolidays.isClosedOn(holiday, Market.SZ))
            assertFalse(MarketHolidays.isClosedOn(LocalDate(firstUncovered, 1, 4), Market.SH))
            // 重复安装同一份：不替换、不递增版本
            val revAfterInstall = MarketHolidays.revision.value
            assertFalse(MarketHolidays.installOverlay(overlay))
            assertEquals(revAfterInstall, MarketHolidays.revision.value)
        } finally {
            MarketHolidays.resetOverlay()
        }
        assertFalse("复位后回到未覆盖", MarketHolidays.coversYear(firstUncovered))
        assertFalse(MarketHolidays.isClosedOn(holiday, Market.SH))

        // 跨年提醒：真实现在已超出内置表时，内置表必然「缺这一年」——兜底靠的是上面的
        // overlay 机制 + HolidayRepository 自动更新（机制由 HolidayRepositoryTest 钉住），
        // 这里只断言缺口存在，不再要求内置表自动覆盖未来年份而让测试在 2028 变红。
        val nowYear = SystemBeijingClock.nowBeijing().year
        if (nowYear > MarketHolidays.lastCoveredYear) {
            assertFalse(
                "现在已是 $nowYear 年：内置表只写到 ${MarketHolidays.lastCoveredYear} 年，" +
                    "应由 holiday_state.json 缓存 / 自动更新 overlay 兜底；请确认自动更新在位或补表",
                MarketHolidays.builtInCoversYear(nowYear),
            )
        }
    }

    // ── 每一条都要成立 ───────────────────────────────────────

    @Test
    fun `SH and SZ share one table instance`() {
        assertSame("沪深必须是同一张表（防两份数据各自漂移）", MarketHolidays.byMarket[Market.SH], MarketHolidays.byMarket[Market.SZ])
    }

    @Test
    fun `every full day entry is closed for its market`() {
        // 2026–2027 表里每一条：查表口径必须逐条命中（SH/SZ 两条路径都走）
        for ((market, keys) in MarketHolidays.byMarket) {
            for (key in keys) {
                val date = MarketHolidays.dateOf(key)
                assertTrue("$market $key 应全天休市", MarketHolidays.isClosedOn(date, market))
                // 半日市不是全天休市：两张表不许重叠
                assertFalse("$market $key 不能同时是半日市", MarketHolidays.isHalfDayOn(date, market))
            }
        }
    }

    @Test
    fun `every half day entry is early close not full close`() {
        for ((market, keys) in MarketHolidays.halfDays) {
            for (key in keys) {
                val date = MarketHolidays.dateOf(key)
                assertTrue("$market $key 应是半日市", MarketHolidays.isHalfDayOn(date, market))
                assertFalse("$market $key 半日市不该全天休市", MarketHolidays.isClosedOn(date, market))
            }
        }
    }

    // ── 官方通知抽查 ─────────────────────────────────────────

    private data class ClosedCase(val date: LocalDate, val market: Market, val closed: Boolean, val why: String)

    @Test
    fun `spot checks against official notices`() {
        val cases = listOf(
            // 上证公告〔2025〕45 号：2026 春节 2/15–2/23 休市、2/24 开市
            ClosedCase(LocalDate(2026, 2, 16), Market.SH, true, "2026 春节"),
            ClosedCase(LocalDate(2026, 2, 17), Market.SH, true, "2026 春节"),
            ClosedCase(LocalDate(2026, 2, 18), Market.SH, true, "2026 春节"),
            ClosedCase(LocalDate(2026, 2, 19), Market.SH, true, "2026 春节"),
            ClosedCase(LocalDate(2026, 2, 20), Market.SH, true, "2026 春节"),
            ClosedCase(LocalDate(2026, 2, 23), Market.SZ, true, "2026 春节调休尾"),
            ClosedCase(LocalDate(2026, 2, 24), Market.SH, false, "节后首日开市"),
            // 2026 国庆 10/1–10/7 中的工作日全休，10/8 开市
            ClosedCase(LocalDate(2026, 10, 1), Market.SH, true, "2026 国庆"),
            ClosedCase(LocalDate(2026, 10, 2), Market.SH, true, "2026 国庆"),
            ClosedCase(LocalDate(2026, 10, 5), Market.SH, true, "2026 国庆"),
            ClosedCase(LocalDate(2026, 10, 6), Market.SH, true, "2026 国庆"),
            ClosedCase(LocalDate(2026, 10, 7), Market.SH, true, "2026 国庆"),
            ClosedCase(LocalDate(2026, 10, 8), Market.SZ, false, "国庆后首日开市"),
            // 港交所 2026 年市场假期通告
            ClosedCase(LocalDate(2026, 5, 25), Market.HK, true, "佛诞翌日"),
            ClosedCase(LocalDate(2026, 12, 25), Market.HK, true, "圣诞节"),
            ClosedCase(LocalDate(2027, 12, 27), Market.HK, true, "圣诞节翌日（12/25 为周六）"),
            // NYSE 公告：2026 年独立日（周六）改在 7/3 休市
            ClosedCase(LocalDate(2026, 7, 3), Market.US, true, "独立日提前到周五"),
            ClosedCase(LocalDate(2026, 11, 26), Market.US, true, "感恩节"),
            ClosedCase(LocalDate(2027, 7, 5), Market.US, true, "独立日顺延到周一"),
            ClosedCase(LocalDate(2026, 11, 27), Market.US, false, "感恩节次日是半日市、不是全天休"),
        )
        for (c in cases) {
            assertEquals(c.why, c.closed, MarketHolidays.isClosedOn(c.date, c.market))
        }
    }

    @Test
    fun `unknown market falls back to the A share table`() {
        // 2026-02-17：A 股春节 + 港股农历年初一（hkDays 有 20260217），
        // 美股不是节假日（Presidents' Day 是 2026-02-16）。
        val cases = listOf(
            "" to true,
            "ZZ" to true,
            "SH" to true,
            "SZ" to true,
            "HK" to true,
            "US" to false,
        )
        for ((region, closed) in cases) {
            assertEquals("region=$region", closed, MarketHolidays.isClosedOn(LocalDate(2026, 2, 17), Market.fromRegion(region)))
        }
    }

    @Test
    fun `half days are exactly the three fixed days per year`() {
        // 港交所：每年除夕 / 圣诞前夕 / 新年前夕 三天半日市
        val hkByYear = MarketHolidays.halfDays.getValue(Market.HK).groupBy { it / 10000 }
        assertEquals(setOf(20260216, 20261224, 20261231), hkByYear[2026]?.toSet() ?: emptySet<Int>())
        assertEquals(setOf(20270205, 20271224, 20271231), hkByYear[2027]?.toSet() ?: emptySet<Int>())
        // NYSE：感恩节次日 / 平安夜
        val usKeys = MarketHolidays.halfDays.getValue(Market.US)
        assertEquals(setOf(20261127, 20261224), usKeys.filter { it / 10000 == 2026 }.toSet())
        assertEquals(setOf(20271126), usKeys.filter { it / 10000 == 2027 }.toSet())
        // 圣诞当天是全天休市，不是半日市
        assertFalse(MarketHolidays.isHalfDayOn(LocalDate(2026, 12, 25), Market.HK))
        // A 股没有半日市
        assertFalse(MarketHolidays.isHalfDayOn(LocalDate(2026, 2, 16), Market.SH))
    }

    @Test
    fun `key round trip covers every entry`() {
        for ((name, keys) in allTables()) {
            for (key in keys) {
                try {
                    assertEquals("$name $key 解码错位", key, MarketHolidays.keyOf(MarketHolidays.dateOf(key)))
                } catch (e: IllegalArgumentException) {
                    fail("$name $key 不是真实日期：${e.message}")
                }
            }
        }
    }
}
