package app.supermarket.ui

import app.supermarket.common.TradingDay
import app.supermarket.model.ChartMode
import app.supermarket.model.IntradayPoint
import app.supermarket.model.Kline
import app.supermarket.model.Quote

/**
 * 详情弹层的纯逻辑（无 Compose 依赖，JVM 可单测）。
 *
 * 对应 Flutter `quote_detail_sheet.dart` + `kline_chart.dart` 的指标/文案语义，
 * 布局层在 [QuoteDetailSheet]。散在这里的每个函数都是「指标怎么算、文案怎么写」
 * 的单出处 —— 列表卡片、详情弹层、读屏将来都从这里取，避免三处各写一遍。
 */

/** 振幅：`(high - low) / previousClose * 100`。昨收缺失（≤0）时返回 0，不除零（Flutter `Quote.amplitude`）。 */
fun amplitudePercent(high: Double, low: Double, previousClose: Double): Double {
    if (previousClose <= 0 || high <= 0 || low <= 0) return 0.0
    return (high - low) / previousClose * 100
}

/**
 * 图表形态的默认值（Flutter `_mode` 初始化）：
 * **美股默认日 K** —— 分时在免费源上只有盘中可能有数据（收盘时段必空），
 * 打开就撞一个注定失败的占位毫无意义；日 K 是唯一被真网探针证实稳定的美股走势。
 * A 股 / 港股维持分时优先。
 */
fun defaultChartMode(region: String): ChartMode =
    if (region == "US") ChartMode.DAILY else ChartMode.INTRADAY

/** 「今开/最高/最低」相对昨收的方向（上色 + 方向词的共用判据）。 */
enum class MetricRelative { ABOVE, BELOW, EQUAL, NONE }

/** 相对昨收上色：高于昨收红、低于昨收绿（A 股习惯），无可比对象时中性。 */
fun relativeToPrevious(value: Double, previousClose: Double): MetricRelative = when {
    value <= 0 || previousClose <= 0 -> MetricRelative.NONE
    value > previousClose -> MetricRelative.ABOVE
    value < previousClose -> MetricRelative.BELOW
    else -> MetricRelative.EQUAL
}

/**
 * 方向词（Flutter A10）：`高于昨收` / `低于昨收` / `与昨收持平`，没有可比对象时为 null。
 *
 * 必须是**可见文字**，不能只靠颜色：红绿色盲、灰度截图、强光下的屏幕都读不到颜色。
 * 返回 null 时不显示任何字样，避免「0.00 与昨收持平」这种假信息。
 */
fun relativeNote(value: Double, previousClose: Double): String? =
    when (relativeToPrevious(value, previousClose)) {
        MetricRelative.ABOVE -> QuoteDetailTexts.ABOVE_PREV
        MetricRelative.BELOW -> QuoteDetailTexts.BELOW_PREV
        MetricRelative.EQUAL -> QuoteDetailTexts.EQUAL_PREV
        MetricRelative.NONE -> null
    }

/** 八项指标一格（值已格式化，UI 只管排版）。 */
data class MetricCell(
    val label: String,
    val value: String,
    val relative: MetricRelative = MetricRelative.NONE,
    val note: String? = null,
)

/**
 * 八宫格指标：今开 / 最高 / 最低 / 昨收 / 成交量 / 成交额 / 振幅 / 更新时间。
 *
 * - 成交量/额走 [formatCompact]（万/亿）——量级数字铺开读不出量级；
 * - 更新时间走 [formatUpdateTime]：同天给秒、跨天给日期（只写 `15:35:45` 的话，
 *   早上 9 点打开看到的昨收价会被误读成今早的价，真机踩过）；
 * - 无数据一律 `--`，不瞎编 0.00；
 * - 港/美股成交额标注币种——不标的话「成交额 5.4 亿」会被读成人民币。
 */
fun metricCells(quote: Quote, region: String, nowMillis: Long): List<MetricCell> {
    fun priceCell(label: String, value: Double): MetricCell = MetricCell(
        label = label,
        value = if (value > 0) formatPrice(value) else QuoteDetailTexts.NO_VALUE,
        relative = relativeToPrevious(value, quote.previousClose),
        note = relativeNote(value, quote.previousClose),
    )
    val amplitude = amplitudePercent(quote.high, quote.low, quote.previousClose)
    return listOf(
        priceCell(QuoteDetailTexts.OPEN, quote.open),
        priceCell(QuoteDetailTexts.HIGH, quote.high),
        priceCell(QuoteDetailTexts.LOW, quote.low),
        MetricCell(
            QuoteDetailTexts.PREV_CLOSE,
            if (quote.previousClose > 0) formatPrice(quote.previousClose) else QuoteDetailTexts.NO_VALUE,
        ),
        MetricCell(
            QuoteDetailTexts.VOLUME,
            if (quote.volume > 0) formatCompact(quote.volume) else QuoteDetailTexts.NO_VALUE,
        ),
        MetricCell(
            QuoteDetailTexts.turnoverLabel(region),
            if (quote.turnover > 0) formatCompact(quote.turnover) else QuoteDetailTexts.NO_VALUE,
        ),
        MetricCell(
            QuoteDetailTexts.AMPLITUDE,
            if (amplitude > 0) formatFixed(amplitude, 2) + "%" else QuoteDetailTexts.NO_VALUE,
        ),
        MetricCell(
            QuoteDetailTexts.UPDATED_AT,
            formatUpdateTime(quote.timestampMillis, nowMillis, placeholder = QuoteDetailTexts.NO_VALUE),
        ),
    )
}

/**
 * `toStringAsFixed` 的 Kotlin 等价：四舍五入到 [digits] 位、固定补零。
 * 与 [formatPrice] 同一套 `BigDecimal` 确定性格式化（振幅等派生值用）。
 */
fun formatFixed(value: Double, digits: Int): String =
    java.math.BigDecimal(value)
        .setScale(digits, java.math.RoundingMode.HALF_UP)
        .toPlainString()

/** 详情弹层的固定文案 —— 空态 / 错误态 / 指标标签的单出处。 */
object QuoteDetailTexts {
    /** 无数据占位 */
    const val NO_VALUE = "--"

    // ── 走势图占位 ──
    const val CHART_EMPTY = "暂无走势数据"
    const val CHART_ERROR = "走势暂不可用 · 点此重试"
    const val CHART_LOADING = "加载走势…"

    // ── 指标标签 ──
    const val OPEN = "今开"
    const val HIGH = "最高"
    const val LOW = "最低"
    const val PREV_CLOSE = "昨收"
    const val VOLUME = "成交量"
    const val TURNOVER = "成交额"
    const val AMPLITUDE = "振幅"
    const val UPDATED_AT = "更新时间"

    /** 港/美股成交额标注币种——A 股是人民币不用标，港股是港币、美股是美元。 */
    fun turnoverLabel(region: String): String = when (region) {
        "HK" -> "$TURNOVER (HKD)"
        "US" -> "$TURNOVER (USD)"
        else -> TURNOVER
    }

    // ── 方向词（A10，颜色之外的第二条通道）──
    const val ABOVE_PREV = "高于昨收"
    const val BELOW_PREV = "低于昨收"
    const val EQUAL_PREV = "与昨收持平"
}

/**
 * 图表区是不是空态。与 Flutter `_ChartSection` 同判据：
 * 分时要 **≥2 个有效点**（1 个点画不出线），日 K 至少 1 根有效 bar。
 * 接口返回「非空但全无效」时同样算空 —— 否则会画出一张空白图。
 */
fun isChartEmpty(mode: ChartMode, bars: List<Kline>, points: List<IntradayPoint>): Boolean =
    when (mode) {
        ChartMode.INTRADAY -> points.count { it.isValid } < 2
        ChartMode.DAILY -> bars.none { it.isValid }
    }

/**
 * 美股走势拿不到数据时**整块收起**（2026-11-05 用户拍板）：
 * 分时收盘必空是常态而非故障，A/H 的「点此重试」占位对美股不适用，
 * 一个永远修不好的重试按钮只会让人怀疑 App 坏了。loading 期间照常出骨架。
 */
fun shouldHideChartSection(region: String, loading: Boolean, empty: Boolean, error: String?): Boolean =
    region == "US" && !loading && (empty || error != null)

// ─────────────────────────────────────────────────────────────
// 走势补丁（Flutter `kline_chart.dart` 的 patchTodayBar / patchLatestPrice）
//
// ⚠️ 这两个函数是**主路径**（`QuoteDetailSheet` 每次组合都会挂上），不是工具函数：
// 新浪日线不含当日、分时尾最多滞后 60s，不补就是「头部是今天的价、图停在昨天」。
// 曾经只有实现没有调用方（W35 修复），改动时务必保住 `DetailSheetChartStateTest`。
// ─────────────────────────────────────────────────────────────

/**
 * 把「今天」这一根拼进日线序列。
 *
 * 为什么必须拼：**新浪的日线不含当日**，而头部的大数字一直在跳；不拼就是
 * 「价格涨了 1%、图上最后一根还是昨天」。为什么不是无脑追加：腾讯日线**含**
 * 当日，同一天再追加会出现两根同日棒 —— 先比日期，同天覆盖、异天追加。
 *
 * 「日期」是**该市场的交易日**（[TradingDay]），不是报价的北京日历日：美股要
 * 折算成美东挂钟，否则北京 03:00 的盘中报价会被记成次日，凭空多一根未来棒。
 * 也不允许把更旧的一天追加到末尾（退后台跨交易日、刚加自选时报价可能陈旧）。
 *
 * [adjusted] 为 true 表示序列是**前复权且自带当日 bar**（腾讯 qfq）：当日那根
 * 只用报价刷 close / volume，high / low 保留 K 线口径，免得画出假影线。
 */
fun patchTodayBar(bars: List<Kline>, quote: Quote, adjusted: Boolean = false): List<Kline> {
    val timestamp = quote.timestampMillis ?: return bars
    if (!quote.hasData) return bars
    val todayLabel = TradingDay.tradingDayOf(timestamp, quote.region).toString()
    val todayBar = Kline(
        time = todayLabel,
        open = if (quote.open > 0) quote.open else quote.price,
        high = if (quote.high > 0) quote.high else quote.price,
        low = if (quote.low > 0) quote.low else quote.price,
        close = quote.price,
        volume = quote.volume,
    )
    if (!todayBar.isValid) return bars
    if (bars.isEmpty()) return listOf(todayBar)
    val last = bars.last()
    val lastDay = dateLabelOf(last.time) ?: return bars
    // 更旧的报价：序列只能时间不减，宁可不补也不能倒着长一根
    if (todayLabel < lastDay) return bars
    if (todayLabel == lastDay) {
        // 同一天：用实时值覆盖（接口给的当日 bar 可能是几分钟前的快照）
        val patched = last.copy(
            open = last.open, // 开盘价以 K 线为准，报价的开盘价偶尔为 0
            high = if (adjusted) last.high else maxOf(last.high, todayBar.high),
            low = if (adjusted) last.low else minOf(last.low, todayBar.low),
            close = todayBar.close,
            volume = if (todayBar.volume > 0) todayBar.volume else last.volume,
        )
        // 补完与原来等值（只有成交额 / 涨跌幅这类不进图的字段变了）：**原样返回同一引用**，
        // 下游 remember / 强跳过 / Canvas 都能跳过，不会为同一条曲线每 3s 重绘一次。
        if (patched == last) return bars
        return bars.subList(0, bars.size - 1) + patched
    }
    return bars + todayBar
}

/**
 * 用最新价补分时线的最后一个点。
 *
 * 分时数据 1 分钟粒度，天然滞后最多 60 秒；详情页每 3 秒在刷新报价，不补的话
 * 「头部 1451.01、线尾 1446.00」会同时出现在一块玻璃上。
 *
 * 只在**同一天**且报价更新时才动最后一个点；跨天（昨天收盘后打开）一律不动，
 * 否则会把昨天的线画成今天的价。跨天判定走 [TradingDay]（市场交易日），
 * 比 Flutter 的设备日历日多一层美股修正。
 */
fun patchLatestPrice(points: List<IntradayPoint>, quote: Quote): List<IntradayPoint> {
    if (points.isEmpty() || !quote.hasData) return points
    val timestamp = quote.timestampMillis ?: return points
    val last = points.last()
    val lastDay = dateLabelOf(last.time)
    val todayLabel = TradingDay.tradingDayOf(timestamp, quote.region).toString()
    // 点位时间没有日期前缀（只有 HH:mm）时无从判跨天，按同日处理
    if (lastDay != null && lastDay != todayLabel) return points
    // 价格没变：原样返回同一引用（详情的 remember / 强跳过靠引用相等跳过重绘）
    if (last.price == quote.price) return points
    return points.subList(0, points.size - 1) + last.copy(price = quote.price)
}

/** `yyyy-MM-dd` 前缀（K 线时间标签口径，见 `model/Kline.kt`）；取不到返回 null。 */
private fun dateLabelOf(time: String): String? =
    if (time.length >= 10 && time[4] == '-' && time[7] == '-') time.substring(0, 10) else null
