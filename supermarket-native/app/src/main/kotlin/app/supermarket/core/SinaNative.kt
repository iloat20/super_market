package app.supermarket.core

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 原生核心的唯一入口 —— **一条响应只跨一次 JNI**。
 *
 * ## 为什么是这个形状
 *
 * 盯盘页每 500ms 拉一次批量报价，一次响应是「几十只股票 × 33~34 字段」的文本。
 * 在 Kotlin 里拆这段文本，每行都要产生 `String` + `List<String>` + 每个字段的临时串；
 * 一轮就是几百个短命对象，全落在 ART 的分配路径上。
 *
 * 这里的做法：Rust 直接把结果**写进一块 direct ByteBuffer**，Kotlin 用绝对下标
 * 读定长记录（[RECORD_BYTES] 字节/条），只为「真正要展示的那几只」构造 `Quote`。
 * 全程无 `byte[]` 中介、无每条记录的 Java 对象、无回调。
 *
 * ## 契约（与 `src/jni_bridge.rs` 双向对齐，改一边必须改另一边）
 *
 * ```text
 * parseSina(response, wireSymbols, out) -> n >= 0 : 写入 n 条记录
 *                                       -> n <  0 : 不可用，调用方退回 Kotlin 实现
 * ```
 *
 * 记录布局（小端，与 `QuoteRec::write_to` 逐字节一致）：
 * `0` codeIdx:Int · `4` status:Int（**wire 枚举**，不是 `TradingStatus.ordinal`）·
 * `8` price · `16` change · `24` changePct · `32` prevClose · `40` open ·
 * `48` high · `56` low · `64` volume · `72` turnover · `80` tsCompact:Long。
 *
 * ## 三条设计约束
 *
 * 1. **缓冲按线程独占**：direct buffer 被 Rust 直接写本地地址，多个轮询线程共用一个
 *    就是数据竞争。用 `ThreadLocal` 保证「谁调谁有」。
 * 2. **库加载失败不降级报错**：`available == false` 时整条链路走 Kotlin 原实现，
 *    功能不变、只是慢一点 —— 原生库不该成为可用性的单点。
 * 3. **不做任何业务判断**：这里只搬字节。时间戳折算、状态映射、去重、排序全在
 *    `SinaSource` / 上层，保持可在 JVM 单测里覆盖。
 */
object SinaNative {

    /** 每条记录的字节宽度，必须等于 Rust `sina::RECORD_BYTES`。 */
    const val RECORD_BYTES = 88

    private const val LIB_NAME = "supermarket_core"

    /** 状态字段的 wire 枚举（Rust `sina::STATUS_*`），与 [app.supermarket.model.TradingStatus] 的 ordinal 无关。 */
    const val STATUS_NORMAL = 0
    const val STATUS_SUSPENDED = 1
    const val STATUS_DELISTED = 2
    const val STATUS_UNKNOWN = 3

    /** 库加载是**一次性**的：失败就永久走 Kotlin 路径，不在每次轮询里重试。 */
    val available: Boolean = try {
        System.loadLibrary(LIB_NAME)
        true
    } catch (t: Throwable) {
        false
    }

    private val buffers = object : ThreadLocal<ByteBuffer>() {
        override fun initialValue(): ByteBuffer = allocate(32)

        private fun allocate(records: Int): ByteBuffer =
            ByteBuffer.allocateDirect(records * RECORD_BYTES).order(ByteOrder.LITTLE_ENDIAN)
    }

    /**
     * 取本线程的复用缓冲，容量至少容纳 [maxRecords] 条。
     *
     * 容量不够时才重新分配（并替换 ThreadLocal），常态是零分配。
     */
    fun buffer(maxRecords: Int): ByteBuffer {
        val need = maxRecords.coerceAtLeast(1) * RECORD_BYTES
        val current = buffers.get()!!
        if (current.capacity() >= need) return current
        val bigger = ByteBuffer.allocateDirect(need).order(ByteOrder.LITTLE_ENDIAN)
        buffers.set(bigger)
        return bigger
    }

    /**
     * 解析一批。返回记录条数；`< 0` 表示「别用我，走 Kotlin」。
     *
     * 任何异常都折成 `-1`：原生层出问题时用户看到的应该是「慢一点」，不是崩溃。
     */
    fun parse(response: ByteArray, wireSymbols: Array<String>, out: ByteBuffer): Int {
        if (!available) return -1
        return try {
            parseSina(response, wireSymbols, out)
        } catch (t: Throwable) {
            -1
        }
    }

    @JvmStatic
    private external fun parseSina(
        response: ByteArray,
        wireSymbols: Array<String>,
        out: ByteBuffer,
    ): Int
}
