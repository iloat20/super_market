package app.supermarket.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.supermarket.common.MarketSession
import app.supermarket.common.showsLastCloseOnly
import app.supermarket.glass.GlassFills
import app.supermarket.glass.LocalGlassBackdrop
import app.supermarket.glass.LocalGlassHaze
import app.supermarket.glass.GlassPalette
import app.supermarket.glass.GlassRadius
import app.supermarket.glass.GlassSurface
import app.supermarket.model.Quote
import app.supermarket.model.QuoteTrend
import app.supermarket.model.StockConfig
import app.supermarket.model.TradingStatus

/** 涨跌强调色（A 股：涨红、跌绿、平灰）——Flutter `accentOf` 的单出处 */
@Composable
fun Quote.accentColor(): Color = when (trend) {
    QuoteTrend.UP -> GlassPalette.up
    QuoteTrend.DOWN -> GlassPalette.down
    QuoteTrend.FLAT -> GlassPalette.flat
}

/**
 * 单只股票的行情卡（W7：透明玻璃身 + 八道边缘光学）。
 *
 * 结构对应 Flutter `quote_tile.dart`：名称行 / 代码 / 大价格 / 涨跌胶囊 / 市场角标。
 * 玻璃走 [GlassSurface]（裁剪 → 底膜 → 边缘光学 → 内容），与内容分属两层。
 * 无障碍：整卡 `semantics` 播报一句话（Flutter 版同语义）。
 *
 * ⚠️ **结构铁律**：玻璃层在内容**外面**（`GlassSurface` 的第 0 层），内容单独
 * 一层 —— 跳价只重组文字，不重跑玻璃的 10 道描边（对应 Flutter
 * `paint_isolation_test` 的不变量）。
 *
 * @param onClick 点按开详情（W4 接 `QuoteDetailSheet`）；null 时不可点
 */
@Composable
fun QuoteTile(
    stock: StockConfig,
    quote: Quote,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    now: () -> Long = { System.currentTimeMillis() },
    /** 出场扫光的错峰延迟：列表按行给 60ms 的倍数，五张卡才不会同时扫。 */
    sweepDelayMs: Int = 0,
    /**
     * 这只票所属市场的当前时段（W38）。盘前 / 竞价时段源会把昨收当现价下发，
     * 涨跌胶囊据它改说「收盘」，不再渲染一个不存在的 0.00%。
     * 默认 [MarketSession.Trading]：不关心时段的调用方（渲染基线、矩阵测试）
     * 行为与从前完全一致。
     */
    session: MarketSession = MarketSession.Trading,
) {
    // 卡片参数随 tick 重组的只剩内容层；shape / 底膜是常量，记住引用，
    // 未变价的票（强跳过）连这几次小对象分配都不做。
    val shape = remember { RoundedCornerShape(GlassRadius.Card) }
    val thin = LocalGlassHaze.current != null || LocalGlassBackdrop.current != null
    val fill = remember(thin) { GlassFills.card(thin = thin) }
    // 旧价不许叫「最新价」：到判决线自动重组一次（Flutter FreshnessTicker 同语义）
    val stale = rememberQuoteStale(quote, now)
    // 先 clip 再 clickable：水波纹跟着 28 圆角裁，不会在四角露出方块
    val clickable = if (onClick != null) {
        Modifier.clip(shape).clickable(onClick = onClick)
    } else {
        Modifier
    }
    GlassSurface(
        radius = GlassRadius.Card,
        modifier = modifier
            .fillMaxWidth()
            .then(clickable),
        // W14：卡身竖向渐变 + 悬浮阴影 —— 原版卡片是「浮在底上的一块板」，
        // 平贴在同色底上的卡片无论边缘做多亮都读不成玻璃。
        // W29：**真机上不再铺这层膜**（membraneOnHaze = false）：用户口径
        // 「卡片不要白色，要透明液体玻璃」。fill 只剩两个用途：API < 31 的降级路径，
        // 以及渲染基线（Robolectric 走不了 RuntimeShader）。
        fill = fill,
        membraneOnHaze = false,
        // W26f：参考实现（milan-music 的整片玻璃）**没有投影** —— 液玻的立体感
        // 全交给边缘折射；「一圈亮边 + 一圈影子」是塑料卡的做法。
        shadow = 0.dp,
        sweepOnAppear = true,
        sweepDelayMs = sweepDelayMs,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 15.dp)
                // 整卡一个语义节点：读屏只念一句话，不把名称/价格/角标拆成四个焦点。
                // 用 clearAndSet 而不是 merge：子节点文字不参与播报，避免「念一遍
                // 描述再念一遍价格」。
                .clearAndSetSemantics {
                    contentDescription = tileSemantics(stock, quote, stale, session)
                    if (onClick != null) role = Role.Button
                },
        ) {
            // 版式：**两行对齐**（W30，用户口径「名称和代码要和股价、涨跌分别对齐」）。
            // 之前是「左列 Column（名称+代码）/ 右列 Column（价格+涨跌）」两列各自排：
            // 名称 18sp、价格 34sp，两列的内容基线天然错开，代码和涨跌胶囊也差半行。
            // 现在改成两行，每行左右各一项、垂直居中对齐：
            // 第一行 名称(+市场角标) ↔ 股价，第二行 代码 ↔ 涨跌胶囊。
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // weight(1f)：名称列吃掉剩余宽度，价格才会真的贴到卡片右边；长名字靠省略号让位
                NameRow(stock, quote, Modifier.weight(1f))
                Spacer(Modifier.width(10.dp))
                PriceText(quote)
            }
            Spacer(Modifier.height(4.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stock.code,
                    color = GlassPalette.inkSoft,
                    fontSize = 13.sp,
                    maxLines = 1,
                    style = LocalTextStyle.current.copy(
                        fontFeatureSettings = "tnum",
                    ),
                    modifier = Modifier.weight(1f),
                )
                ChangeBadge(quote, session)
            }
        }
    }
}

@Composable
private fun NameRow(stock: StockConfig, quote: Quote, modifier: Modifier = Modifier) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        // 不铺满：名称列要能「贴着代码/价格让位」，铺满会把角标顶到卡中间
        modifier = modifier,
    ) {
        Text(
            text = stock.name,
            color = GlassPalette.ink,
            fontSize = 18.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            // 名称可让位（长名字 + 2.0 倍字号时，角标不能被挤出卡片）
            modifier = Modifier.weight(1f, fill = false),
        )
        MarketTag(stock.region)
        if (quote.tradingStatus.isAbnormal) {
            StatusTag(quote.tradingStatus)
        }
    }
}

@Composable
private fun PriceText(quote: Quote, modifier: Modifier = Modifier) {
    // 数字不截断：放不下就等比缩（Flutter FittedBox.scaleDown 同语义）
    ShrinkToFitText(
        text = if (quote.hasData) formatPrice(quote.price) else "--",
        color = quote.accentColor(),
        style = LocalTextStyle.current.copy(
            fontSize = 34.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = (-0.5).sp,
            fontFeatureSettings = "tnum",
        ),
        modifier = modifier,
    )
}

/** 涨跌胶囊：`+0.45  +1.23%`，同色低透明度底（玻璃上仍透出背景） */
@Composable
private fun ChangeBadge(quote: Quote, session: MarketSession) {
    if (!quote.hasData) return
    // W38：盘前 / 竞价里源把昨收当现价、涨跌填 0。渲染成「0.00 0.00%」等于
    // 告诉用户「今天平盘」——可一笔成交都没有。改说「收盘」，只说它知道的事。
    if (quote.showsLastCloseOnly(session)) {
        Text(
            text = "收盘",
            color = GlassPalette.inkSoft,
            style = LocalTextStyle.current.copy(
                fontSize = 13.sp,
                fontWeight = FontWeight.W500,
                fontFeatureSettings = "tnum",
            ),
            modifier = Modifier
                .background(Color(0x14000000), RoundedCornerShape(5.dp))
                .padding(horizontal = 8.dp, vertical = 3.dp),
        )
        return
    }
    val accent = quote.accentColor()
    val bg = when (quote.trend) {
        QuoteTrend.UP -> Color(0x1FE03A2F)
        QuoteTrend.DOWN -> Color(0x1F0E9F5B)
        QuoteTrend.FLAT -> Color(0x14000000)
    }
    Text(
        text = "${formatSigned(quote.change)}  " +
            formatSigned(quote.changePercent, suffix = "%"),
        color = accent,
        style = LocalTextStyle.current.copy(
            fontSize = 13.sp,
            fontWeight = FontWeight.W500,
            fontFeatureSettings = "tnum",
        ),
        modifier = Modifier
            .background(bg, RoundedCornerShape(5.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp),
    )
}

/** 市场角标：SH / SZ / HK / US */
@Composable
fun MarketTag(region: String, modifier: Modifier = Modifier, inkColor: Color = GlassPalette.inkSoft) {
    Text(
        text = region,
        color = inkColor,
        fontSize = 9.sp,
        fontWeight = FontWeight.W700,
        letterSpacing = 0.6.sp,
        modifier = modifier
            .background(Color(0x1F0F172A), RoundedCornerShape(5.dp))
            .padding(horizontal = 5.dp, vertical = 1.dp),
    )
}

/** 异常交易状态角标（停牌 / 已退市 / 熔断）——越显性越好，别让人猜为什么价格不动 */
@Composable
fun StatusTag(status: TradingStatus, modifier: Modifier = Modifier) {
    if (!status.isAbnormal) return
    Text(
        text = status.label,
        color = Color(0xFF8A5A00),
        fontSize = 9.sp,
        fontWeight = FontWeight.W700,
        letterSpacing = 0.4.sp,
        modifier = modifier
            .background(Color(0x2EFFB020), RoundedCornerShape(5.dp))
            .padding(horizontal = 5.dp, vertical = 1.dp),
    )
}

/**
 * 整卡一句话播报（**逐字**对应 Flutter `quote_tile.dart` 的 `_semanticLabel`）。
 *
 * 三点容易漂的地方，这里按 Flutter 原文钉死：
 * - 无行情说「等待行情」，不说「暂无行情」（前者是状态，后者像结论）；
 * - 方向用「上涨 / 下跌 / 持平」而不是「涨 / 跌 / 平」——读屏是整句朗读，
 *   单字容易被吞；
 * - [stale] 为真时补「，收盘快照」：可见角标 Flutter 版已移除（避免视觉噪音），
 *   读屏是唯一还能纠正「这是不是实时价」的通道。
 */
private fun tileSemantics(
    stock: StockConfig,
    quote: Quote,
    stale: Boolean,
    session: MarketSession,
): String {
    if (!quote.hasData) {
        return "${stock.name}，代码 ${stock.code}，等待行情"
    }
    // W38：盘前 / 竞价里的价格是收盘价，念「最新价 0.00%」同样是假话
    if (quote.showsLastCloseOnly(session)) {
        return "${stock.name}，代码 ${stock.code}，收盘价 ${formatPrice(quote.price)}，等待开盘"
    }
    val direction = when (quote.trend) {
        QuoteTrend.UP -> "上涨"
        QuoteTrend.DOWN -> "下跌"
        QuoteTrend.FLAT -> "持平"
    }
    val status = if (quote.tradingStatus.isAbnormal) "，${quote.tradingStatus.label}" else ""
    val freshness = if (stale) "，收盘快照" else ""
    return "${stock.name}，代码 ${stock.code}，最新价 ${formatPrice(quote.price)}，" +
        "$direction ${formatSigned(quote.changePercent, suffix = "%")}$status$freshness"
}
