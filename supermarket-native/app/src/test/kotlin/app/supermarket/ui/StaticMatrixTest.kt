package app.supermarket.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Density
import app.supermarket.common.BEIJING_ZONE
import app.supermarket.common.BeijingClock
import app.supermarket.glass.GlassPalette
import app.supermarket.model.StockConfig
import java.io.File
import kotlin.time.Instant
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.toInstant
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * W12 静态矩阵：**页头 × 字号 × 时段**。
 *
 * ## 为什么要有这个文件
 *
 * W10 的三档降级（原样 / 缩到 0.78 / 角标换行）过去只被四个手写用例覆盖
 * （1.0×、2.0×、3.0×、4.0× + 集合竞价），时段只测了「交易中」「并集不误报收盘」。
 * 真机走查欠着（无 adb），于是「某个字号 + 某个时段标签」的组合一旦越界，没人会发现。
 *
 * 这里不钉像素坐标（钉死了每改一次字距就要重算），只钉**几何不变量**：
 *
 * 1. 秒表与角标都必须落在根布局内（右边界不越界、左边界不为负）；
 * 2. 两者**不许相交**——同一行时段表右侧 ≤ 角标左侧，换行时角标顶 ≥ 秒表底；
 * 3. 矩阵每个格子的时段文案必须与钉死时刻一致（字号不该改变时段判定）。
 *
 * 每个格子都会落一张 PNG（`build/glass-baselines/matrix/`），改动后可以直接
 * 逐张看，等于把「真机看一眼」里纯静态的那部分搬到本地。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xhdpi")
class StaticMatrixTest {

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val aShare = StockConfig(code = "600519", name = "贵州茅台", region = "SH")

    /** 一个矩阵格子：钉死时刻 + 期望时段文案 + 文件名 slug。 */
    private data class Case(
        val hour: Int,
        val minute: Int,
        val label: String,
        val slug: String,
        val day: Int = 11,
    )

    private val cases = listOf(
        Case(9, 5, "未开盘", "preopen"),
        Case(9, 20, "集合竞价", "auction"),
        Case(10, 4, "交易中", "trading"),
        Case(12, 0, "午间休市", "lunch"),
        Case(15, 30, "已收盘", "closed"),
        // 2026-12-12 是周六：休市口径（Rest.Weekend）
        Case(10, 4, "休市", "rest", day = 12),
    )

    private val scales = listOf(1.0f, 1.3f, 1.5f, 2.0f, 3.0f, 4.0f)

    @Test
    fun headerMatrixKeepsGeometryAndSessionLabel() {
        var scale by mutableStateOf(scales.first())
        var case by mutableStateOf(cases.first())
        val baseDensity = rule.density.density

        rule.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(baseDensity, fontScale = scale)
            ) {
                SupermarketTheme {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .background(GlassPalette.background)
                    ) {
                        QuoteListHeader(
                            stocks = listOf(aShare),
                            ticks = 3,
                            clock = clockAt(case),
                            refresh = false,
                        )
                    }
                }
            }
        }

        val report = StringBuilder("\n| 字号 | 时段 | 秒表 (l,t,r,b) | 角标 (l,t,r,b) | 行布局 | 头高 |\n")
        report.append("| --- | --- | --- | --- | --- | --- |\n")

        for (s in scales) {
            for (c in cases) {
                scale = s
                case = c
                rule.waitForIdle()

                val clock = rule.onNodeWithText(clockText(c))
                    .fetchSemanticsNode().boundsInRoot
                val badge = rule.onNodeWithText(c.label)
                    .fetchSemanticsNode().boundsInRoot
                val root = rule.onRoot().fetchSemanticsNode().boundsInRoot

                val tag = "hdr-%.1fx-%s".format(s, c.slug)
                capture(tag)

                val wrapped = badge.top >= clock.bottom - 1f
                val row = if (wrapped) "换行" else "同行"
                val headerBottom = maxOf(clock.bottom, badge.bottom)
                report.append(
                    "| %.1f× | %s | %s | %s | %s | %.1f |\n".format(
                        s, c.label, clock.short(), badge.short(), row, headerBottom,
                    )
                )
                println("matrix $tag clock=$clock badge=$badge row=$row")

                check(clock.left >= root.left - 0.5f && clock.right <= root.right + 0.5f) {
                    "$tag 秒表越界：$clock（根 $root）"
                }
                check(badge.left >= root.left - 0.5f && badge.right <= root.right + 0.5f) {
                    "$tag 角标越界：$badge（根 $root）"
                }
                check(clock.top >= root.top - 0.5f) { "$tag 秒表顶出屏：$clock" }
                check(headerBottom <= root.bottom) { "$tag 页头底出屏：$headerBottom" }

                if (wrapped) {
                    check(badge.top >= clock.bottom - 1f) {
                        "$tag 判为换行但角标压在秒表上：clock=$clock badge=$badge"
                    }
                } else {
                    check(clock.right <= badge.left + 1f) {
                        "$tag 同行但秒表压到角标：clock=$clock badge=$badge"
                    }
                }

                // 换行档的边界（本轮矩阵实测，修正了 W10 文档里「3.0× 仍单行」的说法）：
                // ≤2.0× 任何时段都必须单行；3.0× 只允许 4 字标签（集合竞价 / 午间休市）
                // 换行；4.0× 起一律允许换行，但仍然不许相交、不许出屏。
                val fourCharLabel = c.label.length >= 4
                val wrapAllowed = s >= 4.0f || (s >= 3.0f && fourCharLabel)
                check(wrapAllowed || !wrapped) {
                    "$tag 在 %.1f× 就换行了，三档降级失效".format(s)
                }
            }
        }
        println(report)
    }

    private fun clockText(c: Case): String =
        "%02d:%02d:%02d".format(c.hour, c.minute, 0)

    private fun clockAt(c: Case): BeijingClock {
        val fixed: Instant = LocalDateTime(2026, 12, c.day, c.hour, c.minute, 0)
            .toInstant(BEIJING_ZONE)
        return object : BeijingClock {
            override fun now(): Instant = fixed
        }
    }

    private fun Rect.short(): String =
        "(%.0f,%.0f,%.0f,%.0f)".format(left, top, right, bottom)

    /** 画到 Bitmap 并存 `build/glass-baselines/matrix/<name>.png`（同 GlassSurfaceRenderTest 的理由）。 */
    private fun capture(name: String): Bitmap {
        val view: View = rule.activity.window.decorView
        val w = view.width.takeIf { it > 0 } ?: 1170
        val h = view.height.takeIf { it > 0 } ?: 2532
        if (view.width == 0 || view.height == 0) {
            view.measure(
                View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY),
            )
            view.layout(0, 0, w, h)
        }
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        val dir = File("build/glass-baselines/matrix").apply { mkdirs() }
        val file = File(dir, "$name.png")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("matrix-baseline: ${file.absolutePath} (${w}x$h)")
        return bitmap
    }
}

