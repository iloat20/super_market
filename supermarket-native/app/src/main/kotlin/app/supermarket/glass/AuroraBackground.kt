package app.supermarket.glass

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.dp
import kotlin.math.hypot

/**
 * 页面底（W28）：**豆腐白偏中性 `#F5F2EA`**，中心稍亮、边缘稍暗。
 *
 * ## 这一版为什么又换
 *
 * 用户口径：「背景色用首选：豆腐白偏中性，`#F5F2EA` / `#F4F1E8`；接近白但亮度压低一点，
 * 不刺眼，红绿 K 线还能保持辨识度；纯色或极轻微渐变，**哑光无纹理**，中心稍亮、边缘稍暗」。
 *
 * W26 那套「护眼米黄 → 白」的竖向渐变整层撤掉：`#F6EFD6` 起手，整页读起来是「黄纸」，
 * 跟中性的豆腐白不是一回事。
 *
 * 现在的结构只有三层，且都在中性色域里：
 * 1. **底色**：径向渐变，中心 `#F7F4EC` → `#F5F2EA` → `#EEEADD` → `#EBE6D9`（边角），
 *    圆心略高于画面中心（0.5, 0.36），所以「亮」落在列表上半部，四周自然压暗；
 * 2. **大雾**：4 团**中性暖灰**雾（alpha 0.05~0.08），只打散渐变的「塑料感」，
 *    不再引入琥珀/蜜桃色相；
 * 3. **细节雾**：10 团 160~240dp 的小雾，alpha 压到 3%~5% —— 这是折射的燃料，
 *    玻璃要「弯」，背后必须有几十像素尺度的明暗变化。
 *
 * ## 哑光的要求怎么落
 *
 * W26 那层 1px 纸纹（[GrainAlpha]）已按用户口径**关掉**（= 0）：那是真的纹理，
 * 放大能看见横线。代价写清楚：折射边缘的「被挤细的纹」没有了，玻璃只剩模糊 + 边缘光，
 * 更接近磨砂而不是液态。要找回那道纹，把 [GrainAlpha] 调回 0.02 即可，一行开关。
 *
 * ## 调法
 *
 * - 想更白：把 [BaseStops] 三个色标整体 +3 级明度（`#F8F5EE` / `#F6F3EB` / `#F0ECE1`）
 * - 想更灰：整体 -3 级（`#F2EFE6` / `#F0EDE3` / `#E8E3D6`）
 * - 中心/边缘差得太明显：把 1.00 那档提亮，或把 [CENTER_RATIO] 的 y 往 0.5 挪
 * - 整层雾不要：`MIST_GAIN = 0`、`FINE_MIST_GAIN = 0`
 */
@Composable
fun AuroraBackground(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize().drawWithCache { onDrawBehind { drawAurora(size) } })
}

/** 一团雾：尺寸按 dp 给，圆心按画布归一化。 */
private data class Mist(val sizeDp: Float, val color: Color, val at: Offset)

/** 亮心位置（归一化）。略高于正中：列表上半部最需要「干净的白」。 */
private const val CENTER_X = 0.5f
private const val CENTER_Y = 0.36f

/**
 * 底色：**豆腐白偏中性**（W28）。
 *
 * 选色的硬约束（看盘场景）：
 * 1. **不偏绿**：本 App 绿 = 跌，任何绿底都会让「跌」失真；
 * 2. **不偏黄**：W26 的米黄在真机上整页发黄，`#F5F2EA` 的黄只有 3 级，肉眼读成中性；
 * 3. **明度压低一档**：纯白 `#FFFFFF` 在 OLED 上刺眼，`#F5F2EA` 亮度约 95%，
 *    红 `#C62828` / 绿 `#0A7341` 的对比度仍在 4.5:1 以上（`ContrastTest` 实测）。
 */
private val BaseStops = arrayOf(
    0.00f to Color(0xFFF6F3EB),
    0.55f to Color(0xFFF5F2EA),
    0.88f to Color(0xFFF0ECE0),
    1.00f to Color(0xFFEEEAE0),
)

/**
 * 大雾（4 团）：中性暖灰，不引入新色相，只做明度微差。
 *
 * 位置刻意避开正中心，免得把「中心稍亮」糊掉。
 */
private val Mists = listOf(
    Mist(920f, Color(0x14E7E1D2), Offset(0.16f, 0.10f)),
    Mist(780f, Color(0x10EDE8DB), Offset(0.84f, 0.18f)),
    Mist(700f, Color(0x12E3DCCA), Offset(0.40f, 0.46f)),
    Mist(640f, Color(0x0EE9E3D4), Offset(0.92f, 0.62f)),
)

/** 高斯衰减：七点 alpha 曲线 + 对应 stops（沿用 Flutter `_kFalloff`）。 */
private val Falloff = floatArrayOf(1f, 0.86f, 0.68f, 0.48f, 0.27f, 0.10f, 0f)
private val FalloffStops = floatArrayOf(0f, 0.18f, 0.36f, 0.54f, 0.72f, 0.88f, 1f)

private const val MIST_GAIN = 0.8f

/**
 * 细节层：给折射提供「几十像素尺度」的起伏。
 *
 * alpha 3%~5%，肉眼读成「纸面不匀」，但在 34dp 折射带里有真实的内容差。
 * 整层不想要就把 [FINE_MIST_GAIN] 设 0；嫌折射太碎就往下调到 0.5。
 */
private const val FINE_MIST_GAIN = 0.7f

private val FineMists = listOf(
    Mist(230f, Color(0x0EE9E4D6), Offset(0.12f, 0.12f)),
    Mist(180f, Color(0x0CEFEBDF), Offset(0.40f, 0.09f)),
    Mist(240f, Color(0x0CE5DFCF), Offset(0.80f, 0.22f)),
    Mist(180f, Color(0x0AEDE8DA), Offset(0.28f, 0.32f)),
    Mist(210f, Color(0x0CE8E2D3), Offset(0.64f, 0.40f)),
    Mist(190f, Color(0x0AEFEADE), Offset(0.88f, 0.52f)),
    Mist(230f, Color(0x0CE7E1D1), Offset(0.20f, 0.62f)),
    Mist(190f, Color(0x0AF2EEE3), Offset(0.50f, 0.70f)),
    Mist(200f, Color(0x0AE9E3D4), Offset(0.76f, 0.80f)),
    Mist(240f, Color(0x08EEE9DC), Offset(0.34f, 0.92f)),
)

/**
 * 画一整个背景。
 *
 * 抽成 [DrawScope] 扩展而不是只放在 Composable 里，是为了让「卡片内部透出的
 * 背景」也能复用同一份配方（玻璃的透明感必须与背后严格同源）。
 */
fun DrawScope.drawAurora(size: Size) {
    // 半径取对角线的一半多一点：四角刚好落在最后一档，中心到边缘是连续过渡。
    val radius = hypot(size.width.toDouble(), size.height.toDouble()).toFloat() * 0.56f
    drawRect(
        brush = Brush.radialGradient(
            colorStops = BaseStops,
            center = Offset(size.width * CENTER_X, size.height * CENTER_Y),
            radius = radius,
        ),
        size = size,
    )

    drawMists(Mists, size, gain = MIST_GAIN)
    drawMists(FineMists, size, gain = FINE_MIST_GAIN)
    drawGrain(size)
}

/**
 * 纸纹：**已按用户口径关闭**（W28「哑光无纹理」）。
 *
 * 留着一行开关：非 0 时画 1px 横向细纹（间隔 7dp），平地上看不见，但边缘折射带
 * 把它压缩后会显出「被挤细的纹」—— 那是液态玻璃的标志。代价是整页不再是纯哑光。
 */
private const val GrainAlpha = 0f
private const val GrainStepDp = 7f

private fun DrawScope.drawGrain(size: Size) {
    if (GrainAlpha <= 0f) return
    val step = GrainStepDp.dp.toPx()
    if (step < 1f) return
    val paintColor = Color(0xFF6B5636).copy(alpha = GrainAlpha)
    var y = 0f
    while (y < size.height) {
        drawRect(
            color = paintColor,
            topLeft = Offset(0f, y),
            size = Size(size.width, 1f),
        )
        y += step
    }
}

private fun DrawScope.drawMists(mists: List<Mist>, size: Size, gain: Float) {
    if (gain <= 0f) return
    for (mist in mists) {
        val radius = mist.sizeDp.dp.toPx() / 2f
        val center = Offset(mist.at.x * size.width, mist.at.y * size.height)
        val stops = Array(Falloff.size) { i ->
            val a = (mist.color.alpha * Falloff[i] * gain).coerceIn(0f, 1f)
            FalloffStops[i] to mist.color.copy(alpha = a)
        }
        drawCircle(
            brush = Brush.radialGradient(colorStops = stops, center = center, radius = radius),
            radius = radius,
            center = center,
        )
    }
}
