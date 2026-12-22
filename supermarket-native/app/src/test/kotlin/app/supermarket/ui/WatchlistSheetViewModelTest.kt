package app.supermarket.ui

import app.supermarket.feed.FakeHttp
import app.supermarket.model.StockConfig
import app.supermarket.net.HttpRawResponse
import app.supermarket.source.SymbolSearch
import app.supermarket.store.MemoryKeyValueStore
import app.supermarket.store.SymbolDirectory
import app.supermarket.store.SymbolFetcher
import app.supermarket.store.WatchlistRepository
import java.net.URI
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 弹层状态机：防抖、丢弃过期响应、离线与「零结果」分开报、草稿点完成才落盘。
 *
 * 用虚拟时间（`StandardTestDispatcher`）跑，不 sleep。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WatchlistSheetViewModelTest {

    private val dispatcher = StandardTestDispatcher()
    private val http = FakeHttp()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun buildVm(
        repo: WatchlistRepository = WatchlistRepository(MemoryKeyValueStore()),
    ): WatchlistSheetViewModel {
        val directory = SymbolDirectory(
            store = MemoryKeyValueStore(),
            fetcher = SymbolFetcher { emptyList() },
        )
        return WatchlistSheetViewModel(repo, directory, FakeSuggest(), http)
    }

    @Test
    fun `start seeds the draft and clears any previous query`() = runTest(dispatcher) {
        val vm = buildVm()
        vm.onQueryChange("600")
        vm.start(listOf(MOUTAI))
        assertEquals(listOf(MOUTAI.key), vm.state.value.draft.map { it.key })
        assertEquals("", vm.state.value.query)
        assertTrue(vm.state.value.results.isEmpty())
    }

    @Test
    fun `search fires after 250ms and merges remote results`() = runTest(dispatcher) {
        http.handler = { HttpRawResponse(200, "NEW".toByteArray()) }
        val vm = buildVm()
        vm.start(emptyList())

        vm.onQueryChange("600")
        advanceTimeBy(249)
        runCurrent()
        assertTrue(vm.state.value.searching)
        assertTrue(vm.state.value.results.isEmpty())

        advanceTimeBy(2)
        runCurrent()
        assertFalse(vm.state.value.searching)
        assertEquals(listOf(PUFA.key), vm.state.value.results.map { it.key })
    }

    @Test
    fun `response for the previous keyword is discarded`() = runTest(dispatcher) {
        val gate = CompletableDeferred<Unit>()
        http.handler = { uri ->
            val input = uri.query.orEmpty().substringAfter("input=")
            if (input == "600519") {
                gate.await()
                HttpRawResponse(200, "OLD".toByteArray())
            } else {
                HttpRawResponse(200, "NEW".toByteArray())
            }
        }
        val vm = buildVm()
        vm.start(emptyList())

        vm.onQueryChange("600519")
        advanceTimeBy(260)
        runCurrent()

        vm.onQueryChange("600")
        advanceTimeBy(260)
        runCurrent()
        assertEquals(listOf(PUFA.key), vm.state.value.results.map { it.key })

        gate.complete(Unit)
        runCurrent()
        assertEquals(listOf(PUFA.key), vm.state.value.results.map { it.key })
    }

    @Test
    fun `offline search reports service error instead of empty result`() = runTest(dispatcher) {
        http.handler = { HttpRawResponse(500, ByteArray(0)) }
        val vm = buildVm()
        vm.start(emptyList())

        vm.onQueryChange("600519")
        advanceTimeBy(260)
        runCurrent()

        assertNotNull(vm.state.value.searchError)
        assertTrue(vm.state.value.results.isEmpty())
        assertEquals("搜索服务暂时不可用，检查网络后重试", vm.state.value.emptyHint)
    }

    @Test
    fun `add clears query and commit is the only thing that persists`() = runTest(dispatcher) {
        val store = MemoryKeyValueStore()
        val repo = WatchlistRepository(store)
        val vm = buildVm(repo)
        vm.start(listOf(MOUTAI))

        vm.add(PUFA)
        assertEquals(listOf(MOUTAI.key, PUFA.key), vm.state.value.draft.map { it.key })
        assertEquals("", vm.state.value.query)
        assertTrue(repo.stocks.value.isEmpty()) // 草稿还没落盘

        var saved = false
        vm.commit { saved = true }
        runCurrent()
        assertTrue(saved)
        assertEquals(listOf(MOUTAI.key, PUFA.key), repo.stocks.value.map { it.key })
        assertEquals(
            listOf(MOUTAI.key, PUFA.key),
            WatchlistRepository(store).load().map { it.key },
        )
    }

    @Test
    fun `duplicate add only raises a hint, never mutates the draft`() = runTest(dispatcher) {
        val vm = buildVm()
        vm.start(listOf(MOUTAI))

        vm.add(MOUTAI.copy(name = "贵州茅台酒"))
        assertEquals(listOf(MOUTAI.key), vm.state.value.draft.map { it.key })
        assertNotNull(vm.state.value.hint)
    }

    @Test
    fun `move reorders the draft and only commit persists the new order`() = runTest(dispatcher) {
        val store = MemoryKeyValueStore()
        val repo = WatchlistRepository(store)
        val vm = buildVm(repo)
        vm.start(listOf(MOUTAI, PUFA))

        vm.move(0, 1)
        assertEquals(listOf(PUFA.key, MOUTAI.key), vm.state.value.draft.map { it.key })
        assertTrue(repo.stocks.value.isEmpty()) // 草稿顺序还没落盘

        var saved = false
        vm.commit { saved = true }
        runCurrent()
        assertTrue(saved)
        assertEquals(listOf(PUFA.key, MOUTAI.key), repo.stocks.value.map { it.key })
        assertEquals(
            listOf(PUFA.key, MOUTAI.key),
            WatchlistRepository(store).load().map { it.key },
        )
    }

    @Test
    fun `out-of-range move leaves the draft untouched`() = runTest(dispatcher) {
        val vm = buildVm()
        vm.start(listOf(MOUTAI, PUFA))
        val before = vm.state.value.draft

        vm.move(0, 0)
        vm.move(-1, 1)
        vm.move(5, 0)

        assertEquals(before, vm.state.value.draft)
    }

    private class FakeSuggest : SymbolSearch {
        override val id: String get() = "fake"
        override val displayName: String get() = "fake"
        override fun suggestUri(query: String): URI = URI("https://suggest.test/api?input=$query")
        override fun requestHeaders(): Map<String, String> = emptyMap()
        override fun parse(bytes: ByteArray): List<StockConfig> = when (bytes.decodeToString()) {
            "OLD" -> listOf(MOUTAI)
            "NEW" -> listOf(PUFA)
            else -> emptyList()
        }
    }

    private companion object {
        val MOUTAI = StockConfig("600519", "贵州茅台", "SH")
        val PUFA = StockConfig("600000", "浦发银行", "SH")
    }
}
