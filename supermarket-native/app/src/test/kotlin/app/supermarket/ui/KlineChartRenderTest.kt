package app.supermarket.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import app.supermarket.model.ChartMode
import app.supermarket.model.IntradayPoint
import app.supermarket.model.Kline
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.sin

/**
 * 走势图渲染基线（W20）：日 K / 分时各一张。
 *
 * 真机曾出现「满屏红绿细条」「分时整块空白」，而之前的 23 张基线里没有一张
 * 是画了真实 K 线的 —— 详情图默认落在 loading 占位块上，图上出了错基线也绿。
 * 这里用合成数据把两种模式都画出来，人工看 + 回归都靠它。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xhdpi")
class KlineChartRenderTest {

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    /** 80 根日 K，围绕 39.5 做正弦 + 趋势，高低价各留一点影线。 */
    private val bars: List<Kline> = (0 until 80).map { i ->
        val base = 39.5 + sin(i / 6.0) * 0.8 + i * 0.004
        val open = base - 0.05
        val close = base + 0.04
        Kline(
            time = "2026-12-%02d".format(i % 28 + 1),
            open = open,
            close = close,
            high = base + 0.18,
            low = base - 0.17,
            volume = 20_000_000.0 + (i % 7) * 3_000_000.0,
        )
    }

    /** 240 个分时点，按真实交易时段 09:30–11:30 + 13:00–15:00（午休不产点）。 */
    private val points: List<IntradayPoint> = (0 until 240).map { i ->
        val minutes = if (i < 121) 9 * 60 + 30 + i else 13 * 60 + (i - 121)
        val price = 39.2 + sin(i / 20.0) * 0.45 + i * 0.0015
        IntradayPoint(
            time = "%02d:%02d".format(minutes / 60, minutes % 60),
            price = price,
            volume = 150_000.0 + (i % 11) * 40_000.0,
            avgPrice = price - 0.03 + sin(i / 35.0) * 0.02,
        )
    }

    @Test
    fun renderDaily() {
        rule.setContent {
            Column(Modifier.background(androidx.compose.ui.graphics.Color(0xFFF0EEE9))) {
                Text("日 K", modifier = Modifier.padding(8.dp))
                KlineChart(
                    bars = bars,
                    points = emptyList(),
                    mode = ChartMode.DAILY,
                    previousClose = 39.2,
                    modifier = Modifier.fillMaxWidth().height(KlineChartHeight),
                )
            }
        }
        rule.waitForIdle()
        capture("w20-01-daily")
    }

    @Test
    fun renderIntraday() {
        rule.setContent {
            Column(Modifier.background(androidx.compose.ui.graphics.Color(0xFFF0EEE9))) {
                Text("分时", modifier = Modifier.padding(8.dp))
                KlineChart(
                    bars = emptyList(),
                    points = points,
                    mode = ChartMode.INTRADAY,
                    previousClose = 39.2,
                    modifier = Modifier.fillMaxWidth().height(KlineChartHeight),
                )
            }
        }
        rule.waitForIdle()
        capture("w20-02-intraday")
    }

    /** 十字光标（W40）：长按中的读数胶囊 + 十字线，人工看 + 回归都靠这张。 */
    @Test
    fun renderIntradayCursor() {
        rule.setContent {
            Column(Modifier.background(androidx.compose.ui.graphics.Color(0xFFF0EEE9))) {
                Text("分时 · 光标", modifier = Modifier.padding(8.dp))
                KlineChart(
                    bars = emptyList(),
                    points = points,
                    mode = ChartMode.INTRADAY,
                    previousClose = 39.2,
                    modifier = Modifier.fillMaxWidth().height(KlineChartHeight),
                    cursorPreview = 150,
                )
            }
        }
        rule.waitForIdle()
        capture("w20-03-cursor")
    }

    /**
     * §47：开盘不到半小时（09:30–09:57，28 个点）时分时图应只占横轴左端约 11%，
     * 其余留白等时间走到；横轴标签固定是 09:30 / 11:30 / 15:00。
     */
    @Test
    fun renderIntradayMorningOnly() {
        val early = points.filter { (minuteOfDay(it.time) ?: 0) <= 9 * 60 + 57 }
        rule.setContent {
            Column(Modifier.background(androidx.compose.ui.graphics.Color(0xFFF0EEE9))) {
                Text("分时 · 09:57", modifier = Modifier.padding(8.dp))
                KlineChart(
                    bars = emptyList(),
                    points = early,
                    mode = ChartMode.INTRADAY,
                    previousClose = 39.2,
                    modifier = Modifier.fillMaxWidth().height(KlineChartHeight),
                )
            }
        }
        rule.waitForIdle()
        capture("w20-04-morning")
    }

    private fun capture(name: String) {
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
        val dir = File("build/glass-baselines").apply { mkdirs() }
        val file = File(dir, "$name.png")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("chart-baseline: ${file.absolutePath} (${w}x$h)")
    }
}
