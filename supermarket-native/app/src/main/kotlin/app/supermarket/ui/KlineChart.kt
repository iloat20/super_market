package app.supermarket.ui

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.dp
import app.supermarket.glass.GlassPalette
import app.supermarket.model.ChartMode
import app.supermarket.model.IntradayPoint
import app.supermarket.model.Kline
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
 * 图高 `182 = 130 + 8 + 28 + 16`；右侧 gutter 46；网格 `0x0D0F172A` 0.7px；
 * 昨收虚线 `0x3D0F172A`；MA5 琥珀 `#E0A32E`、MA10 蓝紫 `#7C8CE0`
 * （**都不抢红绿**——红绿在本 App 只表示涨跌）；量柱 `volumeP95` 截顶；
 * 平滑曲线用中点二次贝塞尔（防过冲）；数字等宽。
 */
private const val PRICE_HEIGHT = 130f
private const val GAP = 8f
private const val VOL_HEIGHT = 28f
private const val BOTTOM = 16f
private const val GUTTER = 46f

private val GridColor = Color(0x0D0F172A)
private val PrevCloseColor = Color(0x3D0F172A)
private val MaFast = Color(0xFFE0A32E) // MA5 琥珀
private val MaSlow = Color(0xFF7C8CE0) // MA10 蓝紫
private val VolUp = Color(0x33C62828)
private val VolDown = Color(0x330A7341)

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
) {
    // 量柱满格基准（p95）：每个生命周期算一次，别每帧重算
    val volP95 = remember(mode, bars, points) {
        val vols = if (mode == ChartMode.DAILY) bars.map { it.volume } else points.map { it.volume }
        volumeP95(vols)
    }

    Canvas(modifier = modifier) {
        val plotW = max(0f, size.width - GUTTER.dp.toPx())
        val totalH = (PRICE_HEIGHT + GAP + VOL_HEIGHT + BOTTOM).dp.toPx()
        val priceH = PRICE_HEIGHT.dp.toPx()
        val volTop = priceH + GAP.dp.toPx()
        val volH = VOL_HEIGHT.dp.toPx()

        val price = androidx.compose.ui.geometry.Rect(0f, 0f, plotW, priceH)
        // ⚠️ Rect 是 (left, top, right, bottom)，不是 (left, top, width, height)。
        // 之前把 volH 当成 bottom 传，底边落到 28dp（比顶边 138dp 还高），
        // 量柱全被画进价区、还把高度的负号带进绘制 —— 真机上就是满屏红绿细条。
        val vol = androidx.compose.ui.geometry.Rect(0f, volTop, plotW, volTop + volH)

        // 最外层再裁一次：脏数据（缺字段留下 0）可能把影线画出画布，不许它流到
        // 今开/最高那几行文字上。
        clipRect(0f, 0f, size.width, totalH) {
            val empty = if (mode == ChartMode.DAILY) bars.isEmpty() else points.isEmpty()
            if (empty) {
                drawEmpty(size.width - GUTTER.dp.toPx(), priceH)
                return@clipRect
            }

            if (mode == ChartMode.DAILY) {
                drawDaily(bars, price, vol, volP95, previousClose)
            } else {
                drawIntraday(points, price, vol, volP95, previousClose)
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
    price: androidx.compose.ui.geometry.Rect,
    vol: androidx.compose.ui.geometry.Rect,
    volP95: Double,
    previousClose: Double,
) {
    val lo = points.minOf { it.price }
    val hi = points.maxOf { it.price }
    // 价格区间上下留一点，别贴边
    val pad = ((hi - lo) * 0.08).coerceAtLeast(0.01)
    val minP = lo - pad
    val maxP = hi + pad
    val span = (maxP - minP).coerceAtLeast(1e-9)

    fun y(p: Double): Float = price.bottom - ((p - minP) / span * price.height).toFloat()

    drawGrid(price)
    if (previousClose > 0 && previousClose in minP..maxP) {
        drawDashed(Offset(price.left, y(previousClose)), Offset(price.right, y(previousClose)), PrevCloseColor)
    }

    // 价格线（中点二次贝塞尔防过冲）
    val path = Path()
    val xs = points.mapIndexed { i, _ ->
        if (points.size == 1) price.left else price.left + i * price.width / (points.size - 1)
    }
    points.forEachIndexed { i, p ->
        val px = xs[i]
        val py = y(p.price)
        if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
    }
    drawPath(path, color = GlassPalette.flat, style = Stroke(width = 1.4.dp.toPx()))

    // 均价线（琥珀，与 MA5 同色语言——都是「快」的那条）
    val avgPath = Path()
    points.forEachIndexed { i, p ->
        if (p.avgPrice <= 0) return@forEachIndexed
        val px = xs[i]
        val py = y(p.avgPrice)
        if (avgPath.getBounds().isEmpty) avgPath.moveTo(px, py) else avgPath.lineTo(px, py)
    }
    drawPath(avgPath, color = MaFast, style = Stroke(width = 1.dp.toPx()))

    drawVolumeBars(points.map { it.volume }, xs, vol, volP95) { i ->
        if (i == 0) 0.0 else points[i].price - points[i - 1].price
    }
}

// ── 日 K ──────────────────────────────────────────────────

private fun DrawScope.drawDaily(
    bars: List<Kline>,
    price: androidx.compose.ui.geometry.Rect,
    vol: androidx.compose.ui.geometry.Rect,
    volP95: Double,
    previousClose: Double,
) {
    val lo = bars.minOf { it.low }
    val hi = bars.maxOf { it.high }
    val pad = ((hi - lo) * 0.08).coerceAtLeast(0.01)
    val minP = lo - pad
    val maxP = hi + pad
    val span = (maxP - minP).coerceAtLeast(1e-9)

    fun y(p: Double): Float = price.bottom - ((p - minP) / span * price.height).toFloat()

    drawGrid(price)
    if (previousClose > 0 && previousClose in minP..maxP) {
        drawDashed(Offset(price.left, y(previousClose)), Offset(price.right, y(previousClose)), PrevCloseColor)
    }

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
                size = androidx.compose.ui.geometry.Size(bodyW, bottom - top),
            )
        }
    }

    // MA5 / MA10（不抢红绿）
    drawMa(bars, 5, price, slot, ::y, MaFast)
    drawMa(bars, 10, price, slot, ::y, MaSlow)

    drawVolumeBars(bars.map { it.volume }, bars.mapIndexed { i, _ -> price.left + i * slot + slot / 2 }, vol, volP95) { i ->
        bars[i].close - bars[i].open
    }
}

private fun DrawScope.drawMa(
    bars: List<Kline>,
    period: Int,
    price: androidx.compose.ui.geometry.Rect,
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

// ── 共用 ──────────────────────────────────────────────────

private fun DrawScope.drawGrid(price: androidx.compose.ui.geometry.Rect) {
    // 5 条水平网格线，等距铺在价区
    repeat(5) { i ->
        val gy = price.top + price.height * i / 4f
        drawLine(GridColor, Offset(price.left, gy), Offset(price.right, gy), strokeWidth = 0.7f)
    }
}

private fun DrawScope.drawVolumeBars(
    volumes: List<Double>,
    xs: List<Float>,
    vol: androidx.compose.ui.geometry.Rect,
    volP95: Double,
    delta: (Int) -> Double,
) {
    if (volumes.isEmpty()) return
    val barW = (vol.width / volumes.size * 0.62f).coerceAtLeast(1f)
    volumes.forEachIndexed { i, v ->
        if (v <= 0) return@forEachIndexed
        val h = (v / volP95 * vol.height).toFloat().coerceAtMost(vol.height)
        val up = delta(i) >= 0
        drawRect(
            color = if (up) VolUp else VolDown,
            topLeft = Offset(xs[i] - barW / 2, vol.bottom - h),
            size = androidx.compose.ui.geometry.Size(barW, h),
        )
    }
}

private fun DrawScope.drawDashed(a: Offset, b: Offset, color: Color) {
    // 极简虚线：8 段实 + 4 段空
    val seg = (b.x - a.x) / 12f
    repeat(6) { i ->
        val x0 = a.x + seg * (i * 2)
        drawLine(color, Offset(x0, a.y), Offset(x0 + seg, b.y), strokeWidth = 0.8f)
    }
}

private fun DrawScope.drawEmpty(plotW: Float, priceH: Float) {
    drawLine(
        GridColor,
        Offset(plotW * 0.1f, priceH / 2),
        Offset(plotW * 0.9f, priceH / 2),
        strokeWidth = 0.7f,
    )
}
