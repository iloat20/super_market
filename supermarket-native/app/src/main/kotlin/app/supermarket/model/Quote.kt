package app.supermarket.model


/**
 * 交易状态，对应官方 quote 报文里的 `ts` 字段。
 *
 * ⚠️ `ts` **不是**时间戳（时间戳是 `t`），而是交易状态枚举。
 * 0 正常交易 / 1 停牌 / 2 已退市 / 3 熔断。
 */
enum class TradingStatus(val label: String) {
    NORMAL("正常交易"),
    SUSPENDED("停牌"),
    DELISTED("已退市"),
    HALTED("熔断"),
    /** 未知值：官方后续新增枚举时不让 UI 崩，也不瞎猜含义 */
    UNKNOWN("—"),
    ;

    val isAbnormal: Boolean
        get() = this == SUSPENDED || this == DELISTED || this == HALTED

    companion object {
        fun fromCode(code: Int?): TradingStatus = when (code) {
            0 -> NORMAL
            1 -> SUSPENDED
            2 -> DELISTED
            3 -> HALTED
            else -> UNKNOWN
        }
    }
}

/** 涨跌方向（A 股习惯：涨红、跌绿、平灰） */
enum class QuoteTrend { UP, DOWN, FLAT }

/**
 * 行情来源。
 *
 * 为什么区分：收盘后价格自然静止；界面只一个数字不说来源，用户看到价格不动
 * 会以为卡死；标成「快照」才是对静止数据的正确解释。
 */
enum class QuoteSource(val label: String) {
    /** 3s 轮询快照 */
    SNAPSHOT("快照"),
    /** 历史回填 */
    BACKFILL("回填"),
    ;

    companion object {
        /** 报文默认来源：轮询到的都是快照。 */
        val DEFAULT = SNAPSHOT
    }
}

/**
 * 单只股票的行情快照。不可变 —— 变更用 `copy()`。
 *
 * 字段全部来自官方 quote 报文，没有自造字段。
 * 解析器只负责字段映射；入库前 [hasFiniteNumbers] 统一把关。
 */
data class Quote(
    val code: String,
    val price: Double,
    val region: String = "",
    val change: Double = 0.0,
    val changePercent: Double = 0.0,
    val previousClose: Double = 0.0,
    val open: Double = 0.0,
    val high: Double = 0.0,
    val low: Double = 0.0,
    val volume: Double = 0.0,
    val turnover: Double = 0.0,
    val tradingStatus: TradingStatus = TradingStatus.NORMAL,
    val timestampMillis: Long? = null,
    val source: QuoteSource = QuoteSource.DEFAULT,
) {
    val hasData: Boolean get() = price > 0

    /**
     * 所有数值字段都是有限数。
     *
     * 输入字段大多已被各源的 `_num` 挡过 NaN / Infinity，但 [change] /
     * [changePercent] 是**派生值**：一个有限却极大的现价仍能让
     * `change / prevClose * 100` 溢出成 Infinity。解析层在入库前统一把关。
     */
    val hasFiniteNumbers: Boolean
        get() = price.isFinite() && change.isFinite() && changePercent.isFinite() &&
            previousClose.isFinite() && open.isFinite() && high.isFinite() &&
            low.isFinite() && volume.isFinite() && turnover.isFinite()

    val trend: QuoteTrend
        get() = if (!hasData) {
            QuoteTrend.FLAT
        } else {
            val v = if (change != 0.0) change else changePercent
            when {
                v > 0 -> QuoteTrend.UP
                v < 0 -> QuoteTrend.DOWN
                else -> QuoteTrend.FLAT
            }
        }

    companion object {
        /** 无行情占位（首帧、未订阅成功时使用） */
        fun empty(code: String, region: String = ""): Quote = Quote(
            code = code,
            price = 0.0,
            region = region,
            tradingStatus = TradingStatus.UNKNOWN,
        )
    }
}

/**
 * 订阅标的配置。身份键 `code@region`，防 000001 沪深撞车。
 *
 * [name] 来自 UTF-8 的目录接口，**不用** GBK 报文里的名称（会乱码）。
 */
data class StockConfig(
    val code: String,
    val name: String,
    val region: String,
    val exchange: String? = null,
) {
    val key: String get() = "$code@$region"

    fun matchesWire(wireSymbol: String): Boolean = wireSymbol == this.wireSymbol

    /**
     * 协议写法兜底。**真正的 wire symbol 规则在 `source` 包**（各源不同），
     * 这里只给一个默认参考值，供测试和日志用。
     *
     * - A 股：`sh600519` / `sz000651`
     * - 港股：`rt_hk00700`（前缀是 `rt_hk` 不是 `hk`，实测）
     * - 美股：`gb_aapl`（前缀 `gb_` + 小写代码，不带交易所后缀）
     */
    val wireSymbol: String
        get() = when (region) {
            "SH" -> "sh$code"
            "SZ" -> "sz$code"
            "HK" -> "rt_hk$code"
            "US" -> "gb_${code.lowercase()}"
            else -> code
        }
}

/**
 * 同刻报价裁决（Flutter `shouldApplyQuote` 的 1:1 平移）。
 *
 * 规则（从 Dart 版注释抽出来）：
 * 1. 时间戳新者胜；
 * 2. 同刻：socket > snapshot（实时优先）；
 * 3. 同刻同源不同帧：放行（盘中 3s 内可能同秒两帧）。
 */
object QuoteArbiter {
    fun shouldApply(old: Quote?, new: Quote): Boolean {
        if (old == null) return true
        val oldT = old.timestampMillis ?: return true
        val newT = new.timestampMillis ?: return true
        return when {
            newT > oldT -> true
            newT < oldT -> false
            // 同刻：优先「实时」语义（本项目都是快照，此处保持规则完整）
            else -> new.source.ordinal <= old.source.ordinal
        }
    }
}


