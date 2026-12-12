package app.supermarket.store

/**
 * 标的身份键 `code@region`。
 *
 * 防 000001 沪深撞车：同一市场同一代码只能出现一次；不同市场可以同代码
 * （000001 沪=上证指数、深=平安银行）。
 */
@JvmInline
value class StockKey(val id: String) {
    constructor(code: String, region: String) : this("$code@$region")

    val code: String get() = id.substringBefore('@')
    val region: String get() = id.substringAfter('@', "")

    override fun toString(): String = id
}
