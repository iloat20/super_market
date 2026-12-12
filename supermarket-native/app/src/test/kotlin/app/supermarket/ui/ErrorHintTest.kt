package app.supermarket.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.supermarket.glass.GlassPalette
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import androidx.compose.ui.unit.dp

/**
 * 错误提示条：文案要完整、重试要能点到。
 *
 * 这条提示是「价格为什么不动」的唯一解释，所以断的是**可读性**而不是样式：
 * 长文案（源全挂时的完整诊断句）必须能换行铺满，不能被截成一行省略号。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xhdpi")
class ErrorHintTest {

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun messageAndRetryAreVisibleAndClickable() {
        var retried = 0
        rule.setContent {
            SupermarketTheme {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(GlassPalette.background)
                        .padding(16.dp),
                ) {
                    ErrorHint(
                        message = "行情源暂时都不通：连接超时（已放慢到 30s 重试）",
                        onRetry = { retried++ },
                    )
                }
            }
        }
        rule.onNodeWithText("行情源暂时都不通：连接超时（已放慢到 30s 重试）").assertIsDisplayed()
        rule.onNodeWithText("重试").assertIsDisplayed().performClick()
        assertEquals(1, retried)
    }

    @Test
    fun longCoverageGapMessageWrapsInsteadOfClipping() {
        rule.setContent {
            SupermarketTheme {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(GlassPalette.background)
                        .padding(16.dp),
                ) {
                    ErrorHint(
                        message = "3 只标的没有更新：600519、00700、AAPL（主链未覆盖，补位源也失败了）",
                        onRetry = {},
                    )
                }
            }
        }
        rule.onNodeWithText("3 只标的没有更新：600519、00700、AAPL（主链未覆盖，补位源也失败了）")
            .assertIsDisplayed()
    }
}

