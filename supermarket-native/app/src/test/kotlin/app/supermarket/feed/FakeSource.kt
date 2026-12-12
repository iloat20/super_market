package app.supermarket.feed

import app.supermarket.model.Quote
import app.supermarket.model.StockConfig
import app.supermarket.source.PollingSource
import java.net.URI

/**
 * 测试用轮询源：协议解析不参与（时序/切换测试只关心调用节奏与结果注入）。
 * [onBatch] 直接把要下发的报价给引擎；抛异常模拟「请求失败」。
 */
class FakeSource(
    override val id: String = "fake",
    override val displayName: String = id,
    override val markets: Set<String> = setOf("SH", "SZ", "HK", "US"),
    var onBatch: (List<StockConfig>) -> List<Quote> = { targets ->
        targets.map { Quote(code = it.code, price = 1.0, region = it.region) }
    },
) : PollingSource {

    /** 抛 [IllegalArgumentException] 模拟 scheme 配错（requireHttps）。 */
    var throwOnUri: IllegalArgumentException? = null

    val batchCalls = mutableListOf<List<StockConfig>>()

    override fun batchQuoteUri(stocks: List<StockConfig>): URI {
        throwOnUri?.let { throw it }
        batchCalls += stocks
        return URI("https://$id.example/quote")
    }

    override fun requestHeaders(): Map<String, String> = emptyMap()

    override fun parseBatchQuotes(bytes: ByteArray, stocks: List<StockConfig>): List<Quote> =
        onBatch(stocks)
}
