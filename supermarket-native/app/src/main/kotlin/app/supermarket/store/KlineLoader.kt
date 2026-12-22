package app.supermarket.store

import app.supermarket.AppConfig
import app.supermarket.model.IntradayPoint
import app.supermarket.model.Kline
import app.supermarket.model.StockConfig
import app.supermarket.net.HttpGet
import app.supermarket.net.HttpRawResponse
import app.supermarket.source.KlineSource
import app.supermarket.source.SinaKline
import app.supermarket.source.TencentKline
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** K 线加载结果：**失败不抛**（走势图是装饰性数据，拉不到就少一块）。 */
sealed interface KlineResult<out T> {
    val data: List<T>

    /** 拉到了（可能是增量拼接的）。 */
    data class Loaded<T>(
        override val data: List<T>,
        val sourceId: String,
        val stale: Boolean = false,
    ) : KlineResult<T>

    /** 拉不到，用 [data] 里的过期缓存顶一下（可能为空）。 */
    data class Failed<T>(
        override val data: List<T>,
        val reason: String,
    ) : KlineResult<T>
}

/**
 * 走势数据加载器：主备切换 + 短期缓存 + **增量刷新**。
 *
 * 对应 Flutter `kline_loader.dart`。为什么要有这一层，而不是让 UI 直接调源：
 *
 * 1. **主备**。新浪日线不含当日、腾讯含；新浪分时靠 1 分钟线、腾讯靠 minute/query。
 *    UI 不该知道这些差异，也不该自己写「失败了换一个」。
 * 2. **缓存**。详情页在「分时 / 日 K」之间来回切是高频操作，每次都打一次外网
 *    既慢又没必要 —— 30 秒内同一请求直接复用。
 * 3. **失败不抛**。走势图是装饰性数据，拉不到就少一块，绝不能让详情页崩。
 * 4. **增量刷新**（[_tryDelta]）。日线 TTL 过期后若同源缓存还在，只拉最新
 *    [AppConfig.KLINE_DELTA_PROBE]=2 根、用锚点证明连续性再本地拼接，
 *    而不是重传 80 根。
 *
 * @param nowMillis 伪时钟注入（TTL / 墙钟回拨判定）
 */
class KlineLoader(
    private val chain: List<KlineSource> = KlineSources.chain,
    private val http: HttpGet,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {

    /** key = `<code@region|daily|N>` / `<code@region|intraday>`，value = 数据 + 过期时间。 */
    private val cache = LinkedHashMap<String, _Entry>(AppConfig.KLINE_LRU_MAX + 1, 0.75f, true)
    private val mutex = Mutex()

    /** 拉日线。[count] 是「往前翻历史」的唯一旋钮（两个源都是「给我最近 N 根」）。 */
    suspend fun loadDaily(stock: StockConfig, count: Int = DEFAULT_DAILY): KlineResult<Kline> {
        val n = count.coerceIn(1, MAX_DAILY)
        val key = "<${stock.key}|daily|$n>"
        _freshHit<Kline>(key)?.let { return it }

        // 过期条目**不删**：它正是增量拼接的基线。拿不到可用增量时全量覆盖它。
        val expired = mutex.withLock { cache[key] }
        val baseline = expired?.value as? List<*> ?: emptyList<Kline>()
        @Suppress("UNCHECKED_CAST")
        val expiredBars = baseline as List<Kline>

        // 只有同源缓存才能增量（换源字段口径不同，锚点没法比）
        _tryDelta(stock, expiredBars, expired)?.let { return _put(key, it) }

        return _fetchFull(stock, key, n, expiredBars)
    }
    /** 拉当日分时。分时数据跨日、缓存短，走简单路径（无增量）。 */
    suspend fun loadIntraday(stock: StockConfig): KlineResult<IntradayPoint> {
        val key = "<${stock.key}|intraday>"
        _freshHit<IntradayPoint>(key)?.let { return it }

        val errors = mutableListOf<String>()
        for (source in chain) {
            // 能力过滤先于 URI 构造：不支持的源**不发请求**（接口契约，见 KlineSource.supports）
            if (!source.supports(stock)) { errors += "${source.id}: 不支持该市场"; continue }
            val uri = runCatching { source.intradayUri(stock) }.getOrElse {
                errors += "${source.id}: 参数异常"; continue
            }
            val res = _safeGet(uri, source.requestHeaders())
            if (res == null) { errors += "${source.id}: 异常"; continue }
            if (res.truncated) { errors += "${source.id}: 截断"; continue }
            val points = runCatching { source.parseIntraday(res.body, stock) }.getOrElse {
                errors += "${source.id}: 解析异常(${it::class.simpleName})"; continue
            }
            if (points.isEmpty()) { errors += "${source.id}: 空"; continue }
            return _put(key, KlineResult.Loaded(points, source.id))
        }
        // 缓存里是 `List<*>`（同一个 LRU 存日线和分时两种元素），只能逐个受检转换；
        // 比 `as List<IntradayPoint>` 多一次遍历，但失败路径上元素本来就只有几十个。
        val stale = (mutex.withLock { cache[key] }?.value as? List<*>)
            ?.mapNotNull { it as? IntradayPoint }
            ?: emptyList()
        return KlineResult.Failed(stale, errors.joinToString())
    }

    // ── 增量 ──────────────────────────────────────────────

    /**
     * 日线 TTL 过期后只拉最新 2 根，用**倒数第二根**当锚点证明连续性，
     * 然后本地拼接。锚点对不上（缺口 / 复权重算）→ 返回 null 回退全量。
     */
    private suspend fun _tryDelta(
        stock: StockConfig,
        cached: List<Kline>,
        entry: _Entry?,
    ): KlineResult.Loaded<Kline>? {
        if (cached.isEmpty() || entry == null) return null
        if (entry.sourceId == null) return null

        val source = chain.firstOrNull { it.id == entry.sourceId } ?: return null
        val probe = AppConfig.KLINE_DELTA_PROBE
        val res = runCatching { _safeGet(source.dailyUri(stock, probe), source.requestHeaders()) }
            .getOrNull() ?: return null
        if (res.truncated) return null

        val fresh = runCatching { source.parseDaily(res.body, stock) }.getOrNull() ?: return null
        // 根数不对 / 解析为空 → 回退全量
        if (fresh.size < probe) return null

        // 锚点：**倒数第二根**必须和缓存最后一根逐字段相等
        val anchor = fresh[fresh.size - 2]
        val last = cached.last()
        val same =
            anchor.time == last.time &&
                anchor.open == last.open &&
                anchor.close == last.close &&
                anchor.high == last.high &&
                anchor.low == last.low
        if (!same) return null

        // 拼接：缓存 + 最后一根新的（复权重算时最后一根可能也变了）
        val merged = cached.dropLast(1) + fresh.last()
        return KlineResult.Loaded(merged, source.id)
    }

    // ── 全量主备 ──────────────────────────────────────────

    private suspend fun _fetchFull(
        stock: StockConfig,
        key: String,
        n: Int,
        stale: List<Kline>,
    ): KlineResult<Kline> {
        val errors = mutableListOf<String>()
        for (source in chain) {
            // 能力过滤先于 URI 构造：不支持的源**不发请求**（接口契约，见 KlineSource.supports）
            if (!source.supports(stock)) { errors += "${source.id}: 不支持该市场"; continue }
            // W20：URI 构造 / 解析也必须受控。真机崩溃就是从这里漏出去的 ——
            // 网络请求在 IO 线程，但 parseDaily 回到主线程跑，解析一抛就是闪退。
            val uri = runCatching { source.dailyUri(stock, n) }.getOrElse {
                errors += "${source.id}: 参数异常"; continue
            }
            val res = _safeGet(uri, source.requestHeaders())
            if (res == null) { errors += "${source.id}: 异常"; continue }
            if (res.truncated) { errors += "${source.id}: 截断"; continue }
            val bars = runCatching { source.parseDaily(res.body, stock) }.getOrElse {
                errors += "${source.id}: 解析异常(${it::class.simpleName})"; continue
            }
            if (bars.isEmpty()) { errors += "${source.id}: 空"; continue }
            return _put(key, KlineResult.Loaded(bars, source.id))
        }
        return KlineResult.Failed(stale, errors.joinToString())
    }

    // ── 缓存 ──────────────────────────────────────────────

    private suspend inline fun <reified T> _freshHit(key: String): KlineResult<T>? {
        val e = mutex.withLock { cache[key] } ?: return null
        if (!e.isFresh(nowMillis())) return null
        @Suppress("UNCHECKED_CAST")
        val v = e.value as? List<T> ?: return null
        return KlineResult.Loaded(v, e.sourceId ?: "cache", stale = false)
    }

    private suspend fun <T> _put(key: String, r: KlineResult.Loaded<T>): KlineResult<T> {
        mutex.withLock {
            cache[key] = _Entry(
                value = r.data,
                sourceId = r.sourceId,
                savedAt = nowMillis(),
            )
            // LRU：LinkedHashMap accessOrder=true，超了删最老的
            while (cache.size > AppConfig.KLINE_LRU_MAX) {
                val oldest = cache.keys.firstOrNull() ?: break
                cache.remove(oldest)
            }
        }
        return r
    }

    private suspend fun _safeGet(uri: java.net.URI, headers: Map<String, String>): HttpRawResponse? =
        runCatching { http.get(uri, headers) }.getOrNull()

    /** 缓存条目。[sourceId] 用于增量同源校验；墙钟回拨时判过期。 */
    private class _Entry(
        val value: Any,
        val sourceId: String?,
        val savedAt: Long,
    ) {
        fun isFresh(now: Long): Boolean {
            // 墙钟回拨：现在比存的时候还早，一律判过期
            if (now < savedAt) return false
            return now - savedAt <= AppConfig.KLINE_CACHE_TTL.inWholeMilliseconds
        }
    }

    companion object {
        const val DEFAULT_DAILY = 80
        const val MAX_DAILY = 200
    }
}

/** K 线源注册表（对应 Flutter `kline_sources.dart`）。 */
object KlineSources {
    /** 主备链：新浪（主）→ 腾讯（备）。顺序有意义，见 `Sources`。 */
    val chain: List<KlineSource> = listOf(SinaKline, TencentKline)
}
