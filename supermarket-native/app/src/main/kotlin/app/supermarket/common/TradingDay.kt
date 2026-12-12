package app.supermarket.common

import kotlin.time.Instant
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/**
 * 市场。报文 `r` 字段的取值域；一个市场 = 一套本地日历 + 一套交易时段。
 */
enum class Market {
    SH, SZ, HK, US;

    /**
     * 市场本地时区。
     *
     * 美股用 `America/New_York`——夏令时由 tzdb 自动处理（3 月第二周日 02:00 起、
     * 11 月第一周日 02:00 止），**替代 Dart 手写的 `_inUsDst` + `-12h/-13h`**：
     * 手写的那份规则和 tzdb 各自正确、合起来错的风险，就从这里删掉。
     * 沪深 `Asia/Shanghai`、港股 `Asia/Hong_Kong`——都是固定 +08:00、无夏令时。
     */
    val timeZone: TimeZone
        get() = when (this) {
            US -> TimeZone.of("America/New_York")
            HK -> TimeZone.of("Asia/Hong_Kong")
            SH, SZ -> TimeZone.of("Asia/Shanghai")
        }

    companion object {
        /**
         * 报文 `r` 字段 → 市场。空 / 未知（老报文没有 `r` 字段）落回 A 股口径，
         * 与 [MarketHolidays] 的未知市场归组一致，不引入第二个假设。
         */
        fun fromRegion(region: String): Market = when (region.uppercase()) {
            "US" -> US
            "HK" -> HK
            "SZ" -> SZ
            else -> SH
        }
    }
}

/**
 * 「某市场的交易日」——把**一个瞬间**折算成**一个日期键**的唯一实现。
 *
 * 为什么需要它：本项目里有两种时间，长得像但语义不同，混用不会报错，只会
 * 让图上的最后一根悄悄画错：
 *
 * | 来源 | 值 | 语义 |
 * | --- | --- | --- |
 * | [app.supermarket.model.Kline.time] | `2026-11-03` | **交易日标签**（腾讯日线的日期串） |
 * | [app.supermarket.model.Quote.timestampMillis] | epoch 毫秒 | **挂钟瞬间**（北京时间报文解析出的绝对时刻） |
 *
 * 直接拿后者的年月日当交易日用，对 A 股 / 港股恰好对（同一个时区、同一个
 * 日历日），对美股**恒定错一天**：北京 11-04 03:00 是美东 11-03 14:00，还在
 * 盘中；美股收盘 16:00 ET 已经是北京次日 04:00（夏令时）或 05:00（冬令时）。
 * 所以美股的交易日必须先折算成**美东挂钟**再取日历日。
 *
 * 折算规则（[Market.timeZone]）只有这一份。它同时被 [MarketSession]（判时段）
 * 和日 K 补丁（判交易日）消费——两处各写一遍就是下一个「各自正确、合起来错」。
 */
object TradingDay {

    /** 某个瞬间在 [market] 市场的本地挂钟（字段是市场钟点，与设备时区无关）。 */
    fun wallClockOf(instant: Instant, market: Market): LocalDateTime =
        instant.toLocalDateTime(market.timeZone)

    /** 某个瞬间在 [market] 市场所处的交易日（市场本地日历日）。 */
    fun tradingDayOf(instant: Instant, market: Market): LocalDate =
        wallClockOf(instant, market).date

    /**
     * 字符串 region 版（[app.supermarket.model.Quote.region] 直接进）。
     * 空 / 未知按 A 股（北京挂钟同日）口径——与 `Kline.time` 的标签口径一致。
     */
    fun tradingDayOf(instant: Instant, region: String): LocalDate =
        tradingDayOf(instant, Market.fromRegion(region))

    /** [app.supermarket.model.Quote.timestampMillis]（挂钟瞬间的 epoch 毫秒）直接进。 */
    fun tradingDayOf(timestampMillis: Long, region: String): LocalDate =
        tradingDayOf(Instant.fromEpochMilliseconds(timestampMillis), region)

    /**
     * 周六 / 周日。**先折算到市场本地日历再判星期**——北京周六凌晨美股周五
     * 还在交易，这是两地时差自然形成的「错位周末」。
     */
    fun isWeekend(date: LocalDate): Boolean =
        date.dayOfWeek == DayOfWeek.SATURDAY || date.dayOfWeek == DayOfWeek.SUNDAY

    /**
     * 该日历日是不是交易日：非周末、非法定节假日。
     * 半日市算交易日（只有早市，但当天确实开过市）。
     */
    fun isTradingDay(date: LocalDate, market: Market): Boolean =
        !isWeekend(date) && !MarketHolidays.isClosedOn(date, market)
}
