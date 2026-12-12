package app.supermarket.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Constraints

/**
 * 单行文字「按宽等比缩小」，**绝不截断**。
 *
 * 为什么不是省略号：价格是数字，`1688.00` 截成 `1688...` 会被读成另一种价格
 * （截断点后面的位数恰恰是精度）。Flutter 版对页头秒表用的是
 * `FittedBox(fit: scaleDown)`，这里对齐同一语义。
 *
 * 实现：先以无限宽测量拿到自然宽度（不触发 ellipsis），再按槽宽
 * `scaleX` 缩到刚好放下。缩放锚在左下角，基线不跑。
 *
 * 副作用有意保留：布局高度用**未缩放**的高度——行高不会因为缩小而塌，
 * 相邻卡片不会跳动。
 */
@Composable
fun ShrinkToFitText(
    text: String,
    color: Color,
    style: TextStyle,
    modifier: Modifier = Modifier,
    fillWidth: Boolean = false,
    minScale: Float = 0f,
) {
    Layout(
        modifier = modifier,
        content = {
            Text(
                text = text,
                color = color,
                style = style,
                maxLines = 1,
                softWrap = false,
            )
        },
    ) { measurables, constraints ->
        val maxWidth = constraints.maxWidth
        val placeable = measurables.first().measure(
            if (maxWidth == Constraints.Infinity) {
                constraints
            } else {
                Constraints(
                    minWidth = 0,
                    maxWidth = Constraints.Infinity,
                    minHeight = 0,
                    maxHeight = constraints.maxHeight,
                )
            },
        )
        val natural = if (maxWidth == Constraints.Infinity) placeable.width else minOf(placeable.width, maxWidth)
        // fillWidth：占满槽位（页头秒表，让右侧角标顶到行尾）；否则只占自身宽度
        // （列表价格，涨跌胶囊紧跟其后，与 Flutter 版同一观感）
        val width = if (fillWidth && maxWidth != Constraints.Infinity) maxWidth else natural
        layout(width, placeable.height) {
            var scale = if (placeable.width > width && placeable.width > 0) {
                width.toFloat() / placeable.width
            } else {
                1f
            }
            // 下限：缩到这个比例就不再缩（调用方自己换布局兜底），避免字小到读不出
            if (scale < minScale) scale = minScale
            placeable.placeRelativeWithLayer(0, 0) {
                scaleX = scale
                transformOrigin = TransformOrigin(0f, 1f)
            }
        }
    }
}
