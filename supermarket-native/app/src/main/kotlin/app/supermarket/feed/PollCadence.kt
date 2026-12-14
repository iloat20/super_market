package app.supermarket.feed

import app.supermarket.AppConfig
import app.supermarket.common.Market
import app.supermarket.common.MarketSession
import app.supermarket.model.StockConfig
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * 轮询节律：**这一刻该隔多久再问一次**。
 *
 * 抽成接口而不是把 `3s` 写死在引擎里，是因为「多久问一次」属于**产品节奏**，
 * 而「问失败怎么办」属于**状态机**。两者混在一起时，改节律要动状态机测试，
 * 而状态机测试用的是虚拟时间——一改就是几十条断言跟着漂。
 *
 * 默认实现 [fixedCadence] 保持 3s 恒定：引擎的契约测试（单飞 / 退避 / 切源）
 * 关心的是「失败几轮之后做什么」，不是「晚上几点」，不该被时段影响。
 */
fun interface PollCadence {
    /**
     * @param stocks 当前订阅标的（空列表时由调用方决定不轮询）
     * @param now 当前瞬间（北京/美东折算都在 [MarketSession] 内部完成）
     */
    fun intervalFor(stocks: List<StockConfig>, now: Instant): Duration
}

/** 恒定节律：测试与「不关心时段」的调用方用。 */
fun fixedCadence(interval: Duration = AppConfig.POLL_INTERVAL): PollCadence =
    PollCadence { _, _ -> interval }

/**
 * 时段感知节律（生产用）：**有行情才轮询，休市 0 请求**。
 *
 * ## 规则（W36 起）
 *
 * | 时刻 | 间隔 | 期间请求数 |
 * | --- | --- | --- |
 * | 任一订阅市场在行情窗口内（含集合竞价 / 收市竞价） | `POLL_INTERVAL`（3s） | 1200/h |
 * | 刚收盘的 [AppConfig.POLL_SETTLE_AFTER_CLOSE] 内（抓官方收盘价） | 3s | ≤20 |
 * | 其余：未开盘 / 午休 / 已收盘 / 周末 / 节假日 | **下一次窗口开始**（可能是 18 小时后） | **0** |
 *
 * ## 为什么必须「停」而不是「放慢」
 *
 * 报价只在有成交时更新。W35 曾把休市降到 30–60s，但那仍然是轮询：一天仍有
 * 上万条无信息量请求，而且「收盘价」要等到下一档才被发现。W36 把节律变成
 * **事件驱动**：窗口外不发请求，只留一个定时器拨到下一个窗口开始。
 * 用户回到前台（`resume()`）或改自选（`updateStocks()`）仍会立刻补一轮，
 * 不会出现「打开 App 还要等定时器」。
 *
 * ## 为什么按「订阅市场并集」判
 *
 * 与页头角标、太极同一个口径：只要有一只票可能跳（A 股收盘、港股 16:10 前），
 * 整页就按 3s 走。混合自选里三个市场的窗口互相错开，不能只看一个市场。
 *
 * ## 为什么保留收盘后 60s 宽限
 *
 * 沪深 15:00、港股 16:10、美股 16:00 的官方收盘价/收市竞价结果常在收盘后几秒
 * 才写进行情。收盘即停会把最后一笔定格在「收盘前 3 秒」，那是错误的收盘价。
 * 60s 只多 20 次请求，换来的是自选列表里的收盘价是对的。
 */
object SessionAwareCadence : PollCadence {

    /** 找不到下一个窗口（日历表损坏等）时的兜底：半小时后再试，绝不死循环。 */
    private val FALLBACK = 30.minutes

    override fun intervalFor(stocks: List<StockConfig>, now: Instant): Duration {
        if (stocks.isEmpty()) return AppConfig.POLL_INTERVAL
        val markets = stocks.map { Market.fromRegion(it.region) }.distinct()

        // 任一场内：按产品节律
        if (markets.any { MarketSession.isInTradingWindow(now, it) }) {
            return AppConfig.POLL_INTERVAL
        }

        // 刚收盘：收尾抓最后一笔（官方收盘价常在收盘后几秒才落地）。
        // 只看「今天的收盘」，午休不算——午休宽限等于每天白抓一分钟。
        val lastClose = MarketSession.lastCloseAtOrBefore(now, markets)
        if (lastClose != null && now - lastClose < AppConfig.POLL_SETTLE_AFTER_CLOSE) {
            return AppConfig.POLL_INTERVAL
        }

        // 休市：0 请求，定时器拨到下一个窗口开始
        val next = MarketSession.nextWindowStart(now, markets) ?: return FALLBACK
        return (next - now).coerceAtLeast(1.seconds)
    }
}
