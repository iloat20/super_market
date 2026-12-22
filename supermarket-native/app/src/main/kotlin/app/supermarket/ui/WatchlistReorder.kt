package app.supermarket.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.supermarket.glass.GlassPalette
import app.supermarket.model.StockConfig

/**
 * 订阅管理「当前订阅」的拖动排序。
 *
 * 这一层只负责**手势 → 下标**：按住行首手柄拖动时，被拖行跟手位移；跨过相邻行
 * 中线就回调 [onMove]（让 ViewModel 走 [WatchlistSheetLogic.move] 改草稿）。
 * 规则仍然只在 ViewModel / Logic 里，这里不直接改列表——草稿口径不变：
 * 点「完成」才落盘。
 *
 * 行高统一（RowShell 单行 + 48dp 按钮），所以「让位」按槽位步长算：
 * 位移超过半行就换位，并把位移减去一个步长保持视觉连续。
 */
@Stable
internal class WatchlistReorderState(
    private val onMove: (from: Int, to: Int) -> Unit,
) {
    /** 正在拖的行（身份键 `code@region`）；null = 没在拖 */
    var draggingKey: String? by mutableStateOf(null)
        private set

    /** 被拖行相对**当前槽位**的竖直位移（px，向下为正） */
    var dragOffset: Float by mutableFloatStateOf(0f)
        private set

    /** 每行槽位顶边（滚动内容坐标，px）。拖动位移只改 placement，不改槽位 */
    private val slotTops = mutableMapOf<String, Float>()
    private var stridePx = 0f

    /**
     * 拖动期间的**本地顺序**（身份键列表）。
     *
     * 不能每次事件都去读组合期的 `ui.draft`：Compose 的重组按帧走，一帧里可能
     * 来好几个 move 事件；`onMove` 改了 ViewModel 之后 `ui.draft` 要下一帧才回灌，
     * 拿旧下标继续算会把刚换好的位置又换回去（测试 `draggingAcrossSeveralEvents…`
     * 真踩过）。所以拖动开始时抄一份顺序，每次 `onMove` 同步在本地换位。
     */
    private var order: List<String> = emptyList()

    /** 被拖行的槽位顶边（内容坐标）；还没量到返回 null */
    fun slotTop(key: String): Float? = slotTops[key]

    /** 一行（含底部间距）的步长 px；还没量到为 0 */
    val rowStridePx: Float get() = stridePx

    /**
     * 每行布局后回报自己的槽位。
     *
     * ⚠️ `onGloballyPositioned` 必须挂在 `offset` **之前**：挂在里面量到的是被
     * 拖动位移后的位置，下一帧就会把槽位当成新槽位，越拖越偏。
     */
    fun recordSlot(key: String, topPx: Float, heightPx: Float) {
        slotTops[key] = topPx
        if (heightPx > 0f) stridePx = heightPx
    }

    fun onDragStart(key: String, items: List<StockConfig>) {
        draggingKey = key
        dragOffset = 0f
        order = items.map { it.key }
    }

    /** 手指位移（px，向下为正） */
    fun onDrag(dy: Float) {
        val key = draggingKey ?: return
        dragOffset += dy
        settle(key)
    }

    /**
     * 拖到边缘自动滚动后补偿：滚动 [scrolled] px（正 = 内容上移）。
     * 槽位在屏幕上跟着上移了多少，位移就反向补回多少，被拖行才留在手指底下。
     */
    fun onAutoScroll(scrolled: Float) {
        val key = draggingKey ?: return
        if (scrolled == 0f) return
        dragOffset += scrolled
        settle(key)
    }

    fun onDragEnd() {
        draggingKey = null
        dragOffset = 0f
        order = emptyList()
    }

    private fun settle(key: String) {
        val stride = stridePx
        if (stride <= 0f) return
        var index = order.indexOf(key)
        if (index < 0) return
        val half = stride / 2f
        // 向下让位：越过下一行中线就换；一次事件跨多行时循环处理，下标自己往前跟
        while (index < order.lastIndex && dragOffset > half) {
            onMove(index, index + 1)
            order = order.swapped(index, index + 1)
            dragOffset -= stride
            index++
        }
        // 向上让位
        while (index > 0 && dragOffset < -half) {
            onMove(index, index - 1)
            order = order.swapped(index, index - 1)
            dragOffset += stride
            index--
        }
    }

    private fun List<String>.swapped(a: Int, b: Int): List<String> =
        toMutableList().also { val tmp = it[a]; it[a] = it[b]; it[b] = tmp }
}

/**
 * 行首拖动手柄：48dp 命中区（与删除按钮同一触控口径），中间两道短横。
 *
 * 手柄是唯一的拖动入口（按下即拖，不用长按）：行里剩下的可点区域只有删除 ×，
 * 两种手势不会互抢，也不会和弹层的横向滚动/下拉关闭打架。读屏用户拿不到
 * 拖拽手势，用语义自定义动作「上移 / 下移」兜底。
 */
@Composable
internal fun ReorderHandle(
    name: String,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val actions = buildList {
        if (canMoveUp) add(CustomAccessibilityAction("上移 $name") { onMoveUp(); true })
        if (canMoveDown) add(CustomAccessibilityAction("下移 $name") { onMoveDown(); true })
    }
    Box(
        modifier = modifier
            .size(48.dp)
            .semantics {
                contentDescription = "拖动排序 $name"
                customActions = actions
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(width = 16.dp, height = 14.dp)) {
            val stroke = 1.9.dp.toPx()
            val color = GlassPalette.inkSoft.copy(alpha = 0.72f)
            val ys = floatArrayOf(size.height * 0.3f, size.height * 0.7f)
            for (y in ys) {
                drawLine(
                    color = color,
                    start = Offset(0f, y),
                    end = Offset(size.width, y),
                    strokeWidth = stroke,
                    cap = StrokeCap.Round,
                )
            }
        }
    }
}

/**
 * 手柄的拖拽手势。单独抽出来，方便 [WatchlistSheetCard] 里按行挂到 [ReorderHandle] 上。
 * [latestItems] 用函数读最新草稿（手势闭包不能捕获组合期的旧列表）。
 */
internal fun Modifier.reorderDragHandle(
    key: String,
    reorder: WatchlistReorderState,
    latestItems: () -> List<StockConfig>,
): Modifier = pointerInput(key) {
    detectDragGestures(
        onDragStart = { reorder.onDragStart(key, latestItems()) },
        onDrag = { change, amount ->
            change.consume()
            reorder.onDrag(amount.y)
        },
        onDragEnd = { reorder.onDragEnd() },
        onDragCancel = { reorder.onDragEnd() },
    )
}