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
 * 该不该把 [FeedStatus.lastError] 显示成红色提示条（W26 / W37）。
 *
 * **覆盖缺口只在「连续竞价」显示**：盘前、集合竞价、午休、收盘后、周末与节假日，
 * 数据源本来就不给新价，引擎把「本轮没返回行情」判成缺口是**事实**，但不是故障 ——
 * 那段时间价格本来就该静止。09:13 弹出的「3 只标的没返回行情，它们会停在旧价」
 * 就是这条规则没盖住盘前（W37 缺陷）。
 *
 * 判断留在状态机（[FeedStatus] 仍是事实），显示只由时段决定：
 * 同一个 `Connected(缺口)`，盘中照常显示，其余时段一律压掉。
 *
 * 硬错误（[FeedStatus.Error]：源全不通 / 配置错）例外——它跟「有没有新价」无关，
 * 只在集合竞价这个最怕开盘前红条的窗口里压掉。
 */
fun FeedStatus.visibleError(session: MarketSession): String? = when (this) {
    // 缺口 = 本轮某几只没更新。只有「该更新」的时段才值得说。
    is FeedStatus.Connected -> coverageGap?.takeIf { session.expectsQuotes }
    else -> lastError?.takeIf { !session.isCallAuction }
}

/**
 * 这个时段该不该有新报价进来。
 *
 * 只有连续竞价算：集合竞价还在撮合（09:25 才出开盘价），盘前连撮合都没开始，
 * 午休 / 收盘后 / 休市更是整天没有新帧。它们都不是「行情坏了」。
 */
val MarketSession.expectsQuotes: Boolean
    get() = this is MarketSession.Trading
