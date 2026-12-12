package app.supermarket.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.supermarket.glass.GlassSurface

/**
 * 行情链路的错误 / 覆盖缺口提示条（Flutter `_ErrorHint` 的对应物）。
 *
 * 为什么必须有它：数据源挂掉时价格是**静止的**，界面上没有任何东西在动。
 * 只显示「已连接」会让人以为卡死；这里把「为什么不动」直接写出来，并给一个
 * 立刻重连的入口（`PollingEngine.reconnectNow()`）。
 *
 * 与「连接状态胶囊」的区别（胶囊已按产品要求删掉）：胶囊是**常驻**的状态灯，
 * 提示条只在**真的出错**时出现，处理掉就消失——不占版面，也不制造焦虑。
 *
 * 视觉：红系玻璃条（Flutter `GlassPanel` radius 20 / 红渐变 tint / 14px 图标 /
 * 11.5sp 文字 / `#9B1C1C`）。Compose 侧只除了一处既有纪律：**不做背景模糊**
 * （DECISIONS §3：实色底上不可见）。tint 已经是 Flutter 原样渐变
 * （`#E6FFE1E1 → #B3FFC9C9`，左上 → 右下）。
 */
@Composable
fun ErrorHint(
    message: String,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    GlassSurface(
        radius = 20.dp,
        fill = HINT_TINT,
        // 小面积面板：边缘光学降到 0.8（GlassSurface 的 intensity 就为这类小件留的）
        intensity = 0.8f,
        // 红系 tint 本身已经 90%/70% 不透明，haze 的折射在它下面等于零；
        // 走旧材质省一次采样，观感不变。
        haze = false,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                // 上下 9 / 左 13 / 右 9：右侧留给「重试」的触控余量
                .padding(start = 13.dp, end = 9.dp, top = 9.dp, bottom = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ErrorMark()
            Spacer(Modifier.width(8.dp))
            Text(
                text = message,
                color = HINT_INK,
                fontSize = 11.5.sp,
                lineHeight = 16.7.sp,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(6.dp))
            TextButton(
                onClick = onRetry,
                // 触控高度撑到 40dp：文字小，但按钮不能小
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
            ) {
                Text(
                    text = "重试",
                    color = HINT_INK,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.W700,
                )
            }
        }
    }
}

/**
 * 14dp 的「! 在圈里」标记（Flutter 是 `Icons.error_outline` 14px）。
 *
 * 不用 `material-icons-extended`：为一个图标拉整套扩展库不值（debug 包体、
 * KSP 时间都涨），这里用 1dp 圆环 + 一个叹号，几何与 Flutter 同一回事。
 */
@Composable
private fun ErrorMark() {
    Box(
        modifier = Modifier
            .size(14.dp)
            .border(1.dp, HINT_INK, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = "!",
            color = HINT_INK,
            fontSize = 9.sp,
            lineHeight = 9.sp,
            fontWeight = FontWeight.W700,
        )
    }
}

/** 提示条正文 / 图标 / 按钮同色：Flutter `Color(0xFF9B1C1C)`。 */
private val HINT_INK = Color(0xFF9B1C1C)

/** Flutter 红 tint 的渐变两端（左上 → 右下，与 `Alignment.topLeft → bottomRight` 同向）。 */
private val HINT_TINT = Brush.linearGradient(
    colors = listOf(Color(0xE6FFE1E1), Color(0xB3FFC9C9)),
)
