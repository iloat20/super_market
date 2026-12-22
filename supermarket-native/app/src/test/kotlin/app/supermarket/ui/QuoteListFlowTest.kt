package app.supermarket.ui

import androidx.lifecycle.viewModelScope
import app.supermarket.feed.FakeClock
import app.supermarket.feed.FakeHttp
import app.supermarket.feed.FakeSource
import app.supermarket.feed.PollingEngine
import app.supermarket.model.Quote
import app.supermarket.model.StockConfig
import app.supermarket.store.KlineLoader
import app.supermarket.store.MemoryKeyValueStore
import app.supermarket.store.SymbolDirectory
import app.supermarket.store.SymbolFetcher
import app.supermarket.store.WatchlistRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 3s tick 的**订阅粒度契约**（2026-12-22 性能重构的可复核代理指标）。
 *
 * 之前：页面 / 根组合直接 `collect` 整张 `quotes: StateFlow<Map>`，每来一帧非空
 * 行情就是「整页 + 每张卡」一起重组。现在页面只拿 `quoteTicks`（Int），每张卡 /
 * 详情弹层各自订阅 `quoteFor(key)`。
 *
 * 这里用真实 [PollingEngine] + 假源在虚拟时间里跑，数的是 **Flow 发射次数**
 * （不依赖真机 / 帧率，可复现）：
 * - 未变价的帧：StateFlow 等值去重 → 该 key 的流 0 发射；
 * - 只有 B 变价：A / C 的流 0 发射，B 的流 +1；
 * - `quoteTicks` 只在「非空且去重后的」新帧 +1。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class QuoteListFlowTest {

    private val dispatcher = StandardTestDispatcher()
    private val a = StockConfig(code = "000651", name = "格力电器", region = "SZ")
    private val b = StockConfig(code = "000933", name = "神火股份", region = "SZ")
    private val c = StockConfig(code = "600519", name = "贵州茅台", region = "SH")

    private var priceB = 10.0
    private var stampA = 1_700_000_000_000L
    private var stampB = 1_700_000_000_000L
    private val http = FakeHttp()

    private var vm: QuoteListViewModel? = null
    private var engineRef: PollingEngine? = null

    private val source = FakeSource(
        id = "sina",
        onBatch = { targets ->
            targets.map { s ->
                if (s.key == b.key) {
                    Quote(code = s.code, region = s.region, price = priceB, timestampMillis = stampB)
                } else {
                    Quote(code = s.code, region = s.region, price = 100.0, timestampMillis = stampA)
                }
            }
        },
    )

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        vm?.let {
            it.onPause()
            it.viewModelScope.cancel()
        }
        vm = null
        engineRef = null
        Dispatchers.resetMain()
    }

    private suspend fun buildVm(stocks: List<StockConfig>, engineScope: CoroutineScope): QuoteListViewModel {
        val store = MemoryKeyValueStore()
        store.write(WatchlistRepository.STORAGE_KEY, WatchlistRepository.encode(stocks))
        val engine = PollingEngine(
            chain = listOf(source),
            regionBackup = null,
            http = http,
            clock = FakeClock(2_000_000_000_000L),
            scope = engineScope,
        ).also { engineRef = it }
        val directory = SymbolDirectory(
            store = MemoryKeyValueStore(),
            fetcher = SymbolFetcher { emptyList() },
        )
        return QuoteListViewModel(
            watchlist = WatchlistRepository(store),
            engine = engine,
            directory = directory,
            klineLoader = KlineLoader(http = FakeHttp()),
        ).also { vm = it }
    }

    @Test
    fun `quoteFor 只在自己这只票的报价变化时发射`() = runTest(dispatcher) {
        val vm = buildVm(listOf(a, b, c), backgroundScope)
        runCurrent()
        assertEquals(setOf(a.key, b.key, c.key), vm.quotes.value.keys)

        val aSeen = mutableListOf<Quote?>()
        val bSeen = mutableListOf<Quote?>()
        val cSeen = mutableListOf<Quote?>()
        val jobs = listOf(
            launch { vm.quoteFor(a.key).collect { aSeen += it } },
            launch { vm.quoteFor(b.key).collect { bSeen += it } },
            launch { vm.quoteFor(c.key).collect { cSeen += it } },
        )
        runCurrent()
        assertEquals("订阅时先拿到当前值", 1, aSeen.size)
        assertEquals(1, bSeen.size)
        assertEquals(1, cSeen.size)

        // 下一轮：只有 B 变价（A / C 是同刻同价的重复快照，引擎不会改动 Map 里它们的值）
        priceB = 11.0
        stampB += 3_000
        advanceTimeBy(3_000)
        runCurrent()

        assertEquals("未变价的 A 不该被打醒", 1, aSeen.size)
        assertEquals("未变价的 C 不该被打醒", 1, cSeen.size)
        assertEquals("只给变价的 B 再发一帧", 2, bSeen.size)
        assertEquals(11.0, bSeen.last()!!.price, 0.0)
        jobs.forEach { it.cancel() }
    }

    @Test
    fun `quoteTicks 只数非空且去重后的帧`() = runTest(dispatcher) {
        val vm = buildVm(listOf(a, b), backgroundScope)
        runCurrent()
        val base = vm.quoteTicks.value
        assertTrue("首轮就有一帧", base >= 1)

        // 一模一样的数据再拉一轮：StateFlow 等值去重 → 不发射 → 不计数
        advanceTimeBy(3_000)
        runCurrent()
        assertEquals("重复快照不计", base, vm.quoteTicks.value)

        // 只有 B 变价：一帧 → +1
        priceB = 12.0
        stampB += 3_000
        advanceTimeBy(3_000)
        runCurrent()
        assertEquals("变价帧 +1", base + 1, vm.quoteTicks.value)

        // 订阅清空 → quotes 变空 Map：空帧不计
        engineRef!!.updateStocks(emptyList())
        runCurrent()
        assertTrue(vm.quotes.value.isEmpty())
        assertEquals("空 Map 不计", base + 1, vm.quoteTicks.value)
    }

    @Test
    fun `移除订阅后该票报价流收到 null，quotes 只含当前订阅`() = runTest(dispatcher) {
        val vm = buildVm(listOf(a, b), backgroundScope)
        runCurrent()

        val seenB = mutableListOf<Quote?>()
        val job = launch { vm.quoteFor(b.key).collect { seenB += it } }
        runCurrent()
        assertEquals(1, seenB.size)

        engineRef!!.updateStocks(listOf(a))
        runCurrent()

        assertEquals("quotes 不残留已移除的标的", setOf(a.key), vm.quotes.value.keys)
        assertEquals("被移除票的订阅者收到 null（卡片回落到空报价）", listOf(null), seenB.drop(1))
        job.cancel()
    }
}