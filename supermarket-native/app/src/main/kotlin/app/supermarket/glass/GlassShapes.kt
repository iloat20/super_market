package app.supermarket.glass

import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * 超椭圆（squircle）——Flutter 版 `LiquidRoundedSuperellipse(28)` 的移植。
 *
 * ## 为什么必须是超椭圆（W14 视觉攻坚的结论）
 *
 * 真机对比暴露的是**形状**而不是描边：Flutter 卡片用四分之一超椭圆做圆角，
 * 角部曲率是连续的；而我们一直用 `RoundedCornerShape`（正圆弧），圆弧和直边
 * 的接点有一条曲率突变，人眼在 28dp 上就能读出来——读成「一个画了圆角的
 * 白方块」，而不是「一块压出来的材料」。描边再怎么加厚，形状不对就永远差
 * 那口气。
 *
 * ## 参数
 *
 * 角部曲线取 |u|^n + |v|^n = 1 的四分之一段（u、v 为角心局部坐标，半径归一）：
 * - n = 2 就是正圆（`RoundedCornerShape` 等价物，不用）
 * - n = 4 是 iOS 近似值，曲率连续、角部略「方」，是 Flutter 那个形状的观感
 * - n 再大角部会硬成直角
 *
 * 采样 [steps] 段折线而不是 mess 成贝塞尔：28dp 角、18 段，单段弧长 < 0.4dp，
 * 在高 DPI 上肉眼无折线；而 Path 一旦建成会被 [androidx.compose.ui.draw.drawWithCache]
 * 缓存，只在尺寸变化时重建一次。
 */
object GlassSquircle {
    /** 指数 n：4 = iOS 近似。Flutter `LiquidRoundedSuperellipse` 用的是同类曲线。 */
    const val EXPONENT: Float = 4f

    /** 每个角采样段数。 */
    private const val STEPS: Int = 40

    fun path(rect: Rect, radiusPx: Float, exponent: Float = EXPONENT): Path {
        val r = radiusPx.coerceAtMost(min(rect.width, rect.height) / 2f).coerceAtLeast(0f)
        val path = Path()
        if (r <= 0.01f) {
            path.addRect(rect)
            return path
        }
        val exp = 2f / exponent
        val halfPi = (PI / 2.0).toFloat()

        // 角心 + 局部缩放：p(t) = c + (sx·r·cos^exp(t), sy·r·sin^exp(t))
        fun point(cx: Float, cy: Float, sx: Float, sy: Float, t: Float): Offset {
            val c = cos(t).coerceAtLeast(0f).pow(exp)
            val s = sin(t).coerceAtLeast(0f).pow(exp)
            return Offset(cx + sx * r * c, cy + sy * r * s)
        }

        val tlX = rect.left + r; val tlY = rect.top + r
        val trX = rect.right - r; val trY = rect.top + r
        val brX = rect.right - r; val brY = rect.bottom - r
        val blX = rect.left + r; val blY = rect.bottom - r

        // 左上：左边点 (left, top+r) → 上边点 (left+r, top)
        val start = point(tlX, tlY, -1f, -1f, 0f)
        path.moveTo(start.x, start.y)
        for (i in 1..STEPS) {
            val o = point(tlX, tlY, -1f, -1f, halfPi * i / STEPS)
            path.lineTo(o.x, o.y)
        }
        // 右上：上边点 → 右边点
        for (i in 0..STEPS) {
            val o = point(trX, trY, 1f, -1f, halfPi * (1f - i.toFloat() / STEPS))
            path.lineTo(o.x, o.y)
        }
        // 右下：右边点 → 下边点
        for (i in 0..STEPS) {
            val o = point(brX, brY, 1f, 1f, halfPi * i.toFloat() / STEPS)
            path.lineTo(o.x, o.y)
        }
        // 左下：下边点 → 左边点
        for (i in 0..STEPS) {
            val o = point(blX, blY, -1f, 1f, halfPi * (1f - i.toFloat() / STEPS))
            path.lineTo(o.x, o.y)
        }
        path.close()
        return path
    }

    /** 内缩 [insetPx] 的超椭圆（圆角同步收窄，保证四周带宽度一致）。 */
    fun insetPath(size: Size, radiusPx: Float, insetPx: Float, exponent: Float = EXPONENT): Path {
        val d = insetPx
        val rect = Rect(d, d, size.width - d, size.height - d)
        return path(rect, (radiusPx - d).coerceAtLeast(1f), exponent)
    }

    /** 环形带：外轮廓减内轮廓（用于把「斜面」一次填成渐变带，而不是叠很多道描边）。 */
    fun ring(size: Size, radiusPx: Float, insetPx: Float): Path {
        val outer = path(Rect(Offset.Zero, size), radiusPx)
        val inner = insetPath(size, radiusPx, insetPx)
        return Path.combine(PathOperation.Difference, outer, inner)
    }
}

/**
 * 把超椭圆包成 Compose [Shape]：`clip` / `background` / `shadow` 都能吃。
 *
 * 缓存 key 里带上 `radius` 与 `exponent`，同尺寸下 `createOutline` 只算一次。
 */
class SquircleShape(
    private val radius: Dp,
    private val exponent: Float = GlassSquircle.EXPONENT,
) : Shape {
    private var lastSize: Size = Size.Zero
    private var lastOutline: Outline? = null

    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline {
        val cached = lastOutline
        if (cached != null && lastSize == size) return cached
        val outline = Outline.Generic(
            GlassSquircle.path(
                rect = Rect(Offset.Zero, size),
                radiusPx = with(density) { radius.toPx() },
                exponent = exponent,
            ),
        )
        lastSize = size
        lastOutline = outline
        return outline
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SquircleShape) return false
        return radius == other.radius && exponent == other.exponent
    }

    override fun hashCode(): Int = 31 * radius.hashCode() + exponent.hashCode()
}

/**
 * 超椭圆 + [CornerBasedShape]：W15 的桥梁。
 *
 * Kyant Backdrop 的 `lens()` 要拿 `CornerBasedShape` 读 `minCornerRadius`
 * （它得知道"斜面最多能做多厚"），而 [SquircleShape] 交的是
 * `Outline.Generic`，被降级成圆形折射 -> 角上和卡片轮廓错位。
 *
 * 所以这里把同一条超椭圆曲线包成 `CornerBasedShape`：形状还是 W14 那个
 * `|u|⁴+|v|⁴`，但类型上满足 lens 的约束，`clip`/`background`/`lens`
 * 三处拿到的是**同一个 outline**，边缘不会打架。
 *
 * `copy()` 直接返回自身：本项目的圆角四角等值且从不走 Material 的
 * shape 复制路径，做真实复制只会引入一个没有调用方的分叉。
 */
class SquircleCornerShape(
    private val radius: Dp,
    private val exponent: Float = GlassSquircle.EXPONENT,
) : CornerBasedShape(
    topStart = CornerSize(radius),
    topEnd = CornerSize(radius),
    bottomEnd = CornerSize(radius),
    bottomStart = CornerSize(radius),
) {
    private var lastSize: Size = Size.Zero
    private var lastOutline: Outline? = null

    override fun createOutline(
        size: Size,
        topStart: Float,
        topEnd: Float,
        bottomEnd: Float,
        bottomStart: Float,
        layoutDirection: LayoutDirection,
    ): Outline {
        val cached = lastOutline
        if (cached != null && lastSize == size) return cached
        val outline = Outline.Generic(
            GlassSquircle.path(
                rect = Rect(Offset.Zero, size),
                radiusPx = minOf(topStart, topEnd, bottomEnd, bottomStart),
                exponent = exponent,
            ),
        )
        lastSize = size
        lastOutline = outline
        return outline
    }

    override fun copy(
        topStart: CornerSize,
        topEnd: CornerSize,
        bottomEnd: CornerSize,
        bottomStart: CornerSize,
    ): CornerBasedShape = this

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SquircleCornerShape) return false
        return radius == other.radius && exponent == other.exponent
    }

    override fun hashCode(): Int = 17 * radius.hashCode() + exponent.hashCode()
}