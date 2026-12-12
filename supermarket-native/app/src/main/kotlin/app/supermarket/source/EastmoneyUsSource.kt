package app.supermarket.source

import app.supermarket.model.Quote
import app.supermarket.model.StockConfig
import app.supermarket.model.TradingStatus
import java.net.URI
import java.util.GregorianCalendar
import kotlin.math.roundToLong
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

/**
 * 东方财富美股报价（公开接口，不需要 Key）——**美股补位源**。
 *
 * ## 为什么要有它
 *
 * 美股报价主链只有新浪一家（腾讯 `qt.gtimg.cn` 对美股返回
 * `v_pv_none_match`）。新浪挂掉时，A/H 还能切腾讯，美股卡只能停在最后
 * 一张快照上——用户分不清是「美股本来就不动」还是「源挂了」。这个源就是
 * 那条补位：只在主链拿不到美股时出手，正常路径一个请求都不多花。
 * 对应 Flutter `eastmoney_us_source.dart`。
 *
 * ## 协议事实（2026-11-07 实测）
 *
 * ```text
 * GET https://push2.eastmoney.com/api/qt/ulist.np/get
 *     ?secids=105.AAPL,106.BABA
 *     &fields=f2,f3,f4,f5,f6,f12,f13,f15,f16,f17,f18,f124
 *     &fltt=2&invt=2
 * {"rc":0,"data":{"total":2,"diff":[
 *   {"f2":342.37,"f3":-0.52,"f4":-1.8,"f5":44703806,"f6":15323860736.0,
 *    "f12":"AAPL","f13":105,"f15":345.79,"f16":338.3,"f17":338.73,
 *    "f18":344.17,"f124":1793998800}, ...]}}
 * ```
 *
 * 字段：`f2` 现价 · `f3` 涨跌幅% · `f4` 涨跌额 · `f5` 成交量(股) ·
 * `f6` 成交额(USD) · `f12` 代码 · `f13` 市场 · `f15` 最高 · `f16` 最低 ·
 * `f17` 今开 · `f18` 昨收 · `f124` **最后成交时刻**（epoch 秒）。
 *
 * `secid` 前缀：**105 = NASDAQ、106 = NYSE**（AMEX / 优先股 / 多类股已在
 * 搜索/存档层挡掉）。三个必须钉住的点：
 *
 * 1. **必须带 `fltt=2&invt=2`**。不带时价格是整数（AAPL = 342370），
 *    「除 100 还是除 1000」只能靠猜；
 * 2. **不存在的代码会被静默丢掉**：`diff` 里没有的那只既不报错也不占位——
 *    解析只认 `f12` 对得上的行，绝不按数组下标映射回订阅列表；
 * 3. **停牌 / 无数据的行给 `"-"` 而不是 0**：数值解析失败就整行丢——
 *    `0` 价覆盖旧价是比「不更新」严重得多的事故。
 *
 * ## JSON 信封用手动导航，不建强类型 DTO
 *
 * 字段多且不稳（`diff` 批量是数组、单只见过对象），[Json.parseToJsonElement]
 * + 手导航比一坨 `@Serializable` data class 更抗变化。
 */
class EastmoneyUsSource : PollingSource {

    override val id: String get() = "eastmoney-us"

    override val displayName: String get() = "东方财富"

    /** 只声明美股：主链的 A/H 不受它影响，也不该被它顶替。 */
    override fun coversMarkets(): Set<String> = setOf("US")

    override val markets: Set<String> get() = coversMarkets()

    override fun batchQuoteUri(stocks: List<StockConfig>): URI {
        val secids = stocks.joinToString(",") { secidOf(it) }
        return URI(
            "https",
            HOST,
            PATH,
            "secids=$secids&fields=$FIELDS&fltt=2&invt=2",
            null,
        )
    }

    /** 实测不需要 Referer；UA 只是礼貌。 */
    override fun requestHeaders(): Map<String, String> = mapOf(
        "User-Agent" to "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36",
    )

    override fun parseBatchQuotes(bytes: ByteArray, stocks: List<StockConfig>): List<Quote> {
        // 东财是 UTF-8 JSON（与新浪/腾讯的 GBK 报文不同）。解码器非法字节
        // 走替换而非抛出，与 Dart `utf8.decode(allowMalformed: true)` 同义。
        val root = try {
            Json.parseToJsonElement(bytes.toString(Charsets.UTF_8))
        } catch (_: SerializationException) {
            return emptyList() // 解析不出返回空，不抛
        } catch (_: IllegalArgumentException) {
            return emptyList()
        }
        val data = (root as? JsonObject)?.get("data") as? JsonObject
            ?: return emptyList() // data:null = 一个都没匹配上
        // 批量时是数组；个别端点/单只时给过对象，两种都吃
        val rows: List<JsonElement> = when (val diff = data["diff"]) {
            is JsonArray -> diff
            is JsonObject -> diff.values.toList()
            else -> emptyList()
        }

        val byCode = stocks.associateBy { it.code.uppercase() }
        val out = mutableListOf<Quote>()
        for (row in rows) {
            val obj = row as? JsonObject ?: continue
            val stock = byCode[obj.textOf("f12").trim().uppercase()]
                ?: continue // 没订阅的代码（服务端不该给，给了也只丢）
            when (val verdict = toQuote(obj, stock)) {
                is RowOutcome.Keep -> if (verdict.quote.hasFiniteNumbers) out += verdict.quote
                is RowOutcome.Skip -> Unit // 「-」/ 0 价 / 脏时间戳：整行丢，记档在 verdict.why
            }
        }
        return out
    }

    /**
     * 行 → [RowOutcome]。「-」整行丢弃（[WireNum.Missing] 落在现价上），
     * 其它字段的 "-" 只降级为 0/回算，与 Dart 逐条一致。
     */
    private fun toQuote(row: JsonObject, stock: StockConfig): RowOutcome {
        val price = row.wireNum("f2").orZeroOrNull()
        if (price == null || price <= 0.0) {
            // "-"（停牌/无数据）或 0 价：绝不能覆盖已有行情
            return RowOutcome.Skip("price=f2 非正或不可解析")
        }
        val ts = timeOf(row["f124"])
            ?: return RowOutcome.Skip("f124 不是可信的 epoch 秒")
        val prev = row.wireNum("f18").orZeroOrNull()
        val change = row.wireNum("f4").orZeroOrNull()
            ?: if (prev == null || prev <= 0.0) 0.0 else price - prev
        val changePercent = row.wireNum("f3").orZeroOrNull()
            ?: if (prev == null || prev <= 0.0 || change == 0.0) {
                0.0
            } else {
                change / prev * 100
            }

        return RowOutcome.Keep(
            Quote(
                code = stock.code,
                region = stock.region,
                price = price,
                change = change,
                changePercent = changePercent,
                previousClose = prev ?: 0.0,
                open = row.wireNum("f17").orZeroOrNull() ?: 0.0,
                high = row.wireNum("f15").orZeroOrNull() ?: 0.0,
                low = row.wireNum("f16").orZeroOrNull() ?: 0.0,
                volume = row.wireNum("f5").orZeroOrNull() ?: 0.0, // 股，不换算
                turnover = row.wireNum("f6").orZeroOrNull() ?: 0.0, // USD 元，不换算
                tradingStatus = TradingStatus.UNKNOWN,
                timestampMillis = ts,
            ),
        )
    }

    companion object {
        const val HOST = "push2.eastmoney.com"
        const val PATH = "/api/qt/ulist.np/get"

        /** 只取用得到的字段。`f14`（名称）不取：Quote 不带名称，传了是白流量。 */
        private const val FIELDS = "f2,f3,f4,f5,f6,f12,f13,f15,f16,f17,f18,f124"

        /** 2100-01-01 的 epoch 毫秒；再大的「秒」多半是毫秒当秒传进来了。 */
        private const val MAX_MILLIS = 4_102_444_800_000.0

        /**
         * 订阅标的 → 东财 secid（`105.AAPL`）。交易所没验证过时用 `0`
         * （东财不存在的市场号），让服务端明确不匹配，而不是伪装成 NASDAQ。
         */
        fun secidOf(stock: StockConfig): String =
            "${marketOf(stock.exchange.orEmpty()) ?: 0}.${stock.code.uppercase()}"

        /**
         * 交易所 → 东财市场号；大小写/空格归一化，未知值返回 null。
         * 空值仍按 NASDAQ 兜底（搜索侧保证 US 条目必带交易所）；
         * **非空但未知**的值不猜，交给服务端按「无匹配」处理。
         */
        fun marketOf(exchange: String): Int? = when (exchange.trim().uppercase()) {
            "" -> 105
            "NYSE" -> 106
            "NASDAQ" -> 105
            else -> null
        }

        /**
         * epoch **秒** → epoch 毫秒。脏值（0、毫秒当秒、越界）会让防倒退
         * 得出荒谬结论，不如整行丢掉。对齐新浪侧的 2000–2100 年界：
         * 1e308 * 1000 会**溢出**成 Infinity，先挡有限性，再挡上限，最后验年份。
         */
        private fun timeOf(raw: JsonElement?): Long? {
            val seconds = numOf(raw).orZeroOrNull() ?: return null
            if (seconds <= 0.0) return null
            val ms = seconds * 1000.0
            if (!ms.isFinite() || ms > MAX_MILLIS) return null
            val millis = ms.roundToLong()
            val year = GregorianCalendar().apply { timeInMillis = millis }.get(GregorianCalendar.YEAR)
            return if (year in 2000..2100) millis else null
        }

        /** 按 key 取 JSON 数值字段。 */
        private fun JsonObject.wireNum(key: String): WireNum = numOf(this[key])

        /** JSON 数值 → [WireNum]。num、`"342.37"` 字符串都收，`"-"`/脏值落 [WireNum.Missing]。 */
        private fun numOf(el: JsonElement?): WireNum {
            val prim = el as? JsonPrimitive ?: return WireNum.Missing
            if (prim is JsonNull) return WireNum.Missing
            val v = prim.doubleOrNull ?: prim.content.trim().toDoubleOrNull()
            return if (v == null || !v.isFinite()) WireNum.Missing else WireNum.Val(v)
        }

        private fun WireNum.orZeroOrNull(): Double? = when (this) {
            is WireNum.Val -> value
            WireNum.Missing -> null
        }

        private fun JsonObject.textOf(key: String): String = when (val el = this[key]) {
            is JsonPrimitive -> if (el is JsonNull) "" else el.content
            else -> ""
        }
    }
}

/**
 * JSON 数值字段的两种形态。`"-"`（停牌/无数据）与解析失败都落 [Missing]——
 * 落在现价上就是「整行丢弃」的信号，其余字段降级为 0 / 回算。
 */
private sealed interface WireNum {
    data class Val(val value: Double) : WireNum
    data object Missing : WireNum
}

/** 行解析结论。[Skip.why] 只供日志/测试定位，不外抛——解析层永不抛异常。 */
private sealed interface RowOutcome {
    data class Keep(val quote: Quote) : RowOutcome
    data class Skip(val why: String) : RowOutcome
}
