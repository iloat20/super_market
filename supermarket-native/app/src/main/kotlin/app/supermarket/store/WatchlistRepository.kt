package app.supermarket.store

import app.supermarket.AppConfig
import app.supermarket.model.StockConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive

/**
 * 订阅列表的读写。
 *
 * 「本地存档优先，没有存档才用默认列表」：
 * - 首次安装：显示 [DEFAULT_STOCKS]；
 * - 改过之后：以存档为准，换手机/清数据才回到默认。
 *
 * 存档格式与 Dart 版**同构**：JSON 数组，元素形如
 * `{"c":code,"n":name,"r":region,"e":exchange?}`（`e` 仅美股非空时写入）。
 */
class WatchlistRepository(
    private val store: KeyValueStore,
    private val legacyStore: KeyValueStore? = null,
) {

    /** 订阅列表状态流。 */
    private val _stocks = MutableStateFlow<List<StockConfig>>(emptyList())
    val stocks: StateFlow<List<StockConfig>> = _stocks.asStateFlow()

    /**
     * 读取订阅列表；没有存档或存档损坏时返回默认值。
     *
     * 任何异常都吞掉：存档坏了就退回默认列表，不能让 App 起不来。
     */
    suspend fun load(): List<StockConfig> {
        val result: List<StockConfig> = try {
            val raw = store.read(STORAGE_KEY)
            if (raw != null) {
                val parsed = decode(raw)
                if (parsed.isNotEmpty()) {
                    parsed
                } else if (raw.trim() == "[]") {
                    // 合法但为空的存档 = 用户清空了自选。它与「没配过」「存档损坏」
                    // 不同，必须原样还原，不能继续往下走 legacy / 默认列表。
                    emptyList()
                } else {
                    loadLegacyOrEmpty()
                }
            } else {
                loadLegacyOrEmpty()
            }
        } catch (_: Throwable) {
            DEFAULT_STOCKS
        }
        _stocks.value = result
        return result
    }

    private suspend fun loadLegacyOrEmpty(): List<StockConfig> {
        // 新文件里没有：去旧文件名里找一次，找到就搬过来。
        val legacyRaw = readLegacyRaw() ?: return DEFAULT_STOCKS
        val parsed = decode(legacyRaw)
        if (parsed.isNotEmpty()) {
            adoptLegacy(legacyRaw)
            return parsed
        }
        return DEFAULT_STOCKS
    }

    private suspend fun readLegacyRaw(): String? {
        val legacy = legacyStore ?: return null
        return try {
            legacy.read(STORAGE_KEY)
        } catch (_: Throwable) {
            null
        }
    }

    private suspend fun adoptLegacy(raw: String) {
        try {
            store.write(STORAGE_KEY, raw)
        } catch (_: Throwable) {
            // 迁移失败不影响本次使用：数据还在旧文件里，下次启动会再试一次
        }
    }

    /**
     * 存盘；返回**是否真的写成功**。
     *
     * 存盘失败只影响「下次启动还原」，不打断当前这次改动；但必须把失败告诉调用方。
     * 空列表是用户主动清空的**有效状态**，必须落盘成 `"[]"`——
     * 删键会让 [load] 把它当成全新安装，默认列表凭空长回来。
     */
    suspend fun save(stocks: List<StockConfig>): Boolean {
        return try {
            store.write(STORAGE_KEY, encode(stocks))
            _stocks.value = stocks
            true
        } catch (_: Throwable) {
            false
        }
    }

    // ==================== 序列化（纯函数，可单测）====================

    companion object {
        /** 存档键。带版本号，将来结构变了可以换 key 而不是去猜旧格式。 */
        const val STORAGE_KEY: String = "watchlist.v1"

        /** 首次安装（或存档丢失）时的默认订阅。 */
        val DEFAULT_STOCKS: List<StockConfig> = listOf(
            StockConfig(code = "000651", name = "格力电器", region = "SZ"),
            StockConfig(code = "000933", name = "神火股份", region = "SZ"),
            StockConfig(code = "01378", name = "中国宏桥", region = "HK"),
            StockConfig(code = "000792", name = "盐湖股份", region = "SZ"),
            StockConfig(code = "PDD", name = "拼多多", region = "US", exchange = "NASDAQ"),
        )

        /**
         * 全部轮询内核都覆盖的市场并集（新浪/腾讯主链 + 东财美股补位）。
         * 解码存档时当白名单：旧存档里不支持的市场条目直接丢弃。
         */
        val SUPPORTED_REGIONS: Set<String> = setOf("SH", "SZ", "HK", "US")

        private val usCodePattern = Regex("^[A-Z]{1,5}$")
        private val json = Json {
            ignoreUnknownKeys = true
            isLenient = true
        }

        /**
         * 编码：`e` = 交易所（只有美股非空）。旧存档没有这个键也能读回。
         */
        fun encode(stocks: List<StockConfig>): String {
            val items = stocks.map { s ->
                val fields = linkedMapOf<String, JsonPrimitive>(
                    "c" to JsonPrimitive(s.code),
                    "n" to JsonPrimitive(s.name),
                    "r" to JsonPrimitive(s.region),
                )
                val exchange = s.exchange
                if (!exchange.isNullOrEmpty()) {
                    fields["e"] = JsonPrimitive(exchange)
                }
                JsonObject(fields)
            }
            return json.encodeToString(JsonArray.serializer(), JsonArray(items))
        }

        /**
         * 宽容解析：单条坏数据只丢那一条，不让整份存档作废。
         *
         * 校验规则（与 Dart 版 1:1）：
         * - 身份键 `code@region` 判重；
         * - 代码形状按市场校验（港股 5 位数字、美股 1–5 位大写字母、沪深 6 位数字）；
         * - 美股必带已验证交易所（NASDAQ / NYSE）；
         * - 上限 [AppConfig.PUBLIC_SOURCE_MAX_STOCKS]。
         */
        fun decode(raw: String): List<StockConfig> {
            val decoded = try {
                json.parseToJsonElement(raw)
            } catch (_: Throwable) {
                return emptyList()
            }
            val array = decoded as? JsonArray ?: return emptyList()

            val result = mutableListOf<StockConfig>()
            val seen = mutableSetOf<String>()
            for (item in array) {
                val obj = item as? JsonObject ?: continue
                val code = obj.string("c").trim()
                val region = obj.string("r").trim().uppercase()
                val name = obj.string("n").trim()
                val exchange = obj.string("e").trim()

                // 代码形状必须与市场一致：不做这道校验的话，`12345@SH` 这种残缺
                // 条目会被当成 A 股放进去，行情接口返回空、界面上是永远 `--` 的卡。
                val shapeOk = when (region) {
                    "HK" -> code.length == 5 && code.all { it.isDigit() }
                    "US" -> usCodePattern.matches(code)
                    else -> code.length == 6 && code.all { it.isDigit() }
                }
                // 美股还必须带已验证的交易所：腾讯写法要按交易所拼后缀
                // （NASDAQ→.OQ、NYSE→.N），没有或没验证过的条目去了也是永远无数据的卡。
                val exchangeOk = region != "US" ||
                    exchange == "NASDAQ" || exchange == "NYSE"
                if (!isValidCode(code) ||
                    !shapeOk ||
                    !exchangeOk ||
                    region !in SUPPORTED_REGIONS
                ) {
                    continue
                }
                // 同一市场同一代码只能出现一次；不同市场可以同代码
                val key = StockKey(code, region).id
                if (!seen.add(key)) continue

                result.add(
                    StockConfig(
                        code = code,
                        name = name.ifEmpty { code },
                        region = region,
                        exchange = exchange.ifEmpty { null },
                    ),
                )
                // 上限用公开源的 30 只：decode 的职责是「过滤坏数据」而不是「二次执行配额」
                if (result.size >= AppConfig.PUBLIC_SOURCE_MAX_STOCKS) break
            }
            return result
        }

        /**
         * A 股代码：6 位纯数字（必须保留前导零）；
         * 港股代码：5 位纯数字（同样保留前导零，`00700` 不是 `700`）；
         * 美股代码：1–5 位大写字母（带点/下划线的多类股不支持）。
         */
        fun isValidCode(code: String): Boolean {
            if (usCodePattern.matches(code)) return true
            return (code.length == 6 || code.length == 5) && code.all { it.isDigit() }
        }

        /**
         * 按代码前缀推断市场。只在「股票目录不可用、用户直接输代码」时兜底用。
         *
         * 4/8 开头是北交所，返回 null 表示不支持。字母代码（美股）同样返回 null：
         * 交易所无法从代码推断，美股只能走搜索添加。
         * 2 开头（深 B）与 9 开头（沪 B / 北交所）一律返回 null。
         */
        fun regionForCode(code: String): String? {
            if (usCodePattern.matches(code)) return null
            if (code.length == 5 && code.all { it.isDigit() }) return "HK"
            if (!isValidCode(code)) return null
            return when (code[0]) {
                '0', '1', '3' -> "SZ"
                '5', '6' -> "SH"
                else -> null
            }
        }

        private fun JsonObject.string(key: String): String {
            val primitive = this[key] as? JsonPrimitive ?: return ""
            return primitive.content
        }
    }
}
