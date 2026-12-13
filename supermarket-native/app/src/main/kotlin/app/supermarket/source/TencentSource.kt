package app.supermarket.source

import app.supermarket.core.SinaNative
import app.supermarket.core.TencentNative
import app.supermarket.model.Quote
import app.supermarket.model.StockConfig
import app.supermarket.model.TradingStatus
import java.net.URI
import java.util.GregorianCalendar

/**
 * 腾讯财经行情源（备份内核，**不需要 Key**）——主备链的备胎。
 *
 * 为什么要有它：主备两个内核是免费源能"稳定运行数年"的全部秘密
 * （开源项目 Ashare 就是这么干的）。新浪挂了、改协议了、被墙了，还有一条路。
 * 对应 Flutter `tencent_source.dart`，字段下标 1:1 照抄。
 *
 * ## 与新浪的四处不一致（切换时最容易踩的就是这四个）
 *
 * | 项 | 新浪 | 腾讯 |
 * | --- | --- | --- |
 * | 地址 | `hq.sinajs.cn/list=` | `qt.gtimg.cn/q=` |
 * | 分隔符 | `,` | `~` |
 * | 成交量 | 股 | **手（×100）** |
 * | 成交额 | 元 | **万元（×1e4）** |
 *
 * 前两项错了会直接解析失败，后两项错了**不会报错**——只会让界面上
 * 成交量少两个数量级，看起来"有数但不对"，比崩掉更难发现。所以单位换算
 * 集中在 [toQuote] 一处，并用注释钉住。
 */
class TencentSource : PollingSource {

    override val id: String get() = "tencent"

    override val displayName: String get() = "腾讯财经"

    /** 不声明美股：`qt.gtimg.cn` 报价端点对美股返回 `v_pv_none_match`。 */
    override fun coversMarkets(): Set<String> = setOf("SH", "SZ", "HK")

    override val markets: Set<String> get() = coversMarkets()

    /**
     * 协议写法：A 股 `sz000001` / `sh600519`；港股 `hk00700`（**5 位代码**）；
     * 美股 `usAAPL.OQ` / `usBABA.N`——**交易所后缀必须有**（NASDAQ=`.OQ`、
     * NYSE=`.N`）。exchange 缺失按 NASDAQ 兜底（搜索侧已保证 US 条目必带
     * 交易所，这里只是测试兜底）。
     */
    override fun batchQuoteUri(stocks: List<StockConfig>): URI =
        URI.create("https://qt.gtimg.cn/q=" + stocks.joinToString(",") { wireSymbol(it) })

    /** 腾讯**不校验 Referer**（实测直接 GET 就返回数据），但带上更稳。 */
    override fun requestHeaders(): Map<String, String> = mapOf(
        "Referer" to "https://gu.qq.com",
        "User-Agent" to "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36",
    )

    /**
     * 解析批量报价。响应长这样（GBK，`~` 分隔，一行一只）：
     * ```
     * v_sz000001="51~平安银行~000001~11.48~11.54~11.56~651667~...~20261103100451
     *   ~-0.06~-0.52~11.70~11.42~11.48/651667/752453594~651667~75245~...";
     * ```
     * 解析不出返回空列表，**不抛**；单行脏数据跳过，不炸整批。
     */
    override fun parseBatchQuotes(bytes: ByteArray, stocks: List<StockConfig>): List<Quote> {
        // 原生快路径：与新浪同一个 .so、同一块 88 字节记录、同一个解码器。
        // 协议差异（`~` 分隔、手/万元、港股例外）全部在 Rust `src/tencent.rs` 里收口。
        parseNative(bytes, stocks)?.let { return it }

        // GBK 用 ISO-8859-1 逐字节保留（数值字段全是 ASCII）。
        // 名称会变乱码——本类不使用名称，StockConfig.name 来自 UTF-8 的目录/搜索接口。
        val text = bytes.toString(Charsets.ISO_8859_1)
        val bySymbol = stocks.associateBy { wireSymbol(it) }

        val out = mutableListOf<Quote>()
        for (line in text.split('\n')) {
            val eq = line.indexOf("=\"")
            if (eq < 0) continue
            val keyAt = line.indexOf("v_")
            if (keyAt < 0 || keyAt + KEY_PREFIX_LEN >= eq) continue
            val end = line.lastIndexOf("\";")
            if (end <= eq + 2) continue
            val body = line.substring(eq + 2, end)
            if (body.isEmpty()) continue // 代码不存在
            val f = body.split('~')
            // 至少要读到 [IDX_TURNOVER]=37（成交额）；少了说明报文结构变了，宁可不要
            if (f.size < MIN_FIELDS) continue

            val symbol = line.substring(keyAt + KEY_PREFIX_LEN, eq)
            val stock = bySymbol[symbol] ?: continue // 未订阅的代码只丢不报
            val quote = toQuote(f, stock)
            if (quote != null && quote.hasFiniteNumbers) out += quote
        }
        return out
    }

    /**
     * 原生解析。语义与下面的 Kotlin 实现逐条对齐（字段下标、单位换算、时间格式），
     * 单测在 Rust `tests/tencent_parity.rs`。返回 `null` 表示退回 Kotlin 路径。
     */
    private fun parseNative(bytes: ByteArray, stocks: List<StockConfig>): List<Quote>? {
        if (!TencentNative.available || stocks.isEmpty()) return null
        val symbols = Array(stocks.size) { wireSymbol(stocks[it]) }
        val out = SinaNative.buffer(stocks.size)
        val count = TencentNative.parse(bytes, symbols, out)
        if (count <= 0) return null
        return decodeRecords(out, count, stocks)
    }

    /**
     * 字段下标（`~` 分隔）：
     * `0` 市场 · `1` 名称 · `2` 代码 · `3` 现价 · `4` 昨收 · `5` 今开 ·
     * `6` 成交量(手) · `7` 外盘 · `8` 内盘 · `9..28` 五档 ·
     * **`29` 是空串** · `30` 时间 · `31` 涨跌额 · `32` 涨跌幅% ·
     * `33` 最高 · `34` 最低 · `35` 价/量/额 · `36` 成交量(手) · `37` 成交额(万元)。
     *
     * ⚠️ `29` 是格式里天然存在的空位（报文里是 `~~` 连续两个分隔符），
     * **不是**解析错误——所以下标必须硬编码，**不能"跳过空字段"**，
     * 跳过的话 [IDX_TIME] 起整体错位一格。
     *
     * 注意涨跌额/幅（31/32）是现成字段但这里**不用**：与 Dart 1:1，
     * 涨跌按 `现价 - 昨收` 派生（字段 31/32 只作为协议事实记录在案）。
     */
    private fun toQuote(f: List<String>, stock: StockConfig): Quote? {
        val price = f[IDX_PRICE].toWireDouble()
        val prevClose = f[IDX_PREV_CLOSE].toWireDouble()
        if (price == null || price <= 0.0) return null // 无成交/退市：0 价不覆盖旧价

        // A 股时间戳是 `20261103100451`，港股是 `2026/11/03 13:43:12`——
        // 两个市场连时间格式都不一样，必须各走各的解析
        val ts = if (stock.region == "HK") {
            hkTimeMillis(f[IDX_TIME])
        } else {
            aTimeMillis(f[IDX_TIME])
        } ?: return null

        val (change, changePercent) = deriveChange(price, prevClose)

        val volumeHands = f[IDX_VOLUME].toWireDouble()
        val turnoverWan = f[IDX_TURNOVER].toWireDouble()

        // ⚠️ 港股的单位与 A 股**不同**（实测 2026-11-03 茅台/腾讯对照）：
        //   A 股：量 = 手（×100）、额 = 万元（×10000）
        //   港股：量 = 股（不动）、额 = HKD 元（不动）
        // 验证方法：额 ÷ 量 应该约等于现价。A 股 75245×10000/6516670≈11.5 ✓，
        // 港股 5353940287/13442881≈398≈腾讯现价 ✓。换算错了不会报错，
        // 只会让量级差 100/10000 倍——所以集中在这里换算。
        val hk = stock.region == "HK"

        return Quote(
            code = stock.code,
            region = stock.region,
            price = price,
            change = change,
            changePercent = changePercent,
            previousClose = prevClose ?: 0.0,
            open = f[IDX_OPEN].toWireDouble() ?: 0.0,
            high = f[IDX_HIGH].toWireDouble() ?: 0.0,
            low = f[IDX_LOW].toWireDouble() ?: 0.0,
            volume = when {
                volumeHands == null -> 0.0
                hk -> volumeHands // 股，不换算
                else -> volumeHands * 100 // 手 → 股
            },
            turnover = when {
                turnoverWan == null -> 0.0
                hk -> turnoverWan // HKD 元，不换算
                else -> turnoverWan * 10_000 // 万元 → 元
            },
            tradingStatus = TradingStatus.UNKNOWN,
            timestampMillis = ts,
        )
    }
}

// ── 协议常量：为什么是这个下标，见 [TencentSource.toQuote] 的字段表 ────

/** `v_` 的键前缀长度，symbol 从这里开始取到 `=`。 */
private const val KEY_PREFIX_LEN = 2

private const val IDX_PRICE = 3
private const val IDX_PREV_CLOSE = 4 // 昨收；今开在 [5]（与新浪 [1]/[2] 顺序相反！）
private const val IDX_OPEN = 5 // 今开。⚠️「开收对调」陷阱：新浪是 [1]开/[2]收，腾讯是 [4]收/[5]开
private const val IDX_VOLUME = 6 // 手（A 股 ×100 = 股）
private const val IDX_TIME = 30 // A：yyyyMMddHHmmss；HK：2026/11/03 13:43:12
private const val IDX_CHANGE = 31 // 涨跌额（现成字段，本源用派生值，见 toQuote）
private const val IDX_CHANGE_PCT = 32 // 涨跌幅%（同上）
private const val IDX_HIGH = 33
private const val IDX_LOW = 34
private const val IDX_TURNOVER = 37 // 万元（A 股 ×1e4 = 元）

/** 要读到 [IDX_TURNOVER]。`29` 是天然空位，**计数含它**——split 保留空串。 */
private const val MIN_FIELDS = 38

private val A_TIME_RE = Regex("""^(\d{4})(\d{2})(\d{2})(\d{2})(\d{2})(\d{2})$""")
private val HK_TIME_RE = Regex("""^(\d{4})/(\d{1,2})/(\d{1,2}) (\d{1,2}):(\d{2}):(\d{2})$""")

/** 协议写法（见 [TencentSource.batchQuoteUri] 注释）。 */
private fun wireSymbol(stock: StockConfig): String = when (stock.region) {
    "HK" -> "hk" + stock.code
    "US" -> "us" + stock.code.uppercase() + usSuffix(stock.exchange)
    else -> stock.region.lowercase() + stock.code
}

/**
 * 交易所后缀按大写规范化；NYSE / NASDAQ 之外**不猜**——留空后缀会让服务端
 * 明确回 `v_pv_none_match`，而不是悄悄按 NASDAQ 试一次（后者会把
 * 「交易所没验证过」伪装成「这只票没行情」）。
 */
private fun usSuffix(exchange: String?): String = when (exchange.orEmpty().trim().uppercase()) {
    "" -> ".OQ" // 既有兜底：搜索侧保证 US 条目必带交易所
    "NYSE" -> ".N"
    "NASDAQ" -> ".OQ"
    else -> ""
}

/**
 * A 股 `20261103100451` → epoch 毫秒。
 * 固定宽度正则而不是 substring：字段偶尔会变成空串（停牌），
 * substring 会抛，而这里只需要返回 null 让调用方跳过。
 */
private fun aTimeMillis(raw: String): Long? {
    val m = A_TIME_RE.find(raw.trim()) ?: return null
    return checkedMillis(
        m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt(),
        m.groupValues[4].toInt(), m.groupValues[5].toInt(), m.groupValues[6].toInt(),
    )
}

/** 港股 `2026/11/03 13:43:12` → epoch 毫秒（斜杠格式，手动拆更稳）。 */
private fun hkTimeMillis(raw: String): Long? {
    val m = HK_TIME_RE.find(raw.trim()) ?: return null
    return checkedMillis(
        m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt(),
        m.groupValues[4].toInt(), m.groupValues[5].toInt(), m.groupValues[6].toInt(),
    )
}

/**
 * 年月日时分秒范围钉死（与新浪侧同一组界）。GregorianCalendar 对超界值
 * **不抛**：13 月会归一化成下一年、25 点归一化成次日——脏行必须在这里判死。
 * 漏掉的后果不是「这一行解析失败」，是一个**未来时间戳**进入只增不减的
 * 防倒退棘轮（Flutter 侧腾讯路曾漏过这道校验，见 tencent_source.dart 注释）。
 */
private fun checkedMillis(y: Int, mo: Int, d: Int, h: Int, mi: Int, s: Int): Long? {
    val ok = y in 2000..2100 && mo in 1..12 && d in 1..31 &&
        h in 0..23 && mi in 0..59 && s in 0..59
    if (!ok) return null
    return GregorianCalendar(y, mo - 1, d, h, mi, s)
        .apply { set(GregorianCalendar.MILLISECOND, 0) }
        .timeInMillis
}

/** 现价 + 昨收 → (涨跌额, 涨跌幅%)。昨收缺失/非正时归零。与 Dart 运算顺序一致。 */
private fun deriveChange(price: Double, prevClose: Double?): Pair<Double, Double> {
    if (prevClose == null || prevClose <= 0.0) return 0.0 to 0.0
    val change = price - prevClose
    return change to change / prevClose * 100
}

/** 报文数值字段 → Double。空串、`-`、NaN、Infinity 一律 null（同 Dart `_num`）。 */
private fun String.toWireDouble(): Double? =
    if (isEmpty()) null else toDoubleOrNull()?.takeIf { it.isFinite() }
