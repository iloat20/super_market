package app.supermarket.core

/**
 * 存档写入的原生入口：**编码 + 落盘一次完成**。
 *
 * 为什么是写入：`JsonFileStore` 每次改动都把整张表重新编码成 JSON 再整文件重写，
 * 而 K 线缓存和自选股在同一张表里 —— 数据量越大，Kotlin 侧「为每个值建 String 再拼」
 * 的成本越高。这里把 `encode + fsync + rename` 整体搬走，Java 侧只传两个路径和两个数组。
 *
 * 为什么读不搬：读只在启动时发生一次，留在 Kotlin 更好调试；写入是热路径。
 *
 * 格式契约：编码结果必须与 `JsonFileStore.encodeMap` **逐字节一致**（见 Rust
 * `src/json_map.rs` 与 `tests/json_map.rs`）—— 文件格式是用户数据的兼容契约，
 * 差一个转义就会让旧版本读不回来。
 */
object StoreNative {

    /** 库由 [SinaNative] 一起加载（同一个 .so）。 */
    val available: Boolean get() = SinaNative.available

    /**
     * 把 `keys/values` 编码成紧凑 JSON 并原子写入 [finalPath]（先写 [tmpPath] 再 rename）。
     *
     * @return `true` 表示已落盘；`false` 表示原生不可用或失败，调用方必须走 Kotlin 路径。
     */
    fun writeJsonMap(
        finalPath: String,
        tmpPath: String,
        keys: Array<String>,
        values: Array<String>,
    ): Boolean {
        if (!available) return false
        if (keys.size != values.size) return false
        return try {
            writeJsonMap0(finalPath, tmpPath, keys, values) == 0
        } catch (t: Throwable) {
            false
        }
    }

    /** `0` 成功；`<0` 失败（已 fsync + rename 完成才会返回 0）。 */
    @JvmStatic
    private external fun writeJsonMap0(
        finalPath: String,
        tmpPath: String,
        keys: Array<String>,
        values: Array<String>,
    ): Int
}
