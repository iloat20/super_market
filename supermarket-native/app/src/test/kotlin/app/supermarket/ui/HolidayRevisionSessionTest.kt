package app.supermarket.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import app.supermarket.common.BEIJING_ZONE
import app.supermarket.common.BeijingClock
import app.supermarket.common.HolidayOverlay
import app.supermarket.common.Market
import app.supermarket.common.MarketHolidays
import app.supermarket.common.MarketSession
import app.supermarket.model.StockConfig
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.toInstant
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.time.Instant

/**
 * UI 对节假日 overlay 更新的**即时响应**（F7 接入 UI 的验收）。
 *
 * 场景：页头在 2028-01-03（周一）10:00 北京先显示「交易中」（2028 未被内置表覆盖，
 * 按交易日降级）；随后启动时拉到的 overlay 把这一天标成 A 股休市。`refresh = false`
 * 关掉了 30s 重判定时器——角标必须靠 `MarketHolidays.revision` 立刻变成「休市」，
 * 而不是等下一个定时器周期（甚至永远不变）。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xhdpi")
class HolidayRevisionSessionTest {

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val aShare = StockConfig(code = "600519", name = "贵州茅台", region = "SH")

    private fun clockAt(year: Int, month: Int, day: Int, hour: Int, minute: Int): BeijingClock {
        val fixed: Instant = LocalDateTime(year, month, day, hour, minute).toInstant(BEIJING_ZONE)
        return object : BeijingClock {
            override fun now(): Instant = fixed
        }
    }

    @After
    fun tearDown() {
        MarketHolidays.resetOverlay()
    }

    @Test
    fun sessionBadgeReactsToHolidayOverlayImmediatelyWithoutWaitingForTimer() {
        rule.setContent {
            SupermarketTheme {
                Box(Modifier.fillMaxSize()) {
                    QuoteListHeader(
                        stocks = listOf(aShare),
                        ticks = 0,
                        clock = clockAt(2028, 1, 3, 10, 0),
                        refresh = false,
                    )
                }
            }
        }
        // 无 overlay：2028 未被覆盖 → 降级按交易日 → 10:00 显示「交易中」
        rule.onNodeWithText("交易中").assertIsDisplayed()
        rule.onNodeWithText("休市").assertDoesNotExist()

        // 模拟节假日自动更新装入 overlay（主线程，与生产 installOverlay 同一线程模型）
        rule.runOnIdle {
            MarketHolidays.installOverlay(HolidayOverlay.of(fullDays = mapOf(Market.SH to setOf(20280103))))
        }
        rule.waitForIdle()
        // 定时器关着也必须立刻变「休市」
        rule.onNodeWithText("休市").assertIsDisplayed()
        rule.onNodeWithText("交易中").assertDoesNotExist()

        // 复位 overlay → 同样立刻回到「交易中」（revision 驱动，不是一次性）
        rule.runOnIdle { MarketHolidays.resetOverlay() }
        rule.waitForIdle()
        rule.onNodeWithText("交易中").assertIsDisplayed()
        rule.onNodeWithText("休市").assertDoesNotExist()
    }

    @Test
    fun perRegionSessionsReactToOverlayForTheirOwnMarketOnly() {
        val clock = clockAt(2028, 1, 3, 10, 0)
        var sessions: Map<String, MarketSession> = emptyMap()
        rule.setContent {
            sessions = rememberSessionsByRegion(clock, listOf("SH", "HK"), refresh = false)
        }
        rule.waitForIdle()
        assertEquals(MarketSession.Trading, sessions["SH"])
        assertEquals(MarketSession.Trading, sessions["HK"])

        rule.runOnIdle {
            MarketHolidays.installOverlay(HolidayOverlay.of(fullDays = mapOf(Market.SH to setOf(20280103))))
        }
        rule.waitForIdle()
        // 只有被 overlay 标成休市的 SH 变 Rest.Holiday；HK 当天照常交易
        assertEquals(MarketSession.Rest.Holiday, sessions["SH"])
        assertEquals(MarketSession.Trading, sessions["HK"])
    }
}