package app.supermarket.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalDensity
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.supermarket.common.BeijingClock
import app.supermarket.common.MarketSession
import app.supermarket.common.SystemBeijingClock
import app.supermarket.feed.visibleError
import app.supermarket.glass.GlassPalette
import app.supermarket.model.Quote
import app.supermarket.model.StockConfig

/**
 * 列表卡片左右外边距（dp）。页头的时段角标右缘也要对齐卡片右边，两处共用这一个值。
 */
internal val QuoteListGutter = 16.dp

/**
 * 自选列表页（能盯盘 + 页头身份区）。
 *
 * 对应 Flutter `quote_list_page.dart` 的职责：
 * - 页头：太极（订阅管理）+ 秒表 + 时段角标，见 [QuoteListHeader]
 * - 订阅列表 + 每票一个报价（[QuoteListViewModel] 用 StateFlow 承载）
 * - 轮询由 [app.supermarket.feed.PollingEngine] 驱动：行情窗口内 3s，休市 0 请求
 * - **只在前台**：切后台立刻停轮询、回前台立刻补一轮
 *
 * 产品纪律：**没有 `RefreshIndicator`**（Flutter 版已明确去掉——转圈塞列表顶，
 * 且是唯一刷新入口）；靠窗口内的 3s 自动轮询。
 */
@Composable
fun QuoteListPage(
    modifier: Modifier = Modifier,
    viewModel: QuoteListViewModel = viewModel(),
    clock: BeijingClock = SystemBeijingClock,
    onOpenWatchlist: () -> Unit = {},
    onQuoteClick: ((StockConfig) -> Unit)? = null,
) {
    RecompositionProbe.onCompose?.invoke("page")
    val stocks by viewModel.stocks.collectAsStateWithLifecycle()
    val status by viewModel.status.collectAsStateWithLifecycle()
    val lifecycleOwner = LocalLifecycleOwner.current

    // 太极计数：**只拿 State 对象、不在这里读 .value** —— 值只在页头子组合里读，
    // 3s tick 只让页头那一个子组合失效，整页（SubcomposeLayout / LazyColumn）不跟着重组。
    // 计数本身由 VM 从 `quotes` 派生，页面不再订阅整张报价 Map。
    val quoteTicks = viewModel.quoteTicks.collectAsStateWithLifecycle()

    // 竞价时段判定：与页头角标同一口径（订阅市场并集），30s 刷新一次。
    val regions = remember(stocks) { stocks.map { it.region }.distinct() }
    val session = rememberSession(clock, regions, refresh = true)
    // 单张卡按**自己市场**的时段说话（W38）：09:13 A 股盘前、美股已收盘，
    // 两张卡对「这是不是今天的价」的答案是相反的。
    val regionSessions = rememberSessionsByRegion(clock, regions, refresh = true)
    // 竞价时把整条提示压掉（判断留给状态机，显示只由时段决定）
    val hintText = status.visibleError(session)

    // 只在前台：onStart 起轮询 / onStop 停（对应 Flutter LifecyclePause）
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> viewModel.onResume()
                Lifecycle.Event.ON_STOP -> viewModel.onPause()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            viewModel.onPause()
        }
    }

    // W26e：页头是**浮层**，但高度必须与列表让位的量严格相等。
    //
    // W26d 用 `onSizeChanged` 回写高度 + `WindowInsets.statusBars` 兜底，两个来源
    // 都会骗人：Scaffold 已经把状态栏 inset 变成 padding 了，`statusBarsPadding()`
    // 在这个子树里拿到的值取决于有没有被 consume；`onSizeChanged` 又要等一帧。
    // 结果就是「卡片的膜压在秒表上」这种半格错位——真机一眼就看出来。
    //
    // 这里换成 `SubcomposeLayout`：先把页头量出来，拿到**真实像素高度**再拿它去
    // 组列表的 `contentPadding`，同一个 measure pass 内完成，没有状态、没有兜底值、
    // 没有一帧延迟。
    val density = LocalDensity.current
    // 导航条 inset 在这里取：`asPaddingValues()` 是 @Composable，只能在组合里读，
    // 不能进 `SubcomposeLayout` 的 measure lambda。
    val bottomInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    SubcomposeLayout(modifier = modifier.fillMaxSize()) { constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)

        // 1) 量页头：无背景、无玻璃、无分隔线，只避开状态栏。
        val header = subcompose("header") {
            QuoteListHeader(
                stocks = stocks,
                ticks = quoteTicks.value,
                clock = clock,
                onOpenWatchlist = onOpenWatchlist,
                modifier = Modifier.statusBarsPadding(),
            )
        }.first().measure(loose)

        // 页头下沿再留 14dp：浮层没有底色，卡片的膜直接顶到秒表底下会像「叠在一起」。
        val headerSpace = with(density) { header.height.toDp() } + 14.dp

        // 2) 用页头真实高度组列表：静止时第一张卡落在页头下方，滚动时才穿上去。
        val body = subcompose("body") {
            if (stocks.isEmpty()) {
                Box(Modifier.fillMaxSize()) {
                    EmptyWatchlist(
                        Modifier
                            .align(Alignment.Center)
                            .padding(top = headerSpace)
                    )
                }
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(
                        start = QuoteListGutter,
                        end = QuoteListGutter,
                        top = headerSpace,
                        bottom = bottomInset + 12.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    // 出错提示是**滚动内容的第一项**，不是页头下的一条固定高度：
                    // 固定条会把列表 viewport 又推下去，且滚动时显得像页头的一部分
                    // （Flutter `_buildHints` 同一决策）。
                    //
                    // W26 + W37：**只有连续竞价才出提示条**。盘前 09:13、集合竞价、
                    // 午休、收盘后、周末，数据源本来就不给新价（返回 0 / 缺行），引擎
                    // 判「本轮有 N 只没返回行情」是事实，但不是故障——那段时间价格
                    // 本来就该静止，红条只会制造焦虑。门槛在 [FeedStatus.visibleError]。
                    hintText?.let { message ->
                        item(key = "error-hint") {
                            ErrorHint(message = message, onRetry = viewModel::reconnect)
                        }
                    }
                    // key = code@region：防 000001 沪深撞车（Flutter 同纪律）
                    itemsIndexed(stocks, key = { _, s -> s.key }) { index, stock ->
                        QuoteTileHost(
                            stock = stock,
                            viewModel = viewModel,
                            // 扫光按行错开：五张卡同时扫会被读成「一次故障」
                            sweepDelayMs = index * 60,
                            // 这只票自己市场的时段：盘前/竞价据此把「0.00%」改成「收盘」
                            session = regionSessions[stock.region] ?: session,
                            onQuoteClick = onQuoteClick,
                        )
                    }
                }
            }
        }.first().measure(constraints)

        layout(constraints.maxWidth, constraints.maxHeight) {
            body.place(0, 0)
            // 页头压在列表上：卡片从它底下穿过去，不裁不挡。
            header.place(0, 0)
        }
    }
}

/**
 * 重组探针（**仅测试用**）：生产路径默认 null —— 一次静态字段读取，不分配、不创建对象。
 *
 * `RecompositionScopeTest` 借它统计 3s 行情下各组合作用域真正执行了几次：
 * 整页 scope 不再随 tick 重组；只有页头子组合与**变价**的卡 / 详情弹层才失效。
 */
internal object RecompositionProbe {
    @Volatile
    @JvmField
    var onCompose: ((String) -> Unit)? = null
}

/**
 * 单张卡的**报价订阅边界**：只有这只票自己的报价变化时才重组这一张卡。
 *
 * 以前页面 `collectAsStateWithLifecycle(quotes)` 拿整张 Map，3s 一轮 → 整页 +
 * 30 张卡全部重组（未变价的票跟着白算 lambda / Brush / Shape）。现在每张卡按
 * 自己的 key 订阅 [QuoteListViewModel.quoteFor]：等值帧根本不发射，变化也只
 * 失效这一个 item 的组合作用域。
 */
@Composable
private fun QuoteTileHost(
    stock: StockConfig,
    viewModel: QuoteListViewModel,
    sweepDelayMs: Int,
    session: MarketSession,
    onQuoteClick: ((StockConfig) -> Unit)?,
) {
    RecompositionProbe.onCompose?.invoke("tile:" + stock.key)
    val live by remember(stock.key) { viewModel.quoteFor(stock.key) }
        .collectAsStateWithLifecycle(initialValue = viewModel.quotes.value[stock.key])
    QuoteTile(
        stock = stock,
        quote = live ?: Quote.empty(stock.code, stock.region),
        onClick = onQuoteClick?.let { cb -> { cb(stock) } },
        sweepDelayMs = sweepDelayMs,
        session = session,
    )
}

@Composable
private fun EmptyWatchlist(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = "还没有自选",
            color = GlassPalette.ink,
            fontSize = 18.sp,
            fontWeight = FontWeight.Medium,
        )
        Text(
            // 入口就是左上角太极（原来的「点右上角搜索添加」与实际按钮不符）
            text = "点左上角太极，添加你关注的股票",
            color = GlassPalette.inkSoft,
            fontSize = 13.sp,
        )
    }
}
