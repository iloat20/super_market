package app.supermarket.source

import app.supermarket.common.BEIJING_ZONE
import app.supermarket.model.Quote
import app.supermarket.model.TradingStatus
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.toInstant
import org.junit.Assert.assertEquals

/**
 * 表驱动测试的共用支撑：期望行模型 + 断言 + 报文字节构造。
 * （只服务测试；协议事实的出处在各源文件的注释里。）
 */

/** 期望的 [Quote]：字段全量断言（浮点 1e-9 容差），时间戳精确到毫秒。 */
data class ExpectedQuote(
    val code: String,
    val region: String,
    val price: Double,
    val previousClose: Double = 0.0,
    val open: Double = 0.0,
    val high: Double = 0.0,
    val low: Double = 0.0,
    val change: Double = 0.0,
    val changePercent: Double = 0.0,
    val volume: Double = 0.0,
    val turnover: Double = 0.0,
    val tradingStatus: TradingStatus = TradingStatus.UNKNOWN,
    val timestampMillis: Long? = null,
)

private const val EPS = 1e-9

fun assertQuote(expected: ExpectedQuote, actual: Quote) {
    assertEquals("code", expected.code, actual.code)
    assertEquals("region", expected.region, actual.region)
    assertEquals("price", expected.price, actual.price, EPS)
    assertEquals("previousClose", expected.previousClose, actual.previousClose, EPS)
    assertEquals("open", expected.open, actual.open, EPS)
    assertEquals("high", expected.high, actual.high, EPS)
    assertEquals("low", expected.low, actual.low, EPS)
    assertEquals("change", expected.change, actual.change, EPS)
    assertEquals("changePercent", expected.changePercent, actual.changePercent, EPS)
    assertEquals("volume", expected.volume, actual.volume, EPS)
    assertEquals("turnover", expected.turnover, actual.turnover, EPS)
    assertEquals("tradingStatus", expected.tradingStatus, actual.tradingStatus)
    assertEquals("timestampMillis", expected.timestampMillis, actual.timestampMillis)
}

fun assertQuotes(expected: List<ExpectedQuote>, actual: List<Quote>) {
    assertEquals("行数", expected.size, actual.size)
    expected.zip(actual).forEach { (e, a) -> assertQuote(e, a) }
}

/**
 * 挂钟字段（**北京时域**）→ epoch 毫秒（测试期望值用；与解析器同一时域）。
 *
 * 不再用 `GregorianCalendar` 读设备默认时区：`BeijingClock` 约定所有行情时间戳
 * 都是「北京挂钟折算的瞬间」，期望值跟着设备时区走的话，CI/开发机不在东八区
 * 就会整表漂 8 小时（2026-12-22 修正）。
 */
fun wireMillis(y: Int, mo: Int, d: Int, h: Int, mi: Int, s: Int): Long =
    LocalDateTime(y, mo, d, h, mi, s).toInstant(BEIJING_ZONE).toEpochMilliseconds()

/**
 * 报文字节：新浪/腾讯是 GBK——把（含中文的）fixture 串按 GBK 编成字节，
 * 就是线上真实字节；解析器侧用 ISO-8859-1 逐字节透传，只认 ASCII 数值字段。
 */
fun wireBytes(gbkText: String): ByteArray = gbkText.toByteArray(charset("GBK"))

/** 东财/搜索是 UTF-8 JSON。 */
fun utf8Bytes(text: String): ByteArray = text.toByteArray(Charsets.UTF_8)

/** 逐字节透传构造（拉丁一路，用于塞非法 GBK 字节的用例）。 */
fun latin1Bytes(text: String): ByteArray = text.toByteArray(Charsets.ISO_8859_1)
