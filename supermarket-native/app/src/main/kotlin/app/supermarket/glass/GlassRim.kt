package app.supermarket.glass

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI

/**
 * 玻璃边缘光学层（W14 重写：超椭圆 + 分档斜面）。
 *
 * ## 为什么推倒重来
 *
 * 前两版一直「在 1.3dp 亮芯外面叠更多道描边」，真机三次判死（"不如原来的"
 * → "还是这样" → "没有液态玻璃质感"）。拿原版真机截图
 * `super_market-main/docs/preview/device/27-glass-v21-restored.png` 逐像素对照，
 * 差异根本不在「亮不亮」：
 *
 * | | 原版 | 旧 Kotlin 版 |
 * | --- | --- | --- |
 * | 形状 | 超椭圆（曲率连续） | 正圆角矩形（曲率突变） |
 * | 边缘 | **10dp 宽**、明暗连续的斜面 | 1.6dp 硬白线 |
 * | 外沿 | 柔灰过渡 | 0.55dp 深色发丝边（硬） |
 * | 卡身 | 上白下暖、有厚度 | 与页面同色的平板 |
 * | 悬浮 | 明显柔和投影 | 无阴影 |
 *
 * 描边叠得再多也只是「更粗的一条线」。这一版把边缘做成**面**：斜面沿深度
 * 分 7 档（alpha 1.0 → 0.2）叠成连续梯度，再乘上沿「左上→右下」的方向渐变，
 * 于是明暗在 10dp 内连续过渡，读成「材料厚度」而不是「画了个框」。
 *
 * ## 绘制顺序（全部在内容之下）
 *
 * 1. 斜面主带 0→10dp（7 档 × 方向渐变）
 * 2. 斜面柔尾 10→26dp（3 档，把斜面与卡身的接缝抹掉）
 * 3. 受光角光泽 1.3dp —— 只负责「锐度」
 * 4. 外沿发丝边 / 底部环境反光 —— 边界呼吸
 *
 * ⚠️ 仍然**不用模糊**：一次 BlurMaskFilter = 一个全面板离屏层，滚动与弹层
 * 动画逐帧重栅格化会掉帧。柔和感来自分档 + 渐变，不来自模糊。
 * ⚠️ 调用方必须把内容裁到同一形状（[SquircleShape]）：路径画在边界上。
 */
@Composable
fun GlassRim(
    radius: Dp,
    modifier: Modifier = Modifier,
    intensity: Float = 1f,
) {
    Spacer(modifier = modifier.fillMaxSize().glassRim(radius = radius, intensity = intensity))
}

/** 斜面主带宽度：10dp（原版 premium 材质在 1.5x 屏上的折射带量级）。 */
private val BevelWidth = 10.dp

/** 斜面之后再向内延伸的柔尾宽度。 */
private val BevelFeather = 16.dp

/** 主带分档数：7 档 ≈ 每 1.4dp 一档，档间 alpha 差 <0.12，肉眼无台阶。 */
private const val BEVEL_STEPS = 7

/** 柔尾分档数。 */
private const val FEATHER_STEPS = 3

/**
 * 把边缘光学挂成 [Modifier]：画在内容之下、与内容分属两个绘制节点。
 *
 * 路径（一条超椭圆 = 72 段折线，10 次 [PathOperation.Difference]）在
 * `drawWithCache` 里按尺寸算好；滚动、跳价只重放绘制命令，不重建几何。
 *
 * [bevel]/[feather] 是**带宽**，默认沿用降级路径的 10dp + 16dp 斜面（撑轮廓）。
 * haze 路径必须收窄到 1~2dp：真机上背后有折射，宽斜面会变成「白面」而不是「边」（W31）。
 *
 * [circular]：**轮廓曲线必须与调用方的 `clip` 是同一条**（W34）。
 * 降级路径的轮廓是超椭圆（`SquircleShape`），于是这里也画超椭圆；
 * haze 路径的 `clip` 与 `hazeGlass` 的 shape 被库限死成 `RoundedCornerShape`（正圆角），
 * 于是这里必须跟着画正圆角 —— 混着来会在 45° 处岔开 0.13·r（28dp 卡上约 3.7dp），
 * 亮带在角上被圆角裁掉半截，眼睛读成「一个不圆的椭圆」。
 */
fun Modifier.glassRim(
    radius: Dp,
    intensity: Float = 1f,
    bevel: Dp = BevelWidth,
    feather: Dp = BevelFeather,
    circular: Boolean = false,
): Modifier = drawWithCache {
    val radiusPx = radius.toPx()
    val bevelPx = bevel.toPx()
    val featherPx = (bevel + feather).toPx()

    val bands = buildList {
        val bounds = this@drawWithCache.size
        val step = bevelPx / BEVEL_STEPS
        for (i in 0 until BEVEL_STEPS) {
            val d0 = i * step
            val d1 = d0 + step + 0.4f // 0.4px 重叠，消掉抗锯齿缝
            add(
                ringBetween(bounds, radiusPx, d0, d1, circular) to
                    (1f - 0.80f * (i + 0.5f) / BEVEL_STEPS),
            )
        }
        val fStep = (featherPx - bevelPx) / FEATHER_STEPS
        for (i in 0 until FEATHER_STEPS) {
            val d0 = bevelPx + i * fStep
            val d1 = d0 + fStep + 0.4f
            add(
                ringBetween(bounds, radiusPx, d0, d1, circular) to
                    (0.24f * (1f - (i + 0.5f) / FEATHER_STEPS)),
            )
        }
    }

    onDrawBehind {
        drawGlassRim(
            size = size,
            radiusPx = radiusPx,
            intensity = intensity,
            bands = bands,
            circular = circular,
        )
    }
}

/** 光源：左上（Flutter `kGlassLightFrom` / `kGlassLightAngle = 3π/4`）。 */
const val K_GLASS_LIGHT_ANGLE: Double = 3.0 * PI / 4.0

/** 内缩 [insetPx] 的轮廓：超椭圆或正圆角，取决于调用方 `clip` 用的是哪条。 */
private fun rimPath(size: Size, radiusPx: Float, insetPx: Float, circular: Boolean): Path =
    if (circular) roundRectInsetPath(size, radiusPx, insetPx) else GlassSquircle.insetPath(size, radiusPx, insetPx)

/** 正圆角内缩轮廓：半径与内缩同减，四周带宽恒定。 */
private fun roundRectInsetPath(size: Size, radiusPx: Float, insetPx: Float): Path {
    val d = insetPx
    val r = (radiusPx - d).coerceIn(0f, minOf(size.width, size.height) / 2f)
    return Path().apply {
        addRoundRect(
            RoundRect(
                rect = Rect(d, d, size.width - d, size.height - d),
                cornerRadius = CornerRadius(r, r),
            ),
        )
    }
}

/** 两条内缩轮廓之间的环带。 */
private fun ringBetween(
    size: Size,
    radiusPx: Float,
    fromPx: Float,
    toPx: Float,
    circular: Boolean,
): Path = Path.combine(
    PathOperation.Difference,
    rimPath(size, radiusPx, fromPx, circular),
    rimPath(size, radiusPx, toPx, circular),
)

/**
 * 斜面方向渐变：沿左上 → 右下铺开。
 *
 * 八档：受光角（0~10%）近白并迅速回落，中段几乎透明（材料本体），
 * 背光角（74% 之后）先出一层极淡暖灰再收深 —— 「上面受光、下面吃影」。
 */
private fun bevelBrush(size: Size, alphaScale: Float): Brush = Brush.verticalGradient(
    colorStops = arrayOf(
        0.00f to Color.White.copy(alpha = 0.92f * alphaScale),
        0.08f to Color.White.copy(alpha = 0.62f * alphaScale),
        0.20f to Color.White.copy(alpha = 0.30f * alphaScale),
        0.34f to Color.White.copy(alpha = 0.12f * alphaScale),
        0.50f to Color.White.copy(alpha = 0.02f * alphaScale),
        0.70f to Color(0xFF8A7C6A).copy(alpha = 0.05f * alphaScale),
        0.88f to Color(0xFF6B5F51).copy(alpha = 0.10f * alphaScale),
        1.00f to Color(0xFF4E453B).copy(alpha = 0.17f * alphaScale),
    ),
    startY = 0f,
    endY = size.height,
)

/** 发丝边 / 光泽用的白渐变：受光角亮，走到对角归零。 */
private fun specularBrush(size: Size, alpha: Float): Brush = Brush.verticalGradient(
    colorStops = arrayOf(
        0.00f to Color.White.copy(alpha = alpha),
        0.14f to Color.White.copy(alpha = alpha * 0.45f),
        0.34f to Color.White.copy(alpha = alpha * 0.10f),
        0.55f to Color.White.copy(alpha = 0f),
        0.82f to Color.White.copy(alpha = 0f),
        1.00f to Color.White.copy(alpha = alpha * 0.30f),
    ),
    startY = 0f,
    endY = size.height,
)

/** 完整光学配方。 */
internal fun DrawScope.drawGlassRim(
    size: Size,
    radiusPx: Float,
    intensity: Float,
    bands: List<Pair<Path, Float>>,
    circular: Boolean = false,
) {
    // ① 斜面：从外沿往内一档比一档淡，方向渐变负责「左上受光、右下吃影」。
    for ((path, depthScale) in bands) {
        drawPath(path = path, brush = bevelBrush(size, intensity * depthScale))
    }

    // ② 受光角光泽：1.3dp，只压在左上 30% —— 给斜面一个「锐」的起点。
    drawPath(
        path = rimPath(size, radiusPx, 0.9.dp.toPx(), circular),
        brush = specularBrush(size, 0.16f * intensity),
        style = Stroke(width = 1.0.dp.toPx()),
    )

    // ③ 外沿发丝边：边界处光被吸收，整圈很淡的暗 —— 不能太深，否则又变回「一条灰边」。
    drawPath(
        path = rimPath(size, radiusPx, 0.4.dp.toPx(), circular),
        color = Color(0xFF0B1220).copy(alpha = 0.05f * intensity),
        style = Stroke(width = 1.0.dp.toPx()),
    )

    // ④ 底部环境反光：右下 1.2dp 的极淡白，让底边不是「一条灰线收尾」。
    drawPath(
        path = rimPath(size, radiusPx, 0.9.dp.toPx(), circular),
        brush = Brush.verticalGradient(
            colorStops = arrayOf(
                0.00f to Color.Transparent,
                0.72f to Color.Transparent,
                0.90f to Color.White.copy(alpha = 0.13f * intensity),
                1.00f to Color.White.copy(alpha = 0.20f * intensity),
            ),
            startY = 0f,
            endY = size.height,
        ),
        style = Stroke(width = 1.2.dp.toPx()),
    )
}
