package app.supermarket.source

import app.supermarket.common.BEIJING_ZONE
import app.supermarket.model.StockConfig
import java.util.TimeZone
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.toInstant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * D 审查 F3（2026-12-22）：报文时间戳必须按**北京时域**折算，不读设备默认时区。
 *
 * `BeijingClock` 的不变式：所有行情时间戳都是「北京挂钟折算的瞬间」，freshness /
 * 未来戳守卫再拿它和北京时域的 `now` 相减。之前的解析层用 `GregorianCalendar`
 * （设备默认时区）折算：设备不在东八区时，整批时间戳会漂 8 小时，freshness 判定
 * 与跨源同刻裁决一起失真；而展示层（D6）早已按北京时区格式化——两头口径不一致。
 */
class BeijingEpochTest {

    private val sh = StockConfig("600519", "贵州茅台", "SH")
    private val sz = StockConfig("000001", "平安银行", "SZ")

    private val shLine =
        """var hq_str_sh600519="贵州茅台,1450.000,1460.000,1455.500,1465.000,1448.000,1455.000,1455.500,25123456,36300000000.000,100,1455.000,200,1454.900,300,1454.800,400,1454.700,500,1454.600,600,1455.600,700,1455.700,800,1455.800,900,1455.900,1000,1456.000,2026-11-03,10:04:54,00,";"""

    private val tencentLine =
        """v_sz000001="51~平安银行~000001~11.48~11.54~11.56~651667~320000~331667~100~11.48~200~11.49~300~11.50~400~11.51~500~11.52~600~11.53~700~11.54~800~11.55~900~11.56~100~11.57~~20261103100451~-0.06~-0.52~11.70~11.42~11.48/651667/752453594~651667~75245";"""

    private fun beijing(y: Int, mo: Int, d: Int, h: Int, mi: Int, s: Int): Long =
        LocalDateTime(y, mo, d, h, mi, s).toInstant(BEIJING_ZONE).toEpochMilliseconds()

    private fun <T> withDefaultZone(id: String, block: () -> T): T {
        val original = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone(id))
            return block()
        } finally {
            TimeZone.setDefault(original)
        }
    }

    @Test
    fun `设备时区为伦敦时，新浪报文时间戳仍按北京时域折算`() {
        val expected = beijing(2026, 11, 3, 10, 4, 54)
        val quote = withDefaultZone("Europe/London") {
            SinaSource().parseBatchQuotes(wireBytes(shLine), listOf(sh)).single()
        }
        assertEquals(expected, quote.timestampMillis)
    }

    @Test
    fun `设备时区为纽约时，腾讯报文时间戳仍按北京时域折算`() {
        val expected = beijing(2026, 11, 3, 10, 4, 51)
        val quote = withDefaultZone("America/New_York") {
            TencentSource().parseBatchQuotes(wireBytes(tencentLine), listOf(sz)).single()
        }
        assertEquals(expected, quote.timestampMillis)
    }

    @Test
    fun `checkedMillis 固定北京时域，不跟设备时区漂移`() {
        val expected = beijing(2026, 11, 3, 10, 4, 54)
        assertEquals(expected, withDefaultZone("Europe/London") { checkedMillis(2026, 11, 3, 10, 4, 54) })
        assertEquals(expected, withDefaultZone("America/New_York") { checkedMillis(2026, 11, 3, 10, 4, 54) })
    }

    @Test
    fun `日历上不存在的日期判 null，不归一化成别的日期`() {
        assertNull(checkedMillis(2026, 2, 31, 10, 0, 0))
        assertNull(checkedMillis(2026, 4, 31, 10, 0, 0))
        assertNull(checkedMillis(2026, 13, 1, 10, 0, 0))
        assertNull(checkedMillis(2026, 11, 3, 25, 0, 0))
    }
}