package app.supermarket.ui

import app.supermarket.common.BEIJING_ZONE
import java.util.TimeZone
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.toInstant
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 行情时间的显示时区（W35）。
 *
 * 报价时间戳是**北京字段**折算出的瞬间（[app.supermarket.common.beijingToInstant]），
 * 展示若再折一次设备时区，出差时会出现「页头 15:35、详情更新时间 08:35」。
 * 这里把设备时区钉在伦敦，证明显示不跟着它走。
 */
class FormatBeijingTimeTest {

    private fun beijing(y: Int, m: Int, d: Int, h: Int, min: Int, sec: Int = 0): Long =
        LocalDateTime(y, m, d, h, min, sec).toInstant(BEIJING_ZONE).toEpochMilliseconds()

    @Test
    fun `更新时间固定北京时区，不受设备时区影响`() {
        val original = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("Europe/London"))
            val t = beijing(2026, 12, 11, 15, 35, 45)
            assertEquals("15:35:45", formatUpdateTime(t, t))
        } finally {
            TimeZone.setDefault(original)
        }
    }

    @Test
    fun `跨日补日期，按北京日历判`() {
        val now = beijing(2026, 12, 11, 9, 0)
        val lastClose = beijing(2026, 12, 10, 15, 0)
        assertEquals("12-10 15:00", formatUpdateTime(lastClose, now))
    }

    @Test
    fun `没有时间戳给占位`() {
        assertEquals("--", formatUpdateTime(null, beijing(2026, 12, 11, 9, 0)))
    }
}
