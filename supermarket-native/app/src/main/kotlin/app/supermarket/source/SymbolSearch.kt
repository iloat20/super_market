package app.supermarket.source

import app.supermarket.model.StockConfig
import java.net.URI

/**
 * 「按关键词搜股票」的能力（与「下载全量目录」是两件事）。
 * 对应 Flutter `symbol_search.dart`。
 *
 * ## 为什么需要它
 *
 * 换股票原来的做法是先把全市场几千条目录拉下来再本地匹配——实测拉一次
 * 要几十秒，而用户真正想做的只是「输入两个字，选中一只」。搜索建议接口
 * 是另一条路：**输入什么就问什么，一次 170–380ms、131 字节**。
 *
 * ## 为什么与 [PollingSource] 分开
 *
 * | | 目录 | 搜索 |
 * | --- | --- | --- |
 * | 触发时机 | 后台预热 | 每次输入（250ms 防抖） |
 * | 失败影响 | 只影响离线搜索 | 必须让用户知道「这次没搜到」 |
 * | 数据量 | 几千条 | 最多 20 条 |
 *
 * 混成一个接口会让「目录下载失败」和「搜索没结果」的语义搅在一起，
 * 而这两件事的恢复手段完全不同（前者重试，后者换个词）。
 */
interface SymbolSearch {
    /** 唯一标识（日志 tag、将来做多源轮换用） */
    val id: String

    /** 界面展示用的来源名 */
    val displayName: String

    /** 关键词 → 请求地址 */
    fun suggestUri(query: String): URI

    /** 请求头（这类接口普遍校验 Referer） */
    fun requestHeaders(): Map<String, String>

    /**
     * 原始字节 → 候选股票。收 [ByteArray] 而不是 String：字符集是协议细节
     * （东财是 UTF-8 JSON，换一家可能是 GBK），该由知道协议的实现解码。
     *
     * 解析不出东西时返回空列表，**不抛异常**：搜索是高频交互，
     * 服务端偶尔返回「无结果」或一段 HTML 都很正常，让调用方 try/catch
     * 只会把「没搜到」和「网络坏了」混为一谈。
     */
    fun parse(bytes: ByteArray): List<StockConfig>
}
