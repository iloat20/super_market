package app.supermarket.common

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.datetime.LocalDate
import kotlinx.datetime.number

/**
 * 交易所休市日历（纯数据：零 I/O、零外部接口）。
 *
 * 为什么要有它：[MarketSession] 只判「工作日 + 时段」不够——春节、国庆这类
 * **工作日但交易所休市**的日子会显示成「交易中」，用户打开 App 第一眼看到的
 * 就是错话。交易日历算不出来（A 股调休由国务院逐年拍板、港股佛诞跟农历），
 * 只能抄表；一张表 80 来条，每年补一次。
 *
 * 数据来源（2026-11-07 抄录自 Flutter `config/market_holidays.dart`，改表前先对一遍原文）：
 *
 * | 市场 | 依据 |
 * | --- | --- |
 * | A 股 | 上证公告〔2025〕45 号《关于上海证券交易所 2026 年部分节假日休市安排的通知》 |
 * | A 股 2027 | 国办发明电〔2026〕10 号放假安排推导；交易所正式通知一般 12 月发布，届时应复核 |
 * | 港股 | 港交所《2026 年香港证券市场假期》通告（cc_SEHK_CT_075_2025）及 2027 年假期表 |
 * | 美股 | NYSE《Holidays & Trading Hours》2026 / 2027 |
 *
 * 三条编码决定，都是踩过坑才这么定的：
 *
 * 1. **键是 `20260217` 这样的整数，不是日期对象**。整数键只看年月日，
 *    而带时分秒的时间值与「零点」并不相等，直接查表会**静默漏掉**。
 *    整数键把这类错误从「运行时偶发」变成「不会发生」。
 * 2. **只收周一到周五**。周末由 [MarketSession] 先判掉；表里塞周末既没用，
 *    又给「抄错一天」多开一扇门。[MarketHolidaysTest] 有一条不变量守它。
 * 3. **A 股一张表覆盖 SH/SZ**。沪深两市休市安排逐字相同，分两处存只会让
 *    两份数据各自漂移——[byMarket] 里 SH/SZ 是**同一个 Set 实例**。
 *    未知市场（老报文没有 `r` 字段）也落回这张表，与 [TradingDay] 的口径一致。
 *
 * 维护：加完新一年的数据，**必须**同步改 [lastCoveredYear]。有一条测试会在
 * 过期后变红——那是提醒，不是误报。
 *
 * ## 自动更新（2026-12-22 起，F7）
 *
 * 内置表（2026–2027）仍是**已核验基线与离线兜底**，永远不被动态数据覆盖；
 * 超出的年份（`year > lastCoveredYear`）由 `HolidayRepository` 在启动/回前台时
 * 非阻塞拉取（A 股 Timor / 港股 Nager / 美股 NYSE 规则），校验合格后经
 * [installOverlay] 以 [HolidayOverlay] **不可变快照 + @Volatile 原子替换**装进
 * [overlay]；查询（[isClosedOn] / [isHalfDayOn]）先查内置表再查 overlay，读侧无锁。
 * 每次替换会递增 [revision]（[StateFlow]），UI 的时段角标与引擎的休市定时器据此
 * 立刻重判；[coversYear] 把内置覆盖与 overlay 覆盖合起来算「这一年是否已知」。
 * 数据校验（周末 / 非法日期 / 升降序去重 / 数量区间 / 半日与全天不重叠）见 [HolidayRules]。
 */
object MarketHolidays {

    // ── 全天休市 ─────────────────────────────────────────────
    // 只列周一到周五：下面注释里的休市区间是交易所原文（含周末），但表里
    // 故意不写周末——周末由 MarketSession 先判掉。

    /** 沪深共用的 A 股表（SH/SZ 拿的是**同一实例**）。 */
    private val aShareDays: Set<Int> = setOf(
        // ── 2026（上证公告〔2025〕45 号）──
        // 元旦：1/1（四）–1/3（六）
        20260101, 20260102,
        // 春节：2/15（日）–2/23（一）
        20260216, 20260217, 20260218, 20260219, 20260220, 20260223,
        // 清明：4/4（六）–4/6（一）
        20260406,
        // 劳动节：5/1（五）–5/5（二）
        20260501, 20260504, 20260505,
        // 端午：6/19（五）–6/21（日）
        20260619,
        // 中秋：9/25（五）–9/27（日）
        20260925,
        // 国庆：10/1（四）–10/7（三）
        20261001, 20261002, 20261005, 20261006, 20261007,

        // ── 2027（国办发明电〔2026〕10 号；待交易所通知复核）──
        // 元旦：1/1（五）–1/3（日）
        20270101,
        // 春节：2/5（五，除夕）–2/13（六）
        20270205, 20270208, 20270209, 20270210, 20270211, 20270212,
        // 清明：4/3（六）–4/5（一）
        20270405,
        // 劳动节：5/1（六）–5/5（三）
        20270503, 20270504, 20270505,
        // 端午：6/9（三）
        20270609,
        // 中秋：9/15（三）
        20270915,
        // 国庆：10/1（五）–10/7（四）
        20271001, 20271004, 20271005, 20271006, 20271007,
    )

    private val hkDays: Set<Int> = setOf(
        // ── 2026（港交所 2026 年市场假期通告）──
        20260101, // 一月一日
        20260217, 20260218, 20260219, // 农历年初一至初三
        20260403, // 耶稣受难节
        20260406, // 清明节翌日
        20260407, // 复活节星期一翌日
        20260501, // 劳动节
        20260525, // 佛诞翌日
        20260619, // 端午节
        20260701, // 香港特区成立纪念日
        20261001, // 国庆日
        20261019, // 重阳节翌日
        20261225, // 圣诞节
        // ── 2027 ──
        20270101, // 一月一日
        20270208, 20270209, // 农历年初三、初四（初一、初二落在周末）
        20270326, // 耶稣受难节
        20270329, // 复活节星期一
        20270405, // 清明节
        20270513, // 佛诞
        20270609, // 端午节
        20270701, // 香港特区成立纪念日
        20270916, // 中秋节翌日
        20271001, // 国庆日
        20271008, // 重阳节
        20271227, // 圣诞节翌日（12/25 为周六）
    )

    private val usDays: Set<Int> = setOf(
        // ── 2026（NYSE Holidays & Trading Hours）──
        20260101, // New Year's Day
        20260119, // Martin Luther King, Jr. Day
        20260216, // Washington's Birthday
        20260403, // Good Friday
        20260525, // Memorial Day
        20260619, // Juneteenth
        20260703, // Independence Day（7/4 周六，提前到周五）
        20260907, // Labor Day
        20261126, // Thanksgiving
        20261225, // Christmas
        // ── 2027 ──
        20270101, // New Year's Day
        20270118, // Martin Luther King, Jr. Day
        20270215, // Washington's Birthday
        20270326, // Good Friday
        20270531, // Memorial Day
        20270618, // Juneteenth（6/19 周六，提前到周五）
        20270705, // Independence Day（7/4 周日，顺延到周一）
        20270906, // Labor Day
        20271125, // Thanksgiving
        20271224, // Christmas（12/25 周六，提前到周五）
    )

    // ── 半日市 ─────────────────────────────────────────────
    // 只有早市，下午不开。这张表只回答「哪一天」，收盘时刻由 MarketSession
    // 按市场给常量（港股含收市竞价到 12:10，美股 13:00 ET）——两地各自的
    // 规则都是固定的，没必要在数据里重复一遍。

    private val hkHalfDays: Set<Int> = setOf(
        20260216, // 农历新年前夕
        20261224, // 圣诞节前夕
        20261231, // 新年前夕
        20270205, // 农历新年前夕
        20271224, // 圣诞节前夕
        20271231, // 新年前夕
    )

    private val usHalfDays: Set<Int> = setOf(
        20261127, // 感恩节次日
        20261224, // 平安夜
        20271126, // 感恩节次日
    )

    /** 全天休市。SH/SZ 映射到**同一个** Set 实例（见类注释第 3 条）。 */
    val byMarket: Map<Market, Set<Int>> = mapOf(
        Market.SH to aShareDays,
        Market.SZ to aShareDays,
        Market.HK to hkDays,
        Market.US to usDays,
    )

    /** 半日市。A 股没有半日市，所以 SH/SZ 不在这张表里（查不到 = 全天开市）。 */
    val halfDays: Map<Market, Set<Int>> = mapOf(
        Market.HK to hkHalfDays,
        Market.US to usHalfDays,
    )

    /**
     * 表覆盖到的最后一年。
     *
     * 加完新一年的数据必须同步改这里：[MarketHolidaysTest] 有一条「日历覆盖缺口」
     * 的断言 —— 内置表只写到这里，再往后的年份必须由动态 overlay 兜住
     * （[coversYear] / [HolidayRepository]），否则会静默退回「节假日显示交易中」。
     */
    const val lastCoveredYear: Int = 2027

    // ── 动态 overlay（内置表之外的年份）──────────────────────

    /** 当前动态覆盖表的不可变快照；只由 [installOverlay] / [resetOverlay] 原子替换。 */
    @Volatile
    private var dynamicOverlay: HolidayOverlay = HolidayOverlay.EMPTY

    private val _revision = MutableStateFlow(0)

    /**
     * overlay 版本号：每次真正替换（或复位）[overlay] 就 +1。
     *
     * 用途：UI 的 `rememberSession` / `rememberSessionsByRegion` 订阅它，overlay 一变
     * 立刻重判时段角标；引擎由仓库回调 [app.supermarket.feed.PollingEngine.reschedule]
     * 重算休市定时器。数值本身没有含义，只当单调计数器用。
     */
    val revision: StateFlow<Int> = _revision.asStateFlow()

    /** 当前动态覆盖表（不可变；读一次引用即可，无需加锁）。 */
    val overlay: HolidayOverlay get() = dynamicOverlay

    /**
     * 原子安装一份新的 overlay。与当前值相等时不替换、不递增版本、返回 false。
     *
     * @return 是否真的替换了
     */
    fun installOverlay(next: HolidayOverlay): Boolean {
        if (next == dynamicOverlay) return false
        dynamicOverlay = next
        _revision.update { it + 1 }
        return true
    }

    /** 清空 overlay（测试隔离用；也让「退回内置表」成为显式动作）。 */
    fun resetOverlay() {
        dynamicOverlay = HolidayOverlay.EMPTY
        _revision.update { it + 1 }
    }

    /** 日期 → 表键（`20260217`）。只看年月日。 */
    fun keyOf(date: LocalDate): Int =
        date.year * 10000 + date.month.number * 100 + date.day

    /** 表键（`20260217`）→ 日期。非法键（如 `20260230`）直接抛，测试靠它兜编码错位。 */
    fun dateOf(key: Int): LocalDate =
        LocalDate(key / 10000, key % 10000 / 100, key % 100)

    /**
     * [date] 在 [market] 市场是否全天休市。SH/SZ 共用一张 A 股表。
     * 先查内置基线（2026–2027），再查动态 overlay（2028+，键在构造时已按年份隔离）。
     */
    fun isClosedOn(date: LocalDate, market: Market): Boolean {
        val key = keyOf(date)
        if (key in byMarket.getValue(market)) return true
        return dynamicOverlay.isClosedOn(key, market)
    }

    /** [date] 在 [market] 市场是否半日市（只有早市）。内置表优先，其次动态 overlay。 */
    fun isHalfDayOn(date: LocalDate, market: Market): Boolean {
        val key = keyOf(date)
        if (halfDays[market]?.contains(key) == true) return true
        return dynamicOverlay.isHalfDayOn(key, market)
    }

    /** **内置基线**是否覆盖到 [year] 年（与自动更新无关的确定性口径）。 */
    fun builtInCoversYear(year: Int): Boolean = year <= lastCoveredYear

    /**
     * 这一天历是否「已知」覆盖到 [year] 年：内置基线覆盖，或动态 overlay 里
     * SH / HK / US 三个市场当年都有全天数据。为 false 时，未知日期按交易日降级。
     */
    fun coversYear(year: Int): Boolean = year <= lastCoveredYear || dynamicOverlay.coversYear(year)
}
