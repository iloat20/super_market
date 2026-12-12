package app.supermarket.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.supermarket.model.StockConfig
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * W12 静态矩阵（第五批）：**触控目标 ≥48dp 审计**。
 *
 * 为什么单独一批：前面四批都在验「画得对」，这一批验「点得到」。Android 无障碍
 * 要求的是**可聚焦区域**≥48×48dp，不是视觉盒子；而本项目为了 0.82 屏高硬约束
 * 一直把按钮画小（删除 44、清空 28）。这里用语义树把每个可点节点的真实命中
 * 矩形量出来，超标的当场失败。
 *
 * 参考：Flutter 版为此写了 `lib/widgets/hit_target.dart`（97 行自定义
 * `RenderProxyBoxWithHitTestBehavior`，只放宽 `hitTest`、不改布局），说明这件事
 * 在两端都不是「设个参数」能解决的。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xhdpi")
class TouchTargetTest {

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val dp = 2f // xhdpi
    private val floor = 48f * dp

    /** 「订阅管理」入口（页头太极）。 */
    @Test
    fun headerTaijiIs48dp() {
        rule.setContent {
            SupermarketTheme {
                QuoteListHeader(
                    stocks = emptyList(),
                    ticks = 0,
                    refresh = false,
                )
            }
        }
        val bounds = rule.onNodeWithContentDescription("订阅管理").fetchSemanticsNode().boundsInRoot
        println("touch: 太极 ${bounds.width / dp}×${bounds.height / dp}dp")
        check(bounds.width >= floor - 0.5f) { "太极宽 ${bounds.width / dp}dp < 48dp" }
        check(bounds.height >= floor - 0.5f) { "太极高 ${bounds.height / dp}dp < 48dp" }
    }

    /** 弹层里所有可点元素，一次渲染全部量完。 */
    @Test
    fun watchlistSheetTouchTargets() {
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(dp, fontScale = 1f)) {
                SupermarketTheme {
                    Box(
                        Modifier.fillMaxSize().background(Color(0x240B1220)),
                        contentAlignment = Alignment.BottomCenter,
                    ) {
                        WatchlistSheetCard(
                            ui = WatchlistUiState(
                                draft = listOf(StockConfig("600519", "贵州茅台", "SH")),
                                query = "银行",
                                results = listOf(
                                    StockConfig("600001", "银行股甲", "SH"),
                                    StockConfig("600002", "银行股乙", "SH"),
                                ),
                            ),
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

        val report = StringBuilder("\n触控目标审计（xhdpi，1dp=2px）\n")
        data class Probe(val label: String, val node: androidx.compose.ui.semantics.SemanticsNode)

        val probes = listOf(
            "清空" to rule.onNode(hasClickAction() and hasContentDescription("清空")).fetchSemanticsNode(),
            "删除" to rule.onNode(hasClickAction() and hasContentDescription("删除 贵州茅台")).fetchSemanticsNode(),
            "结果行" to rule.onNode(hasClickAction() and hasContentDescription("添加 银行股甲 600001 SH")).fetchSemanticsNode(),
            "完成" to rule.onNode(hasClickAction() and hasText("完成")).fetchSemanticsNode(),
        )

        for ((label, node) in probes) {
            val b = node.boundsInRoot
            val w = b.width / dp
            val h = b.height / dp
            report.append("| %s | %.1f × %.1f dp | %s |\n".format(label, w, h, if (w >= 48 && h >= 48) "OK" else "FAIL"))
            println("touch: $label ${"%.1f".format(w)}×${"%.1f".format(h)}dp at ${b.left / dp},${b.top / dp}")
        }
        println(report)

        for ((label, node) in probes) {
            val b = node.boundsInRoot
            check(b.width >= floor - 0.5f) { "$label 宽 ${b.width / dp}dp < 48dp" }
            check(b.height >= floor - 0.5f) { "$label 高 ${b.height / dp}dp < 48dp" }
        }
    }

    /** 列表卡整卡可点，顺带确认没有被裁成小条。 */
    @Test
    fun quoteTileTouchTarget() {
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(dp, fontScale = 1f)) {
                SupermarketTheme {
                    QuoteTile(
                        stock = StockConfig("600519", "贵州茅台", "SH"),
                        quote = app.supermarket.model.Quote(code = "600519", price = 1688.88, change = 12.3),
                        onClick = {},
                    )
                }
            }
        }
        val node = rule.onNode(hasClickAction()).fetchSemanticsNode()
        val b = node.boundsInRoot
        println("touch: 列表卡 ${b.width / dp}×${b.height / dp}dp")
        check(b.width >= floor) { "列表卡宽 ${b.width / dp}dp < 48dp" }
        check(b.height >= floor) { "列表卡高 ${b.height / dp}dp < 48dp" }
    }


}



