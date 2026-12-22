package app.supermarket.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import app.supermarket.common.BEIJING_ZONE
import app.supermarket.common.BeijingClock
import app.supermarket.model.StockConfig
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.toInstant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.time.Instant

/**
 * 页头行为（太极入口 / 秒表 / 并集时段角标）。
 *
 * 时钟全部钉死：否则同一份断言在 09:20 是「集合竞价」、15:30 是「已收盘」，
 * 测试自己会随钟点失效（Flutter 版同样纪律）。`refresh = false` 关掉 1s/30s
 * 定时器——钉死时钟下值恒定，但无限定时器会让 `waitForIdle` 等不到静止。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xhdpi")
class QuoteListHeaderTest {

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val aShare = StockConfig(code = "600519", name = "贵州茅台", region = "SH")
    private val hkShare = StockConfig(code = "00700", name = "腾讯控股", region = "HK")

    /** 构造一个钉死时刻的北京时钟：`clockAt(2026, 12, 11, 10, 4, 54)`。 */
    private fun clockAt(year: Int, month: Int, day: Int, hour: Int, minute: Int, second: Int): BeijingClock {
        val fixed: Instant = LocalDateTime(year, month, day, hour, minute, second)
            .toInstant(BEIJING_ZONE)
        return object : BeijingClock {
            override fun now(): Instant = fixed
        }
    }

    @Test
    fun clockAndSessionBadgeUseSubscribedRegions() {
        rule.setContent {
            SupermarketTheme {
                Box(Modifier.fillMaxSize()) {
                    QuoteListHeader(
                        stocks = listOf(aShare),
                        ticks = 0,
                        clock = clockAt(2026, 12, 11, 10, 4, 54),
                        refresh = false,
                    )
                }
            }
        }
        rule.onNodeWithText("10:04:54").assertIsDisplayed()
        rule.onNodeWithText("交易中").assertIsDisplayed()
    }

    /**
     * 混合 A+H 时，A 股 15:00 收盘后港股仍交易到 16:10——角标不许写「已收盘」。
     * 这条就是「按订阅市场并集判定」的验收条件。
     */
    @Test
    fun sessionBadgeFollowsMarketUnionNotAShareOnly() {
        rule.setContent {
            SupermarketTheme {
                Box(Modifier.fillMaxSize()) {
                    QuoteListHeader(
                        stocks = listOf(aShare, hkShare),
                        ticks = 0,
                        clock = clockAt(2026, 12, 11, 15, 30, 0),
                        refresh = false,
                    )
                }
            }
        }
        rule.onNodeWithText("交易中").assertIsDisplayed()
        rule.onNodeWithText("已收盘").assertDoesNotExist()
    }

    @Test
    fun taijiOpensWatchlistAndIsLabeledForScreenReaders() {
        var opened = 0
        rule.setContent {
            SupermarketTheme {
                Box(Modifier.fillMaxSize()) {
                    QuoteListHeader(
                        stocks = listOf(aShare),
                        ticks = 0,
                        clock = clockAt(2026, 12, 11, 10, 4, 54),
                        refresh = false,
                        onOpenWatchlist = { opened++ },
                    )
                }
            }
        }
        val taiji = rule.onNodeWithContentDescription("订阅管理")
        taiji.assertIsDisplayed()
        taiji.performClick()
        assertEquals(1, opened)
    }

    /** 秒表走的是**北京挂钟**，不跟设备时区；单数字字段要补零。 */
    @Test
    fun clockTextIsBeijingWallClockWithZeroPadding() {
        rule.setContent {
            SupermarketTheme {
                Box(Modifier.fillMaxSize()) {
                    QuoteListHeader(
                        stocks = listOf(aShare),
                        ticks = 0,
                        clock = clockAt(2026, 12, 11, 9, 5, 3),
                        refresh = false,
                    )
                }
            }
        }
        rule.onNodeWithText("09:05:03").assertIsDisplayed()
    }

    @Test
    fun emptyWatchlistFallsBackToAShareSession() {
        rule.setContent {
            SupermarketTheme {
                Box(Modifier.fillMaxSize()) {
                    QuoteListHeader(
                        stocks = emptyList(),
                        ticks = 0,
                        clock = clockAt(2026, 12, 11, 10, 4, 54),
                        refresh = false,
                    )
                }
            }
        }
        // 空订阅退回 A 股口径（MarketSession.ofRegions 的既定行为）
        rule.onNodeWithText("10:04:54").assertIsDisplayed()
        rule.onNodeWithText("交易中").assertIsDisplayed()
    }

    @Test
    fun formatClockTicksWithSeconds() {
        val a = formatClock(clockAt(2026, 12, 11, 10, 4, 54).now())
        val b = formatClock(clockAt(2026, 12, 11, 10, 4, 55).now())
        assertEquals("10:04:54", a)
        assertNotEquals(a, b)
    }

    /**
     * 时段角标右缘 = 卡片右边（用户截图反馈：角标比卡片多探出一截）。
     * 卡片右边距就是列表的 contentPadding（[QuoteListGutter]），两处必须同一个值。
     */
    @Test
    fun sessionBadgeRightEdgeAlignsWithCardRightEdge() {
        rule.setContent {
            SupermarketTheme {
                Box(Modifier.fillMaxSize()) {
                    QuoteListHeader(
                        stocks = listOf(aShare),
                        ticks = 0,
                        clock = clockAt(2026, 12, 11, 10, 4, 54),
                        refresh = false,
                    )
                }
            }
        }
        val root = rule.onRoot().fetchSemanticsNode().boundsInRoot
        val badge = rule.onNodeWithContentDescription("市场时段：交易中")
            .fetchSemanticsNode().boundsInRoot
        val gutterPx = with(rule.density) { QuoteListGutter.toPx() }
        println("header-badge: badge=$badge root=$root gutter=$gutterPx")
        check(kotlin.math.abs((root.right - badge.right) - gutterPx) <= 1f) {
            "角标右缘距屏右 ${root.right - badge.right}px，卡片右边距 ${gutterPx}px，没对齐"
        }
    }
}

