package app.supermarket.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.supermarket.glass.GlassPalette
import app.supermarket.model.Quote
import app.supermarket.model.StockConfig
import app.supermarket.model.TradingStatus
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * W12 静态矩阵（第二批）：**列表卡 × 字号 × 数据极值**。
 *
 * ## 为什么用像素而不是语义节点
 *
 * `QuoteTile` 整卡 `clearAndSetSemantics`（读屏只念一句），子节点文字在语义树里
 * 根本不存在——`onNodeWithText` 找不到名称和价格。所以这里只能量**画出来的像素**：
 * 取「墨色文字」和「涨跌彩色」两块包围盒，再对照卡片自己的布局矩形。
 *
 * ## 钉什么
 *
 * 1. 墨色（名称/代码）与彩色（价格/涨跌）都必须落在卡片内边距之内——越界就是
 *    文字被卡边裁掉；
 * 2. 卡片矩形必须在根布局内；
 * 3. 同一份数据，字号越大卡片越高（不单调说明有元素被压扁或换行逻辑抖动）。
 *
 * 不断言「价格没被省略号」：那是 `ShrinkToFitText` 的行为，已有 W9 基线
 * （`w9-03-shrink-2x`）与缩放实现本身兜着；矩阵这边只负责「各种数据 × 各种字号
 * 都不会画出卡片」，两件事不重复。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xhdpi")
class TileMatrixTest {

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private data class DataCase(
        val slug: String,
        val stock: StockConfig,
        val quote: Quote,
    )

    private val cases = listOf(
        DataCase(
            slug = "normal",
            stock = StockConfig(code = "600519", name = "贵州茅台", region = "SH"),
            quote = Quote(
                code = "600519", price = 1688.88, region = "SH",
                change = 12.34, changePercent = 0.74, previousClose = 1676.54,
            ),
        ),
        DataCase(
            slug = "longname",
            stock = StockConfig(code = "600028", name = "中国石油化工股份有限公司", region = "SH"),
            quote = Quote(
                code = "600028", price = 6.02, region = "SH",
                change = 0.01, changePercent = 0.17, previousClose = 6.01,
            ),
        ),
        DataCase(
            slug = "price9",
            stock = StockConfig(code = "BRK.A", name = "伯克希尔-哈撒韦A", region = "US"),
            quote = Quote(
                code = "BRK.A", price = 712345.67, region = "US",
                change = -1234.56, changePercent = -0.17, previousClose = 713580.23,
            ),
        ),
        DataCase(
            slug = "nodata",
            stock = StockConfig(code = "00700", name = "腾讯控股", region = "HK"),
            quote = Quote(code = "00700", price = 0.0, region = "HK"),
        ),
        DataCase(
            slug = "halted",
            stock = StockConfig(code = "000001", name = "平安银行", region = "SZ"),
            quote = Quote(
                code = "000001", price = 11.23, region = "SZ",
                change = 0.0, changePercent = 0.0, previousClose = 11.23,
                tradingStatus = TradingStatus.SUSPENDED,
            ),
        ),
    )

    private val scales = listOf(1.0f, 1.5f, 2.0f, 3.0f, 4.0f)

    @Test
    fun tileMatrixKeepsContentInsideCard() {
        var scale by mutableStateOf(scales.first())
        var case by mutableStateOf(cases.first())
        var cardRect = Rect.Zero
        val baseDensity = rule.density.density
        val padX = (18 * baseDensity)
        val padY = (15 * baseDensity)

        rule.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(baseDensity, fontScale = scale)
            ) {
                SupermarketTheme {
                    Column(
                        Modifier
                            .background(GlassPalette.background)
                            .padding(12.dp)
                    ) {
                        QuoteTile(
                            stock = case.stock,
                            quote = case.quote,
                            modifier = Modifier.onGloballyPositioned { cardRect = it.boundsInRoot() },
                        )
                    }
                }
            }
        }

        val heights = mutableMapOf<String, Int>()
        val report = StringBuilder("\n| 字号 | 数据 | 卡片高 | 墨色包围盒 | 彩色包围盒 |\n")
        report.append("| --- | --- | --- | --- | --- |\n")

        for (s in scales) {
            for (c in cases) {
                scale = s
                case = c
                rule.waitForIdle()

                val tag = "tile-%.1fx-%s".format(s, c.slug)
                val bmp = capture(tag)
                val ink = inkBounds(bmp)
                val accent = accentBounds(bmp)
                heights["${c.slug}@%.1f".format(s)] = cardRect.height.toInt()

                fun Rect.short() = if (this.isEmpty) "无" else "(%.0f,%.0f,%.0f,%.0f)".format(
                    left, top, right, bottom,
                )

                println("$tag card=$cardRect ink=${ink.short()} accent=${accent.short()}")
                report.append(
                    "| %.1f× | %s | %.0f | %s | %s |\n".format(
                        s, c.slug, cardRect.height, ink.short(), accent.short(),
                    )
                )

                val root = rule.onRoot().fetchSemanticsNode().boundsInRoot
                check(cardRect.left >= -0.5f && cardRect.right <= root.right + 0.5f) {
                    "$tag 卡片越界：$cardRect"
                }

                val content = Rect(
                    cardRect.left + padX, cardRect.top + padY,
                    cardRect.right - padX, cardRect.bottom - padY,
                )

                check(!ink.isEmpty) { "$tag 没画到任何文字像素" }
                check(ink.left >= content.left - 3f && ink.right <= content.right + 3f) {
                    "$tag 文字越出卡片内边距：ink=$ink 可用 $content"
                }
                check(ink.top >= content.top - 4f && ink.bottom <= content.bottom + 4f) {
                    "$tag 文字纵向越出卡片：ink=$ink 可用 $content"
                }

                // 无行情时价格是灰色「--」，不产生彩色像素；有行情时必须有颜色。
                if (c.slug != "nodata") {
                    check(!accent.isEmpty) { "$tag 价格/涨跌那一行没有任何彩色像素" }
                    check(accent.left >= content.left - 3f && accent.right <= content.right + 3f) {
                        "$tag 价格越出卡片内边距：accent=$accent 可用 $content"
                    }
                    check(accent.bottom <= content.bottom + 4f) {
                        "$tag 价格行超出卡片底部：accent=$accent 可用 $content"
                    }
                }
            }
        }

        // 同一份数据，字号变大卡片只能变高（可以相等：1.0×→1.5× 行高可能同档）。
        for (c in cases) {
            val hs = scales.map { heights["${c.slug}@%.1f".format(it)] ?: 0 }
            for (i in 1 until hs.size) {
                check(hs[i] >= hs[i - 1]) {
                    "${c.slug} 卡片高度随字号变小：$hs"
                }
            }
        }
        println(report)
    }

    /** 墨色文字（亮度 < 110）：名称、代码、市场角标。 */
    private fun inkBounds(bitmap: Bitmap): Rect {
        var l = Int.MAX_VALUE
        var t = Int.MAX_VALUE
        var r = -1
        var b = -1
        val row = IntArray(bitmap.width)
        for (y in 0 until bitmap.height) {
            bitmap.getPixels(row, 0, bitmap.width, 0, y, bitmap.width, 1)
            for (x in row.indices) {
                val p = row[x]
                val rr = (p shr 16) and 0xFF
                val gg = (p shr 8) and 0xFF
                val bb = p and 0xFF
                val lum = 0.2126 * rr + 0.7152 * gg + 0.0722 * bb
                if (lum < 110) {
                    if (x < l) l = x
                    if (x > r) r = x
                    if (y < t) t = y
                    if (y > b) b = y
                }
            }
        }
        return if (r < 0) Rect.Zero else Rect(l.toFloat(), t.toFloat(), r.toFloat(), b.toFloat())
    }

    /** 涨跌色（红/绿）：通道极差 > 60，排除灰与墨色。 */
    private fun accentBounds(bitmap: Bitmap): Rect {
        var l = Int.MAX_VALUE
        var t = Int.MAX_VALUE
        var r = -1
        var b = -1
        val row = IntArray(bitmap.width)
        for (y in 0 until bitmap.height) {
            bitmap.getPixels(row, 0, bitmap.width, 0, y, bitmap.width, 1)
            for (x in row.indices) {
                val p = row[x]
                val rr = (p shr 16) and 0xFF
                val gg = (p shr 8) and 0xFF
                val bb = p and 0xFF
                val max = maxOf(rr, gg, bb)
                val min = minOf(rr, gg, bb)
                if (max - min > 60 && max > 80) {
                    if (x < l) l = x
                    if (x > r) r = x
                    if (y < t) t = y
                    if (y > b) b = y
                }
            }
        }
        return if (r < 0) Rect.Zero else Rect(l.toFloat(), t.toFloat(), r.toFloat(), b.toFloat())
    }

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

