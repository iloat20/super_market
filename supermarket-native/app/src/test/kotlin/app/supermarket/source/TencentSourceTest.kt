package app.supermarket.source

import app.supermarket.model.StockConfig
import app.supermarket.model.TradingStatus
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

// ── 真实报文 fixture（GBK；`~` 分隔，`~~` 处 [29] 是天然空位）──────────
//
// 字段下标：0 市场 · 1 名称 · 2 代码 · 3 现价 · 4 昨收 · 5 今开 ·
// 6 成交量(手) · 7 外盘 · 8 内盘 · 9..28 五档 · 29 空 · 30 时间 ·
// 31 涨跌额 · 32 涨跌幅% · 33 最高 · 34 最低 · 35 价/量/额 ·
// 36 成交量(手) · 37 成交额(万元)
private const val A_LINE =
    """v_sz000001="51~平安银行~000001~11.48~11.54~11.56~651667~320000~331667~100~11.48~200~11.49~300~11.50~400~11.51~500~11.52~600~11.53~700~11.54~800~11.55~900~11.56~100~11.57~~20261103100451~-0.06~-0.52~11.70~11.42~11.48/651667/752453594~651667~75245";"""

// 港股同一骨架但时间是 `2026/11/03 13:43:12`，量/额**不换算**（股 / HKD 元）
private const val HK_LINE =
    """v_hk00700="1~腾讯控股~00700~396.00~392.20~393.20~13442881~100~200~100~396.00~200~396.10~300~396.20~400~396.30~500~396.40~600~396.50~700~396.60~800~396.70~900~396.80~100~396.90~~2026/11/03 13:43:12~0.00~0.00~402.60~391.80~396.00/13442881/5353940287~13442881~5353940287";"""

private val STOCK_A = StockConfig("000001", "平安银行", "SZ")
private val STOCK_HK = StockConfig("00700", "腾讯控股", "HK")

/** 腾讯解析表。 */
@RunWith(Parameterized::class)
class TencentSourceParseTable(private val case: TencentCase) {

    @Test
    fun `按表解析`() {
        assertQuotes(case.expected, TencentSource().parseBatchQuotes(case.wire, case.stocks))
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun cases(): List<TencentCase> = listOf(

            TencentCase(
                label = "A 股：[29] 空位不跳（跳了 [30] 起整体错位）+ 手×100 / 万元×1e4",
                wire = wireBytes(A_LINE),
                stocks = listOf(STOCK_A),
                expected = listOf(
                    ExpectedQuote(
                        code = "000001", region = "SZ",
                        price = 11.48, previousClose = 11.54,
                        open = 11.56, high = 11.7, low = 11.42,
                        change = 11.48 - 11.54,
                        changePercent = (11.48 - 11.54) / 11.54 * 100,
                        volume = 651667 * 100.0, // 手 → 股
                        turnover = 75245 * 10000.0, // 万元 → 元
                        tradingStatus = TradingStatus.UNKNOWN,
                        timestampMillis = wireMillis(2026, 11, 3, 10, 4, 51),
                    ),
                ),
            ),

            TencentCase(
                label = "开收对调陷阱：[4]是昨收、[5]是今开（与新浪 [1]开/[2]收 相反），五值互异",
                wire = wireBytes(
                    A_LINE
                        .replace("11.48~11.54~11.56", "33.00~11.00~22.00")
                        .replace("~11.70~11.42~", "~44.00~5.00~"),
                ),
                stocks = listOf(STOCK_A),
                expected = listOf(
                    ExpectedQuote(
                        code = "000001", region = "SZ",
                        price = 33.0, previousClose = 11.0, // 收 ≠ 开，谁对调谁现形
                        open = 22.0, high = 44.0, low = 5.0,
                        change = 33.0 - 11.0,
                        changePercent = (33.0 - 11.0) / 11.0 * 100,
                        volume = 651667 * 100.0,
                        turnover = 75245 * 10000.0,
                        tradingStatus = TradingStatus.UNKNOWN,
                        timestampMillis = wireMillis(2026, 11, 3, 10, 4, 51),
                    ),
                ),
            ),

            TencentCase(
                label = "港股：时间 2026/11/03 13:43:12 斜杠格式，量/额不换算",
                wire = wireBytes(HK_LINE),
                stocks = listOf(STOCK_HK),
                expected = listOf(
                    ExpectedQuote(
                        code = "00700", region = "HK",
                        price = 396.0, previousClose = 392.2,
                        open = 393.2, high = 402.6, low = 391.8,
                        change = 396.0 - 392.2,
                        changePercent = (396.0 - 392.2) / 392.2 * 100,
                        volume = 13442881.0, // 股，不动
                        turnover = 5353940287.0, // HKD 元，不动
                        tradingStatus = TradingStatus.UNKNOWN,
                        timestampMillis = wireMillis(2026, 11, 3, 13, 43, 12),
                    ),
                ),
            ),

            TencentCase(
                label = "字段数 37（读不到 [37] 成交额）：宁可不要",
                wire = wireBytes(A_LINE.removeSuffix("~75245\";") + "\";"),
                stocks = listOf(STOCK_A),
                expected = emptyList(),
            ),

            TencentCase(
                label = "空串：代码不存在",
                wire = wireBytes("""v_sh600000="";"""),
                stocks = listOf(StockConfig("600000", "浦发银行", "SH")),
                expected = emptyList(),
            ),

            TencentCase(
                label = "price=0：0 价不覆盖已有行情",
                wire = wireBytes(A_LINE.replace("~11.48~11.54~", "~0.00~11.54~")),
                stocks = listOf(STOCK_A),
                expected = emptyList(),
            ),

            TencentCase(
                label = "未订阅代码丢弃",
                wire = wireBytes(A_LINE),
                stocks = listOf(StockConfig("600519", "贵州茅台", "SH")),
                expected = emptyList(),
            ),

            TencentCase(
                label = "A 股脏时间戳-月 13：固定宽度正则 + 范围钉死",
                wire = wireBytes(A_LINE.replace("20261103100451", "20261303100451")),
                stocks = listOf(STOCK_A),
                expected = emptyList(),
            ),

            TencentCase(
                label = "A 股脏时间戳-12 位残缺：正则不匹配直接丢（不炸 substring）",
                wire = wireBytes(A_LINE.replace("20261103100451", "202611031004")),
                stocks = listOf(STOCK_A),
                expected = emptyList(),
            ),

            TencentCase(
                label = "港股脏时间戳-月 13：斜杠路径同样钉死范围",
                wire = wireBytes(HK_LINE.replace("2026/11/03 13:43:12", "2026/13/03 13:43:12")),
                stocks = listOf(STOCK_HK),
                expected = emptyList(),
            ),

            TencentCase(
                label = "单行脏不炸整批",
                wire = wireBytes(
                    A_LINE.replace("20261103100451", "20261303100451") + "\n" + A_LINE,
                ),
                stocks = listOf(STOCK_A),
                expected = listOf(
                    ExpectedQuote(
                        code = "000001", region = "SZ",
                        price = 11.48, previousClose = 11.54,
                        open = 11.56, high = 11.7, low = 11.42,
                        change = 11.48 - 11.54,
                        changePercent = (11.48 - 11.54) / 11.54 * 100,
                        volume = 651667 * 100.0,
                        turnover = 75245 * 10000.0,
                        tradingStatus = TradingStatus.UNKNOWN,
                        timestampMillis = wireMillis(2026, 11, 3, 10, 4, 51),
                    ),
                ),
            ),

            TencentCase(
                label = "hasFiniteNumbers 拦截：极大现价 → 派生涨跌幅 Infinity",
                wire = wireBytes(extremeLine()),
                stocks = listOf(STOCK_A),
                expected = emptyList(),
            ),
        )

        /** 38 字段的极端值报文（[29] 空位照旧）：price=1e308、prev=0.001。 */
        private fun extremeLine(): String {
            val f = MutableList(38) { "0" }
            f[2] = "000001"
            f[3] = "1e308"
            f[4] = "0.001"
            f[29] = "" // 天然空位
            f[30] = "20261103100451"
            return "v_sz000001=\"" + f.joinToString("~") + "\";"
        }
    }
}

data class TencentCase(
    val label: String,
    val wire: ByteArray,
    val stocks: List<StockConfig>,
    val expected: List<ExpectedQuote>,
) {
    override fun toString(): String = label
}

/** 腾讯：地址/头/市场覆盖/fixture 自检。 */
class TencentSourceTest {

    private val source = TencentSource()

    @Test
    fun `协议写法：A 股小写前缀、港股 hk 5 位、美股带交易所后缀`() {
        val uri = source.batchQuoteUri(
            listOf(
                StockConfig("600519", "贵州茅台", "SH"),
                StockConfig("00700", "腾讯控股", "HK"),
                StockConfig("AAPL", "苹果", "US", exchange = "NASDAQ"),
                StockConfig("BABA", "阿里巴巴", "US", exchange = "NYSE"),
                StockConfig("XYZ", "某公司", "US"), // 无交易所：NASDAQ 兜底
                StockConfig("FOO", "某公司", "US", exchange = "AMEX"), // 未验证：不猜后缀
            ),
        )
        assertEquals(
            "https://qt.gtimg.cn/q=sh600519,hk00700,usAAPL.OQ,usBABA.N,usXYZ.OQ,usFOO",
            uri.toString(),
        )
    }

    @Test
    fun `Referer 带 gu 点 qq`() {
        assertEquals("https://gu.qq.com", source.requestHeaders()["Referer"])
    }

    @Test
    fun `不覆盖美股：qt 端点对美股回 v_pv_none_match`() {
        assertEquals(setOf("SH", "SZ", "HK"), source.coversMarkets())
        assertEquals(source.coversMarkets(), source.markets)
    }

    @Test
    fun `fixture 自检：38 字段且 29 号是空位`() {
        val f = A_LINE.substringAfter("=\"").substringBeforeLast("\";").split('~')
        assertEquals(38, f.size)
        assertEquals("", f[29]) // `~~` 连续分隔符——不能跳过空字段
        assertEquals("20261103100451", f[30])
    }

    @Test
    fun `空字节与垃圾响应返回空列表不抛`() {
        assertEquals(emptyList<Any>(), source.parseBatchQuotes(ByteArray(0), listOf(STOCK_A)))
        assertEquals(
            emptyList<Any>(),
            source.parseBatchQuotes("v_pv_none_match=\"1\";".toByteArray(), listOf(STOCK_A)),
        )
    }
}
