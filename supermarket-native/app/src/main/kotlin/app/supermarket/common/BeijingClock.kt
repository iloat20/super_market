package app.supermarket.common

import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime

/**
 * 北京时区（固定 +08:00，中国不实行夏令时）——本项目所有行情时间戳所在的**时域**。
 *
 * 三个数据源的报文时间都是北京时间且不带时区后缀（新浪 `2026-11-03 10:04:54`、
 * 腾讯 `20261103100451`），解析层用 [beijingToInstant] 把「北京字段」折算成
 * [Quote.timestampMillis] 那样的挂钟瞬间；反过来 [BeijingClock.nowBeijing] 给出
 * 「现在的北京挂钟」，两者同域，相减就是真实流逝时间。
 */
val BEIJING_ZONE: TimeZone = TimeZone.of("Asia/Shanghai")

/**
 * 「北京挂钟」——可注入的时钟。生产用 [SystemBeijingClock]，测试注入伪时钟
 * （见 `BeijingClockTest`）。
 *
 * 本模块的时段 / 交易日函数都是纯函数、收 [Instant]；「现在几点」只从这里来，
 * 纯函数本身永远不读墙钟——这是 JVM 单测能钉住一切边界的前提。
 */
interface BeijingClock : Clock {

    /** 此刻的**北京挂钟**（字段是北京钟点，与报文时间戳同域）。 */
    fun nowBeijing(): LocalDateTime = now().toLocalDateTime(BEIJING_ZONE)
}

/** 生产实现：走系统墙钟。 */
object SystemBeijingClock : BeijingClock {
    override fun now(): Instant = Clock.System.now()
}

/**
 * 报文里「北京时间字段」（如 `20261103100451` 解析出的年月日时分秒）→ 挂钟瞬间。
 *
 * 这是 [BeijingClock.nowBeijing] 的逆向：同域输入 round-trip 原样还原。
 * 跨域场景（例如把测试注入的 UTC 时刻转成北京挂钟字段）走
 * `instant.toLocalDateTime(BEIJING_ZONE)`，别重复折算。
 */
fun beijingToInstant(fields: LocalDateTime): Instant = fields.toInstant(BEIJING_ZONE)
