package app.supermarket.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.supermarket.glass.GlassPalette
import app.supermarket.glass.GlassRadius
import app.supermarket.common.MarketSession
import app.supermarket.common.SystemBeijingClock
import app.supermarket.glass.GlassFills
import app.supermarket.glass.GlassSurface
import app.supermarket.glass.LocalGlassHaze
import app.supermarket.glass.supportsGlassHaze
import app.supermarket.model.ChartMode
import app.supermarket.model.IntradayPoint
import app.supermarket.model.Kline
import app.supermarket.model.Quote
import app.supermarket.model.StockConfig
import app.supermarket.store.KlineLoader
import app.supermarket.store.KlineResult

/**
 * 行情详情弹层（对应 Flutter `quote_detail_sheet.dart` 的职责）。
 *
 * ## 产品纪律（Flutter 踩过的坑，必须守住）
 *
 * - **弹层开着时继续跳**：报价由调用方持续传入，本组件只订阅走势数据
 * - **图表按模式懒加载**：切 tab 才发请求
 * - **别让每 3s 的报价重建图表**：走势数据只跟 `mode`/`stock` 走，
 *   不跟 `quote` 走（否则一条「只有成交额变了」的报文会让日 K 每 3 秒重建）
 * - 底色膜：haze 路径 0.52 → 0.40（W24 搬进主窗口后背后是真模糊）
 */
@Composable
fun QuoteDetailSheet(
    stock: StockConfig,
    quote: Quote,
    loader: KlineLoader,
    onDismiss: () -> Unit,
) {
    GlassSheetHost(onDismiss = onDismiss) {
        DetailSheetContent(stock = stock, quote = quote, loader = loader)
    }
}

/**
 * 详情弹层的**纯内容**：一张 30 圆角玻璃卡 + 卡内滚动列。
 *
 * 为什么要跟 [QuoteDetailSheet] 拆开：弹层外壳（遮罩/手势/动画）在
 * [GlassSheetHost] 那一层，`activity.window.decorView` 抓不到 Dialog 窗口——
 * 弹层的多字号矩阵、几何断言一条都做不了（W12 卡在这里）。拆出内容层之后，
 * 测试挂 12dp 边距直接渲染这张卡，跟真机上「弹层里那张卡」是同一棵组合树。
 *
 * 职责边界：**只管画，不管弹层生命周期**（开/关、手势在
 * [QuoteDetailSheet] 那一层）。所以这里没有 `onDismiss`，也就不能误写成
 * 「点内容关弹层」。
 */
@Composable
fun DetailSheetContent(
    stock: StockConfig,
    quote: Quote,
    loader: KlineLoader,
    modifier: Modifier = Modifier,
) {
    // 美股默认日 K（美东跨日，分时图对国内用户没意义）；A/港默认分时
    var mode by remember(stock.key) { mutableStateOf(defaultChartMode(stock.region)) }
    val scroll = rememberScrollState()

    // 真机（API≥31）且页面根提供了 haze 源 → 走折射 + 轻膜；否则（Robolectric 基线、
    // 老系统）退回 93% 厚膜的自绘斜面。基线因此仍展示「测试真正跑的那条路」。
    val haze = LocalGlassHaze.current != null && supportsGlassHaze

    GlassSurface(
        radius = GlassRadius.Sheet,
        fill = GlassFills.sheet(haze = haze),
        // 弹层贴着屏幕下沿、又盖在半透明遮罩上，投影只会多一圈脏边：W22 起一律 0。
        shadow = 0.dp,
        // W24：弹层搬进主窗口（[GlassSheetHost]），与极光底同窗口、是兄弟节点，
        // 所以这里能真的走 haze —— 背后是被 1.25dp 模糊 + 边缘折射带掰弯的极光底。
        haze = haze,
        // W26：弹层是「出现」的面板，开一次扫光；延迟 40ms 让外壳先滑上来。
        sweepOnAppear = true,
        sweepDelayMs = 40,
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
    ) {
        // 与 Flutter `_DetailScrollBody` 同构：Padding 在滚动视图**外面**，
        // 磨砂带与内容同宽（不是通栏），滚出卡片左右各 20dp 的留白。
        // W26e：底边再加导航条 inset —— Scaffold 不再代劳系统栏，弹层自己算。
        val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        Box(
            Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 18.dp + navBottom)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(scroll),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                SheetHandle()
                Title(stock, quote)
                PriceHeader(quote)

                // ⚠️ 走势数据只跟 mode/stock 走，**不跟 quote 走**（见类注释）
                val chart by produceState(
                    initialValue = ChartData(),
                    key1 = stock.key,
                    key2 = mode,
                ) {
                    // W20：整个加载块兜底。走势是装饰性数据，任何异常都不许打断组合
                    // —— 之前真机点卡片直接闪退，就是异常从这里冒到了 compose。
                    value = runCatching {
                        when (mode) {
                            ChartMode.DAILY -> {
                                val r = loader.loadDaily(stock)
                                ChartData(bars = r.data, error = (r as? KlineResult.Failed)?.reason)
                            }
                            ChartMode.INTRADAY -> {
                                val r = loader.loadIntraday(stock)
                                ChartData(points = r.data, error = (r as? KlineResult.Failed)?.reason)
                            }
                        }
                    }.getOrElse {
                        ChartData(error = "走势加载失败（${it::class.simpleName}）")
                    }
                }

                ModeTabs(mode) { mode = it }

                val empty = isChartEmpty(mode, chart.bars, chart.points)
                // W26：竞价时段（09:15–09:30）走势接口常常还没出第一根，报错文案会在
                // 开盘前刷一屏「走势加载失败」—— 那是没成交，不是故障，按「加载中」处理。
                val auction = MarketSession.ofRegions(SystemBeijingClock, listOf(stock.region)).isCallAuction
                val chartError = if (auction) null else chart.error
                if (shouldHideChartSection(stock.region, loading = chart.loading, empty = empty, error = chartError)) {
                    ChartPlaceholder(
                        text = when {
                            chartError != null -> QuoteDetailTexts.CHART_ERROR
                            chart.loading || auction -> QuoteDetailTexts.CHART_LOADING
                            else -> QuoteDetailTexts.CHART_EMPTY
                        },
                    )
                } else {
                    KlineChart(
                        bars = chart.bars,
                        points = chart.points,
                        mode = mode,
                        previousClose = quote.previousClose,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(182.dp),
                    )
                }

                Metrics(quote, stock.region)
            }

            // 顶部磨砂带：随滚动量浮出，与边缘光学同一套语言（只有渐变 + 发丝线）
            DetailHeaderScrim(scroll)
        }
    }
}

private data class ChartData(
    val bars: List<Kline> = emptyList(),
    val points: List<IntradayPoint> = emptyList(),
    val loading: Boolean = true,
    val error: String? = null,
)

/** 磨砂带从 0 浮到完全显现所需的滚动距离（Flutter `_kScrimFadeRange`，28dp）。 */
private val ScrimFadeRange = 28.dp

/**
 * 顶部磨砂带：随滚动量线性浮出，底边一根发丝高光把「栏」立住。
 *
 * 与 [app.supermarket.glass.GlassRim] 同一套语言：靠**边缘**而不是靠一大片白
 * 说明这里有一块玻璃。刻意**不加第二层模糊/backdrop** —— 弹层已经是半透膜，
 * 再套模糊会在滚动时逐帧重跑（Flutter 列表侧与弹层侧都踩过）。
 *
 * 只有一层确定性渐变 + 0.8dp 发丝线：纯几何绘制、无 saveLayer、逐像素可复现。
 */
@Composable
private fun DetailHeaderScrim(scroll: ScrollState, modifier: Modifier = Modifier) {
    val fadePx = with(LocalDensity.current) { ScrimFadeRange.toPx() }
    val progress = (scroll.value / fadePx).coerceIn(0f, 1f)
    if (progress <= 0f) return
    val scrim = GlassPalette.background
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(30.dp)
            .background(
                Brush.verticalGradient(
                    0f to scrim.copy(alpha = 0.88f * progress),
                    0.55f to scrim.copy(alpha = 0.52f * progress),
                    1f to Color.Transparent,
                )
            )
            .drawBehind {
                val y = size.height - 0.4.dp.toPx()
                drawLine(
                    color = scrim.copy(alpha = 0.92f * progress),
                    start = Offset(0f, y),
                    end = Offset(size.width, y),
                    strokeWidth = 0.8.dp.toPx(),
                )
            }
    )
}

@Composable
private fun Title(stock: StockConfig, quote: Quote) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            stock.name,
            color = GlassPalette.ink,
            fontSize = 18.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        MarketTag(stock.region)
        if (quote.tradingStatus.isAbnormal) {
            StatusTag(quote.tradingStatus)
        }
    }
}

@Composable
private fun PriceHeader(quote: Quote) {
    Row(
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        ShrinkToFitText(
            text = if (quote.hasData) formatPrice(quote.price) else "--",
            color = quote.accentColor(),
            style = TextStyle(
                fontSize = 34.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = (-0.5).sp,
            ),
            modifier = Modifier.weight(1f, fill = false),
        )
        if (quote.hasData) {
            Text(
                text = "${formatSigned(quote.change)}  " +
                    formatSigned(quote.changePercent, suffix = "%"),
                color = quote.accentColor(),
                fontSize = 15.sp,
                fontWeight = FontWeight.W500,
            )
        }
    }
}

@Composable
private fun ModeTabs(mode: ChartMode, onSelect: (ChartMode) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        ChartMode.entries.forEach { m ->
            val selected = m == mode
            Text(
                text = m.label,
                color = if (selected) GlassPalette.ink else GlassPalette.inkSoft,
                fontSize = 13.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                modifier = Modifier
                    .background(
                        if (selected) Color(0x1F0F172A) else Color.Transparent,
                        RoundedCornerShape(8.dp),
                    )
                    .clickable { onSelect(m) }
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
    }
}

@Composable
private fun ChartPlaceholder(text: String) {
    Text(
        text = text,
        color = GlassPalette.inkSoft,
        fontSize = 12.sp,
        modifier = Modifier
            .fillMaxWidth()
            .height(182.dp)
            .padding(24.dp),
    )
}

/** 八宫格指标（两列）。 */
@Composable
private fun Metrics(quote: Quote, region: String) {
    val now = System.currentTimeMillis()
    val cells = remember(quote, region) { metricCells(quote, region, now) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        cells.chunked(2).forEach { row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                row.forEach { cell ->
                    MetricCellView(cell, Modifier.weight(1f))
                }
                // 奇数个时补占位，保持两列对齐
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun MetricCellView(cell: MetricCell, modifier: Modifier = Modifier) {
    Column(modifier = modifier) {
        Text(cell.label, color = GlassPalette.inkSoft, fontSize = 11.sp)
        Text(cell.value, color = GlassPalette.ink, fontSize = 15.sp, fontWeight = FontWeight.W500)
        cell.note?.let {
            Text(it, color = GlassPalette.inkSoft, fontSize = 10.sp)
        }
    }
}
