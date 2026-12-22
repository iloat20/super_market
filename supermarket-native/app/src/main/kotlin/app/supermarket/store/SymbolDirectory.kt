package app.supermarket.store

import app.supermarket.AppConfig
import app.supermarket.model.StockConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive

/**
 * 目录抓取器。翻页是协议的一部分，由数据源实现；本类只关心「最后一次给我全部」。
 */
fun interface SymbolFetcher {
    /** 拉取全市场「代码 + 简称」。失败抛异常。 */
    suspend fun fetch(): List<StockConfig>
}

/** 目录加载状态（sealed 表状态）。 */
sealed interface DirectoryStatus {
    data object Idle : DirectoryStatus
    data object Loading : DirectoryStatus

    /** 缓存新鲜或网络成功。 */
    data class Fresh(val count: Int) : DirectoryStatus

    /** 网络失败但退回了过期缓存。 */
    data class Stale(val count: Int, val reason: String) : DirectoryStatus

    /** 无缓存且网络失败。 */
    data class Failed(val reason: String) : DirectoryStatus
}

/**
 * 股票代码与名称的本地目录。
 *
 * 目录本身值得存在：拉一次缓存 30 天（[AppConfig.SYMBOL_CACHE_TTL]），之后搜索
 * 完全离线、零延迟。但**不该挡在搜索前面**——「离线能力」不是「搜索的前提」。
 *
 * 缓存数据格式与 Dart 版**同构**：紧凑 `[code, region, name]` 数组，
 * 外加 `savedAt` 时间戳，保证将来可读 Flutter 旧数据。
 *
 * **[ensureLoaded] 是单飞的**：冷启动预热（5s 后）与订阅弹层首次打开几乎同时
 * 触发，没有互斥时两次调用会各拉一遍 56 页（112 个请求、目录接口很容易 429）。
 *
 * @param store 键值存储（文件名应带源 id，换源后不会读到上一个源格式的缓存）
 * @param fetcher 远端目录抓取器
 * @param nowMillis 伪时钟注入（TTL / 冷却判定），默认系统时钟
 */
class SymbolDirectory(
    private val store: KeyValueStore,
    private val fetcher: SymbolFetcher,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {

    private val _items = MutableStateFlow<List<StockConfig>>(emptyList())
    val items: StateFlow<List<StockConfig>> = _items.asStateFlow()

    private val _status = MutableStateFlow<DirectoryStatus>(DirectoryStatus.Idle)
    val status: StateFlow<DirectoryStatus> = _status.asStateFlow()

    /**
     * 抓取闸门：同一时刻只允许一条加载链在跑。
     *
     * 后到的调用者排队，排到时 [ensureLoadedLocked] 的第一行会看到 `Fresh` 直接返回，
     * 所以「排队」的代价只是一次状态检查，不会二次抓取。
     */
    private val loadLock = Mutex()

    /** 最近一次抓取失败的时间（冷却期内不再打免费接口） */
    private var lastFailureAt: Long? = null

    val error: String?
        get() = when (val s = _status.value) {
            is DirectoryStatus.Stale -> s.reason
            is DirectoryStatus.Failed -> s.reason
            else -> null
        }

    val count: Int get() = _items.value.size

    /**
     * 加载目录。命中未过期缓存则不发起任何网络请求。
     *
     * 失败冷却：缓存不可用 + 源持续挂掉时，避免每次打开搜索面板都重新触发
     * 全量抓取（[AppConfig.SYMBOL_RETRY_COOLDOWN]）。
     */
    suspend fun ensureLoaded(force: Boolean = false) {
        loadLock.withLock { ensureLoadedLocked(force) }
    }

    private suspend fun ensureLoadedLocked(force: Boolean) {
        if (_status.value is DirectoryStatus.Fresh && !force) return

        val failureAt = lastFailureAt
        if (!force && failureAt != null &&
            nowMillis() - failureAt < AppConfig.SYMBOL_RETRY_COOLDOWN.inWholeMilliseconds
        ) {
            return
        }

        // 读缓存失败 ≠ 没有缓存：降级成「没有缓存」，继续走网络
        val cache: CatalogCache? = try {
            readCache()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }

        if (!force && cache != null && !isStale(cache.savedAt)) {
            _items.value = cache.items
            _status.value = DirectoryStatus.Fresh(cache.items.size)
            return
        }

        _status.value = DirectoryStatus.Loading
        try {
            val fetched = fetcher.fetch()
            if (fetched.isNotEmpty()) {
                _items.value = fetched
                _status.value = DirectoryStatus.Fresh(fetched.size)
                lastFailureAt = null
                writeCache(fetched)
                return
            }
            failWith("目录为空", cache)
        } catch (e: CancellationException) {
            throw e // 取消不是失败：不许写 Stale/Failed，也不许设冷却
        } catch (e: Throwable) {
            // 边界层必须连 Error 一起拦：解析层的 UnsupportedError 漏出去会打穿调用方
            failWith(e.message ?: "网络异常", cache)
        }
    }

    private fun failWith(reason: String, cache: CatalogCache?) {
        lastFailureAt = nowMillis()
        // 失败时退回过期缓存：能搜到旧数据，也好过整个搜索功能不可用
        if (cache != null && cache.items.isNotEmpty()) {
            _items.value = cache.items
            _status.value = DirectoryStatus.Stale(
                cache.items.size,
                "使用本地旧目录（${cache.items.size} 条），刷新失败",
            )
        } else {
            _status.value = DirectoryStatus.Failed(reason)
        }
    }

    private fun isStale(savedAt: Long): Boolean =
        nowMillis() - savedAt > AppConfig.SYMBOL_CACHE_TTL.inWholeMilliseconds

    // ==================== 搜索 ====================

    /**
     * 本地目录搜索（纯内存，零请求）。
     *
     * 排序意图：精确代码 > 代码前缀 > 名称前缀 > 名称包含。
     * 例：输入 `000001` 会先把「平安银行(深)」和「上证指数(沪)」都列出来——
     * 这正是需要显示市场标识的原因，两个市场有大量同号代码。
     */
    fun search(raw: String, limit: Int = 12): List<StockConfig> {
        val query = raw.trim()
        if (query.isEmpty() || _items.value.isEmpty()) return emptyList()
        val upper = query.uppercase()

        val exact = mutableListOf<StockConfig>()
        val codePrefix = mutableListOf<StockConfig>()
        val namePrefix = mutableListOf<StockConfig>()
        val nameContains = mutableListOf<StockConfig>()

        for (s in _items.value) {
            when {
                s.code == query -> exact.add(s)
                s.code.startsWith(query) -> codePrefix.add(s)
                s.name.startsWith(query) || s.name.startsWith(upper) -> namePrefix.add(s)
                s.name.contains(query) -> nameContains.add(s)
            }
        }
        return (exact + codePrefix + namePrefix + nameContains).take(limit)
    }

    // ==================== 缓存 ====================

    private suspend fun readCache(): CatalogCache? {
        val raw = store.read(STORAGE_KEY) ?: return null
        // 大 JSON（真实目录约 195KB）解码丢 Dispatchers.Default，避免卡住主线程/调用方
        return if (raw.length >= OFFLOAD_DECODE_BYTES) {
            withContext(Dispatchers.Default) { parseCatalog(raw) }
        } else {
            parseCatalog(raw)
        }
    }

    private suspend fun writeCache(items: List<StockConfig>) {
        // 用数组而不是对象：5200 条 × {"c":..,"n":..,"r":..} 的对象键名会多占约 60KB
        val rows = items.map { listOf(it.code, it.region, it.name) }
        val payload = buildString {
            append("{\"savedAt\":")
            append(nowMillis())
            append(",\"rows\":[")
            rows.forEachIndexed { i, row ->
                if (i > 0) append(',')
                append('[')
                row.forEachIndexed { j, field ->
                    if (j > 0) append(',')
                    append(json.encodeToString(JsonPrimitive.serializer(), JsonPrimitive(field)))
                }
                append(']')
            }
            append("]}")
        }
        store.write(STORAGE_KEY, payload)
    }

    companion object {
        /** 缓存键（带版本号） */
        const val STORAGE_KEY: String = "symbols.v1"

        /** 超过这个体积才丢 Default 调度器。真实目录约 195KB。 */
        private const val OFFLOAD_DECODE_BYTES = 64 * 1024

        private val json = Json {
            ignoreUnknownKeys = true
            isLenient = true
        }

        /**
         * 解析目录存档（纯函数，无 I/O）。
         *
         * 返回 `null` 表示存档不可用——调用方按「没有缓存」处理，
         * 绝不能把它当成「目录为空」（后者会触发一次全量重抓）。
         */
        internal fun parseCatalog(raw: String): CatalogCache? {
            val decoded = try {
                json.parseToJsonElement(raw)
            } catch (_: Throwable) {
                return null
            }
            val obj = decoded as? JsonObject ?: return null
            val savedAtPrimitive = obj["savedAt"] as? JsonPrimitive ?: return null
            val savedAt = savedAtPrimitive.content.toLongOrNull() ?: return null
            val rows = obj["rows"] as? JsonArray ?: return null

            val items = mutableListOf<StockConfig>()
            for (row in rows) {
                // 紧凑格式：[code, region, name]
                val arr = row as? JsonArray ?: continue
                if (arr.size < 3) continue
                items.add(
                    StockConfig(
                        code = arr[0].jsonPrimitive.content,
                        region = arr[1].jsonPrimitive.content,
                        name = arr[2].jsonPrimitive.content,
                    ),
                )
            }
            return CatalogCache(savedAt, items)
        }
    }
}

/** 目录缓存条目。 */
internal data class CatalogCache(val savedAt: Long, val items: List<StockConfig>)
