package app.supermarket.source

import app.supermarket.AppConfig
import app.supermarket.model.StockConfig
import app.supermarket.net.HttpGet
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.supervisorScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * 新浪全市场目录（公开接口，不需要 Key）。对应 Flutter `sina_source.dart` 的
 * `fetchSymbols` / `parseCatalogPage`，判据 1:1 照抄。
 *
 * ## 协议
 *
 * ```
 * 总数：GET Market_Center.getHQNodeStockCount?node=hs_a        → "5577"（带引号的字符串）
 * 单页：GET Market_Center.getHQNodeData?page=1&num=100&sort=symbol&asc=1&node=hs_a
 *       → [{"symbol":"sh600519","code":"600519","name":"贵州茅台",...}, ...]
 * ```
 *
 * ## 五条必须守住的判据（Flutter 侧全部实测）
 *
 * 1. **先拿总数再分批并发**：56 个请求并发打过去容易 429；按 [AppConfig.CATALOG_CONCURRENCY]
 *    分批、批间不留间隔，实测 6 路跑完 56 页 0 失败。
 * 2. **总数拿不到就退化串行**：慢，但不会漏票。目录少一半比慢严重得多
 *    （用户搜不到自己持有的票，界面只显示「没找到」）。
 * 3. **`raw` 而不是过滤后条数判到头**：`node=hs_a` 还含北交所，前 3 页全是 `bj`。
 * 4. **HTTP 200 但内容不是数组 = 无效页，必须重试**：不能当成「没有更多了」，
 *    否则目录在这里被静默截断，还会被缓存 30 天。
 * 5. **4xx / 429 不重试**：参数错或限流，重试只会更糟；5xx 才重试。
 */
class SinaCatalog(private val http: HttpGet) : SymbolCatalog {

    override val id: String get() = "sina"

    override val displayName: String get() = "新浪财经"

    override val markets: List<String> get() = listOf("SH", "SZ")

    override suspend fun fetchSymbols(): List<StockConfig> {
        val seen = LinkedHashMap<String, StockConfig>()
        val total = fetchTotal()
        if (total > 0) {
            val pages = ((total + PAGE_SIZE - 1) / PAGE_SIZE)
                .coerceIn(1, AppConfig.CATALOG_MAX_PAGES)
            collectConcurrent(pages, seen)
        } else {
            // 总数接口挂了/看不懂：串行扫到底，绝不漏票
            collectSerial(seen)
        }
        if (seen.isEmpty()) throw SymbolFetchException("目录为空")
        return seen.values.sortedBy { it.code }
    }

    // ── 并发路径 ──────────────────────────────────────────

    private suspend fun collectConcurrent(
        pages: Int,
        seen: MutableMap<String, StockConfig>,
    ) = supervisorScope {
        var next = 1
        while (next <= pages) {
            val end = minOf(next + AppConfig.CATALOG_CONCURRENCY - 1, pages)
            val batch = (next..end).toList()
            // supervisorScope + Result：一页失败**不连坐**同批其它页，
            // 失败后整批退避再串行重试一次（并发比串行容易撞 429 / 网关抖动）
            val results = batch
                .map { page ->
                    async {
                        try {
                            Result.success(fetchPage(page))
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Result.failure<CatalogPage>(e)
                        }
                    }
                }
                .awaitAll()
            val got = if (results.any { it.isFailure }) {
                delay(AppConfig.CATALOG_REQUEST_GAP.inWholeMilliseconds)
                batch.map { fetchPage(it) }
            } else {
                results.map { it.getOrThrow() }
            }
            merge(got, seen)
            next = end + 1
        }
    }

    // ── 串行兜底 ──────────────────────────────────────────

    private suspend fun collectSerial(seen: MutableMap<String, StockConfig>) {
        var page = 1
        while (true) {
            if (page > 1) delay(AppConfig.CATALOG_REQUEST_GAP.inWholeMilliseconds)
            val one = fetchPage(page)
            merge(listOf(one), seen)
            if (one.isEnd) return
            if (page >= AppConfig.CATALOG_MAX_PAGES) return
            page++
        }
    }

    private fun merge(pages: List<CatalogPage>, seen: MutableMap<String, StockConfig>) {
        for (page in pages) {
            for (item in page.items) {
                // 分页按 symbol 排序，期间有新股/退市会让页边界移动，同一条会出现在两页里
                seen.putIfAbsent(item.key, item)
            }
        }
    }

    // ── 单页 ─────────────────────────────────────────────

    private suspend fun fetchPage(page: Int): CatalogPage {
        var last: SymbolFetchException? = null
        var attempt = 0
        while (attempt < AppConfig.CATALOG_RETRIES) {
            if (attempt > 0) {
                delay(AppConfig.CATALOG_REQUEST_GAP.inWholeMilliseconds * attempt)
            }
            val response = http.get(pageUri(page), CATALOG_HEADERS)
            if (response.isRateLimited) {
                throw SymbolFetchException(
                    "目录下载被限流（全市场约 70 页），稍后重试",
                    rateLimited = true,
                )
            }
            if (!response.isOk) {
                val failure = SymbolFetchException("第 $page 页：HTTP ${response.statusCode}")
                if (response.statusCode < 500) throw failure
                last = failure
                attempt++
                continue
            }
            val parsed = parsePage(response.body.toString(Charsets.UTF_8))
            if (parsed.valid) return parsed
            last = SymbolFetchException("第 $page 页：响应不是有效目录（${response.body.size} 字节）")
            attempt++
        }
        throw last ?: SymbolFetchException("第 $page 页：多次重试仍失败")
    }

    // ── 总数 ─────────────────────────────────────────────

    private suspend fun fetchTotal(): Int = try {
        val response = http.get(countUri(), CATALOG_HEADERS)
        if (response.isOk) parseTotal(response.body) else 0
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        0 // 拿不到总数不是错误，只是少了一条快路径
    }

    companion object {
        /** 新浪每页上限 100（传 1000 也只给 100）。 */
        const val PAGE_SIZE = 100

        private const val HOST = "vip.stock.finance.sina.com.cn"

        /** 目录接口不需要 Referer（实测），但要 UA。 */
        internal val CATALOG_HEADERS: Map<String, String> = mapOf(
            "User-Agent" to "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36",
        )

        /** 目录总数（实测 190ms 返回 `"5577"`）。 */
        fun countUri(): URI = URI.create(
            "https://$HOST/quotes_service/api/json_v2.php/Market_Center.getHQNodeStockCount?node=hs_a"
        )

        /** 单页地址（纯函数，便于测试）。 */
        fun pageUri(page: Int): URI = URI.create(
            "https://$HOST/quotes_service/api/json_v2.php/Market_Center.getHQNodeData" +
                "?page=$page&num=$PAGE_SIZE&sort=symbol&asc=1&node=hs_a&symbol=&_s_r_a=page"
        )

        /**
         * 总数解析：可能是 `"5577"`（带引号）或 `5577`。看不懂一律 0（退化为串行）。
         *
         * `1e999` 这类非有限值不能 `toInt()`（会抛 Error，`catch Exception` 拦不住），
         * 用 `toIntOrNull` 直接判掉。
         */
        internal fun parseTotal(body: ByteArray): Int {
            val text = body.toString(Charsets.UTF_8).trim()
            if (text.isEmpty()) return 0
            val element = try {
                Json.parseToJsonElement(text)
            } catch (_: Exception) {
                return 0
            }
            val primitive = element as? JsonPrimitive ?: return 0
            return primitive.content.trim().toIntOrNull() ?: 0
        }

        /**
         * 解析一页目录（UTF-8 JSON）。
         *
         * 只收 `sh` / `sz` 前缀且「前缀与 code 对得上」的条目：`bj920000` 这类
         * 北交所票不支持行情，混进来只会让搜索出现一堆点不了的票。
         */
        internal fun parsePage(body: String): CatalogPage {
            if (body.isBlank()) return CatalogPage.invalid()
            val decoded = try {
                Json.parseToJsonElement(body)
            } catch (_: Exception) {
                return CatalogPage.invalid()
            }
            val rows = decoded as? JsonArray ?: return CatalogPage.invalid()
            val items = ArrayList<StockConfig>(rows.size)
            for (row in rows) {
                val obj = row as? JsonObject ?: continue
                val symbol = obj.string("symbol").lowercase()
                val code = obj.string("code").trim()
                val name = obj.string("name").trim()
                if (code.length != 6 || code.toIntOrNull() == null || name.isEmpty()) continue
                val region = when {
                    symbol.startsWith("sh") -> "SH"
                    symbol.startsWith("sz") -> "SZ"
                    else -> continue
                }
                if (symbol.substring(2) != code) continue
                items += StockConfig(code = code, name = name, region = region)
            }
            return CatalogPage.of(items, raw = rows.size)
        }

        private fun JsonObject.string(key: String): String {
            val primitive = this[key] as? JsonPrimitive ?: return ""
            return primitive.content
        }
    }
}
