package app.supermarket.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import app.supermarket.glass.AuroraBackground
import app.supermarket.model.Quote
import app.supermarket.model.StockConfig
import app.supermarket.model.TradingStatus
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * W27 截图回归（roborazzi）。
 *
 * ## 与 [GlassSurfaceRenderTest] 的分工
 *
 * W7 那套是把 Bitmap 手写到 `build/glass-baselines/`，只能「人去翻图看」；
 * 这里换成 roborazzi：基线提交在 `app/src/test/screenshots/`，改了玻璃、字号、
 * 内边距以后，CI/本地一跑就是**像素 diff 失败**，不用等真机截图才发现「卡片糊了」。
 *
 * 覆盖：整屏（极光底 + 三张卡，上涨 / 下跌 / 停牌）——这正好是用户日常看到的
 * 全部静态样式；详情弹层与矩阵字号的几何由既有矩阵测试负责，不再重复落图。
 *
 * 录制：`:app:recordRoborazziDebug --tests "*ScreenshotBaselineTest*"`
 * 比对：`:app:verifyRoborazziDebug`（或直接 `testDebugUnitTest`）
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xhdpi")
class ScreenshotBaselineTest {

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val moutai = StockConfig(code = "600519", name = "贵州茅台", region = "SH")
    private val tencent = StockConfig(code = "00700", name = "腾讯控股", region = "HK")
    private val apple = StockConfig(code = "AAPL", name = "苹果", region = "US")

    private val up = Quote(
        code = "600519", price = 1688.00, region = "SH",
        change = 12.30, changePercent = 0.73, previousClose = 1675.70,
        open = 1676.00, high = 1692.00, low = 1670.10,
    )
    private val down = Quote(
        code = "00700", price = 398.20, region = "HK",
        change = -4.80, changePercent = -1.19, previousClose = 403.00,
        open = 402.00, high = 403.20, low = 396.80,
    )
    private val suspended = Quote(
        code = "AAPL", price = 232.45, region = "US",
        tradingStatus = TradingStatus.SUSPENDED,
    )

    @Test
    fun listThreeTiles() {
        rule.setContent {
            SupermarketTheme {
                Box(Modifier.fillMaxSize()) {
                    AuroraBackground(Modifier.fillMaxSize())
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        QuoteTile(moutai, up, Modifier.fillMaxWidth())
                        QuoteTile(tencent, down, Modifier.fillMaxWidth())
                        QuoteTile(apple, suspended, Modifier.fillMaxWidth())
                    }
                }
            }
        }
        // 出场扫光是 60ms 错峰的时间动画：推到动画结束再截，避免录到「扫到一半」
        rule.mainClock.advanceTimeBy(1_500)
        rule.waitForIdle()
        rule.onRoot().captureRoboImage("src/test/screenshots/list-three-tiles.png")
    }
}
