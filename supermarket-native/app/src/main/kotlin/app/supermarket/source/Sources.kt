package app.supermarket.source

/**
 * 轮询内核的**注册表**：主备顺序表 + 区域补位源。
 * 对应 Flutter `polling_sources.dart` / `symbol_searches.dart`。
 *
 * 这是「换主备」唯一要改的地方——想拿腾讯当主力就把 [defaultChain]
 * 两行调换。顺序有意义：第一个是主力，连续失败
 * `AppConfig.POLL_FAILOVER_AFTER` 次才切下一个，切到底后回到第一个并
 * 放慢节奏。**不按延迟排序**——实测两家 RTT 只差 40ms，但新浪一次能带
 * 更多标的、时间戳更细，作为主力更稳。
 */
object Sources {

    /** 主备链：新浪（主）→ 腾讯（备）。见类注释「顺序有意义」。 */
    val defaultChain: List<PollingSource> = listOf(SinaSource(), TencentSource())

    /**
     * **区域补位源**：主链覆盖不到的市场由它兜住，目前只有美股。
     *
     * 为什么需要：新浪覆盖 A/H/US，腾讯只有 A/H。没有补位源时，只要订阅里
     * 有一只美股，主备切换就永远找不到「覆盖全部」的备源——结果不是
     * 「美股降级」，而是**整个主备切换都失效**，新浪挂了原地退避。
     * 有了它，切到腾讯只意味着 A/H 换源，美股继续由东财供数。
     *
     * 正常路径**不产生任何额外请求**：只有主链不覆盖美股、或主链这一轮漏了
     * 美股，才会补一次。
     */
    val regionBackup: PollingSource = EastmoneyUsSource()

    /**
     * 搜索建议只有一条链：请求只有 200ms、失败时本地目录还能兜住，
     * 再做一套切换逻辑收益很小。为什么主力是东财而不是行情用的新浪：
     * 新浪搜索是 GBK；腾讯搜索只给 10 条且宽泛词被 ETF 霸榜。
     */
    val search: SymbolSearch = EastmoneySuggest()
}
