package app.supermarket.feed

import app.supermarket.net.HttpGet
import app.supermarket.net.HttpRawResponse
import java.net.URI
import java.util.concurrent.atomic.AtomicInteger

/**
 * 可编程假网络：记录每一次调用，可注入延迟（测单飞）与失败（测退避/切源）。
 */
class FakeHttp : HttpGet {

    var handler: suspend (URI) -> HttpRawResponse = { HttpRawResponse(200, ByteArray(0)) }

    val calls = mutableListOf<URI>()

    /** 在途请求数峰值（单飞断言用） */
    private val inFlight = AtomicInteger(0)
    private val maxInFlight = AtomicInteger(0)

    val peakInFlight: Int get() = maxInFlight.get()

    fun hosts(): List<String> = calls.map { it.host }

    fun resetCounters() {
        calls.clear()
        maxInFlight.set(0)
    }

    override suspend fun get(url: URI, headers: Map<String, String>): HttpRawResponse {
        calls += url
        val now = inFlight.incrementAndGet()
        maxInFlight.updateAndGet { prev -> maxOf(prev, now) }
        try {
            return handler(url)
        } finally {
            inFlight.decrementAndGet()
        }
    }

    companion object {
        fun ok(): HttpRawResponse = HttpRawResponse(200, ByteArray(0))

        fun http500(): HttpRawResponse = HttpRawResponse(500, ByteArray(0))
    }
}
