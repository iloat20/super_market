package app.supermarket.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.supermarket.glass.GlassPalette
import app.supermarket.model.StockConfig
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * W12 静态矩阵（第四批）：**订阅管理弹层 × 状态 × 字号**。
 *
 * `WatchlistSheet` 本身要 Hilt VM + `ModalBottomSheet`（Dialog 窗口，抓不到），
 * 但 W8 就已经把玻璃卡拆成了 `WatchlistSheetCard(ui, callbacks…)`——纯状态、
 * 无 VM、无 Dialog。测试直接喂 `WatchlistUiState`，测的就是真机上那张卡。
 *
 * 覆盖四个状态：空草稿 / 满配额（30/30）/ 有搜索结果 / 搜索失败。
 * 断言：卡片不越界、卡高被 82% 屏高夹住、墨色文字不出卡、「完成」钉在卡内右侧。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xhdpi")
class WatchlistSheetMatrixTest {

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private fun stock(i: Int) = StockConfig(code = "%06d".format(i), name = "测试股票$i", region = "SH")

    private data class Case(val slug: String, val ui: WatchlistUiState)

    private val cases = listOf(
        Case("empty", WatchlistUiState(draft = emptyList())),
        Case("full", WatchlistUiState(draft = (1..30).map(::stock))),
        Case(
            "results",
            WatchlistUiState(
                draft = listOf(StockConfig("600519", "贵州茅台", "SH")),
                query = "银行",
                results = (1..8).map { StockConfig("60%04d".format(it), "银行股$it", "SH") },
            ),
        ),
        Case(
            "search-error",
            WatchlistUiState(
                draft = listOf(StockConfig("600519", "贵州茅台", "SH")),
                query = "招商",
                searchError = "搜索超时",
            ),
        ),
    )

    private val scales = listOf(1.0f, 2.0f, 3.0f)

    @Test
    fun watchlistCardMatrix() {
        var scale by mutableStateOf(scales.first())
        var case by mutableStateOf(cases.first())
        var cardRect = Rect.Zero
        val baseDensity = rule.density.density
        val screenH = 844f * baseDensity

        rule.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(baseDensity, fontScale = scale)
            ) {
                SupermarketTheme {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .background(Color_scrim()),
                        contentAlignment = Alignment.BottomCenter,
                    ) {
                        WatchlistSheetCard(
                            ui = case.ui,
                            onQueryChange = {},
                            onAdd = {},
                            onAddByCode = {},
                            onRemove = {},
                            onCommit = {},
                            modifier = Modifier.onGloballyPositioned { cardRect = it.boundsInRoot() },
                        )
                    }
                }
            }
        }

        val report = StringBuilder("\n| 字号 | 状态 | 卡片 (l,t,r,b) | 卡高 | 墨色包围盒 |\n")
        report.append("| --- | --- | --- | --- | --- |\n")

        for (s in scales) {
            for (c in cases) {
                scale = s
                case = c
                rule.waitForIdle()

                val tag = "watchlist-%.1fx-%s".format(s, c.slug)
                val bmp = capture(tag)
                val ink = inkBounds(bmp)
                val root = rule.onRoot().fetchSemanticsNode().boundsInRoot

                fun Rect.short() = if (this.isEmpty) "无" else "(%.0f,%.0f,%.0f,%.0f)".format(
                    left, top, right, bottom,
                )

                println("$tag card=$cardRect ink=${ink.short()}")
                report.append(
                    "| %.1f× | %s | %s | %.0f | %s |\n".format(
                        s, c.slug, cardRect.short(), cardRect.height, ink.short(),
                    )
                )

                // 传进来的 modifier 在 padding 之外，量到的是「含 10dp 外距的外框」；
                // 真正的玻璃卡（GlassSurface）是内框：左/右/下各内缩 10dp。
                val inner = Rect(
                    cardRect.left + 20f,
                    cardRect.top,
                    cardRect.right - 20f,
                    cardRect.bottom - 20f,
                )
                check(cardRect.width >= root.width - 1f) { "$tag 外框没吃满宽：$cardRect" }
                check(inner.width >= 300f) { "$tag 内框宽度异常：$inner" }
                // 高度被 0.82 屏高夹住（多留 1dp 容差给取整）
                check(inner.height <= screenH * 0.82f + 2f * baseDensity) {
                    "$tag 卡高 ${inner.height} 超过 82% 屏高 ${screenH * 0.82f}"
                }
                check(cardRect.bottom <= root.bottom + 0.5f) { "$tag 卡片底出屏：$cardRect" }

                check(!ink.isEmpty) { "$tag 卡片里没有任何墨色文字" }
                check(ink.left >= inner.left - 3f && ink.right <= inner.right + 3f) {
                    "$tag 文字横向越出卡片：ink=$ink inner=$inner"
                }
                check(ink.top >= inner.top - 3f) { "$tag 文字越过卡顶：ink=$ink" }

                val done = rule.onNodeWithText("完成").fetchSemanticsNode().boundsInRoot
                check(done.right <= inner.right + 0.5f) { "$tag 「完成」越出卡右：$done" }
                check(done.left >= inner.left) { "$tag 「完成」越出卡左：$done" }
                check(done.top >= inner.top) { "$tag 「完成」越出卡顶：$done" }
            }
        }
        println(report)
    }

    /** 弹层背后的遮罩色，仅用于让截图里卡片边界看得出来。 */
    private fun Color_scrim() = androidx.compose.ui.graphics.Color(0x240B1220)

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


