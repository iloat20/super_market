package app.supermarket.source

import app.supermarket.model.Quote
import app.supermarket.model.StockConfig
import java.net.URI

/**
 * 轮询型行情源：没有长连接，客户端按节奏去问（对应 Flutter `polling_source.dart`）。
 *
 * 与推送型源的区别是**没有**这些东西：地址、握手 Header、登录帧、订阅帧、
 * 心跳帧、收帧分类。轮询根本不存在「连上之后说什么话」——每次请求都是
 * 独立、无状态的。保留的只有三件事：
 *
 * 1. **问哪里**：[batchQuoteUri]，一次带上全部标的；
 * 2. **怎么问**：[requestHeaders]（新浪的 `Referer` 少了就 403）；
 * 3. **怎么读**：[parseBatchQuotes]，原始字节进、[Quote] 出。
 *
 * ## 为什么 [parseBatchQuotes] 收 [ByteArray] 而不是 String
 *
 * 响应的字符集是**协议事实**（新浪/腾讯是 GBK，东财是 UTF-8），怎么解字节
 * 应由知道协议的那一层决定。把它留在传输层，就等于把最容易出错的细节交给
 * 不懂协议的那一层——「该用 utf8 还是 ISO-8859-1」本来就不该是它的问题。
 *
 * ## 解析纪律（三个源共同遵守）
 *
 * - 解析不出来就返回空列表，**不抛异常**：单只票的脏数据不该让整轮轮询失败；
 * - 单行脏数据跳过、不炸整批；
 * - 入库前过 [Quote.hasFiniteNumbers] 把关（派生涨跌幅可能溢出成 Infinity）。
 */
interface PollingSource {
    /** 唯一标识（日志 tag、主备切换计数用） */
    val id: String

    /** 界面展示用的来源名 */
    val displayName: String

    /**
     * 覆盖的市场：`SH` / `SZ` / `HK` / `US`。
     *
     * 属性形态是契约桩约定（feed 的 `PollingEngine` / `FakeSource` 按它编译）；
     * 方法形态 [coversMarkets] 是解析器侧契约。两者互为转发，改一处即可。
     */
    val markets: Set<String>

    /** 覆盖的市场，默认转发 [markets]。实现方以 [coversMarkets] 为准。 */
    fun coversMarkets(): Set<String> = markets

    /** 批量报价地址（一次请求拿全部订阅标的） */
    fun batchQuoteUri(stocks: List<StockConfig>): URI

    /** 请求头（新浪的 `Referer` 少了就 403）。公开源不需要凭证。 */
    fun requestHeaders(): Map<String, String>

    /**
     * 解析批量报价：原始字节进、[Quote] 出。
     *
     * [stocks] 用于把响应里的协议写法映射回内部标的——[Quote] 需要
     * [StockConfig] 才能确定市场和代码。响应里出现没订阅的代码只丢不报。
     */
    fun parseBatchQuotes(bytes: ByteArray, stocks: List<StockConfig>): List<Quote>
}
