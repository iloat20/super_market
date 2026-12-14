package app.supermarket.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.supermarket.AppConfig
import app.supermarket.feed.FeedStatus
import app.supermarket.feed.PollingEngine
import app.supermarket.model.Quote
import app.supermarket.model.StockConfig
import app.supermarket.store.KlineLoader
import app.supermarket.store.SymbolDirectory
import app.supermarket.store.WatchlistRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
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
) : ViewModel() {

    private val _stocks = MutableStateFlow<List<StockConfig>>(emptyList())
    val stocks: StateFlow<List<StockConfig>> = _stocks.asStateFlow()

    val quotes: StateFlow<Map<String, Quote>> = engine.quotes

    /**
     * 行情通道状态：UI 只取 [FeedStatus.lastError] 决定要不要出提示条。
     *
     * 不透传「连接中/已连接」——状态灯已按产品要求删掉；只有**真的出错**
     * （源全挂、配置错、或有标的没更新）才需要打扰用户。
     */
    val status: StateFlow<FeedStatus> = engine.status

    init {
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
    }

    fun onResume() {
        engine.resume()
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
