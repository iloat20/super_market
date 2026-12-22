package app.supermarket.feed

import app.supermarket.AppConfig
import app.supermarket.model.Quote
import app.supermarket.model.QuoteArbiter
import app.supermarket.model.StockConfig
import app.supermarket.net.HttpGet
import app.supermarket.source.PollingSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes

/**
 * 3s 轮询状态机：**主备双内核 + 自动故障切换**（Flutter `PollingQuoteFeed` 1:1 平移）。
 *
 * ## 三层保险
 * | 层 | 触发 | 动作 |
 * | --- | --- | --- |
 * | 单次请求 | 超时 / HTTP 非 200 / 解析空 | 记一次失败，按原节奏重试 |
 * | 连续 3 次失败 | [AppConfig.POLL_FAILOVER_AFTER] | 换下一个内核 |
 * | 一圈都失败 | 回到主力源 | 轮询间隔退避（最长 30s），状态报「都不通」 |
 *
 * ## 不变式
 * 1. **单飞**：`while(isActive){ poll(); delay() }` 天然顺序，无叠发；
 *    [reconnectNow] 用 [Channel.CONFLATED] 唤醒 + [Mutex.tryLock] 防重入
 * 2. **防倒退**：[ratchet] 只增不减；**先挡未来时间戳**（> now + 1day 丢弃，
 *    防脏时间戳永久封死棘轮），再挡 `ms < previous`；同刻走 [QuoteArbiter.shouldApply]
 * 3. **失败退避**：`factor = 1 shl backoffLevel`（cap 4），
 *    `delay = (interval * factor).coerceAtMost(max(POLL_BACKOFF_MAX, interval))`；
 *    `interval` 由 [cadence] 给：默认恒定 3s，生产注入 [SessionAwareCadence]
 *    （休市期间直接睡到下一个行情窗口，**0 请求**）。上限跟着基础节律走，
 *    休市的长等待不会被「30s 上限」砍短
 * 4. **切源**：连续 3 次失败换下一内核；[IllegalArgumentException]（scheme 错）
 *    单独报配置错误，**不计失败/不切源/不退避**
 * 5. **补位**：主链不覆盖或漏行的美股由 [regionBackup] 补；补位失败只提示
 *    不切主链；backupComplete 时退避清零
 * 6. **生命周期**：[pause] = 取消轮询协程，状态 DISCONNECTED、无任何后台活动；
 *    [resume] 清退避/失败计数并立即拉一轮；pause 后在途请求**不得回写状态/推数据**
 * 7. **订阅过滤**：[updateStocks] 后落地按**当前**订阅过滤
 */
class PollingEngine(
    private val chain: List<PollingSource>,
    private val regionBackup: PollingSource?,
    private val http: HttpGet,
    private val clock: Clock,
    private val scope: CoroutineScope,
    /**
     * 基础节律。默认 3s 恒定：状态机契约（单飞 / 退避 / 切源）与「现在几点」无关，
     * 测试不该因为跑在夜里而变红。生产在 `AppModule` 注入 [SessionAwareCadence]。
     */
    private val cadence: PollCadence = fixedCadence(),
) {
    init {
        require(chain.isNotEmpty()) { "chain 至少要有一个内核" }
    }

    private val _quotes = MutableStateFlow<Map<String, Quote>>(emptyMap())
    val quotes: StateFlow<Map<String, Quote>> = _quotes

    private val _status = MutableStateFlow<FeedStatus>(FeedStatus.Disconnected)
    val status: StateFlow<FeedStatus> = _status

    /** 当前生效的内核下标 */
    private var activeIndex: Int = 0

    /** 当前内核连续失败次数 */
    private var failStreak: Int = 0

    /** 补位源连续失败次数（只用于提示，不触发主链切源） */
    private var backupFailStreak: Int = 0

    /** 已经连续失败了多少「圈」（一圈 = 所有内核都试过一遍） */
    private var backoffLevel: Int = 0

    /** 订阅标的（运行期可变） */
    private var stocks: List<StockConfig> = emptyList()

    /** 每个标的最后一次下发的时间戳（防切源后价格倒退） */
    private val ratchet = mutableMapOf<String, Long>()

    /** 「立即补一轮」唤醒（reconnectNow / updateStocks / resume） */
    private val wakeUp = Channel<Unit>(Channel.CONFLATED)

    /** 「只重算等待时长、不轮询」信号（节假日 overlay 更新，见 [reschedule]） */
    private val rescheduleSignal = Channel<Unit>(Channel.CONFLATED)
    private val pollLock = Mutex()
    private var loopJob: Job? = null

    @Volatile
    private var paused: Boolean = false

    /** 当前生效的内核（调试/展示用） */
    val activeSource: PollingSource get() = chain[activeIndex]

    /** 界面上显示的来源名（随主备切换而变） */
    val sourceLabel: String get() = activeSource.displayName

    /** 当前的轮询间隔（退避后会变长） */
    val currentInterval: Duration get() = delayOf()

    // ==================== 对外方法 ====================

    /** 首次启动轮询。空订阅直接停摆。 */
    fun start(stocks: List<StockConfig>) {
        this.stocks = stocks.toList()
        pruneRatchet()
        paused = false
        if (stocks.isEmpty()) {
            stopLoop()
            _status.value = FeedStatus.Disconnected
            return
        }
        _status.value = FeedStatus.Connecting
        ensureLoop()
    }

    /** 切到后台：取消轮询协程，不保留任何后台活动。 */
    fun pause() {
        paused = true
        stopLoop()
        _status.value = FeedStatus.Disconnected
    }

    /** 回到前台：清退避/失败计数并立即拉一轮。 */
    fun resume() {
        paused = false
        backoffLevel = 0
        failStreak = 0
        backupFailStreak = 0
        if (stocks.isEmpty()) {
            stopLoop()
            _status.value = FeedStatus.Disconnected
            return
        }
        _status.value = FeedStatus.Connecting
        wakeOrStart()
    }

    /** 手动恢复（刷新按钮 / 错误提示里的「重试」）：清计数并立即拉一轮。 */
    fun reconnectNow() {
        paused = false
        backoffLevel = 0
        failStreak = 0
        backupFailStreak = 0
        if (stocks.isEmpty()) {
            _status.value = FeedStatus.Disconnected
            return
        }
        _status.value = FeedStatus.Connecting
        wakeOrStart()
    }

    /**
     * 更新订阅标的（运行期可变）。落地按**当前**订阅过滤；
     * 立刻拉一轮，不要等下一个 3s 周期——新加的票应该马上有价。
     */
    fun updateStocks(next: List<StockConfig>) {
        if (next == stocks) return
        stocks = next.toList()
        pruneRatchet()
        if (stocks.isEmpty()) {
            stopLoop()
            _status.value = FeedStatus.Disconnected
            return
        }
        if (paused) return
        _status.value = if (_status.value is FeedStatus.Connected) _status.value else FeedStatus.Connecting
        wakeOrStart()
    }

    /**
     * **只重算等待节律，不立即轮询** —— 节假日 overlay 更新（自动拉取/缓存命中）后调用。
     *
     * 休市时引擎可能在睡一个很长的定时器（如「睡到下一个交易日 09:15」）；日历一变
     * （新装上的 overlay 把某天标成休市 / 多放一天）这个定时器就过时了。这里唤醒等待
     * 循环让它按最新日历重算 `delayOf()`，**不会**调用 `pollOnce()`——所以不会因为
     * 一次日历更新多发一轮报价请求。循环没在跑（未启动或已暂停）时是 no-op。
     */
    fun reschedule() {
        if (loopJob?.isActive == true) rescheduleSignal.trySend(Unit)
    }

    // ==================== 轮询循环 ====================

    /**
     * 唤醒正在 delay 的循环；循环没跑就拉起（首圈自带立即 poll）。
     * 不能两者都做：刚 ensureLoop 又 trySend 会让首圈 delay 被跳过、连发两轮。
     */
    private fun wakeOrStart() {
        if (loopJob?.isActive == true) {
            // CONFLATED：连续点多次只留一次唤醒；轮询进行中时 tryLock 挡重入
            wakeUp.trySend(Unit)
        } else {
            ensureLoop()
        }
    }

    private fun ensureLoop() {
        if (loopJob?.isActive == true) return
        loopJob = scope.launch {
            // 单飞：顺序 poll + delay，天然无叠发
            while (isActive) {
                pollOnce()
                if (!isActive) break
                awaitNextRound()
            }
        }
    }

    /** 等待下一轮：`wakeUp` = 立刻 poll；`rescheduleSignal` = 只按最新日历重算等待；超时 = 到点 poll。 */
    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun awaitNextRound() {
        while (currentCoroutineContext().isActive) {
            val wait = delayOf()
            // CONFLATED 唤醒：reconnectNow / updateStocks / resume 可跳过剩余等待
            val wake = withTimeoutOrNull(wait) {
                select<WakeReason> {
                    // 两条信号同时挂起时优先 PollNow（有活要干）
                    wakeUp.onReceive { WakeReason.PollNow }
                    rescheduleSignal.onReceive { WakeReason.Reschedule }
                }
            } ?: return
            if (wake == WakeReason.PollNow) return
            // Reschedule：不 poll，回到循环顶部按最新日历重新算 wait
        }
    }

    private enum class WakeReason { PollNow, Reschedule }

    private fun stopLoop() {
        loopJob?.cancel()
        loopJob = null
    }

    /** 下一次轮询的延迟：基础节律（时段感知），失败时在其上乘退避系数。 */
    private fun delayOf(): Duration {
        val base = cadence.intervalFor(stocks, clock.now())
        if (backoffLevel <= 0) return base
        val factor = 1 shl backoffLevel.coerceIn(0, 4)
        // 上限跟着基础节律走：休市的长等待时「cap 30s」会把节律反过来砍短。
        // 反过来，基础节律已经 ≥30s 时退避不再加长——退避的目的是别用 3s 打爆
        // 一个挂掉的源，不是给休市加戏（那里本来就没有请求）。
        val cap = maxOf(AppConfig.POLL_BACKOFF_MAX, base)
        return (base * factor).coerceAtMost(cap)
    }

    private suspend fun pollOnce() {
        // Mutex.tryLock 防重入：任何路径都不叠发
        if (!pollLock.tryLock()) return
        try {
            doPoll()
        } finally {
            pollLock.unlock()
        }
    }

    private suspend fun doPoll() {
        if (paused || !currentCoroutineContext().isActive) return
        val snapshot = stocks
        if (snapshot.isEmpty()) {
            _status.value = FeedStatus.Disconnected
            return
        }

        val source = chain[activeIndex]
        val targets = coveredBy(source, snapshot)
        val collected = mutableListOf<Quote>()
        var primaryOk = false
        var primaryError: Exception? = null

        if (targets.isEmpty()) {
            primaryError = PollFailure("当前内核不覆盖任何订阅市场")
        } else {
            try {
                collected += fetchQuotes(source, targets)
                primaryOk = true
            } catch (e: CancellationException) {
                throw e // 取消不是失败：不许掉进补位/失败计数（与 SinaCatalog 同约定）
            } catch (e: IllegalArgumentException) {
                // scheme 写错是编码错误，不是可重试的网络失败。
                // 单独上报，不计失败、不切源、不退避。
                onConfigurationError(e)
                return
            } catch (e: Exception) {
                primaryError = e
            }
        }

        // 已取消/已暂停就不要再发补位请求（取消发生在主链请求在途时）
        if (!currentCoroutineContext().isActive || paused) return

        // 主链声明覆盖不到的市场（美股）以及这一轮没拿到的美股，由补位源补一次。
        fillFromBackup(collected, snapshot)

        if (!currentCoroutineContext().isActive || paused) return

        if (primaryOk) {
            onSuccess(collected)
        } else {
            // 主源失败但补位有价：先落地行情，再记失败
            applyQuotes(collected)
            val got = collected.map { it.identityKey() }.toSet()
            onFailure(
                primaryError ?: PollFailure("本轮没有任何行情"),
                backupComplete = collected.isNotEmpty() && snapshot.all { it.key in got },
            )
        }
    }

    private suspend fun fetchQuotes(source: PollingSource, targets: List<StockConfig>): List<Quote> {
        val res = http.get(source.batchQuoteUri(targets), source.requestHeaders())
        if (!res.isOk) throw PollFailure(res.failureLabel)
        val quotes = source.parseBatchQuotes(res.body, targets)
        if (quotes.isEmpty()) {
            // HTTP 200 但一条都解析不出来：报文结构变了或全是脏数据，按失败处理
            throw PollFailure("响应里没有可用的报价")
        }
        return quotes
    }

    /**
     * 用补位源补齐 [collected] 里缺的标的。
     * 两种情况会补：主链**不声明**支持这个市场；主链声明支持但这一轮漏行。
     * 补位失败只提示，**不切主链**。
     */
    private suspend fun fillFromBackup(collected: MutableList<Quote>, snapshot: List<StockConfig>) {
        val backup = regionBackup ?: return
        val got = collected.map { it.identityKey() }.toSet()
        val need = snapshot.filter { it.region in backup.markets && it.key !in got }
        if (need.isEmpty()) {
            backupFailStreak = 0
            return
        }
        try {
            collected += fetchQuotes(backup, need)
            backupFailStreak = 0
        } catch (e: CancellationException) {
            throw e // 取消不算补位失败，不能污染 backupFailStreak
        } catch (e: Exception) {
            // 补位失败只提示、不切主链；scheme 错同样只是「补位不可用」
            backupFailStreak++
        }
    }

    private fun onSuccess(quotes: List<Quote>) {
        if (paused) return
        failStreak = 0
        backoffLevel = 0
        val gap = coverageGap(chain[activeIndex], quotes)
        _status.value = FeedStatus.Connected(gap)
        applyQuotes(quotes)
    }

    /**
     * 落地报价（棘轮 + StateFlow），**不碰状态机**。
     * 在途请求用的是 await 之前的订阅快照；落地按「当前」订阅过滤。
     */
    private fun applyQuotes(quotes: List<Quote>) {
        if (paused || quotes.isEmpty()) return
        val nowMs = clock.now().toEpochMilliseconds()
        val subscribed = stocks.map { it.key }.toSet()
        val applied = mutableListOf<Quote>()
        for (quote in quotes) {
            val key = quote.identityKey()
            if (key !in subscribed) continue
            val ms = quote.timestampMillis ?: nowMs
            // 未来时间戳必须挡在棘轮**之前**：ratchet 只增不减、没有 TTL，
            // 一个脏时间戳会让这只票此后每一轮都被判「更旧」而丢弃。
            if (ms > nowMs + MAX_FUTURE_SKEW.inWholeMilliseconds) continue
            val previous = ratchet[key]
            if (previous != null && ms < previous) continue
            if (previous != null && ms == previous) {
                // 同刻规则（QuoteArbiter：socket > snapshot，同源同刻放行）
                if (!QuoteArbiter.shouldApply(_quotes.value[key], quote)) continue
            }
            ratchet[key] = ms
            applied += quote
        }
        if (applied.isNotEmpty()) {
            _quotes.update { map -> map + applied.associateBy { it.identityKey() } }
        }
    }

    private fun onConfigurationError(error: IllegalArgumentException) {
        if (paused) return
        _status.value = FeedStatus.Error("数据源配置错误：$error")
    }

    private fun onFailure(error: Exception, backupComplete: Boolean) {
        if (paused) return
        failStreak++
        val source = chain[activeIndex]

        if (failStreak >= AppConfig.POLL_FAILOVER_AFTER && chain.size > 1) {
            failStreak = 0
            val from = activeIndex
            activeIndex = nextViableIndex(from)
            if (activeIndex == 0) {
                // 转回主力 = 一圈试遍
                backoffLevel++
            }
            // activeIndex == from：没有能带队的备源，原地退避（不切）
        } else if (failStreak >= AppConfig.POLL_FAILOVER_AFTER) {
            // 只有一个内核：没有可切的，直接进退避
            failStreak = 0
            backoffLevel++
        }

        if (backupComplete) {
            // 主源挂了但每个订阅标的都有价（补位补全）。数据完整：
            // 状态按「有数据」算，也不放慢节奏。失败次数照常累计（该切源还是要切）。
            backoffLevel = 0
            _status.value = FeedStatus.Connected(null)
            return
        }

        if (backoffLevel > 0) {
            val wait = delayOf()
            // 休市停轮询：这个长等待不是「退避」，是「市场关了，下一个窗口再见」。
            // 对着用户说「已放慢到 64800s 重试」既难读也是假话——今晚不会重试。
            // 此时没有请求可发，状态按「有数据」算（最后一次成功拿到的价格仍然有效）。
            if (wait >= IDLE_WAIT_THRESHOLD) {
                _status.value = FeedStatus.Connected(null)
                return
            }
            _status.value = FeedStatus.Error(
                "行情源暂时都不通：${describe(error)}（已放慢到 ${wait.inWholeSeconds}s 重试）",
            )
        } else if (_status.value == FeedStatus.Connecting) {
            _status.value = FeedStatus.Error(describe(error))
        }
        // 已 Connected 且还没进退避：单次失败不打扰用户，保持 Connected
    }

    // ==================== 覆盖 / 切源辅助 ====================

    /** 当前内核声明支持、且订阅里确实存在的那部分标的。 */
    private fun coveredBy(source: PollingSource, snapshot: List<StockConfig>): List<StockConfig> =
        snapshot.filter { it.region in source.markets }

    /** [source] 自己或补位源能覆盖这只票的市场吗？ */
    private fun canServe(stock: StockConfig, source: PollingSource): Boolean =
        stock.region in source.markets || (regionBackup != null && stock.region in regionBackup.markets)

    /** [source] 能当主力吗：自己至少覆盖一只订阅标的，且缺口有补位源兜。 */
    private fun canLead(source: PollingSource): Boolean =
        stocks.any { it.region in source.markets } && stocks.all { canServe(it, source) }

    /** 下一个**能带队**的内核下标；都不行时按原顺序轮转。 */
    private fun nextViableIndex(from: Int): Int {
        for (step in 1..chain.size) {
            val index = (from + step) % chain.size
            if (canLead(chain[index])) return index
        }
        return (from + 1) % chain.size
    }

    /**
     * 当前内核覆盖不到几只订阅标的（补位源能兜的不算）；全覆盖返回 null。
     * 第二个分支是补位源自己的健康度：连续失败达到阈值时也要说话。
     * 第三个分支：声明覆盖 ≠ 本轮真的拿到了，漏行也要说话。
     *
     * W37：文案必须与卡片上的事实一致。「停在旧价」只有在**真有旧价**时才成立；
     * 首轮订阅、缓存被清过的票，卡片显示的是「--」，说它「停在旧价」就是假话。
     */
    private fun coverageGap(source: PollingSource, quotes: List<Quote>): String? {
        val unsupported = stocks.filter { !canServe(it, source) }
        if (unsupported.isNotEmpty()) {
            return "${source.displayName} 不提供 ${unsupported.size} 只标的的行情" +
                parkedSuffix(unsupported)
        }
        val backup = regionBackup
        if (backup != null && backupFailStreak >= AppConfig.POLL_FAILOVER_AFTER) {
            val served = stocks.filter { it.region in backup.markets }
            return "${backup.displayName}（备用源）连续失败，它负责的标的" + parkedSuffix(served)
        }
        val got = quotes.map { it.identityKey() }.toSet()
        val missing = stocks.filter { it.key !in got }
        if (missing.isNotEmpty()) {
            return "本轮有 ${missing.size} 只标的没返回行情" + parkedSuffix(missing)
        }
        return null
    }

    /**
     * 这批标的现在「停」在哪儿：有旧价的才叫停在旧价，没拿到过报价的要说还没有报价。
     * 两者都有时分开计数——一句话里既不能说谎，也不能把两种情况糊成一句。
     */
    private fun parkedSuffix(symbols: List<StockConfig>): String {
        if (symbols.isEmpty()) return ""
        val parked = symbols.count { _quotes.value.containsKey(it.key) }
        return when {
            parked == 0 -> "，暂时还没有报价"
            parked == symbols.size -> "，它们会停在旧价"
            else -> "，其中 $parked 只会停在旧价"
        }
    }

    private fun pruneRatchet() {
        val keep = stocks.map { it.key }.toSet()
        ratchet.keys.retainAll(keep)
        // 报价缓存与棘轮同口径裁剪：被移除的标的不留旧价（不变量「quotes 只含当前订阅」；
        // 重新加回时也不会先闪一轮旧价，Map 不随增删次数单调增长）。
        _quotes.update { map -> map.filterKeys { it in keep } }
    }

    private companion object {
        /**
         * 等待超过这个量级就不再是「退避」，而是「休市停轮询」。
         *
         * 退避上限是 30s，正常节律是 3s；5 分钟只有「睡到下一个行情窗口」才能达到。
         * 用它区分两种长等待，是为了不在休市时对用户说「已放慢到 64800s 重试」。
         */
        val IDLE_WAIT_THRESHOLD = 5.minutes

        /**
         * 低于这个量级的「未来」时间戳按设备时钟偏差处理，不丢弃。
         * 一天的余量同时容得下设备时钟不准，又能兜住「越界月份被归一化成下一年」
         * 这类脏值。
         */
        val MAX_FUTURE_SKEW = 1.days

        fun Quote.identityKey(): String = "$code@$region"

        fun describe(error: Exception): String = when (error) {
            is PollFailure -> error.message.orEmpty()
            is java.util.concurrent.TimeoutException -> "请求超时"
            else -> error.message ?: error.toString()
        }
    }
}

/** 一次轮询的「可解释失败」（HTTP 状态码 / 空报文）。 */
class PollFailure(message: String) : Exception(message)
