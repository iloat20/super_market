package app.supermarket.source

import app.supermarket.core.SinaNative
import app.supermarket.model.StockConfig
import app.supermarket.model.TradingStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 原生层 **ABI 契约**的 Kotlin 半边。
 *
 * 为什么要在 JVM 上测：`.so` 只能在真机/模拟器里加载，但这不代表偏移量可以「到真机再说」。
 * Rust 侧的 `record_layout_is_stable_and_roundtrips` 钉住写端，这里钉住读端 ——
 * 两边都过，才敢说「同一份 88 字节」。
 *
 * 布局（与 `src/jni_bridge.rs` / `QuoteRec::write_to` 一致）：
 * `0` idx:Int · `4` status:Int · `8` price · `16` change · `24` changePct ·
 * `32` prevClose · `40` open · `48` high · `56` low · `64` volume · `72` turnover ·
 * `80` ts:Long（`yyyyMMddHHmmss`）。
 */
class SinaNativeAbiTest {

    private val stock = StockConfig("000651", "格力电器", "SZ")

    private fun buffer(records: Int): ByteBuffer =
        ByteBuffer.allocateDirect(records * SinaNative.RECORD_BYTES).order(ByteOrder.LITTLE_ENDIAN)

    /** 往缓冲里按契约写一条记录；[idx] 故意允许越界，用来测丢弃。 */
    private fun put(
        buf: ByteBuffer,
        slot: Int,
        idx: Int,
        status: Int,
        price: Double,
        ts: Long,
    ) {
        val at = slot * SinaNative.RECORD_BYTES
        buf.putInt(at, idx)
        buf.putInt(at + 4, status)
        buf.putDouble(at + 8, price)
        buf.putDouble(at + 16, 0.59)
        buf.putDouble(at + 24, 1.5066)
        buf.putDouble(at + 32, 39.16)
        buf.putDouble(at + 40, 39.10)
        buf.putDouble(at + 48, 39.90)
        buf.putDouble(at + 56, 39.05)
        buf.putDouble(at + 64, 65_173_875.0)
        buf.putDouble(at + 72, 752_536_297.04)
        buf.putLong(at + 80, ts)
    }

    @Test
    fun `记录宽度是 88 且按 8 字节对齐`() {
        assertEquals(88, SinaNative.RECORD_BYTES)
        assertEquals(0, SinaNative.RECORD_BYTES % 8)
    }

    @Test
    fun `按偏移量解出一条完整行情`() {
        val buf = buffer(1)
        put(buf, 0, idx = 0, status = SinaNative.STATUS_NORMAL, price = 39.75, ts = 20_261_211_150_000L)

        val quotes = decodeRecords(buf, 1, listOf(stock))
        assertEquals(1, quotes.size)
        val q = quotes[0]
        assertEquals("000651", q.code)
        assertEquals("SZ", q.region)
        assertEquals(39.75, q.price, 1e-9)
        assertEquals(0.59, q.change, 1e-9)
        assertEquals(1.5066, q.changePercent, 1e-9)
        assertEquals(39.16, q.previousClose, 1e-9)
        assertEquals(39.10, q.open, 1e-9)
        assertEquals(39.90, q.high, 1e-9)
        assertEquals(39.05, q.low, 1e-9)
        assertEquals(65_173_875.0, q.volume, 1e-3)
        assertEquals(752_536_297.04, q.turnover, 1e-3)
        assertEquals(TradingStatus.NORMAL, q.tradingStatus)
        assertEquals(wireMillis(2026, 12, 11, 15, 0, 0), q.timestampMillis)
    }

    @Test
    fun `时间戳压缩整数解回与 Kotlin 路径同一个毫秒值`() {
        // 两条路径都走 checkedMillis：原生只负责分解，时区折算仍在 Kotlin
        val buf = buffer(1)
        put(buf, 0, 0, SinaNative.STATUS_NORMAL, 39.75, 20_261_211_095_954L)
        val q = decodeRecords(buf, 1, listOf(stock)).single()
        assertEquals(wireMillis(2026, 12, 11, 9, 59, 54), q.timestampMillis)
    }

    @Test
    fun `时间戳为 0 的记录被丢弃`() {
        val buf = buffer(1)
        put(buf, 0, 0, SinaNative.STATUS_NORMAL, 39.75, 0L)
        assertTrue(decodeRecords(buf, 1, listOf(stock)).isEmpty())
    }

    @Test
    fun `下标越界的记录被丢弃而不是取错股票`() {
        val buf = buffer(2)
        put(buf, 0, idx = 7, status = SinaNative.STATUS_NORMAL, price = 1.0, ts = 20_261_211_150_000L)
        put(buf, 1, idx = 0, status = SinaNative.STATUS_NORMAL, price = 39.75, ts = 20_261_211_150_000L)
        val quotes = decodeRecords(buf, 2, listOf(stock))
        assertEquals(1, quotes.size)
        assertEquals(39.75, quotes[0].price, 1e-9)
    }

    @Test
    fun `wire 状态码映射到业务枚举`() {
        val cases = listOf(
            SinaNative.STATUS_NORMAL to TradingStatus.NORMAL,
            SinaNative.STATUS_SUSPENDED to TradingStatus.SUSPENDED,
            SinaNative.STATUS_DELISTED to TradingStatus.DELISTED,
            SinaNative.STATUS_UNKNOWN to TradingStatus.UNKNOWN,
            99 to TradingStatus.UNKNOWN,
        )
        cases.forEachIndexed { i, (wire, expected) ->
            val buf = buffer(1)
            put(buf, 0, 0, wire, 39.75, 20_261_211_150_000L)
            assertEquals("wire=$wire", expected, decodeRecords(buf, 1, listOf(stock)).single().tradingStatus)
        }
    }

    @Test
    fun `缓冲容量按记录数估算且可复用`() {
        val a = SinaNative.buffer(3)
        assertTrue(a.capacity() >= 3 * SinaNative.RECORD_BYTES)
        assertEquals(ByteOrder.LITTLE_ENDIAN, a.order())
        val again = SinaNative.buffer(1)
        assertTrue("同一线程内应复用同一块缓冲", a === again)
    }

    @Test
    fun `JVM 上没有 so 时原生路径关闭且解析仍走 Kotlin 实现`() {
        // 单测 JVM 加载不了 Android .so：必须静默降级，而不是抛
        assertFalse(SinaNative.available)
        assertEquals(-1, SinaNative.parse(ByteArray(0), arrayOf("sz000651"), SinaNative.buffer(1)))

        val wire = wireBytes("""var hq_str_sz000651="格力电器,38.500,38.900,38.320,38.880,38.100,38.310,38.320,12345678,474000000.000,100,38.310,200,38.300,300,38.290,400,38.280,500,38.270,100,38.320,200,38.330,300,38.340,400,38.350,500,38.360,2026-11-03,15:00:00,00";""")
        val quotes = SinaSource().parseBatchQuotes(wire, listOf(stock))
        assertEquals(1, quotes.size)
        assertEquals(38.32, quotes[0].price, 1e-9)
    }
}
