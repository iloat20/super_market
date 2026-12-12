package app.supermarket.net

import app.supermarket.AppConfig
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.net.URI
import java.util.concurrent.TimeUnit

/**
 * [OkHttpGet] 的 MockWebServer 集成测试。
 *
 * 全部走 HTTPS MockWebServer——`requireHttps` 闸门拒 http，
 * 只有 TLS 才能把整条路径测通。
 */
class HttpClientTest {

    private lateinit var server: MockWebServer
    private lateinit var client: OkHttpClient
    private lateinit var http: OkHttpGet

    @Before
    fun setUp() {
        val localhost = HeldCertificate.Builder()
            .commonName("localhost")
            .addSubjectAlternativeName("localhost")
            .addSubjectAlternativeName("127.0.0.1")
            .build()
        val serverCerts = HandshakeCertificates.Builder()
            .heldCertificate(localhost)
            .build()
        val clientCerts = HandshakeCertificates.Builder()
            .addTrustedCertificate(localhost.certificate)
            .build()

        server = MockWebServer()
        server.useHttps(serverCerts.sslSocketFactory(), false)
        server.start()

        // 测试客户端：短超时 + followRedirects(false)（与生产共享客户端同配置）
        client = OkHttpClient.Builder()
            .sslSocketFactory(clientCerts.sslSocketFactory(), clientCerts.trustManager)
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(2, TimeUnit.SECONDS)
            .writeTimeout(2, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
        http = OkHttpGet.forTesting(client)
    }

    @After
    fun tearDown() {
        server.shutdown()
        resetSharedHttpClient()
    }

    private fun httpsUrl(path: String = "/"): URI = URI(server.url(path).toString())

    // ==================== https 闸门 ====================

    @Test
    fun `requireHttps rejects http`() {
        try {
            requireHttps(URI("http://example.com/x"))
            fail("应抛 IllegalArgumentException")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("https"))
        }
    }

    @Test
    fun `requireHttps accepts https`() {
        val uri = URI("https://example.com/x")
        assertEquals(uri, requireHttps(uri))
    }

    @Test
    fun `http scheme is rejected before any network call`() = runBlocking {
        try {
            http.get(URI("http://localhost:${server.port}/"), emptyMap())
            fail("应抛 IllegalArgumentException")
        } catch (e: IllegalArgumentException) {
            // 配置错误，不计失败
        }
        assertEquals(0, server.requestCount)
    }

    // ==================== 字节级读取 ====================

    @Test
    fun `body is returned as raw bytes`() = runBlocking {
        val payload = byteArrayOf(0xC4.toByte(), 0xE3.toByte(), 0xBA.toByte(), 0xC3.toByte()) // GBK「你好」
        server.enqueue(MockResponse().setBody(okio.Buffer().write(payload)))
        val res = http.get(httpsUrl(), emptyMap())
        assertEquals(200, res.statusCode)
        assertArrayEquals(payload, res.body)
        assertFalse(res.truncated)
        assertTrue(res.isOk)
    }

    // ==================== 512KB 截断 ====================

    @Test
    fun `body larger than 512KB is truncated`() = runBlocking {
        val big = ByteArray(AppConfig.MAX_RAW_BYTES + 1024) { 0x41 }
        server.enqueue(MockResponse().setBody(okio.Buffer().write(big)))
        val res = http.get(httpsUrl(), emptyMap())
        assertEquals(200, res.statusCode)
        assertTrue(res.truncated)
        assertEquals(AppConfig.MAX_RAW_BYTES, res.body.size)
        assertFalse("截断响应不可交给解析层", res.isOk)
        assertTrue(res.failureLabel.contains("截断"))
    }

    @Test
    fun `body exactly at limit is not truncated`() = runBlocking {
        val exact = ByteArray(AppConfig.MAX_RAW_BYTES) { 0x42 }
        server.enqueue(MockResponse().setBody(okio.Buffer().write(exact)))
        val res = http.get(httpsUrl(), emptyMap())
        assertFalse(res.truncated)
        assertEquals(AppConfig.MAX_RAW_BYTES, res.body.size)
        assertTrue(res.isOk)
    }

    // ==================== 429 / 502 限流 ====================

    @Test
    fun `429 is rate limited`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(429))
        val res = http.get(httpsUrl(), emptyMap())
        assertEquals(429, res.statusCode)
        assertTrue(res.isRateLimited)
        assertTrue(isRateLimited(res.statusCode, res.body))
        assertFalse(res.isOk)
    }

    @Test
    fun `502 is rate limited`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(502))
        val res = http.get(httpsUrl(), emptyMap())
        assertTrue(isRateLimited(res.statusCode, res.body))
    }

    @Test
    fun `iTick wrapped rate limit body is detected`() {
        val body = """{"error_msg":"{\"code\":429,\"msg\":\"request limit exceeded\"}"}"""
            .toByteArray(Charsets.ISO_8859_1)
        assertTrue(isRateLimited(200, body))
        assertTrue(isRateLimited(502, body))
    }

    @Test
    fun `normal body is not rate limited`() {
        assertFalse(isRateLimited(200, "ok".toByteArray()))
    }

    // ==================== 慢滴流 timeout ====================

    @Test
    fun `slow trickle body times out`() = runBlocking {
        // 响应头立即发出，body 以 1 字节 / 8s 滴——相邻字节间隔远超 readTimeout(2s)
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(okio.Buffer().write(ByteArray(4096)))
                .throttleBody(1, 8, TimeUnit.SECONDS),
        )
        try {
            http.get(httpsUrl(), emptyMap())
            fail("慢滴流应触发超时")
        } catch (e: Exception) {
            // SocketTimeoutException / InterruptedIOException 均可
            assertTrue(
                "期望超时类异常，实际: $e",
                e is java.io.InterruptedIOException || e is java.net.SocketException,
            )
        }
    }

    // ==================== 重定向 https→http 被拒 ====================

    @Test
    fun `redirect to http is not followed`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(302)
                .addHeader("Location", "http://evil.example.com/steal"),
        )
        val res = http.get(httpsUrl(), emptyMap())
        // followRedirects(false)：拿到 3xx 本身，不跟去 http 明文
        assertEquals(302, res.statusCode)
        assertFalse("3xx 不是 ok", res.isOk)
        // 只有这一次请求，没有第二跳
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `redirect to https is also not followed`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(301)
                .addHeader("Location", "https://localhost:${server.port}/other"),
        )
        val res = http.get(httpsUrl(), emptyMap())
        assertEquals(301, res.statusCode)
        assertEquals(1, server.requestCount)
    }

    // ==================== 自定义头 ====================

    @Test
    fun `custom headers are sent`() = runBlocking {
        server.enqueue(MockResponse().setBody("ok"))
        http.get(httpsUrl(), mapOf("Referer" to "https://finance.sina.com.cn"))
        val recorded = server.takeRequest()
        assertEquals("https://finance.sina.com.cn", recorded.getHeader("Referer"))
        assertEquals("*/*", recorded.getHeader("Accept"))
    }
}
