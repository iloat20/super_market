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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import app.supermarket.common.SystemBeijingClock
import app.supermarket.feed.visibleError
import app.supermarket.glass.GlassPalette
import app.supermarket.model.Quote
import app.supermarket.model.StockConfig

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
    val stocks by viewModel.stocks.collectAsStateWithLifecycle()
    val quotes by viewModel.quotes.collectAsStateWithLifecycle()
    val status by viewModel.status.collectAsStateWithLifecycle()
    val lifecycleOwner = LocalLifecycleOwner.current

    // 行情到达计数：太极每 +1 转一格。
    // 用 StateFlow 的去重能力：价格没变 → 同一个 map → 不发射 → 不转一格
    // （收盘 60s 宽限内快照还会来几帧，但价格不变 → 太极不动）。
    var quoteTicks by remember { mutableIntStateOf(0) }
    LaunchedEffect(quotes) {
        if (quotes.isNotEmpty()) quoteTicks++
    }

    // 竞价时段判定：与页头角标同一口径（订阅市场并集），30s 刷新一次。
    val regions = remember(stocks) { stocks.map { it.region }.distinct() }
    val session = rememberSession(clock, regions, refresh = true)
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
                ticks = quoteTicks,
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
                        start = 16.dp,
                        end = 16.dp,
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
                    // W26：**集合竞价（09:15–09:30）不出提示条**。竞价时段数据源
                    // 常常还没给出开盘参考价（返回 0 / 缺行），引擎会判成「本轮有 N 只
                    // 没返回行情」，用户看到的就是一条红色「错误」——但它不是故障，
                    // 是撮合还没成交。价格此时本来就是静止的，提示条只会制造焦虑。
                    hintText?.let { message ->
                        item(key = "error-hint") {
                            ErrorHint(message = message, onRetry = viewModel::reconnect)
                        }
                    }
                    // key = code@region：防 000001 沪深撞车（Flutter 同纪律）
                    itemsIndexed(stocks, key = { _, s -> s.key }) { index, stock ->
                        QuoteTile(
                            stock = stock,
                            quote = quotes[stock.key] ?: Quote.empty(stock.code, stock.region),
                            onClick = onQuoteClick?.let { { it(stock) } },
                            // 扫光按行错开：五张卡同时扫会被读成「一次故障」
                            sweepDelayMs = index * 60,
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
