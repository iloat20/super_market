package app.supermarket.store

import app.supermarket.AppConfig
import app.supermarket.model.StockConfig
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

class SymbolDirectoryTest {

    private val sample = listOf(
        StockConfig(code = "000001", name = "平安银行", region = "SZ"),
        StockConfig(code = "000002", name = "万科A", region = "SZ"),
        StockConfig(code = "600519", name = "贵州茅台", region = "SH"),
        StockConfig(code = "00700", name = "腾讯控股", region = "HK"),
    )

    /** 可手动推进的伪时钟 */
    private class FakeClock(var now: Long = 1_000_000L) {
        fun advance(millis: Long) {
            now += millis
        }
    }

    // ==================== TTL ====================

    @Test
    fun `fresh cache is used without fetching`() = runBlocking {
        val clock = FakeClock()
        val store = MemoryKeyValueStore()
        // 预置一份「刚刚保存」的缓存
        val dir0 = SymbolDirectory(store, SymbolFetcher { error("不应被调用") }, clock::now)
        dir0.ensureLoaded() // 会失败（fetcher 抛错），但没有缓存

        val fetcher = SymbolFetcher { sample }
        val cacheStore = MemoryKeyValueStore()
        val dir1 = SymbolDirectory(cacheStore, fetcher, clock::now)
        dir1.ensureLoaded()
        assertEquals(4, dir1.count)

        // 新实例读同一份缓存：TTL 内不发请求
        var fetched = false
        val dir2 = SymbolDirectory(cacheStore, SymbolFetcher {
            fetched = true
            sample
        }, clock::now)
        dir2.ensureLoaded()
        assertFalse("TTL 内不该重新抓取", fetched)
        assertEquals(4, dir2.count)
    }

    @Test
    fun `stale cache triggers refetch`() = runBlocking {
        val clock = FakeClock()
        val store = MemoryKeyValueStore()
        var fetchCount = 0
        val fetcher = SymbolFetcher {
            fetchCount++
            sample
        }

        val dir1 = SymbolDirectory(store, fetcher, clock::now)
        dir1.ensureLoaded()
        assertEquals(1, fetchCount)

        // 推进超过 TTL
        clock.advance(AppConfig.SYMBOL_CACHE_TTL.inWholeMilliseconds + 1)

        val dir2 = SymbolDirectory(store, fetcher, clock::now)
        dir2.ensureLoaded()
        assertEquals(2, fetchCount)
    }

    // ==================== 失败冷却 ====================

    @Test
    fun `failure cooldown suppresses refetch`() = runBlocking {
        val clock = FakeClock()
        val store = MemoryKeyValueStore()
        var fetchCount = 0
        val fetcher = SymbolFetcher {
            fetchCount++
            error("boom")
        }

        val dir = SymbolDirectory(store, fetcher, clock::now)
        dir.ensureLoaded()
        assertEquals(1, fetchCount)
        assertTrue(dir.status.value is DirectoryStatus.Failed)

        // 冷却期内：不再打免费接口
        clock.advance(AppConfig.SYMBOL_RETRY_COOLDOWN.inWholeMilliseconds / 2)
        dir.ensureLoaded()
        assertEquals(1, fetchCount)

        // 冷却期过：允许再试
        clock.advance(AppConfig.SYMBOL_RETRY_COOLDOWN.inWholeMilliseconds)
        dir.ensureLoaded()
        assertEquals(2, fetchCount)
    }

    @Test
    fun `force ignores cooldown`() = runBlocking {
        val clock = FakeClock()
        var fetchCount = 0
        val dir = SymbolDirectory(
            MemoryKeyValueStore(),
            SymbolFetcher { fetchCount++; error("boom") },
            clock::now,
        )
        dir.ensureLoaded()
        assertEquals(1, fetchCount)
        dir.ensureLoaded(force = true)
        assertEquals(2, fetchCount)
    }

    // ==================== 过期缓存降级 ====================

    @Test
    fun `fetch failure falls back to stale cache`() = runBlocking {
        val clock = FakeClock()
        val store = MemoryKeyValueStore()
        // 先抓成功写缓存
        SymbolDirectory(store, SymbolFetcher { sample }, clock::now).ensureLoaded()

        // 推进到过期 + 换成必失败的 fetcher
        clock.advance(AppConfig.SYMBOL_CACHE_TTL.inWholeMilliseconds + 1)
        val dir = SymbolDirectory(store, SymbolFetcher { error("net down") }, clock::now)
        dir.ensureLoaded()

        assertEquals(4, dir.count)
        assertTrue(dir.status.value is DirectoryStatus.Stale)
        assertNotNull(dir.error)
    }

    // ==================== 大 JSON 解码 ====================

    @Test
    fun `large catalog payload is parsed`() = runBlocking {
        // 构造 > 64KB 的目录存档，触发 Dispatchers.Default 解码路径
        val many = (1..2000).map { i ->
            StockConfig(code = "%06d".format(i), name = "股票名称很长很长很长$i", region = "SZ")
        }
        val store = MemoryKeyValueStore()
        val writer = SymbolDirectory(store, SymbolFetcher { many }, { 1_000_000L })
        writer.ensureLoaded()

        val reader = SymbolDirectory(store, SymbolFetcher { error("不应被调用") }, { 1_000_000L })
        reader.ensureLoaded()
        assertEquals(2000, reader.count)
    }

    // ==================== 搜索 ====================

    @Test
    fun `search ranks exact code first`() = runBlocking {
        val dir = SymbolDirectory(MemoryKeyValueStore(), SymbolFetcher { sample }, { 0 })
        dir.ensureLoaded()
        val hits = dir.search("000001")
        assertEquals("000001", hits[0].code)
    }

    @Test
    fun `search matches name prefix and contains`() = runBlocking {
        val dir = SymbolDirectory(MemoryKeyValueStore(), SymbolFetcher { sample }, { 0 })
        dir.ensureLoaded()
        assertEquals(1, dir.search("贵州").size)
        assertEquals(1, dir.search("茅台").size)
    }

    @Test
    fun `search returns empty for blank query`() = runBlocking {
        val dir = SymbolDirectory(MemoryKeyValueStore(), SymbolFetcher { sample }, { 0 })
        dir.ensureLoaded()
        assertEquals(emptyList<StockConfig>(), dir.search("  "))
    }

    // ==================== 状态流 ====================

    @Test
    fun `status transitions Idle to Fresh`() = runBlocking {
        val dir = SymbolDirectory(MemoryKeyValueStore(), SymbolFetcher { sample }, { 0 })
        assertEquals(DirectoryStatus.Idle, dir.status.value)
        dir.ensureLoaded()
        assertTrue(dir.status.value is DirectoryStatus.Fresh)
        assertEquals(sample.map { it.key }, dir.items.value.map { it.key })
    }

    // ==================== 缓存格式 ====================

    @Test
    fun `cache format is Dart isomorphic`() = runBlocking {
        val store = MemoryKeyValueStore()
        SymbolDirectory(store, SymbolFetcher { sample }, { 1_700_000_000_000L }).ensureLoaded()
        val raw = store.read(SymbolDirectory.STORAGE_KEY)!!
        assertTrue(raw.contains("\"savedAt\":1700000000000"))
        // 紧凑 [code, region, name]
        assertTrue(raw.contains("[\"000001\",\"SZ\",\"平安银行\"]"))
    }

    @Test
    fun `parseCatalog returns null for unusable archive`() {
        assertNull(SymbolDirectory.parseCatalog("not json"))
        assertNull(SymbolDirectory.parseCatalog("{}"))
        assertNull(SymbolDirectory.parseCatalog("""{"savedAt":"x","rows":[]}"""))
    }
}
