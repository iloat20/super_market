package app.supermarket.store

import app.supermarket.AppConfig
import app.supermarket.model.StockConfig
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchlistRepositoryTest {

    // ==================== encode / decode 往返 ====================

    @Test
    fun `encode decode round-trip`() {
        val stocks = listOf(
            StockConfig(code = "000651", name = "格力电器", region = "SZ"),
            StockConfig(code = "PDD", name = "拼多多", region = "US", exchange = "NASDAQ"),
        )
        val decoded = WatchlistRepository.decode(WatchlistRepository.encode(stocks))
        assertEquals(stocks.size, decoded.size)
        assertEquals("000651", decoded[0].code)
        assertEquals("SZ", decoded[0].region)
        assertEquals("NASDAQ", decoded[1].exchange)
    }

    @Test
    fun `encode omits empty exchange`() {
        val raw = WatchlistRepository.encode(
            listOf(StockConfig(code = "000651", name = "格力电器", region = "SZ", exchange = null)),
        )
        assertFalse(raw.contains("\"e\""))
    }

    // ==================== decode 宽容解析 ====================

    @Test
    fun `decode skips invalid entries without discarding the rest`() {
        val raw = """
            [
              {"c":"000651","n":"格力电器","r":"SZ"},
              {"c":"bad","n":"坏的","r":"XX"},
              {"c":"000933","n":"神火股份","r":"SZ"}
            ]
        """.trimIndent()
        val decoded = WatchlistRepository.decode(raw)
        assertEquals(2, decoded.size)
        assertEquals("000651", decoded[0].code)
        assertEquals("000933", decoded[1].code)
    }

    @Test
    fun `decode rejects non-json and non-array`() {
        assertEquals(emptyList<StockConfig>(), WatchlistRepository.decode("not json"))
        assertEquals(emptyList<StockConfig>(), WatchlistRepository.decode("{}"))
        assertEquals(emptyList<StockConfig>(), WatchlistRepository.decode("null"))
    }

    @Test
    fun `decode deduplicates by code at region`() {
        val raw = """
            [
              {"c":"000001","n":"平安银行","r":"SZ"},
              {"c":"000001","n":"平安银行重复","r":"SZ"},
              {"c":"000001","n":"上证指数","r":"SH"}
            ]
        """.trimIndent()
        val decoded = WatchlistRepository.decode(raw)
        assertEquals(2, decoded.size)
        assertEquals("SZ", decoded[0].region)
        assertEquals("SH", decoded[1].region)
    }

    @Test
    fun `decode enforces public source max stocks`() {
        val items = (1..40).joinToString(",") { i ->
            """{"c":"0000${"%02d".format(i)}","n":"股票$i","r":"SZ"}"""
        }
        val decoded = WatchlistRepository.decode("[$items]")
        assertEquals(AppConfig.PUBLIC_SOURCE_MAX_STOCKS, decoded.size)
    }

    @Test
    fun `us stocks require NASDAQ or NYSE`() {
        val raw = """
            [
              {"c":"AAPL","n":"苹果","r":"US","e":"NASDAQ"},
              {"c":"IBM","n":"IBM","r":"US","e":"AMEX"},
              {"c":"JPM","n":"摩根","r":"US","e":"NYSE"},
              {"c":"TSLA","n":"特斯拉","r":"US"}
            ]
        """.trimIndent()
        val decoded = WatchlistRepository.decode(raw)
        assertEquals(2, decoded.size)
        assertEquals("AAPL", decoded[0].code)
        assertEquals("JPM", decoded[1].code)
    }

    @Test
    fun `code shape must match region`() {
        val raw = """
            [
              {"c":"12345","n":"沪残缺","r":"SH"},
              {"c":"000001","n":"深六位","r":"SZ"},
              {"c":"00700","n":"腾讯","r":"HK"},
              {"c":"123","n":"港股太短","r":"HK"}
            ]
        """.trimIndent()
        val decoded = WatchlistRepository.decode(raw)
        assertEquals(2, decoded.size)
        assertEquals("000001", decoded[0].code)
        assertEquals("00700", decoded[1].code)
    }

    @Test
    fun `empty name falls back to code`() {
        val decoded = WatchlistRepository.decode("""[{"c":"000651","n":"","r":"SZ"}]""")
        assertEquals("000651", decoded[0].name)
    }

    // ==================== isValidCode / regionForCode ====================

    @Test
    fun `isValidCode accepts known shapes`() {
        assertTrue(WatchlistRepository.isValidCode("000651"))  // 沪深 6 位
        assertTrue(WatchlistRepository.isValidCode("00700"))   // 港股 5 位
        assertTrue(WatchlistRepository.isValidCode("AAPL"))    // 美股 1–5 位大写
        assertTrue(WatchlistRepository.isValidCode("A"))       // 单字母美股（Agilent）
        assertTrue(WatchlistRepository.isValidCode("00065"))   // 5 位数字（港股形态）
        assertFalse(WatchlistRepository.isValidCode("A1"))      // 含数字
        assertFalse(WatchlistRepository.isValidCode("0006"))   // 4 位
        assertFalse(WatchlistRepository.isValidCode("abcdef")) // 小写
        assertFalse(WatchlistRepository.isValidCode("ABCDEF")) // 超 5 位
    }

    @Test
    fun `regionForCode infers market from prefix`() {
        assertEquals("SZ", WatchlistRepository.regionForCode("000651"))
        assertEquals("SZ", WatchlistRepository.regionForCode("300750"))
        assertEquals("SH", WatchlistRepository.regionForCode("600519"))
        assertEquals("HK", WatchlistRepository.regionForCode("00700"))
        assertNull(WatchlistRepository.regionForCode("AAPL"))
        assertNull(WatchlistRepository.regionForCode("200001")) // 深 B
        assertNull(WatchlistRepository.regionForCode("900901")) // 沪 B
    }

    // ==================== load / save ====================

    @Test
    fun `load returns defaults when no archive`() = runBlocking {
        val repo = WatchlistRepository(MemoryKeyValueStore())
        val stocks = repo.load()
        assertEquals(WatchlistRepository.DEFAULT_STOCKS, stocks)
    }

    @Test
    fun `load returns empty list for explicitly cleared archive`() = runBlocking {
        val store = MemoryKeyValueStore(
            mapOf(WatchlistRepository.STORAGE_KEY to "[]"),
        )
        val repo = WatchlistRepository(store)
        assertEquals(emptyList<StockConfig>(), repo.load())
    }

    @Test
    fun `save persists and load restores`() = runBlocking {
        val store = MemoryKeyValueStore()
        val repo = WatchlistRepository(store)
        val stocks = listOf(StockConfig(code = "000651", name = "格力电器", region = "SZ"))
        assertTrue(repo.save(stocks))
        val loaded = repo.load()
        assertEquals(stocks.map { it.key }, loaded.map { it.key })
    }

    @Test
    fun `save empty list is valid and round-trips`() = runBlocking {
        val store = MemoryKeyValueStore()
        val repo = WatchlistRepository(store)
        assertTrue(repo.save(emptyList()))
        assertEquals(emptyList<StockConfig>(), repo.load())
    }

    @Test
    fun `save returns false on write failure`() = runBlocking {
        val failing = object : KeyValueStore {
            override suspend fun read(key: String): String? = null
            override suspend fun write(key: String, value: String) = throw java.io.IOException("disk full")
            override suspend fun remove(key: String) = Unit
        }
        val repo = WatchlistRepository(failing)
        assertFalse(repo.save(listOf(StockConfig(code = "000651", name = "x", region = "SZ"))))
    }

    // ==================== legacy 迁移 ====================

    @Test
    fun `legacy archive is adopted on first load`() = runBlocking {
        val legacyRaw = WatchlistRepository.encode(
            listOf(StockConfig(code = "000933", name = "神火股份", region = "SZ")),
        )
        val legacyStore = MemoryKeyValueStore(mapOf(WatchlistRepository.STORAGE_KEY to legacyRaw))
        val newStore = MemoryKeyValueStore()
        val repo = WatchlistRepository(newStore, legacyStore)

        val loaded = repo.load()
        assertEquals(1, loaded.size)
        assertEquals("000933", loaded[0].code)
        // 已搬入新 store
        assertEquals(legacyRaw, newStore.read(WatchlistRepository.STORAGE_KEY))
    }

    @Test
    fun `legacy is ignored when new archive exists`() = runBlocking {
        val newRaw = WatchlistRepository.encode(
            listOf(StockConfig(code = "000651", name = "格力电器", region = "SZ")),
        )
        val legacyStore = MemoryKeyValueStore(
            mapOf(WatchlistRepository.STORAGE_KEY to WatchlistRepository.encode(
                listOf(StockConfig(code = "000933", name = "神火", region = "SZ")),
            )),
        )
        val newStore = MemoryKeyValueStore(mapOf(WatchlistRepository.STORAGE_KEY to newRaw))
        val repo = WatchlistRepository(newStore, legacyStore)

        val loaded = repo.load()
        assertEquals("000651", loaded[0].code)
    }

    // ==================== Flow ====================

    @Test
    fun `stocks flow reflects save`() = runBlocking {
        val repo = WatchlistRepository(MemoryKeyValueStore())
        repo.load()
        assertEquals(WatchlistRepository.DEFAULT_STOCKS, repo.stocks.value)

        val custom = listOf(StockConfig(code = "000651", name = "格力电器", region = "SZ"))
        repo.save(custom)
        assertEquals(custom.map { it.key }, repo.stocks.value.map { it.key })
    }
}
