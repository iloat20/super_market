package app.supermarket.common

/**
 * 动态节假日覆盖表（overlay）：内置基线（2026–2027，[MarketHolidays.byMarket]）
 * 之外的年份（2028+）由自动更新拉取/计算后装入这里。
 *
 * 三条纪律：
 *
 * 1. **不可变**。构造后不再改；[MarketHolidays] 用 `@Volatile` 引用整体原子替换
 *    （写侧 `installOverlay`，读侧无锁读一次引用）。查询是纯读、无锁，任意线程安全。
 * 2. **只收内置表未覆盖的年份**（`year > MarketHolidays.lastCoveredYear`）。
 *    2026/2027 是已核验基线（官方通知逐条抄录），动态数据一律不许盖它——
 *    构造时就把那两年的键过滤掉，从结构上杜绝「第三方数据把核验过的基线改坏」。
 * 3. **A 股 SH/SZ 共用同一个 Set 实例**（与内置表同一条编码决定）；未知市场
 *    在 [Market.fromRegion] 阶段就落回 SH，口径一致。
 *
 * @see HolidayRules 报文进入这里之前的数量 / 日期 / 重叠校验
 */
class HolidayOverlay private constructor(
    fullDays: Map<Market, Set<Int>>,
    halfDays: Map<Market, Set<Int>>,
) {

    /** 全天休市（键 `20280103`，只含工作日）。不可变。 */
    val fullDays: Map<Market, Set<Int>> = fullDays

    /** 半日市（键同上）。不可变。 */
    val halfDays: Map<Market, Set<Int>> = halfDays

    val isEmpty: Boolean get() = fullDays.isEmpty() && halfDays.isEmpty()

    /** 键 `20280103` 在 [market] 是否全天休市（只查 overlay，不含内置表）。 */
    fun isClosedOn(key: Int, market: Market): Boolean = fullDays[market]?.contains(key) == true

    /** 键 `20280103` 在 [market] 是否半日市（只查 overlay）。 */
    fun isHalfDayOn(key: Int, market: Market): Boolean = halfDays[market]?.contains(key) == true

    /**
     * overlay 是否已有 [market] 在 [year] 年的**全天休市**数据。
     * 自动更新用它判断「这一年还要不要联网拉」；半日市不单独算覆盖（永远跟着全天表走）。
     */
    fun covers(market: Market, year: Int): Boolean =
        fullDays[market]?.any { it / 10000 == year } == true

    /** 三个市场（SH / HK / US）当年都有全天数据 = 该年完整覆盖。 */
    fun coversYear(year: Int): Boolean =
        covers(Market.SH, year) && covers(Market.HK, year) && covers(Market.US, year)

    /** overlay 里出现过的年份（升序）。 */
    fun years(): Set<Int> =
        fullDays.values.asSequence().flatten().map { it / 10000 }.toSortedSet()

    /**
     * 用新的市场-年份表替换 overlay 中的数据（其余年份/市场原样保留），返回**新实例**。
     *
     * SH / SZ 视为同一张表（`SH` 或 `SZ` 都会写到两张表、共用同一个 Set 实例）。
     * 新表为空时清掉该市场该年的旧数据（调用方只传校验通过的表）。
     */
    fun withMarketYear(market: Market, year: Int, full: Set<Int>, half: Set<Int>): HolidayOverlay {
        val nextFull = fullDays.toMutableMap()
        val nextHalf = halfDays.toMutableMap()

        fun replaceIn(map: MutableMap<Market, Set<Int>>, m: Market, days: Set<Int>) {
            val merged = (map[m].orEmpty().filter { it / 10000 != year } + days).toSortedSet()
            if (merged.isEmpty()) map.remove(m) else map[m] = merged
        }

        when (market) {
            Market.SH, Market.SZ -> {
                replaceIn(nextFull, Market.SH, full)
                replaceIn(nextHalf, Market.SH, half)
                val sharedFull = nextFull[Market.SH]
                val sharedHalf = nextHalf[Market.SH]
                if (sharedFull == null) nextFull.remove(Market.SZ) else nextFull[Market.SZ] = sharedFull
                if (sharedHalf == null) nextHalf.remove(Market.SZ) else nextHalf[Market.SZ] = sharedHalf
            }

            else -> {
                replaceIn(nextFull, market, full)
                replaceIn(nextHalf, market, half)
            }
        }
        return of(nextFull, nextHalf)
    }

    override fun equals(other: Any?): Boolean =
        other is HolidayOverlay && fullDays == other.fullDays && halfDays == other.halfDays

    override fun hashCode(): Int = 31 * fullDays.hashCode() + halfDays.hashCode()

    override fun toString(): String =
        "HolidayOverlay(full=${fullDays.mapValues { it.value.size }}, half=${halfDays.mapValues { it.value.size }})"

    companion object {

        val EMPTY: HolidayOverlay = HolidayOverlay(emptyMap(), emptyMap())

        /**
         * 构造 overlay（规范化：只保留内置表之外的年份、升序去重、SH/SZ 共享实例）。
         *
         * **不做校验**——数量下限 / 周末 / 重叠等由 [HolidayRules] 在进入这里之前把关；
         * 这里只做结构性规范化，避免脏键悄悄影响内置年份。
         */
        fun of(
            fullDays: Map<Market, Set<Int>> = emptyMap(),
            halfDays: Map<Market, Set<Int>> = emptyMap(),
        ): HolidayOverlay {
            fun normalize(src: Map<Market, Set<Int>>): Map<Market, Set<Int>> {
                val out = LinkedHashMap<Market, Set<Int>>()
                for ((market, keys) in src) {
                    val kept = keys
                        .filter { it / 10000 > MarketHolidays.lastCoveredYear }
                        .toSortedSet()
                    if (kept.isNotEmpty()) out[market] = kept
                }
                // A 股一张表：SH 为主，只有 SZ 时也认；两者指向同一个实例
                val shares = out[Market.SH] ?: out[Market.SZ]
                if (shares != null) {
                    out[Market.SH] = shares
                    out[Market.SZ] = shares
                }
                return out
            }

            val full = normalize(fullDays)
            val half = normalize(halfDays)
            return if (full.isEmpty() && half.isEmpty()) EMPTY else HolidayOverlay(full, half)
        }
    }
}