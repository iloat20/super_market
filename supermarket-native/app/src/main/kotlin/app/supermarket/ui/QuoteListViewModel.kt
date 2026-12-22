package app.supermarket.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.supermarket.AppConfig
import app.supermarket.feed.FeedStatus
import app.supermarket.feed.PollingEngine
import app.supermarket.model.Quote
import app.supermarket.model.StockConfig
import app.supermarket.store.HolidayRepository
import app.supermarket.store.KlineLoader
import app.supermarket.store.SymbolDirectory
import app.supermarket.store.WatchlistRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * 列表页 ViewModel：订阅列表 + 报价流 + 轮询生命周期。
 *
 * 对应 Flutter `_QuoteListPageState` 的职责，但状态用 `StateFlow` 承载
 * （不是 `ValueNotifier`）。**只在前台**：[onPause] 停轮询，[onResume] 立即补一轮。
 */
@HiltViewModel
class QuoteListViewModel @Inject constructor(
    private val watchlist: WatchlistRepository,
    private val engine: PollingEngine,
    private val directory: SymbolDirectory,
    /**
     * 走势加载器：**与 DI 同一个单例**。
     *
     * 以前 `MainActivity` 里 `remember { KlineLoader(http = OkHttpGet()) }` 自己又建了
     * 一个：Hilt 提供的那个从没被用过，而每次 Activity 重建都换一份空 LRU 缓存
     * （30s TTL 形同虚设，弹层切股票会重复拉同一份日线）。
     */
    val klineLoader: KlineLoader,
    /**
     * 节假日日历自动更新器（F7）。**可空**：生产由 Hilt 注入（`AppModule`），
     * 既有直接构造 VM 的单测不传 → 为 null，不触发任何节假日网络/存储行为。
     *
     * 触发时机：冷启动 [init] 与每次回前台 [onResume]，各非阻塞地调一次
     * `ensureFresh()`；仓库内部单飞 + 冷却，已覆盖（内置表/缓存/规则）时零请求。
     */
    private val holidays: HolidayRepository? = null,
) : ViewModel() {

    private val _stocks = MutableStateFlow<List<StockConfig>>(emptyList())
    val stocks: StateFlow<List<StockConfig>> = _stocks.asStateFlow()

    val quotes: StateFlow<Map<String, Quote>> = engine.quotes

    private val _quoteTicks = MutableStateFlow(0)

    /**
     * 行情到达计数（只数非空、去重后的帧）：页头太极每 +1 转一格。
     *
     * 以前在页面里 `LaunchedEffect(quotes)` 侧算——页面因此订阅了整张报价 Map。
     * 现在计数在 VM 里维护，页头只读这个 Int。
     */
    val quoteTicks: StateFlow<Int> = _quoteTicks.asStateFlow()

    /**
     * 单只标的的报价流：只在**这只票**的报价变化时发射（`StateFlow` 已按等值去重）。
     *
     * 列表卡与详情弹层各自订阅自己的 key：3s tick 不再让整页 / 整棵树重组，
     * 未变价的票直接跳过。
     */
    fun quoteFor(key: String): Flow<Quote?> = quotes.map { it[key] }.distinctUntilChanged()

    /**
     * 行情通道状态：UI 只取 [FeedStatus.lastError] 决定要不要出提示条。
     *
     * 不透传「连接中/已连接」——状态灯已按产品要求删掉；只有**真的出错**
     * （源全挂、配置错、或有标的没更新）才需要打扰用户。
     */
    val status: StateFlow<FeedStatus> = engine.status

    init {
        // 太极计数：StateFlow 已按等值去重，价格没变 → 同一个 map → 不发射 → 不转一格
        // （收盘 60s 宽限内快照还会来几帧，但价格不变 → 太极不动）。
        engine.quotes.onEach { if (it.isNotEmpty()) _quoteTicks.update { n -> n + 1 } }
            .launchIn(viewModelScope)
        // 启动即读存档（W8 修：此前没人调用 load()，冷启动永远是空列表）。
        // 放在收集之前：load 完成后 StateFlow 会把当前值回放给下面的收集者。
        viewModelScope.launch { watchlist.load() }

        // 后台预热全市场目录（30 天缓存、约 56 页）：等首屏两轮报价落定再打，
        // 不在冷启动的第一秒和轮询抢带宽。失败不影响任何功能（搜索仍走联想）。
        viewModelScope.launch {
            delay(AppConfig.CATALOG_WARMUP_DELAY.inWholeMilliseconds)
            directory.ensureLoaded()
        }

        // 订阅列表变化 → 重启轮询（按当前订阅过滤，Flutter `_applyQuotes` 纪律）
        watchlist.stocks
            .onEach { list ->
                if (list != _stocks.value) {
                    _stocks.value = list
                    engine.updateStocks(list)
                }
            }
            .launchIn(viewModelScope)

        // 节假日日历（F7）：内置表只写到 2027；启动即非阻塞检查缺失年份，
        // 缓存命中 / 已覆盖时零请求，失败走冷却（不崩、不挡首屏）。
        holidays?.let { repo -> viewModelScope.launch { repo.ensureFresh() } }
    }

    fun onResume() {
        engine.resume()
        // 回前台再检查一次：跨过 0 点/跨年，或上次失败冷却已过（仓库内部单飞 + 冷却兜住）
        holidays?.let { repo -> viewModelScope.launch { repo.ensureFresh() } }
    }

    fun onPause() {
        engine.pause()
    }

    /** 「重试」：唤醒轮询立即拉一轮（不等当前退避间隔走完）。 */
    fun reconnect() {
        engine.reconnectNow()
    }

    override fun onCleared() {
        engine.pause()
        super.onCleared()
    }
}
