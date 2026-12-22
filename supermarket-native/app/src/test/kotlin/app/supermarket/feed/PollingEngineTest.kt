package app.supermarket.feed

import app.supermarket.model.Quote
import app.supermarket.model.StockConfig
import app.supermarket.net.HttpRawResponse
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.seconds

/**
 * 轮询状态机契约测试（Flutter `polling_feed_test.dart` / `hardening_polling_test.dart`
 * 不变式平移）。`runTest` 虚拟时间 + Flow 收集断言。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PollingEngineTest {

    private val sz = StockConfig(code = "000001", name = "PINGAN", region = "SZ")
    private val sh = StockConfig(code = "600519", name = "MAOTAI", region = "SH")
    private val us = StockConfig(code = "AAPL", name = "APPLE", region = "US")

    private fun quoteOf(
        code: String,
        region: String,
        price: Double = 11.0,
        t: Long? = null,
    ): Quote = Quote(code = code, price = price, region = region, timestampMillis = t)

    // ── 单飞 ──────────────────────────────────────────────

    @Test
    fun `single flight - slow response never stacks requests`() = runTest {
        val http = FakeHttp()
        http.handler = {
            delay(10_000)
            FakeHttp.ok()
        }
        val source = FakeSource(id = "sina", onBatch = { listOf(quoteOf("000001", "SZ")) })
        val engine = PollingEngine(
            chain = listOf(source),
            regionBackup = null,
            http = http,
            clock = FakeClock(),
            scope = backgroundScope,
        )
        engine.start(listOf(sz))

        // t=0 第一轮发出，10s 才回来；3s 节拍到了也不该叠发
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(1, http.calls.size)

        advanceTimeBy(3_000) // t=4s：已过节拍，第一轮仍在途
        runCurrent()
        assertEquals("上一轮未归不得叠发下一轮", 1, http.calls.size)

        advanceTimeBy(10_000) // 第一轮落地，串行发出第二轮
        runCurrent()
        assertTrue(http.calls.size >= 2)
        assertEquals("任何时刻在途请求数只能是 1", 1, http.peakInFlight)
    }

    // ── 退避序列 ──────────────────────────────────────────

    @Test
    fun `backoff ladder 3 to 6 to 12 to 24 to 30s`() = runTest {
        val http = FakeHttp()
        http.handler = { FakeHttp.http500() }
        val source = FakeSource(id = "only")
        val engine = PollingEngine(
            chain = listOf(source),
            regionBackup = null,
            http = http,
            clock = FakeClock(),
            scope = backgroundScope,
        )
        engine.start(listOf(sz))
        assertEquals(3.seconds, engine.currentInterval)

        // 单内核：每 3 次失败 backoffLevel++，间隔变为 6→12→24→30（48 被 cap）
        repeat(3) {
            advanceTimeBy(engine.currentInterval.inWholeMilliseconds)
            runCurrent()
        }
        assertEquals(6.seconds, engine.currentInterval)

        repeat(3) {
            advanceTimeBy(engine.currentInterval.inWholeMilliseconds)
            runCurrent()
        }
        assertEquals(12.seconds, engine.currentInterval)

        repeat(3) {
            advanceTimeBy(engine.currentInterval.inWholeMilliseconds)
            runCurrent()
        }
        assertEquals(24.seconds, engine.currentInterval)

        repeat(3) {
            advanceTimeBy(engine.currentInterval.inWholeMilliseconds)
            runCurrent()
        }
        assertEquals(30.seconds, engine.currentInterval)

        // 再失败也不超过上限
        repeat(6) {
            advanceTimeBy(engine.currentInterval.inWholeMilliseconds)
            runCurrent()
        }
        assertEquals(30.seconds, engine.currentInterval)
    }

    // ── 切源 / 一圈退避 ───────────────────────────────────

    @Test
    fun `failover to backup after 3 failures and backoff after full circle`() = runTest {
        val http = FakeHttp()
        http.handler = { FakeHttp.http500() }
        val primary = FakeSource(id = "sina")
        val backup = FakeSource(id = "tencent", markets = setOf("SH", "SZ", "HK"))
        val engine = PollingEngine(
            chain = listOf(primary, backup),
            regionBackup = null,
            http = http,
            clock = FakeClock(),
            scope = backgroundScope,
        )
        engine.start(listOf(sz, sh))
        runCurrent() // 第 1 次失败
        assertEquals("sina", engine.sourceLabel)

        advanceTimeBy(3_000)
        runCurrent() // 第 2 次失败
        assertEquals("单次/两次失败不该切源", "sina", engine.sourceLabel)

        advanceTimeBy(3_000)
        runCurrent() // 第 3 次失败 → 切源
        assertEquals("连续 3 次失败应切到备源", "tencent", engine.sourceLabel)
        assertEquals("刚切源还没走完一圈，不退避", 3.seconds, engine.currentInterval)

        // 再 3 次失败 → 转回主力 = 一圈 → 退避
        repeat(3) {
            advanceTimeBy(3_000)
            runCurrent()
        }
        assertEquals("sina", engine.sourceLabel)
        assertEquals("一圈失败后进入退避", 6.seconds, engine.currentInterval)
    }

    @Test
    fun `single failure does not switch source`() = runTest {
        val http = FakeHttp()
        var n = 0
        http.handler = {
            n++
            if (n == 2) FakeHttp.http500() else FakeHttp.ok()
        }
        val primary = FakeSource(id = "sina", onBatch = { listOf(quoteOf("000001", "SZ")) })
        val backup = FakeSource(id = "tencent", markets = setOf("SH", "SZ"))
        val engine = PollingEngine(
            chain = listOf(primary, backup),
            regionBackup = null,
            http = http,
            clock = FakeClock(),
            scope = backgroundScope,
        )
        engine.start(listOf(sz))
        runCurrent()
        advanceTimeBy(3_000)
        runCurrent()
        advanceTimeBy(3_000)
        runCurrent()
        assertEquals("偶发一次超时不该让状态胶囊闪", "sina", engine.sourceLabel)
    }

    // ── IllegalArgumentException ──────────────────────────

    @Test
    fun `IllegalArgumentException is config error - no failover no backoff`() = runTest {
        val http = FakeHttp()
        http.handler = { FakeHttp.ok() }
        val primary = FakeSource(id = "sina").apply {
            throwOnUri = IllegalArgumentException("只允许 https")
        }
        val backup = FakeSource(id = "tencent", markets = setOf("SH", "SZ"))
        val engine = PollingEngine(
            chain = listOf(primary, backup),
            regionBackup = null,
            http = http,
            clock = FakeClock(),
            scope = backgroundScope,
        )
        engine.start(listOf(sz))
        runCurrent()

        val err = engine.status.value
        assertTrue("应是 Error 状态，实际 $err", err is FeedStatus.Error)
        assertTrue(
            "应报数据源配置错误，实际 ${err.lastError}",
            err.lastError!!.contains("配置错误"),
        )

        // 不计失败/不切源/不退避：连打 5 轮仍是原源、原节奏
        repeat(5) {
            advanceTimeBy(3_000)
            runCurrent()
        }
        assertEquals("配置错误不切源", "sina", engine.sourceLabel)
        assertEquals("配置错误不退避", 3.seconds, engine.currentInterval)
        assertEquals("scheme 错在建 URI 时就拦下，不该发出请求", 0, http.calls.size)
    }

    // ── 生命周期 ──────────────────────────────────────────

    @Test
    fun `pause stops all traffic and resume clears backoff and pulls immediately`() = runTest {
        val http = FakeHttp()
        http.handler = { FakeHttp.http500() }
        val source = FakeSource(id = "sina")
        val engine = PollingEngine(
            chain = listOf(source),
            regionBackup = null,
            http = http,
            clock = FakeClock(),
            scope = backgroundScope,
        )
        engine.start(listOf(sz))
        runCurrent()

        // 先把退避推到 6s
        repeat(3) {
            advanceTimeBy(engine.currentInterval.inWholeMilliseconds)
            runCurrent()
        }
        assertEquals(6.seconds, engine.currentInterval)

        engine.pause()
        assertEquals(FeedStatus.Disconnected, engine.status.value)
        val before = http.calls.size
        advanceTimeBy(30_000)
        runCurrent()
        assertEquals("pause 后零请求、无任何后台活动", before, http.calls.size)

        http.handler = { FakeHttp.ok() }
        engine.resume()
        runCurrent()
        assertEquals("resume 应立即拉一轮", before + 1, http.calls.size)
        assertEquals("resume 清退避", 3.seconds, engine.currentInterval)
    }

    @Test
    fun `in-flight response after pause must not write state or quotes`() = runTest {
        val gate = CompletableDeferred<HttpRawResponse>()
        val http = FakeHttp()
        http.handler = { gate.await() }
        val source = FakeSource(
            id = "sina",
            onBatch = {
                listOf(quoteOf("000001", "SZ", price = 99.0, t = 1_000_000_000_000L))
            },
        )
        val engine = PollingEngine(
            chain = listOf(source),
            regionBackup = null,
            http = http,
            clock = FakeClock(1_000_000_000_000L),
            scope = backgroundScope,
        )
        engine.start(listOf(sz))
        runCurrent()
        assertEquals(1, http.calls.size)

        engine.pause()
        assertEquals(FeedStatus.Disconnected, engine.status.value)

        // 在途请求这时才落地
        gate.complete(FakeHttp.ok())
        runCurrent()

        assertEquals("pause 后在途请求不得回写状态", FeedStatus.Disconnected, engine.status.value)
        assertTrue("pause 后在途请求不得推数据", engine.quotes.value.isEmpty())
    }

    // ── 防倒退棘轮 ────────────────────────────────────────

    @Test
    fun `ratchet drops older timestamps and blocks future timestamps without poisoning`() = runTest {
        val http = FakeHttp()
        val clock = FakeClock(1_000_000_000_000L)
        val now = clock.nowMillis()
        var stamp: Long = now - 5_000
        val source = FakeSource(
            id = "sina",
            onBatch = {
                listOf(quoteOf("000001", "SZ", price = 11.0, t = stamp))
            },
        )
        val engine = PollingEngine(
            chain = listOf(source),
            regionBackup = null,
            http = http,
            clock = clock,
            scope = backgroundScope,
        )
        engine.start(listOf(sz))
        runCurrent()
        assertEquals(11.0, engine.quotes.value["000001@SZ"]!!.price, 0.0)

        // 更旧的时间戳 → 丢弃，价格不能往回跳
        stamp = now - 10_000
        advanceTimeBy(3_000)
        runCurrent()
        assertEquals(11.0, engine.quotes.value["000001@SZ"]!!.price, 0.0)

        // 未来时间戳（> now + 1day）→ 丢弃，且**不得**封死棘轮
        stamp = now + 2.days.inWholeMilliseconds
        advanceTimeBy(3_000)
        runCurrent()
        assertEquals(11.0, engine.quotes.value["000001@SZ"]!!.price, 0.0)

        // 正常时间戳仍可继续更新（证明未来脏值没把棘轮推到天上去）
        stamp = now - 1_000
        advanceTimeBy(3_000)
        runCurrent()
        assertEquals(11.0, engine.quotes.value["000001@SZ"]!!.price, 0.0)

        stamp = now
        advanceTimeBy(3_000)
        runCurrent()
        assertEquals(11.0, engine.quotes.value["000001@SZ"]!!.price, 0.0)

        // 更新到更大的时间戳 → 放行
        source.onBatch = {
            listOf(quoteOf("000001", "SZ", price = 12.0, t = now + 1_000))
        }
        advanceTimeBy(3_000)
        runCurrent()
        assertEquals(12.0, engine.quotes.value["000001@SZ"]!!.price, 0.0)
    }

    @Test
    fun `future timestamp within one day skew is accepted`() = runTest {
        val http = FakeHttp()
        val clock = FakeClock(1_000_000_000_000L)
        val now = clock.nowMillis()
        val source = FakeSource(
            id = "sina",
            onBatch = {
                listOf(quoteOf("000001", "SZ", price = 11.0, t = now + 30_000))
            },
        )
        val engine = PollingEngine(
            chain = listOf(source),
            regionBackup = null,
            http = http,
            clock = clock,
            scope = backgroundScope,
        )
        engine.start(listOf(sz))
        runCurrent()
        assertEquals(11.0, engine.quotes.value["000001@SZ"]!!.price, 0.0)
    }

    // ── 补位 / coverageGap ────────────────────────────────

    @Test
    fun `region backup fills US stocks not covered by main chain`() = runTest {
        val http = FakeHttp()
        val primary = FakeSource(
            id = "tencent",
            markets = setOf("SH", "SZ", "HK"),
            onBatch = { listOf(quoteOf("600519", "SH", price = 10.0)) },
        )
        val backup = FakeSource(
            id = "eastmoney",
            markets = setOf("US"),
            onBatch = { listOf(quoteOf("AAPL", "US", price = 20.0)) },
        )
        val engine = PollingEngine(
            chain = listOf(primary),
            regionBackup = backup,
            http = http,
            clock = FakeClock(),
            scope = backgroundScope,
        )
        engine.start(listOf(sh, us))
        runCurrent()

        assertEquals(10.0, engine.quotes.value["600519@SH"]!!.price, 0.0)
        assertEquals(20.0, engine.quotes.value["AAPL@US"]!!.price, 0.0)
        assertEquals("主链不覆盖美股时补位源补一次", 2, http.calls.size)
        assertTrue(engine.status.value is FeedStatus.Connected)
        assertNull("补位补全后无缺口", engine.status.value.lastError)
    }

    @Test
    fun `backup failure only hints and does not switch main chain`() = runTest {
        val http = FakeHttp()
        val primary = FakeSource(id = "sina", markets = setOf("SH", "SZ", "HK", "US"))
        primary.onBatch = { listOf(quoteOf("600519", "SH", price = 10.0)) }
        val backup = FakeSource(id = "eastmoney", markets = setOf("US"))
        backup.onBatch = { throw PollFailure("backup down") }
        val engine = PollingEngine(
            chain = listOf(primary),
            regionBackup = backup,
            http = http,
            clock = FakeClock(),
            scope = backgroundScope,
        )
        engine.start(listOf(sh, us))
        runCurrent()

        assertEquals("补位失败不切主链", "sina", engine.sourceLabel)
        assertEquals(10.0, engine.quotes.value["600519@SH"]!!.price, 0.0)
        val st = engine.status.value
        assertTrue(st is FeedStatus.Connected)
        assertNotNull("补位失败要提示覆盖缺口", st.lastError)
    }

    @Test
    fun `coverage gap when active source cannot serve a subscribed market`() = runTest {
        val http = FakeHttp()
        val primary = FakeSource(
            id = "tencent",
            markets = setOf("SH", "SZ", "HK"),
            onBatch = { listOf(quoteOf("600519", "SH", price = 10.0)) },
        )
        val engine = PollingEngine(
            chain = listOf(primary),
            regionBackup = null,
            http = http,
            clock = FakeClock(),
            scope = backgroundScope,
        )
        engine.start(listOf(sh, us))
        runCurrent()

        val st = engine.status.value
        assertTrue(st is FeedStatus.Connected)
        assertTrue(
            "覆盖缺口必须说话，实际 ${st.lastError}",
            st.lastError!!.contains("不提供"),
        )
    }

    @Test
    fun `gap wording says no quote yet when nothing was ever cached`() = runTest {
        val http = FakeHttp()
        // 只回 SH 那只：SZ 从头到尾没拿到过价，卡片上是「--」
        val source = FakeSource(id = "sina", onBatch = { listOf(quoteOf("600519", "SH", price = 10.0)) })
        val engine = PollingEngine(
            chain = listOf(source),
            regionBackup = null,
            http = http,
            clock = FakeClock(),
            scope = backgroundScope,
        )
        engine.start(listOf(sz, sh))
        runCurrent()

        val gap = engine.status.value.lastError
        assertNotNull("漏行要提示", gap)
        assertTrue("没缓存过就不能说「停在旧价」，实际 $gap", gap!!.contains("暂时还没有报价"))
        assertFalse("没有旧价可停，实际 $gap", gap.contains("停在旧价"))
    }

    @Test
    fun `gap wording says parked on old price only for symbols that already had one`() = runTest {
        val http = FakeHttp()
        var round = 0
        val source = FakeSource(id = "sina", onBatch = {
            round++
            // 第一轮两只都回；第二轮起 SZ 漏行，但它已有缓存价
            if (round == 1) {
                listOf(quoteOf("000001", "SZ"), quoteOf("600519", "SH"))
            } else {
                listOf(quoteOf("600519", "SH"))
            }
        })
        val engine = PollingEngine(
            chain = listOf(source),
            regionBackup = null,
            http = http,
            clock = FakeClock(),
            scope = backgroundScope,
        )
        engine.start(listOf(sz, sh))
        runCurrent()
        assertNull("第一轮全覆盖", engine.status.value.lastError)

        advanceTimeBy(3_000)
        runCurrent()

        val gap = engine.status.value.lastError
        assertNotNull("第二轮漏行要提示", gap)
        assertTrue("有缓存价才是「停在旧价」，实际 $gap", gap!!.contains("它们会停在旧价"))
    }

    // ── updateStocks ──────────────────────────────────────

    @Test
    fun `updateStocks pulls a round immediately and filters landing by current subscription`() = runTest {
        val http = FakeHttp()
        val source = FakeSource(
            id = "sina",
            onBatch = {
                listOf(
                    quoteOf("000001", "SZ", price = 1.0, t = 1_000_000_000_000L),
                    quoteOf("600519", "SH", price = 2.0, t = 1_000_000_000_000L),
                )
            },
        )
        val engine = PollingEngine(
            chain = listOf(source),
            regionBackup = null,
            http = http,
            clock = FakeClock(1_000_000_000_000L),
            scope = backgroundScope,
        )
        engine.start(listOf(sz, sh))
        runCurrent()
        assertEquals(1, http.calls.size)
        assertTrue(engine.quotes.value.containsKey("000001@SZ"))

        // 在途请求用的是旧订阅快照；落地必须按「当前」订阅过滤
        val gate = CompletableDeferred<HttpRawResponse>()
        http.handler = { gate.await() }
        advanceTimeBy(3_000)
        runCurrent()
        assertEquals("第二轮已发出", 2, http.calls.size)

        engine.updateStocks(listOf(sh))
        val callsAfterUpdate = http.calls.size
        gate.complete(FakeHttp.ok())
        runCurrent()

        // updateStocks 应立刻再拉一轮
        assertTrue("updateStocks 立即拉一轮", http.calls.size > callsAfterUpdate)

        // 新一轮只请求 sh600519
        val lastTargets = source.batchCalls.last()
        assertEquals(listOf("600519"), lastTargets.map { it.code })
    }

    @Test
    fun `empty subscription stops polling and clears to disconnected`() = runTest {
        val http = FakeHttp()
        val source = FakeSource(id = "sina")
        val engine = PollingEngine(
            chain = listOf(source),
            regionBackup = null,
            http = http,
            clock = FakeClock(),
            scope = backgroundScope,
        )
        engine.start(listOf(sz))
        runCurrent()
        val before = http.calls.size

        engine.updateStocks(emptyList())
        assertEquals(FeedStatus.Disconnected, engine.status.value)
        advanceTimeBy(20_000)
        runCurrent()
        assertEquals(before, http.calls.size)

        engine.updateStocks(listOf(sz))
        runCurrent()
        assertTrue("重新加回标的必须恢复轮询", http.calls.size > before)
    }

    // ── 状态流 ────────────────────────────────────────────

    @Test
    fun `status flow emits connecting then connected`() = runTest {
        val http = FakeHttp()
        val source = FakeSource(id = "sina", onBatch = { listOf(quoteOf("000001", "SZ")) })
        val engine = PollingEngine(
            chain = listOf(source),
            regionBackup = null,
            http = http,
            clock = FakeClock(),
            scope = backgroundScope,
        )
        val seen = mutableListOf<FeedStatus>()
        val job = backgroundScope.launch {
            engine.status.collect { seen += it }
        }
        runCurrent()
        engine.start(listOf(sz))
        runCurrent()
        job.cancel()

        assertEquals(FeedStatus.Disconnected, seen.first())
        assertTrue("应有 Connecting", seen.any { it == FeedStatus.Connecting })
        assertTrue("应有 Connected", seen.any { it is FeedStatus.Connected })
    }
}
