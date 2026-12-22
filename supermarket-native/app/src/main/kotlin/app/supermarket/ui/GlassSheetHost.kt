package app.supermarket.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * 弹层外壳（W24）：**不再用 `ModalBottomSheet`**。
 *
 * ## 为什么必须自己写这一层
 *
 * haze 的采样有一条硬约束：**玻璃与 `hazeSource` 必须在同一个窗口，且是兄弟节点**
 * （见 `HazeGlass.kt` 的约束 1）。`ModalBottomSheet` 跑在独立 Dialog 窗口里，
 * 它连主窗口的极光底都看不见 —— W22 之前弹层只能 `haze = false` 退回自绘斜面，
 * 也就是「卡片是液态玻璃、弹层还是一块奶白板」的割裂感。
 *
 * 换成同窗口的覆盖层之后，弹层里的 `GlassSurface(haze = true)` 采到的就是页面
 * 那张极光底，和卡片同一套折射语言。
 *
 * ## 自己承担的手势/系统行为
 *
 * `ModalBottomSheet` 白送的三件事这里要自己给：
 * 1. 遮罩点击关闭（[detectTapGestures]，不消费给下层）；
 * 2. 返回键关闭（[BackHandler]）；
 * 3. 进出场动画（下往上滑 + 遮罩渐显，退出时先播完再回调 `onDismiss`）。
 * 外加 §46 补上的第 4 件：**按住顶部横杠往下拖能关掉**（见 [LocalSheetDragHandle]）。
 *
 * 动画用 `offset {}`（布局期位移）而不是 `graphicsLayer { translationY }`：
 * haze 按窗口坐标采样，祖先带 layer 变换会让采样错位（约束 2）。
 */
@Composable
fun GlassSheetHost(
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    scrim: Color = Color(0x240B1220),
    content: @Composable BoxScope.(dismiss: () -> Unit) -> Unit,
) {
    val progress = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    var closing by remember { mutableStateOf(false) }
    // 下拉跟手位移（px）：只在「按住横杠往下拖」时非 0
    var dragPx by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(Unit) {
        progress.animateTo(1f, tween(EnterMs, easing = FastOutSlowInEasing))
    }

    val close: () -> Unit = {
        if (!closing) {
            closing = true
            scope.launch {
                progress.animateTo(0f, tween(ExitMs, easing = FastOutSlowInEasing))
                onDismiss()
            }
        }
    }

    BackHandler(onBack = close)

    // 起始位移取整屏高：卡片从屏幕下沿外面滑进来，不依赖自身测量高度。
    val screenHeightPx = with(LocalDensity.current) {
        LocalConfiguration.current.screenHeightDp.dp.toPx()
    }
    val dismissPx = with(LocalDensity.current) { DismissDragDp.dp.toPx() }

    // §46：按住横杠往下拖。跟手阶段直接改 state（每帧只挪布局、不重启动画），
    // 松手后再决定「回弹」还是「顺着惯性滑出去关掉」—— 松手阈值取
    // 「48dp 或屏高 8%」里大的那个，手指短、滑得浅也不会误关。
    val dragHandle = Modifier.pointerInput(screenHeightPx, dismissPx) {
        fun settle(closeIt: Boolean) {
            val target = if (closeIt) screenHeightPx else 0f
            if (closeIt) closing = true
            scope.launch {
                animate(dragPx, target, animationSpec = tween(if (closeIt) ExitMs else 160)) { v, _ ->
                    dragPx = v
                }
                if (closeIt) onDismiss() else dragPx = 0f
            }
        }
        detectVerticalDragGestures(
            onVerticalDrag = { change, dy ->
                change.consume()
                dragPx = (dragPx + dy).coerceIn(0f, screenHeightPx)
            },
            onDragEnd = { settle(dragPx > maxOf(dismissPx, screenHeightPx * 0.08f)) },
            onDragCancel = { settle(false) },
        )
    }

    Box(modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(Unit) { detectTapGestures { close() } }
                // 遮罩跟着动画一起淡入淡出：只改 alpha，颜色值仍是 Flutter A05 的 14%。
                // 下拉时跟着变淡，手指拖到哪儿、底下的页面就露出来多少。
                .background(
                    scrim.copy(
                        alpha = scrim.alpha * progress.value *
                            (1f - (dragPx / screenHeightPx).coerceIn(0f, 1f))
                    )
                )
        )
        Box(
            Modifier
                .fillMaxSize()
                .offset {
                    IntOffset(
                        0,
                        ((1f - progress.value) * screenHeightPx + dragPx).roundToInt(),
                    )
                },
            contentAlignment = Alignment.BottomCenter,
        ) {
            CompositionLocalProvider(LocalSheetDragHandle provides dragHandle) {
                content(close)
            }
        }
    }
}

/**
 * 弹层「下拉关闭」手势的入口。
 *
 * 外壳负责位移与回弹，横杠（[app.supermarket.ui.SheetHandle]）只需要把这里给出的
 * `Modifier` 挂到自己身上 —— 两个弹层（详情 / 订阅管理）因此都能拖，
 * 不用把 drag 状态一路当参数往下传。
 */
internal val LocalSheetDragHandle = compositionLocalOf<Modifier> { Modifier }

/** 松手判定的下限：拖过这么远才算「要关」。 */
private const val DismissDragDp = 48f

private const val EnterMs = 260
private const val ExitMs = 180
