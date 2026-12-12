package app.supermarket.glass

import androidx.compose.ui.graphics.Color

/**
 * 玻璃设计令牌 —— 从 Flutter 版 `glass.dart` 的 `GlassPalette` 平移。
 *
 * 涨跌色**只许两档**（A05 删 inkMute 的教训：三档必翻车）。
 * 色值按「面板最暗处 L≈0.79」基线取，对比度 4.5:1 起（见 Flutter 版
 * `contrast_test.dart` 的取色方法论）。
 */
object GlassPalette {
    // 文字
    val ink = Color(0xFF10131A)
    val inkSoft = Color(0xFF58616F)

    // 行情涨跌（A 股：涨红、跌绿、平灰）
    val up = Color(0xFFC62828)
    val down = Color(0xFF0A7341)
    val flat = Color(0xFF5B616C)

    // 玻璃面
    val stroke = Color(0x99FFFFFF)
    val strokeSoft = Color(0x4DFFFFFF)
    val shadow = Color(0x1A213A5C)
    val shadowSoft = Color(0x0D213A5C)

    /**
     * 主操作色（「完成」「按代码添加」等可点文字）。
     *
     * 不是 Flutter 的令牌，是 Compose 侧补的：原先手写 `#1D6BF3` 在
     * `#F0EEE9` 上只有 **4.07:1**（14sp 粗体按 WCAG「大字号」勉强过 3:1，
     * 但按钮文字不该踩线）。换成 `#1A5FD0` → **5.04:1**，色相不变。
     * 数字由 `ContrastTest` 实测，不靠手算。见 `docs/W9-HARDENING.md` §2。
     */
    val action = Color(0xFF1A5FD0)

    /**
     * 整页底色（W28 用户改口径：「豆腐白偏中性」`#F5F2EA`）。
     *
     * 比纯白 `#FFFFFF` 压一档明度（OLED 上不刺眼），比 W26 的米黄 `#FAF9F4` 少一层黄；
     * 同时是详情 93% 膜 / 订阅 76% 膜的基准色，卡片底膜与页面底必须同源。
     */
    val background = Color(0xFFF5F2EA)
}
