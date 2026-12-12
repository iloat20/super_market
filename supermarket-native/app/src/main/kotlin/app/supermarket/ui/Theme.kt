package app.supermarket.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import app.supermarket.glass.GlassPalette

/**
 * 设计系统：颜色令牌走 `GlassPalette`，排版在这里。
 *
 * 为什么不用 Material 组件自带的默认色：涨跌红绿是**产品语义**（涨红跌绿），
 * 必须精确到 hex；且对比度按「面板最暗处 L≈0.79」基线取过（见 Flutter
 * `contrast_test.dart` 的取色方法论）。
 *
 * 数字统一 `TabularFigures`（等宽字形）：价格跳动时不会左右抖（iOS 计价器观感）。
 */
private val SupermarketColors = lightColorScheme(
    primary = GlassPalette.ink,
    onPrimary = Color.White,
    secondary = GlassPalette.inkSoft,
    background = GlassPalette.background,
    onBackground = GlassPalette.ink,
    surface = GlassPalette.background,
    onSurface = GlassPalette.ink,
)

/** 数字等宽：`fontFeatureSettings = "tnum"` */
val TabularFigures: TextStyle
    get() = TextStyle(
        fontFamily = FontFamily.Default,
        fontFeatureSettings = "tnum",
    )

private val SupermarketTypography = Typography(
    // 34px 价格是「显示型数字」，跟满 3.0x 会折行难读 —— 由调用方 clamp
    headlineLarge = TextStyle(
        fontSize = 34.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.5).sp,
        fontFeatureSettings = "tnum",
    ),
    titleMedium = TextStyle(
        fontSize = 18.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.sp,
    ),
    bodyLarge = TextStyle(fontSize = 15.sp),
    bodyMedium = TextStyle(fontSize = 13.sp),
    // 9px 市场角标 / 11px 标签
    labelSmall = TextStyle(
        fontSize = 9.sp,
        fontWeight = FontWeight.W700,
        letterSpacing = 0.6.sp,
        lineHeight = 11.7.sp,
    ),
    labelMedium = TextStyle(
        fontSize = 11.sp,
        fontWeight = FontWeight.W500,
        letterSpacing = 0.2.sp,
    ),
)

/**
 * 主题入口。亮色写死（产品是亮色玻璃；暗色降级是后续阶段的事）。
 *
 * [content] 包在透明 [androidx.compose.material3.Surface] 里：液态玻璃包是
 * Material-free 的，文字/图标没有 Material 祖先会按裸 widgets 渲染。
 */
@Composable
fun SupermarketTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = SupermarketColors,
        typography = SupermarketTypography,
        content = content,
    )
}
