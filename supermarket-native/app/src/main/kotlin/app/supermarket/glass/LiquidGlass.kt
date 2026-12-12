package app.supermarket.glass

import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.colorControls
import com.kyant.backdrop.effects.vibrancy

/**
 * iOS 26 液态玻璃（W15 → W17）——接 [Kyant Backdrop](https://github.com/Kyant0/AndroidLiquidGlass)。
 *
 * ## 分工
 *
 * 1. `rememberLayerBackdrop()` + `Modifier.layerBackdrop(...)` 把**背景层**（极光底）
 *    拍成一张可采样的 backdrop；
 * 2. 玻璃面用 `Modifier.drawBackdrop(...)` 在自己这块区域采样它，再按
 *    `vibrancy → lens` 合成。
 *
 * ## W17：三个把「玻璃」做没了的结构性 bug（读库源码定位）
 *
 * 1. **高光被压在玻璃下面**。`drawBackdrop` 的修饰符链是
 *    `innerShadow → shadow → highlight → 采样层 → content`：highlight 先画、玻璃层
 *    后画，而不透明的背景采样直接把高光盖死。我们那 1dp/0.5 的亮边从来没显示过。
 *    → 三个光学参数全传 `null`，边光交回自己画的 [glassRim]（画在 content 层，可见）。
 * 2. **玻璃层比卡片大一圈且不受裁剪**。模糊会给采样层加 `padding`，这一层不受 shape
 *    裁剪，卡外就多出一条模糊带的边界——真机上「离卡 10dp 的幽灵描边」就是它。
 *    → ① 去掉 `blur`（padding 归零）；② [GlassSurface] 把 `clip` 提到折射之前。
 * 3. **卡身薄膜画在了玻璃下面**。`.background()` 在折射层之后画，等于给玻璃糊层奶白。
 *    → 薄膜改由 `onDrawSurface` 画（采样层之上、内容之下），顺序才对。
 *
 * ## 版本门槛
 *
 * - `RenderEffect` 要 **API 31**；`lens` 走 RuntimeShader 要 **API 33**；
 * - 低于门槛：不挂 backdrop，退回 W14 的 Canvas 斜面。
 */
val LocalGlassBackdrop = staticCompositionLocalOf<LayerBackdrop?> { null }

/** 建一个空 backdrop：只放一次（页面根），别在列表项里建。 */
@Composable
fun rememberGlassBackdrop(): LayerBackdrop = rememberLayerBackdrop()

/** 把这一层的内容注册成「可被折射的背景」（我们挂给极光底）。 */
fun Modifier.glassBackdropLayer(backdrop: LayerBackdrop): Modifier = layerBackdrop(backdrop)

/**
 * 当前环境能不能做真正的折射（lens）。
 *
 * 除了 API 33，还要排除 Robolectric：JVM 软渲染把 lens 的 SkSL 交给 Skia 编译会
 * 直接报 `cannot swizzle value of type 'shader'`（渲染基线因此崩过一次）。测试里
 * 跳过 lens，其余（采样、薄膜、裁剪）照常跑，基线照样能验证"透"。
 */
val supportsLiquidLens: Boolean
    get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        Build.FINGERPRINT != "robolectric"

/**
 * 玻璃面的折射层。
 *
 * - **不加 blur**：极光底本身是渐变，不需要糊；一加 blur 采样层就要外扩 padding，
 *   卡外会多出一圈接缝（W16 的幽灵描边就是它）。
 * - `lens(height 8dp, amount 14dp)`：边缘很薄的一条折射带，卡片主体保持平。
 * - `fill`：卡身薄膜，画在采样层**之上**（`onDrawSurface`），压住色噪又不盖掉折射。
 */
fun Modifier.liquidGlass(
    backdrop: LayerBackdrop,
    shape: Shape,
    cornerRadius: Dp,
    fill: Brush,
): Modifier {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return this
    val height = minOf(8.dp, cornerRadius * 0.3f)
    val amount = minOf(14.dp, cornerRadius * 0.5f)
    return drawBackdrop(
        backdrop = backdrop,
        shape = { shape },
        effects = {
            // 不要 vibrancy()（= 饱和度 ×1.5）：玻璃一饱和，就比背景更"有色"，
            // 看起来像染色塑料片。W18 改成「略压暗 + 几乎不增饱和」——真实玻璃
            // 透过去是比背后暗一点点的，这才读得出"透"。
            colorControls(brightness = -0.05f, contrast = 1f, saturation = 1.02f)
            if (supportsLiquidLens) {
                lens(
                    refractionHeight = height.toPx(),
                    refractionAmount = amount.toPx(),
                    // W21：豆腐白是**纯平底**，没有光雾可供扭折，纯折射在视觉上等于零。
                    // 打开 depthEffect 让 shader 按「玻璃有厚度」自己造出边缘的明暗，
                    // 这是平底上唯一能看见的「折射」。位移量仍压在 8~14dp，
                    // 不会重演 W15 那种把矩形掰成鼓包的情况。
                    depthEffect = true,
                    chromaticAberration = false,
                )
            }
        },
        // 三个光学参数必须显式关掉：库里它们是画在玻璃层**下面**的，永远看不见，
        // 只会在卡外留一圈没被裁掉的边（见文件头 W17 第 1 条）。
        highlight = null,
        shadow = null,
        innerShadow = null,
        onDrawSurface = { drawRect(brush = fill) },
    )
}
