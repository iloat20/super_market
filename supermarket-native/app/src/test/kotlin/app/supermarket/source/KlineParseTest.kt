package app.supermarket.source

import app.supermarket.model.IntradayPoint
import app.supermarket.model.Kline
import app.supermarket.model.StockConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * K 线协议解析表驱动测试。
 *
 * **这些是协议事实的守门测试** —— 字段下标、单位、开收顺序错了，
 * 画出来的图就是错的，而且不会崩、只会静默画歪（最难查的那类 bug）。
 */
class KlineParseTest {

    private val sh = StockConfig("600519", "贵州茅台", "SH")
    private val hk = StockConfig("00700", "腾讯控股", "HK")
    private val us = StockConfig("AAPL", "苹果", "US", exchange = "NASDAQ")

    // ── 新浪日线 ──────────────────────────────────────────

    @Test
    fun `sina daily parses o h l c volume and skips invalid`() {
        val body = """
            {"result":{"status":{"code":0},"data":[
              {"day":"2026-11-03","open":"1439.100","high":"1447.000","low":"1430.020","close":"1442.500","volume":"8269122","ma_price5":1374.36},
              {"day":"2026-11-04","open":"1442.500","high":"1455.000","low":"1440.000","close":"1450.800","volume":"7123456"},
              {"day":"bad","open":"x","high":"1","low":"2","close":"3","volume":"4"}
            ]}}
        """.trimIndent()
        val out = SinaKline.parseDaily(body.toByteArray(), sh)
        assertEquals(2, out.size)
        assertEquals("2026-11-03", out[0].time)
        assertEquals(1439.100, out[0].open, 1e-9)
        assertEquals(1442.500, out[0].close, 1e-9)
        assertEquals(1447.000, out[0].high, 1e-9)
        assertEquals(1430.020, out[0].low, 1e-9)
        // 新浪成交量单位是**股**，不换算
        assertEquals(8269122.0, out[0].volume, 1e-9)
    }

    @Test
    fun `sina daily sorts by date ascending`() {
        val body = """
            {"result":{"data":[
              {"day":"2026-11-04","open":"2","high":"3","low":"1","close":"2","volume":"1"},
              {"day":"2026-11-03","open":"1","high":"2","low":"1","close":"1","volume":"1"}
            ]}}
        """.trimIndent()
        val out = SinaKline.parseDaily(body.toByteArray(), sh)
        assertEquals(listOf("2026-11-03", "2026-11-04"), out.map { it.time })
    }

    @Test
    fun `sina daily returns empty on blank or garbage`() {
        assertTrue(SinaKline.parseDaily(ByteArray(0), sh).isEmpty())
        assertTrue(SinaKline.parseDaily("not json".toByteArray(), sh).isEmpty())
        assertTrue(SinaKline.parseDaily("{\"result\":{}}".toByteArray(), sh).isEmpty())
    }

    // ── 新浪分时 ──────────────────────────────────────────

    @Test
    fun `sina intraday keeps only the latest day when crossing midnight`() {
        // 「昨天尾盘 + 今天早盘」→ 只保留今天
        val body = """
            {"result":{"data":[
              {"day":"2026-11-03 15:00","close":"1430.000","volume":"100","amount":"143000"},
              {"day":"2026-11-04 09:31","close":"1432.000","volume":"200","amount":"286400"},
              {"day":"2026-11-04 09:32","close":"1433.500","volume":"150","amount":"215025"}
            ]}}
        """.trimIndent()
        val out = SinaKline.parseIntraday(body.toByteArray(), sh)
        assertEquals(2, out.size)
        assertEquals("09:31", out[0].time)
        assertEquals("09:32", out[1].time)
    }

    @Test
    fun `sina intraday volume is per-minute increment and avg accumulates`() {
        val body = """
            {"result":{"data":[
              {"day":"2026-11-04 09:31","close":"10.00","volume":"100","amount":"1000"},
              {"day":"2026-11-04 09:32","close":"12.00","volume":"300","amount":"3600"}
            ]}}
        """.trimIndent()
        val out = SinaKline.parseIntraday(body.toByteArray(), sh)
        assertEquals(100.0, out[0].volume, 1e-9) // 增量
        assertEquals(300.0, out[1].volume, 1e-9)
        // 均价 = 累计额 / 累计量
        assertEquals(10.0, out[0].avgPrice, 1e-9)   // 1000/100
        assertEquals(11.5, out[1].avgPrice, 1e-9)   // 4600/400
    }

    @Test
    fun `sina intraday drops midnight placeholder rows`() {
        val body = """
            {"result":{"data":[
              {"day":"2026-11-04 00:00","close":"10.00","volume":"0","amount":"0"},
              {"day":"2026-11-04 09:31","close":"10.00","volume":"1","amount":"10"}
            ]}}
        """.trimIndent()
        val out = SinaKline.parseIntraday(body.toByteArray(), sh)
        assertEquals(1, out.size)
        assertEquals("09:31", out[0].time)
    }

    // ── 腾讯日线：⚠️ `[日期,开,收,高,低,量]` 开收对调 ─────

    @Test
    fun `tencent daily is date open close high low volume - NOT OHLC`() {
        // 顺序是 O-C-H-L，不是 O-H-L-C！
        val body = """
            {"data":{"sh600519":{"qfqday":[
              ["2026-11-03","1439.10","1442.50","1447.00","1430.02","82691.22"]
            ]}}}
        """.trimIndent()
        val out = TencentKline.parseDaily(body.toByteArray(), sh)
        assertEquals(1, out.size)
        val k = out[0]
        assertEquals(1439.10, k.open, 1e-9)   // 第 1 位是**开**
        assertEquals(1442.50, k.close, 1e-9)  // 第 2 位是**收**
        assertEquals(1447.00, k.high, 1e-9)   // 第 3 位是**高**
        assertEquals(1430.02, k.low, 1e-9)    // 第 4 位是**低**
    }

    @Test
    fun `tencent daily volume converts hands to shares for A`() {
        val body = """
            {"data":{"sh600519":{"qfqday":[["2026-11-03","1","2","3","0.5","100"]]}}}
        """.trimIndent()
        val out = TencentKline.parseDaily(body.toByteArray(), sh)
        // A 股腾讯量是**手**，×100 换股
        assertEquals(10000.0, out[0].volume, 1e-9)
    }

    @Test
    fun `tencent daily volume does NOT convert for HK`() {
        val body = """
            {"data":{"hk00700":{"qfqday":[["2026-11-03","1","2","3","0.5","100"]]}}}
        """.trimIndent()
        val out = TencentKline.parseDaily(body.toByteArray(), hk)
        // 港股不换算
        assertEquals(100.0, out[0].volume, 1e-9)
    }

    @Test
    fun `tencent daily drops rows with too few fields or invalid`() {
        val body = """
            {"data":{"sh600519":{"qfqday":[
              ["2026-11-03","1","2","3"],
              ["2026-11-04","5","6","7","4","10"]
            ]}}}
        """.trimIndent()
        val out = TencentKline.parseDaily(body.toByteArray(), sh)
        assertEquals(1, out.size)
        assertEquals("2026-11-04", out[0].time)
    }

    // ── 腾讯分时：累计 → 增量差分 ─────────────────────────

    @Test
    fun `tencent intraday converts cumulative to per-minute increments`() {
        // f[0] 时分 f[1] 价格 f[2] 累计手 f[3] 累计额（元）
        // 自洽：100 手 = 10000 股 × 10 元 = 100000 元
        val body = """
            {"data":{"sh600519":{"data":[
              "09:31 10.00 100 100000",
              "09:32 12.00 400 420000"
            ]}}}
        """.trimIndent()
        val out = TencentKline.parseIntraday(body.toByteArray(), sh)
        assertEquals(2, out.size)
        // A 股：手 → 股
        assertEquals(10000.0, out[0].volume, 1e-9)   // 100 手 = 10000 股
        assertEquals(30000.0, out[1].volume, 1e-9)   // (400-100) 手 = 30000 股
        // 均价 = 累计额 / 累计量（股）
        assertEquals(10.0, out[0].avgPrice, 1e-9)    // 100000 / 10000
        assertEquals(10.5, out[1].avgPrice, 1e-9)    // 420000 / 40000
    }

    @Test
    fun `tencent intraday clamps negative delta to zero`() {
        // 累计量回退（异常报文）→ 增量按 0，不产生负量
        val body = """
            {"data":{"sh600519":{"data":[
              "09:31 10.00 100 1000",
              "09:32 10.00 50 500"
            ]}}}
        """.trimIndent()
        val out = TencentKline.parseIntraday(body.toByteArray(), sh)
        assertEquals(0.0, out[1].volume, 1e-9)
    }

    // ── Kline.isValid 守卫 ────────────────────────────────

    @Test
    fun `invalid klines are dropped not thrown`() {
        val body = """
            {"result":{"data":[
              {"day":"2026-11-03","open":"10","high":"9","low":"8","close":"7","volume":"1"}
            ]}}
        """.trimIndent()
        // high < low / high < open / high < close → 全违反，isValid=false
        assertTrue(SinaKline.parseDaily(body.toByteArray(), sh).isEmpty())
    }

    // ── URI 拼装（协议事实）────────────────────────────────

    @Test
    fun `sina daily uri carries symbol scale datalen`() {
        val u = SinaKline.dailyUri(sh, 80).toString()
        assertTrue(u.contains("quotes.sina.cn"))
        assertTrue(u.contains("symbol=sh600519"))
        assertTrue(u.contains("scale=240"))
        assertTrue(u.contains("datalen=80"))
    }

    @Test
    fun `tencent daily uri uses qfq param with hand counts`() {
        val u = TencentKline.dailyUri(sh, 80).toString()
        assertTrue(u.contains("web.ifzq.gtimg.cn"))
        assertTrue(u.contains("param=sh600519,day,,,80,qfq"))
    }

    @Test
    fun `tencent us symbol carries exchange suffix`() {
        val u = TencentKline.dailyUri(us, 80).toString()
        assertTrue(u.contains("usAAPL.OQ"))
    }

    @Test
    fun `sina hk symbol uses rt_hk prefix`() {
        val u = SinaKline.dailyUri(hk, 80).toString()
        assertTrue(u.contains("rt_hk00700"))
    }

    // ── 请求头（新浪不要 Referer、腾讯要）────────────────

    @Test
    fun `sina kline must NOT send referer unlike hq sinajs`() {
        assertTrue(SinaKline.requestHeaders().none { it.key.equals("Referer", true) })
    }

    @Test
    fun `tencent kline sends gu qq referer`() {
        assertEquals("https://gu.qq.com", TencentKline.requestHeaders()["Referer"])
    }
}
