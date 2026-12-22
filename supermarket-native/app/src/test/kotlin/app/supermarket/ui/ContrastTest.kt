package app.supermarket.ui

import androidx.compose.ui.graphics.Color
import app.supermarket.glass.GlassMembrane
import app.supermarket.glass.GlassPalette
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * 文字对比度护栏（WCAG 2.1 AA：正文 4.5:1）。
 *
 * Flutter 版有 `contrast_test.dart`，Kotlin 版一直靠手算——手算会随令牌迭代失效，
 * 所以把公式搬进测试。判的是**三个真实底**：
 *
 * 1. 整页底 `#F0EEE9`（列表卡之外的说明文字、页头）
 * 2. 列表卡（76% 白膜叠在整页底上）——卡片里所有文字真正的背景
 * 3. 详情/订阅弹层（93% 白膜）——比 76% 更亮，对比度是「地板」
 *
 * 白膜让底变亮，深色文字在更亮的底上对比度**更高**，所以卡面一项天然比整页底
 * 宽松；但两边都测：将来谁把膜改深（<0.76），卡面会先崩。
 */
class ContrastTest {

    private val tokens: List<Pair<String, Color>> = listOf(
        "ink" to GlassPalette.ink,
        "inkSoft" to GlassPalette.inkSoft,
        "up" to GlassPalette.up,
        "down" to GlassPalette.down,
        "flat" to GlassPalette.flat,
        "action" to GlassPalette.action,
    )

    @Test
    fun paletteMeetsAaOnPageBackground() {
        tokens.forEach { (name, color) ->
            val ratio = contrast(color, GlassPalette.background)
            println("contrast %-8s on background = %.2f:1".format(name, ratio))
            assertTrue(
                "$name 在整页底上只有 %.2f:1，低于 AA 4.5".format(ratio),
                ratio >= 4.5,
            )
        }
    }

    @Test
    fun paletteMeetsAaOnGlassCard() {
        val card = membrane(GlassMembrane.CARD)
        val sheet = membrane(GlassMembrane.SHEET)
        tokens.forEach { (name, color) ->
            val onCard = contrast(color, card)
            val onSheet = contrast(color, sheet)
            println("contrast %-8s on card = %.2f:1, on sheet = %.2f:1".format(name, onCard, onSheet))
            assertTrue("$name 在列表卡面(76%%)上只有 %.2f:1".format(onCard), onCard >= 4.5)
            assertTrue("$name 在弹层(93%%)上只有 %.2f:1".format(onSheet), onSheet >= 4.5)
        }
    }

    /**
     * 「完成 / 按代码添加」为什么不用 Flutter 的 `#1D6BF3`。
     *
     * 不是洁癖：旧蓝色在整页底上 4.09:1，14sp 粗体踩在 AA 线下。
     * 保留断言 = 谁把它改回去，测试立刻红。
     */
    @Test
    fun legacyActionBlueIsBelowAaAndReplacementIsNot() {
        val legacy = contrast(Color(0xFF1D6BF3), GlassPalette.background)
        val current = contrast(GlassPalette.action, GlassPalette.background)
        println("contrast legacy #1D6BF3 = %.2f:1, action #1A5FD0 = %.2f:1".format(legacy, current))
        assertTrue("旧操作色现在居然过线了？请重新核对取色基线", legacy < 4.5)
        assertTrue("action 色只有 %.2f:1，低于 AA".format(current), current >= 4.5)
    }

    /**
     * 页头时段角标的两颗状态色。
     *
     * §50 起交易时段（`live`）文字与圆点都用 [GlassPalette.up]（#C62828）：
     * 文字按正文 4.5 判；圆点 5dp 图形按 WCAG 非文字 3:1 判。
     * 休市圆点 #8A94A6 照抄 Flutter（见下）。
     */
    @Test
    fun sessionBadgeColorsMeetTheirOwnThresholds() {
        val liveText = contrast(GlassPalette.up, GlassPalette.background)
        val dotLive = contrast(GlassPalette.up, GlassPalette.background)
        val dotRest = contrast(Color(0xFF8A94A6), GlassPalette.background)
        println("contrast badge(live text) = %.2f:1, dot(live) = %.2f:1, dot(rest) = %.2f:1".format(liveText, dotLive, dotRest))
        assertTrue("交易中文字色只有 %.2f:1".format(liveText), liveText >= 4.5)
        assertTrue("交易中圆点只有 %.2f:1".format(dotLive), dotLive >= 3.0)
        // 休市圆点 #8A94A6 实测 2.64:1，按 3:1 差一点，但**色值照抄 Flutter 不改**：
        // 圆点不是唯一信息载体（右侧就是「休市/已收盘」文字），WCAG 对这种装饰性
        // 指示器不作硬性要求。这条断言只是防它继续变浅。
        assertTrue("休市圆点被改浅了：%.2f:1".format(dotRest), dotRest >= 2.5)
    }

    /**
     * 出错提示条的正文色 `#9B1C1C` 压在半透明红膜上。
     *
     * 这条是「价格为什么不动」的唯一解释，21 个字的长句也必须读得清。
     * 底膜是渐变（`#E6FFE1E1` → `#B3FFC9C9`），**两端都要过**：浅端最亮、
     * 深端最饱和，取其中最差的一档当结论。
     */
    @Test
    fun errorHintTextMeetsAa() {
        val light = over(Color(0xE6FFE1E1), GlassPalette.background)
        val dark = over(Color(0xB3FFC9C9), GlassPalette.background)
        val lightRatio = contrast(Color(0xFF9B1C1C), light)
        val darkRatio = contrast(Color(0xFF9B1C1C), dark)
        println("contrast hint #9B1C1C on tinted glass = %.2f:1 (light) / %.2f:1 (dark)".format(lightRatio, darkRatio))
        assertTrue("提示条正文浅端只有 %.2f:1".format(lightRatio), lightRatio >= 4.5)
        assertTrue("提示条正文深端只有 %.2f:1".format(darkRatio), darkRatio >= 4.5)
    }

    // ==================== 计算 ====================

    /** 半透明色叠在不透明底上的实际颜色。 */
    private fun over(top: Color, bottom: Color): Color {
        fun mix(t: Float, b: Float) = t * top.alpha + b * (1f - top.alpha)
        return Color(mix(top.red, bottom.red), mix(top.green, bottom.green), mix(top.blue, bottom.blue))
    }

    /** 白膜叠在整页底上的实际颜色（与 GlassSurface 的叠法一致）。 */
    private fun membrane(alpha: Float): Color {
        val bg = GlassPalette.background
        fun mix(c: Float) = c * alpha + 1f * (1f - alpha)
        return Color(mix(bg.red), mix(bg.green), mix(bg.blue))
    }

    private fun contrast(a: Color, b: Color): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }

    /** WCAG 相对亮度：sRGB 先线性化，再按 0.2126/0.7152/0.0722 加权。 */
    private fun luminance(c: Color): Double {
        fun channel(v: Float): Double {
            val s = v.toDouble()
            return if (s <= 0.03928) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(c.red) + 0.7152 * channel(c.green) + 0.0722 * channel(c.blue)
    }
}
