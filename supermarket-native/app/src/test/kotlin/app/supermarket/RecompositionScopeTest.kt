package app.supermarket

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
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
import app.supermarket.ui.QuoteListPage
import app.supermarket.ui.QuoteListViewModel
import app.supermarket.ui.RecompositionProbe
import app.supermarket.ui.SupermarketTheme
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 3s 行情 tick 下的**组合作用域隔离**（2026-12-22 性能重构的可复核计数器）。
 *
 * 用 `RecompositionProbe`（生产路径默认 null，见 `QuoteListPage.kt`）数真实
 * Compose 组合作用域的**执行次数**：不是估算，是 Robolectric + 真实组合器
 * 跑出来的计数（本机无真机，帧率/Perfetto 不能测，这是 JVM 侧最接近的代理指标）。
 *
 * 断言：
 * 1. 列表页：tick 后整页 scope 0 重组；页头子组合与**变价**的卡各自失效；
 *    未变价的卡 0 重组（以前整页 + 每张卡随 tick 全量重组）。
 * 2. 详情弹层：只订阅选中那只票——别的票 tick 不重组弹层，选中的票变价必须送达。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xhdpi")
class RecompositionScopeTest {

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val a = StockConfig(code = "000651", name = "格力电器", region = "SZ")
    private val b = StockConfig(code = "000933", name = "神火股份", region = "SZ")

    private var priceA = 100.0
    private var priceB = 10.0
    private var stampA = 1_700_000_000_000L
    private var stampB = 1_700_000_000_000L

    private val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val loader = KlineLoader(http = FakeHttp())

    private val engine: PollingEngine by lazy {
        PollingEngine(
            chain = listOf(
                FakeSource(
                    id = "sina",
                    onBatch = { targets ->
                        targets.map { s ->
                            if (s.key == b.key) {
                                Quote(code = s.code, region = s.region, price = priceB, timestampMillis = stampB)
                            } else {
                                Quote(code = s.code, region = s.region, price = priceA, timestampMillis = stampA)
                            }
                        }
                    },
                ),
            ),
            regionBackup = null,
            http = FakeHttp(),
            clock = FakeClock(2_000_000_000_000L),
            scope = engineScope,
        )
    }

    @After
    fun tearDown() {
        RecompositionProbe.onCompose = null
        engineScope.cancel()
    }

    private fun buildVm(): QuoteListViewModel {
        val store = MemoryKeyValueStore()
        runBlocking { store.write(WatchlistRepository.STORAGE_KEY, WatchlistRepository.encode(listOf(a, b))) }
        val directory = SymbolDirectory(
            store = MemoryKeyValueStore(),
            fetcher = SymbolFetcher { emptyList() },
        )
        return QuoteListViewModel(
            watchlist = WatchlistRepository(store),
            engine = engine,
            directory = directory,
            klineLoader = loader,
        )
    }

    private fun idleMainFor(ms: Long) {
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    }

    @Test
    fun `3s tick 不再让整页重组，只失效变价的卡`() {
        val vm = buildVm()
        val counts = mutableMapOf<String, Int>()
        RecompositionProbe.onCompose = { tag -> counts[tag] = (counts[tag] ?: 0) + 1 }

        rule.setContent {
            SupermarketTheme {
                QuoteListPage(viewModel = vm, onOpenWatchlist = {}, onQuoteClick = {})
            }
        }
        rule.waitForIdle()

        val pageBaseline = counts["page"] ?: 0
        val aBaseline = counts["tile:${a.key}"] ?: 0
        val bBaseline = counts["tile:${b.key}"] ?: 0
        assertTrue("页面至少组合一次", pageBaseline >= 1)
        assertTrue("两张卡都渲染出来", aBaseline >= 1 && bBaseline >= 1)

        // 下一轮：只有 B 变价（模拟 3s tick 到点）
        priceB = 11.0
        stampB += 3_000
        idleMainFor(3_000)
        rule.waitForIdle()

        assertEquals("整页 scope 不随 tick 重组", pageBaseline, counts["page"] ?: 0)
        assertEquals("未变价的 A 卡不重组", aBaseline, counts["tile:${a.key}"] ?: 0)
        assertEquals("变价的 B 卡重组一次", bBaseline + 1, counts["tile:${b.key}"] ?: 0)
    }

    @Test
    fun `详情弹层只订阅选中那只票的报价`() {
        val vm = buildVm()
        val counts = mutableMapOf<String, Int>()
        RecompositionProbe.onCompose = { tag -> counts[tag] = (counts[tag] ?: 0) + 1 }

        rule.setContent {
            SupermarketTheme {
                DetailQuoteHost(stock = a, viewModel = vm, loader = loader, onDismiss = {})
            }
        }
        rule.waitForIdle()
        val baseline = counts["detail"] ?: 0
        assertTrue("详情至少组合一次", baseline >= 1)

        // 没选中的 B 变价 → 详情不该重组
        priceB = 11.0
        stampB += 3_000
        idleMainFor(3_000)
        rule.waitForIdle()
        assertEquals("未选中票的 tick 不该让详情重组", baseline, counts["detail"] ?: 0)

        // 选中的 A 变价 → 新报价必须送达详情
        priceA = 101.5
        stampA += 3_000
        idleMainFor(3_000)
        rule.waitForIdle()
        assertTrue("选中票变价必须送达详情", (counts["detail"] ?: 0) > baseline)
    }
}