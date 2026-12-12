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

/**
 * 极光底（W14 起）→ **暖黄到白的渐变底（W26）**。
 *
 * ## 这一版为什么推倒重来
 *
 * 用户口径原话：「把背景色调成暖黄渐变成白色」。W14~W25 那套八团低饱和冷雾
 * （紫 / 粉 / 珊瑚 / 金）整层撤掉：颜色方向不对，任何加强都只是把冷色加得更浓。
 *
 * 现在的结构只有三段：
 * 1. **底色**：竖向渐变 `#F6EFD6`（顶，护眼米黄）→ `#FAF4E2` → `#FCF7E9` → `#FEFAF0`（底，仍带暖）；
 * 2. **大雾**：4 团暖色雾（alpha 0.08~0.12），只负责打散渐变的「塑料感」，
 *    位置压在画面上半部，不改变「上黄下白」的读法；
 * 3. **细节雾**：10 团 110~240dp 的小雾铺满全高 —— 这是**折射的燃料**：
 *    `liquid-glass-kit` 的硬约束第三条要求背景在几十像素内有明暗变化，
 *    一条纯线性渐变在 110dp 的卡上仍然掰不出可感知的位移，尤其下半部已经接近纯白。
 *
 * ## 调法
 *
 * - 整层细节雾不要：`FINE_MIST_GAIN = 0`（玻璃只剩模糊 + 边缘一圈光）
 * - 暖黄不够黄 / 太白：改 [BaseStops] 的前两个色标，别去动雾
 * - 顶部太黄压住文字：把 0.00 那档 alpha 降到 0.85，或把 0.30 档整体下移
 */
@Composable
fun AuroraBackground(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize().drawWithCache { onDrawBehind { drawAurora(size) } })
}

/** 一团雾：尺寸按 dp 给，圆心按画布归一化。 */
private data class Mist(val sizeDp: Float, val color: Color, val at: Offset)

/**
 * 底色：**护眼米黄 → 白**（W26）。
 *
 * 选色的两条硬约束（看盘场景，不是随便挑个浅色）：
 * 1. **不能偏绿**：本 App 绿 = 跌，任何绿底都会让「跌」的语义失真，所以排掉
 *    最常见的护眼豆沙绿；
 * 2. **明度要够高、饱和度要够低**：红/绿报价（`#C62828` / `#0A7341`）必须跳出来，
 *    底色一旦偏饱和，数字就得靠加粗去抢注意力。
 *
 * 取的是「护眼米黄」区间：`#F6EFD6`（顶）→ `#FAF4E2` → `#FCF7E9` → `#FEFAF0`（底）。
 * 比上一版 `#F8E2B4` 明显降饱和（那是暖黄，长时间盯着偏刺），但仍比纯白暖一档，
 * 灰底在屏幕上不刺眼。
 *
 * W26g：**底部不再收到纯白**。上一版末段是 `#FFFFFF`，真机上滑到列表底部（那里
 * 卡片最稀）会被读成「一块冷白」—— 整页的暖调在最需要留白的位置断掉了。
 * 现在四段全部落在米黄系里（最亮的底色 `#FEFAF0` 仍带 6 级暖），底部与顶部是
 * 同一个色温家族，只是明度不同。
 */
private val BaseStops = arrayOf(
    0.00f to Color(0xFFF6EFD6),
    0.32f to Color(0xFFFAF4E2),
    0.66f to Color(0xFFFCF7E9),
    1.00f to Color(0xFFFEFAF0),
)

/**
 * 大雾（4 团）：只在上半部，负责「纸不是印刷品」的那点不匀。
 *
 * 全部是同一色族的暖色（琥珀 / 奶油 / 蜜桃），不引入色相，只做明度与饱和度的微差。
 */
private val Mists = listOf(
    Mist(920f, Color(0x1EF3D9A6), Offset(0.18f, 0.06f)),
    Mist(780f, Color(0x1AF7E3BE), Offset(0.78f, 0.14f)),
    Mist(700f, Color(0x16EFD2AC), Offset(0.44f, 0.34f)),
    Mist(640f, Color(0x12F9EAD2), Offset(0.90f, 0.46f)),
)

/** 高斯衰减：七点 alpha 曲线 + 对应 stops（沿用 Flutter `_kFalloff`）。 */
private val Falloff = floatArrayOf(1f, 0.86f, 0.68f, 0.48f, 0.27f, 0.10f, 0f)
private val FalloffStops = floatArrayOf(0f, 0.18f, 0.36f, 0.54f, 0.72f, 0.88f, 1f)

private const val MIST_GAIN = 1f

/**
 * 细节层（W25 引入，W26 换成暖色）：给折射提供「几十像素尺度」的起伏。
 *
 * 半径 110~240dp，alpha 只给 0x0C~0x14（5%~8%）：肉眼读成「光的颗粒」，
 * 但 34dp 折射带里有真实的内容差，边缘才会出现被压缩的色带。
 * 整层不想要就把 [FINE_MIST_GAIN] 设 0；嫌折射太碎就往下调到 0.5。
 */
private const val FINE_MIST_GAIN = 1f

private val FineMists = listOf(
    Mist(230f, Color(0x14F6E0BC), Offset(0.12f, 0.12f)),
    Mist(180f, Color(0x10FCEFD8), Offset(0.40f, 0.09f)),
    Mist(240f, Color(0x12F2D8AE), Offset(0.80f, 0.20f)),
    Mist(160f, Color(0x0EFAE6C6), Offset(0.28f, 0.30f)),
    Mist(210f, Color(0x12F5DFC0), Offset(0.64f, 0.38f)),
    Mist(190f, Color(0x10FAEBD4), Offset(0.88f, 0.50f)),
    Mist(230f, Color(0x0EF6E2C4), Offset(0.20f, 0.60f)),
    Mist(170f, Color(0x0CFDF2E0), Offset(0.50f, 0.68f)),
    Mist(200f, Color(0x0EF7E6CC), Offset(0.76f, 0.78f)),
    Mist(240f, Color(0x0CFBF0DC), Offset(0.34f, 0.90f)),
)

/**
 * 画一整个背景。
 *
 * 抽成 [DrawScope] 扩展而不是只放在 Composable 里，是为了让「卡片内部透出的
 * 背景」也能复用同一份配方（玻璃的透明感必须与背后严格同源）。
 */
fun DrawScope.drawAurora(size: Size) {
    drawRect(
        brush = Brush.verticalGradient(
            colorStops = BaseStops,
            startY = 0f,
            endY = size.height,
        ),
        size = size,
    )

    drawMists(Mists, size, gain = MIST_GAIN)
    drawMists(FineMists, size, gain = FINE_MIST_GAIN)
    drawGrain(size)
}

/**
 * 纸纹（W26）：**折射真正的燃料**。
 *
 * 为什么光有渐变和雾还不够：折射是把背景按采样坐标压缩/位移，位移量再大，
 * 一条平滑的竖向渐变被位移 64dp 也只是同一条渐变上的另一个位置 —— 色差只有几个色阶，
 * 肉眼读成「没有折射」。玻璃要「弯」，背后必须有**高频内容**（文字、图片、细纹）。
 *
 * 我们没有图片，所以给一层 1px 的横向细纹（间隔 7dp、alpha 3%）。平地上看不见
 * （对比度低于 3%），但边缘折射带把它压缩之后，纹路密度会明显变高 ——
 * 那道「被挤细的纹」就是液态玻璃的标志。
 *
 * 调法：[GrainAlpha] 设 0 即关；嫌边缘太花降到 0.012。
 */
private const val GrainAlpha = 0.03f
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
