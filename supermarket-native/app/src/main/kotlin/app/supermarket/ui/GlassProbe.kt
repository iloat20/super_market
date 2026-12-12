package app.supermarket.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.supermarket.glass.GlassPalette
import app.supermarket.glass.GlassRim

/**
 * W0 玻璃探针：只做一件事 —— 让 `GlassRim` 的八道边缘光学在真机上可与
 * Flutter 版并排比对。
 *
 * 页面刻意朴素（无行情），因为 W0 的验收标准是「边缘光学肉眼不可辨」，
 * 不是产品完整度。日常入口是 [QuoteListPage]，本屏从顶栏进。
 */
@Composable
fun GlassProbeScreen(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "W0 · 与 Flutter GlassRim 并排比对 · 光轴左上 3π/4",
            color = GlassPalette.inkSoft,
            fontSize = 12.sp,
            modifier = Modifier.padding(top = 8.dp),
        )

        // 行情卡尺寸（Flutter QuoteTile 同高）：透明身 + 八道边缘
        ProbeCard(
            label = "行情卡 · 圆角 28 · 强度 1.0",
            aspectRatio = 1.9f,
            corner = 28.dp,
        )

        // 弹层面板：更方一点
        ProbeCard(
            label = "弹层面板 · 圆角 24 · 强度 1.0",
            aspectRatio = 1.1f,
            corner = 24.dp,
        )

        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            // 胶囊：小尺寸降强度（Flutter 版建议 0.8）
            ProbeCard(
                label = "胶囊 · 强度 0.8",
                aspectRatio = 1f,
                corner = 16.dp,
                intensity = 0.8f,
                modifier = Modifier.weight(1f),
            )
            // 对照组：不画 rim
            PlainCard(label = "对照 · 无边缘光学", modifier = Modifier.weight(1f))
        }
    }
}

@Composable
private fun ProbeCard(
    label: String,
    aspectRatio: Float,
    corner: Dp,
    intensity: Float = 1f,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(corner)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(aspectRatio)
            .clip(shape)
            // 透明卡身：玻璃感全靠边缘（v21 红线：bodyMode=clear、无白纱/霜）
            .background(GlassPalette.background.copy(alpha = 0.76f), shape),
        contentAlignment = Alignment.BottomStart,
    ) {
        GlassRim(radius = corner, intensity = intensity)
        Text(
            text = label,
            color = GlassPalette.inkSoft,
            fontSize = 11.sp,
            modifier = Modifier.padding(12.dp),
        )
    }
}

@Composable
private fun PlainCard(label: String, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(16.dp)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .background(Color(0x1FFFFFFF), shape),
        contentAlignment = Alignment.BottomStart,
    ) {
        Text(
            text = label,
            color = GlassPalette.inkSoft,
            fontSize = 11.sp,
            modifier = Modifier.padding(12.dp),
        )
    }
}
