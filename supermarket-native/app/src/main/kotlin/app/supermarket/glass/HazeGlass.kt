@file:OptIn(ExperimentalHazeApi::class)

package app.supermarket.glass

import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.ExperimentalHazeApi
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.glass.GlassOptics
import dev.chrisbanes.haze.glass.GlassStyle
import dev.chrisbanes.haze.glass.RefractionProfile
import dev.chrisbanes.haze.glass.hazeGlass
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState

/**
 * 液态玻璃引擎：`haze-glass` 2.2.0（W23 接管卡片材质）。
 *
 * ## 与 W15~W22 的 Kyant Backdrop 差在哪
 *
 * 两个库的架构是同一件事——「把背景拍成一层可采样的 bitmap，玻璃面在窗口坐标里
 * 采样它」——差别在采样之后做什么：
 *
 * - Kyant 的 `lens` 是「按半径量把边缘像素往内吸」。卡片只有 110dp 高、圆角 28dp，
 *   任何可感知的位移都会把矩形轮廓掰成鼓包（W15 的 28dp 鼓包、W16 的 10dp 幽灵框），
 *   所以 W19 只能撤掉折射，退回纯 Canvas 斜面。
 * - haze-glass 的 `GlassStyle.clear` 是「1.25dp 浅模糊 + 28dp 折射带 + 边缘二次折射
 *   细节」，位移发生在带内、不重写轮廓，所以可以既保留折射、又不糊形状。
 *
 * ## 观感契约（照抄 milan-music 的结论，别按「顺手」调）
 *
 * 面板内部**与背景等价**，可见性全部来自边界的光学。库预设会额外画四条边
 * （镜面高光 / 菲涅尔 / 贴边亮带 / 外侧硬线）并在亮背景上把整块面板推高约 15 级，
 * 在浅色底上读成「奶白块 + 塑料描边」，所以下面逐条归零。
 *
 * ## 硬约束
 *
 * 1. 玻璃与 `hazeSource` 必须是**兄弟节点**，不能嵌在 source 里面；
 * 2. 玻璃祖先不能带 `graphicsLayer { scaleX/scaleY }`（采样坐标按窗口算，会错位）；
 * 3. 背景必须有几十像素尺度的明暗/色相起伏 —— 实色底上折射无内容可弯，
 *    这也是 [AuroraBackground] 必须回来的原因。
 */
val LocalGlassHaze = staticCompositionLocalOf<HazeState?> { null }

/** 建一个采样源：只放一次（页面根），别在列表项里建。 */
@Composable
fun rememberGlassHaze(): HazeState = rememberHazeState()

/** 把这一层的内容注册成「可被玻璃折射的背景」（我们挂给极光底）。 */
fun Modifier.glassHazeSource(haze: HazeState): Modifier = hazeSource(haze)

/**
 * 当前环境能不能走 haze 玻璃。
 *
 * `RenderEffect` 要 API 31；低版本留在 W19 的自绘斜面（[GlassSurface] 的旧分支）。
 * Robolectric 的 JVM 软渲编不了 RuntimeShader 的 SkSL，一并排除 —— 渲染基线
 * 因此继续走旧分支，保持「基线展示的就是测试真正跑的那条路」。
 */
val supportsGlassHaze: Boolean
    get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
        Build.FINGERPRINT != "robolectric"

/** 色散强度 0..1：Clear 预设 0.04，库文档起步区间 0.1~0.25；110dp 高的卡片取下沿。 */
internal const val GlassChromaticAberration = 0.18f

private const val FastMs = 140
private const val MediumMs = 240

/**
 * 把一个圆角落成一条 `GlassStyle`。
 *
 * 底座必须是 `GlassStyle.clear`：`regular` 的模糊按最短边自适应到 20~25dp、
 * 白点 0.55、`refractionDetailIntensity = 0` —— 在 110dp 的卡片上就是
 * 「糊成一块奶白、边缘不弯」，正是 W19 之前那几版被否的原因。
 */
internal fun liquidGlassStyle(shape: RoundedCornerShape): GlassStyle =
    GlassStyle.clear.then {
        shape(shape)
        // 一、不做色调偏移。白点 + 对比度两段在亮底上共抬约 15 级，并抹掉暗边。
        whitePoint(0f)
        contrast(0f)
        // 二、镜面高光与菲涅尔：**不全关**（W32）。全关时卡面只剩折射，
        // 而底色是哑光渐变、几乎没有可弯的内容，真机上就是「没有玻璃」。
        // 库的这两个通道是 1dp 量级的方向光与边缘提亮，不是白面，给到默认的一半。
        specularIntensity(0.34f)
        ambientResponse(0.10f)
        // 三、关掉绘制型暗带：它是按形状描的一圈固定暗色，读成「脏边」。
        edgeShadow(Color.Transparent)
        // 四、边缘通道（W31 修正）：**不再把 rimHighlight 归零**。
        // W23~W30 归零的后果是库内没有边，只能靠我们自绘的 10dp 斜面补 ——
        // 那是降级路径的几何（7 档 × 10dp + 16dp 柔尾），压在真机的折射上就是
        // 「一条白带 + 一条暗带」，卡片整体读成白卡。用户三次反馈「不要白色 / 边光低一点」，
        // 本质不是强度，是**带宽**：10dp 的白是面，1dp 的白才是边。
        // 改用库自带的细边：0.9dp、只给上下沿（sides = 0），强度 0.5；
        // 外侧硬线保持关闭（Clear 默认是黑 58%，那才是「塑料描边」）。
        rimHighlight(0.5f, 0.9.dp, 0f)
        edgeOutline(Color.Transparent, 0.dp)
        chromaticAberrationStrength(GlassChromaticAberration)
        // 五、折射剖面（W26）：参考实现用 clear 默认值（strength 0.85 / 位移 56dp /
        // Edge(28dp) 带 / 细节 0.76）。用户真机反馈「折射好像没有」，这里把三个量往上推：
        // 强度 0.95、位移 64dp、折射带 34dp、边缘二次折射 0.92 —— 带子更宽、压缩比更大，
        // 平缓渐变背景上也能读出边缘那道被挤细的色带。
        optics(
            GlassOptics.clear.copy(
                refractionStrength = 0.98f,
                refractionDisplacement = 76.dp,
                refractionProfile = RefractionProfile.Edge(40.dp),
                refractionDetailIntensity = 0.95f,
            ),
        )
        // 六、按压流光：声明即装指针观察（不消费触摸），瞬态、松手即走。
        // 进快出慢，读作「手指压出来的光」，不是按钮闪一下。
        hovered {
            lightingIntensity(0.16f)
        }
        pressed {
            animate(toSpec = tween(FastMs), fromSpec = tween(MediumMs)) {
                lightingIntensity(0.34f)
                refractionMultiplier(1.12f)
            }
        }
    }

/**
 * 一块 haze 玻璃。**绘制顺序逐条对齐 milan-music 的 `liquid-glass-kit`**：
 *
 * 投影（落在背景上）→ 裁剪 → 扫光 → 采样 + 折射 → 内容。
 *
 * ## W25：为什么这里**不再画白膜**
 *
 * 上一版在采样层之上铺了一层 `GlassFills.card(thin)`（0.110 / 0.070 / 0.045 的白）。
 * 参考实现（`liquid-glass-kit/LiquidGlass.kt`）里根本没有这一层 —— 它的面板内部
 * **与背景等价**，全部可见性来自边界折射，README 把「太白了 / 不透明」直接归因于
 * 「加了 tint」。白膜在 110dp 的卡上等于把折射掰出来的内容又刷白一遍，
 * 真机上就表现成「磨砂白片 + 一圈彩边」，而不是「一块弯背景的玻璃」。
 *
 * 代价写清楚：文字直接压在被折射的背景上，可读性靠 [AuroraBackground] 的低对比
 * （雾团 alpha 只有 0.05~0.13）。如果真机上字被背景吃掉，正确的加法是压背景，
 * **不是**把膜加回来。
 */
@Composable
internal fun HazeGlassPanel(
    haze: HazeState,
    radius: Dp,
    modifier: Modifier,
    shadow: Dp,
    fill: Brush = SolidColor(Color.Transparent),
    sweepOnAppear: Boolean = false,
    sweepDelayMs: Int = 0,
    isDark: Boolean = isSystemInDarkTheme(),
    content: @Composable BoxScope.() -> Unit,
) {
    // W26：曲率交回调用方 —— 参考实现的 `shape` 就是形参，谁用谁给。
    // 这里用 `RoundedCornerShape` 而不是 W15 的 `ContinuousRoundedCornerShape(0.6f)`：
    // 卡片自己的 `clickable` 水波纹一直按 `RoundedCornerShape` 裁，两者同形状之后
    // 按下涟漪和玻璃边缘不会再差半个像素。
    val shape = remember(radius) { RoundedCornerShape(radius) }
    // Style 走 identity 比较：换半径必须重建，否则面板不跟随形状。
    val style = remember(shape) { liquidGlassStyle(shape) }

    Box(
        modifier = modifier
            .then(
                if (shadow > 0.dp) {
                    // 参考实现的投影色（0x0D / 0x14 的纯黑），不是我们那条偏蓝的 0x1A213A5C：
                    // 蓝影落在暖白底上会读成「脏边」。
                    Modifier.shadow(
                        elevation = shadow,
                        shape = shape,
                        // 先画影子再裁内容：clip 放在 shadow 之后，影子才落在卡外。
                        clip = false,
                        ambientColor = Color(0x0D000000),
                        spotColor = Color(0x14000000),
                    )
                } else {
                    Modifier
                }
            )
            .clip(shape)
            // 扫光夹在 clip 与采样之间（参考实现的顺序）：靠形状收掉旋转溢出的矩形，
            // 又不参与采样坐标。
            .then(if (sweepOnAppear) Modifier.glassSweepOnAppear(true, isDark, sweepDelayMs) else Modifier)
            .hazeGlass(input = HazeInput.Backdrop(haze), style = style)
            // W26b：薄膜**回来了，但只给一点点**。真机上「太透明」的根因不是折射弱，
            // 而是背景本身太匀：面板内部与背景等价时，卡片只剩边缘一圈光学，
            // 眼睛读成「没有卡」。0.20 → 0.15 → 0.10 的白只做「比底色亮一档」，
            // 让卡读成一块面，同时不足以把折射刷白（W25 那次是 0 膜，另一头是 0.11 也嫌薄）。
            .drawWithContent {
                if (fill != SolidColor(Color.Transparent)) drawRect(brush = fill)
                drawContent()
            },
        content = {
            // W32：**1.4dp 的窄斜面**（不是 W14 的 10dp）。
            // 纯折射在哑光底上读不出来，需要一圈方向性的厚度；但带宽必须收到「边」的量级，
            // 否则就是白面（W31 的教训）。1.4dp + 2.6dp 柔尾，强度 0.85。
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .glassRim(
                        radius = radius,
                        intensity = 0.85f,
                        bevel = 1.4.dp,
                        feather = 2.6.dp,
                        // W34：`clip` 与 `hazeGlass` 都是正圆角（库只吃 RoundedCornerShape），
                        // 边缘光学必须画同一条曲线。之前这里画超椭圆，45° 处比圆角多出
                        // 0.13·r（28dp ≈ 3.7dp），亮带在角上被裁掉半截 —— 真机上就是
                        // 「卡片的椭圆明显不圆」。
                        circular = true,
                    ),
            )
            content()
        },
    )
}

/**
 * 玻璃面板「出现」时的一次扫光（iOS 27 的 specular 口径）。
 *
 * 三条硬约束：纯叠加绘制（不读 HazeState、不改采样坐标）、一次即完（不做常驻动画）、
 * 峰值 alpha ≤ [MaxPeakAlpha]（超过 8% 就从「材质」变成「白色塑料条」）。
 *
 * ## W26：浅色玻璃也扫了
 *
 * 参考实现（`liquid-glass-kit`）里 `alphaFor` 对浅色玻璃返回 0，理由是「6% 白加在
 * 接近 255 的面板上等于没加」。但那是**纯白面板**的结论；我们现在面板内部与背景等价
 * （撤了白膜），背后是暖黄渐变，7% 的白带扫过去是能看见的 —— 用户也明确要「加扫光」。
 * 深色仍是 6%，浅色给到 7%，都在 8% 硬上限内。
 *
 * 多块一起扫会被读成一次故障，所以支持 [glassSweepOnAppear] 的 `delayMs` 错峰。
 */
object GlassSweep {
    const val DurationMs = 320
    const val PeakAlpha = 0.06f
    const val LightPeakAlpha = 0.07f
    const val MaxPeakAlpha = 0.08f
    const val BandWidthFraction = 0.35f
    const val AngleDeg = 12f

    fun bandStart(progress: Float): Float {
        val center = -BandWidthFraction + progress * (1f + 2f * BandWidthFraction)
        return center - BandWidthFraction / 2f
    }

    fun bandEnd(progress: Float): Float = bandStart(progress) + BandWidthFraction

    fun alphaFor(darkGlass: Boolean): Float = if (darkGlass) PeakAlpha else LightPeakAlpha
}

internal fun Modifier.glassSweep(peakAlpha: Float, progress: () -> Float): Modifier = drawWithContent {
    drawContent()

    val p = progress()
    if (p <= 0f || p >= 1f || peakAlpha <= 0f) return@drawWithContent

    val width = size.width
    val startX = width * GlassSweep.bandStart(p)
    val endX = width * GlassSweep.bandEnd(p)

    // 进度只在绘制阶段读：Animatable 每帧都变，组合期读会把动画变成每帧重组。
    rotate(degrees = GlassSweep.AngleDeg, pivot = center) {
        drawRect(
            brush = Brush.horizontalGradient(
                0f to Color.Transparent,
                0.5f to Color.White.copy(alpha = peakAlpha),
                1f to Color.Transparent,
                startX = startX,
                endX = endX,
            ),
            topLeft = Offset(-size.height, -size.height),
            size = Size(width + 2f * size.height, 3f * size.height),
        )
    }
}

@Composable
internal fun Modifier.glassSweepOnAppear(
    enabled: Boolean,
    isDark: Boolean,
    delayMs: Int = 0,
): Modifier {
    val peakAlpha = GlassSweep.alphaFor(isDark)
    if (!enabled || peakAlpha <= 0f || delayMs < 0) return this
    val sweep = remember { Animatable(0f) }
    LaunchedEffect(delayMs) {
        if (delayMs > 0) kotlinx.coroutines.delay(delayMs.toLong())
        sweep.animateTo(1f, tween(GlassSweep.DurationMs, easing = FastOutSlowInEasing))
    }
    return glassSweep(peakAlpha) { sweep.value }
}
