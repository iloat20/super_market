package app.supermarket.common

import app.supermarket.model.Quote
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `QuoteFreshness` 的逐条对照（Flutter `test/quote_freshness_test.dart` 同语义）。
 *
 * 这一组用例守的是「说错话」：昨日收盘价绝不能被播报成实时价。
 */
class QuoteFreshnessTest {

    private val now = 1_700_000_000_000L
    private val minute = 60_000L

    private fun quote(
        price: Double = 12.34,
        stamp: Long? = now,
    ) = Quote(code = "600519", price = price, timestampMillis = stamp)

    @Test
    fun noDataIsNeitherLiveNorStale() {
        // 首屏占位既不是实时也不是快照：界面对它另有「—」的呈现
        assertFalse(QuoteFreshness.isStale(quote(price = 0.0), now))
        assertNull(QuoteFreshness.staleInMillis(quote(price = 0.0), now))
    }

    @Test
    fun missingTimestampIsStale() {
        // 说不清什么时候的价，就不能叫实时
        assertTrue(QuoteFreshness.isStale(quote(stamp = null), now))
        assertNull(QuoteFreshness.staleInMillis(quote(stamp = null), now))
    }

    @Test
    fun freshQuoteIsNotStale() {
        val q = quote(stamp = now - minute)
        assertFalse(QuoteFreshness.isStale(q, now))
        assertEquals(4 * minute, QuoteFreshness.staleInMillis(q, now))
    }

    @Test
    fun exactlyAtThresholdIsStillFresh() {
        // isStale 是开区间：正好 5 分钟算实时，下一秒才翻转
        val q = quote(stamp = now - QuoteFreshness.STALE_AFTER_MILLIS)
        assertFalse(QuoteFreshness.isStale(q, now))
        assertEquals(0L, QuoteFreshness.staleInMillis(q, now))
    }

    @Test
    fun oneMillisecondPastThresholdIsStale() {
        val q = quote(stamp = now - QuoteFreshness.STALE_AFTER_MILLIS - 1)
        assertTrue(QuoteFreshness.isStale(q, now))
        assertNull(QuoteFreshness.staleInMillis(q, now))
    }

    @Test
    fun smallFutureSkewIsTolerated() {
        // 服务端时间戳比本地快一分钟：不因此误标快照，且剩余时间被钳到一个判决线
        val q = quote(stamp = now + minute)
        assertFalse(QuoteFreshness.isStale(q, now))
        assertEquals(QuoteFreshness.STALE_AFTER_MILLIS, QuoteFreshness.staleInMillis(q, now))
    }

    @Test
    fun largeFutureSkewMeansClockWentBack() {
        // 超前超过一个判决线：本地时钟被调回了，宁可标陈旧，也不把旧价说成实时
        val q = quote(stamp = now + QuoteFreshness.STALE_AFTER_MILLIS + minute)
        assertTrue(QuoteFreshness.isStale(q, now))
    }

    @Test
    fun yesterdaysCloseIsStale() {
        // 2026-11-05 真机事故的同型场景：盘前打开，手里是上一交易日收盘价
        val q = quote(stamp = now - 18 * 60 * minute)
        assertTrue(QuoteFreshness.isStale(q, now))
        assertNull(QuoteFreshness.staleInMillis(q, now))
    }

    @Test
    fun thresholdMatchesSpec() {
        // 判决线本身进 SPEC：改了必须改文档
        assertEquals(5 * 60 * 1000L, QuoteFreshness.STALE_AFTER_MILLIS)
        assertEquals(QuoteFreshness.STALE_AFTER_MILLIS, QuoteFreshness.STALE_AFTER.inWholeMilliseconds)
    }

    // ── W38：盘前把昨收当现价的识别 ─────────────────────────

    private fun flatQuote(price: Double = 16.81) =
        Quote(code = "01378", price = price, region = "HK", change = 0.0, changePercent = 0.0)

    @Test
    fun preOpenFlatQuoteIsReadAsLastClose() {
        // 09:13 的真机：16.81 / 0.00 0.00% —— 一笔成交都没有，这个 0 是占位
        assertTrue(flatQuote().showsLastCloseOnly(MarketSession.PreOpen))
        assertTrue(flatQuote().showsLastCloseOnly(MarketSession.CallAuction))
    }

    @Test
    fun tradingFlatQuoteKeepsItsZero() {
        // 盘中真平盘（现价 = 昨收）是有信息量的，不能改口叫「收盘」
        assertFalse(flatQuote().showsLastCloseOnly(MarketSession.Trading))
        assertFalse(flatQuote().showsLastCloseOnly(MarketSession.LunchBreak))
        assertFalse(flatQuote().showsLastCloseOnly(MarketSession.Closed))
    }

    @Test
    fun auctionIndicativePriceKeepsItsChange() {
        // 港股竞价会给真实参考价（涨跌非 0），那种帧照常按涨跌渲染
        val indicative = Quote(
            code = "01378",
            price = 17.02,
            region = "HK",
            change = 0.15,
            changePercent = 0.89,
        )
        assertFalse(indicative.showsLastCloseOnly(MarketSession.CallAuction))
    }

    @Test
    fun noDataIsNotLastClose() {
        // 无行情占位走「--」，不归这条规则管
        assertFalse(flatQuote(price = 0.0).showsLastCloseOnly(MarketSession.PreOpen))
    }
}
