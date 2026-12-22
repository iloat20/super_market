package app.supermarket.common

import kotlin.time.Instant
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime
import kotlinx.datetime.atTime
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime

/**
 * 交易时段状态机（纯函数，无 I/O，JVM 可单测）。
 *
 * 为什么需要它：数据源只在有成交时更新，收盘后价格就不再变化。如果界面只显示
 * 「已连接」，用户会以为卡住了；显示「已收盘 / 午间休市」才是对数据静止的正确解释。
 *
 * 六个状态（[sealed] 树就是状态机的全部）：
 *
 * | 状态 | 含义 |
 * | --- | --- |
 * | [PreOpen] | 工作日、开盘前 |
 * | [CallAuction] | 沪深开盘集合竞价（09:15–09:30） |
 * | [Trading] | 连续竞价（含港股收市竞价——价格仍会跳） |
 * | [LunchBreak] | 午间休市 |
 * | [Closed] | 已收盘 |
 * | [Rest] | 整日休市：[Rest.Weekend] 周末 / [Rest.Holiday] 法定节假日 |
 *
 * 为什么 [Rest] 再分周末 / 节假日：两者共用「休市」文案（对用户是同一件事），
 * 但[合并逻辑][ofMarkets]与测试要能区分——「全部休息日里只要有一处是法定
 * 节假日就报节假日」。分成两个子状态只为逻辑与测试，界面不必分辨。
 *
 * 时段形状（为什么这些钟点）：
 *
 * 沪深两市（北京时间，无夏令时）：
 *   09:15–09:25 开盘集合竞价（09:20–09:25 不可撤单，对看盘无差别，这里不细分）
 *   09:25–09:30 竞价撮合，暂停申报（并入集合竞价）
 *   09:30–11:30 上午连续竞价
 *   11:30–13:00 午间休市
 *   13:00–15:00 下午连续竞价（14:57–15:00 收盘集合竞价，同上不细分）
 *   15:00 之后  已收盘
 *
 * 港股（同样北京时间，无夏令时）：
 *   09:00–09:30 开市前时段（竞价，并入「未开盘」——不出连续价，对看报价无差别）
 *   09:30–12:00 上午连续竞价
 *   12:00–13:00 午间休市
 *   13:00–16:00 下午连续竞价
 *   16:00–16:10 收市竞价（并入交易中——价格仍可能跳动）
 *   16:10 之后  已收盘
 *   半日市（农历除夕 / 圣诞前夕 / 新年前夕）：早市 09:30 起，12:00–12:10
 *   收市竞价后直接收盘，没有午休也没有午后。
 *
 * 美股（输入是挂钟瞬间，内部折算成美东挂钟再判）：
 *   09:30–16:00 连续竞价（无集合竞价、无午休）
 *   周末与节假日按**美东**日历判——北京周六凌晨美股周五还在交易，这是两地
 *   时差自然形成的「错位周末」，必须先折算再判星期。
 *   半日市（感恩节次日 / 平安夜）：13:00 ET 收盘。
 *   夏令时折算（北京 = ET + 12；冬令时 ET + 13）不在这里实现：统一走
 *   [TradingDay] 的 [Market.timeZone]（tzdb 自动处理换制日）。
 *
 * 交易日历（法定节假日、半日市）见 [MarketHolidays]：三个入口都是**先查表
 * 再判时段**——春节、国庆这类「工作日但交易所休市」的日子返回 [Rest.Holiday]，
 * 不会再说「交易中」。周末优先于节假日（周末本来就不开市，也不需要查表）；
 * 半日市只改收盘时刻，不改时段形状。
 */
@androidx.compose.runtime.Stable
sealed interface MarketSession {

    /** 展示文案（周末与节假日共用「休市」）。 */
    val label: String

    /** 是否处于「价格会跳动」的时段（集合竞价也算，因为 09:25 会出开盘价）。 */
    val isLive: Boolean get() = this is Trading || this is CallAuction

    /** 是否处在集合竞价（09:15–09:30）：**没有连续成交价**，引擎的「缺行」不是故障。 */
    val isCallAuction: Boolean get() = this is CallAuction

    /** 是否整日没有行情（周末或法定节假日）。 */
    val isRestDay: Boolean get() = this is Rest

    /** 工作日、开盘前 */
    data object PreOpen : MarketSession {
        override val label: String = "未开盘"
    }

    /** 09:15–09:30 开盘集合竞价 */
    data object CallAuction : MarketSession {
        override val label: String = "集合竞价"
    }

    /** 连续竞价（沪深 09:30–11:30 / 13:00–15:00；港股到 16:10；美股到 16:00 ET） */
    data object Trading : MarketSession {
        override val label: String = "交易中"
    }

    /** 11:30–13:00 午间休市 */
    data object LunchBreak : MarketSession {
        override val label: String = "午间休市"
    }

    /** 已收盘 */
    data object Closed : MarketSession {
        override val label: String = "已收盘"
    }

    /** 整日休市（周末 / 法定节假日）。文案都是「休市」，子类型只为逻辑与测试。 */
    sealed interface Rest : MarketSession {
        /** 周六、周日（按市场本地日历判） */
        data object Weekend : Rest {
            override val label: String = "休市"
        }

        /** 法定节假日 / 交易所休市日（可能落在工作日） */
        data object Holiday : Rest {
            override val label: String = "休市"
        }
    }

    companion object {

        // 沪深（北京时间）——钟点都是一天里的第几分钟，避免 24 进制换算错位
        private const val A_CALL_AUCTION_START = 9 * 60 + 15 // 09:15
        private const val A_CONTINUOUS_START = 9 * 60 + 30 // 09:30
        private const val A_MORNING_END = 11 * 60 + 30 // 11:30
        private const val A_AFTERNOON_START = 13 * 60 // 13:00
        private const val A_CLOSE = 15 * 60 // 15:00

        // 港股（北京时间）
        private const val HK_MORNING_OPEN = 9 * 60 + 30 // 09:30
        private const val HK_LUNCH_START = 12 * 60 // 12:00
        private const val HK_AFTERNOON_START = 13 * 60 // 13:00
        private const val HK_CLOSE = 16 * 60 + 10 // 16:10（含收市竞价）

        // 半日市收盘（12:00 起收市竞价，随机到 12:08–12:10，这里取上限）
        private const val HK_HALF_DAY_CLOSE = 12 * 60 + 10 // 12:10

        /** 港股开市前竞价从 09:00 开始（早于连续竞价的 09:30） */
        private const val HK_AUCTION_START = 9 * 60

        /** 美股（美东挂钟，无午休） */
        private const val US_OPEN = 9 * 60 + 30 // 09:30
        private const val US_CLOSE = 16 * 60 // 16:00
        private const val US_HALF_DAY_CLOSE = 13 * 60 // 13:00（感恩节次日 / 平安夜）

        /**
         * 向后找窗口的天数上限。最长闭市是春节（含前后周末约 10 天），
         * 20 天留一倍余量；找不到说明日历表真的坏了，调用方走兜底。
         */
        private const val LOOKAHEAD_DAYS = 20

        /**
         * 某市场某本地日历日的**行情窗口**（本地时间，左闭右开）。休市日返回空。
         *
         * 与 [of] 的区别：这里给的是「价格可能变」的区间，**不区分状态名**。
         * 轮询节律只需要这个；状态角标需要的是 [of]（它会区分「未开盘 / 集合竞价」）。
         * 两者共用同一组钟点常量——各写一份就是下一个「各自正确、合起来错」。
         *
         * - 沪深：09:15–11:30、13:00–15:00（开盘集合竞价并入上午窗口）
         * - 港股：09:00–12:00、13:00–16:10（开市前竞价并入上午；收市竞价并入下午）
         * - 美股：09:30–16:00 ET（半日市 13:00）
         */
        fun tradingWindows(date: LocalDate, market: Market): List<Pair<LocalTime, LocalTime>> {
            if (!TradingDay.isTradingDay(date, market)) return emptyList()
            fun at(minutes: Int): LocalTime = LocalTime(minutes / 60, minutes % 60)
            return when (market) {
                Market.SH, Market.SZ -> listOf(
                    at(A_CALL_AUCTION_START) to at(A_MORNING_END),
                    at(A_AFTERNOON_START) to at(A_CLOSE),
                )

                Market.HK -> if (MarketHolidays.isHalfDayOn(date, Market.HK)) {
                    listOf(at(HK_AUCTION_START) to at(HK_HALF_DAY_CLOSE))
                } else {
                    listOf(
                        at(HK_AUCTION_START) to at(HK_LUNCH_START),
                        at(HK_AFTERNOON_START) to at(HK_CLOSE),
                    )
                }

                Market.US -> {
                    val close = if (MarketHolidays.isHalfDayOn(date, Market.US)) {
                        US_HALF_DAY_CLOSE
                    } else {
                        US_CLOSE
                    }
                    listOf(at(US_OPEN) to at(close))
                }
            }
        }

        /** 某个瞬间当天（市场本地日历）的窗口，折算成绝对时刻。 */
        private fun windowsOn(instant: Instant, market: Market): List<Pair<Instant, Instant>> {
            val date = instant.toLocalDateTime(market.timeZone).date
            return tradingWindows(date, market).map { (start, end) ->
                date.atTime(start.hour, start.minute).toInstant(market.timeZone) to
                    date.atTime(end.hour, end.minute).toInstant(market.timeZone)
            }
        }

        /** 此刻是否落在「价格会跳」的窗口里（集合竞价 / 连续竞价 / 收市竞价）。 */
        fun isInTradingWindow(instant: Instant, market: Market): Boolean =
            windowsOn(instant, market).any { (start, end) -> instant >= start && instant < end }

        /**
         * 今天（市场本地日历）**收盘**时刻，若已经收盘；否则 null。
         *
         * 只看当天**最后一个**窗口的结束：午休（11:30 / 12:00）也是「窗口结束」，
         * 但它不是收盘——对午休做收盘宽限等于每天白抓一分钟。宽限只服务收盘价。
         *
         * 美股收盘后北京时间已是次日凌晨，但折算到美东仍是同一天，这里必须按
         * 市场时区取日期，不能按北京日历。
         */
        fun lastCloseAtOrBefore(instant: Instant, markets: Iterable<Market>): Instant? {
            var best: Instant? = null
            for (market in markets.distinct()) {
                val close = windowsOn(instant, market).maxOfOrNull { it.second } ?: continue
                if (close <= instant && (best == null || close > best)) best = close
            }
            return best
        }

        /**
         * 下一个窗口开始的绝对时刻（向后最多查 [LOOKAHEAD_DAYS] 天）。
         *
         * 只找「开始」不找「结束」：休市期间调用方只需要一个定时器。
         * 若当天还有未开始的窗口（如午休时的 13:00），返回今天那个。
         */
        fun nextWindowStart(instant: Instant, markets: Iterable<Market>): Instant? {
            var best: Instant? = null
            for (market in markets.distinct()) {
                val zone = market.timeZone
                var date = instant.toLocalDateTime(zone).date
                for (i in 0 until LOOKAHEAD_DAYS) {
                    val next = tradingWindows(date, market)
                        .map { date.atTime(it.first.hour, it.first.minute).toInstant(zone) }
                        .filter { it > instant }
                        .minOrNull()
                    if (next != null) {
                        if (best == null || next < best) best = next
                        break
                    }
                    date = date.plus(1, DateTimeUnit.DAY)
                }
            }
            return best
        }

        /**
         * 单市场时段。按**市场本地挂钟**判：先查 [MarketHolidays]，再按时段
         * 形状切；美股内部折算成美东挂钟（tzdb 处理夏令时）。
         */
        fun of(instant: Instant, market: Market): MarketSession {
            val local = instant.toLocalDateTime(market.timeZone)
            val date = local.date
            // 周末优先于节假日：周末本来就不开市，也不需要查表
            if (TradingDay.isWeekend(date)) return Rest.Weekend
            if (MarketHolidays.isClosedOn(date, market)) return Rest.Holiday
            val m = local.hour * 60 + local.minute
            return when (market) {
                Market.US -> {
                    val close =
                        if (MarketHolidays.isHalfDayOn(date, Market.US)) US_HALF_DAY_CLOSE else US_CLOSE
                    when {
                        m < US_OPEN -> PreOpen
                        m < close -> Trading
                        else -> Closed
                    }
                }

                Market.HK -> {
                    if (MarketHolidays.isHalfDayOn(date, Market.HK)) {
                        // 半日市：只有早市，没有午休也没有午后
                        when {
                            m < HK_MORNING_OPEN -> PreOpen
                            m < HK_HALF_DAY_CLOSE -> Trading
                            else -> Closed
                        }
                    } else {
                        when {
                            m < HK_MORNING_OPEN -> PreOpen
                            m < HK_LUNCH_START -> Trading
                            m < HK_AFTERNOON_START -> LunchBreak
                            m < HK_CLOSE -> Trading // 16:00–16:10 收市竞价也算交易中
                            else -> Closed
                        }
                    }
                }

                Market.SH, Market.SZ -> when {
                    m < A_CALL_AUCTION_START -> PreOpen
                    m < A_CONTINUOUS_START -> CallAuction
                    m < A_MORNING_END -> Trading
                    m < A_AFTERNOON_START -> LunchBreak
                    m < A_CLOSE -> Trading
                    else -> Closed
                }
            }
        }

        /** 字符串 region 版（订阅配置里的 `r` 字段直接进）；空 / 未知按 A 股口径。 */
        fun of(instant: Instant, region: String): MarketSession =
            of(instant, Market.fromRegion(region))

        /** 「现在」的单市场时段（[clock] 可注入伪时钟）。 */
        fun of(clock: BeijingClock, market: Market): MarketSession =
            of(clock.now(), market)

        /**
         * 按**订阅市场并集**判断当前时段：只要有一个订阅市场在交易，整页就算
         * 「交易中」。页头角标与太极共用这个口径，避免出现「角标说已收盘、
         * 港股还在跳、太极还在转」的自相矛盾。
         *
         * 合并优先级：交易中 > 集合竞价 > 全部休市 > 午间休市 > 未开盘 > 已收盘。
         *
         * 「全部休市」要求**每个**订阅市场都是周末或节假日：只要有一个市场今天
         * 开过市（哪怕是已收盘），说「休市」就不准确。全部是休息日时，只要有一处
         * 是法定节假日就报 [Rest.Holiday]——周末不写进表，所以「命中节假日」
         * 只可能来自 [MarketHolidays]。
         *
         * 空订阅退回 A 股口径，保证没传订阅信息的调用方行为不变。
         */
        fun ofMarkets(instant: Instant, markets: Iterable<Market>): MarketSession {
            val sessions = markets.map { of(instant, it) }.toSet()
            if (sessions.isEmpty()) return of(instant, Market.SH)
            return when {
                Trading in sessions -> Trading
                CallAuction in sessions -> CallAuction
                sessions.all { it.isRestDay } ->
                    if (sessions.any { it is Rest.Holiday }) Rest.Holiday else Rest.Weekend

                LunchBreak in sessions -> LunchBreak
                PreOpen in sessions -> PreOpen
                else -> Closed
            }
        }

        /** [ofMarkets] 的字符串 region 版。 */
        fun ofRegions(instant: Instant, regions: Iterable<String>): MarketSession =
            ofMarkets(instant, regions.map { Market.fromRegion(it) })

        /** 「现在」的订阅并集时段（[clock] 可注入伪时钟）。 */
        fun ofRegions(clock: BeijingClock, regions: Iterable<String>): MarketSession =
            ofRegions(clock.now(), regions)
    }
}
