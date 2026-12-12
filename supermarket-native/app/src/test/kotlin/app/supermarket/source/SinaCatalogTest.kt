package app.supermarket.source

import app.supermarket.feed.FakeHttp
import app.supermarket.net.HttpRawResponse
import app.supermarket.store.MemoryKeyValueStore
import app.supermarket.store.SymbolDirectory
import app.supermarket.store.SymbolFetcher
import java.net.URI
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 新浪目录：翻页判据 + 并发/串行两条路径 + 重试闸门。
 *
 * 这些用例的价值不在「能解析 JSON」，而在四条曾经让目录**静默少掉几千只票**
 * 的判据：`raw` 判到头、无效页不算到头、4xx 不重试、总数不可用退化串行。
 */
class SinaCatalogTest {

    private val http = FakeHttp()

    // ── 解析 ─────────────────────────────────────────────

    @Test
    fun `page parse keeps only sh-sz rows whose prefix matches code`() {
        val page = SinaCatalog.parsePage(
            """
            [
              {"symbol":"bj920000","code":"920000","name":"北交所票"},
              {"symbol":"sh600519","code":"600519","name":"贵州茅台"},
              {"symbol":"sz000001","code":"000001","name":"平安银行"},
              {"symbol":"sh600520","code":"600519","name":"前缀对不上"},
              {"symbol":"sh600000","code":"60000","name":"代码位数不对"}
            ]
            """.trimIndent(),
        )
        assertEquals(5, page.raw)
        assertEquals(listOf("600519", "000001"), page.items.map { it.code })
        assertFalse(page.isEnd)
    }

    @Test
    fun `html or null body is invalid, not end`() {
        assertEquals(false, SinaCatalog.parsePage("<html>502</html>").valid)
        assertEquals(false, SinaCatalog.parsePage("null").valid)
        assertEquals(false, SinaCatalog.parsePage("").valid)
        // 无效页绝不能当成「服务端没有更多了」，否则目录在这里被截断
        assertFalse(SinaCatalog.parsePage("<html>502</html>").isEnd)
    }

    @Test
    fun `empty array is the only end signal`() {
        val end = SinaCatalog.parsePage("[]")
        assertTrue(end.valid)
        assertTrue(end.isEnd)
    }

    @Test
    fun `total accepts quoted string and bare number, garbage gives 0`() {
        assertEquals(5577, SinaCatalog.parseTotal("\"5577\"".toByteArray()))
        assertEquals(5577, SinaCatalog.parseTotal("5577".toByteArray()))
        assertEquals(0, SinaCatalog.parseTotal("1e999".toByteArray()))
        assertEquals(0, SinaCatalog.parseTotal("<html>".toByteArray()))
    }

    // ── 抓取 ─────────────────────────────────────────────

    @Test
    fun `count drives concurrent pages, dedupes and sorts by code`() = runTest {
        http.handler = { uri ->
            if (uri.path.contains("getHQNodeStockCount")) {
                HttpRawResponse(200, "\"250\"".toByteArray())
            } else {
                val page = pageOf(uri)
                HttpRawResponse(200, pageBody(page).toByteArray())
            }
        }

        val all = SinaCatalog(http).fetchSymbols()

        // 250 条 → 3 页；第 2 页重复了第 1 页的一只，必须按身份键去重
        assertEquals(listOf("000001", "600000", "600519"), all.map { it.code })
        assertEquals(1 + 3, http.calls.size)
        assertTrue(http.calls.any { it.path.contains("getHQNodeStockCount") })
        assertEquals(setOf("1", "2", "3"), http.calls.filter { !it.path.contains("getHQNodeStockCount") }
            .map { pageOf(it).toString() }.toSet())
    }

    @Test
    fun `count failure falls back to serial scan until empty page`() = runTest {
        http.handler = { uri ->
            when {
                uri.path.contains("getHQNodeStockCount") -> HttpRawResponse(500, ByteArray(0))
                pageOf(uri) == 1 -> HttpRawResponse(200, PAGE_ONE.toByteArray())
                else -> HttpRawResponse(200, "[]".toByteArray())
            }
        }

        val all = SinaCatalog(http).fetchSymbols()

        assertEquals(listOf("000001", "600519"), all.map { it.code })
        // 1 次总数 + 2 页（第 2 页为空数组才算到头）
        assertEquals(3, http.calls.size)
    }

    @Test
    fun `5xx page is retried then succeeds`() = runTest {
        var pageHits = 0
        http.handler = { uri ->
            if (uri.path.contains("getHQNodeStockCount")) {
                HttpRawResponse(200, "\"100\"".toByteArray())
            } else {
                pageHits++
                if (pageHits == 1) {
                    HttpRawResponse(502, ByteArray(0))
                } else {
                    HttpRawResponse(200, PAGE_ONE.toByteArray())
                }
            }
        }

        val all = SinaCatalog(http).fetchSymbols()

        assertEquals(2, all.size)
        assertEquals(2, pageHits)
    }

    @Test
    fun `rate limit fails fast without retry`() {
        http.handler = { uri ->
            if (uri.path.contains("getHQNodeStockCount")) {
                HttpRawResponse(200, "\"100\"".toByteArray())
            } else {
                HttpRawResponse(429, ByteArray(0))
            }
        }

        val error = assertThrows(SymbolFetchException::class.java) {
            runTest { SinaCatalog(http).fetchSymbols() }
        }
        assertTrue(error.rateLimited)
    }

    @Test
    fun `4xx page is not retried`() {
        var pageHits = 0
        http.handler = { uri ->
            if (uri.path.contains("getHQNodeStockCount")) {
                HttpRawResponse(200, "\"100\"".toByteArray())
            } else {
                pageHits++
                HttpRawResponse(400, ByteArray(0))
            }
        }

        assertThrows(SymbolFetchException::class.java) {
            runTest { SinaCatalog(http).fetchSymbols() }
        }
        // 并发批次失败会再退化成串行重试一次；4xx 在串行里也不再重试
        assertEquals(2, pageHits)
    }

    @Test
    fun `empty catalog throws instead of caching nothing`() {
        http.handler = { uri ->
            if (uri.path.contains("getHQNodeStockCount")) {
                HttpRawResponse(200, "\"0\"".toByteArray())
            } else {
                HttpRawResponse(200, "[]".toByteArray())
            }
        }

        assertThrows(SymbolFetchException::class.java) {
            runTest { SinaCatalog(http).fetchSymbols() }
        }
    }

    @Test
    fun `directory loads catalog and local search works offline`() = runTest {
        http.handler = { uri ->
            if (uri.path.contains("getHQNodeStockCount")) {
                HttpRawResponse(200, "\"2\"".toByteArray())
            } else {
                HttpRawResponse(200, PAGE_ONE.toByteArray())
            }
        }
        val store = MemoryKeyValueStore()
        val directory = SymbolDirectory(
            store = store,
            fetcher = SymbolFetcher { SinaCatalog(http).fetchSymbols() },
            nowMillis = { 0L },
        )

        directory.ensureLoaded()

        assertEquals(2, directory.count)
        assertEquals(listOf("600519"), directory.search("茅台").map { it.code })

        // 换一份「没网」的环境：缓存能让搜索继续可用
        val offline = SymbolDirectory(
            store = store,
            fetcher = SymbolFetcher { throw SymbolFetchException("断网") },
            nowMillis = { 0L },
        )
        offline.ensureLoaded()
        assertEquals(listOf("000001"), offline.search("000001").map { it.code })
    }

    // ── 夹具 ─────────────────────────────────────────────

    private fun pageOf(uri: URI): Int =
        uri.query.orEmpty().substringAfter("page=").substringBefore('&').toInt()

    private fun pageBody(page: Int): String = when (page) {
        1 -> PAGE_ONE
        2 -> """
            [
              {"symbol":"sh600000","code":"600000","name":"浦发银行"},
              {"symbol":"sh600519","code":"600519","name":"贵州茅台"}
            ]
        """.trimIndent()
        else -> """
            [
              {"symbol":"bj920000","code":"920000","name":"北交所票"}
            ]
        """.trimIndent()
    }

    private companion object {
        val PAGE_ONE = """
            [
              {"symbol":"sh600519","code":"600519","name":"贵州茅台"},
              {"symbol":"sz000001","code":"000001","name":"平安银行"}
            ]
        """.trimIndent()
    }
}
