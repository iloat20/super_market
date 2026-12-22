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
import kotlinx.serialization.json.jsonPrimitive
import java.net.URI

/**
 * 新浪走势（对应 Flutter `sina_kline.dart`）。
 *
 * ## 协议事实（1:1，改前先看 Flutter 源）
 *
 * 入口 `https://quotes.sina.cn/cn/api/json_v2.php/CN_MarketDataService.getKLineData`
 *
 * | 入口 | scale | 返回形状 |
 * | --- | --- | --- |
 * | 日线 | `scale=240&datalen=80` | 数组 |
 * | 分时 | `scale=1&datalen=250` | 数组，**跨日** |
 *
 * 三条硬约束：
 * 1. **日线不含当日**：`scale=240` 最后一根是上一个交易日（实测盘中拉 11-03
 *    最后一根是 10-31）。当日那根由 `patchTodayBar` 用报价补。
 * 2. **分时跨日**：`scale=1&datalen=250` 返回「最近 250 分钟」，可能跨到昨天。
 *    解析时**先全解析再取最新日期**，不能边解析边丢。
 * 3. **不需要 `Referer`**（与 `hq.sinajs.cn` 相反，那个少了就 403）。
 *
 * JSON：`{"result":{"data":[{"day":"2026-11-02","open":"1410.000",
 *   "high":"1447.000","low":"1395.020","close":"1439.100",
 *   "volume":"8269122","ma_price5":1374.36,…}]}}`
 * 数值是**字符串**（但 `ma_*` 是数字）、成交量单位**股**、日线**没有 `amount`**。
 */
object SinaKline : KlineSource {

    private const val HOST = "quotes.sina.cn"
    private const val PATH = "/cn/api/json_v2.php/CN_MarketDataService.getKLineData"

    override val id: String get() = "sina"

    /** 协议事实：新浪 K 线只覆盖沪深（`symbol=hk00700` / `gb_aapl` 实测返回 data:null）。 */
    override fun supports(stock: StockConfig): Boolean = stock.region == "SH" || stock.region == "SZ"

    override fun dailyUri(stock: StockConfig, count: Int): URI = _uri(stock, scale = 240, length = count)

    override fun intradayUri(stock: StockConfig): URI = _uri(stock, scale = 1, length = 250)

    override fun requestHeaders(): Map<String, String> = mapOf(
        "User-Agent" to "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36",
    )

    private fun _uri(stock: StockConfig, scale: Int, length: Int): URI = URI(
        "https",
        null, HOST, -1, PATH,
        "symbol=${wireSymbol(stock)}&scale=$scale&datalen=$length",
        null,
    )

    override fun parseDaily(bytes: ByteArray, stock: StockConfig): List<Kline> {
        val rows = _rows(bytes)
        val out = ArrayList<Kline>(rows.size)
        for (row in rows) {
            val day = _str(row["day"]) ?: continue
            val k = Kline(
                time = day,
                open = _num(row["open"]) ?: continue,
                close = _num(row["close"]) ?: continue,
                high = _num(row["high"]) ?: continue,
                low = _num(row["low"]) ?: continue,
                volume = _num(row["volume"]) ?: 0.0, // 股，不换算
                amount = _num(row["amount"]) ?: 0.0, // 日线没有，分钟线有
            )
            if (k.isValid) out.add(k)
        }
        return out.sortedBy { it.time }
    }

    override fun parseIntraday(bytes: ByteArray, stock: StockConfig): List<IntradayPoint> {
        val rows = _rows(bytes)
        // 先全解析，再决定「哪天」——拉到的可能是「昨天尾盘 + 今天早盘」，
        // 得先知道最新日期是哪天才能只保留它。
        data class Raw(val day: String, val time: String, val price: Double, val volume: Double, val amount: Double)
        val raw = ArrayList<Raw>(rows.size)
        for (row in rows) {
            val day = _str(row["day"]) ?: continue
            // 丢掉 00:00 的占位行
            if (day.endsWith("00:00")) continue
            val price = _num(row["close"]) ?: continue
            if (price <= 0) continue
            raw.add(
                Raw(
                    day = day.substringBefore(' '),
                    time = day.substringAfter(' ', missingDelimiterValue = ""),
                    price = price,
                    volume = _clampVolume(_num(row["volume"])),
                    amount = _num(row["amount"]) ?: 0.0,
                ),
            )
        }
        if (raw.isEmpty()) return emptyList()

        // 只保留最新日期（跨日数据的纪律）
        val latest = raw.maxOf { it.day }
        val today = raw.filter { it.day == latest }

        // 累计成交量：1 分钟线的 volume 是**该分钟增量**，均价线需要累计和
        var cumVol = 0.0
        var cumAmt = 0.0
        return today.map { p ->
            cumVol += p.volume
            cumAmt += p.amount
            IntradayPoint(
                time = p.time.ifEmpty { p.day },
                price = p.price,
                volume = p.volume,
                avgPrice = if (cumVol > 0) cumAmt / cumVol else p.price,
            )
        }
    }

    /** JSON 信封导航：`result.data` 是数组。手动导航，不建强类型 DTO（字段多且不稳）。 */
    private fun _rows(bytes: ByteArray): List<Map<String, JsonElement>> {
        val text = bytes.toString(Charsets.UTF_8) // 新浪 K 线是 UTF-8（与行情 GBK 不同）
        if (text.isBlank()) return emptyList()
        val root = runCatching { Json.parseToJsonElement(text) }.getOrNull() ?: return emptyList()
        // ⚠️ 2026-12 起新浪这个接口直接返回**裸数组**，不再包 `{"result":{"data":[…]}}`。
        // 老信封还是保留兼容：两代形状都认，否则日线/分时整块变空（真机表现为空白图）。
        val data: JsonArray = when (root) {
            is JsonArray -> root
            is JsonObject -> root["result"]?.jsonObject?.get("data") as? JsonArray ?: return emptyList()
            else -> return emptyList()
        }
        return data.mapNotNull { it as? JsonObject }
    }

    private fun _str(e: JsonElement?): String? =
        (e as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() && it != "-" }

    private fun _num(e: JsonElement?): Double? = _str(e)?.toDoubleOrNull()?.takeIf { it.isFinite() }

    private fun _clampVolume(v: Double?): Double = when {
        v == null -> 0.0
        v < 0 -> 0.0
        else -> v
    }
}

/** 协议写法（新浪）：`rt_hk` / `gb_` 前缀，与 `SinaSource` 同口径。 */
private fun wireSymbol(stock: StockConfig): String = when (stock.region) {
    "HK" -> "rt_hk" + stock.code
    "US" -> "gb_" + stock.code.lowercase()
    else -> stock.region.lowercase() + stock.code
}
