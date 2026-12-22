package app.supermarket.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldDecorator
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.drop
import kotlin.math.roundToInt
import app.supermarket.glass.GlassPalette
import app.supermarket.glass.GlassRadius
import app.supermarket.glass.GlassFills
import app.supermarket.glass.GlassSurface
import app.supermarket.glass.LocalGlassHaze
import app.supermarket.glass.supportsGlassHaze
import app.supermarket.model.StockConfig
import app.supermarket.store.WatchlistRepository

/**
 * 订阅管理弹层（搜索 + 增删 + 点「完成」落盘）。
 *
 * 对应 Flutter `watchlist_sheet.dart`，但编辑对象是**草稿**：取消 = 零改动，
 * 完成才 `watchlist.save`（订阅流一变，轮询自动按新列表重启）。
 *
 * 玻璃走 [GlassSurface]（28 圆角 + haze 折射 + 轻膜），与详情弹层同一套；
 * 外壳是 [GlassSheetHost]（W24 起不再用 `ModalBottomSheet`：独立窗口采不到 haze 源）。
 */
@Composable
fun WatchlistSheet(
    initial: List<StockConfig>,
    onDismiss: () -> Unit,
    vm: WatchlistSheetViewModel = hiltViewModel(),
) {
    val ui by vm.state.collectAsStateWithLifecycle()

    // 弹层每次打开都重新 seed：ViewModel 是 Activity 作用域，会跨次复用
    LaunchedEffect(Unit) { vm.start(initial) }

    GlassSheetHost(
        onDismiss = onDismiss,
        // 编辑界面背景要退远一点，但每加深一档都记在对比度上（Flutter A05：14%）
        scrim = Color(0x240B1220),
    ) {
        WatchlistSheetCard(
            ui = ui,
            onQueryChange = vm::onQueryChange,
            onAdd = vm::add,
            onAddByCode = vm::addByCode,
            onRemove = vm::remove,
            onCommit = { vm.commit(onSaved = onDismiss) },
            onMove = vm::move,
        )
    }
}

/**
 * 弹层玻璃卡（独立出来：渲染基线测试可以脱离 Hilt/ModalBottomSheet 直接画它）。
 *
 * 高度贴合内容：外层 `heightIn(max = 屏高 × 0.82)`，列表用 `weight(1f, fill = false)`
 * —— 只订了 3 只时不能被撑满整屏（Flutter `shrinkWrap` 的等价物）。
 */
@Composable
internal fun WatchlistSheetCard(
    ui: WatchlistUiState,
    onQueryChange: (String) -> Unit,
    onAdd: (StockConfig) -> Unit,
    onAddByCode: () -> Unit,
    onRemove: (StockConfig) -> Unit,
    onCommit: () -> Unit,
    onMove: (Int, Int) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier,
) {
    val maxHeight = (LocalConfiguration.current.screenHeightDp * 0.82f).dp
    val focus = remember { FocusRequester() }
    val query = ui.query.trim()

    // 同详情弹层：真机走 haze（轻膜 + 折射），基线/Robolectric 走 93% 厚膜。
    val haze = LocalGlassHaze.current != null && supportsGlassHaze
    // W26e：Scaffold 不再代劳系统栏 inset，弹层底部自己让出导航条。
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    // 拖动排序状态：手势闭包读最新草稿/回调，组合期的旧值不能进闭包。
    val latestDraft by rememberUpdatedState(ui.draft)
    val latestOnMove = rememberUpdatedState(onMove)
    val reorder = remember { WatchlistReorderState { from, to -> latestOnMove.value(from, to) } }
    val scrollState = rememberScrollState()
    // 列表可视区（root 坐标）：拖到上下边缘时判断要不要自动滚动
    var viewport by remember { mutableStateOf(Rect.Zero) }
    val density = LocalDensity.current

    // 拖到可视区上下边缘时自动滚动：最多 30 只，只靠一屏拖不到远处。
    // 被拖行留在手指底下（滚动多少补回多少），让位判断在 onAutoScroll 里继续走。
    LaunchedEffect(reorder.draggingKey) {
        if (reorder.draggingKey == null) return@LaunchedEffect
        val edgePx = with(density) { 56.dp.toPx() }
        val maxStepPx = with(density) { 9.dp.toPx() }
        while (true) {
            withFrameNanos { }
            val key = reorder.draggingKey ?: break
            val slotTop = reorder.slotTop(key) ?: continue
            val stride = reorder.rowStridePx
            if (stride <= 0f || viewport.height <= 0f) continue
            val visualCenter =
                viewport.top + slotTop - scrollState.value + stride / 2f + reorder.dragOffset
            val topEdge = viewport.top + edgePx
            val bottomEdge = viewport.bottom - edgePx
            val dir = when {
                visualCenter < topEdge && scrollState.value > 0 -> -1
                visualCenter > bottomEdge && scrollState.canScrollForward -> 1
                else -> 0
            }
            if (dir == 0) continue
            val over = if (dir < 0) topEdge - visualCenter else visualCenter - bottomEdge
            val step = (over / edgePx).coerceIn(0.25f, 1f) * maxStepPx * dir
            val before = scrollState.value
            scrollState.scrollBy(step)
            val scrolled = (scrollState.value - before).toFloat()
            if (scrolled != 0f) reorder.onAutoScroll(scrolled)
        }
    }

    GlassSurface(
        radius = GlassRadius.Watchlist,
        fill = GlassFills.sheet(haze = haze),
        // 同详情弹层：贴屏幕下沿，投影只会多一圈脏边。
        shadow = 0.dp,
        // 同 QuoteDetailSheet：W24 起弹层与极光底同窗口，haze 真的能采到源。
        haze = haze,
        // W26：弹层是「出现」的面板，开一次扫光；延迟 40ms 让外壳先滑上来。
        sweepOnAppear = true,
        sweepDelayMs = 40,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp)
            .padding(bottom = 10.dp)
            .imePadding()
            .heightIn(max = maxHeight),
    ) {
        Column(Modifier.fillMaxWidth()) {
            SheetHandle(Modifier.padding(top = 8.dp))
            TitleRow(ui, onCommit)
            SearchField(
                query = ui.query,
                onQueryChange = onQueryChange,
                focus = focus,
            )
            ui.hint?.let { HintRow(it) }
            Box(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .fillMaxWidth()
                    .onGloballyPositioned { viewport = it.boundsInRoot() },
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(scrollState)
                        .padding(start = 16.dp, end = 16.dp, bottom = 14.dp + navBottom),
                ) {
                    if (query.isNotEmpty()) {
                        SectionLabel("搜索结果")
                        if (ui.results.isEmpty() && !ui.canAddByCode) {
                            EmptyRow(ui.emptyHint)
                        }
                        ui.results.forEach { stock ->
                            ResultRow(
                                stock = stock,
                                disabled = ui.full || ui.draft.any { it.key == stock.key },
                                onClick = {
                                    onAdd(stock)
                                    focus.requestFocus()
                                },
                            )
                        }
                        if (ui.canAddByCode) {
                            AddByCodeRow(
                                query = query,
                                disabled = ui.full,
                                onClick = {
                                    onAddByCode()
                                    focus.requestFocus()
                                },
                            )
                        }
                        Spacer(Modifier.size(10.dp))
                    }

                    // 数量已在标题旁的配额胶囊里，这里不再重复「3/30」
                    SectionLabel("当前订阅")
                    ui.draft.forEachIndexed { index, stock ->
                        // key(stock.key)：换位时把「行节点 + 进行中的拖拽手势」一起随票移动。
                        // 没有 key 的话重组按位置复用节点，pointerInput(stock.key) 会重启、
                        // 把正在拖的手势掐断——只能换一次位就掉手。
                        key(stock.key) {
                            CurrentRow(
                                stock = stock,
                                index = index,
                                lastIndex = ui.draft.lastIndex,
                                isDragging = reorder.draggingKey == stock.key,
                                reorder = reorder,
                                latestDraft = { latestDraft },
                                onRemove = { onRemove(stock) },
                                onMove = onMove,
                            )
                        }
                    }
                    Text(
                        text = when {
                            ui.full -> "已达免费档上限，删除一只后才能添加新的。"
                            ui.draft.size > 1 ->
                                "拖动行首手柄可调整顺序；改动在点「完成」后生效，并自动重新订阅。"
                            else -> "改动会在点「完成」后生效，并自动重新订阅。"
                        },
                        color = GlassPalette.inkSoft,
                        fontSize = 10.5.sp,
                        lineHeight = 15.75.sp,
                        modifier = Modifier.padding(start = 2.dp, top = 6.dp, end = 2.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun TitleRow(ui: WatchlistUiState, onCommit: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 18.dp, end = 12.dp, top = 6.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "订阅管理",
            color = GlassPalette.ink,
            fontSize = 17.sp,
            fontWeight = FontWeight.W700,
            letterSpacing = (-0.3).sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            // 标题吃满剩余宽度：大字号下省略号收尾，「完成」按钮永远钉在右侧
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        QuotaPill(count = ui.draft.size, quota = ui.quota)
        Spacer(Modifier.width(4.dp))
        // M3 TextButton 默认 40dp 高，够不着 48dp 命中区；视觉无变化（透明底、文字居中）
        TextButton(onClick = onCommit, enabled = !ui.submitting, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(
                text = "完成",
                color = GlassPalette.action,
                fontSize = 14.sp,
                fontWeight = FontWeight.W700,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun QuotaPill(count: Int, quota: Int) {
    val full = count >= quota
    Text(
        text = "$count / $quota",
        color = if (full) Color(0xFF8A5A00) else GlassPalette.inkSoft,
        fontSize = 11.sp,
        fontWeight = FontWeight.W700,
        letterSpacing = 0.2.sp,
        modifier = Modifier
            .background(
                if (full) Color(0x1FFF9F0A) else Color(0x14101828),
                RoundedCornerShape(7.dp),
            )
            .padding(horizontal = 7.dp, vertical = 2.dp),
    )
}

@Composable
private fun SearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    focus: FocusRequester,
) {
    val shape = RoundedCornerShape(14.dp)
    // 新版 BasicTextField 用 TextFieldState 当唯一真值源（旧 `value/onValueChange` 重载已弃用）。
    // 两条回流：① 打字 → snapshotFlow → onQueryChange（debounce 在 ViewModel 里做）；
    // ② 外部改写 query（清空按钮、提交后重置）→ 写回状态。两边都在写前判等，不会互相打架。
    val state = rememberTextFieldState(query)
    val latestQuery by rememberUpdatedState(query)
    LaunchedEffect(state) {
        snapshotFlow { state.text.toString() }
            .drop(1) // 丢掉订阅时的当前值，只认后续输入
            .collect { if (it != latestQuery) onQueryChange(it) }
    }
    LaunchedEffect(query) {
        if (state.text.toString() != query) state.setTextAndPlaceCursorAtEnd(query)
    }

    BasicTextField(
        state = state,
        lineLimits = TextFieldLineLimits.SingleLine,
        textStyle = TextStyle(fontSize = 14.sp, color = GlassPalette.ink),
        cursorBrush = SolidColor(GlassPalette.ink),
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 8.dp)
            .focusRequester(focus)
            .semantics { contentDescription = "搜代码或名称" },
        decorator = TextFieldDecorator { inner ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0x66FFFFFF), shape)
                    .border(1.dp, GlassPalette.strokeSoft, shape)
                    // 竖向内距只留 1dp：行高交给里面的 48dp 触控按钮撑起，
                    // 文字自己补 10dp（下面 Box）——净高与原来的 11dp 完全一致，
                    // 但「清空」的命中区从 28 变成 48（W12 触控审计）。
                    .padding(horizontal = 10.dp, vertical = 1.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Filled.Search,
                    contentDescription = null,
                    tint = GlassPalette.inkSoft,
                    modifier = Modifier.size(17.dp),
                )
                Spacer(Modifier.width(6.dp))
                Box(Modifier.weight(1f).padding(vertical = 10.dp)) {
                    if (state.text.isEmpty()) {
                        Text(
                            text = "搜代码或名称，如 600519 / 茅台",
                            color = GlassPalette.inkSoft,
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    inner()
                }
                if (state.text.isNotEmpty()) {
                    IconButton(
                        onClick = { onQueryChange("") },
                        // 视觉仍是 15dp 的 ×：48dp 只是命中区（行高由它撑起，见上面的 1dp）
                        modifier = Modifier.size(48.dp).semantics { contentDescription = "清空" },
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = null,
                            tint = GlassPalette.inkSoft,
                            modifier = Modifier.size(15.dp),
                        )
                    }
                }
            }
        },
    )
}

@Composable
private fun HintRow(text: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 18.dp, end = 18.dp, bottom = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Icon(
            imageVector = Icons.Filled.Info,
            contentDescription = null,
            tint = Color(0xFF8A5A00),
            modifier = Modifier.size(13.dp),
        )
        Text(
            text = text,
            color = Color(0xFF8A5A00),
            fontSize = 11.5.sp,
            lineHeight = 15.5.sp,
        )
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        color = GlassPalette.inkSoft,
        fontSize = 11.sp,
        fontWeight = FontWeight.W700,
        letterSpacing = 0.3.sp,
        modifier = Modifier.padding(start = 2.dp, end = 2.dp, top = 8.dp, bottom = 6.dp),
    )
}

@Composable
private fun EmptyRow(text: String) {
    Text(
        text = text,
        color = GlassPalette.inkSoft,
        fontSize = 12.sp,
        modifier = Modifier.padding(start = 2.dp, end = 2.dp, top = 8.dp, bottom = 8.dp),
    )
}

/** 一行「可点/可删」的玻璃小条：半透明白 + 发丝边（与 Flutter `_RowShell` 同值）。 */
@Composable
private fun RowShell(
    modifier: Modifier = Modifier,
    dragged: Boolean = false,
    content: @Composable RowScope.() -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(bottom = 6.dp)
            // 44dp 是最小可点高度：行里放 44 的删除按钮，触控区不再靠「精确点击」
            .heightIn(min = 44.dp)
            // 拖动中：抬亮底色 + 主色描边 + 投影，和静止行区分开（不改尺寸，避免让位时抖）
            .then(if (dragged) Modifier.shadow(8.dp, shape, clip = false) else Modifier)
            .background(if (dragged) Color(0x99FFFFFF) else Color(0x4DFFFFFF), shape)
            .border(
                1.dp,
                if (dragged) GlassPalette.action.copy(alpha = 0.55f) else GlassPalette.strokeSoft,
                shape,
            )
            // 竖向 7dp（原 9dp）：删除按钮从 44 涨到 48 后靠它把行高钉回 62，
            // 视觉一像素没动，命中区却达标（W12 触控审计）。
            .padding(start = 12.dp, end = 8.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

@Composable
private fun StockLabel(stock: StockConfig, modifier: Modifier = Modifier) {
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = stock.name,
            color = GlassPalette.ink,
            fontSize = 14.sp,
            fontWeight = FontWeight.W600,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = stock.code,
            color = GlassPalette.inkSoft,
            fontSize = 11.sp,
            letterSpacing = 0.6.sp,
            style = TextStyle(fontFeatureSettings = "tnum"),
        )
    }
}

@Composable
private fun ResultRow(stock: StockConfig, disabled: Boolean, onClick: () -> Unit) {
    RowShell(
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .clickable(enabled = !disabled, onClick = onClick)
            .alpha(if (disabled) 0.45f else 1f)
            .semantics {
                contentDescription = "${if (disabled) "已订阅" else "添加"} " +
                    "${stock.name} ${stock.code} ${stock.region}"
            },
    ) {
        StockLabel(stock, Modifier.weight(1f))
        Spacer(Modifier.width(8.dp))
        MarketTag(stock.region)
        Spacer(Modifier.width(6.dp))
        Icon(
            imageVector = if (disabled) Icons.Filled.Check else Icons.Filled.Add,
            contentDescription = null,
            tint = if (disabled) GlassPalette.inkSoft else GlassPalette.action,
            modifier = Modifier.size(19.dp),
        )
    }
}

@Composable
private fun AddByCodeRow(query: String, disabled: Boolean, onClick: () -> Unit) {
    RowShell(
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .clickable(enabled = !disabled, onClick = onClick)
            .alpha(if (disabled) 0.45f else 1f),
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = "按代码添加",
                color = GlassPalette.ink,
                fontSize = 14.sp,
                fontWeight = FontWeight.W600,
            )
            Text(
                text = query,
                color = GlassPalette.inkSoft,
                fontSize = 11.sp,
                letterSpacing = 0.6.sp,
                style = TextStyle(fontFeatureSettings = "tnum"),
            )
        }
        MarketTag(
            region = WatchlistRepository.regionForCode(query) ?: "?",
        )
        Spacer(Modifier.width(6.dp))
        Icon(
            imageVector = Icons.Filled.Add,
            contentDescription = null,
            tint = GlassPalette.action,
            modifier = Modifier.size(19.dp),
        )
    }
}

@Composable
private fun CurrentRow(
    stock: StockConfig,
    index: Int,
    lastIndex: Int,
    isDragging: Boolean,
    reorder: WatchlistReorderState,
    latestDraft: () -> List<StockConfig>,
    onRemove: () -> Unit,
    onMove: (Int, Int) -> Unit,
) {
    RowShell(
        modifier = Modifier
            .zIndex(if (isDragging) 1f else 0f)
            // 槽位测量必须在 offset 之前（量的是槽位，不是被拖位移后的位置）
            .onGloballyPositioned { coords ->
                reorder.recordSlot(
                    key = stock.key,
                    topPx = coords.positionInParent().y,
                    heightPx = coords.size.height.toFloat(),
                )
            }
            .then(
                if (isDragging) {
                    Modifier.offset { IntOffset(0, reorder.dragOffset.roundToInt()) }
                } else {
                    Modifier
                },
            ),
        dragged = isDragging,
    ) {
        ReorderHandle(
            name = stock.name,
            canMoveUp = index > 0,
            canMoveDown = index < lastIndex,
            onMoveUp = { onMove(index, index - 1) },
            onMoveDown = { onMove(index, index + 1) },
            modifier = Modifier.reorderDragHandle(stock.key, reorder, latestDraft),
        )
        Spacer(Modifier.width(4.dp))
        StockLabel(stock, Modifier.weight(1f))
        Spacer(Modifier.width(8.dp))
        MarketTag(stock.region)
        IconButton(
            onClick = onRemove,
            modifier = Modifier
                .size(48.dp)
                .semantics { contentDescription = "删除 ${stock.name}" },
        ) {
            Icon(
                imageVector = Icons.Filled.Clear,
                contentDescription = null,
                tint = Color(0xFFB4453B),
                modifier = Modifier.size(19.dp),
            )
        }
    }
}



