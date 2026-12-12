package app.supermarket.source

import app.supermarket.model.IntradayPoint
import app.supermarket.model.Kline
import app.supermarket.model.StockConfig
import java.net.URI

/**
 * 走势图数据源（对应 Flutter `kline_source.dart`）。
 *
 * 与 [PollingSource] 分开而不是合并：报价是**高频、必须极稳**的一条路
 * （3s 一轮，错了整块列表就是错的），K 线是**低频、可以失败**的装饰性数据
 * （打开详情页才拉一次）。接口按「谁需要」切，不按「谁像」切。
 *
 * 只有 6 个核心成员 + 1 个市场过滤。日线和分时各自一个地址、一个解析函数，
 * 没有「帧构造」这类推送专属概念——K 线全是无状态 GET。
 *
 * ## 解析纪律（与 [PollingSource.parseBatchQuotes] 同一条）
 *
 * - 解析不出来返回空列表，**不抛异常**：主备切换靠「空了就换下一个」驱动；
 * - 单行脏数据跳过、不炸整批；
 * - [stock] 必须带：成交量单位是市场事实（A 股腾讯手×100、新浪股），
 *   解析层没有它就没法换算。地址怎么拼和字节怎么读必须共享同一个市场口径。
 */
interface KlineSource {

    /** 唯一标识（`sina` / `tencent`，日志、主备切换、增量同源校验用）。 */
    val id: String

    /** 日线地址。[count] 是想要的根数，服务端通常有上限。 */
    fun dailyUri(stock: StockConfig, count: Int): URI

    /** 当日分时地址（1 分钟粒度）。 */
    fun intradayUri(stock: StockConfig): URI

    /**
     * 请求头。两个源对 `Referer` 的要求不同（腾讯 K 线要带 `gu.qq.com`、
     * 新浪 K 线**不要**——与 `hq.sinajs.cn` 相反），由各自实现决定。
     */
    fun requestHeaders(): Map<String, String>

    /** 解析日线。时间标签是**交易日**（`yyyy-MM-dd`），不含当日的源最后一根是上一交易日。 */
    fun parseDaily(bytes: ByteArray, stock: StockConfig): List<Kline>

    /**
     * 解析当日分时。返回的点必须已按时间升序、且 [IntradayPoint.volume] 是**增量**
     * （腾讯给的是当日累计量，差分在解析层做完）。
     */
    fun parseIntraday(bytes: ByteArray, stock: StockConfig): List<IntradayPoint>

    /**
     * 这个源是否支持该标的。不支持的源会被 [KlineLoader][app.supermarket.store.KlineLoader]
     * 直接跳过，**不发请求**——省一次注定为空的外网往返。
     *
     * 协议事实：新浪 K 线只覆盖沪深（`symbol=hk00700` / `gb_aapl` 实测返回
     * `{"result":{"data":null}}`）；腾讯全市场（美股 `usAAPL.OQ` 照常返回）。
     */
    fun supports(stock: StockConfig): Boolean = true

    companion object {

        /** 一页多少根日线——数据层 `count` 参数的语义单位。80 根 ≈ 四个月。 */
        const val DAILY_PAGE_STEP = 80

        /** 打开详情页时默认要多少根日线 = 一页。 */
        const val DEFAULT_DAILY_COUNT = DAILY_PAGE_STEP

        /**
         * 日线最多取多少根 = 三页 ≈ 一年。**不是接口上限**（实测新浪 `datalen=500`
         * 照样返回 500 根），是可读性上限：绘图区约 350px，240 根时每根只剩
         * 1.46px，蜡烛退化成一条色带。`KlineLoader` 把 `count` 夹在 1..本值。
         */
        const val MAX_DAILY_COUNT = 240
    }
}
