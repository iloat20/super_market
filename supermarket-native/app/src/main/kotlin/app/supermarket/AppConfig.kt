package app.supermarket

import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * 全局配置常量。**数值逐条照抄 Flutter 版 `app_config.dart`**，一项都不许「顺手改」：
 * 每个数字背后都是实测结论（见 Flutter README）。
 */
object AppConfig {

    // ── 订阅 ──────────────────────────────────────────────
    /**
     * 公开源（新浪 / 腾讯）的订阅上限。
     * 30 是**实测过的**：一次 `list=` 带 30 只全部返回、没截断。
     * 是防列表无限长，不是系统只能到 30。
     */
    const val PUBLIC_SOURCE_MAX_STOCKS = 30

    // ── 轮询 ──────────────────────────────────────────────
    /**
     * 报价轮询间隔。
     * 为什么是 3 秒而不是 300ms：实测「轮询越快越旧」——新浪/腾讯服务端有缓存，
     * 设定 300ms 时有效刷新率反而只有 7 次/分钟（且触发限流）；3000ms 时
     * 17.9 次/分钟、p90 陈旧 5.2s。
     */
    val POLL_INTERVAL = 3.seconds

    /** 连续失败多少次换源 */
    const val POLL_FAILOVER_AFTER = 3

    /** 全部内核都失败时的退避上限 */
    val POLL_BACKOFF_MAX = 30.seconds

    // ── 休市停轮询（W36）──────────────────────────────────
    // 报价只在**有成交**时更新。休市期间（未开盘 / 午休 / 收盘后 / 周末 / 节假日）
    // 一次请求都不发：引擎把定时器直接拨到「下一个有行情的窗口开始」。
    //
    // W35 曾用 10/15/30/60s 四档「放慢」，但放慢仍是轮询：一天仍有一万多条
    // 无信息量请求，且收盘价会被「下一档 30s」拖慢发现。W36 改成事件驱动：
    // 窗口内 3s，窗口外 0 请求，只留一个定时器。

    /**
     * 收盘后的收尾宽限：官方收盘价 / 收市竞价结果常在收盘后几秒才落到行情里。
     * 这段仍按 [POLL_INTERVAL] 抓，过后彻底停到下一个窗口。
     */
    val POLL_SETTLE_AFTER_CLOSE = 60.seconds

    // ── 网络 ──────────────────────────────────────────────
    val REST_TIMEOUT = 10.seconds

    /** 响应体硬上限：防异常接口吐一坨把内存吃满 */
    const val MAX_RAW_BYTES = 512 * 1024

    /** 连接池空闲超时（> POLL_INTERVAL，保证轮询期间连接不重建） */
    val HTTP_IDLE_TIMEOUT = 15.seconds

    const val HTTP_MAX_PER_HOST = 8

    // ── 目录 / 搜索 ───────────────────────────────────────
    /** 股票目录缓存 TTL */
    val SYMBOL_CACHE_TTL = 30.days

    /** 目录翻页请求间隔 */
    val CATALOG_REQUEST_GAP = 400.milliseconds

    /** 目录翻页的硬上限（防御：接口异常返回重复数据时不要无限翻） */
    const val CATALOG_MAX_PAGES = 200

    /** 目录每页条数硬上限（传 1000 也只返回 100 条，HTTP 200） */
    const val CATALOG_PAGE_SIZE = 100

    /**
     * 单页最多试几次。实测连续翻 70 页时第 7 页偶发 502 —— 网关抖动，
     * 不是到头；目录 30 天才拉一次，为一次抖动让「换股票」整个不可用不划算。
     * **4xx / 429 不重试**（见 `SinaCatalog.fetchPage`）。
     */
    const val CATALOG_RETRIES = 3

    /** 目录并发抓取路数 */
    const val CATALOG_CONCURRENCY = 6

    /** 目录抓取失败后的冷却 */
    val SYMBOL_RETRY_COOLDOWN = 10.minutes

    /** 搜索防抖 */
    val SEARCH_DEBOUNCE = 250.milliseconds

    // ── 节假日日历自动更新（F7）─────────────────────────────
    /**
     * 动态节假日拉取失败 / 数据源尚未发布（空表）/ 报文不合格后的冷却。
     *
     * 6 小时：既不会每次回前台都去打第三方接口（timor / nager 都是免费源，禁不起
     * 高频刷），又能在「国务院上午公布、用户下午打开」这种场景当天就能拿到。
     * 冷却起点（epoch 毫秒）随 `holiday_state.json` 落盘，进程重启也守冷却。
     */
    val HOLIDAY_RETRY_COOLDOWN = 6.hours

    /**
     * 冷启动后多久预热全市场目录。
     *
     * 目录首次要发约 56 页请求；和首屏轮询同时起跑会抢带宽（3s 一轮、每轮
     * 都有 p90 掉队）。等两轮报价落定再打，用户此时也还在看第一屏。
     */
    val CATALOG_WARMUP_DELAY = 5.seconds

    // ── K 线 ──────────────────────────────────────────────
    /** K 线缓存 TTL：分时每分钟才多一根，日线一天才多一根 */
    val KLINE_CACHE_TTL = 30.seconds

    /** 增量日线探测取几根：**2**。`datalen=1` 证不了连续性 */
    const val KLINE_DELTA_PROBE = 2

    /** K 线内存 LRU 上限 */
    const val KLINE_LRU_MAX = 12
}
