package app.supermarket.feed

import app.supermarket.model.Quote
import app.supermarket.model.StockConfig
import app.supermarket.net.HttpRawResponse
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * D 审查 F1 / F2（2026-12-22）护栏：
 *
 * - **F1 取消不是失败**：`pause()` / 作用域取消打断在途主链请求时，`CancellationException`
 *   必须原样上抛——不得掉进 `catch (Exception)` 后继续发补位请求、不得把补位失败计数
 *   弄脏（否则下次恢复后的失败判定会被一次正常切后台带偏）。
 * - **F2 quotes 只含当前订阅**：`updateStocks` 移掉的票不残留旧价（重加回来不闪旧价，
 *   Map 不随增删次数单调增长）。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PollingEngineHygieneTest {

    private val sz = StockConfig(code = "000001", name = "PINGAN", region = "SZ")
    private val us = StockConfig(code = "AAPL", name = "APPLE", region = "US")

    @Test
    fun `取消在途主链请求后不得再发补位请求`() = runTest {
        val gate = CompletableDeferred<HttpRawResponse>()
        val http = FakeHttp()
        http.handler = { uri ->
            if (uri.host.startsWith("sina")) gate.await() else FakeHttp.ok()
        }
        val primary = FakeSource(id = "sina", markets = setOf("SZ")) {
            listOf(Quote(code = "000001", price = 99.0, region = "SZ", timestampMillis = 1_000_000_000_000L))
        }
        val backup = FakeSource(id = "eastmoney", markets = setOf("US")) {
            listOf(Quote(code = "AAPL", price = 300.0, region = "US", timestampMillis = 1_000_000_000_000L))
        }
        val engine = PollingEngine(
            chain = listOf(primary),
            regionBackup = backup,
            http = http,
            clock = FakeClock(2_000_000_000_000L),
            scope = backgroundScope,
        )
        engine.start(listOf(sz, us))
        runCurrent()
        assertEquals("主链请求在途", 1, http.calls.size)
        assertTrue(http.hosts().single().startsWith("sina"))

        engine.pause() // 取消轮询协程：gate.await() 收到 CancellationException
        runCurrent()

        assertEquals("取消后不得再打补位源", 1, http.calls.size)
        assertTrue("取消不得回写任何报价", engine.quotes.value.isEmpty())
        assertEquals(FeedStatus.Disconnected, engine.status.value)
    }

    @Test
    fun `updateStocks 后 quotes 只含当前订阅`() = runTest {
        val stamp = 1_000_000_000_000L
        val source = FakeSource(id = "sina") { targets ->
            targets.map { Quote(code = it.code, price = 11.0, region = it.region, timestampMillis = stamp) }
        }
        val engine = PollingEngine(
            chain = listOf(source),
            regionBackup = null,
            http = FakeHttp(),
            clock = FakeClock(2_000_000_000_000L),
            scope = backgroundScope,
        )
        engine.start(listOf(sz, us))
        runCurrent()
        assertEquals(setOf(sz.key, us.key), engine.quotes.value.keys)

        engine.updateStocks(listOf(sz))
        runCurrent()
        assertEquals("被移除的票不残留旧价", setOf(sz.key), engine.quotes.value.keys)
    }
}