package app.supermarket.common

import app.supermarket.model.Quote
import kotlin.time.Duration.Companion.minutes

/**
 * 报价新鲜度判定（纯函数，无 I/O）——从 Flutter `lib/utils/quote_freshness.dart` 平移。
 *
 * ## 为什么要它
 *
 * 界面上只有「最新价」三个字，但盘前 09:01 打开、午休后打开、周末打开时，
 * 手里拿的都是**上一个交易日的收盘价**。只靠交易时段判断不出来：时段说明
 * 「现在该不该动」，说不清「这条数据是不是现在这一刻的」。所以判决线只能建立在
 * 「这条数据有多旧」上——超过 [STALE_AFTER] 就没有任何理由再叫它实时价。
 *
 * Flutter 版的历史教训（2026-11-05 真机截图）：页脚写「实时推送」，卡片上却是
 * 昨日收盘 —— 原因是判据挂了 `source == snapshot`，而真实报价全是 `socket`。
 * 本项目不再用来源判定，只认时间差。
 */
object QuoteFreshness {

    /**
     * 「已停止更新」的判决线：5 分钟。
     *
     * 3 秒轮询下 5 分钟 = 100 个周期没有新数据，不可能是正在跳动的实时价；
     * 而 A 股最短的自然静止窗口是午间休市 90 分钟，远大于 5 分钟，
     * 休市一定会被判成快照。阈值取在两者之间，对两边都不敏感。
     */
    val STALE_AFTER = 5.minutes

    /** 同上，毫秒形式（UI 定时器直接用，省一次换算） */
    const val STALE_AFTER_MILLIS: Long = 5 * 60 * 1000

    /**
     * 这条报价是否已停止更新（即：现在看到的不是实时价）。
     *
     * - 没有行情（[Quote.hasData] 为 false）：返回 false。首屏占位既不是实时
     *   也不是快照，界面另有「—」呈现，不该多贴一个「快照」标签。
     * - 有行情但没有时间戳：返回 true。说不清是什么时候的价，就不能叫实时。
     * - 服务端时间戳略超前（分钟级时钟偏差）：返回 false，不因此误标快照；
     *   但超前超过一个判决线周期说明本地时钟被调回，此时按**陈旧**处理，
     *   否则上一交易日的收盘价会被一直说成实时价。
     */
    fun isStale(quote: Quote, nowMillis: Long): Boolean {
        if (!quote.hasData) return false
        val stamp = quote.timestampMillis ?: return true
        val age = nowMillis - stamp
        if (age < 0) return -age > STALE_AFTER_MILLIS
        return age > STALE_AFTER_MILLIS
    }

    /**
     * 距离这条报价变成快照还有多久（毫秒），供 UI 挂一次性定时器。
     *
     * - 返回 null：**不会再变**——没有行情、没有时间戳（恒陈旧）、或已经陈旧。
     *   调用方据此决定「不用挂定时器」。
     * - 返回 0：正好卡在判决线上。[isStale] 是开区间，此刻仍算实时，下一秒才翻转，
     *   调用方必须自己补一点余量。
     * - 服务端时间超前时剩余时间会被钳到 [STALE_AFTER_MILLIS]：保证最多一个判决线
     *   周期就复查一次，不会挂出近 24 小时的定时器。
     */
    fun staleInMillis(quote: Quote, nowMillis: Long): Long? {
        if (!quote.hasData) return null
        val stamp = quote.timestampMillis ?: return null
        if (isStale(quote, nowMillis)) return null
        val remaining = STALE_AFTER_MILLIS - (nowMillis - stamp)
        if (remaining < 0) return null
        return if (remaining > STALE_AFTER_MILLIS) STALE_AFTER_MILLIS else remaining
    }
}

/**
 * 这条报价是不是「只能当收盘价看」（W38）。
 *
 * 盘前与集合竞价里，数据源常把**昨收**填进现价、涨跌填 0：卡片于是渲染成
 * `16.81  0.00  0.00%`，读起来像「今天平盘」——可那时候一笔成交都没有，
 * 这个 0 既不是今天的涨跌，也不是昨天的涨跌，它只是「没有数据」的占位。
 *
 * 判据刻意收窄到三个条件同时成立，避免误伤：
 * - 时段是 [MarketSession.PreOpen] / [MarketSession.CallAuction]；
 * - 涨跌额与涨跌幅**都是 0**；
 * - 有价（无数据的占位卡另有「--」呈现）。
 *
 * 港股竞价时段会给出真实参考价（涨跌非 0），那种帧照常按涨跌渲染——它是有信息的。
 */
fun Quote.showsLastCloseOnly(session: MarketSession): Boolean =
    hasData &&
        (session is MarketSession.PreOpen || session is MarketSession.CallAuction) &&
        change == 0.0 &&
        changePercent == 0.0
