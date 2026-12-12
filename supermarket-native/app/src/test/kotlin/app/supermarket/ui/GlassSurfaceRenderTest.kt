package app.supermarket.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.supermarket.common.BEIJING_ZONE
import app.supermarket.common.BeijingClock
import app.supermarket.glass.AuroraBackground
import app.supermarket.glass.GlassMembrane
import app.supermarket.glass.GlassPalette
import app.supermarket.glass.GlassRadius
import app.supermarket.glass.GlassSurface
import app.supermarket.glass.LocalGlassBackdrop
import app.supermarket.glass.glassBackdropLayer
import app.supermarket.glass.rememberGlassBackdrop
import app.supermarket.model.Quote
import app.supermarket.model.StockConfig
import app.supermarket.model.TradingStatus
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.time.Instant
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.toInstant

/**
 * W7 玻璃面基线（JVM 渲染，不需要真机）。
 *
 * 为什么有它：W7 的验收是「边缘光学肉眼可辨」——没有真机时，至少要在 JVM 上
 * 把 5 个玻璃面渲染成 PNG，用像素证明「暗发丝边 / 亮芯 / 色散 / 内侧反光」
 * 确实画出来了，且跳价文字层不会把描边冲掉。
 *
 * 产物：`app/build/glass-baselines/` 下的 PNG（390×844 @xhdpi，与 Flutter 版基线同尺寸）。
 * ⚠️ Robolectric 只用于**回归**与粗看，最终 parity 仍以真机截图（OPPO PLJ110）为准。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xhdpi")
class GlassSurfaceRenderTest {

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val moutai = StockConfig(code = "600519", name = "贵州茅台", region = "SH")
    private val aapl = StockConfig(code = "AAPL", name = "苹果", region = "US")
    private val tencent = StockConfig(code = "00700", name = "腾讯控股", region = "HK")

    private val up = Quote(
        code = "600519", price = 1688.00, region = "SH",
        change = 12.30, changePercent = 0.73, previousClose = 1675.70,
        open = 1676.00, high = 1692.00, low = 1670.10,
    )
    private val down = Quote(
        code = "AAPL", price = 232.45, region = "US",
        change = -3.18, changePercent = -1.35, previousClose = 235.63,
    )
    private val flat = Quote(
        code = "00700", price = 398.20, region = "HK",
        tradingStatus = TradingStatus.SUSPENDED,
    )

    @Test
    fun renderListAndDetailGlass() {
        rule.setContent {
            SupermarketTheme {
                // W21 起 App 走「豆腐白平底 + backdrop 折射」，基线必须同一条路径：
                // JVM 编不了 lens 的 SkSL（会被跳过），但薄膜、裁剪、0.45 边光都真实参与。
                val bd = rememberGlassBackdrop()
                CompositionLocalProvider(LocalGlassBackdrop provides bd) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        Box(
                            Modifier
                                .fillMaxSize()
                                .background(GlassPalette.background)
                                .glassBackdropLayer(bd)
                        )
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            // ① 列表卡：涨
                            QuoteTile(stock = moutai, quote = up)
                            // ② 列表卡：跌
                            QuoteTile(stock = aapl, quote = down)
                            // ③ 列表卡：停牌（异常角标走同一圈光学）
                            QuoteTile(stock = tencent, quote = flat)
                            // ④ 详情弹层玻璃：30 圆角 + 93% 膜
                            DetailSheetPreview(moutai, up)
                        }
                    }
                }
            }
        }
        rule.waitForIdle()
        capture("w7-01-list-detail", minBright = 40)
    }

    @Test
    fun renderDetailGlass() {
        rule.setContent {
            SupermarketTheme {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(GlassPalette.background)
                        .padding(12.dp)
                ) {
                    DetailSheetPreview(moutai, up)
                }
            }
        }
        rule.waitForIdle()
        capture("w7-02-detail")
    }

    @Test
    fun renderWatchlistGlass() {
        val state = WatchlistUiState(
            draft = listOf(moutai, aapl, tencent),
            query = "600",
            results = listOf(
                StockConfig(code = "600000", name = "浦发银行", region = "SH"),
                StockConfig(code = "600036", name = "招商银行", region = "SH"),
            ),
        )
        rule.setContent {
            SupermarketTheme {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(GlassPalette.background)
                        .padding(10.dp)
                ) {
                    WatchlistSheetCard(
                        ui = state,
                        onQueryChange = {},
                        onAdd = {},
                        onAddByCode = {},
                        onRemove = {},
                        onCommit = {},
                    )
                }
            }
        }
        rule.waitForIdle()
        capture("w7-04-watchlist")
    }

    @Test
    fun renderGlassProbe() {
        rule.setContent {
            SupermarketTheme {
                Box(modifier = Modifier.fillMaxSize()) {
                    // W14：铺极光底 —— 透明玻璃卡必须站在有光雾的背景上，
                    // 否则基线图会显示成「透明白卡叠白底」，测不出真实观感。
                    AuroraBackground()
                    GlassProbeScreen(Modifier.padding(16.dp))
                }
            }
        }
        rule.waitForIdle()
        // 探针卡是实色面板（本身就不是纯白），亮芯阈值单独给低一档
        capture("w7-03-probe", minBright = 6)
    }

    // ==================== W9 加固：2.0 倍字号 ====================

    /**
     * 列表卡在系统字号 2.0×（无障碍上限档）下的样子。
     *
     * 断的是**不换行**：涨跌胶囊不做缩放，价格必须自己收（缩字号→省略号），
     * 卡片高度只许按一行名 + 一行价长高。高度一旦翻倍，说明价格折成了两行、
     * 或者角标被挤出卡外。
     */
    @Test
    fun renderListAt2xFontScale() {
        var tileHeightPx = 0
        val density = rule.density.density
        rule.setContent {
            SupermarketTheme {
                CompositionLocalProvider(
                    LocalDensity provides Density(density, fontScale = 2f),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(GlassPalette.background),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Box(Modifier.onSizeChanged { tileHeightPx = it.height }) {
                                QuoteTile(stock = moutai, quote = up)
                            }
                            QuoteTile(stock = aapl, quote = down)
                            QuoteTile(stock = tencent, quote = flat)
                        }
                    }
                }
            }
        }
        rule.waitForIdle()
        capture("w9-01-list-2x")

        val heightDp = tileHeightPx / density
        println("2x-tile-height: ${heightDp}dp (1.0x ≈ 97dp)")
        // 一行名(36sp≈43dp) + 一行价(68sp≈82dp) + 间距 + 内边距 ≈ 160dp。
        // 越过 210dp 只可能是价格/名称折行或角标换行。
        check(heightDp <= 210f) { "2.0× 字号下列表卡高 ${heightDp}dp，疑似折行" }
    }

    /**
     * 订阅管理弹层在 2.0× 下的样子。
     *
     * 断的是**「完成」按钮不许被标题挤出屏幕**（加 weight 前，标题按自身宽度
     * 排布会把按钮顶到卡片外）。
     */
    @Test
    fun renderWatchlistAt2xFontScale() {
        val state = WatchlistUiState(
            draft = listOf(moutai, aapl, tencent),
            query = "600",
            results = listOf(
                StockConfig(code = "600000", name = "浦发银行", region = "SH"),
                StockConfig(code = "600036", name = "招商银行", region = "SH"),
            ),
        )
        val density = rule.density.density
        rule.setContent {
            SupermarketTheme {
                CompositionLocalProvider(
                    LocalDensity provides Density(density, fontScale = 2f),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(GlassPalette.background)
                            .padding(10.dp),
                    ) {
                        WatchlistSheetCard(
                            ui = state,
                            onQueryChange = {},
                            onAdd = {},
                            onAddByCode = {},
                            onRemove = {},
                            onCommit = {},
                        )
                    }
                }
            }
        }
        rule.waitForIdle()
        capture("w9-02-watchlist-2x")

        val done = rule.onNodeWithText("完成").fetchSemanticsNode().boundsInRoot
        // boundsInRoot 是像素坐标，不是 dp
        val root = rule.onRoot().fetchSemanticsNode().boundsInRoot
        println("2x-完成-bounds: $done (root=$root)")
        check(done.left >= root.left && done.right <= root.right) {
            "2.0× 下「完成」按钮跑到屏幕外：$done，root=$root"
        }
        check(done.width > 0f) { "2.0× 下「完成」按钮被压成零宽" }
    }

    /**
     * 价格「缩放不截断」的硬证据。
     *
     * 34sp 的 `1688.00` 在 2.0× 字号下自然宽远大于 120dp 槽位。要求：
     * 全部数字还在（语义文本未被省略），且**视觉占位**不超过槽位
     * （bounds 是缩放后的图层边界）。
     */
    @Test
    fun shrinkToFitKeepsAllDigitsAt2x() {
        val density = rule.density.density
        rule.setContent {
            SupermarketTheme {
                CompositionLocalProvider(LocalDensity provides Density(density, fontScale = 2f)) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(GlassPalette.background)
                            .padding(16.dp),
                    ) {
                        ShrinkToFitText(
                            text = "1688.00",
                            color = GlassPalette.up,
                            style = TextStyle(fontSize = 34.sp, fontWeight = FontWeight.SemiBold),
                            modifier = Modifier.width(120.dp),
                        )
                    }
                }
            }
        }
        rule.waitForIdle()
        val bmp = capture("w9-03-shrink-2x", minBright = 0)

        val node = rule.onNodeWithText("1688.00").fetchSemanticsNode().boundsInRoot
        println("2x-shrink-bounds: $node")
        check(node.width > 0f) { "价格被压成零宽" }
        check(node.right <= (16f + 120f) * density + 1f) { "价格溢出 120dp 槽位：$node" }

        // 语义 bounds 是布局槽位，不反映 scaleX；真正证「字被画进槽里」要看像素
        val box = redBounds(bmp)
        val glyphWidth = box[2] - box[0]
        println("2x-shrink-glyph: ${box.toList()} width=$glyphWidth px")
        check(glyphWidth > 0) { "没找到红色字形像素" }
        check(box[2] <= (16f + 120f) * density + 2f) { "字形画到了槽位外：${box.toList()}" }
    }

    /**
     * 页头（太极 + 秒表 + 时段角标，W10）：无玻璃材质，所以不查亮芯。
     *
     * 2.0× 那条断的是「秒表不许把角标挤爆」：秒表等比缩小、角标必须完整可见。
     */
    @Test
    fun renderHeaderAt1xAnd2x() {
        val clock = headerClock()
        rule.setContent {
            SupermarketTheme {
                Box(Modifier.fillMaxSize().background(GlassPalette.background)) {
                    QuoteListHeader(
                        stocks = listOf(moutai, tencent),
                        ticks = 4,
                        clock = clock,
                        refresh = false,
                    )
                }
            }
        }
        rule.waitForIdle()
        capture("w10-01-header", minBright = 0)
    }

    @Test
    fun renderHeaderAt2xFontScale() {
        val clock = headerClock()
        val density = rule.density.density
        rule.setContent {
            SupermarketTheme {
                CompositionLocalProvider(LocalDensity provides Density(density, fontScale = 2f)) {
                    Box(Modifier.fillMaxSize().background(GlassPalette.background)) {
                        QuoteListHeader(
                            stocks = listOf(moutai, tencent),
                            ticks = 4,
                            clock = clock,
                            refresh = false,
                        )
                    }
                }
            }
        }
        rule.waitForIdle()
        capture("w10-02-header-2x", minBright = 0)

        // 秒表完整在位（缩过但没被截断），角标也在 root 内
        val clockNode = rule.onNodeWithText("10:04:54").fetchSemanticsNode().boundsInRoot
        val badgeNode = rule.onNodeWithText("交易中").fetchSemanticsNode().boundsInRoot
        val root = rule.onRoot().fetchSemanticsNode().boundsInRoot
        println("2x-header-clock: $clockNode, badge: $badgeNode")
        check(clockNode.width > 0f) { "秒表被压成零宽" }
        check(badgeNode.right <= root.right) { "2.0× 下时段角标被挤出屏幕：$badgeNode" }
        // 时间字形必须落在角标左侧（不许叠字），2.0× 仍应是**同一行**
        check(clockNode.right <= badgeNode.left + 1f) { "秒表与角标重叠：$clockNode / $badgeNode" }
        check(badgeNode.top < clockNode.bottom) { "2.0× 不该换行：$clockNode / $badgeNode" }
    }

    /**
     * 3.0× 字号：秒表**字号封顶**（19sp×1.5=28.5sp），所以仍然单行、不用换行。
     *
     * 断的是「封顶生效 + 角标不出屏 + 不叠字」——没有封顶时，57sp 的秒表会把
     * 角标顶到屏幕外。
     */
    @Test
    fun renderHeaderAt3xFontScaleKeepsClockCapped() {
        val clock = headerClock()
        val density = rule.density.density
        rule.setContent {
            SupermarketTheme {
                CompositionLocalProvider(LocalDensity provides Density(density, fontScale = 3f)) {
                    Box(Modifier.fillMaxSize().background(GlassPalette.background)) {
                        QuoteListHeader(
                            stocks = listOf(moutai, tencent),
                            ticks = 4,
                            clock = clock,
                            refresh = false,
                        )
                    }
                }
            }
        }
        rule.waitForIdle()
        capture("w10-03-header-3x", minBright = 0)

        val clockNode = rule.onNodeWithText("10:04:54").fetchSemanticsNode().boundsInRoot
        val badgeNode = rule.onNodeWithText("交易中").fetchSemanticsNode().boundsInRoot
        val root = rule.onRoot().fetchSemanticsNode().boundsInRoot
        println("3x-header-clock: $clockNode, badge: $badgeNode")
        check(badgeNode.right <= root.right) { "3.0× 角标出屏：$badgeNode" }
        check(clockNode.right <= badgeNode.left + 1f) { "3.0× 秒表与角标重叠：$clockNode / $badgeNode" }
    }

    /**
     * 兜底档：4.0× 字号 + 4 字标签「集合竞价」→ 秒表缩到下限也放不下，角标换行。
     */
    @Test
    fun renderHeaderAt4xWithCallAuctionWrapsBadge() {
        val clock = headerClock(9, 20, 0)
        val density = rule.density.density
        rule.setContent {
            SupermarketTheme {
                CompositionLocalProvider(LocalDensity provides Density(density, fontScale = 4f)) {
                    Box(Modifier.fillMaxSize().background(GlassPalette.background)) {
                        QuoteListHeader(
                            stocks = listOf(moutai),
                            ticks = 4,
                            clock = clock,
                            refresh = false,
                        )
                    }
                }
            }
        }
        rule.waitForIdle()
        capture("w10-04-header-4x-wrap", minBright = 0)

        val clockNode = rule.onNodeWithText("09:20:00").fetchSemanticsNode().boundsInRoot
        val badgeNode = rule.onNodeWithText("集合竞价").fetchSemanticsNode().boundsInRoot
        val root = rule.onRoot().fetchSemanticsNode().boundsInRoot
        println("4x-header-clock: $clockNode, badge: $badgeNode")
        check(badgeNode.right <= root.right) { "4.0× 角标出屏：$badgeNode" }
        check(clockNode.right <= root.right) { "4.0× 秒表出血：$clockNode" }
        check(badgeNode.top >= clockNode.bottom - 1f) { "4.0× 应换行：$clockNode / $badgeNode" }
    }

    /** 页头测试用钉死时钟，默认 2026-12-11 10:04:54 北京（沪深+港股都在交易）。 */
    private fun headerClock(hour: Int = 10, minute: Int = 4, second: Int = 54): BeijingClock {
        val fixed = LocalDateTime(2026, 12, 11, hour, minute, second).toInstant(BEIJING_ZONE)
        return object : BeijingClock {
            override fun now(): Instant = fixed
        }
    }

    /**
     * 出错提示条（W11）：红玻璃条 + 14dp 叹号环 + 「重试」。
     *
     * 不能用亮芯断言：底膜是红膜（`#E6FFE1E1`），白边叠上去 g/b 到不了 250。
     * 这里改成量**边缘光学是否比条内亮**——那才是「玻璃边存在」的证据。
     */
    @Test
    fun renderErrorHint() {
        rule.setContent {
            SupermarketTheme {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(GlassPalette.background)
                        .padding(16.dp),
                ) {
                    ErrorHint(
                        message = "行情源暂时都不通：连接超时（已放慢到 30s 重试）",
                        onRetry = {},
                    )
                }
            }
        }
        rule.waitForIdle()
        val bmp = capture("w11-01-error-hint", minBright = 0)

        // 条内取一点（避开文字：x 靠右、y 落在条内），对比整幅最亮的边
        val interior = luminanceAt(bmp, x = bmp.width - 40, y = 80)
        val edgePeak = maxLuminance(bmp)
        println("error-hint luminance: edgePeak=$edgePeak interior=$interior")
        check(edgePeak > interior + 6.0) {
            "提示条边缘光学没显形：edgePeak=$edgePeak interior=$interior"
        }

        // 渐变底膜：同一条填充带（文字上方的 9dp 内边距，整行无文字）左端应比右端亮。
        // 注意方向是左上→右下，条宽 716px 远大于条高 133px，横向落差才是这条渐变的有效判据。
        // W20 起斜面光泽改成**垂直**渐变（左右镜像），不再给左端额外加白，实测落差从
        // ~14 级降到 ~4 级，所以阈值下调到 2.5 —— 这里只守「方向没反」。
        val leftBand = rowAverageLuminance(bmp, y = 40, x0 = 60, x1 = 200)
        val rightBand = rowAverageLuminance(bmp, y = 40, x0 = 600, x1 = 730)
        println("error-hint gradient: leftBand=$leftBand rightBand=$rightBand")
        check(leftBand > rightBand + 2.5) {
            "底膜不是渐变（或方向反了）：leftBand=$leftBand rightBand=$rightBand"
        }
    }

    /** 某一行 [x0, x1) 区间的平均亮度。 */
    private fun rowAverageLuminance(bitmap: Bitmap, y: Int, x0: Int, x1: Int): Double {
        var sum = 0.0
        var n = 0
        for (x in x0 until x1.coerceAtMost(bitmap.width)) {
            sum += luminanceAt(bitmap, x, y)
            n++
        }
        return if (n == 0) 0.0 else sum / n
    }

    /** 单点亮度（WCAG 线性化前的 sRGB 加权即可，只用于相对比较）。 */
    private fun luminanceAt(bitmap: Bitmap, x: Int, y: Int): Double {
        val argb = bitmap.getPixel(x.coerceIn(0, bitmap.width - 1), y.coerceIn(0, bitmap.height - 1))
        return 0.2126 * ((argb shr 16) and 0xFF) + 0.7152 * ((argb shr 8) and 0xFF) + 0.0722 * (argb and 0xFF)
    }

    private fun maxLuminance(bitmap: Bitmap): Double {
        var max = 0.0
        val row = IntArray(bitmap.width)
        for (y in 0 until bitmap.height) {
            bitmap.getPixels(row, 0, bitmap.width, 0, y, bitmap.width, 1)
            for (argb in row) {
                val l = 0.2126 * ((argb shr 16) and 0xFF) +
                    0.7152 * ((argb shr 8) and 0xFF) +
                    0.0722 * (argb and 0xFF)
                if (l > max) max = l
            }
        }
        return max
    }

    /** 详情弹层的玻璃面（不套 ModalBottomSheet：用户看到的材质就是这一块）。 */
    @Composable
    private fun DetailSheetPreview(stock: StockConfig, quote: Quote) {
        GlassSurface(
            radius = GlassRadius.Sheet,
            fill = GlassPalette.background.copy(alpha = GlassMembrane.SHEET),
            shadow = 12.dp,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
        ) {
            Column(
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 2.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        Modifier
                            .size(width = 36.dp, height = 4.dp)
                            .background(
                                GlassPalette.inkSoft.copy(alpha = 0.28f),
                                androidx.compose.foundation.shape.RoundedCornerShape(2.dp),
                            )
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(stock.name, color = GlassPalette.ink, fontSize = 18.sp, fontWeight = FontWeight.Medium)
                    MarketTag(stock.region)
                }
                Row(
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = formatPrice(quote.price),
                        color = quote.accentColor(),
                        fontSize = 34.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "${formatSigned(quote.change)}  " +
                            formatSigned(quote.changePercent, suffix = "%"),
                        color = quote.accentColor(),
                        fontSize = 15.sp,
                        fontWeight = FontWeight.W500,
                    )
                }
                // 图表位：只有一条昨收虚线 + 网格的感觉，不与 GlassRim 抢视线
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(120.dp)
                        .background(androidx.compose.ui.graphics.Color(0x0A0F172A))
                )
                Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                    PreviewMetric("今开", formatPrice(quote.open))
                    PreviewMetric("最高", formatPrice(quote.high))
                    PreviewMetric("最低", formatPrice(quote.low))
                }
            }
        }
    }

    @Composable
    private fun PreviewMetric(label: String, value: String) {
        Column {
            Text(label, color = GlassPalette.inkSoft, fontSize = 11.sp)
            Text(value, color = GlassPalette.ink, fontSize = 15.sp, fontWeight = FontWeight.W500)
        }
    }

    /**
     * 把 decorView 画到 Bitmap 存 PNG。
     *
     * 用 `View.draw(Canvas)` 而不是 `captureToImage()`：后者走 PixelCopy，Robolectric
     * 没有真实 Surface，只有 Native Graphics 的软件画布能出像素。
     */
    private fun capture(name: String, minBright: Int = 120): Bitmap {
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
        val bright = countBrightPixels(bitmap, threshold = BRIGHT_CORE_THRESHOLD)
        val dir = File("build/glass-baselines").apply { mkdirs() }
        val file = File(dir, "$name.png")
        file.outputStream().use {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        println("glass-baseline: ${file.absolutePath} (${w}x$h, bright=$bright)")
        // 基线自检（冒烟，不是逐像素比对）：数「比底色明显更亮」的像素，守一条底线 ——
        // 玻璃层确实画上去了、没被外层整圈裁掉。
        // W28 底从米黄 #FAF9F4 换成豆腐白 #F5F2EA（最暗通道 234），原来的绝对阈值 250
        // 会把整页判成「零亮芯」；改成 [BRIGHT_CORE_THRESHOLD]=244：底色 234~240 不计数，
        // 受光面（白 α0.16 压底上 ≈247）计数。minBright 仍是各场景的实测下限。
        check(bright >= minBright) { "$name: 亮芯像素只有 $bright，GlassRim 可能没生效" }
        return bitmap
    }

    /** 涨红色像素的包围盒（左, 上, 右, 下）；用来量「字实际画到哪儿」。 */
    private fun redBounds(bitmap: Bitmap): IntArray {
        var l = Int.MAX_VALUE
        var t = Int.MAX_VALUE
        var r = -1
        var b = -1
        val row = IntArray(bitmap.width)
        for (y in 0 until bitmap.height) {
            bitmap.getPixels(row, 0, bitmap.width, 0, y, bitmap.width, 1)
            for (x in row.indices) {
                val argb = row[x]
                val red = (argb shr 16) and 0xFF
                val green = (argb shr 8) and 0xFF
                val blue = argb and 0xFF
                if (red > 120 && green < 90 && blue < 90) {
                    if (x < l) l = x
                    if (x > r) r = x
                    if (y < t) t = y
                    if (y > b) b = y
                }
            }
        }
        return intArrayOf(l, t, r, b)
    }

    /** 统计亮度 ≥ [threshold] 的像素数（只用于基线自检，不是像素级比对）。 */
    private fun countBrightPixels(bitmap: Bitmap, threshold: Int): Int {
        var count = 0
        val row = IntArray(bitmap.width)
        for (y in 0 until bitmap.height) {
            bitmap.getPixels(row, 0, bitmap.width, 0, y, bitmap.width, 1)
            for (argb in row) {
                val r = (argb shr 16) and 0xFF
                val g = (argb shr 8) and 0xFF
                val b = argb and 0xFF
                if (r >= threshold && g >= threshold && b >= threshold) count++
            }
        }
        return count
    }
}

/**
 * 「亮芯」阈值（W28）：页面底 `#F5F2EA` 的最暗通道是 234，边缘受光面约 247。
 * 取 244 把底色与受光面分开，同时留出 3 级抗锯齿噪声。
 */
private const val BRIGHT_CORE_THRESHOLD = 244

