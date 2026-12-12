package app.supermarket.source

import app.supermarket.model.StockConfig
import app.supermarket.model.TradingStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

// ── 真实报文 fixture（GBK 字节由 wireBytes 构造，数值字段 ASCII）────────
//
// 沪 34 字段（尾部多 1 个空字段）：
// 0 名称 · 1 今开 · 2 昨收 · 3 现价 · 4 最高 · 5 最低 · 6 买一 · 7 卖一 ·
// 8 成交量(股) · 9 成交额(元) · 10..29 五档 · 30 日期 · 31 时间 · 32 状态
private const val SH_LINE =
    """var hq_str_sh600519="贵州茅台,1450.000,1460.000,1455.500,1465.000,1448.000,1455.000,1455.500,25123456,36300000000.000,100,1455.000,200,1454.900,300,1454.800,400,1454.700,500,1454.600,600,1455.600,700,1455.700,800,1455.800,900,1455.900,1000,1456.000,2026-11-03,10:04:54,00,";"""

// 深 33 字段（无尾部空字段——字段数不固定的证据）
private const val SZ_LINE =
    """var hq_str_sz000651="格力电器,38.500,38.900,38.320,38.880,38.100,38.310,38.320,12345678,474000000.000,100,38.310,200,38.300,300,38.290,400,38.280,500,38.270,100,38.320,200,38.330,300,38.340,400,38.350,500,38.360,2026-11-03,15:00:00,00";"""

// 港股 19 字段（rt_hk 独立字段表；涨跌额/幅是现成字段 7/8，日期斜杠格式）
private const val HK_LINE =
    """var hq_str_rt_hk00700="TENCENT,腾讯控股,393.200,392.200,402.600,391.800,396.000,3.800,0.969,396.000,396.200,5610467382.400,14089693,0,0,0,0,2026/11/03,13:58:18";"""

// 美股 31 字段（gb_ 独立字段表；昨收在 [26]=331.9000，交叉验证 349.51−17.61=331.90）
private const val US_LINE =
    """var hq_str_gb_aapl="苹果,349.5100,5.31,2026-11-05 18:16:10,17.6100,341.5650,354.5000,340.9900,351.7300,242.8900,89637676,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,331.9000,0,0,0,31441204724.8845";"""

private val STOCK_SH = StockConfig("600519", "贵州茅台", "SH")
private val STOCK_SZ = StockConfig("000651", "格力电器", "SZ")
private val STOCK_HK = StockConfig("00700", "腾讯控股", "HK")
private val STOCK_US = StockConfig("AAPL", "苹果", "US")

/** 新浪解析表：每行一个真实报文形态的用例。 */
@RunWith(Parameterized::class)
class SinaSourceParseTable(private val case: SinaCase) {

    @Test
    fun `按表解析`() {
        assertQuotes(case.expected, SinaSource().parseBatchQuotes(case.wire, case.stocks))
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun cases(): List<SinaCase> = listOf(

            SinaCase(
                label = "沪市 34 字段：下标 3/2/30/31/32 与单位（股/元）",
                wire = wireBytes(SH_LINE),
                stocks = listOf(STOCK_SH),
                expected = listOf(
                    ExpectedQuote(
                        code = "600519", region = "SH",
                        price = 1455.5, previousClose = 1460.0,
                        open = 1450.0, high = 1465.0, low = 1448.0,
                        change = 1455.5 - 1460.0,
                        changePercent = (1455.5 - 1460.0) / 1460.0 * 100,
                        volume = 25123456.0, turnover = 36300000000.0,
                        tradingStatus = TradingStatus.NORMAL,
                        timestampMillis = wireMillis(2026, 11, 3, 10, 4, 54),
                    ),
                ),
            ),

            SinaCase(
                label = "深市 33 字段：同下标可用（字段数差异只在尾部）",
                wire = wireBytes(SZ_LINE),
                stocks = listOf(STOCK_SZ),
                expected = listOf(
                    ExpectedQuote(
                        code = "000651", region = "SZ",
                        price = 38.32, previousClose = 38.9,
                        open = 38.5, high = 38.88, low = 38.1,
                        change = 38.32 - 38.9,
                        changePercent = (38.32 - 38.9) / 38.9 * 100,
                        volume = 12345678.0, turnover = 474000000.0,
                        tradingStatus = TradingStatus.NORMAL,
                        timestampMillis = wireMillis(2026, 11, 3, 15, 0, 0),
                    ),
                ),
            ),

            SinaCase(
                label = "沪 34 / 深 33 同批混排：两种字段数一起解析",
                wire = wireBytes("$SH_LINE\n$SZ_LINE"),
                stocks = listOf(STOCK_SH, STOCK_SZ),
                expected = listOf(
                    ExpectedQuote(
                        code = "600519", region = "SH",
                        price = 1455.5, previousClose = 1460.0,
                        open = 1450.0, high = 1465.0, low = 1448.0,
                        change = 1455.5 - 1460.0,
                        changePercent = (1455.5 - 1460.0) / 1460.0 * 100,
                        volume = 25123456.0, turnover = 36300000000.0,
                        tradingStatus = TradingStatus.NORMAL,
                        timestampMillis = wireMillis(2026, 11, 3, 10, 4, 54),
                    ),
                    ExpectedQuote(
                        code = "000651", region = "SZ",
                        price = 38.32, previousClose = 38.9,
                        open = 38.5, high = 38.88, low = 38.1,
                        change = 38.32 - 38.9,
                        changePercent = (38.32 - 38.9) / 38.9 * 100,
                        volume = 12345678.0, turnover = 474000000.0,
                        tradingStatus = TradingStatus.NORMAL,
                        timestampMillis = wireMillis(2026, 11, 3, 15, 0, 0),
                    ),
                ),
            ),

            SinaCase(
                label = "空串：代码不存在时 HTTP 200 + var hq_str_xx=\"\"",
                wire = wireBytes("""var hq_str_sh600000="";"""),
                stocks = listOf(StockConfig("600000", "浦发银行", "SH")),
                expected = emptyList(),
            ),

            SinaCase(
                label = "price=0（退市/无成交）：0 价绝不覆盖已有行情",
                wire = wireBytes(SZ_LINE.replace("38.320,38.880", "0.000,38.880")),
                stocks = listOf(STOCK_SZ),
                expected = emptyList(),
            ),

            SinaCase(
                label = "price 空串：按字段缺失处理，整行丢",
                wire = wireBytes(SZ_LINE.replace("38.320,38.880", ",38.880")),
                stocks = listOf(STOCK_SZ),
                expected = emptyList(),
            ),

            SinaCase(
                label = "字段数 32（读不到 [32] 状态码）：守卫是 33 不是 32",
                wire = wireBytes(SZ_LINE.removeSuffix(",00\";") + "\";"),
                stocks = listOf(STOCK_SZ),
                expected = emptyList(),
            ),

            SinaCase(
                label = "脏时间戳-月份 13：GregorianCalendar 会归一化，必须先判死",
                wire = wireBytes(SZ_LINE.replace("2026-11-03", "2026-13-03")),
                stocks = listOf(STOCK_SZ),
                expected = emptyList(),
            ),

            SinaCase(
                label = "脏时间戳-小时 25：归一化成次日就是未来时间戳棘轮",
                wire = wireBytes(SZ_LINE.replace("15:00:00", "25:00:00")),
                stocks = listOf(STOCK_SZ),
                expected = emptyList(),
            ),

            SinaCase(
                label = "脏时间戳-A 股日期用斜杠（港股格式混入）：按脏行丢",
                wire = wireBytes(SZ_LINE.replace("2026-11-03", "2026/11/03")),
                stocks = listOf(STOCK_SZ),
                expected = emptyList(),
            ),

            SinaCase(
                label = "单行脏不炸整批：脏行跳过，好行照常返回",
                wire = wireBytes(
                    SZ_LINE.replace("2026-11-03", "2026-13-03") + "\n" + SZ_LINE,
                ),
                stocks = listOf(STOCK_SZ),
                expected = listOf(
                    ExpectedQuote(
                        code = "000651", region = "SZ",
                        price = 38.32, previousClose = 38.9,
                        open = 38.5, high = 38.88, low = 38.1,
                        change = 38.32 - 38.9,
                        changePercent = (38.32 - 38.9) / 38.9 * 100,
                        volume = 12345678.0, turnover = 474000000.0,
                        tradingStatus = TradingStatus.NORMAL,
                        timestampMillis = wireMillis(2026, 11, 3, 15, 0, 0),
                    ),
                ),
            ),

            SinaCase(
                label = "未订阅代码丢弃：只认订阅表里的 wireSymbol",
                wire = wireBytes(SH_LINE),
                stocks = listOf(STOCK_SZ), // 订阅的是深市票，报文是沪市票
                expected = emptyList(),
            ),

            SinaCase(
                label = "港股分支（rt_hk ≥19 字段）：涨跌用现成字段 7/8，单位不换算",
                wire = wireBytes(HK_LINE),
                stocks = listOf(STOCK_HK),
                expected = listOf(
                    ExpectedQuote(
                        code = "00700", region = "HK",
                        price = 396.0, previousClose = 392.2,
                        open = 393.2, high = 402.6, low = 391.8,
                        change = 3.8, changePercent = 0.969, // 报文字段，不是派生
                        volume = 14089693.0, // 股
                        turnover = 5610467382.4, // HKD 元
                        tradingStatus = TradingStatus.UNKNOWN,
                        timestampMillis = wireMillis(2026, 11, 3, 13, 58, 18),
                    ),
                ),
            ),

            SinaCase(
                label = "港股字段不足 18：独立分支守卫 ≥19",
                wire = wireBytes(HK_LINE.replace(",2026/11/03,13:58:18\";", "\";")),
                stocks = listOf(STOCK_HK),
                expected = emptyList(),
            ),

            SinaCase(
                label = "港股脏时间戳-月份 13：斜杠格式同样钉死范围",
                wire = wireBytes(HK_LINE.replace("2026/11/03", "2026/13/03")),
                stocks = listOf(STOCK_HK),
                expected = emptyList(),
            ),

            SinaCase(
                label = "美股分支（gb_ ≥31 字段）：昨收在 [26] 不在 [5]",
                wire = wireBytes(US_LINE),
                stocks = listOf(STOCK_US),
                expected = listOf(
                    ExpectedQuote(
                        code = "AAPL", region = "US",
                        price = 349.51, previousClose = 331.9, // [26]！[5]=341.565 是今开
                        open = 341.565, high = 354.5, low = 340.99,
                        change = 17.61, changePercent = 5.31, // 报文字段 4/2
                        volume = 89637676.0, turnover = 31441204724.8845,
                        tradingStatus = TradingStatus.UNKNOWN,
                        timestampMillis = wireMillis(2026, 11, 5, 18, 16, 10),
                    ),
                ),
            ),

            SinaCase(
                label = "美股字段不足 30：读不到 [30] 成交额，整行跳",
                wire = wireBytes(US_LINE.replace(",31441204724.8845\";", "\";")),
                stocks = listOf(STOCK_US),
                expected = emptyList(),
            ),

            SinaCase(
                label = "美股脏时间戳：f[3] 不是可解析时间，整行丢",
                wire = wireBytes(US_LINE.replace("2026-11-05 18:16:10", "yesterday")),
                stocks = listOf(STOCK_US),
                expected = emptyList(),
            ),

            SinaCase(
                label = "hasFiniteNumbers 拦截：极大现价让派生涨跌幅溢出 Infinity",
                wire = wireBytes(extremeLine()),
                stocks = listOf(STOCK_SH),
                expected = emptyList(),
            ),
        )

        /** 33 字段的极端值报文：price=1e308、prev=0.001 → 涨跌幅溢出成 Infinity。 */
        private fun extremeLine(): String {
            val f = MutableList(33) { "0" }
            f[0] = "极端值"
            f[2] = "0.001"
            f[3] = "1e308"
            f[30] = "2026-11-03"
            f[31] = "10:04:54"
            f[32] = "00"
            return "var hq_str_sh600519=\"" + f.joinToString(",") + "\";"
        }
    }
}

data class SinaCase(
    val label: String,
    val wire: ByteArray,
    val stocks: List<StockConfig>,
    val expected: List<ExpectedQuote>,
) {
    override fun toString(): String = label
}

/** 新浪：地址/头/字节级边界（不进表的部分）。 */
class SinaSourceTest {

    private val source = SinaSource()

    @Test
    fun `协议写法：A 股小写前缀、港股 rt_hk、美股 gb_ 小写`() {
        val uri = source.batchQuoteUri(
            listOf(STOCK_SH, STOCK_HK, STOCK_US),
        )
        assertEquals(
            "https://hq.sinajs.cn/list=sh600519,rt_hk00700,gb_aapl",
            uri.toString(),
        )
    }

    @Test
    fun `Referer 是硬要求`() {
        assertEquals("https://finance.sina.com.cn", source.requestHeaders()["Referer"])
    }

    @Test
    fun `coversMarkets 与 markets 一致（契约双形态）`() {
        assertEquals(setOf("SH", "SZ", "HK", "US"), source.coversMarkets())
        assertEquals(source.coversMarkets(), source.markets)
    }

    @Test
    fun `空字节与垃圾响应返回空列表不抛`() {
        assertEquals(emptyList<Any>(), source.parseBatchQuotes(ByteArray(0), listOf(STOCK_SH)))
        assertEquals(
            emptyList<Any>(),
            source.parseBatchQuotes("<html>502</html>".toByteArray(), listOf(STOCK_SH)),
        )
    }

    @Test
    fun `名称里的非法 GBK 高位字节不影响数值解析（ISO-8859-1 逐字节透传）`() {
        // 名称字节塞 0xFF 0xFE（任何字符集都不合法）：解析只认 ASCII 数值字段
        val wire = latin1Bytes("var hq_str_sz000651=\"") +
            byteArrayOf(0xFF.toByte(), 0xFE.toByte()) +
            latin1Bytes(",38.500,38.900,38.320,38.880,38.100,38.310,38.320,12345678,474000000.000,100,38.310,200,38.300,300,38.290,400,38.280,500,38.270,100,38.320,200,38.330,300,38.340,400,38.350,500,38.360,2026-11-03,15:00:00,00\";")
        val quotes = source.parseBatchQuotes(wire, listOf(STOCK_SZ))
        assertEquals(1, quotes.size)
        assertEquals(38.32, quotes.single().price, 1e-9)
        assertTrue(quotes.single().hasFiniteNumbers)
    }

    @Test
    fun `fixture 字段数自检：沪 34 与 深 33 是协议事实`() {
        assertEquals(34, bodyOf(SH_LINE).split(',').size)
        assertEquals(33, bodyOf(SZ_LINE).split(',').size)
        assertEquals(19, bodyOf(HK_LINE).split(',').size)
        assertEquals(31, bodyOf(US_LINE).split(',').size)
    }

    private fun bodyOf(line: String): String =
        line.substringAfter("=\"").substringBeforeLast("\";")
}
