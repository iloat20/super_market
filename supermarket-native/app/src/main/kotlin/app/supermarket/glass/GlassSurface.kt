package app.supermarket.glass

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 玻璃圆角令牌（与 Flutter 版逐值对齐）。
 *
 * [Card] = Flutter `kGlassRadius`；[Sheet] = 详情弹层的 30。**必须逐像素一致**：
 * 高光错开 1~2px 就不再像玻璃边缘，而像一条画歪的线（`glass_rim.dart` 原注释）。
 */
object GlassRadius {
    val Card: Dp = 28.dp
    val Sheet: Dp = 30.dp

    /** 订阅管理弹层：Flutter `watchlist_sheet` 的 28（与卡片同值，语义不同不合并） */
    val Watchlist: Dp = 28.dp
}

/**
 * 玻璃底膜不透明度（v21 透明玻璃 / v15 详情弹层口径）。
 *
 * 注意：底膜色**必须**是 [GlassPalette.background] —— 在实色底（`#F0EEE9`）上，
 * 同色膜的可见作用不是「变白」，而是压住滚动/弹层背后的内容（详情 93% 留 7%
 * 结构），玻璃感全部由 [GlassRim] 的边缘光学承担。
 */
object GlassMembrane {
    /** 列表卡：卡身与页面同色，只遮住下方内容 */
    const val CARD: Float = 0.76f

    /** 详情弹层：v15 口径，压住背后列表文字又留一点结构 */
    const val SHEET: Float = 0.93f
}

/**
 * 卡身填充：**上白下暖的竖向渐变**，不是单一底色。
 *
 * 原版卡片看起来是一块「有厚度的板」，一半功劳来自卡身本身就有明度梯度：
 * 顶部受光更白、底部渐回页面底色。单色填充 + 边缘描边 = 塑料片。
 */
object GlassFills {
    /**
     * 透明玻璃卡身：**低不透明度白膜**，让极光底的色温透上来。
     *
     * 真机的判断标准很简单：把卡片挪动一下，卡的明暗要跟着背景的光走。
     * 0.42→0.22 的竖向渐变既能压住文字对比度，又能让底光透出来；
     * 再厚重就回到「白卡」，再薄字就压不住背景。
     */
    fun card(thin: Boolean = false): Brush = if (thin) {
        // W28：底从护眼米黄换成中性豆腐白 `#F5F2EA`，膜跟着去掉黄调 ——
        // 原 #FFFBF2 压在 #F5F2EA 上会把卡片拉成淡奶油色，整页又黄回去。
        // 现在用 #FFFDF8（只带 2 级暖），卡比底亮一档但不染色。
        // 厚度 0.30/0.22/0.15：比 W26c 再厚一档，但仍然只有参考面板的一半，
        // 因为参考面板是整屏大面，我们是一张 110dp 的小卡，膜太厚会糊掉折射。
        Brush.verticalGradient(
            colorStops = arrayOf(
                0.00f to Color(0xFFFFFDF8).copy(alpha = 0.300f),
                0.45f to Color(0xFFFFFDF8).copy(alpha = 0.220f),
                1.00f to Color(0xFFFFFDF8).copy(alpha = 0.150f),
            ),
        )
    } else {
        Brush.verticalGradient(
            colorStops = arrayOf(
                0.00f to Color(0xFFFFFDF8).copy(alpha = 0.340f),
                0.45f to Color(0xFFFFFDF8).copy(alpha = 0.260f),
                1.00f to Color(0xFFFFFDF8).copy(alpha = 0.190f),
            ),
        )
    }

    /**
     * 弹层底膜。
     *
     * - `haze = false`：高不透明膜（93%），要自己挡住背后的列表文字，玻璃感全交给边缘光学；
     * - `haze = true`（W24，弹层搬进主窗口之后）：背后是**真模糊**，膜降到 0.52 → 0.40，
     *   只负责把字压到底色上、别让极光底的花纹钻进数字里。给到 0.7 以上就把折射糊成奶白，
     *   和 W19 之前被否的那几版是同一个病。
     */
    fun sheet(haze: Boolean = false): Brush = if (haze) {
        Brush.verticalGradient(
            colorStops = arrayOf(
                0.00f to Color(0xFFFFFDF8).copy(alpha = 0.560f),
                0.50f to Color(0xFFFFFDF8).copy(alpha = 0.480f),
                1.00f to Color(0xFFFFFDF8).copy(alpha = 0.420f),
            ),
        )
    } else {
        Brush.verticalGradient(
            colorStops = arrayOf(
                0.00f to Color(0xFFFEFCF7).copy(alpha = GlassMembrane.SHEET),
                1.00f to GlassPalette.background.copy(alpha = GlassMembrane.SHEET),
            ),
        )
    }
}

/**
 * 一「块」玻璃：裁剪 → 材质 → 内容。
 *
 * ## 两个引擎（W23）
 *
 * 页面根用 `LocalGlassHaze` 提供了采样源，就走 **haze 玻璃**（[HazeGlassPanel]）：
 * 折射带把背后的极光底掰弯，面板内部与背景等价，边缘再没有任何绘制层。
 *
 * 没提供时（Robolectric 基线、API < 31、或调用方显式 `haze = false`）走
 * **W14~W22 的自绘斜面**：超椭圆 + 底膜 + [GlassRim] 的八道边缘光学。
 * 弹层（详情 / 订阅管理）自 W24 起搬进主窗口（[app.supermarket.ui.GlassSheetHost]），
 * 与极光底同窗口，所以**也走 haze**；只有当 `LocalGlassHaze` 没提供时才降级。
 *
 * ## 结构铁律（W7，别按「顺手」改）
 *
 * `Box { 材质层；内容 }` —— 玻璃是**背景层**，内容是叠在上面的另一层：
 * 1. 材质只依赖 `size/radius/fill`，跳价只重绘文字，不重跑整块玻璃；
 * 2. 内容在自己的节点里（对应 Flutter `paint_isolation_test` 的不变量）；
 * 3. 裁剪在外层，溢出的 1~2px 被切在形状内。
 *
 * @param radius 圆角，必须与外形逐像素一致；用 [GlassRadius] 令牌
 * @param fill 底膜；**只用于降级路径**（haze 路径下不画，见 W25 注释）
 * @param intensity 光学强度：完整面板 1.0，小面积（提示条/胶囊）降到 0.8
 * @param shadow 悬浮阴影（弹层/卡片用）
 * @param haze 是否允许走 haze 引擎；独立窗口里的弹层传 false
 */
@Composable
fun GlassSurface(
    radius: Dp,
    modifier: Modifier = Modifier,
    fill: Color = GlassPalette.background.copy(alpha = GlassMembrane.CARD),
    intensity: Float = 1f,
    shadow: Dp = 0.dp,
    haze: Boolean = true,
    sweepOnAppear: Boolean = false,
    sweepDelayMs: Int = 0,
    content: @Composable BoxScope.() -> Unit,
) {
    GlassSurface(
        radius = radius,
        modifier = modifier,
        fill = SolidColor(fill),
        intensity = intensity,
        shadow = shadow,
        haze = haze,
        sweepOnAppear = sweepOnAppear,
        sweepDelayMs = sweepDelayMs,
        content = content,
    )
}

/**
 * 同一块玻璃，底膜可以是**渐变**（Flutter `GlassPanel` 的 `tint: LinearGradient` 对应物）。
 *
 * 为什么单列一个重载而不是把 `fill` 改成 `Brush`：绝大多数调用点传的是单色
 * （76%/93% 底膜），改成 Brush 会把 `GlassPalette.background.copy(alpha = …)`
 * 这些最常用的写法全部变成 `SolidColor(...)`，噪音大于收益。
 */
@Composable
fun GlassSurface(
    radius: Dp,
    modifier: Modifier = Modifier,
    fill: Brush,
    intensity: Float = 1f,
    shadow: Dp = 0.dp,
    haze: Boolean = true,
    sweepOnAppear: Boolean = false,
    sweepDelayMs: Int = 0,
    /**
     * haze 路径下要不要铺 [fill]（W29）。
     *
     * 列表卡传 false：用户口径「卡片不要白色，要透明液体玻璃」—— 卡面就是背景本身，
     * 可见性只靠边缘折射 + 一圈 0.45 强度的边光。弹层（详情 / 订阅）保持 true：
     * 背后是列表文字，必须有膜把字压掉。
     */
    membraneOnHaze: Boolean = true,
    content: @Composable BoxScope.() -> Unit,
) {
    val hazeState = LocalGlassHaze.current
    if (haze && hazeState != null && supportsGlassHaze) {
        // W26b：haze 路径重新吃 fill，但只吃「薄膜」——背景太匀时 0 膜会让卡片消失。
        // 面板内部与背景等价，可见性全在边界折射；铺一层白膜等于把折射刷白，
        // 读成「磨砂白片 + 彩边」。fill 只服务降级路径（Robolectric 基线 / API < 31）。
        HazeGlassPanel(
            haze = hazeState,
            radius = radius,
            modifier = modifier,
            shadow = shadow,
            fill = if (membraneOnHaze) fill else SolidColor(Color.Transparent),
            sweepOnAppear = sweepOnAppear,
            sweepDelayMs = sweepDelayMs,
            membraneOnHaze = membraneOnHaze,
            content = content,
        )
        return
    }
    RimGlassSurface(
        radius = radius,
        modifier = modifier,
        fill = fill,
        intensity = intensity,
        shadow = shadow,
        content = content,
    )
}

/**
 * W14~W22 的自绘斜面玻璃（降级路径，也是渲染基线正在跑的那条路）。
 *
 * 两个形状类，同一个几何：
 * - clip / background / shadow 用 `SquircleShape`（普通 Shape，W14 起视觉已验证）；
 * - lens 只吃 CornerBasedShape，单独给一份 `SquircleCornerShape`。
 *
 * 混用是有原因的：把 CornerBasedShape 交给 `Modifier.shadow` 会在卡外多画一圈
 * 矩形投影边（真机上那条"离卡 5px 的浅色框"），换回普通 Shape 就没了。
 */
@Composable
private fun RimGlassSurface(
    radius: Dp,
    modifier: Modifier,
    fill: Brush,
    intensity: Float,
    shadow: Dp,
    content: @Composable BoxScope.() -> Unit,
) {
    val shape = remember(radius) { SquircleShape(radius) }
    val lensShape = remember(radius) { SquircleCornerShape(radius) }
    // W21：有 backdrop（真折射）时**不要投影、不要边光** —— 用户要的就是
    // 「一块会扭背景的玻璃」，卡片周围的白光与阴影全部撤掉，只留折射本身。
    // 阴影必须在裁剪之外（先画影子再裁内容）；无阴影时直接 clip 省一个图层参数。
    val backdrop = LocalGlassBackdrop.current
    val outer = if (backdrop != null) {
        Modifier.clip(shape)
    } else if (shadow > 0.dp) {
        Modifier.shadow(
            elevation = shadow,
            shape = shape,
            clip = true,
            ambientColor = Color.Transparent,
            spotColor = GlassPalette.shadow,
        )
    } else {
        Modifier.clip(shape)
    }
    // W17：clip 必须排在折射**之前**。drawBackdrop 的采样层带着 padding 且自己不受
    // shape 约束，排在 clip 之后就整块漏到卡片外面（W16 的幽灵描边）。放在 inner 侧
    // 才能被裁进卡片轮廓。
    val refraction = if (backdrop != null) {
        Modifier.liquidGlass(backdrop, lensShape, radius, fill)
    } else {
        Modifier
    }
    Box(
        modifier = modifier
            .then(outer)
            .then(refraction)
            // 有折射时卡身薄膜由 onDrawSurface 画（顺序：采样 → 薄膜 → 内容），
            // 这里再铺一层就把折射盖成奶白片了。
            .then(if (backdrop == null) Modifier.background(fill, shape) else Modifier)
    ) {
        // ① 边缘光学（W22）：有折射时也画，但只给 0.45 —— 豆腐白平底上
        // 纯折射几乎不可见，卡片会「飘」成几行字；这点边光是让玻璃能读出来，
        // 又不到 W19 那圈白光的程度（那版的问题是强度 1.0 且带外沿发丝）。
        Box(
            modifier = Modifier
                .matchParentSize()
                .glassRim(
                    radius = radius,
                    intensity = if (backdrop != null) intensity * 0.45f else intensity,
                )
        )
        // ② 内容：与玻璃平级的另一层
        content()
    }
}
