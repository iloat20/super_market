package app.supermarket.source

import app.supermarket.common.BEIJING_ZONE
import app.supermarket.common.beijingToInstant
import app.supermarket.core.SinaNative
import app.supermarket.model.Quote
import app.supermarket.model.StockConfig
import app.supermarket.model.TradingStatus
import kotlinx.datetime.LocalDateTime
import java.net.URI

/**
 * 新浪财经行情源（公开接口，**不需要任何 Key**）——主备链的主力。
 *
 * 协议全部事实都在这个文件里，其它地方不应再出现：`hq.sinajs.cn`、`list=`、
 * `Referer`、`var hq_str_`、字段下标、`rt_hk` / `gb_` 分支。
 * 对应 Flutter `sina_source.dart`，字段下标 1:1 照抄。
 *
 * ## 六个必须挡住的坑（Flutter 侧全部实测过）
 *
 * 1. **必须带 `Referer: https://finance.sina.com.cn`**，否则 403；
 * 2. 响应是 **GBK**，用 UTF-8 解会乱码/替换。但数值字段全是 ASCII —— 用
 *    ISO-8859-1 逐字节透传即可（与 Dart `latin1.decode(allowInvalid: true)`
 *    1:1），**不要** `charset("GBK")`；名称不用报文里的，[StockConfig.name]
 *    来自 UTF-8 的目录/搜索接口；
 * 3. 字段数**不固定**：沪市 34、深市 33，日期/时间只能按下标 `[30]`/`[31]` 取，
 *    不能用「倒数第 3 个」；
 * 4. 单位是**股 / 元**（腾讯是手 / 万元，差 100 倍，切源时最容易错）；
 * 5. 代码不存在时返回 `var hq_str_xx="";`，HTTP 仍是 200 —— 空串必须跳过；
 * 6. 退市股 `price=0`，若当成真价会覆盖掉卡上已有的价 —— 直接丢弃。
 */
class SinaSource : PollingSource {

    override val id: String get() = "sina"

    override val displayName: String get() = "新浪财经"

    override fun coversMarkets(): Set<String> = setOf("SH", "SZ", "HK", "US")

    override val markets: Set<String> get() = coversMarkets()

    /**
     * 协议写法（与内部身份键 `code@region` 不同，换源不该跟着变）：
     * A 股 `sz000001` / `sh600519` —— 小写市场前缀 + 代码；
     * 港股 `rt_hk00700` —— **前缀是 `rt_hk`**（realtime-hk），不是 `hk`；
     * 美股 `gb_aapl` —— `gb_` + **小写**字母代码（不带交易所后缀，
     * `gb_brk_b` 这类带下划线的多类股返回空串，会被空串规则丢掉）。
     */
    override fun batchQuoteUri(stocks: List<StockConfig>): URI =
        URI.create("https://hq.sinajs.cn/list=" + stocks.joinToString(",") { wireSymbol(it) })

    /** `Referer` 是硬要求（缺了 403），`User-Agent` 是礼貌。 */
    override fun requestHeaders(): Map<String, String> = mapOf(
        "Referer" to "https://finance.sina.com.cn",
        "User-Agent" to "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36",
    )

    /**
     * 解析批量报价。响应长这样（GBK，一行一只）：
     * ```
     * var hq_str_sz000001="平安银行,11.560,11.540,11.490,11.700,11.420,
     *   11.470,11.480,65173875,752536297.040,...,2026-11-03,10:04:54,00";
     * ```
     *
     * 结果按响应里出现的 key 顺序返回，不保证与入参顺序一致。
     * 解析不出返回空列表，**不抛**；单行脏数据跳过，不炸整批。
     */
    override fun parseBatchQuotes(bytes: ByteArray, stocks: List<StockConfig>): List<Quote> {
        // 原生快路径：一条响应一次 JNI、一次写入定长记录。不可用/失败则往下走 Kotlin 实现。
        parseNative(bytes, stocks)?.let { return it }

        // GBK 里含 0x7F 以上字节，UTF-8 解会替换/丢字；ISO-8859-1 一字节一字符，
        // 与 Dart latin1 逐字节一致，数值字段原样保留。
        val text = bytes.toString(Charsets.ISO_8859_1)
        val bySymbol = stocks.associateBy { wireSymbol(it) }

        val out = mutableListOf<Quote>()
        for (line in text.split('\n')) {
            val eq = line.indexOf("=\"")
            if (eq < 0) continue
            val keyAt = line.indexOf("hq_str_")
            if (keyAt < 0 || keyAt + KEY_PREFIX_LEN >= eq) continue
            val end = line.lastIndexOf("\";")
            if (end <= eq + 2) continue // 代码不存在或最后一行不完整
            val body = line.substring(eq + 2, end)
            if (body.isEmpty()) continue // 代码不存在：HTTP 200 + 空串
            val symbol = line.substring(keyAt + KEY_PREFIX_LEN, eq)
            val f = body.split(',')
            // 字段数不固定：沪 34 / 深 33。守卫写 33 而不是 32——[IDX_STATUS]
            // 要读 [32]，恰好 32 字段的变体报文不能在这里炸整批。
            // 港股（rt_hk）19 个有效字段、美股（gb_）要读到 [30]，各自独立分支。
            if (symbol.startsWith(WIRE_PREFIX_HK)) {
                if (f.size < HK_MIN_FIELDS) continue
            } else if (symbol.startsWith(WIRE_PREFIX_US)) {
                if (f.size < US_MIN_FIELDS) continue
            } else {
                if (f.size < A_MIN_FIELDS) continue
            }

            val stock = bySymbol[symbol] ?: continue // 未订阅的代码只丢不报
            val quote = when {
                symbol.startsWith(WIRE_PREFIX_HK) -> toHkQuote(f, stock)
                symbol.startsWith(WIRE_PREFIX_US) -> toUsQuote(f, stock)
                else -> toAQuote(f, stock)
            }
            if (quote != null && quote.hasFiniteNumbers) out += quote
        }
        return out
    }

    /**
     * 原生解析（`supermarket_core` .so）。
     *
     * 与下面 Kotlin 实现的**语义必须逐条对齐**——字段下标、丢弃规则、状态映射三份事实
     * 都写在 Rust `src/sina.rs`，单测在 `tests/sina_parity.rs`（同一组报文样本）。
     * 返回 `null` = 原生不可用或返回 0 条，调用方退回 Kotlin 路径，功能不受影响。
     *
     * 为什么 0 条也算「退回」：Rust 侧用 0 同时表示「缓冲区不够、一条都没写」，
     * 与「这批发报全被丢弃」无法区分；两种情况退回 Kotlin 都是正确的，代价只是一次
     * 已经发生的解析，不会错误地少给一行行情。
     */
    private fun parseNative(bytes: ByteArray, stocks: List<StockConfig>): List<Quote>? {
        if (!SinaNative.available || stocks.isEmpty()) return null
        val symbols = Array(stocks.size) { wireSymbol(stocks[it]) }
        val out = SinaNative.buffer(stocks.size)
        val count = SinaNative.parse(bytes, symbols, out)
        if (count <= 0) return null
        return decodeRecords(out, count, stocks)
    }

    /**
     * A 股报文（沪 34 个字段 / 深 33 个，前 10 个含义固定）：
     * `0` 名称 · `1` 今开 · `2` 昨收 · `3` 现价 · `4` 最高 · `5` 最低 ·
     * `6` 买一 · `7` 卖一 · `8` 成交量(股) · `9` 成交额(元) ·
     * `10..29` 五档盘口 · `30` 日期 · `31` 时间 · `32` 状态。
     *
     * 下标用常量钉死的理由：沪深字段数不一致（34/33），「倒数第 N 个」
     * 在两边指到不同字段。
     */
    private fun toAQuote(f: List<String>, stock: StockConfig): Quote? {
        val price = f[IDX_PRICE].toWireDouble()
        val prevClose = f[IDX_PREV_CLOSE].toWireDouble()
        if (price == null || price <= 0.0) return null // 退市/停牌/无成交：0 价不覆盖旧价

        // A 股日期是 `2026-11-03` 直杠横杠格式，斜杠日期当脏数据丢
        val ts = wireMillis(f[IDX_DATE], f[IDX_TIME], slashDate = false)
            ?: return null // 没有可信时间就无法参与 shouldApplyQuote 的新旧比较
        val (change, changePercent) = deriveChange(price, prevClose)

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
            volume = f[IDX_VOLUME].toWireDouble() ?: 0.0, // 股，不换算
            turnover = f[IDX_TURNOVER].toWireDouble() ?: 0.0, // 元，不换算
            tradingStatus = statusOf(f[IDX_STATUS]),
            timestampMillis = ts,
        )
    }

    /**
     * 港股报文（`rt_hk` 前缀）——与 A 股**两套完全不同的字段表**：
     * ```text
     * TENCENT,腾讯控股,393.200,392.200,402.600,391.800,396.000,3.800,0.969,
     *   396.000,396.200,5610467382.400,14089693,…,2026/11/03,13:58:18,…
     * ```
     * `0` 英文名 · `1` 中文名 · `2` 今开 · `3` 昨收 · `4` 最高 · `5` 最低 ·
     * `6` 现价 · `7` 涨跌 · `8` 涨跌幅% · `9/10` 买一/卖一 ·
     * `11` 成交额(HKD) · `12` 成交量(**股**) · `17` 日期 · `18` 时间。
     *
     * 与 A 股最大的不同：涨跌额/涨跌幅是**现成的字段**（7/8），不用自己算；
     * 日期是 `2026/11/03` 斜杠格式。单位自洽：额 ÷ 量 ≈ 398 ≈ 现价 ✓。
     */
    private fun toHkQuote(f: List<String>, stock: StockConfig): Quote? {
        val price = f[HK_PRICE].toWireDouble()
        if (price == null || price <= 0.0) return null
        val ts = wireMillis(f[HK_DATE], f[HK_TIME], slashDate = true) ?: return null
        val prevClose = f[HK_PREV_CLOSE].toWireDouble()
        val change = f[HK_CHANGE].toWireDouble()
            ?: if (prevClose == null || prevClose <= 0.0) 0.0 else price - prevClose

        return Quote(
            code = stock.code,
            region = stock.region,
            price = price,
            change = change,
            // 涨跌幅直接用报文字段；缺了再用涨跌额回算
            changePercent = f[HK_CHANGE_PCT].toWireDouble()
                ?: if (prevClose == null || prevClose <= 0.0 || change == 0.0) {
                    0.0
                } else {
                    change / prevClose * 100
                },
            previousClose = prevClose ?: 0.0,
            open = f[HK_OPEN].toWireDouble() ?: 0.0,
            high = f[HK_HIGH].toWireDouble() ?: 0.0,
            low = f[HK_LOW].toWireDouble() ?: 0.0,
            volume = f[HK_VOLUME].toWireDouble() ?: 0.0, // 股，不换算
            turnover = f[HK_TURNOVER].toWireDouble() ?: 0.0, // HKD 元，不换算
            tradingStatus = TradingStatus.UNKNOWN,
            timestampMillis = ts,
        )
    }

    /**
     * 美股报文（`gb_` 前缀）——第三套独立字段表
     * （2026-11-05 实测 `gb_aapl` / `gb_baba` / `gb_pdd` / `gb_nio`）：
     * ```text
     * 苹果,349.5100,5.31,2026-11-05 18:16:10,17.6100,341.5650,354.5000,
     *   340.9900,351.7300,242.8900,89637676,…,2026,31441204724.8845,…
     * ```
     * `0` 名称 · `1` 现价 · `2` 涨跌幅% · `3` 时间（**北京时间**，整串）·
     * `4` 涨跌额 · `5` 今开 · `6` 最高 · `7` 最低 · `8/9` 52 周高/低 ·
     * `10` 成交量（**股**）· `12` 总市值 · `21..23` 盘前价/幅/额 ·
     * `24/25` 盘前/收盘时间（美东）· `26` **昨收** · `30` 成交额（USD）。
     *
     * 三个最容易踩的坑：
     * 1. **昨收在 [US_PREV_CLOSE] 不在 [US_OPEN]**——[US_OPEN] 是今开
     *    （A 股报文里 [2] 才是昨收）。交叉验证：349.51 − 17.61 = 331.90 = f[26] ✓；
     * 2. 涨跌额/幅是**现成的字段**（4/2），不用回算；
     * 3. 单位自洽：额 ÷ 量 ≈ 现价（3144 亿 ÷ 8964 万 ≈ 350）✓。
     */
    private fun toUsQuote(f: List<String>, stock: StockConfig): Quote? {
        val price = f[US_PRICE].toWireDouble()
        if (price == null || price <= 0.0) return null // 退市/无成交：0 价不覆盖旧价
        val ts = wireStampMillis(f[US_TIME]) ?: return null

        return Quote(
            code = stock.code,
            region = stock.region,
            price = price,
            change = f[US_CHANGE].toWireDouble() ?: 0.0,
            changePercent = f[US_CHANGE_PCT].toWireDouble() ?: 0.0,
            previousClose = f[US_PREV_CLOSE].toWireDouble() ?: 0.0, // [26]，不是 [5]
            open = f[US_OPEN].toWireDouble() ?: 0.0,
            high = f[US_HIGH].toWireDouble() ?: 0.0,
            low = f[US_LOW].toWireDouble() ?: 0.0,
            volume = f[US_VOLUME].toWireDouble() ?: 0.0, // 股，不换算
            turnover = f[US_TURNOVER].toWireDouble() ?: 0.0, // USD 元，不换算
            tradingStatus = TradingStatus.UNKNOWN,
            timestampMillis = ts,
        )
    }
}

// ── 协议常量：为什么是这个下标，见各解析函数的字段表注释 ──────────────

/** `var hq_str_` 的键前缀长度，symbol 从这里开始取到 `=`。 */
private const val KEY_PREFIX_LEN = 7

private const val WIRE_PREFIX_HK = "rt_hk"
private const val WIRE_PREFIX_US = "gb_"

// A 股字段下标（沪 34 / 深 33，前 10 个含义固定）
private const val IDX_OPEN = 1
private const val IDX_PREV_CLOSE = 2
private const val IDX_PRICE = 3
private const val IDX_HIGH = 4
private const val IDX_LOW = 5
private const val IDX_VOLUME = 8 // 股
private const val IDX_TURNOVER = 9 // 元
private const val IDX_DATE = 30 // 按下标取，不能倒数——沪 34/深 33 不固定
private const val IDX_TIME = 31
private const val IDX_STATUS = 32

/** 要读到 [IDX_STATUS]，33 而不是 32（指数报文只有 28 个）。 */
private const val A_MIN_FIELDS = 33

// 港股字段下标（rt_hk，≥19 字段）
private const val HK_OPEN = 2
private const val HK_PREV_CLOSE = 3
private const val HK_HIGH = 4
private const val HK_LOW = 5
private const val HK_PRICE = 6
private const val HK_CHANGE = 7 // 涨跌额是现成字段，不用回算
private const val HK_CHANGE_PCT = 8
private const val HK_TURNOVER = 11 // HKD 元
private const val HK_VOLUME = 12 // 股
private const val HK_DATE = 17 // 2026/11/03 斜杠格式
private const val HK_TIME = 18
private const val HK_MIN_FIELDS = 19

// 美股字段下标（gb_，≥31 字段）
private const val US_PRICE = 1
private const val US_CHANGE_PCT = 2
private const val US_TIME = 3
private const val US_CHANGE = 4
private const val US_OPEN = 5 // 今开；昨收不在这里！
private const val US_HIGH = 6
private const val US_LOW = 7
private const val US_VOLUME = 10 // 股
private const val US_PREV_CLOSE = 26 // 昨收在 [26]
private const val US_TURNOVER = 30 // USD 元
private const val US_MIN_FIELDS = 31

// ── 纯函数收口 ─────────────────────────────────────────────────────

/** 协议写法（见 [SinaSource.batchQuoteUri] 注释）。本文件私有，别名撞腾讯侧也无妨。 */
private fun wireSymbol(stock: StockConfig): String = when (stock.region) {
    "HK" -> WIRE_PREFIX_HK + stock.code
    "US" -> WIRE_PREFIX_US + stock.code.lowercase()
    else -> stock.region.lowercase() + stock.code
}

/**
 * `f[32]` 是两位状态码，实测 `00` = 正常。不知道的取值一律
 * [TradingStatus.UNKNOWN]，**不猜**——猜错会把正常交易标成「停牌」。
 */
private fun statusOf(raw: String): TradingStatus = when (raw.trim()) {
    "00" -> TradingStatus.NORMAL
    "01" -> TradingStatus.SUSPENDED // 临时停牌（经验值，未逐条验证）
    "02" -> TradingStatus.DELISTED
    else -> TradingStatus.UNKNOWN
}

/**
 * 现价 + 昨收 → (涨跌额, 涨跌幅%)。昨收缺失/非正时归零，不除零。
 * 运算顺序与 Dart `change / prevClose * 100` 一致。
 * `internal`：新浪 / 腾讯同包共用（两份副本逐行相同，合并为一份单出处）。
 */
internal fun deriveChange(price: Double, prevClose: Double?): Pair<Double, Double> {
    if (prevClose == null || prevClose <= 0.0) return 0.0 to 0.0
    val change = price - prevClose
    return change to change / prevClose * 100
}

/**
 * 报文数值字段 → Double。空串、`-`、NaN、Infinity 一律 null
 * （与 Dart `_num` 同义：解析不出就让调用方按「字段缺失」降级）。新浪 / 腾讯共用。
 */
internal fun String.toWireDouble(): Double? =
    if (isEmpty()) null else toDoubleOrNull()?.takeIf { it.isFinite() }

/** 日期 + 时间两个字段（A/港股）→ epoch 毫秒。 */
private fun wireMillis(dateField: String, timeField: String, slashDate: Boolean): Long? {
    val dm = (if (slashDate) HK_DATE_RE else STD_DATE_RE).find(dateField.trim()) ?: return null
    val tm = CLOCK_RE.find(timeField.trim()) ?: return null
    return checkedMillis(
        dm.groupValues[1].toInt(), dm.groupValues[2].toInt(), dm.groupValues[3].toInt(),
        tm.groupValues[1].toInt(), tm.groupValues[2].toInt(), tm.groupValues[3].toInt(),
    )
}

/** 整串时间戳（美股 `f[3]` 是 `2026-11-05 18:16:10`）→ epoch 毫秒。 */
private fun wireStampMillis(raw: String): Long? {
    val m = STD_DATE_TIME_RE.find(raw.trim()) ?: return null
    return checkedMillis(
        m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt(),
        m.groupValues[4].toInt(), m.groupValues[5].toInt(), m.groupValues[6].toInt(),
    )
}

/**
 * 年月日时分秒（**北京挂钟字段**）→ epoch 毫秒。新浪 / 腾讯 / 原生解码路径共用这一份。
 *
 * 时区固定 [BEIJING_ZONE]（`BeijingClock` 的不变式：本项目所有行情时间戳同域），
 * **不读设备默认时区**——设备时区不是北京时，freshness / 未来戳守卫不能跟着漂。
 *
 * 范围钉死后才建对象：超界值（13 月 / 25 点）必须在这里判死——漏掉的后果不是
 * 「这行解析失败」，而是一个**未来时间戳**进入只增不减的防倒退棘轮
 * （Flutter 侧腾讯路曾漏过这道校验，见 tencent_source.dart 注释）。
 * 2 月 31 日这类日历上不存在的日期同样判 null，不交给系统「归一化」。界值与腾讯侧历史
 * `_isPlausible` 同一组。
 */
internal fun checkedMillis(y: Int, mo: Int, d: Int, h: Int, mi: Int, s: Int): Long? {
    val ok = y in 2000..2100 && mo in 1..12 && d in 1..31 &&
        h in 0..23 && mi in 0..59 && s in 0..59
    if (!ok) return null
    return try {
        beijingToInstant(LocalDateTime(y, mo, d, h, mi, s)).toEpochMilliseconds()
    } catch (_: IllegalArgumentException) {
        null
    }
}

/**
 * 把原生层写进缓冲的定长记录解成 [Quote]。
 *
 * `internal` 且不依赖 JNI：JVM 单测可以往 [out] 里写一条合成记录，直接验证
 * **偏移量契约**（Rust `QuoteRec::write_to` 的另一半）。ABI 错位在这里炸，
 * 比在真机上「价格显示 0」好查得多。
 */
internal fun decodeRecords(
    out: java.nio.ByteBuffer,
    count: Int,
    stocks: List<StockConfig>,
): List<Quote> {
    val result = ArrayList<Quote>(count)
    for (i in 0 until count) {
        val at = i * SinaNative.RECORD_BYTES
        // codeIdx 是「本次请求的 wire symbol 下标」，越界只可能是 ABI 错位 —— 丢这条
        val stock = stocks.getOrNull(out.getInt(at)) ?: continue
        val ts = out.getLong(at + 80)
        if (ts == 0L) continue // 时间不可信：Rust 已判死，这里再守一道
        val quote = Quote(
            code = stock.code,
            region = stock.region,
            price = out.getDouble(at + 8),
            change = out.getDouble(at + 16),
            changePercent = out.getDouble(at + 24),
            previousClose = out.getDouble(at + 32),
            open = out.getDouble(at + 40),
            high = out.getDouble(at + 48),
            low = out.getDouble(at + 56),
            volume = out.getDouble(at + 64),
            turnover = out.getDouble(at + 72),
            tradingStatus = nativeStatus(out.getInt(at + 4)),
            timestampMillis = compactMillis(ts),
        )
        if (quote.hasFiniteNumbers) result += quote
    }
    return result
}

/**
 * 原生层的 wire 状态码 → 业务枚举。**不要**用 `TradingStatus.ordinal` 直接对照：
 * 原生枚举是「报文里出现过什么」（00/01/02/其它），业务枚举是 UI 语义（含熔断）。
 */
private fun nativeStatus(code: Int): TradingStatus = when (code) {
    SinaNative.STATUS_NORMAL -> TradingStatus.NORMAL
    SinaNative.STATUS_SUSPENDED -> TradingStatus.SUSPENDED
    SinaNative.STATUS_DELISTED -> TradingStatus.DELISTED
    else -> TradingStatus.UNKNOWN
}

/**
 * `yyyyMMddHHmmss` 压缩整数 → epoch 毫秒。
 *
 * 原生层只做「严格范围 + 分解」，时区折算仍走 [checkedMillis] 的北京时域
 * 折算，保证两条路径对同一报文得到**同一个毫秒值**。
 */
private fun compactMillis(ts: Long): Long? {
    val s = (ts % 100).toInt()
    val mi = (ts / 100 % 100).toInt()
    val h = (ts / 10_000 % 100).toInt()
    val d = (ts / 1_000_000 % 100).toInt()
    val mo = (ts / 100_000_000 % 100).toInt()
    val y = (ts / 10_000_000_000L).toInt()
    return checkedMillis(y, mo, d, h, mi, s)
}

private val STD_DATE_RE = Regex("""^(\d{4})-(\d{2})-(\d{2})$""")
private val HK_DATE_RE = Regex("""^(\d{4})/(\d{1,2})/(\d{1,2})$""")
private val CLOCK_RE = Regex("""^(\d{1,2}):(\d{1,2}):(\d{1,2})$""")
private val STD_DATE_TIME_RE = Regex("""^(\d{4})-(\d{2})-(\d{2}) (\d{1,2}):(\d{1,2}):(\d{1,2})$""")
