package app.supermarket.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.supermarket.glass.GlassPalette

/**
 * 弹层顶部的拖拽条（卡内自绘）。
 *
 * Material 的 `dragHandle` 画在容器 Surface 上、内容之外；把 `ModalBottomSheet`
 * 的容器改透明之后它会悬在卡片上方的空处，所以统一在玻璃卡里画。
 *
 * §46 起它**真的能拖**：手势由外壳 [GlassSheetHost] 提供（[LocalSheetDragHandle]），
 * 这里只负责挂上去 —— 之前这根横杠纯装饰，按着往下拖什么都不发生。
 * 触摸区同时从 8dp 放到 [HandleTouchHeight]：4dp 高的一条线手指抓不住。
 */
@Composable
internal fun SheetHandle(
    modifier: Modifier = Modifier,
    width: Dp = 36.dp,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(HandleTouchHeight)
            // 给 UI 测试一个抓手：拖拽手势只能靠真触摸事件验证
            .testTag(SheetHandleTag)
            // 外壳在 [GlassSheetHost] 里把下拉手势塞进来；没有外壳时这里是空 Modifier
            .then(LocalSheetDragHandle.current),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(width = width, height = 4.dp)
                .background(
                    GlassPalette.inkSoft.copy(alpha = 0.28f),
                    RoundedCornerShape(2.dp),
                )
        )
    }
}

/** 横杠的触摸区高度。视觉上只有 4dp 的胶囊，但手指要抓得住。 */
private val HandleTouchHeight = 26.dp

/** 横杠节点的测试标签（见 `SheetDragTest`）。 */
internal const val SheetHandleTag = "sheet-handle"