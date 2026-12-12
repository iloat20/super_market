package app.supermarket.source

import app.supermarket.model.StockConfig

/**
 * 代码目录拉取失败。
 *
 * 目录是**唯一**会连续发很多请求的地方（全市场约 56 页），被限流和「参数写错」
 * 必须能区分：前者等一会儿再来，后者等多久都没用。用 [rateLimited] 表达，
 * 不让调用方去做字符串匹配。
 */
class SymbolFetchException(
    message: String,
    val rateLimited: Boolean = false,
) : Exception(message)

/**
 * 目录的一页。
 *
 * [raw] 是**过滤前**的条数：「这一页被我过滤空了」和「服务端没有更多了」是
 * 两件完全不同的事 —— 新浪 `node=hs_a` 按字母序排，`bj` 在 `sh`/`sz` 前面，
 * 所以第 1~3 页**全是北交所**（实测）。按「过滤后为空」判到头，目录会直接
 * 停在第一页拿到 0 条。
 */
class CatalogPage private constructor(
    val items: List<StockConfig>,
    val raw: Int,
    val valid: Boolean,
) {
    /** 服务端真的没有更多数据（而不是「这页全被过滤了」或「这页没读到」）。 */
    val isEnd: Boolean get() = valid && raw == 0

    companion object {
        fun of(items: List<StockConfig>, raw: Int): CatalogPage =
            CatalogPage(items = items, raw = raw, valid = true)

        fun empty(): CatalogPage = CatalogPage(emptyList(), 0, true)

        /** 响应无法解析（网关返回 HTML / `null` / 结构变了）：应当重试，**不是**到头。 */
        fun invalid(): CatalogPage = CatalogPage(emptyList(), 0, false)
    }
}

/**
 * 数据源的「身份 + 代码目录」能力（与传输方式无关）。
 *
 * 只留一个 [fetchSymbols]，而不是「给个 URI + 自己解析」：翻页是协议的一部分，
 * 由知道协议的源负责；调用方（`SymbolDirectory`）只关心「最后一次给我全部」。
 */
interface SymbolCatalog {
    /** 唯一标识（日志 tag / 缓存文件名用；换源后不该读到上个源格式的目录） */
    val id: String

    /** 界面上的来源名 */
    val displayName: String

    /** 覆盖的市场（SH / SZ） */
    val markets: List<String>

    /** 拉取全市场「代码 + 简称」。失败抛 [SymbolFetchException]。 */
    suspend fun fetchSymbols(): List<StockConfig>
}
