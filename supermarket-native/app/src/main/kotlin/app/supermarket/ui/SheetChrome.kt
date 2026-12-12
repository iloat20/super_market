package app.supermarket.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.supermarket.glass.GlassPalette

/**
 * 弹层顶部的拖拽条（卡内自绘）。
 *
 * Material 的 `dragHandle` 画在容器 Surface 上、内容之外；把 `ModalBottomSheet`
 * 的容器改透明之后它会悬在卡片上方的空处，所以统一在玻璃卡里画。
 */
@Composable
internal fun SheetHandle(
    modifier: Modifier = Modifier,
    width: Dp = 36.dp,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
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
