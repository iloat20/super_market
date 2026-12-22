package app.supermarket.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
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
 * 订阅管理的拖动排序（真 touch 事件，不是调回调）。
 *
 * 和 `SheetDragTest` 同一套路：手势在 `verticalScroll` 的 Column 里，手柄的
 * `detectDragGestures` 和滚动容器抢竖直拖拽、还要和「行被换位后的重组」对齐——
 * 静态图和编译通过都证明不了它真的换序，只有发一串触摸事件、看草稿顺序才算数。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xhdpi")
class WatchlistReorderTest {

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val moutai = StockConfig("600519", "贵州茅台", "SH")
    private val pufa = StockConfig("600000", "浦发银行", "SH")
    private val cmb = StockConfig("600036", "招商银行", "SH")

    private var ui by mutableStateOf(WatchlistUiState())
    private val moveCalls = mutableListOf<Pair<Int, Int>>()

    private fun render(initial: WatchlistUiState) {
        ui = initial
        rule.setContent {
            SupermarketTheme {
                WatchlistSheetCard(
                    ui = ui,
                    onQueryChange = {},
                    onAdd = {},
                    onAddByCode = {},
                    onRemove = { stock ->
                        ui = ui.copy(draft = ui.draft.filterNot { it.key == stock.key })
                    },
                    onCommit = {},
                    onMove = { from, dest ->
                        moveCalls += from to dest
                        // 与 ViewModel 同语义：同一份规则改草稿，立即回写
                        ui = ui.copy(draft = WatchlistSheetLogic.move(ui.draft, from, dest))
                    },
                )
            }
        }
        rule.waitForIdle()
    }

    @Test
    fun draggingHandleDownSwapsWithNextRow() {
        render(WatchlistUiState(draft = listOf(moutai, pufa, cmb)))

        // 一行步长 68dp = 136px（xhdpi）；拖 ~150px（扣掉 touch slop 后仍过半行）
        rule.onNodeWithContentDescription("拖动排序 贵州茅台").performTouchInput {
            down(center)
            moveBy(Offset(0f, 170f))
            up()
        }
        rule.waitForIdle()

        assertEquals(listOf(pufa.key, moutai.key, cmb.key), ui.draft.map { it.key })
        assertEquals(listOf(0 to 1), moveCalls)
    }

    @Test
    fun draggingHandleUpCanReachTheTopOfTheList() {
        render(WatchlistUiState(draft = listOf(moutai, pufa, cmb)))

        // 拖 ~310px：跨过两行（2 × 136px）还多出半行
        rule.onNodeWithContentDescription("拖动排序 招商银行").performTouchInput {
            down(center)
            moveBy(Offset(0f, -320f))
            up()
        }
        rule.waitForIdle()

        assertEquals(listOf(cmb.key, moutai.key, pufa.key), ui.draft.map { it.key })
    }

    @Test
    fun draggingAcrossSeveralEventsKeepsTheGestureAliveAfterEachSwap() {
        render(WatchlistUiState(draft = listOf(moutai, pufa, cmb)))

        // 换位后行节点会随 key 挪到下一位：手势必须继续跟手，不能被重组掐断。
        // 第一段扣掉 touch slop 后已过半行（换一次位），第二段再越过下一行中线
        rule.onNodeWithContentDescription("拖动排序 贵州茅台").performTouchInput {
            down(center)
            moveBy(Offset(0f, 120f))
            moveBy(Offset(0f, 120f))
            up()
        }
        rule.waitForIdle()

        assertEquals(listOf(pufa.key, cmb.key, moutai.key), ui.draft.map { it.key })
    }

    @Test
    fun draggingFarBeyondTheLastRowClampsAtTheEnd() {
        render(WatchlistUiState(draft = listOf(moutai, pufa, cmb)))

        rule.onNodeWithContentDescription("拖动排序 贵州茅台").performTouchInput {
            down(center)
            moveBy(Offset(0f, 2000f))
            up()
        }
        rule.waitForIdle()

        assertEquals(listOf(pufa.key, cmb.key, moutai.key), ui.draft.map { it.key })
        assertTrue("越界不能产生非法下标：$moveCalls", moveCalls.all { it.second in 0..2 })
    }

    @Test
    fun handleIsA48dpTouchTargetAndDeleteStillWorks() {
        render(WatchlistUiState(draft = listOf(moutai, pufa)))

        val bounds = rule.onNodeWithContentDescription("拖动排序 贵州茅台")
            .fetchSemanticsNode().boundsInRoot
        // xhdpi 下 1dp = 2px，48dp = 96px
        assertTrue("手柄触控区 ${bounds.width}×${bounds.height}px < 48dp", bounds.width >= 95.5f)
        assertTrue("手柄触控区 ${bounds.width}×${bounds.height}px < 48dp", bounds.height >= 95.5f)

        // 加手柄不能把删除按钮挤没：点 × 仍然只删这一只，顺序不变
        rule.onNodeWithContentDescription("删除 浦发银行").performClick()
        rule.waitForIdle()
        assertEquals(listOf(moutai.key), ui.draft.map { it.key })
        assertTrue(moveCalls.isEmpty())
    }
}