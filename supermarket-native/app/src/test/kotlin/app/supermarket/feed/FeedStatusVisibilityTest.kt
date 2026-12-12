package app.supermarket.feed

import app.supermarket.common.BeijingClock
import app.supermarket.common.MarketSession
import kotlin.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * W26 回归：集合竞价时**不出错误提示条**。
 *
 * 竞价的真相是「还没成交」，不是「行情坏了」；引擎把「本轮没返回行情」判成缺口
 * 是事实，但显示要由时段决定。这里锁的是那条显示规则本身，不启动 Compose。
 *
 * 时间用 UTC 给（北京 09:16 = UTC 01:16），避免依赖本机时区。
 */
class FeedStatusVisibilityTest {

    private class FixedClock(private val instant: Instant) : BeijingClock {
        override fun now(): Instant = instant
    }

    private fun sessionAt(utc: String): MarketSession =
        MarketSession.ofRegions(FixedClock(Instant.parse("2026-12-14T${utc}Z")), listOf("SH"))

    private val gap = "本轮有 1 只标的没返回行情，它们会停在旧价"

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
