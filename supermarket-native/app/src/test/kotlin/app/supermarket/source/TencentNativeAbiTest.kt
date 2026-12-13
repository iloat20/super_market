package app.supermarket.source

import app.supermarket.core.SinaNative
import app.supermarket.core.TencentNative
import app.supermarket.model.StockConfig
import app.supermarket.model.TradingStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 腾讯侧的原生契约：**与新浪共用 88 字节记录**，所以差别只在于状态恒为 `UNKNOWN`
 * 与单位已由 Rust 换算完。这里钉住这两点，避免以后有人「顺手」给腾讯加状态码。
 */
class TencentNativeAbiTest {

    private val stock = StockConfig("000651", "格力电器", "SZ")

    @Test
    fun `腾讯记录的状态恒为 UNKNOWN`() {
        val buf = ByteBuffer.allocateDirect(SinaNative.RECORD_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        val at = 0
        buf.putInt(at, 0)
        buf.putInt(at + 4, SinaNative.STATUS_UNKNOWN) // Rust tencent.rs 固定写 3
        buf.putDouble(at + 8, 11.48)
        buf.putDouble(at + 16, -0.06)
        buf.putDouble(at + 24, -0.52)
        buf.putDouble(at + 32, 11.54)
        buf.putDouble(at + 40, 11.56)
        buf.putDouble(at + 48, 11.70)
        buf.putDouble(at + 56, 11.42)
        buf.putDouble(at + 64, 65_166_700.0) // 手×100 已在 Rust 换算
        buf.putDouble(at + 72, 752_450_000.0) // 万元×1e4 已在 Rust 换算
        buf.putLong(at + 80, 20_261_103_100_451L)

        val q = decodeRecords(buf, 1, listOf(stock)).single()
        assertEquals(TradingStatus.UNKNOWN, q.tradingStatus)
        assertEquals(11.48, q.price, 1e-9)
        assertEquals(65_166_700.0, q.volume, 1e-3)
        assertEquals(752_450_000.0, q.turnover, 1e-3)
    }

    @Test
    fun `JVM 无 so 时腾讯路径静默降级`() {
        assertFalse(TencentNative.available)
        assertEquals(-1, TencentNative.parse(ByteArray(0), arrayOf("sz000651"), SinaNative.buffer(1)))

        // 38 字段（含 [29] 空位）
        val fields = mutableListOf("51", "格力电器", "000651", "38.32", "38.90", "38.50", "12345678", "1", "2")
        repeat(20) { fields.add("0") }
        fields.add("") // [29] 天然空位
        fields.add("20261103150000") // [30]
        fields.add("-0.58")
        fields.add("-1.49")
        fields.add("38.88")
        fields.add("38.10")
        fields.add("38.32/12345678/474000000")
        fields.add("12345678")
        fields.add("47400") // 万元
        val wire = "v_sz000651=\"${fields.joinToString("~")}\";".toByteArray(Charsets.ISO_8859_1)

        val q = TencentSource().parseBatchQuotes(wire, listOf(stock)).single()
        assertEquals(38.32, q.price, 1e-9)
        assertEquals(12_345_678.0 * 100, q.volume, 1e-3)
        assertEquals(47_400.0 * 10_000, q.turnover, 1e-3)
        assertEquals(TradingStatus.UNKNOWN, q.tradingStatus)
        assertTrue(q.hasFiniteNumbers)
    }
}
