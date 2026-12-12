package app.supermarket.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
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
import app.supermarket.net.HttpGet
import app.supermarket.store.KlineLoader
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * W12 静态矩阵（第三批）：**详情弹层内容 × 字号**。
 *
 * ## 为什么现在才能测
 *
 * 原来 `QuoteDetailSheet` 把内容直接写在 `ModalBottomSheet` 里——Robolectric 下
 * 弹层跑在独立 Dialog 窗口，`decorView` 抓不到那层，图是空的。这轮把内容抽成
 * [DetailSheetContent]（无 Dialog、无 VM），测试直接渲染「弹层里那张 30 圆角卡」。
 *
 * ## 夹具
 *
 * `KlineLoader(chain = emptyList())` —— 走势源为空时 `_fetchFull` 返回
 * `Failed`，详情页落 `CHART_ERROR` 占位。不碰网络、不依赖时序，图里那块
 * 182dp 占位就是「拉不到走势」的真实形态。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xhdpi")
class DetailSheetMatrixTest {

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    /** 空源 + 必炸的 http：任何真实请求都会立刻暴露成测试失败。 */
    private val offlineLoader = KlineLoader(
        chain = emptyList(),
        http = HttpGet { _, _ -> error("detail matrix 不该发网络请求") },
        nowMillis = { 0L },
    )

    private data class Case(val slug: String, val stock: StockConfig, val quote: Quote)

    private val cases = listOf(
        Case(
            slug = "a-share",
            stock = StockConfig(code = "600519", name = "贵州茅台", region = "SH"),
            quote = Quote(
                code = "600519", price = 1688.88, region = "SH",
                change = 12.34, changePercent = 0.74, previousClose = 1676.54,
                open = 1670.0, high = 1695.0, low = 1666.0,
                volume = 32_150_000.0, turnover = 5.4e9,
            ),
        ),
        Case(
            slug = "us-price9",
            stock = StockConfig(code = "BRK.A", name = "伯克希尔-哈撒韦A", region = "US"),
            quote = Quote(
                code = "BRK.A", price = 712345.67, region = "US",
                change = -1234.56, changePercent = -0.17, previousClose = 713580.23,
                open = 713000.0, high = 715000.0, low = 710000.0,
                volume = 1200.0, turnover = 8.5e8,
            ),
        ),
    )

    private val scales = listOf(1.0f, 2.0f, 3.0f)

    @Test
    fun detailSheetContentMatrix() {
        var scale by mutableStateOf(scales.first())
        var case by mutableStateOf(cases.first())
        var cardRect = Rect.Zero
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
                            .padding(12.dp)
                    ) {
                        Box(Modifier.height(640.dp)) {
                            DetailSheetContent(
                                stock = case.stock,
                                quote = case.quote,
                                loader = offlineLoader,
                                modifier = Modifier.onGloballyPositioned { cardRect = it.boundsInRoot() },
                            )
                        }
                    }
                }
            }
        }

        val report = StringBuilder("\n| 字号 | 数据 | 卡片 (l,t,r,b) | 墨色包围盒 | 彩色包围盒 |\n")
        report.append("| --- | --- | --- | --- | --- |\n")

        for (s in scales) {
            for (c in cases) {
                scale = s
                case = c
                rule.waitForIdle()

                val tag = "detail-%.1fx-%s".format(s, c.slug)
                val bmp = capture(tag)
                val ink = inkBounds(bmp)
                val accent = accentBounds(bmp)

                fun Rect.short() = if (this.isEmpty) "无" else "(%.0f,%.0f,%.0f,%.0f)".format(
                    left, top, right, bottom,
                )

                println("$tag card=$cardRect ink=${ink.short()} accent=${accent.short()}")
                report.append(
                    "| %.1f× | %s | %s | %s | %s |\n".format(
                        s, c.slug, cardRect.short(), ink.short(), accent.short(),
                    )
                )

                val root = rule.onRoot().fetchSemanticsNode().boundsInRoot
                check(cardRect.left >= root.left + 20f) { "$tag 卡片左越界：$cardRect" }
                check(cardRect.right <= root.right - 20f + 0.5f) { "$tag 卡片右越界：$cardRect" }
                check(cardRect.width <= root.width) { "$tag 卡片比屏还宽：$cardRect" }

                check(!ink.isEmpty) { "$tag 卡片里没有任何墨色文字" }
                check(ink.left >= cardRect.left - 3f && ink.right <= cardRect.right + 3f) {
                    "$tag 文字横向越出卡片：ink=$ink card=$cardRect"
                }
                check(ink.top >= cardRect.top - 3f) { "$tag 文字顶出卡片：ink=$ink" }

                check(!accent.isEmpty) { "$tag 价格没有画出来" }
                check(accent.left >= cardRect.left - 3f && accent.right <= cardRect.right + 3f) {
                    "$tag 价格横向越出卡片：accent=$accent card=$cardRect"
                }
                check(accent.bottom <= cardRect.bottom + 3f) {
                    "$tag 价格掉到卡片外：accent=$accent card=$cardRect"
                }
            }
        }

        // 同一份数据，字号变大 → 价格基线只会往下走（纵向重排，而不是叠在标题上）。
        for (c in cases) {
            val tops = scales.map { s ->
                scale = s
                case = c
                rule.waitForIdle()
                accentBounds(capture("detail-%.1fx-%s".format(s, c.slug))).top
            }
            for (i in 1 until tops.size) {
                check(tops[i] > tops[i - 1]) { "${c.slug} 价格基线没随字号下移：$tops" }
            }
        }
        println(report)
    }

    /** 墨色文字：亮度 < 110。 */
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

    /** 涨跌色：通道极差 > 60（红/绿），排除灰与墨色。 */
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

