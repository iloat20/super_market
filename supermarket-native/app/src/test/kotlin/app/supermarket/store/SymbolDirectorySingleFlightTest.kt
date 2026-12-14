package app.supermarket.store

import app.supermarket.model.StockConfig
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 目录加载单飞（W35）。
 *
 * 冷启动预热（`AppConfig.CATALOG_WARMUP_DELAY` 后）与订阅弹层首次打开几乎同时发生；
 * 没有互斥时两条链各拉一遍 56 页目录（112 个请求，目录接口很容易 429）。
 */
class SymbolDirectorySingleFlightTest {

    private val sample = listOf(
        StockConfig(code = "000001", name = "平安银行", region = "SZ"),
        StockConfig(code = "600519", name = "贵州茅台", region = "SH"),
        StockConfig(code = "00700", name = "腾讯控股", region = "HK"),
    )

    @Test
    fun `两次并发 ensureLoaded 只抓一次目录`() = runBlocking {
        val calls = AtomicInteger(0)
        val fetcher = SymbolFetcher {
            calls.incrementAndGet()
            delay(100) // 让第二条调用真的撞上「正在加载」
            sample
        }
        val dir = SymbolDirectory(store = MemoryKeyValueStore(), fetcher = fetcher) { 1_000_000L }

        coroutineScope {
            val first = async { dir.ensureLoaded() }
            val second = async { dir.ensureLoaded() }
            first.await()
            second.await()
        }

        assertEquals("并发加载必须单飞", 1, calls.get())
        assertEquals(3, dir.count)
    }

    @Test
    fun `已新鲜时再调 ensureLoaded 不抓`() = runBlocking {
        val calls = AtomicInteger(0)
        val dir = SymbolDirectory(
            store = MemoryKeyValueStore(),
            fetcher = SymbolFetcher {
                calls.incrementAndGet()
                sample
            },
        ) { 1_000_000L }

        dir.ensureLoaded()
        dir.ensureLoaded()
        assertEquals(1, calls.get())
    }
}
