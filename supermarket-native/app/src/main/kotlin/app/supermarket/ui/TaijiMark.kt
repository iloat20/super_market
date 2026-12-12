package app.supermarket.ui

import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.supermarket.common.BeijingClock
import app.supermarket.common.MarketSession
import app.supermarket.glass.GlassPalette

/**
 * 圆形太极徽标（页头身份图标，同时是订阅管理入口）。
 *
 * 从 Flutter `widgets/taiji_mark.dart` 平移，**语义一条不改**：
 *
 * - 订阅市场并集里**任意市场**在交易（含集合竞价）时，每来一条行情转一格；
 *   全部休市、或行情还没到，就完全静止。
 * - 为什么绑「报价到达」而不是「按时段一直转」：连续旋转会让屏幕 5.5 小时没有
 *   静止帧（LTPO 下不去、每帧重跑阴影模糊），更要紧的是撒谎——午休、停牌、
 *   数据源全挂的时候它照样在转。转不转要跟**数据**绑，不跟钟点绑。
 *
 * @param ticks 行情到达计数（每 +1 走一格）。0 = 从未有数据，静止。
 * @param regions 参与时段判定的市场集合（订阅列表的 region 并集）
 * @param clock 可注入时钟：测试钉死时刻，否则同一份代码在不同钟点渲染出不同状态
 * @param size 徽标直径（太极本体占满整个圆，无外圈）
 */
@Composable
fun TaijiMark(
    ticks: Int,
    regions: List<String>,
    clock: BeijingClock,
    modifier: Modifier = Modifier,
    size: Dp = 36.dp,
) {
    val angle = remember { Animatable(0f) }
    val reduceMotion = rememberReduceMotion()

    // 依赖 ticks：每来一条行情重启一次动画。上一格没走完又来新 tick 时，
    // 从**当前角度**继续（不是跳回起点）——手动重连/切源会连着来两次。
    LaunchedEffect(ticks, regions, reduceMotion) {
        if (ticks <= 0 || reduceMotion) return@LaunchedEffect
        if (!MarketSession.ofRegions(clock, regions).isLive) return@LaunchedEffect
        val from = angle.value
        angle.animateTo(
            targetValue = from + TURNS_PER_TICK * 360f,
            animationSpec = tween(durationMillis = STEP_MILLIS, easing = FastOutSlowInEasing),
        )
    }

    Canvas(
        modifier = modifier
            .size(size)
            // 阴影画在图层外沿（Flutter 是 boxShadow blur 12 / offset y4；
            // Compose 的 shadow 只吃 elevation，12px 模糊用 6dp 近似）
            .shadow(
                elevation = 4.dp,
                shape = CircleShape,
                clip = false,
                ambientColor = GlassPalette.shadow,
                spotColor = GlassPalette.shadow,
            )
            .graphicsLayer { rotationZ = angle.value },
    ) {
        drawTaiji()
    }
}

/** 太极本体：白底整圆 + 深色鱼形 + 两枚异色鱼眼 + 一圈发丝描边。 */
private fun DrawScope.drawTaiji() {
    val r = size.minDimension / 2f
    val c = Offset(size.width / 2f, size.height / 2f)
    val dark = Color(0xFF20242E)

    drawCircle(Color.White, r, c)

    // 深色鱼 = 左半大圆 + 下侧小半圆（凸左）+ 上侧小半圆（凸右），三段首尾相接成 S
    val fish = Path().apply {
        moveTo(c.x, c.y - r)
        arcTo(Rect(c.x - r, c.y - r, c.x + r, c.y + r), -90f, -180f, false)
        arcTo(Rect(c.x - r / 2f, c.y, c.x + r / 2f, c.y + r), 90f, 180f, false)
        arcTo(Rect(c.x - r / 2f, c.y - r, c.x + r / 2f, c.y), 90f, -180f, false)
        close()
    }
    drawPath(fish, dark)

    // 鱼眼：白鱼头（下）点黑眼，黑鱼头（上）点白眼
    drawCircle(dark, r / 5f, Offset(c.x, c.y + r / 2f))
    drawCircle(Color.White, r / 5f, Offset(c.x, c.y - r / 2f))

    // 发丝边贴在**内缘**：浅底上白鱼靠这条线立住，画在 r 上会被抗锯齿吃掉一半
    val hairline = 1.dp.toPx()
    drawCircle(
        color = Color(0x2E213A5C),
        radius = r - hairline / 2f,
        center = c,
        style = Stroke(width = hairline),
    )
}

/**
 * 系统「减少动态效果」是否打开。
 *
 * 读 `ANIMATOR_DURATION_SCALE == 0`（与 Flutter `MediaQuery.disableAnimations`
 * 同一判据）。开关中途被切也不会崩——只是下一次 tick 不再走动画。
 */
@Composable
private fun rememberReduceMotion(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            ) == 0f
        }.getOrDefault(false)
    }
}

/** 每格转多少圈：24 格一圈（3s 一格 → 72s 转完一圈）。 */
private const val TURNS_PER_TICK = 1f / 24f

/** 单格动画时长：比轮询间隔（3s）短一个数量级，长了显得拖沓，短于 150ms 是硬跳。 */
private const val STEP_MILLIS = 300
