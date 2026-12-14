package app.supermarket.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.supermarket.common.BEIJING_ZONE
import app.supermarket.common.BeijingClock
import app.supermarket.feed.FakeHttp
import app.supermarket.model.IntradayPoint
import app.supermarket.model.Kline
import app.supermarket.model.Quote
import app.supermarket.model.StockConfig
import app.supermarket.source.KlineSource
import app.supermarket.store.KlineLoader
import java.net.URI
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.toInstant
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 详情页走势区的**失败态**（W35）。
 *
 * 两个曾经真实存在的缺陷：
 * 1. `ChartData.loading` 初值 true、加载完成后忘了归零 → `CHART_ERROR` 永远不出现，
 *    拉不到数据时画的是一张空白图（美股也不收起）。
 * 2. 「点此重试」没有任何点击处理 → 文案与行为对不上。
 *
 * 用固定时钟避开 09:15–09:30 竞价（那段按「加载中」处理，是另一条分支）。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xhdpi")
class DetailSheetChartStateTest {

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val nowMillis = LocalDateTime(2026, 12, 11, 10, 30).toInstant(BEIJING_ZONE).toEpochMilliseconds()
    private val clock = object : BeijingClock {
        override fun now() = kotlin.time.Instant.fromEpochMilliseconds(nowMillis)
    }

    /** 永远返回空数据的源：模拟「两个走势源都拉不到」。 */
    private class EmptySource : KlineSource {
        override val id = "empty"
        var dailyRequests = 0
        var intradayRequests = 0

        override fun dailyUri(stock: StockConfig, count: Int): URI {
            dailyRequests++
            return URI("https://empty.example/daily")
        }

        override fun intradayUri(stock: StockConfig): URI {
            intradayRequests++
            return URI("https://empty.example/intra")
        }

        override fun requestHeaders(): Map<String, String> = emptyMap()

        override fun parseDaily(bytes: ByteArray, stock: StockConfig): List<Kline> = emptyList()

        override fun parseIntraday(bytes: ByteArray, stock: StockConfig): List<IntradayPoint> = emptyList()
    }

    private fun render(stock: StockConfig, source: EmptySource, quote: Quote) {
        val loader = KlineLoader(chain = listOf(source), http = FakeHttp(), nowMillis = { nowMillis })
        rule.setContent {
            SupermarketTheme {
                DetailSheetContent(
                    stock = stock,
                    quote = quote,
                    loader = loader,
                    clock = clock,
                )
            }
        }
        rule.waitForIdle()
    }

    @Test
    fun `A 股拉不到走势：出可点的重试占位，点一下真的重拉`() {
        val stock = StockConfig(code = "600519", name = "贵州茅台", region = "SH")
        val source = EmptySource()
        render(
            stock = stock,
            source = source,
            quote = Quote(code = stock.code, price = 1688.0, region = "SH", previousClose = 1675.0),
        )

        assertEquals("A 股默认分时", 1, source.intradayRequests)
        rule.onNodeWithText(QuoteDetailTexts.CHART_ERROR)
            .assertIsDisplayed()
            .assertHasClickAction()

        rule.onNodeWithText(QuoteDetailTexts.CHART_ERROR).performClick()
        rule.waitForIdle()
        assertEquals("点「重试」必须真的重新请求", 2, source.intradayRequests)
    }

    @Test
    fun `美股拉不到走势：整块收起，没有重试也没有加载中`() {
        val stock = StockConfig(code = "AAPL", name = "苹果", region = "US")
        val source = EmptySource()
        render(
            stock = stock,
            source = source,
            quote = Quote(code = stock.code, price = 210.0, region = "US", previousClose = 208.0),
        )

        assertEquals("美股默认日 K", 1, source.dailyRequests)
        rule.onNodeWithText(QuoteDetailTexts.CHART_ERROR).assertDoesNotExist()
        rule.onNodeWithText(QuoteDetailTexts.CHART_LOADING).assertDoesNotExist()
        rule.onNodeWithText(QuoteDetailTexts.CHART_EMPTY).assertDoesNotExist()
    }
}
