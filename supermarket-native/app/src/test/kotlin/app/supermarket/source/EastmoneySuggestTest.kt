package app.supermarket.source

import app.supermarket.model.StockConfig
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

// ── 真实报文 fixture（UTF-8 JSON）─────────────────────────────────────
//
// {"QuotationCodeTable":{"Data":[{"Code":"600000","Name":"浦发银行",
//   "MarketType":"1","SecurityTypeName":"沪A"}, ...]}}
// MarketType 才是市场判据：1 沪（含科创板）、2 深、5 港、_TB 北交所。
// 不能看 Classify——科创板 Classify 是 "23" 不是 "AStock"。
private fun body(vararg rows: String): ByteArray =
    utf8Bytes("""{"QuotationCodeTable":{"Data":[${rows.joinToString(",")}]}}""")

private fun bodyNullData(): ByteArray =
    utf8Bytes("""{"QuotationCodeTable":{"Data":null}}""")

/** 搜索解析表：一行一个联想结果形态。 */
@RunWith(Parameterized::class)
class EastmoneySuggestParseTable(private val case: SuggestCase) {

    @Test
    fun `按表解析`() {
        assertEquals(case.expected, EastmoneySuggest().parse(case.wire))
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun cases(): List<SuggestCase> = listOf(

            SuggestCase(
                "沪 A：MarketType=1",
                body("""{"Code":"600000","Name":"浦发银行","MarketType":"1","SecurityTypeName":"沪A"}"""),
                listOf(StockConfig("600000", "浦发银行", "SH")),
            ),

            SuggestCase(
                "科创板 688981：Classify=23 也必须收（不能按 AStock 过滤）",
                body("""{"Code":"688981","Name":"中芯国际","MarketType":"1","Classify":"23"}"""),
                listOf(StockConfig("688981", "中芯国际", "SH")),
            ),

            SuggestCase(
                "深 A：MarketType=2",
                body("""{"Code":"000651","Name":"格力电器","MarketType":"2"}"""),
                listOf(StockConfig("000651", "格力电器", "SZ")),
            ),

            SuggestCase(
                "创业板 300750：0/3 号段",
                body("""{"Code":"300750","Name":"宁德时代","MarketType":"2"}"""),
                listOf(StockConfig("300750", "宁德时代", "SZ")),
            ),

            SuggestCase(
                "B 股-深 200011：MarketType=2 但号段不对，必须挡",
                body("""{"Code":"200011","Name":"深物业B","MarketType":"2"}"""),
                emptyList(),
            ),

            SuggestCase(
                "B 股-沪 900901：MarketType=1 但不是 6 字头，必须挡",
                body("""{"Code":"900901","Name":"某某B股","MarketType":"1"}"""),
                emptyList(),
            ),

            SuggestCase(
                "港股正股 00700",
                body("""{"Code":"00700","Name":"腾讯控股","MarketType":"5"}"""),
                listOf(StockConfig("00700", "腾讯控股", "HK")),
            ),

            SuggestCase(
                "港股 9 字头二次上市 09988：正股，收",
                body("""{"Code":"09988","Name":"阿里巴巴-W","MarketType":"5"}"""),
                listOf(StockConfig("09988", "阿里巴巴-W", "HK")),
            ),

            SuggestCase(
                "人民币柜台 80700：8 开头，行情源未验证，挡",
                body("""{"Code":"80700","Name":"腾讯控股-R","MarketType":"5"}"""),
                emptyList(),
            ),

            SuggestCase(
                "轮证 13005：名称含「购」是衍生品不是股票，挡",
                body("""{"Code":"13005","Name":"腾讯法兴七三购A","MarketType":"5"}"""),
                emptyList(),
            ),

            SuggestCase(
                "美股正股 AAPL：TypeUS=1 + JYS=NASDAQ，带交易所",
                body("""{"Code":"AAPL","Name":"苹果","Classify":"UsStock","TypeUS":"1","JYS":"NASDAQ"}"""),
                listOf(StockConfig("AAPL", "苹果", "US", exchange = "NASDAQ")),
            ),

            SuggestCase(
                "美股 ADR BABA：TypeUS=3（中概股全在这）+ JYS=NYSE",
                body("""{"Code":"BABA","Name":"阿里巴巴","Classify":"UsStock","TypeUS":"3","JYS":"NYSE"}"""),
                listOf(StockConfig("BABA", "阿里巴巴", "US", exchange = "NYSE")),
            ),

            SuggestCase(
                "优先股 BRKRP：TypeUS=2 行情未验证，挡",
                body("""{"Code":"BRKRP","Name":"某优先股","Classify":"UsStock","TypeUS":"2","JYS":"NASDAQ"}"""),
                emptyList(),
            ),

            SuggestCase(
                "AMEX：交易所后缀没验证过，宁可搜不到",
                body("""{"Code":"XYZ","Name":"某公司","Classify":"UsStock","TypeUS":"1","JYS":"AMEX"}"""),
                emptyList(),
            ),

            SuggestCase(
                "BRK_B 带下划线：多类股（gb_brk_b 实测空串），挡",
                body("""{"Code":"BRK_B","Name":"伯克希尔B","Classify":"UsStock","TypeUS":"1","JYS":"NYSE"}"""),
                emptyList(),
            ),

            SuggestCase(
                "北交所 _TB：不支持",
                body("""{"Code":"920000","Name":"北交所某","MarketType":"_TB"}"""),
                emptyList(),
            ),

            SuggestCase(
                "未知 MarketType：不猜",
                body("""{"Code":"600001","Name":"某银行","MarketType":"6"}"""),
                emptyList(),
            ),

            SuggestCase(
                "Name 空：丢",
                body("""{"Code":"600000","Name":"","MarketType":"1"}"""),
                emptyList(),
            ),

            SuggestCase(
                "Data=null：无结果",
                bodyNullData(),
                emptyList(),
            ),

            SuggestCase(
                "去重：同码两行只留一",
                body(
                    """{"Code":"600000","Name":"浦发银行","MarketType":"1"}""",
                    """{"Code":"600000","Name":"浦发银行","MarketType":"1"}""",
                ),
                listOf(StockConfig("600000", "浦发银行", "SH")),
            ),

            SuggestCase(
                "上限 20：25 行只出 20",
                body(*Array(25) { i ->
                    """{"Code":"6000%02d","Name":"股票%02d","MarketType":"1"}""".format(i + 1, i + 1)
                }),
                (1..20).map { i -> StockConfig("6000%02d".format(i), "股票%02d".format(i), "SH") },
            ),

            SuggestCase(
                "垃圾响应返回空不抛",
                utf8Bytes("<html>404</html>"),
                emptyList(),
            ),

            SuggestCase(
                "空字节返回空",
                ByteArray(0),
                emptyList(),
            ),
        )
    }
}

data class SuggestCase(
    val label: String,
    val wire: ByteArray,
    val expected: List<StockConfig>,
) {
    override fun toString(): String = label
}

/** 搜索：请求地址 / 头。 */
class EastmoneySuggestTest {

    private val search = EastmoneySuggest()

    @Test
    fun `suggestUri：type=14 全品种 + 公开 token + count=20，input 按查询参数编码`() {
        val uri = search.suggestUri("银行")
        val q = uri.rawQuery
        assertEquals(true, q.contains("input=%E9%93%B6%E8%A1%8C"))
        assertEquals(true, q.contains("type=14"))
        assertEquals(true, q.contains("token=D43BF722C8E33BDC906FB84D85E326E8"))
        assertEquals(true, q.contains("count=20"))
        assertEquals("searchapi.eastmoney.com", uri.host)
        assertEquals("/api/suggest/get", uri.path)
    }

    @Test
    fun `Referer 要带 quote 站点`() {
        assertEquals("https://quote.eastmoney.com/", search.requestHeaders()["Referer"])
    }
}
