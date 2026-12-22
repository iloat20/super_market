package app.supermarket.store

import app.supermarket.feed.FakeHttp
import app.supermarket.model.IntradayPoint
import app.supermarket.model.Kline
import app.supermarket.model.StockConfig
import app.supermarket.source.KlineSource
import app.supermarket.source.SinaKline
import app.supermarket.source.TencentKline
import java.net.URI
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * D 审查 F4（2026-12-22）：`KlineSource.supports` 的接口契约落地。
 *
 * 接口注释承诺「不支持的源会被 KlineLoader 直接跳过，**不发请求**」，但加载链路
 * 两条都没调用它：港股 / 美股详情页会先向新浪打一次注定为空的请求（返回
 * `data:null`）再落腾讯。这里钉住：
 * - 不支持的源：URI 都不构造、HTTP 零调用；
 * - 支持的源照常做主备；
 * - 全部不支持：Failed 且零请求（不是「失败后重试」）。
 */
class KlineLoaderSupportsTest {

    private val hk = StockConfig(code = "00700", name = "腾讯控股", region = "HK")
    private val sh = StockConfig(code = "600519", name = "贵州茅台", region = "SH")

    private val bar = Kline(time = "2026-12-11", open = 1.0, close = 2.0, high = 3.0, low = 0.5, volume = 10.0)
    private val point = IntradayPoint(time = "09:31", price = 2.0)

    private class FakeKlineSource(
        override val id: String,
        private val supported: Boolean,
        private val bars: List<Kline>,
        private val points: List<IntradayPoint>,
    ) : KlineSource {
        var urisBuilt = 0

        override fun supports(stock: StockConfig): Boolean = supported

        override fun dailyUri(stock: StockConfig, count: Int): URI {
            urisBuilt++
            return URI("https://$id.example/daily")
        }

        override fun intradayUri(stock: StockConfig): URI {
            urisBuilt++
            return URI("https://$id.example/intraday")
        }

        override fun requestHeaders(): Map<String, String> = emptyMap()

        override fun parseDaily(bytes: ByteArray, stock: StockConfig): List<Kline> = bars

        override fun parseIntraday(bytes: ByteArray, stock: StockConfig): List<IntradayPoint> = points
    }

    @Test
    fun `日线：不支持的源零请求，直接落到下一个源`() = runTest {
        val http = FakeHttp()
        val unsupported = FakeKlineSource("sina", supported = false, bars = listOf(bar), points = listOf(point))
        val tencent = FakeKlineSource("tencent", supported = true, bars = listOf(bar), points = listOf(point))
        val loader = KlineLoader(chain = listOf(unsupported, tencent), http = http, nowMillis = { 1_000L })

        val res = loader.loadDaily(hk)
        assertTrue("应由支持的源返回", res is KlineResult.Loaded<*>)
        assertEquals("tencent", (res as KlineResult.Loaded<*>).sourceId)
        assertEquals("不支持的源连 URI 都不该构造", 0, unsupported.urisBuilt)
        assertEquals(listOf("tencent.example"), http.hosts())
    }

    @Test
    fun `分时：不支持的源零请求`() = runTest {
        val http = FakeHttp()
        val unsupported = FakeKlineSource("sina", supported = false, bars = listOf(bar), points = listOf(point))
        val tencent = FakeKlineSource("tencent", supported = true, bars = listOf(bar), points = listOf(point))
        val loader = KlineLoader(chain = listOf(unsupported, tencent), http = http, nowMillis = { 1_000L })

        val res = loader.loadIntraday(hk)
        assertTrue(res is KlineResult.Loaded<*>)
        assertEquals(0, unsupported.urisBuilt)
        assertEquals(listOf("tencent.example"), http.hosts())
    }

    @Test
    fun `全部源都不支持时失败且零请求`() = runTest {
        val http = FakeHttp()
        val s1 = FakeKlineSource("sina", supported = false, bars = listOf(bar), points = listOf(point))
        val loader = KlineLoader(chain = listOf(s1), http = http, nowMillis = { 1_000L })

        val res = loader.loadDaily(hk)
        assertTrue(res is KlineResult.Failed<*>)
        assertTrue("不支持市场的源不得发请求", http.calls.isEmpty())
        assertTrue("失败原因要写明不支持", (res as KlineResult.Failed<*>).reason.contains("不支持"))
    }

    @Test
    fun `真实链路：新浪 K 线自报只支持沪深，腾讯全市场`() {
        assertTrue("新浪支持沪深", SinaKline.supports(sh))
        assertFalse("新浪不覆盖港股（实测 data:null）", SinaKline.supports(hk))
        assertTrue("腾讯覆盖港股", TencentKline.supports(hk))
    }
}