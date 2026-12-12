package app.supermarket.source

import app.supermarket.model.StockConfig
import app.supermarket.model.TradingStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

// ── 真实报文 fixture（UTF-8 JSON）─────────────────────────────────────
//
// 字段：f2 现价 · f3 涨跌幅% · f4 涨跌额 · f5 成交量(股) · f6 成交额(USD) ·
// f12 代码 · f13 市场 · f15 最高 · f16 最低 · f17 今开 · f18 昨收 ·
// f124 最后成交时刻（epoch **秒**）
private const val AAPL_ROW =
    """{"f2":342.37,"f3":-0.52,"f4":-1.8,"f5":44703806,"f6":15323860736.0,"f12":"AAPL","f13":105,"f15":345.79,"f16":338.3,"f17":338.73,"f18":344.17,"f124":1793998800}"""

private const val BABA_ROW =
    """{"f2":120.5,"f3":1.2,"f4":1.4,"f5":1000000,"f6":120500000.0,"f12":"BABA","f13":106,"f15":121.0,"f16":119.5,"f17":119.8,"f18":119.1,"f124":1793998800}"""

private val STOCK_AAPL = StockConfig("AAPL", "苹果", "US", exchange = "NASDAQ")
private val STOCK_BABA = StockConfig("BABA", "阿里巴巴", "US", exchange = "NYSE")

/** epoch 秒 1793998800 → 毫秒（绝对时刻，与测试机时区无关）。 */
private const val TS_MS = 1793998800_000L

private val EXPECTED_AAPL = ExpectedQuote(
    code = "AAPL", region = "US",
    price = 342.37, previousClose = 344.17,
    open = 338.73, high = 345.79, low = 338.3,
    change = -1.8, changePercent = -0.52, // f4/f3 现成字段，不回算
    volume = 44703806.0, turnover = 15323860736.0,
    tradingStatus = TradingStatus.UNKNOWN,
    timestampMillis = TS_MS,
)

private val EXPECTED_BABA = ExpectedQuote(
    code = "BABA", region = "US",
    price = 120.5, previousClose = 119.1,
    open = 119.8, high = 121.0, low = 119.5,
    change = 1.4, changePercent = 1.2,
    volume = 1000000.0, turnover = 120500000.0,
    tradingStatus = TradingStatus.UNKNOWN,
    timestampMillis = TS_MS,
)

/** 东财美股解析表。 */
@RunWith(Parameterized::class)
class EastmoneyUsSourceParseTable(private val case: EmCase) {

    @Test
    fun `按表解析`() {
        assertQuotes(case.expected, EastmoneyUsSource().parseBatchQuotes(case.wire, case.stocks))
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun cases(): List<EmCase> = listOf(

            EmCase(
                label = "数组 diff：AAPL+BABA 全字段映射（f12 对码，不按下标映射回订阅）",
                wire = utf8Bytes("""{"rc":0,"data":{"total":2,"diff":[$AAPL_ROW,$BABA_ROW]}}"""),
                stocks = listOf(STOCK_AAPL, STOCK_BABA),
                expected = listOf(EXPECTED_AAPL, EXPECTED_BABA),
            ),

            EmCase(
                label = "对象 diff：个别端点/单只时的形态也吃",
                wire = utf8Bytes("""{"rc":0,"data":{"total":1,"diff":{"0":$AAPL_ROW}}}"""),
                stocks = listOf(STOCK_AAPL),
                expected = listOf(EXPECTED_AAPL),
            ),

            EmCase(
                label = "data:null：一个都没匹配上",
                wire = utf8Bytes("""{"rc":0,"data":null}"""),
                stocks = listOf(STOCK_AAPL),
                expected = emptyList(),
            ),

            EmCase(
                label = "「-」整行丢弃：停牌行给 \"-\" 而不是 0，好行照常",
                wire = utf8Bytes(
                    """{"rc":0,"data":{"total":2,"diff":[""" +
                        """{"f2":"-","f3":"-","f4":"-","f5":"-","f6":"-","f12":"AAPL","f13":105,"f15":"-","f16":"-","f17":"-","f18":"-","f124":1793998800},""" +
                        BABA_ROW + """]}}""",
                ),
                stocks = listOf(STOCK_AAPL, STOCK_BABA),
                expected = listOf(EXPECTED_BABA),
            ),

            EmCase(
                label = "f2=0：0 价绝不覆盖已有行情",
                wire = utf8Bytes(
                    """{"rc":0,"data":{"total":1,"diff":[${AAPL_ROW.replace("\"f2\":342.37", "\"f2\":0")}]}}""",
                ),
                stocks = listOf(STOCK_AAPL),
                expected = emptyList(),
            ),

            EmCase(
                label = "未订阅代码丢弃：f12 对不上就只丢",
                wire = utf8Bytes("""{"rc":0,"data":{"total":1,"diff":[$AAPL_ROW]}}"""),
                stocks = listOf(STOCK_BABA),
                expected = emptyList(),
            ),

            EmCase(
                label = "f124=0：没有成交时刻就无法参与新旧比较",
                wire = utf8Bytes(
                    """{"rc":0,"data":{"total":1,"diff":[${AAPL_ROW.replace("1793998800}", "0}")}]}}""",
                ),
                stocks = listOf(STOCK_AAPL),
                expected = emptyList(),
            ),

            EmCase(
                label = "f124 毫秒当秒：×1000 超上限，整行丢",
                wire = utf8Bytes(
                    """{"rc":0,"data":{"total":1,"diff":[${AAPL_ROW.replace("1793998800}", "1793998800000}")}]}}""",
                ),
                stocks = listOf(STOCK_AAPL),
                expected = emptyList(),
            ),

            EmCase(
                label = "f124=1e308：秒×1000 溢出 Infinity，round 前挡掉",
                wire = utf8Bytes(
                    """{"rc":0,"data":{"total":1,"diff":[${AAPL_ROW.replace("1793998800}", "1e308}")}]}}""",
                ),
                stocks = listOf(STOCK_AAPL),
                expected = emptyList(),
            ),

            EmCase(
                label = "f124 非数字：脏值整行丢",
                wire = utf8Bytes(
                    """{"rc":0,"data":{"total":1,"diff":[${AAPL_ROW.replace("1793998800}", "\"abc\"}")}]}}""",
                ),
                stocks = listOf(STOCK_AAPL),
                expected = emptyList(),
            ),

            EmCase(
                label = "数字容忍：num 与 \"342.37\" 字符串形态都收",
                wire = utf8Bytes(
                    """{"rc":0,"data":{"total":1,"diff":[""" +
                        """{"f2":"342.37","f3":"-0.52","f4":"-1.8","f5":"44703806","f6":"15323860736.0","f12":"AAPL","f13":105,"f15":"345.79","f16":"338.3","f17":"338.73","f18":"344.17","f124":"1793998800"}]}}""",
                ),
                stocks = listOf(STOCK_AAPL),
                expected = listOf(EXPECTED_AAPL),
            ),

            EmCase(
                label = "hasFiniteNumbers 拦截：1e308 现价 + 0.001 昨收 → 派生涨幅 Infinity",
                wire = utf8Bytes(
                    """{"rc":0,"data":{"total":1,"diff":[""" +
                        """{"f2":1e308,"f5":1,"f6":1,"f12":"AAPL","f13":105,"f15":1e308,"f16":1,"f17":1,"f18":0.001,"f124":1793998800}]}}""",
                ),
                stocks = listOf(STOCK_AAPL),
                expected = emptyList(),
            ),

            EmCase(
                label = "垃圾字节返回空不抛",
                wire = utf8Bytes("<html>502</html>"),
                stocks = listOf(STOCK_AAPL),
                expected = emptyList(),
            ),
        )
    }
}

data class EmCase(
    val label: String,
    val wire: ByteArray,
    val stocks: List<StockConfig>,
    val expected: List<ExpectedQuote>,
) {
    override fun toString(): String = label
}

/** 东财：secid 映射 / 请求参数 / 头。 */
class EastmoneyUsSourceTest {

    private val source = EastmoneyUsSource()

    @Test
    fun `secid 前缀：105 NASDAQ、106 NYSE、未验证交易所给 0 让服务端明确不匹配`() {
        assertEquals("105.AAPL", EastmoneyUsSource.secidOf(StockConfig("AAPL", "苹果", "US", "NASDAQ")))
        assertEquals("106.BABA", EastmoneyUsSource.secidOf(StockConfig("BABA", "阿里", "US", "NYSE")))
        assertEquals("105.FOO", EastmoneyUsSource.secidOf(StockConfig("FOO", "x", "US")))
        assertEquals("0.BAR", EastmoneyUsSource.secidOf(StockConfig("BAR", "x", "US", "AMEX")))
        assertEquals(105, EastmoneyUsSource.marketOf("nasdaq"))
        assertEquals(106, EastmoneyUsSource.marketOf(" NYSE "))
        assertEquals(105, EastmoneyUsSource.marketOf(""))
        assertNull(EastmoneyUsSource.marketOf("AMEX"))
    }

    @Test
    fun `fltt=2 & invt=2 必须带：少了价格变整数（342370），缩放只能靠猜`() {
        val uri = source.batchQuoteUri(listOf(STOCK_AAPL, STOCK_BABA))
        assertEquals("https", uri.scheme)
        assertEquals("push2.eastmoney.com", uri.host)
        assertEquals("/api/qt/ulist.np/get", uri.path)
        val q = uri.query
        assertEquals(true, q.contains("secids=105.AAPL,106.BABA"))
        assertEquals(true, q.contains("fltt=2"))
        assertEquals(true, q.contains("invt=2"))
        assertEquals(true, q.contains("fields=f2,f3,f4,f5,f6,f12,f13,f15,f16,f17,f18,f124"))
    }

    @Test
    fun `只声明美股补位`() {
        assertEquals(setOf("US"), source.coversMarkets())
        assertEquals(source.coversMarkets(), source.markets)
    }

    @Test
    fun `空字节返回空不抛`() {
        assertEquals(emptyList<Any>(), source.parseBatchQuotes(ByteArray(0), listOf(STOCK_AAPL)))
    }
}
