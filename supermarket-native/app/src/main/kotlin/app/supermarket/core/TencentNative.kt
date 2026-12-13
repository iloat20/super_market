package app.supermarket.core

/**
 * 腾讯行情解析的原生入口。与 [SinaNative] 完全同构（同一块 88 字节记录、同一套解码器），
 * 只是符号表里另一条协议：`~` 分隔、A 股量是**手**、额是**万元**，港股量额都不换算。
 *
 * 两个类而不是一个类加常量：JNI 符号名 = 类名 + 方法名，协议不同就该是两个入口，
 * 这样 R8 的 keep 规则、符号核对、崩溃栈里的定位对象都是分开的。
 */
object TencentNative {

    /** 库由 [SinaNative] 一起加载（同一个 .so），这里只读它的可用性。 */
    val available: Boolean get() = SinaNative.available

    /**
     * 解析一批。返回记录条数；`< 0` 表示「别用我，走 Kotlin」。
     * 缓冲区与新浪共用同一套按线程独占的 direct buffer。
     */
    fun parse(response: ByteArray, wireSymbols: Array<String>, out: java.nio.ByteBuffer): Int {
        if (!available) return -1
        return try {
            parseTencent(response, wireSymbols, out)
        } catch (t: Throwable) {
            -1
        }
    }

    @JvmStatic
    private external fun parseTencent(
        response: ByteArray,
        wireSymbols: Array<String>,
        out: java.nio.ByteBuffer,
    ): Int
}
