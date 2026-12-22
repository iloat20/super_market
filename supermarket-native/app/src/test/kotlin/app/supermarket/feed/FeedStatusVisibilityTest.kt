package app.supermarket.feed

import app.supermarket.common.BeijingClock
import app.supermarket.common.MarketSession
import kotlin.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * W26 / W37 回归：**只在「该有报价」的时段显示覆盖缺口**。
 *
 * 盘前（09:13）、集合竞价、午休、收盘后、周末，数据源本来就不给新价；引擎判
 * 「本轮没返回行情」是事实，但不是故障。显示只由时段决定，判断留在状态机。
 *
 * 时间用 UTC 给（北京 09:13 = UTC 01:13），避免依赖本机时区。
 */
class FeedStatusVisibilityTest {

    private class FixedClock(private val instant: Instant) : BeijingClock {
        override fun now(): Instant = instant
    }

    private fun sessionAt(utc: String, date: String = "2026-12-14", regions: List<String> = listOf("SH")): MarketSession =
        MarketSession.ofRegions(FixedClock(Instant.parse("${date}T${utc}Z")), regions)

    private val gap = "本轮有 3 只标的没返回行情，暂时还没有报价"

    @Test
    fun preOpenHidesCoverageGap() {
        // 09:13 / 09:05 北京 = 01:13 / 01:05 UTC：盘前连撮合都没开始
        assertNull(FeedStatus.Connected(gap).visibleError(sessionAt("01:13:00")))
        assertNull(FeedStatus.Connected(gap).visibleError(sessionAt("01:05:00")))
    }

    @Test
    fun callAuctionHidesCoverageGap() {
        // 09:16 / 09:29 北京 = 01:16 / 01:29 UTC
        assertNull(FeedStatus.Connected(gap).visibleError(sessionAt("01:16:00")))
        assertNull(FeedStatus.Connected(gap).visibleError(sessionAt("01:29:00")))
    }

    @Test
    fun continuousTradingShowsGap() {
        // 09:31 / 14:00 北京 = 01:31 / 06:00 UTC
        assertEquals(gap, FeedStatus.Connected(gap).visibleError(sessionAt("01:31:00")))
        assertEquals(gap, FeedStatus.Connected(gap).visibleError(sessionAt("06:00:00")))
    }

    @Test
    fun lunchBreakHidesCoverageGap() {
        // 12:30 北京 = 04:30 UTC（A 股午休；订阅里有港股时同样是午休）
        assertNull(FeedStatus.Connected(gap).visibleError(sessionAt("04:30:00")))
        assertNull(
            FeedStatus.Connected(gap)
                .visibleError(sessionAt("04:30:00", regions = listOf("SZ", "HK")))
        )
    }

    @Test
    fun closedAndWeekendHideCoverageGap() {
        // 20:00 北京 = 12:00 UTC（已收盘）
        assertNull(FeedStatus.Connected(gap).visibleError(sessionAt("12:00:00")))
        // 周六 10:00 北京 = 02:00 UTC（2026-12-19 是周六）
        assertNull(
            FeedStatus.Connected(gap)
                .visibleError(sessionAt("02:00:00", date = "2026-12-19"))
        )
    }

    @Test
    fun hardErrorAlsoHiddenDuringAuction() {
        // 竞价时段连「源都不通」也不弹：用户最不想在开盘前看到红条，
        // 开盘后 3s 轮询会自然把真实故障暴露出来。
        val error = FeedStatus.Error("行情源暂时都不通：timeout（已放慢到 6s 重试）")
        assertNull(error.visibleError(sessionAt("01:20:00")))
        assertEquals(
            "行情源暂时都不通：timeout（已放慢到 6s 重试）",
            error.visibleError(sessionAt("02:00:00")),
        )
    }

    @Test
    fun closedSessionStillShowsError() {
        val error = FeedStatus.Error("数据源配置错误：bad scheme")
        assertEquals("数据源配置错误：bad scheme", error.visibleError(sessionAt("12:00:00")))
    }
}