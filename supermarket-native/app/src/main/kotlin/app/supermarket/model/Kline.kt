package app.supermarket.model

/**
 * 日 K 一根。时间标签是**交易日**（不是挂钟瞬间）——与 [Quote.timestampMillis]
 * 语义不同，混用会把图画错（Flutter 版踩过的坑）。
 */
data class Kline(
    val time: String,
    val open: Double,
    val close: Double,
    val high: Double,
    val low: Double,
    val volume: Double,
    val amount: Double = 0.0,
) {
    /** 单根有效性：价格必须成序，成交量非负。 */
    val isValid: Boolean
        get() = open.isFinite() && close.isFinite() && high.isFinite() && low.isFinite() &&
            volume.isFinite() && volume >= 0 &&
            high >= low && high >= open && high >= close &&
            low <= open && low <= close
}

/** 分时一个点。 */
data class IntradayPoint(
    val time: String,
    val price: Double,
    val volume: Double = 0.0,
    val avgPrice: Double = 0.0,
) {
    val isValid: Boolean
        get() = price.isFinite() && price > 0 && volume.isFinite() && volume >= 0
}

/** 图表模式 */
enum class ChartMode(val label: String) {
    INTRADAY("分时"),
    DAILY("日K"),
}
