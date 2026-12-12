package app.supermarket.net

import app.supermarket.AppConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.Buffer
import okio.BufferedSource
import java.io.IOException
import java.net.URI
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * 一次 HTTP GET 的**原始字节**结果。
 *
 * 为什么是 `ByteArray` 不是 `String`：解码成 String 的那一步本身就带着字符集
 * 假设。新浪 / 腾讯的行情是 **GBK**，用 UTF-8 解会抛异常；用 latin1 解又让汉字
 * 变乱码。**只有原始字节是不带假设的**，由知道协议的那一层决定怎么读。
 */
class HttpRawResponse(
    val statusCode: Int,
    val body: ByteArray,
    val truncated: Boolean = false,
) {
    /** 能否安全交给解析层：HTTP 2xx 且未截断。 */
    val isOk: Boolean
        get() = !truncated && statusCode in 200..299

    /** 免费档限流（仅看状态码；完整判定见 [isRateLimited]）。 */
    val isRateLimited: Boolean
        get() = statusCode == 429

    val byteLength: Int
        get() = body.size

    /** 日志 / 界面用的一句失败原因。截断时 statusCode 仍是 200，不能只写「HTTP 200」。 */
    val failureLabel: String
        get() = if (truncated) {
            "响应超过 ${AppConfig.MAX_RAW_BYTES / 1024}KB 被截断"
        } else {
            "HTTP $statusCode"
        }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is HttpRawResponse) return false
        return statusCode == other.statusCode &&
            truncated == other.truncated &&
            body.contentEquals(other.body)
    }

    override fun hashCode(): Int {
        var result = statusCode
        result = 31 * result + body.contentHashCode()
        result = 31 * result + truncated.hashCode()
        return result
    }

    override fun toString(): String =
        "HttpRawResponse(statusCode=$statusCode, byteLength=$byteLength, truncated=$truncated)"
}

/**
 * 可注入的 GET。签名保持极简：测试里塞假实现即可，不碰真实网络。
 */
fun interface HttpGet {
    suspend fun get(url: URI, headers: Map<String, String>): HttpRawResponse
}

/**
 * 传输层协议闸门：**只允许 https**。
 *
 * scheme 写错属于**编码错误**（配置错误），不计失败、不切源、不退避。
 * 抛 [IllegalArgumentException] 而不是返回 null：调用方写错 scheme 要当场炸。
 */
fun requireHttps(uri: URI): URI {
    require(uri.scheme.equals("https", ignoreCase = true)) {
        "只允许 https：明文或非 TLS 的 scheme 一律拒绝（见 requireHttps 的说明）"
    }
    return uri
}

/**
 * 限流判定：429 / 502 状态码，或 body 文本含限流文案。
 *
 * iTick 式错误体多包一层字符串：
 * `{"error_msg":"{\"code\":429,\"msg\":\"request limit exceeded\"}"}`——
 * 顶层 `jsonDecode` 拿不到 code/msg，统一按 ISO-8859-1 文本判（逐字节透传，与 GBK 兼容）。
 */
fun isRateLimited(statusCode: Int, body: ByteArray): Boolean {
    if (statusCode == 429 || statusCode == 502) return true
    return body.toString(Charsets.ISO_8859_1).contains("request limit exceeded")
}

// ── 共享连接池（与 Dart 版 `rest_client.dart` 同语义） ────────────

private val clientLock = Any()
private var sharedClient: OkHttpClient? = null
private var sharedClientDirty = false
private val sharedClientInFlight = AtomicInteger(0)

/**
 * 只在「标脏了 + 没有在途请求」时丢弃坏池。有人在用就留到下一次空闲的新请求——
 * 立即强制关闭会把并发在途的好请求一起击落（目录 6 并发抓取时一个坏请求
 * 会放大成一批失败）。
 */
private fun rebuildSharedClientIfIdle() {
    synchronized(clientLock) {
        if (!sharedClientDirty || sharedClientInFlight.get() > 0) return
        sharedClient?.connectionPool?.evictAll()
        sharedClient = null
        sharedClientDirty = false
    }
}

private fun buildClient(): OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(AppConfig.REST_TIMEOUT.inWholeMilliseconds, TimeUnit.MILLISECONDS)
    .readTimeout(AppConfig.REST_TIMEOUT.inWholeMilliseconds, TimeUnit.MILLISECONDS)
    .writeTimeout(AppConfig.REST_TIMEOUT.inWholeMilliseconds, TimeUnit.MILLISECONDS)
    // 空闲 15s 就回收：轮询间隔 3s，正常情况下连接一直是热的；
    // 切后台几分钟回来时连接早该换了，别拿一条很可能已死的。
    .connectionPool(
        ConnectionPool(
            AppConfig.HTTP_MAX_PER_HOST,
            AppConfig.HTTP_IDLE_TIMEOUT.inWholeMilliseconds,
            TimeUnit.MILLISECONDS,
        ),
    )
    // 与 AppConfig 目录并发（6）留一点余量
    .dispatcher(Dispatcher().apply { maxRequestsPerHost = AppConfig.HTTP_MAX_PER_HOST })
    // 关掉 Dart 关不掉的 https→http 降级缺口：不跟随任何重定向
    .followRedirects(false)
    .followSslRedirects(false)
    .build()

private fun sharedOrNew(): OkHttpClient {
    synchronized(clientLock) {
        return sharedClient ?: buildClient().also { sharedClient = it }
    }
}

/** 丢掉当前连接池，下次请求重新建连（测试用：立即清场）。 */
fun resetSharedHttpClient() {
    synchronized(clientLock) {
        sharedClientDirty = false
        sharedClient?.connectionPool?.evictAll()
        sharedClient = null
    }
}

/**
 * OkHttp 字节级 GET 默认实现。
 *
 * 构造参数 [fixedClient] 仅供测试注入自定义 TLS / 超时的客户端；
 * 生产路径用无参构造，走共享连接池。
 */
class OkHttpGet internal constructor(
    private val fixedClient: OkHttpClient? = null,
) : HttpGet {

    constructor() : this(null)

    override suspend fun get(url: URI, headers: Map<String, String>): HttpRawResponse {
        // 闸门放在 try 之前：scheme 写错是编码错误，不该被当成可重试的网络失败
        val target = requireHttps(url)

        val useShared = fixedClient == null
        if (useShared) {
            rebuildSharedClientIfIdle()
            sharedClientInFlight.incrementAndGet()
        }
        val client = fixedClient ?: sharedOrNew()

        try {
            return withContext(Dispatchers.IO) {
                val request = Request.Builder()
                    .url(target.toString())
                    // 不能写 `application/json`（新浪会当成浏览器以外的调用方），`*/*` 最安全
                    .header("Accept", "*/*")
                    .apply { headers.forEach { (k, v) -> header(k, v) } }
                    .get()
                    .build()

                client.newCall(request).execute().use { response ->
                    val (bytes, truncated) = response.body.source().readCapped(AppConfig.MAX_RAW_BYTES)
                    HttpRawResponse(response.code, bytes, truncated)
                }
            }
        } catch (e: Exception) {
            if (useShared) {
                synchronized(clientLock) {
                    sharedClientDirty = true
                }
            }
            throw e
        } finally {
            if (useShared) {
                sharedClientInFlight.decrementAndGet()
            }
        }
    }

    companion object {
        /** 测试用：注入自定义 OkHttpClient（TLS / 超时 / 拦截器）。 */
        fun forTesting(client: OkHttpClient): OkHttpGet = OkHttpGet(client)
    }
}

/**
 * 读取响应体，超过 [limit] 即截断。
 *
 * OkHttp 的 `ResponseBody.bytes()` 没有体积上限——异常接口吐一坨几百 KB 的
 * HTML 错误页会把一次轮询卡住。行情响应通常 < 2KB，512KB 上限是防内存吃满。
 *
 * @return (字节, 是否截断)
 */
internal fun BufferedSource.readCapped(limit: Int): Pair<ByteArray, Boolean> {
    val buffer = Buffer()
    while (buffer.size < limit) {
        // `limit - buffer.size` 是 Int 减 Long，结果本来就是 Long，不用再转
        val remaining = limit - buffer.size
        if (read(buffer, remaining) == -1L) break
    }
    // 刚好读满 limit 字节时，再探 1 字节判断是否还有剩余
    val truncated = request(1)
    val body = buffer.readByteArray(minOf(buffer.size, limit.toLong()))
    return body to truncated
}
