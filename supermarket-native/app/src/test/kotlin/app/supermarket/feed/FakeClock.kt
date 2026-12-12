package app.supermarket.feed

import kotlin.time.Clock
import kotlin.time.Instant

/**
 * 伪时钟：只走我们拨的表，不看墙钟。
 * 棘轮 / 未来时间戳测试靠它钉住 `now`。
 */
class FakeClock(private var millis: Long = DEFAULT_MILLIS) : Clock {

    override fun now(): Instant = Instant.fromEpochMilliseconds(millis)

    fun nowMillis(): Long = millis

    fun advance(deltaMs: Long) {
        millis += deltaMs
    }

    fun set(ms: Long) {
        millis = ms
    }

    private companion object {
        /** 2001-09-09 01:46:40 UTC —— 避开 0 附近任何溢出巧合 */
        const val DEFAULT_MILLIS = 1_000_000_000_000L
    }
}
