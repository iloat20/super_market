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
 * `HH:mm:ss`，null 显示占位。
 * 用 [epochMillis] 传挂钟瞬间，[timeZoneOffsetMinutes] 决定显示时区（默认本机）。
 */
fun formatClock(epochMillis: Long?, placeholder: String = "—"): String {
    if (epochMillis == null) return placeholder
    val l = java.time.Instant.ofEpochMilli(epochMillis)
        .atZone(java.time.ZoneId.systemDefault())
    return "${two(l.hour)}:${two(l.minute)}:${two(l.second)}"
}

/**
 * `HH:mm:ss`（**北京挂钟**）。
 *
 * 与下面按 [epochMillis] 的版本分开：报价时间戳是无时区的北京字段折算来的，
 * 页头秒表也必须显示北京钟点，不能跟着设备时区走（出差到伦敦看 A 股，
 * 秒表写成 02:35 就是错的）。
 */
fun formatClock(instant: kotlin.time.Instant): String {
    val l = instant.toLocalDateTime(app.supermarket.common.BEIJING_ZONE)
    return "${two(l.hour)}:${two(l.minute)}:${two(l.second)}"
}

/** `MM-DD HH:mm`，跨日行情的绝对时间（收盘后再打开不会误读成今天） */
fun formatDateTimeShort(epochMillis: Long?, placeholder: String = "--"): String {
    if (epochMillis == null) return placeholder
    val l = java.time.Instant.ofEpochMilli(epochMillis)
        .atZone(java.time.ZoneId.systemDefault())
    return "${two(l.monthValue)}-${two(l.dayOfMonth)} ${two(l.hour)}:${two(l.minute)}"
}

/**
 * 详情「更新时间」：同一天给秒，跨天给日期。
 *
 * 只写 `15:35:45` 的话，早上 9 点打开 App 看到的是**上一个交易日**的收盘价，
 * 时间却像是今早的——真机上实际发生过的误读。跨天补成 `11-04 15:35`。
 */
fun formatUpdateTime(epochMillis: Long?, nowMillis: Long, placeholder: String = "--"): String {
    if (epochMillis == null) return placeholder
    val zone = java.time.ZoneId.systemDefault()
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
