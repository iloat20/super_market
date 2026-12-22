package app.supermarket.ui

import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.supermarket.glass.GlassPalette
import app.supermarket.model.ChartMode
import app.supermarket.model.IntradayPoint
import app.supermarket.model.Kline
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 走势图自绘（对应 Flutter `kline_chart.dart`）。**不引图表库。**
 *
 * ## 为什么自绘
 *
 * 与 Flutter 版同一理由：图表库要么样式自由度不够、要么包大得多，
 * 而这里的图只有一套固定的看盘样式。自绘还能把「跳价只换最新一根」这条
 * 性能纪律做死（引库很难控制重绘粒度）。
 *
 * ## 参数红线（产品事实，改前看 `docs/W4-ACCEPTANCE.md`）
 *
 * 图高 `208 = 150 + 8 + 28 + 22`；左侧放价格、右侧放涨跌幅（A 股「左价右幅」），
 * 底部 22 只放时间/日期刻度。
 *
 * ## 与下方两列文字的横向对齐（§45 / §46）
 *
 * W40 的左右刻度槽（`PRICE_AXIS = 46dp / PCT_AXIS = 40dp`）把绘图区压到内容宽的 71%，
 * 下方「今开/最高」八宫格却铺满整宽 —— 两套竖线，图表看着又窄又偏右。
 *
 * §45 先把刻度贴到内容栏两端（左对齐 0、右对齐 width），绘图区到 79%。实测用户还是
 * 「没区别」：两侧各 25dp 的槽仍然吃掉 16% 的宽度。
 *
 * §46 改成**刻度压进图内**：绘图区 = 满宽（与八宫格同一副竖线），刻度照旧左价右幅，
 * 但画在图上，每个数字配一小块圆角底板（[drawAxisLabel]）——
 * 试着刷过整条「刻度道」，代价是把开盘那半小时的曲线也洗白了，不能接受。
 * 绘图区 237 → 331dp（390dp 卡，+39%），图高 208 → 226dp，价区 150 → 168dp。
 *
 * §47：分时横轴固定一整天（09:30–11:30 / 13:00–15:00），盘中数据只画到当前分钟，
 * 不再把 09:30–09:57 拉满整宽（[IntradaySession] / [intradayFractions]）。
 *
 *
 * MA5 琥珀 `#E0A32E`、MA10 蓝紫 `#7C8CE0`（**都不抢红绿**——红绿在本 App 只表示涨跌）；
 * 量柱 `volumeP95` 截顶；平滑曲线用中点二次贝塞尔（防过冲）；数字等宽。
 *
 * ## 坐标轴（W39 / W40）
 *
 * 位置留了不画等于没画：价格在左、涨跌幅在右、时间在底，三处都写数字，
 * 且水平网格线**只出现在这三个刻度上**，不再有「没有任何信息量的等距横线」。
 * 昨收是一条整宽虚线 + 两侧各一个更深的刻度（左给价、右给 0.00%）。
 *
 * 所有线宽一律 `dp.toPx()`。旧代码写 `strokeWidth = 0.7f`（物理像素），
 * 在 3.4x 密度屏上不足 1 个物理像素，抗锯齿后断成几截。**这个文件里不许再出现裸像素线宽。**
 *
 * ## 十字光标（W40）
 *
 * 长按不松手即出现十字线与读数（时间 / 价格 / 涨跌幅），抬手消失。
 * 光标吸附到最近的数据点，不会停在两个点之间编造一个价格。
 */
private const val PRICE_HEIGHT = 168f
private const val GAP = 8f
private const val VOL_HEIGHT = 26f
private const val BOTTOM = 24f

/** 刻度文字与数据之间的最小间隙（左右同一口径）。 */
private const val AXIS_GAP = 5f

/**
 * 走势图总高。**唯一出处**：弹层里的图、加载占位块、渲染基线都引这一个值，
 * 否则「图占 208、占位块占 182」会在数据到达那一下把整页顶一下。
 */
internal val KlineChartHeight: Dp = (PRICE_HEIGHT + GAP + VOL_HEIGHT + BOTTOM).dp

/** 价区顶部内缩：给最高价那行刻度留出半行字高，否则基线压到裁切边上。 */
private const val TOP_INSET = 5f

private val GridColor = Color(0x140F172A)
private val PrevCloseColor = Color(0x590F172A)
private val AxisInk = Color(0x9958616F)
private val PrevCloseInk = Color(0xCC10131A)
private val CursorLine = Color(0x8A0F172A)
private val MaFast = Color(0xFFE0A32E) // MA5 琥珀
private val MaSlow = Color(0xFF7C8CE0) // MA10 蓝紫
private val VolUp = Color(0x33C62828)
private val VolDown = Color(0x330A7341)

private const val AXIS_TEXT_SP = 8.5f

/**
 * 走势图。[mode] 决定画分时还是日 K。
 *
 * **性能**：日 K 用 `remember(bars)` 缓存标量布局（数据不变不重算）；
 * 分时每次重绘（Flutter 实测缓存层反复失效更抖）。
 */
@Composable
fun KlineChart(
    bars: List<Kline>,
    points: List<IntradayPoint>,
    mode: ChartMode,
    modifier: Modifier = Modifier,
    previousClose: Double = 0.0,
    /**
     * 初始光标位置：**只给渲染基线/截图用**。真机上手势会自己接管，
     * 抬手后光标回到 null，不会残留在这条数据上。
     */
    cursorPreview: Int? = null,
) {
    // 量柱满格基准（p95）：每个生命周期算一次，别每帧重算
    val volP95 = remember(mode, bars, points) {
        val vols = if (mode == ChartMode.DAILY) bars.map { it.volume } else points.map { it.volume }
        volumeP95(vols)
    }
    val fractions = remember(points) { intradayFractions(points) }
    // 十字光标落在第几个点上；null = 没按
    var cursor by remember(mode, bars.size, points.size, cursorPreview) { mutableStateOf(cursorPreview) }

    // 左右刻度槽的宽度跟着**当前区间的刻度文本**走（见 [measureAxisInset]）。
    // density 进 key：系统字体放大后 sp 变宽，槽也得跟着宽，否则数字压到价线上。
    val density = LocalDensity.current
    val inset = remember(mode, bars, points, previousClose, density) {
        val (lo, hi) = priceRange(bars, points, previousClose)
        val steps = listOf(hi, (lo + hi) / 2, lo)
        measureAxisInset(
            density = density,
            priceLabels = steps.map { formatPrice(it) } +
                listOfNotNull(previousClose.takeIf { it > 0 }?.let { formatPrice(it) }),
            // 没有昨收时右侧整条副轴不画（见 drawPercentAxis），槽也就不留
            pctLabels = if (previousClose > 0) {
                steps.mapNotNull { percentLabel(previousClose, it) } + "0.00%"
            } else {
                emptyList()
            },
        )
    }

    Canvas(
        modifier = modifier.pointerInput(mode, bars.size, points.size, fractions, inset) {
            fun pick(x: Float): Int? {
                // 满宽绘图区：抓取位置直接按画布全宽折算（刻度压在图内，不占布局）
                val width = size.width
                if (width <= 1f) return null
                val f = (x / width).coerceIn(0f, 1f)
                return if (mode == ChartMode.DAILY) {
                    if (bars.isEmpty()) null else (f * bars.size).toInt().coerceIn(0, bars.size - 1)
                } else {
                    nearestFractionIndex(fractions, f)
                }
            }
            detectDragGesturesAfterLongPress(
                onDragStart = { offset -> cursor = pick(offset.x) },
                onDrag = { change, _ -> cursor = pick(change.position.x) },
                onDragEnd = { cursor = null },
                onDragCancel = { cursor = null },
            )
        },
    ) {
        val plotLeft = 0f
        // 满宽：绘图区 = 内容栏宽度，和下方八宫格共用同一副竖线。
        // 刻度压在图上画（数字带底色晕圈），不占布局宽度。
        val plotRight = max(plotLeft + 1f, size.width)
        val totalH = (PRICE_HEIGHT + GAP + VOL_HEIGHT + BOTTOM).dp.toPx()
        val priceH = PRICE_HEIGHT.dp.toPx()
        val volTop = priceH + GAP.dp.toPx()
        val volH = VOL_HEIGHT.dp.toPx()

        val price = Rect(plotLeft, TOP_INSET.dp.toPx(), plotRight, priceH)
        // ⚠️ Rect 是 (left, top, right, bottom)，不是 (left, top, width, height)。
        // 之前把 volH 当成 bottom 传，底边落到 28dp（比顶边 138dp 还高），
        // 量柱全被画进价区、还把高度的负号带进绘制 —— 真机上就是满屏红绿细条。
        val vol = Rect(plotLeft, volTop, plotRight, volTop + volH)

        // 时间刻度落在这条基线上（底部 BOTTOM 条内）
        val axisBase = vol.bottom + (totalH - vol.bottom) * 0.62f

        // 最外层再裁一次：脏数据（缺字段留下 0）可能把影线画出画布，不许它流到
        // 今开/最高那几行文字上。
        clipRect(0f, 0f, size.width, totalH) {
            when {
                mode == ChartMode.DAILY && bars.isEmpty() -> Unit
                mode != ChartMode.DAILY && points.isEmpty() -> Unit
                mode == ChartMode.DAILY -> drawDaily(bars, price, vol, volP95, previousClose, axisBase, cursor, inset)
                else -> drawIntraday(points, price, vol, volP95, previousClose, axisBase, fractions, cursor, inset)
            }
        }
    }
}

/** 量柱满格基准：p95 截顶，防异常量把柱子全压成一层。 */
fun volumeP95(volumes: List<Double>): Double {
    if (volumes.isEmpty()) return 1.0
    val sorted = volumes.sorted()
    val idx = (sorted.size * 0.95).toInt().coerceIn(0, sorted.size - 1)
    val p = sorted[idx]
    return if (p <= 0) 1.0 else p
}

// ── 分时 ──────────────────────────────────────────────────

private fun DrawScope.drawIntraday(
    points: List<IntradayPoint>,
    price: Rect,
    vol: Rect,
    volP95: Double,
    previousClose: Double,
    axisBase: Float,
    fractions: List<Float>,
    cursor: Int?,
    inset: AxisInset,
) {
    val (minP, maxP) = priceRange(emptyList(), points, previousClose)
    val span = (maxP - minP).coerceAtLeast(1e-9)

    fun y(p: Double): Float = price.bottom - ((p - minP) / span * price.height).toFloat()

    drawLevels(price, minP, maxP, previousClose, ::y)

    // 价格线（中点二次贝塞尔防过冲）
    val path = Path()
    val xs = fractions.map { price.left + it * price.width }
    points.forEachIndexed { i, p ->
        val px = xs[i]
        val py = y(p.price)
        if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
    }
    drawPath(path, color = GlassPalette.flat, style = Stroke(width = 1.4.dp.toPx()))

    // 均价线（琥珀，与 MA5 同色语言——都是「快」的那条）
    val avgPath = Path()
    var avgStarted = false
    points.forEachIndexed { i, p ->
        if (p.avgPrice <= 0) return@forEachIndexed
        val px = xs[i]
        val py = y(p.avgPrice)
        if (!avgStarted) {
            avgPath.moveTo(px, py)
            avgStarted = true
        } else {
            avgPath.lineTo(px, py)
        }
    }
    if (avgStarted) drawPath(avgPath, color = MaFast, style = Stroke(width = 1.dp.toPx()))

    drawVolumeBars(
        volumes = points.map { it.volume },
        xs = xs,
        vol = vol,
        volP95 = volP95,
        // 量柱宽度按**整天**的分钟格算：早盘只有二十来根柱子时不能因为点少就变粗
        barW = price.width / intradaySlots(points) * 0.62f,
    ) { i ->
        if (i == 0) 0.0 else points[i].price - points[i - 1].price
    }

    cursor?.let { i ->
        if (i in points.indices) {
            val p = points[i]
            drawCursor(
                price = price,
                vol = vol,
                x = xs[i],
                y = y(p.price),
                label = readout(clockLabel(p.time), p.price, previousClose),
                inset = inset,
            )
        }
    }
    drawPriceAxis(price, minP, maxP, previousClose, ::y)
    drawPercentAxis(price, minP, maxP, previousClose, ::y)
    // 横轴按交易时钟铺，且标签取真实点位的时间：写「15:00」而线只到 11:30 就是假话
    drawTimeAxis(price.left, price.right, axisBase, intradayTimeLabels(points))
}

// ── 日 K ──────────────────────────────────────────────────

private fun DrawScope.drawDaily(
    bars: List<Kline>,
    price: Rect,
    vol: Rect,
    volP95: Double,
    previousClose: Double,
    axisBase: Float,
    cursor: Int?,
    inset: AxisInset,
) {
    val (minP, maxP) = priceRange(bars, emptyList(), previousClose)
    val span = (maxP - minP).coerceAtLeast(1e-9)

    fun y(p: Double): Float = price.bottom - ((p - minP) / span * price.height).toFloat()

    drawLevels(price, minP, maxP, previousClose, ::y)

    val slot = if (bars.isEmpty()) 0f else price.width / bars.size
    val bodyW = (slot * 0.62f).coerceAtLeast(1.5f)

    bars.forEachIndexed { i, k ->
        val cx = price.left + i * slot + slot / 2
        val up = k.close >= k.open
        val c = if (up) GlassPalette.up else GlassPalette.down
        // 影线
        drawLine(c, Offset(cx, y(k.high)), Offset(cx, y(k.low)), strokeWidth = 1.dp.toPx())
        // 实体
        val top = y(max(k.open, k.close))
        val bottom = y(min(k.open, k.close))
        if (bottom - top < 1f) {
            drawLine(c, Offset(cx - bodyW / 2, top), Offset(cx + bodyW / 2, top), strokeWidth = 1.dp.toPx())
        } else {
            drawRect(
                color = c,
                topLeft = Offset(cx - bodyW / 2, top),
                size = Size(bodyW, bottom - top),
            )
        }
    }

    // MA5 / MA10（不抢红绿）
    drawMa(bars, 5, price, slot, ::y, MaFast)
    drawMa(bars, 10, price, slot, ::y, MaSlow)

    drawVolumeBars(
        volumes = bars.map { it.volume },
        xs = bars.mapIndexed { i, _ -> price.left + i * slot + slot / 2 },
        vol = vol,
        volP95 = volP95,
        barW = vol.width / bars.size * 0.62f,
    ) { i ->
        bars[i].close - bars[i].open
    }

    cursor?.let { i ->
        if (i in bars.indices) {
            val k = bars[i]
            drawCursor(
                price = price,
                vol = vol,
                x = price.left + i * slot + slot / 2,
                y = y(k.close),
                label = readout(axisDay(k.time), k.close, previousClose),
                inset = inset,
            )
        }
    }
    drawPriceAxis(price, minP, maxP, previousClose, ::y)
    drawPercentAxis(price, minP, maxP, previousClose, ::y)
    drawTimeAxis(price.left, price.right, axisBase, dailyTimeLabels(bars))
}

private fun DrawScope.drawMa(
    bars: List<Kline>,
    period: Int,
    price: Rect,
    slot: Float,
    y: (Double) -> Float,
    color: Color,
) {
    if (bars.size < period) return
    val path = Path()
    for (i in period - 1 until bars.size) {
        val avg = (i - period + 1..i).sumOf { bars[it].close } / period
        val cx = price.left + i * slot + slot / 2
        val py = y(avg)
        if (i == period - 1) path.moveTo(cx, py) else path.lineTo(cx, py)
    }
    drawPath(path, color = color, style = Stroke(width = 1.dp.toPx()))
}

// ── 坐标轴 ────────────────────────────────────────────────

/**
 * 价区网格 + 昨收参考线。
 *
 * 网格线只画三条，且**就是三个刻度的位置**——旧版等距画 5 条却不写数字，
 * 那些线在图上没有任何信息量，看着就是「奇怪的横线」。
 */
private fun DrawScope.drawLevels(
    price: Rect,
    minP: Double,
    maxP: Double,
    previousClose: Double,
    y: (Double) -> Float,
) {
    val mid = (minP + maxP) / 2
    listOf(maxP, mid, minP).forEach { v ->
        val gy = y(v)
        drawLine(
            color = GridColor,
            start = Offset(price.left, gy),
            end = Offset(price.right, gy),
            strokeWidth = 0.6.dp.toPx(),
        )
    }
    if (previousClose > 0 && previousClose in minP..maxP) {
        drawLine(
            color = PrevCloseColor,
            start = Offset(price.left, y(previousClose)),
            end = Offset(price.right, y(previousClose)),
            strokeWidth = 0.9.dp.toPx(),
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx())),
        )
    }
}

/**
 * 左侧价格刻度：最高 / 中值 / 最低，昨收那档更深且顶替同位置的普通刻度。
 *
 * 数字**左对齐到 x = 0**（内容栏左缘），与卡片里「今开」那一列同一条竖线。
 * 刻度压在图上画（§46），所以每个数字都带一圈卡片底色的晕（[drawHaloText]）。
 */
private fun DrawScope.drawPriceAxis(
    price: Rect,
    minP: Double,
    maxP: Double,
    previousClose: Double,
    y: (Double) -> Float,
) {
    val textPx = AXIS_TEXT_SP.sp.toPx()
    val paint = Paint().apply {
        isAntiAlias = true
        textSize = textPx
        textAlign = Paint.Align.LEFT
    }
    val canvas = drawContext.canvas.nativeCanvas
    val left = 0f

    val prevY = if (previousClose > 0 && previousClose in minP..maxP) y(previousClose) else null

    listOf(maxP, (minP + maxP) / 2, minP).forEach { v ->
        val gy = y(v)
        // 和昨收数字重叠就跳过这一档：两行字压在一起等于都没写
        if (prevY != null && abs(gy - prevY) < textPx * 1.6f) return@forEach
        drawAxisLabel(
            canvas, formatPrice(v), left, baselineFor(gy, textPx), textPx, Paint.Align.LEFT, AxisInk, paint,
        )
    }

    if (prevY != null) {
        drawAxisLabel(
            canvas, formatPrice(previousClose), left, baselineFor(prevY, textPx), textPx,
            Paint.Align.LEFT, PrevCloseInk, paint,
        )
    }
}

/**
 * 右侧涨跌幅刻度（相对昨收）：和左边同一批水平线，另一套口径。
 *
 * 数字**右对齐到 x = width**（内容栏右缘），和左价一样贴边 —— 两端都对齐，
 * 图表这一块才和下面两列文字共用同一副竖线。
 */
private fun DrawScope.drawPercentAxis(
    price: Rect,
    minP: Double,
    maxP: Double,
    previousClose: Double,
    y: (Double) -> Float,
) {
    if (percentLabel(previousClose, maxP) == null) return
    val textPx = AXIS_TEXT_SP.sp.toPx()
    val paint = Paint().apply {
        isAntiAlias = true
        textSize = textPx
        textAlign = Paint.Align.RIGHT
    }
    val canvas = drawContext.canvas.nativeCanvas
    val right = size.width

    val prevY = if (previousClose > 0 && previousClose in minP..maxP) y(previousClose) else null

    listOf(maxP, (minP + maxP) / 2, minP).forEach { v ->
        // 昨收那一档单独写成 0.00%，避免同高度出现两个数字
        if (abs(v - previousClose) < 1e-9) return@forEach
        val gy = y(v)
        if (prevY != null && abs(gy - prevY) < textPx * 1.6f) return@forEach
        val label = percentLabel(previousClose, v) ?: return@forEach
        drawAxisLabel(
            canvas, label, right, baselineFor(gy, textPx), textPx, Paint.Align.RIGHT, AxisInk, paint,
        )
    }

    if (prevY != null) {
        drawAxisLabel(
            canvas, "0.00%", right, baselineFor(prevY, textPx), textPx,
            Paint.Align.RIGHT, PrevCloseInk, paint,
        )
    }
}

/** 刻度底板的不透明度：够把曲线/蜡烛压下去，又不至于糊成一块白斑。 */
private val PlateAlpha = 0.86f

/**
 * 刻度文字 + 一小块底板。
 *
 * §46 把刻度压进绘图区之后，价格线（分时）和蜡烛（日 K）会从数字下面穿过去：
 * 日 K 那种密蜡烛光靠描边根本压不住，所以给每个数字配一块圆角底板 ——
 * 只盖住字那么大一小块，比刷整条竖栏（会把开盘那半小时洗白）精确得多。
 * 底板色取卡片自己的 `GlassPalette.background`，在玻璃上几乎看不出来是一块板。
 */
private fun DrawScope.drawAxisLabel(
    canvas: android.graphics.Canvas,
    text: String,
    x: Float,
    baseline: Float,
    textPx: Float,
    align: Paint.Align,
    ink: Color,
    paint: Paint,
) {
    val w = paint.measureText(text)
    val left = when (align) {
        Paint.Align.RIGHT -> x - w
        Paint.Align.CENTER -> x - w / 2
        else -> x
    }
    val padH = 1.5.dp.toPx()
    drawRoundRect(
        color = GlassPalette.background.copy(alpha = PlateAlpha),
        topLeft = Offset(left - padH, baseline - textPx * 0.94f),
        size = Size(w + padH * 2, textPx * 1.28f),
        cornerRadius = CornerRadius(2.5.dp.toPx()),
    )
    paint.style = Paint.Style.FILL
    paint.color = ink.toArgb()
    canvas.drawText(text, x, baseline, paint)
}

/** 底部时间刻度：首标签左对齐价区左缘、末标签右对齐价区右缘（不许越进刻度槽）。 */
private fun DrawScope.drawTimeAxis(
    plotLeft: Float,
    plotRight: Float,
    baseline: Float,
    labels: List<Pair<Float, String>>,
) {
    if (labels.isEmpty()) return
    val textPx = AXIS_TEXT_SP.sp.toPx()
    val paint = Paint().apply {
        isAntiAlias = true
        textSize = textPx
        color = AxisInk.toArgb()
    }
    val left = plotLeft
    val right = plotRight
    labels.forEach { (frac, text) ->
        if (text.isBlank()) return@forEach
        paint.textAlign = when {
            frac <= 0.001f -> Paint.Align.LEFT
            frac >= 0.999f -> Paint.Align.RIGHT
            else -> Paint.Align.CENTER
        }
        val x = when (paint.textAlign) {
            Paint.Align.LEFT -> left
            Paint.Align.RIGHT -> right
            else -> left + (right - left) * frac
        }
        drawContext.canvas.nativeCanvas.drawText(text, x, baseline, paint)
    }
}

// ── 十字光标 ──────────────────────────────────────────────

/**
 * 长按十字线 + 读数胶囊。读数贴在价区左上角、**让开左边那道刻度道**，不挡当前点。
 */
private fun DrawScope.drawCursor(
    price: Rect,
    vol: Rect,
    x: Float,
    y: Float,
    label: String,
    inset: AxisInset,
) {
    drawLine(CursorLine, Offset(x, price.top), Offset(x, vol.bottom), strokeWidth = 0.8.dp.toPx())
    drawLine(CursorLine, Offset(price.left, y), Offset(price.right, y), strokeWidth = 0.8.dp.toPx())
    drawCircle(Color(0xFF10131A), radius = 2.dp.toPx(), center = Offset(x, y))

    val textPx = AXIS_TEXT_SP.sp.toPx()
    val paint = Paint().apply {
        isAntiAlias = true
        textSize = textPx
        color = PrevCloseInk.toArgb()
        textAlign = Paint.Align.LEFT
    }
    val padH = 6.dp.toPx()
    val padV = 3.5.dp.toPx()
    val boxW = paint.measureText(label) + padH * 2
    val boxH = textPx + padV * 2
    val topLeft = Offset(
        // 别压在价格刻度上（刻度现在在图内），也别越出右边界
        (price.left + inset.left + 2.dp.toPx())
            .coerceAtMost((size.width - boxW - 2.dp.toPx()).coerceAtLeast(price.left)),
        price.top + 2.dp.toPx(),
    )
    drawRoundRect(
        color = Color(0xF5FFFFFF),
        topLeft = topLeft,
        size = Size(boxW, boxH),
        cornerRadius = CornerRadius(4.dp.toPx()),
    )
    drawRoundRect(
        color = Color(0x240F172A),
        topLeft = topLeft,
        size = Size(boxW, boxH),
        cornerRadius = CornerRadius(4.dp.toPx()),
        style = Stroke(width = 0.7.dp.toPx()),
    )
    drawContext.canvas.nativeCanvas.drawText(
        label,
        topLeft.x + padH,
        topLeft.y + padV + textPx * 0.82f,
        paint,
    )
}

/** 读数：`10:23  19.92  -0.60%`（没有昨收时只给前两段）。 */
private fun readout(time: String, price: Double, previousClose: Double): String {
    val pct = percentLabel(previousClose, price)
    return if (pct == null) "$time  ${formatPrice(price)}" else "$time  ${formatPrice(price)}  $pct"
}

/** 相对昨收的涨跌幅，`+1.28%` / `-0.60%`；没有昨收就没有这个口径。 */
internal fun percentLabel(previousClose: Double, value: Double): String? {
    if (previousClose <= 0.0 || value <= 0.0) return null
    return formatSigned((value / previousClose - 1.0) * 100.0, "%")
}

/** 手指落在 0..1 的哪个位置最接近哪个点（光标吸附真实数据点）。 */
internal fun nearestFractionIndex(fractions: List<Float>, f: Float): Int? {
    if (fractions.isEmpty()) return null
    var best = 0
    var bestDelta = Float.MAX_VALUE
    fractions.forEachIndexed { i, v ->
        val d = abs(v - f)
        if (d < bestDelta) {
            bestDelta = d
            best = i
        }
    }
    return best
}

// ── 时间刻度 ──────────────────────────────────────────────

/** 日 K 的横轴：首 / 中 / 尾三个交易日，`yyyy-MM-dd` 只留 `MM-dd`。 */
private fun dailyTimeLabels(bars: List<Kline>): List<Pair<Float, String>> {
    if (bars.isEmpty()) return emptyList()
    val first = axisDay(bars.first().time)
    val last = axisDay(bars.last().time)
    val mid = axisDay(bars[bars.size / 2].time)
    return listOf(0f to first, 0.5f to mid, 1f to last)
}

/** `2026-12-05` / `20261205` / `2026-12-05 00:00` 都取成 `12-05`；认不出就原样截断。 */
internal fun axisDay(raw: String): String {
    // 先砍掉时分：`2026-12-05 00:00` 的后四位是 0000，直接取后四位会得到 00-00
    val date = raw.trim().substringBefore(' ').substringBefore('T')
    if (date.isEmpty()) return ""
    val parts = date.split('-', '/').filter { it.isNotEmpty() }
    if (parts.size >= 3) {
        val month = parts[1].padStart(2, '0')
        val day = parts[2].take(2).padStart(2, '0')
        return "$month-$day"
    }
    val digits = date.filter { it.isDigit() }
    if (digits.length >= 8) return digits.substring(4, 6) + "-" + digits.substring(6, 8)
    return date.take(5)
}

// ── 分时横轴 ──────────────────────────────────────────────

private const val OPEN_MIN = 9 * 60 + 30 // 09:30
private const val MORNING_CLOSE_A = 11 * 60 + 30 // 11:30
private const val MORNING_CLOSE_HK = 12 * 60 // 12:00
private const val AFTERNOON_OPEN = 13 * 60 // 13:00
private const val CLOSE_A = 15 * 60 // 15:00
private const val CLOSE_HK = 16 * 60 // 16:00

/**
 * 分时的「一整天」时段（§47）。
 *
 * 横轴永远按整段铺：09:30 在左缘、15:00 在右缘、11:30 / 13:00 在中点。盘中数据
 * 只到当前分钟，线就只画到当前分钟 —— 右边的空白是「今天还没走到」。
 *
 * 旧版把 `lo..hi`（数据首尾）拉满整宽：09:56 打开时 09:31–09:57 这点数据撑满整张图，
 * 每来一分钟横轴重排一次、整条线横向伸缩一遍，看着就像图表在一帧一帧地重画。
 */
internal data class IntradaySession(
    val open: Int,
    val morningClose: Int,
    val afternoonOpen: Int,
    val close: Int,
) {
    /** 午休折叠掉的分钟数。 */
    val gap: Int get() = afternoonOpen - morningClose

    /** 全天可交易的分钟数（A 股 240）。 */
    val total: Int get() = (close - open) - gap

    fun fraction(minute: Int): Float {
        val eff = when {
            minute <= morningClose -> minute
            minute >= afternoonOpen -> minute - gap
            else -> morningClose // 午休里不该有点；真混进来就夹在午收线上
        }
        return ((eff - open).toFloat() / total).coerceIn(0f, 1f)
    }

    /** 横轴三处刻度：开盘 / 午间休市 / 收盘。 */
    fun labels(): List<Pair<Float, String>> = listOf(
        0f to clockText(open),
        fraction(afternoonOpen) to clockText(morningClose),
        1f to clockText(close),
    )
}

private fun clockText(minute: Int): String = "%02d:%02d".format(minute / 60, minute % 60)

/** 按数据里最晚的分钟判时段：过了 15:00 就是港股（09:30–12:00 / 13:00–16:00），其余按 A 股。 */
internal fun intradaySessionOf(minutes: List<Int>): IntradaySession {
    val last = minutes.maxOrNull() ?: OPEN_MIN
    return if (last > CLOSE_A) {
        IntradaySession(OPEN_MIN, MORNING_CLOSE_HK, AFTERNOON_OPEN, CLOSE_HK)
    } else {
        IntradaySession(OPEN_MIN, MORNING_CLOSE_A, AFTERNOON_OPEN, CLOSE_A)
    }
}

/** 一天有多少个分钟格（量柱宽度用）；时间认不出时退回点数。 */
private fun intradaySlots(points: List<IntradayPoint>): Int {
    val minutes = points.map { minuteOfDay(it.time) }
    if (minutes.isEmpty() || minutes.any { it == null }) return points.size.coerceAtLeast(1)
    return intradaySessionOf(minutes.map { it!! }).total.coerceAtLeast(1)
}

/**
 * 分时每个点的横向位置（0..1），按**整天的交易分钟**折算：
 * 09:30 → 0，11:30 与 13:00 → 0.5（午休那一小时折叠掉），15:00 → 1。
 *
 * 数据只到 09:57 时线就停在 0.11 的位置，不会把半天不到的数据拉满整宽。
 * 时间字符串解析不出来时退回按点数均分（宁可画得糙，也不能画错位置）。
 */
internal fun intradayFractions(points: List<IntradayPoint>): List<Float> {
    if (points.isEmpty()) return emptyList()
    val minutes = points.map { minuteOfDay(it.time) }
    if (minutes.any { it == null }) {
        return if (points.size <= 1) points.indices.map { 0f }
        else points.indices.map { it / (points.size - 1f) }
    }
    val session = intradaySessionOf(minutes.map { it!! })
    return minutes.map { session.fraction(it!!) }
}

/** 分时横轴标签：固定 09:30 / 11:30（港股 12:00）/ 15:00（港股 16:00），与 [intradayFractions] 同口径。 */
internal fun intradayTimeLabels(points: List<IntradayPoint>): List<Pair<Float, String>> {
    if (points.isEmpty()) return emptyList()
    val minutes = points.map { minuteOfDay(it.time) }
    if (minutes.any { it == null }) {
        return listOf(
            0f to clockLabel(points.first().time),
            0.5f to clockLabel(points[points.size / 2].time),
            1f to clockLabel(points.last().time),
        )
    }
    return intradaySessionOf(minutes.map { it!! }).labels()
}

/** `09:30:00` / `2026-12-15 09:30` → `09:30`；认不出就原样截 5 个字。 */
internal fun clockLabel(raw: String): String = timeToken(raw).take(5)

/** `09:30` / `09:30:00` → 570；给的是 `2026-12-15 09:30` 也认；解析不出返回 null。 */
internal fun minuteOfDay(raw: String): Int? {
    val t = timeToken(raw)
    if (t.length < 5 || t[2] != ':') return null
    val h = t.substring(0, 2).toIntOrNull() ?: return null
    val m = t.substring(3, 5).toIntOrNull() ?: return null
    if (h !in 0..23 || m !in 0..59) return null
    return h * 60 + m
}

/** 去掉可能的日期前缀：`2026-12-15 09:30` / `2026-12-15T09:30` → `09:30`。 */
private fun timeToken(raw: String): String {
    val t = raw.trim().substringAfterLast(' ')
    return t.substringAfterLast('T')
}

/**
 * 价区上下界：留 8% 余量；昨收在区间内却贴着顶/底时再撑开一点，
 * 否则参考线压在边框上等于没画。
 */
internal fun priceBounds(lo: Double, hi: Double, previousClose: Double): Pair<Double, Double> {
    var minP = lo
    var maxP = hi
    if (maxP - minP < 1e-6) {
        minP -= 0.01
        maxP += 0.01
    }
    val pad = (maxP - minP) * 0.08
    minP -= pad
    maxP += pad
    if (previousClose > 0 && previousClose in minP..maxP) {
        val inset = (maxP - minP) * 0.10
        if (previousClose - minP < inset) minP = previousClose - inset
        if (maxP - previousClose < inset) maxP = previousClose + inset
    }
    return minP to maxP
}

/**
 * 价区上下界：日 K 取高低价、分时取价格，两处都走 [priceBounds]。
 *
 * 抽出来是因为**刻度槽宽度也要算这个区间**（要量「最高/中值/最低」三个刻度文本）。
 * 画的时候和量的时候共用一个函数，才不会出现「量的是 39.97、画的是 40.12」。
 */
private fun priceRange(
    bars: List<Kline>,
    points: List<IntradayPoint>,
    previousClose: Double,
): Pair<Double, Double> = when {
    bars.isNotEmpty() -> priceBounds(bars.minOf { it.low }, bars.maxOf { it.high }, previousClose)
    points.isNotEmpty() -> priceBounds(points.minOf { it.price }, points.maxOf { it.price }, previousClose)
    else -> 0.0 to 1.0
}

/** 左右刻度槽宽度（px）。 */
private data class AxisInset(val left: Float, val right: Float)

/**
 * 量一遍刻度槽要多宽——**不拍常数**。
 *
 * 旧版 `PRICE_AXIS = 46dp`：数字右对齐到 40dp，槽里最左的 18dp 永远是空的，
 * 而绘图区要等 46dp 才开始 —— 图比下面的文字窄一截，谁看都觉得「偏了」。
 * 现在槽宽 = 最宽那个刻度的实测宽度 + [AXIS_GAP]，数字本身贴住内容栏的边。
 */
private fun measureAxisInset(
    density: Density,
    priceLabels: List<String>,
    pctLabels: List<String>,
): AxisInset {
    val paint = Paint().apply {
        isAntiAlias = true
        textSize = with(density) { AXIS_TEXT_SP.sp.toPx() }
    }
    val gap = with(density) { AXIS_GAP.dp.toPx() }
    val price = priceLabels.maxOfOrNull { paint.measureText(it) } ?: 0f
    val pct = pctLabels.maxOfOrNull { paint.measureText(it) } ?: 0f
    return AxisInset(left = price + gap, right = if (pct > 0f) pct + gap else 0f)
}

/** 文字基线：垂直居中对齐到 [gy]，再夹进画布内。 */
private fun DrawScope.baselineFor(gy: Float, textPx: Float): Float {
    val half = textPx * 0.36f
    return (gy + half).coerceIn(textPx * 0.9f, size.height - textPx * 0.25f)
}

// ── 共用 ──────────────────────────────────────────────────

private fun DrawScope.drawVolumeBars(
    volumes: List<Double>,
    xs: List<Float>,
    vol: Rect,
    volP95: Double,
    barW: Float,
    delta: (Int) -> Double,
) {
    if (volumes.isEmpty()) return
    val w = barW.coerceAtLeast(1f)
    volumes.forEachIndexed { i, v ->
        if (v <= 0) return@forEachIndexed
        val h = (v / volP95 * vol.height).toFloat().coerceAtMost(vol.height)
        val up = delta(i) >= 0
        drawRect(
            color = if (up) VolUp else VolDown,
            topLeft = Offset(xs[i] - w / 2, vol.bottom - h),
            size = Size(w, h),
        )
    }
}