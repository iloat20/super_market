package app.supermarket.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import app.supermarket.model.StockConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 搜索框迁移回归（旧 `BasicTextField(value/onValueChange)` → 新 `BasicTextField(state)`）。
 *
 * 换 API 时唯一真正会坏的是「打字有没有通知出去」和「清空能不能真清掉」——
 * 这两条在矩阵截图上完全看不出来（像素一样，回调可能已经断了），所以单独立两个用例。
 *
 * 旧重载由框架直接回调 `onValueChange`，新重载没有这个参数：输入先进 `TextFieldState`，
 * 再由 `snapshotFlow` 观察后转给 `onQueryChange`。这条链路一旦断，真机上表现为
 * 「字能打进去但搜不出来」，静态图查不出。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xhdpi")
class WatchlistSearchFieldTest {

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val calls = mutableListOf<String>()
    private var ui by mutableStateOf(WatchlistUiState())

    private fun render(initial: WatchlistUiState) {
        ui = initial
        rule.setContent {
            SupermarketTheme {
                WatchlistSheetCard(
                    ui = ui,
                    onQueryChange = {
                        calls += it
                        ui = ui.copy(query = it)
                    },
                    onAdd = {},
                    onAddByCode = {},
                    onRemove = {},
                    onCommit = {},
                )
            }
        }
        rule.waitForIdle()
    }

    @Test
    fun typingNotifiesQueryCallback() {
        render(WatchlistUiState(draft = listOf(StockConfig("600519", "贵州茅台", "SH"))))

        rule.onNode(hasContentDescription("搜代码或名称")).performClick()
        rule.onNode(hasContentDescription("搜代码或名称")).performTextInput("茅台")
        rule.waitForIdle()

        assertEquals("打字必须经 snapshotFlow 转成 onQueryChange", "茅台", calls.lastOrNull())
        assertEquals("回调后 ViewModel 回灌的 query 也要对上", "茅台", ui.query)
    }

    @Test
    fun clearButtonEmptiesFieldAndPlaceholderReturns() {
        render(
            WatchlistUiState(
                draft = listOf(StockConfig("600519", "贵州茅台", "SH")),
                query = "茅台",
                results = listOf(StockConfig("600519", "贵州茅台", "SH")),
            )
        )

        rule.onNode(hasContentDescription("清空")).performClick()
        rule.waitForIdle()

        assertEquals("清空要把空串通知出去", "", calls.lastOrNull())
        assertEquals("外部 query 归零", "", ui.query)
        // 框空了之后占位文案要重新出现（说明 state 真被写回空串，不是只清了 ViewModel）
        val placeholder = rule.onAllNodes(hasText("搜代码或名称，如 600519 / 茅台"))
            .fetchSemanticsNodes()
        assertTrue("占位文案没回来，说明 TextFieldState 没被同步清空", placeholder.isNotEmpty())
    }
}
