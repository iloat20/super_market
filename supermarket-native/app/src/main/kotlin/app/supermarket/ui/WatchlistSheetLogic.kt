package app.supermarket.ui

import app.supermarket.AppConfig
import app.supermarket.model.StockConfig
import app.supermarket.store.WatchlistRepository

/**
 * 订阅管理弹层的**只读状态**。UI 只渲染它；所有规则在 [WatchlistSheetLogic]。
 *
 * 为什么不把搜索结果直接塞进 UI：`remote` 里存的是「上一次关键词」的答案，
 * 必须靠 `remoteFor` 对齐，否则「搜 6005 却列出 600 的股票」——列表看起来
 * 完全正常，只是错的（Flutter 版踩过）。
 */
data class WatchlistUiState(
    val draft: List<StockConfig> = emptyList(),
    val query: String = "",
    val results: List<StockConfig> = emptyList(),
    val searching: Boolean = false,
    val searchError: String? = null,
    val hint: String? = null,
    val canAddByCode: Boolean = false,
    val quota: Int = AppConfig.PUBLIC_SOURCE_MAX_STOCKS,
    val submitting: Boolean = false,
) {
    val full: Boolean get() = draft.size >= quota

    /**
     * 空结果文案：**搜索中 / 失败 / 真的没有**必须分开（Flutter 同纪律）。
     * 合成一句「没找到」，断网时用户会以为这只股票不存在。
     */
    val emptyHint: String
        get() = when {
            searching -> "搜索中…"
            searchError != null -> "$searchError，检查网络后重试"
            else -> "没找到「$query」"
        }
}

/** 一次编辑的结果。提示语的措辞留给 UI，逻辑只负责「能不能改」。 */
sealed interface WatchlistEdit {
    data class Added(val stocks: List<StockConfig>) : WatchlistEdit
    data class Removed(val stocks: List<StockConfig>) : WatchlistEdit
    data class Rejected(val reason: String) : WatchlistEdit
}

/**
 * 订阅管理的纯规则（无 Compose、无 IO，可 JVM 单测）。
 *
 * 判重一律用**身份键** `code@region`，不用 `StockConfig ==`：名称会漂移
 * （公司更名、搜索源与目录源不同步），按名称判重会把同一只票加成两张同价卡。
 */
object WatchlistSheetLogic {

    /** 搜索结果只展示 12 条（Flutter 同值；远端一次给 20，多出来只用于去重）。 */
    const val MAX_RESULTS = 12

    /**
     * 本地目录优先、远端独有的追加在后面。
     *
     * 本地优先的理由：目录按代码排序且离线可用；远端是「联想」语义，排序不按
     * 代码。合并后仍以精准匹配开头。
     *
     * @param remoteFor 这批远端结果对应的关键词；与 [query] 不一致时**一条都不用**
     */
    fun merge(
        query: String,
        local: List<StockConfig>,
        remote: List<StockConfig>,
        remoteFor: String,
        limit: Int = MAX_RESULTS,
    ): List<StockConfig> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        val merged = local.toMutableList()
        val keys = merged.mapTo(mutableSetOf()) { it.key }
        if (remoteFor == q) {
            for (stock in remote) {
                if (keys.add(stock.key)) merged += stock
            }
        }
        return merged.take(limit).toList()
    }

    /**
     * 纯代码可以直接手输添加（A 股 6 位 / 港股 5 位），但两条例外：
     * 结果里已有同代码时不显示（那是重复）；**推不出市场的不显示**
     * （美股字母代码 `AAPL` 是合法代码但缺交易所，只能走搜索，否则加进来是三个 `--`）。
     */
    fun canAddByCode(query: String, results: List<StockConfig>): Boolean {
        val q = query.trim()
        return addByCode(q) != null && results.none { it.code == q }
    }

    fun add(
        stocks: List<StockConfig>,
        stock: StockConfig,
        quota: Int = AppConfig.PUBLIC_SOURCE_MAX_STOCKS,
    ): WatchlistEdit = when {
        stocks.any { it.key == stock.key } -> WatchlistEdit.Rejected("${stock.name} 已经在订阅列表里了")
        stocks.size >= quota -> WatchlistEdit.Rejected("最多 $quota 只，先删一只再加")
        else -> WatchlistEdit.Added(stocks + stock)
    }

    fun remove(stocks: List<StockConfig>, stock: StockConfig): WatchlistEdit =
        if (stocks.size <= 1) {
            WatchlistEdit.Rejected("至少保留 1 只，否则界面会是空的")
        } else {
            WatchlistEdit.Removed(stocks.filterNot { it.key == stock.key })
        }

    /**
     * 拖动排序：把下标 [from] 的那只挪到最终下标 [to]（挪完后它就在 [to] 上）。
     *
     * 越界 / 原地 / 空列表都原样返回**同一个列表实例**（VM 用引用判等跳过无效更新，
     * 拖动时每帧都会调用）。只改草稿顺序——存档顺序就是列表展示顺序，点「完成」才落盘。
     */
    fun move(stocks: List<StockConfig>, from: Int, to: Int): List<StockConfig> {
        if (from !in stocks.indices) return stocks
        val dest = to.coerceIn(0, stocks.lastIndex)
        if (dest == from) return stocks
        val next = stocks.toMutableList()
        val moved = next.removeAt(from)
        next.add(dest, moved)
        return next
    }

    /**
     * 直接输代码时按前缀推市场。识别不了返回 null（北交所 / B 股 / 美股字母代码
     * 都不支持手输——美股必须带交易所，只能走搜索）。
     */
    fun addByCode(code: String): StockConfig? {
        val trimmed = code.trim()
        val region = WatchlistRepository.regionForCode(trimmed) ?: return null
        return StockConfig(code = trimmed, name = trimmed, region = region)
    }
}
