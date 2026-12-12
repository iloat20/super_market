package app.supermarket.source

import app.supermarket.model.StockConfig
import java.net.URI
import java.net.URLEncoder
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * 东方财富的搜索建议（公开接口，不需要 Key）。对应 Flutter `eastmoney_suggest.dart`。
 *
 * ```
 * GET https://searchapi.eastmoney.com/api/suggest/get
 *     ?input=银行&type=14&token=<公开固定值>&count=20
 * {"QuotationCodeTable":{"Data":[
 *   {"Code":"600000","Name":"浦发银行","MarketType":"1","SecurityTypeName":"沪A"},
 *   ...]}}
 * ```
 *
 * ## 为什么是它（而不是新浪或腾讯的搜索建议）
 *
 * 三家都能「输入即搜」，但只有这家的**联想质量能用**：腾讯 smartbox 宽泛词
 * 前 10 条被 ETF/指数霸榜（搜「银行」拿不到工商银行，是「搜不到」不是
 * 「排序不理想」）；新浪质量够但响应是 GBK。东财返回 UTF-8 JSON，质量最好。
 *
 * ## 两个必须挡住的点（均实测）
 *
 * 1. **`MarketType` 才是市场判据**：`1` = 沪（含科创板 688）、`2` = 深、
 *    `_TB` = 北交所。不能靠 `Classify`——科创板的 `Classify` 是 `23`
 *    而不是 `AStock`，按 `AStock` 过滤会把中芯国际这类票漏掉。
 * 2. **B 股会混进来**：`200011 深物业B` 的 `MarketType` 也是 `2`，
 *    光看市场字段会当成长股。所以还要按号段校验（沪 6 开头、深 0/3 开头）。
 */
class EastmoneySuggest : SymbolSearch {

    override val id: String get() = "eastmoney-suggest"

    override val displayName: String get() = "东方财富"

    override fun suggestUri(query: String): URI {
        // input 是用户自由文本，先按查询参数编码，避免 & / = / 空格截断参数
        val encoded = URLEncoder.encode(query, "UTF-8")
        return URI.create(
            "https://searchapi.eastmoney.com/api/suggest/get" +
                "?input=$encoded&type=$TYPE_ALL&token=$PUBLIC_TOKEN&count=$MAX_RESULTS",
        )
    }

    override fun requestHeaders(): Map<String, String> = mapOf(
        "User-Agent" to "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36",
        "Referer" to "https://quote.eastmoney.com/",
    )

    override fun parse(bytes: ByteArray): List<StockConfig> {
        if (bytes.isEmpty()) return emptyList()
        // UTF-8，非法字节走替换（allowMalformed）：宁可个别乱码，也不要整条搜索失败
        val root = try {
            Json.parseToJsonElement(bytes.toString(Charsets.UTF_8))
        } catch (_: SerializationException) {
            return emptyList()
        } catch (_: IllegalArgumentException) {
            return emptyList()
        }
        val table = (root as? JsonObject)?.get("QuotationCodeTable") as? JsonObject
            ?: return emptyList()
        val data = table["Data"] as? JsonArray
            ?: return emptyList() // 无结果时 Data 是 null

        val out = mutableListOf<StockConfig>()
        val seen = mutableSetOf<String>()
        for (row in data) {
            if (out.size >= MAX_RESULTS) break
            val obj = row as? JsonObject ?: continue
            val classify = obj.textOf("Classify")
            // UsStock 走 TypeUS/JYS 闸；其余按 MarketType 判市场（不能看 Classify）
            val region = if (classify == "UsStock") "US" else regionOf(obj.textOf("MarketType"))
            if (region.isEmpty()) continue // 北交所（_TB）、德股/期货/板块 …
            val code = obj.textOf("Code").trim()
            val name = obj.textOf("Name").trim()
            if (name.isEmpty()) continue

            val stock = when (region) {
                "HK" -> hkOrNull(code, name)
                "US" -> usOrNull(obj, code, name)
                else -> aShareOrNull(region, code, name)
            } ?: continue
            if (seen.add(stock.key)) out += stock
        }
        return out
    }

    companion object {
        /**
         * 一次取多少条。实测 `count` 取到 100 都照给；界面只展示 12 条，
         * 多出来的用于和本地目录合并去重，再多只是白传流量。
         */
        const val MAX_RESULTS = 20

        /** 全品种，靠行内字段自己筛。 */
        private const val TYPE_ALL = "14"

        /**
         * 东财网页版用的公开固定 token。实测**不带 token 也能正常返回**，
         * 带上是照抄它的调用约定。它不是密钥——浏览器地址栏里就能看到。
         */
        private const val PUBLIC_TOKEN = "D43BF722C8E33BDC906FB84D85E326E8"

        private val HK_DERIVATIVE_RE = Regex("[购沽牛熊]") // 轮证/牛熊证名称特征
        private val US_CODE_RE = Regex("^[A-Z]{1,5}$") // 带 . _ 的多类股挡在外面

        private fun regionOf(marketType: String): String = when (marketType) {
            "1" -> "SH"
            "2" -> "SZ"
            "5" -> "HK" // 港股（实测 00700 / 09988 / 03690 都是 5）
            else -> "" // _TB = 北交所；不支持
        }

        /**
         * 代码是否属于沪深 A 股。这道校验专门挡 B 股：`200011` / `900901`
         * 的 MarketType 同样落在沪深两市，只看市场字段会把它们当股票加进订阅，
         * 然后行情接口对它们返回空，界面上是三个 `--` 且不报错。
         */
        private fun isAShareCode(region: String, code: String): Boolean {
            if (code.length != 6 || code.toIntOrNull() == null) return false
            return if (region == "SH") {
                code.startsWith("6") // 600/601/603/605/688/689
            } else {
                code.startsWith("0") || code.startsWith("3") // 000/001/002/003/300/301
            }
        }

        private fun aShareOrNull(region: String, code: String, name: String): StockConfig? =
            if (isAShareCode(region, code)) StockConfig(code, name, region) else null

        /**
         * 「能看的港股」：`MarketType=5` 里混着四类（搜「腾讯/阿里/美团」实测）：
         * 正股（00700 / 09988 / 03690）收；**8 开头**人民币柜台（80700 腾讯控股-R）
         * 不收——行情源未验证；名称含 购/沽/牛/熊 的轮证牛熊证（13005）不收——
         * 是衍生品不是股票。剩下的就是可交易正股。
         */
        private fun hkOrNull(code: String, name: String): StockConfig? {
            if (code.length != 5 || code.toIntOrNull() == null) return null // 港股代码固定 5 位数字
            if (code.startsWith("8")) return null // 人民币柜台（-R）
            if (HK_DERIVATIVE_RE.containsMatchIn(name)) return null
            return StockConfig(code, name, "HK")
        }

        /**
         * 「能看的美股」及其交易所。`Classify=UsStock` 里混着七类（2026-11-05
         * 实测，搜「AAPL / 特斯拉 / 苹果 / brk」）：正股（AAPL，TypeUS=1）与
         * ADR（BABA/PDD/NIO，TypeUS=3）收；优先股（2）、杠杆/收益 ETF（5）、
         * 债票据（6）、权证/单位（8/9）不收——行情未验证。
         * 另两道闸：交易所只放 NASDAQ / NYSE（腾讯写法要带后缀，AMEX 没验证过
         * ——宁可搜不到也别搜到之后三个 `--`）；代码形状 `^[A-Z]{1,5}$`
         * （`BRK_B` 带下划线的多类股，新浪 `gb_brk_b` 实测返回空串）。
         */
        private fun usOrNull(row: JsonObject, code: String, name: String): StockConfig? {
            val typeUs = row.textOf("TypeUS")
            if (typeUs != "1" && typeUs != "3") return null
            val jys = row.textOf("JYS")
            if (jys != "NASDAQ" && jys != "NYSE") return null
            if (!US_CODE_RE.matches(code)) return null
            return StockConfig(code, name, "US", exchange = jys)
        }

        /** JSON 文本字段。null/缺失给空串（Dart `row['X'] ?? ''` 同义）。 */
        private fun JsonObject.textOf(key: String): String = when (val el = this[key]) {
            is JsonPrimitive -> if (el is JsonNull) "" else el.content
            else -> ""
        }
    }
}
