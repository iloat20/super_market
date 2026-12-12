package app.supermarket.source

import app.supermarket.model.StockConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * W20 回归：两家 K 线源的**报文形状**。
 *
 * 真机故障：分时图整块空白。原因不在绘制，而是解析层只认老信封 ——
 * 2026-12 起新浪直接返回裸数组、腾讯分时多包了一层 `data.data`，
 * 两份真实报文解析结果都是 emptyList，界面就按「无数据」画了一条灰线。
 * 这里把两代形状都钉住，以后接口再变会立刻红。
 */
class KlinePayloadShapeTest {

    private val sz = StockConfig(code = "000651", name = "格力电器", region = "SZ")

    @Test
    fun sinaDailyAcceptsBareArray() {
        val payload = """
            [{"day":"2026-12-10","open":"39.130","high":"39.140","low":"39.110",
              "close":"39.120","volume":"147600"},
             {"day":"2026-12-11","open":"39.080","high":"40.000","low":"39.050",
              "close":"39.750","volume":"70526752"}]
        """.trimIndent().toByteArray()

        val bars = SinaKline.parseDaily(payload, sz)
        assertEquals(2, bars.size)
        assertEquals(39.75, bars.last().close, 1e-6)
        assertEquals(40.00, bars.last().high, 1e-6)
    }

    @Test
    fun sinaDailyStillAcceptsLegacyEnvelope() {
        val payload = """
            {"result":{"data":[
              {"day":"2026-12-11","open":"39.080","high":"40.000","low":"39.050",
               "close":"39.750","volume":"70526752"}
            ]}}
        """.trimIndent().toByteArray()

        val bars = SinaKline.parseDaily(payload, sz)
        assertEquals(1, bars.size)
        assertEquals(39.08, bars.first().open, 1e-6)
    }

    @Test
    fun tencentIntradayAcceptsNestedDataObject() {
        val payload = """
            {"code":0,"msg":"","data":{"sz000651":{"data":{"data":[
              "0930 39.08 2484 9707472.00",
              "0931 39.34 12786 50116757.28"
            ]}}}}
        """.trimIndent().toByteArray()

        val points = TencentKline.parseIntraday(payload, sz)
        assertEquals(2, points.size)
        // 累计手 → 增量股（A 股 ×100）
        assertEquals(2484 * 100.0, points[0].volume, 1e-6)
        assertEquals((12786 - 2484) * 100.0, points[1].volume, 1e-6)
        assertTrue(points.all { it.price > 0 })
    }
}
