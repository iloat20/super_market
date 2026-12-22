package app.supermarket.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.unit.Density
import app.supermarket.common.MarketSession
import app.supermarket.model.Quote
import app.supermarket.model.StockConfig
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 读屏「收盘快照」的守卫。
 *
 * Flutter 版把可见的「快照」角标删掉了（视觉噪音），只保留语义播报；
 * Kotlin 版 2026-12-11 之前连语义都没有——昨日收盘会被念成「最新价」。
 * 这组用例钉住三件事：实时不贴标签、旧价必贴、无行情不贴。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xhdpi")
class QuoteTileStaleTest {

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val now = 1_700_000_000_000L
    private val minute = 60_000L
    private val stock = StockConfig("600519", "贵州茅台", "SH")

    private fun render(quote: Quote, session: MarketSession = MarketSession.Trading) {
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(2f, fontScale = 1f)) {
                SupermarketTheme {
                    QuoteTile(
                        stock = stock,
                        quote = quote,
                        onClick = {},
                        now = { now },
                        session = session,
                    )
                }
            }
        }
    }

    private fun semanticsOf(): String =
        rule.onNodeWithContentDescription("贵州茅台", substring = true)
            .fetchSemanticsNode()
            .config[androidx.compose.ui.semantics.SemanticsProperties.ContentDescription]
            .joinToString(" ")

    @Test
    fun freshQuoteIsAnnouncedAsLatest() {
        render(Quote(code = "600519", price = 1688.88, change = 12.3, timestampMillis = now - minute))
        val text = semanticsOf()
        println("semantics(fresh): $text")
        org.junit.Assert.assertTrue("实时价不该被说成快照：$text", !text.contains("收盘快照"))
        org.junit.Assert.assertTrue("缺少「最新价」：$text", text.contains("最新价"))
        org.junit.Assert.assertTrue("方向应是整词「上涨」：$text", text.contains("上涨"))
    }

    @Test
    fun staleQuoteIsAnnouncedAsSnapshot() {
        // 昨日收盘被当成实时价播报 = 2026-11-05 的真机事故
        render(Quote(code = "600519", price = 1688.88, change = 12.3, timestampMillis = now - 30 * minute))
        val text = semanticsOf()
        println("semantics(stale): $text")
        org.junit.Assert.assertTrue("旧价必须补「收盘快照」：$text", text.contains("收盘快照"))
    }

    @Test
    fun missingTimestampIsSnapshot() {
        render(Quote(code = "600519", price = 1688.88, change = 12.3, timestampMillis = null))
        val text = semanticsOf()
        println("semantics(no-stamp): $text")
        org.junit.Assert.assertTrue("没有时间戳不能说实时：$text", text.contains("收盘快照"))
    }

    @Test
    fun noDataIsNotLabelledSnapshot() {
        render(Quote(code = "600519", price = 0.0, timestampMillis = null))
        val text = semanticsOf()
        println("semantics(no-data): $text")
        org.junit.Assert.assertTrue("占位不该贴快照标签：$text", !text.contains("收盘快照"))
        org.junit.Assert.assertTrue("占位应播「等待行情」：$text", text.contains("等待行情"))
    }

    @Test
    fun preOpenFlatQuoteIsAnnouncedAsClose() {
        // 09:13 的真机：源把昨收当现价、涨跌填 0。念「最新价 0.00%」是假话，
        // 只能是「收盘价 …，等待开盘」（W38）
        render(
            Quote(code = "600519", price = 1688.88, change = 0.0, changePercent = 0.0),
            session = MarketSession.PreOpen,
        )
        val text = semanticsOf()
        println("semantics(pre-open): $text")
        org.junit.Assert.assertTrue("盘前只能说收盘价：$text", text.contains("收盘价"))
        org.junit.Assert.assertTrue("并说明在等开盘：$text", text.contains("等待开盘"))
        org.junit.Assert.assertTrue("不能说最新价：$text", !text.contains("最新价"))
    }

    @Test
    fun tradingFlatQuoteIsStillAnnouncedAsLatest() {
        // 盘中真平盘照旧念最新价（不要因为 W38 把正常的 0.00% 也改掉）
        render(
            Quote(code = "600519", price = 1688.88, change = 0.0, changePercent = 0.0),
            session = MarketSession.Trading,
        )
        val text = semanticsOf()
        println("semantics(trading-flat): $text")
        org.junit.Assert.assertTrue("盘中平盘仍是最新价：$text", text.contains("最新价"))
        org.junit.Assert.assertTrue("方向是持平：$text", text.contains("持平"))
    }
}



