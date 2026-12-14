package app.supermarket.ui

import kotlin.math.abs
import kotlin.math.roundToLong
import kotlinx.datetime.toLocalDateTime

/**
 * 行情数字格式化（纯函数，便于单测）。
 *
 * 从 Flutter 版 `format.dart` 1:1 平移 —— 列表卡片、详情弹层、无障碍朗读三处
 * 复用同一套规则，散落各处早晚会出现「列表 2 位、弹层 3 位」的不一致。
 */

/** 价格：A 股报价精度固定 2 位 */
fun formatPrice(value: Double): String = value.toStringMoney(2)

/**
 * 带符号的变化额/幅：`+1.23` / `-1.23` / `0.00`
 *
 * 特意处理 `-0.00`：`(-0.001)` 四舍五入到 2 位会得到 `-0.00`，
 * 在行情里是明显的脏数据观感，统一归零。
 */
fun formatSigned(value: Double, suffix: String = ""): String {
    val rounded = value.toStringMoney(2).toDouble()
    if (rounded == 0.0) return "0.00$suffix"
    val sign = if (rounded > 0) "+" else ""
    return "$sign${value.toStringMoney(2)}$suffix"
}

/**
 * 大数压缩：`16742235` → `1674.22万`，`3774688301` → `37.75亿`
 *
 * 量/额这类数字直接铺出来读不出量级，压缩成「万/亿」才符合看盘习惯。
 */
fun formatCompact(value: Double): String {
    val abs = abs(value)
    return when {
        abs >= 100_000_000 -> "${(value / 100_000_000).toStringMoney(2)}亿"
        abs >= 10_000 -> "${(value / 10_000).toStringMoney(2)}万"
        value == value.roundToLong().toDouble() -> value.toStringMoney(0)
        else -> value.toStringMoney(2)
    }
}

/**
 * `HH:mm:ss`（**北京挂钟**）。
 *
 * 报价时间戳是无时区的北京字段折算来的（`beijingToInstant`），页头秒表也必须显示
 * 北京钟点，不能跟着设备时区走（出差到伦敦看 A 股，秒表写成 02:35 就是错的）。
 */
fun formatClock(instant: kotlin.time.Instant): String {
    val l = instant.toLocalDateTime(app.supermarket.common.BEIJING_ZONE)
    return "${two(l.hour)}:${two(l.minute)}:${two(l.second)}"
}

/**
 * 展示用固定时区。
 *
 * **不是** `ZoneId.systemDefault()`：本项目所有行情时间都在北京时域
 * （见 [app.supermarket.common.BEIJING_ZONE]），展示再折一次设备时区，就会出现
 * 「页头 15:35、详情更新时间 08:35」这种同一块屏两个时区。与 `formatClock` 同源。
 */
private val DISPLAY_ZONE: java.time.ZoneId = java.time.ZoneId.of("Asia/Shanghai")

/**
 * 详情「更新时间」：同一天给秒，跨天给日期。
 *
 * 只写 `15:35:45` 的话，早上 9 点打开 App 看到的是**上一个交易日**的收盘价，
 * 时间却像是今早的——真机上实际发生过的误读。跨天补成 `11-04 15:35`。
 *
 * 时区固定北京（[DISPLAY_ZONE]）：「今天」也按北京日历判，与页头秒表、
 * 交易日补丁同一时域。设备时区只影响系统 UI，不影响行情时间。
 */
fun formatUpdateTime(epochMillis: Long?, nowMillis: Long, placeholder: String = "--"): String {
    if (epochMillis == null) return placeholder
    val zone = DISPLAY_ZONE
    val t = java.time.Instant.ofEpochMilli(epochMillis).atZone(zone)
    val now = java.time.Instant.ofEpochMilli(nowMillis).atZone(zone)
    return if (t.toLocalDate() == now.toLocalDate()) {
        "${two(t.hour)}:${two(t.minute)}:${two(t.second)}"
    } else {
        "${two(t.monthValue)}-${two(t.dayOfMonth)} ${two(t.hour)}:${two(t.minute)}"
    }
}

private fun two(n: Int): String = if (n < 10) "0$n" else "$n"

/**
 * `toStringAsFixed` 的 Kotlin 等价：四舍五入到 [digits] 位、**固定补零**。
 *
 * `Double.toString()` 不补零、科学计数法不可控，直接用会有「143.5」和
 * 「9.1」混排的抖动。这里用 `BigDecimal` 确定性格式化。
 */
private fun Double.toStringMoney(digits: Int): String =
    java.math.BigDecimal(this)
        .setScale(digits, java.math.RoundingMode.HALF_UP)
        .toPlainString()
