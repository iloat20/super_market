package app.supermarket.store

import app.supermarket.AppConfig
import app.supermarket.common.BEIJING_ZONE
import app.supermarket.common.HolidayOverlay
import app.supermarket.common.HolidayRules
import app.supermarket.common.Market
import app.supermarket.common.MarketHolidays
import app.supermarket.common.NyseHolidays
import app.supermarket.net.HttpGet
import app.supermarket.source.HolidayWire
import app.supermarket.source.HolidayYearParse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.number
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * 节假日日历自动更新的可观测状态（诊断 / 测试用）。
 */
sealed interface HolidayUpdateStatus {
    /** 还没跑过。 */
    data object Idle : HolidayUpdateStatus

    /** 当前与次年所需年份都已覆盖（内置表 / 缓存 / 规则），本次零请求。 */
    data object UpToDate : HolidayUpdateStatus

    /** 本次调用新装入了一些年份的数据。 */
    data class Updated(val years: Set<Int>) : HolidayUpdateStatus

    /** 拉取失败 / 数据源尚未发布 / 报文不合格 / 冷却中；[updatedYears] 是本次仍成功装入的年份（可能为空）。 */
    data class Unavailable(val reason: String, val updatedYears: Set<Int> = emptySet()) : HolidayUpdateStatus
}

/**
 * 节假日日历**自动更新器**（F7：内置表只写到 2027，2028 起自动补）。
 *
 * ## 职责
 *
 * 1. **读缓存**：冷启动首次 [ensureFresh] 时读 `holiday_state.json`，校验合格后
 *    经 [MarketHolidays.installOverlay] 原子装入 overlay（离线可用；不发请求）。
 * 2. **判断缺哪年**：只看「当前北京年」；**12 月额外预取次年**（跨年后第一次打开
 *    即使没网也有 2028 的日历）。内置表已覆盖的年份（≤ [MarketHolidays.lastCoveredYear]）
 *    永不联网、永不被覆盖。
 * 3. **补齐**：
 *    - 美股：走 [NyseHolidays] 本地规则（零网络、离线可用、不受冷却影响）；
 *    - A 股：`timor.tech`（SH/SZ 共用一张表）；
 *    - 港股：`date.nager.at`（含半日市推导，见 [HolidayWire]）。
 * 4. **校验**：报文必须通过 [HolidayRules]（真实工作日、升序去重、数量区间、
 *    半日与全天不重叠）；空表（官方未发布）与畸形/半截报文**绝不写入 overlay、
 *    绝不覆盖已有好数据**。
 * 5. **冷却**：失败 / 未发布 / 不合格 → 记 `lastFailureAt`（随缓存落盘，进程重启
 *    也生效），[AppConfig.HOLIDAY_RETRY_COOLDOWN]（6h）内不再打接口；冷却过后
 *    只重试仍缺的「年份 × 市场」。
 * 6. **生效**：成功安装新 overlay 时回调 [onOverlayInstalled]（生产 = `PollingEngine.reschedule()`，
 *    只重算休市定时器、**不产生任何报价请求**）；UI 侧另外通过
 *    [MarketHolidays.revision] 立刻重判时段角标。
 *
 * ## 降级
 *
 * 任何失败都不抛给调用方（除协程取消）：未知年份的日期继续按交易日处理（与内置表
 * 过期前的旧行为一致），不会卡启动、不会崩、不阻塞主线程（网络/磁盘 IO 在 IO 调度器，
 * 解析只有几 KB）。当前年份数据未发布（例如 2028 年的 `{"holiday":{}}`）同样走冷却重试。
 *
 * ## 单飞
 *
 * [ensureFresh] 由 [Mutex] 串行：冷启动 init 与回前台 ON_START 几乎同时触发时，
 * 后到者在锁上排队，进来时发现已覆盖 / 冷却中 → 零额外请求、零额外写盘。
 *
 * @param store 持久化存储（生产是 `JsonFileStore(holiday_state.json)`，键 [STORAGE_KEY]）
 * @param clock 伪时钟注入（年份判定 / 冷却判定），默认系统时钟
 * @param onOverlayInstalled overlay 真正被替换时的回调（在调用者协程里同步执行，需轻量）
 */
class HolidayRepository(
    private val http: HttpGet,
    private val store: KeyValueStore,
    private val clock: Clock = Clock.System,
    private val onOverlayInstalled: () -> Unit = {},
) {

    private val mutex = Mutex()
    private var bootstrapped = false
    private var lastFailureAt: Long? = null

    private val _status = MutableStateFlow<HolidayUpdateStatus>(HolidayUpdateStatus.Idle)
    val status: StateFlow<HolidayUpdateStatus> = _status.asStateFlow()

    private data class YearTables(val full: Set<Int>, val half: Set<Int>)

    /**
     * 确保需要的年份已尽量补齐（单飞；可从 `viewModelScope` 直接调，非阻塞其余逻辑）。
     *
     * @param force 跳过失败冷却（调试 / 测试用；不会重拉已覆盖的市场-年份）
     */
    suspend fun ensureFresh(force: Boolean = false) {
        mutex.withLock { ensureFreshLocked(force) }
    }

    private suspend fun ensureFreshLocked(force: Boolean) {
        bootstrapLocked()
        val now = clock.now()
        val nowMs = now.toEpochMilliseconds()
        val targets = targetYears(now)

        // 本次调用接受（校验通过）的新数据：year -> market -> 表
        val accepted = LinkedHashMap<Int, LinkedHashMap<Market, YearTables>>()
        fun accept(year: Int, market: Market, tables: YearTables) {
            accepted.getOrPut(year) { LinkedHashMap() }[market] = tables
        }

        // ① 美股：NYSE 规则本地算，零网络、离线可用（不受冷却影响）
        for (year in targets) {
            if (year <= MarketHolidays.lastCoveredYear) continue
            if (MarketHolidays.overlay.covers(Market.US, year)) continue
            val full = NyseHolidays.fullDays(year)
            val half = NyseHolidays.halfDays(year, full)
            val fullList = full.toList()
            val halfList = half.toList()
            if (HolidayRules.validateFullDays(Market.US, year, fullList) == null &&
                HolidayRules.validateHalfDays(Market.US, year, halfList, fullList) == null
            ) {
                accept(year, Market.US, YearTables(full, half))
            }
        }

        // ② 还缺的「年份 × 联网市场」
        val needs = ArrayList<Pair<Int, Market>>()
        for (year in targets.sorted()) {
            if (year <= MarketHolidays.lastCoveredYear) continue
            if (!MarketHolidays.overlay.covers(Market.SH, year)) needs += year to Market.SH
            if (!MarketHolidays.overlay.covers(Market.HK, year)) needs += year to Market.HK
        }

        val failureAt = lastFailureAt
        val cooling = needs.isNotEmpty() && !force && failureAt != null &&
            nowMs - failureAt in 0 until AppConfig.HOLIDAY_RETRY_COOLDOWN.inWholeMilliseconds

        val failures = mutableListOf<String>()
        if (needs.isNotEmpty() && !cooling) {
            for ((year, market) in needs) {
                when (val parsed = fetch(market, year)) {
                    is HolidayYearParse.Ok -> accept(year, market, YearTables(parsed.full, parsed.half))
                    HolidayYearParse.NotPublished -> failures += "${market.name} $year 数据源尚未发布"
                    is HolidayYearParse.Invalid -> failures += "${market.name} $year ${parsed.reason}"
                }
            }
        }

        // ③ 原子安装 overlay + 落盘
        var overlayChanged = false
        if (accepted.isNotEmpty()) {
            var next = MarketHolidays.overlay
            for ((year, byMarket) in accepted) {
                for ((market, tables) in byMarket) {
                    next = next.withMarketYear(market, year, tables.full, tables.half)
                }
            }
            overlayChanged = MarketHolidays.installOverlay(next)
            // 休市定时器可能正睡在「旧日历的下一个窗口」上：让它重算（只改等待，不发请求）
            if (overlayChanged) onOverlayInstalled()
        }

        val newFailureAt: Long? = when {
            needs.isEmpty() -> null
            cooling -> failureAt
            failures.isNotEmpty() -> nowMs
            else -> null
        }
        val failureChanged = newFailureAt != lastFailureAt
        lastFailureAt = newFailureAt
        if (overlayChanged || failureChanged) persist(nowMs)

        val updatedYears: Set<Int> = accepted.keys.toSortedSet()
        _status.value = when {
            cooling -> HolidayUpdateStatus.Unavailable("节假日拉取冷却中", updatedYears)
            failures.isNotEmpty() -> HolidayUpdateStatus.Unavailable(failures.joinToString("；"), updatedYears)
            updatedYears.isNotEmpty() -> HolidayUpdateStatus.Updated(updatedYears)
            else -> HolidayUpdateStatus.UpToDate
        }
    }

    // ==================== 拉取 ====================

    private suspend fun fetch(market: Market, year: Int): HolidayYearParse {
        val uri = when (market) {
            Market.SH -> HolidayWire.timorYearUri(year)
            Market.HK -> HolidayWire.nagerHolidaysUri(year)
            Market.SZ, Market.US -> return HolidayYearParse.Invalid("不支持联网拉取 $market")
        }
        val res = try {
            http.get(uri, emptyMap())
        } catch (e: CancellationException) {
            throw e // 取消不算失败：不设冷却、不写缓存（与 PollingEngine / SymbolDirectory 同约定）
        } catch (e: Exception) {
            return HolidayYearParse.Invalid("网络异常：${e.message ?: e.javaClass.simpleName}")
        }
        if (!res.isOk) return HolidayYearParse.Invalid(res.failureLabel)
        val text = res.body.toString(Charsets.UTF_8)
        return when (market) {
            Market.SH -> HolidayWire.parseTimorA(year, text)
            Market.HK -> HolidayWire.parseNagerHk(year, text)
            Market.SZ, Market.US -> HolidayYearParse.Invalid("不支持联网拉取 $market")
        }
    }

    // ==================== 缓存 ====================

    private suspend fun bootstrapLocked() {
        if (bootstrapped) return
        bootstrapped = true
        val state = readState() ?: return
        lastFailureAt = state.lastFailureAt
        if (!state.overlay.isEmpty && MarketHolidays.installOverlay(state.overlay)) {
            // 缓存里的 overlay 也可能晚于引擎启动落装：同样叫醒引擎重算定时器
            onOverlayInstalled()
        }
    }

    private suspend fun readState(): HolidayState? {
        val raw = try {
            store.read(STORAGE_KEY)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            return null // 读缓存失败 ≠ 没有缓存：按没有处理，继续走网络/规则
        } ?: return null
        return try {
            HolidayStateCodec.decode(raw)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }
    }

    private suspend fun persist(nowMs: Long) {
        val payload = HolidayStateCodec.encode(MarketHolidays.overlay, lastFailureAt, nowMs)
        try {
            store.write(STORAGE_KEY, payload)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // 写盘失败：内存 overlay 已经生效，不崩；下次写入/冷启动再试
        }
    }

    companion object {
        /** `holiday_state.json` 里的键（带版本号；与 `user_state.json` 物理隔离）。 */
        const val STORAGE_KEY: String = "holiday_state.v1"

        /** 需要确保覆盖的年份：当前北京年；12 月额外预取次年。 */
        internal fun targetYears(now: Instant): Set<Int> {
            val local = now.toLocalDateTime(BEIJING_ZONE)
            return if (local.month.number == 12) {
                setOf(local.year, local.year + 1)
            } else {
                setOf(local.year)
            }
        }
    }
}