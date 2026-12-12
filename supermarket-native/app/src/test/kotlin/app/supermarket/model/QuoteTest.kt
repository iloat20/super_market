package app.supermarket.model

import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse

import org.junit.Assert.assertTrue

/**
 * 模型层契约测试。对应 Flutter 版 `quote_test.dart` / `price_tick_test.dart`
 * 的语义断言（不用 1:1 抄 case，但不变式必须守住）。
 */
class QuoteTest {

    @Test
    fun `empty quote has no data and flat trend`() {
        val q = Quote.empty("600519", "SH")
        assertFalse(q.hasData)
        assertEquals(QuoteTrend.FLAT, q.trend)
        assertEquals(TradingStatus.UNKNOWN, q.tradingStatus)
    }

    @Test
    fun `trend follows change when nonzero`() {
        assertEquals(QuoteTrend.UP, quoteOf(change = 1.0).trend)
        assertEquals(QuoteTrend.DOWN, quoteOf(change = -1.0).trend)
        assertEquals(QuoteTrend.FLAT, quoteOf(change = 0.0).trend)
    }

    @Test
    fun `trend falls back to changePercent when change is zero`() {
        assertEquals(QuoteTrend.UP, quoteOf(change = 0.0, pct = 2.5).trend)
        assertEquals(QuoteTrend.DOWN, quoteOf(change = 0.0, pct = -2.5).trend)
    }

    @Test
    fun `hasFiniteNumbers rejects infinite derived change`() {
        // 有限但极大的现价能让 changePercent 溢出成 Infinity —— 入库闸必须拦
        val q = quoteOf(price = 1e308, change = 1e308, pct = Double.POSITIVE_INFINITY)
        assertFalse(q.hasFiniteNumbers)

        assertTrue(quoteOf().hasFiniteNumbers)
    }

    @Test
    fun `trading status maps from ts field`() {
        assertEquals(TradingStatus.NORMAL, TradingStatus.fromCode(0))
        assertEquals(TradingStatus.SUSPENDED, TradingStatus.fromCode(1))
        assertEquals(TradingStatus.DELISTED, TradingStatus.fromCode(2))
        assertEquals(TradingStatus.HALTED, TradingStatus.fromCode(3))
        assertEquals(TradingStatus.UNKNOWN, TradingStatus.fromCode(null))
        assertEquals(TradingStatus.UNKNOWN, TradingStatus.fromCode(99))
    }

    @Test
    fun `abnormal status flags suspended delisted halted`() {
        assertTrue(TradingStatus.SUSPENDED.isAbnormal)
        assertTrue(TradingStatus.DELISTED.isAbnormal)
        assertTrue(TradingStatus.HALTED.isAbnormal)
        assertFalse(TradingStatus.NORMAL.isAbnormal)
        assertFalse(TradingStatus.UNKNOWN.isAbnormal)
    }

    @Test
    fun `stock key is code at region`() {
        assertEquals("600519@SH", StockConfig("600519", "贵州茅台", "SH").key)
        // 000001 沪深撞车必须能区分
        assertEquals(
            StockConfig("000001", "平安银行", "SZ").key,
            "000001@SZ",
        )
    }

    // ── QuoteArbiter：同刻裁决（Flutter shouldApplyQuote 的不变式）──────

    @Test
    fun `arbiter accepts first quote`() {
        assertTrue(QuoteArbiter.shouldApply(null, quoteOf(t = 100)))
    }

    @Test
    fun `arbiter accepts newer timestamp`() {
        val old = quoteOf(t = 100)
        val new = quoteOf(t = 200)
        assertTrue(QuoteArbiter.shouldApply(old, new))
    }

    @Test
    fun `arbiter rejects older timestamp`() {
        val old = quoteOf(t = 200)
        val new = quoteOf(t = 100)
        assertFalse(QuoteArbiter.shouldApply(old, new))
    }

    @Test
    fun `arbiter rejects future timestamp more than one day ahead`() {
        // 防脏时间戳永久封死棘轮：`> now + 1day` 的丢弃由轮询层做，
        // arbiter 只管新旧；这里锁「旧的赢」这一条
        val old = quoteOf(t = 1_000_000)
        val new = quoteOf(t = 1_000_000 - 1)
        assertFalse(QuoteArbiter.shouldApply(old, new))
    }

    @Test
    fun `arbiter same timestamp falls back to source priority`() {
        val snap = quoteOf(t = 100, source = QuoteSource.SNAPSHOT)
        val backfill = quoteOf(t = 100, source = QuoteSource.BACKFILL)
        // 同刻：SNAPSHOT（轮询）优先于 BACKFILL（回填）——回填不能盖掉轮询
        assertFalse(QuoteArbiter.shouldApply(snap, backfill))
        // 反过来：轮询可以盖掉回填
        assertTrue(QuoteArbiter.shouldApply(backfill, snap))
    }

    @Test
    fun `arbiter allows same timestamp same source different frame`() {
        val old = quoteOf(t = 100)
        val new = quoteOf(t = 100)
        assertTrue(QuoteArbiter.shouldApply(old, new))
    }

    @Test
    fun `arbiter allows when either timestamp is missing`() {
        assertTrue(QuoteArbiter.shouldApply(quoteOf(t = null), quoteOf(t = 100)))
        assertTrue(QuoteArbiter.shouldApply(quoteOf(t = 100), quoteOf(t = null)))
    }

    // ── Kline ─────────────────────────────────────────────

    @Test
    fun `kline valid when prices are ordered`() {
        assertTrue(klineOf().isValid)
    }

    @Test
    fun `kline invalid when high below low`() {
        assertFalse(klineOf(high = 10.0, low = 20.0).isValid)
    }

    @Test
    fun `kline invalid when close above high`() {
        assertFalse(klineOf(high = 15.0, close = 20.0).isValid)
    }

    @Test
    fun `kline invalid when volume negative`() {
        assertFalse(klineOf(volume = -1.0).isValid)
    }

    @Test
    fun `kline invalid when price not finite`() {
        assertFalse(klineOf(close = Double.NaN).isValid)
        assertFalse(klineOf(open = Double.POSITIVE_INFINITY).isValid)
    }

    // ── helpers ───────────────────────────────────────────

    private fun quoteOf(
        change: Double = 0.0,
        pct: Double = 0.0,
        price: Double = 10.0,
        t: Long? = 100L,
        source: QuoteSource = QuoteSource.SNAPSHOT,
    ): Quote = Quote(
        code = "600519",
        price = price,
        change = change,
        changePercent = pct,
        timestampMillis = t,
        source = source,
    )

    private fun klineOf(
        open: Double = 10.0,
        close: Double = 11.0,
        high: Double = 12.0,
        low: Double = 9.0,
        volume: Double = 100.0,
    ): Kline = Kline(
        time = "2026-11-03",
        open = open,
        close = close,
        high = high,
        low = low,
        volume = volume,
    )
}
