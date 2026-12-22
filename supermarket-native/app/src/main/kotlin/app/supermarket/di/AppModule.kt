package app.supermarket.di

import android.content.Context
import app.supermarket.feed.PollingEngine
import app.supermarket.net.HttpGet
import app.supermarket.net.OkHttpGet
import app.supermarket.source.SinaCatalog
import app.supermarket.source.Sources
import app.supermarket.source.SymbolCatalog
import app.supermarket.source.SymbolSearch
import app.supermarket.store.HolidayRepository
import app.supermarket.store.JsonFileStore
import app.supermarket.store.KeyValueStore
import app.supermarket.store.KlineLoader
import app.supermarket.store.SymbolDirectory
import app.supermarket.store.WatchlistRepository
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.MainScope
import javax.inject.Named
import javax.inject.Singleton

/**
 * 生产组装（组合根）：数据层对象只在这里创建一次，再下发给 UI 层。
 *
 * 对应 Flutter `app_dependencies.dart` 的 `AppDependencies.production()`。
 * 页面不自造数据层对象 —— 56 处直接构造换来过「同文件名两份内存缓存互相抹 key」
 * 的事故（Flutter R-02），这里用显式共享 + 单例 scope 杜绝。
 *
 * 两个文件，两种生命周期（Flutter 同语义）：
 * | 内容 | 生命周期 | 文件名 |
 * | --- | --- | --- |
 * | 订阅列表（用户数据） | 用户 | `user_state.json`（**不带**数据源 id） |
 * | 股票目录缓存（派生数据） | 数据源格式 | `<source>_state.json` |
 */
@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    /** 订阅列表（用户数据）：**不带**数据源 id，换源不丢自选。 */
    @Provides
    @Singleton
    @Named("userStore")
    fun provideUserStore(@ApplicationContext context: Context): KeyValueStore =
        JsonFileStore(directory = context.filesDir, fileName = "user_state.json")

    /** 目录缓存（派生数据）：带数据源 id，换源不读旧格式。 */
    @Provides
    @Singleton
    @Named("sourceCache")
    fun provideSourceCache(@ApplicationContext context: Context): KeyValueStore =
        JsonFileStore(directory = context.filesDir, fileName = "symbols_state.json")

    @Provides
    @Singleton
    fun provideWatchlist(
        @Named("userStore") userStore: KeyValueStore,
        @Named("sourceCache") legacyStore: KeyValueStore,
    ): WatchlistRepository = WatchlistRepository(userStore, legacyStore)

    /**
     * 全市场目录抓取器（搜索的离线底座，W9 接上新浪翻页协议）。
     *
     * 目录 30 天才拉一次、56 页并发；失败不崩：`SymbolDirectory` 会退回过期缓存
     * 并把状态置 `Stale`。**它不该挡在搜索前面** —— 搜索本身走东财联想。
     */
    @Provides
    @Singleton
    fun provideSymbolCatalog(http: HttpGet): SymbolCatalog = SinaCatalog(http)

    @Provides
    @Singleton
    fun provideSymbolFetcher(catalog: SymbolCatalog): app.supermarket.store.SymbolFetcher =
        app.supermarket.store.SymbolFetcher { catalog.fetchSymbols() }

    @Provides
    @Singleton
    fun provideSymbolDirectory(
        @Named("sourceCache") store: KeyValueStore,
        fetcher: app.supermarket.store.SymbolFetcher,
    ): SymbolDirectory = SymbolDirectory(store = store, fetcher = fetcher)

    /**
     * 搜索建议（东财「输入即搜」）。
     *
     * 它与全量目录是两条路：目录只负责「没网也能搜」，搜索本身按关键词问接口
     * （170–380ms）。混成一个会让「目录下载失败」把搜索一起拖死。
     *
     * 具体选哪一家只由 [Sources.search] 决定——这里不再重复写一次类名，
     * 否则「换搜索源」要改两个地方，漏一处就是两套源各跑一半。
     */
    @Provides
    @Singleton
    fun provideSymbolSearch(): SymbolSearch = Sources.search

    @Provides
    @Singleton
    fun provideScope(): CoroutineScope = MainScope()

    @Provides
    @Singleton
    fun provideHttpGet(): HttpGet = OkHttpGet()

    /**
     * 轮询引擎。**只在前台**：`QuoteListViewModel` 随生命周期 `pause`/`resume`。
     * 这里不启动轮询 —— 起动由 UI 生命周期驱动，不是 DI 职责。
     */
    @Provides
    @Singleton
    fun providePollingEngine(scope: CoroutineScope, http: HttpGet): PollingEngine = PollingEngine(
        chain = Sources.defaultChain,
        regionBackup = Sources.regionBackup,
        http = http,
        clock = kotlin.time.Clock.System,
        scope = scope,
        // W36：窗口内 3s、收盘后 60s 宽限、其余时间 0 请求（见 PollCadence）。
        cadence = app.supermarket.feed.SessionAwareCadence,
    )

    /** 节假日动态覆盖表缓存（派生数据）：独立文件 `holiday_state.json`，**不污染** `user_state.json`。 */
    @Provides
    @Singleton
    @Named("holidayStore")
    fun provideHolidayStore(@ApplicationContext context: Context): KeyValueStore =
        JsonFileStore(directory = context.filesDir, fileName = "holiday_state.json")

    /**
     * 节假日日历自动更新器（F7）：内置表只到 2027，缺失年份按需拉取（A 股 Timor /
     * 港股 Nager / 美股 NYSE 本地规则），校验后原子装入 [app.supermarket.common.MarketHolidays]
     * 的 overlay 并落盘。成功安装时回调 `engine.reschedule()`：只重算休市定时器、
     * **不产生报价请求**。触发在 `QuoteListViewModel`（启动 + 回前台，非阻塞）。
     */
    @Provides
    @Singleton
    fun provideHolidayRepository(
        http: HttpGet,
        @Named("holidayStore") store: KeyValueStore,
        engine: PollingEngine,
    ): HolidayRepository = HolidayRepository(
        http = http,
        store = store,
        onOverlayInstalled = { engine.reschedule() },
    )

    /** 走势加载器（详情弹层用）：TTL 缓存 + 增量，失败不抛。 */
    @Provides
    @Singleton
    fun provideKlineLoader(http: HttpGet): KlineLoader = KlineLoader(http = http)
}
