package app.supermarket.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.supermarket.common.BeijingClock
import app.supermarket.common.MarketHolidays
import app.supermarket.common.MarketSession
import app.supermarket.common.SystemBeijingClock
import app.supermarket.glass.GlassPalette
import app.supermarket.model.StockConfig
import kotlinx.coroutines.delay

/**
 * 列表页页头（Flutter `quote_list_page.dart::_buildHeader` 的对应物）：
 * **太极（点开订阅管理）+ `HH:mm:ss` 秒表 + 订阅市场并集的时段角标**。
 *
 * 三条从 Flutter 带过来的纪律：
 *
 * 1. **没有背景材质**。页头一旦套玻璃，即使是全透明，`GlassRim` 也会在浅底上
 *    画出一个看得见的 28 圆角框（用户原话「页头的分界线很明显」）。这里直接
 *    露出整页底，和卡片区同一块背景。
 * 2. **秒表宁可变小，不许截断**：时间截成 `09:3…` 毫无意义；右侧的时段角标
 *    才是次要信息。所以秒表走 [ShrinkToFitText]（等比缩小），角标才允许省略号。
 * 3. **角标与太极共用「订阅市场并集」**：A+H 混合自选时，A 股 15:00 收盘后
 *    港股还跳到 16:10，角标不能提前写「已收盘」，太极也得继续转。两者口径
 *    不一致就是自相矛盾。
 *
 * 已按产品要求去掉：连接状态胶囊、手动刷新按钮、「AH」市场前缀（角标本身
 * 已按并集判定，前缀是冗余）。
 *
 * @param stocks 订阅列表（用来取 region 并集，决定太极是否转、角标写什么时段）
 * @param ticks 行情到达计数：每 +1 太极转一格
 * @param refresh 是否每秒/每 30s 走定时器。**测试与静态预览传 false**：
 *        钉死的时钟 + 无限定时器会让 `waitForIdle` 永远等不到静止
 */
@Composable
fun QuoteListHeader(
    stocks: List<StockConfig>,
    ticks: Int,
    modifier: Modifier = Modifier,
    clock: BeijingClock = SystemBeijingClock,
    refresh: Boolean = true,
    onOpenWatchlist: () -> Unit = {},
) {
    val regions = remember(stocks) { stocks.map { it.region }.distinct() }
    val clockText = rememberClockText(clock, refresh)
    val session = rememberSession(clock, regions, refresh)

    Row(
        modifier = modifier
            .fillMaxWidth()
            // end 必须等于列表卡片的外边距（QuoteListPage 的 contentPadding）：
            // 原来 10dp，时段角标比卡片右边多探出 6dp，看着像没对齐
            .padding(start = 14.dp, top = 8.dp, end = QuoteListGutter, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 视觉 36dp，外面垫 6dp 把触控区撑到 48dp（与 Flutter 一致）
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .clickable(role = Role.Button, onClick = onOpenWatchlist)
                .semantics { contentDescription = "订阅管理" },
            contentAlignment = Alignment.Center,
        ) {
            TaijiMark(ticks = ticks, regions = regions, clock = clock, size = 36.dp)
        }

        Spacer(Modifier.width(12.dp))

        ClockAndBadge(
            clockText = clockText,
            label = session.label,
            live = session.isLive,
            modifier = Modifier.weight(1f),
        )
    }
}

/**
 * 秒表 + 时段角标：**先量再排**。
 *
 * 三档降级（Flutter 只做到第二档，第三档是 Kotlin 侧补的兜底）：
 *
 * 1. 原样单行：秒表自然宽度 + 角标 ≤ 可用宽度；
 * 2. 单行缩秒表：缩到 [MIN_CLOCK_SCALE] 还能放下 → 缩小，时间宁可小也不能截断；
 * 3. 角标换行：连 0.78 都放不下（3.0× 以上字号 / 4 字标签「集合竞价」叠加）
 *    → 角标退到第二行右对齐，秒表独占整行。
 *
 * 第 3 档为什么不是「继续缩」：再往下缩就变成 10sp 以下的小字，读盘时看不清，
 * 还不如换行——角标本来就是次要信息，掉一行不损失什么。
 */
@Composable
private fun ClockAndBadge(
    clockText: String,
    label: String,
    live: Boolean,
    modifier: Modifier = Modifier,
) {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val gapPx = with(density) { BADGE_GAP.toPx() }
    val dotAndGapPx = with(density) { (BADGE_DOT + BADGE_DOT_GAP).toPx() }

    // 秒表不封顶字号：19sp 随系统字号一起放大（大字号用户就是需要大）。
    // 「太大把角标挤走」由下面三档降级消化：先缩到 14.8sp 等效（0.78×），
    // 再放不下就换行。
    val clockWidth = remember(clockText, density) {
        measurer.measure(AnnotatedString(clockText), style = CLOCK_STYLE).size.width.toFloat()
    }
    val badgeWidth = remember(label, density) {
        dotAndGapPx + measurer.measure(AnnotatedString(label), style = BADGE_STYLE).size.width
    }

    BoxWithConstraints(modifier = modifier) {
        val available = constraints.maxWidth.toFloat()
        val fitsPlain = clockWidth + gapPx + badgeWidth <= available
        val fitsScaled = clockWidth * MIN_CLOCK_SCALE + gapPx + badgeWidth <= available

        when {
            fitsPlain || fitsScaled -> Row(verticalAlignment = Alignment.CenterVertically) {
                ShrinkToFitText(
                    text = clockText,
                    color = GlassPalette.ink,
                    style = CLOCK_STYLE,
                    modifier = Modifier.weight(1f),
                    fillWidth = true,
                    minScale = if (fitsPlain) 1f else MIN_CLOCK_SCALE,
                )
                Spacer(Modifier.width(BADGE_GAP))
                MarketSessionBadge(label = label, live = live)
            }

            else -> Column {
                // 兜底：秒表十六进制留 14.8sp 也放不下（比如 4.0× + 「集合竞价」）
                // → 角标退到第二行右对齐，秒表独占整行
                ShrinkToFitText(
                    text = clockText,
                    color = GlassPalette.ink,
                    style = CLOCK_STYLE,
                    modifier = Modifier.fillMaxWidth(),
                    fillWidth = true,
                )
                Spacer(Modifier.height(2.dp))
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                    MarketSessionBadge(label = label, live = live)
                }
            }
        }
    }
}

/**
 * 交易时段角标：小圆点 + 文案。
 *
 * 交易时段（交易中 / 集合竞价，`live = true`）整组用涨红 [GlassPalette.up]：
 * 用户要求「交易中的字要显示红色」，圆点跟着同色，避免红字配蓝点显得割裂。
 * 主色红在本项目里同时指「涨」，但角标有文字兜底（「交易中」），不会误读成价格。
 * 休市类仍用 inkSoft + 灰点（原 Flutter 口径）。文字对比度见 `ContrastTest`。
 */
@Composable
private fun MarketSessionBadge(
    label: String,
    live: Boolean,
    modifier: Modifier = Modifier,
) {
    val dot = if (live) GlassPalette.up else Color(0xFF8A94A6)
    val text = if (live) GlassPalette.up else GlassPalette.inkSoft
    Row(
        modifier = modifier.semantics { contentDescription = "市场时段：$label" },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(BADGE_DOT)
                .background(dot, CircleShape)
        )
        Spacer(Modifier.width(BADGE_DOT_GAP))
        Text(
            text = label,
            color = text,
            style = BADGE_STYLE,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * 秒表文本：1s 一跳。
 *
 * 只在文本**真的变了**才写 state——钉死的时钟（测试）下值恒定，就不会每秒
 * 重组一次；这也是 Flutter 版 `_ClockTitle` 同样的纪律。回前台不补帧是因为
 * Compose 的 `LaunchedEffect` 随组合进出、重新进入时会立刻读一次当前值。
 */
@Composable
private fun rememberClockText(clock: BeijingClock, refresh: Boolean): String {
    var text by remember(clock) { mutableStateOf(formatClock(clock.now())) }
    LaunchedEffect(clock, refresh) {
        if (!refresh) return@LaunchedEffect
        text = formatClock(clock.now())
        while (true) {
            delay(1_000)
            val next = formatClock(clock.now())
            if (next != text) text = next
        }
    }
    return text
}

/**
 * 时段：每 30s 重判一次；订阅市场一变（[regions] 是新 list）立刻重判。
 *
 * 动态节假日 overlay 更新（[MarketHolidays.revision] 变化，例如启动时自动拉到的
 * 下一年日历 / 缓存命中）也会立刻重判——不必等下一个 30s 周期，也不会因为读到
 * 新版本号之外的状态而多重组（只读 `StateFlow<Int>` 的 State）。
 */
@Composable
internal fun rememberSession(
    clock: BeijingClock,
    regions: List<String>,
    refresh: Boolean,
): MarketSession {
    val holidayRevision by MarketHolidays.revision.collectAsStateWithLifecycle()
    var session by remember(clock, regions, holidayRevision) { mutableStateOf(MarketSession.ofRegions(clock, regions)) }
    LaunchedEffect(clock, regions, refresh, holidayRevision) {
        session = MarketSession.ofRegions(clock, regions)
        if (!refresh) return@LaunchedEffect
        while (true) {
            delay(30_000)
            val next = MarketSession.ofRegions(clock, regions)
            if (next != session) session = next
        }
    }
    return session
}

/**
 * 每个 region 各自的时段（W38）。
 *
 * 卡片要按**自己市场**的时段说话：页头那个时段是订阅市场并集，09:31 只要 A 股
 * 在交易就报「交易中」，可同一刻美股早已收盘——拿并集去渲染单张卡，
 * 就会把美股的收盘价说成「今天的价格」。这里按 region 分开判，30s 重判一次；
 * 节假日 overlay 更新（[MarketHolidays.revision]）同样立刻重判。
 */
@Composable
internal fun rememberSessionsByRegion(
    clock: BeijingClock,
    regions: List<String>,
    refresh: Boolean,
): Map<String, MarketSession> {
    fun snapshot(): Map<String, MarketSession> =
        regions.associateWith { MarketSession.of(clock.now(), it) }

    val holidayRevision by MarketHolidays.revision.collectAsStateWithLifecycle()
    var map by remember(clock, regions, holidayRevision) { mutableStateOf(snapshot()) }
    LaunchedEffect(clock, regions, refresh, holidayRevision) {
        map = snapshot()
        if (!refresh) return@LaunchedEffect
        while (true) {
            delay(30_000)
            val next = snapshot()
            if (next != map) map = next
        }
    }
    return map
}

/** 19sp / w700 / 0.2 字距 / 等宽数字：秒位跳动时不带着整行字重排。 */
private val CLOCK_STYLE = TextStyle(
    fontSize = 19.sp,
    fontWeight = FontWeight.W700,
    letterSpacing = 0.2.sp,
    fontFeatureSettings = "tnum",
)

/** 角标文字样式：**测量与渲染共用这一份**，否则量出来的宽度和排出来的不一样。 */
private val BADGE_STYLE = TextStyle(
    fontSize = 11.sp,
    letterSpacing = 0.1.sp,
)

private val BADGE_DOT = 5.dp

private val BADGE_DOT_GAP = 4.dp

/**
 * 秒表与角标之间。
 *
 * 原来是 10dp；§49 把页头右内距从 10dp 改成 16dp（角标右缘对齐卡片右边）后，
 * 可用宽度少了 6dp，3.0× 字号下「交易中」本来刚好缩得下，改完就被挤成换行。
 * 这里同步把间距从 10dp 收到 4dp，把 6dp 还回去——秒表槽宽
 * `可用宽 − 间距 − 角标宽` 与改动前**完全相等**，三档降级阈值不变。
 */
private val BADGE_GAP = 4.dp

/**
 * 秒表最小缩放：19sp × 0.78 ≈ 14.8sp。
 *
 * 低于这个量级已经看不清分秒（盯盘时秒位是真实信息，不是装饰）。放不下就
 * 走「角标换行」，不再继续缩。
 */
private const val MIN_CLOCK_SCALE = 0.78f
