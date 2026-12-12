package app.supermarket.source

import app.supermarket.model.IntradayPoint
import app.supermarket.model.Kline
import app.supermarket.model.StockConfig
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import java.net.URI

/**
 * 腾讯走势（对应 Flutter `tencent_kline.dart`）。
 *
 * ## 协议事实（1:1，改前先看 Flutter 源）
 *
 * - 日线 `https://web.ifzq.gtimg.cn/appstock/app/fqkline/get
 *   ?param=sh600519,day,,,120,qfq`
 * - 分时 `https://web.ifzq.gtimg.cn/appstock/app/minute/query?code=sh600519`
 * - **必须 `Referer: https://gu.qq.com`**
 * - 美股 `param=usAAPL.OQ,day,,,80,qfq` 照常返回
 *
 * ## ⚠️ 日 K 数组是 `[日期,开,收,高,低,量]` —— 不是 OHLC
 *
 * 顺序是 **O-C-H-L** 而不是常见的 O-H-L-C。照 OHLC 想当然写会把开收、高低
 * 全弄反。Flutter 版第 2 位取开、第 3 位取收，这里逐字对齐。
 *
 * ## 分时
 *
 * `f[0]` 时分 `HH:mm`、`f[1]` 价格、`f[2]` **累计手**、`f[3]` 累计额。
 * 累计 → 增量的差分在解析层做完（接口契约：[IntradayPoint.volume] 是增量）。
 */
object TencentKline : KlineSource {

    private const val HOST_KLINE = "web.ifzq.gtimg.cn"
    private const val HOST_MINUTE = "web.ifzq.gtimg.cn"

    override val id: String get() = "tencent"

    override fun dailyUri(stock: StockConfig, count: Int): URI = URI(
        "https",
        null, HOST_KLINE, -1, "/appstock/app/fqkline/get",
        "param=${wireSymbol(stock)},day,,,$count,qfq",
        null,
    )

    override fun intradayUri(stock: StockConfig): URI = URI(
        "https",
        null, HOST_MINUTE, -1, "/appstock/app/minute/query",
        "code=${wireSymbol(stock)}",
        null,
    )

    override fun requestHeaders(): Map<String, String> = mapOf(
        "Referer" to "https://gu.qq.com",
        "User-Agent" to "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36",
    )

    override fun parseDaily(bytes: ByteArray, stock: StockConfig): List<Kline> {
        val rows = _dailyRows(bytes)
        val out = ArrayList<Kline>(rows.size)
        for (row in rows) {
            if (row.size < 6) continue
            val day = _str(row[0]) ?: continue
            val o = _num(row[1]) ?: continue
            val c = _num(row[2]) ?: continue // ⚠️ 第 2 位是**收**，不是高
            val h = _num(row[3]) ?: continue // ⚠️ 第 3 位是**高**
            val l = _num(row[4]) ?: continue
            val v = _num(row[5]) ?: 0.0
            val k = Kline(
                time = day,
                open = o,
                close = c,
                high = h,
                low = l,
                // 腾讯 A 股日 K 的 volume 是**手**，×100 换股（港股不换算）
                volume = _volumeOf(v, stock),
            )
            if (k.isValid) out.add(k)
        }
        return out.sortedBy { it.time }
    }

    override fun parseIntraday(bytes: ByteArray, stock: StockConfig): List<IntradayPoint> {
        val rows = _intradayRows(bytes)
        if (rows.isEmpty()) return emptyList()

        // 累计 → 增量：f[2] 累计手、f[3] 累计额
        data class Raw(val time: String, val price: Double, val cumHands: Double, val cumAmt: Double)
        val raw = ArrayList<Raw>(rows.size)
        for (row in rows) {
            if (row.size < 4) continue
            val t = _str(row[0]) ?: continue
            val price = _num(row[1]) ?: continue
            if (price <= 0) continue
            raw.add(
                Raw(
                    time = t,
                    price = price,
                    cumHands = _num(row[2]) ?: 0.0,
                    cumAmt = _num(row[3]) ?: 0.0,
                ),
            )
        }
        if (raw.isEmpty()) return emptyList()

        val out = ArrayList<IntradayPoint>(raw.size)
        var prevHands = 0.0
        var prevAmt = 0.0
        var cumVol = 0.0
        var cumAmt = 0.0
        for (p in raw) {
            // 差分出该分钟增量（腾讯给累计；新浪给增量，两边契约在这里统一）
            val deltaHands = (p.cumHands - prevHands).coerceAtLeast(0.0)
            val deltaAmt = (p.cumAmt - prevAmt).coerceAtLeast(0.0)
            prevHands = p.cumHands
            prevAmt = p.cumAmt
            val deltaVol = _volumeOf(deltaHands, stock)
            cumVol += deltaVol
            cumAmt += deltaAmt
            out.add(
                IntradayPoint(
                    time = p.time,
                    price = p.price,
                    volume = deltaVol,
                    avgPrice = if (cumVol > 0) cumAmt / cumVol else p.price,
                ),
            )
        }
        return out
    }

    /**
     * 日线报文：`data.<code>.day` 是数组，也可能在 `data.<code>.qfqday`。
     * 手动导航取数组，不建强类型 DTO。
     */
    private fun _dailyRows(bytes: ByteArray): List<JsonArray> {
        val root = _root(bytes) ?: return emptyList()
        val data = root.jsonObject["data"]?.jsonObject ?: return emptyList()
        // 只有一个 key，就是股票代码（带市场前缀）
        val entry = data.values.firstOrNull() as? JsonObject ?: return emptyList()
        val arr = entry["qfqday"] ?: entry["day"]
        return (arr as? JsonArray)?.mapNotNull { it as? JsonArray } ?: emptyList()
    }

    /** 分时报文：`data.<code>.data` 是 `["09:30 price cumHands cumAmt", ...]` 字符串行。 */
    private fun _intradayRows(bytes: ByteArray): List<List<String>> {
        val root = _root(bytes) ?: return emptyList()
        val data = root.jsonObject["data"]?.jsonObject ?: return emptyList()
        val entry = data.values.firstOrNull() as? JsonObject ?: return emptyList()
        // ⚠️ 实测（2026-12）是三层：`data.<code>.data.data` 才是数组，
        // 中间那层 `data` 是个对象（`{"data":[…]}`）。老形状（直接数组）继续兼容。
        val holder = entry["data"] ?: return emptyList()
        val arr: JsonArray = when (holder) {
            is JsonArray -> holder
            is JsonObject -> holder["data"] as? JsonArray ?: return emptyList()
            else -> return emptyList()
        }
        return arr.mapNotNull { e ->
            val line = (e as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            line.trim().split(Regex("\\s+"))
        }
    }

    private fun _root(bytes: ByteArray): JsonElement? {
        val text = bytes.toString(Charsets.UTF_8)
        if (text.isBlank()) return null
        return runCatching { Json.parseToJsonElement(text) }.getOrNull()
    }

    private fun _str(e: JsonElement): String? =
        (e as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() && it != "-" }

    private fun _str(s: String): String? = s.takeIf { it.isNotBlank() && it != "-" }

    private fun _num(e: JsonElement): Double? = _str(e)?.toDoubleOrNull()?.takeIf { it.isFinite() }

    private fun _num(s: String): Double? = _str(s)?.toDoubleOrNull()?.takeIf { it.isFinite() }

    /** 腾讯 A 股量是**手**（×100 换股）；港股不换算（与 Flutter `_volumeOf` 一致）。 */
    private fun _volumeOf(v: Double, stock: StockConfig): Double =
        if (stock.region == "SH" || stock.region == "SZ") v * 100.0 else v
}

/** 协议写法（腾讯）：`hk` / `us` 前缀 + 交易所后缀，与 `TencentSource` 同口径。 */
private fun wireSymbol(stock: StockConfig): String = when (stock.region) {
    "HK" -> "hk" + stock.code
    "US" -> "us" + stock.code.uppercase() + usSuffix(stock.exchange)
    else -> stock.region.lowercase() + stock.code
}

private fun usSuffix(exchange: String?): String = when (exchange.orEmpty().trim().uppercase()) {
    "" -> ".OQ"
    "NYSE" -> ".N"
    "NASDAQ" -> ".OQ"
    else -> ".OQ"
}
