package app.supermarket.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.supermarket.AppConfig
import app.supermarket.model.StockConfig
import app.supermarket.net.HttpGet
import app.supermarket.source.SymbolSearch
import app.supermarket.store.SymbolDirectory
import app.supermarket.store.WatchlistRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * 订阅管理弹层的状态机：草稿列表 + 搜索（250ms 防抖 + 序号丢弃过期响应）。
 *
 * 与 Flutter `_WatchlistSheetState` 同语义，但状态收成一个 [WatchlistUiState]
 * 的不可变快照；HTTP / 目录 / 存档都从构造注入，弹层本身不碰数据层。
 *
 * **弹层不直接改存档**：所有增删只改草稿，点「完成」才 `save`（用户取消 = 零改动）。
 */
@HiltViewModel
class WatchlistSheetViewModel @Inject constructor(
    private val watchlist: WatchlistRepository,
    private val directory: SymbolDirectory,
    private val suggest: SymbolSearch,
    private val http: HttpGet,
) : ViewModel() {

    private val _state = MutableStateFlow(WatchlistUiState())
    val state: StateFlow<WatchlistUiState> = _state.asStateFlow()

    /** 远端结果（只有 `remoteFor == 当前关键词` 时才允许参与合并） */
    private var remote: List<StockConfig> = emptyList()
    private var remoteFor: String = ""

    private var debounceJob: Job? = null

    /**
     * 请求序号：只认最后一次输入的结果。
     *
     * 防抖之后仍可能有两个请求同时在飞（打完立刻回车、网络一快一慢）。
     * 发新请求前先 ++，回调时对不上就整批丢弃——比「假设响应有序」可靠。
     */
    private var requestSeq = 0

    private var directoryRequested = false

    /**
     * 打开弹层：用当前订阅重置草稿，清空搜索。
     *
     * 弹层每次重新打开都必须重新 seed（ViewModel 是 Activity 作用域，会跨次复用）。
     */
    fun start(initial: List<StockConfig>) {
        debounceJob?.cancel()
        requestSeq++
        remote = emptyList()
        remoteFor = ""
        _state.value = WatchlistUiState(draft = initial)
        if (!directoryRequested) {
            directoryRequested = true
            viewModelScope.launch {
                // 目录只负责「没网也能搜」，绝不挡输入（Flutter 的教训：等它 = 68 秒）
                directory.ensureLoaded()
                refreshResults()
            }
        }
    }

    fun onQueryChange(raw: String) {
        val query = raw.trim()
        debounceJob?.cancel()
        requestSeq++

        if (query.isEmpty()) {
            remote = emptyList()
            remoteFor = ""
            _state.update {
                it.copy(
                    query = raw,
                    results = emptyList(),
                    searching = false,
                    searchError = null,
                    hint = null,
                    canAddByCode = false,
                )
            }
            return
        }

        // 关键词变了就把上一批远端结果丢掉，避免显示「上一次搜索」的答案
        if (remoteFor != query) {
            remote = emptyList()
            remoteFor = ""
        }
        _state.update {
            val results = mergeResults(query)
            it.copy(
                query = raw,
                results = results,
                searching = true,
                searchError = null,
                hint = null,
                canAddByCode = WatchlistSheetLogic.canAddByCode(query, results),
            )
        }
        debounceJob = viewModelScope.launch {
            delay(AppConfig.SEARCH_DEBOUNCE.inWholeMilliseconds)
            search(query)
        }
    }

    private suspend fun search(query: String) {
        val seq = ++requestSeq
        val items: List<StockConfig>? = try {
            val response = http.get(suggest.suggestUri(query), suggest.requestHeaders())
            if (response.isOk) suggest.parse(response.body) else null
        } catch (e: CancellationException) {
            throw e // 取消不是失败：换关键词时这次请求必须真的停，不能吞掉继续跑
        } catch (_: Exception) {
            null // 断网 / 超时 / 解析炸：统一算「这次没搜到」，与「零结果」分开报
        }
        if (seq != requestSeq) return // 已经有更新的一次输入，这次结果作废

        remote = items ?: emptyList()
        remoteFor = if (items != null) query else ""
        _state.update {
            val results = mergeResults(query)
            it.copy(
                searching = false,
                results = results,
                searchError = if (items == null) SEARCH_UNAVAILABLE else null,
                canAddByCode = WatchlistSheetLogic.canAddByCode(query, results),
            )
        }
    }

    fun add(stock: StockConfig) {
        when (val edit = WatchlistSheetLogic.add(_state.value.draft, stock, _state.value.quota)) {
            is WatchlistEdit.Added -> {
                debounceJob?.cancel()
                requestSeq++
                remote = emptyList()
                remoteFor = ""
                _state.update {
                    it.copy(
                        draft = edit.stocks,
                        query = "",
                        results = emptyList(),
                        searching = false,
                        searchError = null,
                        hint = null,
                        canAddByCode = false,
                    )
                }
            }
            is WatchlistEdit.Rejected -> _state.update { it.copy(hint = edit.reason) }
            is WatchlistEdit.Removed -> Unit
        }
    }

    fun addByCode() {
        val code = _state.value.query.trim()
        val stock = WatchlistSheetLogic.addByCode(code)
        if (stock == null) {
            _state.update {
                it.copy(hint = "无法识别代码 $code：A 股 6 位、港股 5 位数字，北交所暂不支持")
            }
            return
        }
        add(stock)
    }

    fun remove(stock: StockConfig) {
        when (val edit = WatchlistSheetLogic.remove(_state.value.draft, stock)) {
            is WatchlistEdit.Removed -> _state.update { it.copy(draft = edit.stocks, hint = null) }
            is WatchlistEdit.Rejected -> _state.update { it.copy(hint = edit.reason) }
            is WatchlistEdit.Added -> Unit
        }
    }

    /**
     * 拖动排序：只改草稿顺序，不碰存档（与其他编辑一样点「完成」才落盘）。
     * [from] / [to] 是当前草稿下标；越界或原地不动直接忽略。
     */
    fun move(from: Int, to: Int) {
        val draft = _state.value.draft
        val moved = WatchlistSheetLogic.move(draft, from, to)
        if (moved === draft) return
        _state.update { it.copy(draft = moved, hint = null) }
    }

    /** 落盘。成功才关弹层；失败留在原地并把原因写进提示（改动只在本次有效）。 */
    fun commit(onSaved: () -> Unit) {
        if (_state.value.submitting) return
        val draft = _state.value.draft
        viewModelScope.launch {
            _state.update { it.copy(submitting = true) }
            val ok = watchlist.save(draft)
            _state.update {
                it.copy(submitting = false, hint = if (ok) null else "保存失败，改动没落盘")
            }
            if (ok) onSaved()
        }
    }

    private fun mergeResults(query: String): List<StockConfig> =
        WatchlistSheetLogic.merge(
            query = query,
            local = if (query.isEmpty()) emptyList() else directory.search(query),
            remote = remote,
            remoteFor = remoteFor,
        )

    /** 目录到位（或换了一份）后，用同一个关键词重算一次。 */
    private fun refreshResults() {
        val query = _state.value.query.trim()
        if (query.isEmpty()) return
        _state.update {
            val results = mergeResults(query)
            it.copy(results = results, canAddByCode = WatchlistSheetLogic.canAddByCode(query, results))
        }
    }

    private companion object {
        const val SEARCH_UNAVAILABLE = "搜索服务暂时不可用"
    }
}
