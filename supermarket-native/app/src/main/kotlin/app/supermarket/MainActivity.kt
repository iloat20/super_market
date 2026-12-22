package app.supermarket

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.tooling.preview.Preview
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.supermarket.glass.AuroraBackground
import app.supermarket.glass.LocalGlassHaze
import app.supermarket.glass.glassHazeSource
import app.supermarket.glass.rememberGlassHaze
import app.supermarket.model.Quote
import app.supermarket.model.StockConfig
import app.supermarket.store.KlineLoader
import app.supermarket.ui.GlassProbeScreen
import app.supermarket.ui.QuoteDetailSheet
import app.supermarket.ui.QuoteListPage
import app.supermarket.ui.QuoteListViewModel
import app.supermarket.ui.RecompositionProbe
import app.supermarket.ui.SupermarketTheme
import app.supermarket.ui.WatchlistSheet
import dagger.hilt.android.AndroidEntryPoint

/**
 * 应用入口。
 *
 * 默认（也是唯一）界面是盯盘列表：页头太极 = 订阅管理入口，点卡片开详情。
 *
 * **没有 Material `TopAppBar`**：Wholesale 抄 Flutter 页头——太极 + 秒表 +
 * 时段角标，页头无背景材质（见 `QuoteListHeader`）。W0 的玻璃探针不再是
 * 导航目的地：它只服务基线测试与 `@Preview`，文件保留。
 *
 * 只在前台：轮询随 `ON_START`/`ON_STOP` 起停（见 `QuoteListPage`）。
 */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            SupermarketTheme {
                SupermarketRoot()
            }
        }
        showLastCrashIfDev()
    }

    /**
     * dev 通道专用崩溃取证：上一次闪退的堆栈直接弹出来（一次性，读完即删）。
     *
     * 为什么不做日志上报：手机是云控设备，`adb logcat` 连不上，闪退原因只能靠
     * 用户截一张图告诉我们。正式包不走这个分支。
     */
    private fun showLastCrashIfDev() {
        if (!BuildConfig.APPLICATION_ID.endsWith(".dev")) return
        val file = java.io.File(filesDir, SupermarketApp.CRASH_FILE)
        val text = runCatching { file.takeIf { it.exists() }?.readText() }.getOrNull()
            ?.takeIf { it.isNotBlank() } ?: return
        file.delete()
        // 弹窗失败（如窗口已销毁）不能反过来把 App 弄崩：这是取证路径，不是主流程
        try {
            android.app.AlertDialog.Builder(this)
                .setTitle("上次崩溃（dev）")
                .setMessage(text.take(1800))
                .setPositiveButton("知道了", null)
                .show()
        } catch (_: Throwable) {
            // 取证失败就放弃
        }
    }
}

/**
 * 根界面：盯盘列表 + 详情弹层 + 订阅管理弹层。
 *
 * **注意命名**：不要叫 `SupermarketApp` —— 那是 Application 类，撞名会
 * overload ambiguity。
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun SupermarketRoot() {
    var selected by remember { mutableStateOf<StockConfig?>(null) }
    var editingWatchlist by remember { mutableStateOf(false) }

    // 列表 ViewModel 提到根：页头太极、列表、详情弹层共用同一份订阅与报价流
    val listVm: QuoteListViewModel = viewModel()
    val stocks by listVm.stocks.collectAsStateWithLifecycle()
    // ⚠️ 根组合**不订阅** `quotes`（整张 Map）：那会让整个根 + 列表页每 3s 重组一遍。
    // 详情弹层由 [DetailQuoteHost] 只订阅选中那只票的报价流。

    // 走势加载器来自 DI 单例（TTL 缓存 + LRU 跨弹层复用）。
    // 以前这里 `remember { KlineLoader(OkHttpGet()) }` 自己又建一个：Hilt 的实例
    // 从没被用过，且每次 Activity 重建都换一份空缓存。
    val klineLoader = listVm.klineLoader

    // W23：卡片材质换成 haze 玻璃（折射带 + 边缘二次折射），W21 的 Kyant lens 退役。
    // 折射要有东西可弯，所以 W19 撤掉的极光底回来了 —— 实色底上玻璃只剩一条描边。
    val glassHaze = rememberGlassHaze()
    CompositionLocalProvider(LocalGlassHaze provides glassHaze) {
    Scaffold(
        containerColor = Color.Transparent,
        // W26e：Scaffold 不再代劳系统栏 inset。它原来把这层 padding 塞给整页，
        // 页头自己又 `statusBarsPadding()` 一次 —— 状态栏高度被算两遍，
        // 页头与第一张卡就错半格（真机「布局有问题」）。inset 现在只由页内
        // 各自负责：页头顶部、列表底部各一次，计数始终是 1。
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { _ ->
        // 极光底：既是页面的背景，也是玻璃的采样源（hazeSource）。
        // 源与玻璃必须是兄弟节点：玻璃不能嵌在源里面，否则采不到。
        AuroraBackground(
            modifier = Modifier
                .fillMaxSize()
                .glassHazeSource(glassHaze)
        )

        QuoteListPage(
            modifier = Modifier.fillMaxSize(),
            viewModel = listVm,
            onOpenWatchlist = { editingWatchlist = true },
            onQuoteClick = { selected = it },
        )

        // 点卡片开详情弹层（W4）
        // 外壳是 GlassSheetHost（W24）：弹层留在**本窗口内**、与极光底同级，
        // haze 才采得到 source —— ModalBottomSheet 的独立窗口里采不到，只能退回自绘斜面。
        selected?.let { stock ->
            DetailQuoteHost(
                stock = stock,
                viewModel = listVm,
                loader = klineLoader,
                onDismiss = { selected = null },
            )
        }

        // 太极开订阅管理（W8：搜索 + 增删 + 完成后落盘）
        if (editingWatchlist) {
            WatchlistSheet(
                initial = stocks,
                onDismiss = { editingWatchlist = false },
            )
        }
    }
    }
}

/**
 * 详情弹层的**报价订阅边界**：只有选中那只票的报价变化时才重组弹层内容。
 *
 * 弹层关闭时零订阅；打开时只订阅 [QuoteListViewModel.quoteFor] 这一只票——
 * 根组合与列表页不再因为 3s 行情而重组。
 */
@Composable
internal fun DetailQuoteHost(
    stock: StockConfig,
    viewModel: QuoteListViewModel,
    loader: KlineLoader,
    onDismiss: () -> Unit,
) {
    RecompositionProbe.onCompose?.invoke("detail")
    val live by remember(stock.key) { viewModel.quoteFor(stock.key) }
        .collectAsStateWithLifecycle(initialValue = viewModel.quotes.value[stock.key])
    QuoteDetailSheet(
        stock = stock,
        quote = live ?: Quote.empty(stock.code, stock.region),
        loader = loader,
        onDismiss = onDismiss,
    )
}

@Preview(showBackground = true)
@Composable
private fun PreviewApp() {
    SupermarketTheme { GlassProbeScreen() }
}
