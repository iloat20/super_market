package app.supermarket.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 横杠下拉关闭（§46）的行为验证。
 *
 * 这一条之所以要写测试而不是只看编译：横杠在 `verticalScroll` 的 Column **里面**，
 * 父子两层都在抢竖直拖拽。肉眼/静态检查都看不出谁赢，只有真发一串触摸事件、
 * 看 `onDismiss` 有没有被回调才算数。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [33], qualifiers = "w390dp-h844dp-xhdpi")
class SheetDragTest {

    @get:Rule
    val rule = createComposeRule()

    /** 弹层里一个可滚动的正文，横杠挂在最上面 —— 与详情弹层真实结构一致。 */
    @Composable
    private fun content() {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
        ) {
            SheetHandle()
            repeat(40) { Text("详情行 $it", Modifier.padding(6.dp)) }
        }
    }

    @Test
    fun draggingHandleDownFarEnoughDismisses() {
        var dismissed = false
        rule.setContent {
            GlassSheetHost(onDismiss = { dismissed = true }) { content() }
        }
        rule.waitForIdle()

        rule.onNodeWithTag(SheetHandleTag).performTouchInput {
            down(center)
            moveBy(Offset(0f, 60f))
            moveBy(Offset(0f, 240f))
            up()
        }
        // 退出动画 ExitMs=180，给足时间再断言
        rule.mainClock.advanceTimeBy(600)
        rule.waitForIdle()

        assertTrue("横杠下拉超过阈值应回调 onDismiss", dismissed)
    }

    @Test
    fun draggingHandleABitSpringsBack() {
        var dismissed = false
        rule.setContent {
            GlassSheetHost(onDismiss = { dismissed = true }) { content() }
        }
        rule.waitForIdle()

        rule.onNodeWithTag(SheetHandleTag).performTouchInput {
            down(center)
            moveBy(Offset(0f, 30f))
            moveBy(Offset(0f, 20f))
            up()
        }
        rule.mainClock.advanceTimeBy(600)
        rule.waitForIdle()

        assertFalse("只滑了 50px（约 25dp）不该关闭", dismissed)
    }
}