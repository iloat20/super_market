package app.supermarket.feed

import app.supermarket.common.MarketSession

/**
 * 行情通道状态（UI 只消费这 4 个值）。
 *
 * 对应 Flutter `FeedStatus` 枚举 + `lastError` 两个 ValueNotifier，合并成
 * 一个不可变状态，走 `StateFlow` 单向更新：
 *
 * | Kotlin | Flutter |
 * | --- | --- |
 * | [Disconnected] | `disconnected` |
 * | [Connecting] | `connecting` |
 * | [Connected] | `connected`（[Connected.lastError] 即覆盖率缺口提示） |
 * | [Error] | `reconnecting` / 配置错误（都带 [lastError]） |
 */
sealed interface FeedStatus {
    /** 需要提示给用户的错误或覆盖缺口；全覆盖且无错时为 null。 */
    val lastError: String?

    /** 已断开（前后台切换主动停摆、空订阅属于这一档）。 */
    data object Disconnected : FeedStatus {
        override val lastError: String? get() = null
    }

    /** 正在建立第一条链路 / 第一次请求还没回来。 */
    data object Connecting : FeedStatus {
        override val lastError: String? get() = null
    }

    /**
     * 已经在收行情。
     * [coverageGap] 是「有几只标的没更新」的提示，全覆盖时为 null。
     */
    data class Connected(val coverageGap: String? = null) : FeedStatus {
        override val lastError: String? get() = coverageGap
    }

    /** 断了正在自动恢复，或数据源配置错误。 */
    data class Error(override val lastError: String) : FeedStatus
}

/**
 * 该不该把 [FeedStatus.lastError] 显示成红色提示条（W26）。
 *
 * **集合竞价（09:15–09:30）一律不显示**：那段时间数据源常常还没给出参考价，
 * 引擎会把「本轮没返回行情」判成缺口，可它不是故障 —— 是还没成交。
 * 价格本来就是静止的，此时弹一条「错误」只会让人以为行情坏了。
 *
 * 判断留在状态机（[FeedStatus] 仍是事实），显示只由时段决定：
 * 同一个 `Connected("本轮有 1 只标的没返回行情")`，竞价时段藏起来，开盘后照常显示。
 */
fun FeedStatus.visibleError(session: MarketSession): String? =
    lastError?.takeIf { !session.isCallAuction }
