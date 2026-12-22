package app.supermarket.store

import app.supermarket.common.HolidayOverlay
import app.supermarket.common.HolidayRules
import app.supermarket.common.Market
import app.supermarket.common.MarketHolidays
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * `holiday_state.json` 的内存形态。
 *
 * @param overlay 已知的动态年份数据（内置 2026–2027 之外的年份）
 * @param lastFailureAt 最近一次拉取失败 / 数据源未发布的时刻（epoch 毫秒）；`null` = 没有失败
 * @param savedAt 最近一次成功写盘的时刻（仅诊断/观测；节假日数据没有 TTL，不靠它过期）
 */
internal data class HolidayState(
    val overlay: HolidayOverlay,
    val lastFailureAt: Long?,
    val savedAt: Long,
)

/**
 * `holiday_state.json` 的编解码（纯函数，零 I/O）。
 *
 * ## Schema（v1）
 *
 * ```json
 * {
 *   "version": 1,
 *   "savedAt": 1797990000000,
 *   "lastFailureAt": 0,
 *   "years": {
 *     "2028": {
 *       "full": { "SH": [20280103, ...], "HK": [...], "US": [...] },
 *       "half": { "HK": [...], "US": [...] }
 *     }
 *   }
 * }
 * ```
 *
 * - 只存 `year > MarketHolidays.lastCoveredYear` 的年份（内置 2026–2027 是基线，不入缓存）；
 * - A 股只存 `"SH"`（SH/SZ 共用一张表，解码时由 [HolidayOverlay.of] 镜像给 SZ）；
 * - `lastFailureAt` 用 `0` 表示「没有失败」（JSON 没有可选 long 的简洁写法），解码时还原成 `null`；
 * - 每个市场-年份数组必须升序去重、真实日期、只含工作日、数量在 [HolidayRules] 区间内；
 *   不满足的**整条丢弃**（半截/污染缓存不会被当成有效数据），其余有效条目照常恢复；
 *   整个文件畸形或 `version` 不符 → 返回 `null`（按「没有缓存」处理，触发重新拉取）。
 */
internal object HolidayStateCodec {

    const val VERSION: Int = 1

    private val MARKET_ORDER: List<Market> = listOf(Market.SH, Market.HK, Market.US)

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    fun encode(overlay: HolidayOverlay, lastFailureAt: Long?, savedAt: Long): String {
        val root = buildJsonObject {
            put("version", VERSION)
            put("savedAt", savedAt)
            put("lastFailureAt", lastFailureAt ?: 0L)
            put("years", buildJsonObject {
                for (year in overlay.years()) {
                    val fullDays = MARKET_ORDER.filter { overlay.covers(it, year) }
                    val halfDays = MARKET_ORDER.filter { overlay.halfDays[it]?.any { k -> k / 10000 == year } == true }
                    put(year.toString(), buildJsonObject {
                        put("full", buildJsonObject {
                            for (market in fullDays) {
                                put(market.name, buildJsonArray {
                                    overlay.fullDays.getValue(market)
                                        .filter { it / 10000 == year }
                                        .forEach { add(JsonPrimitive(it)) }
                                })
                            }
                        })
                        put("half", buildJsonObject {
                            for (market in halfDays) {
                                put(market.name, buildJsonArray {
                                    overlay.halfDays.getValue(market)
                                        .filter { it / 10000 == year }
                                        .forEach { add(JsonPrimitive(it)) }
                                })
                            }
                        })
                    })
                }
            })
        }
        return root.toString()
    }

    fun decode(raw: String): HolidayState? {
        val root = try {
            json.parseToJsonElement(raw)
        } catch (_: Throwable) {
            return null
        } as? JsonObject ?: return null
        if ((root["version"] as? JsonPrimitive)?.intOrNull != VERSION) return null
        val savedAt = (root["savedAt"] as? JsonPrimitive)?.longOrNull ?: return null
        val lastFailureAt = (root["lastFailureAt"] as? JsonPrimitive)?.longOrNull?.takeIf { it > 0 }
        val yearsObj = root["years"] as? JsonObject ?: return null

        val fullByMarket = LinkedHashMap<Market, MutableSet<Int>>()
        val halfByMarket = LinkedHashMap<Market, MutableSet<Int>>()

        for ((yearText, yearEl) in yearsObj) {
            val year = yearText.toIntOrNull() ?: continue
            // 内置基线年份永远以内置表为准：即使缓存里出现也不收
            if (year <= MarketHolidays.lastCoveredYear) continue
            val yearObj = yearEl as? JsonObject ?: continue
            val fullObj = yearObj["full"] as? JsonObject ?: continue
            val yearFull = LinkedHashMap<Market, List<Int>>()
            for ((marketName, arr) in fullObj) {
                val market = marketOf(marketName)?.takeIf { it != Market.SZ } ?: continue
                val keys = parseIntList(arr) ?: continue
                if (HolidayRules.validateFullDays(market, year, keys) != null) continue
                yearFull[market] = keys
            }
            val yearHalf = LinkedHashMap<Market, List<Int>>()
            val halfObj = yearObj["half"] as? JsonObject
            if (halfObj != null) {
                for ((marketName, arr) in halfObj) {
                    val market = marketOf(marketName)?.takeIf { it != Market.SZ } ?: continue
                    val keys = parseIntList(arr) ?: continue
                    val fullKeys = yearFull[market] ?: continue
                    if (HolidayRules.validateHalfDays(market, year, keys, fullKeys) != null) continue
                    yearHalf[market] = keys
                }
            }
            for ((market, keys) in yearFull) fullByMarket.getOrPut(market) { sortedSetOf() }.addAll(keys)
            for ((market, keys) in yearHalf) halfByMarket.getOrPut(market) { sortedSetOf() }.addAll(keys)
        }

        val overlay = HolidayOverlay.of(
            fullDays = fullByMarket.mapValues { it.value.toSortedSet() },
            halfDays = halfByMarket.mapValues { it.value.toSortedSet() },
        )
        return HolidayState(overlay = overlay, lastFailureAt = lastFailureAt, savedAt = savedAt)
    }

    private fun marketOf(name: String): Market? = Market.entries.firstOrNull { it.name == name }

    /** 只接受整数 JSON 数组；含非整数元素整条作废。 */
    private fun parseIntList(el: JsonElement): List<Int>? {
        val arr = el as? JsonArray ?: return null
        val out = ArrayList<Int>(arr.size)
        for (item in arr) {
            val n = (item as? JsonPrimitive)?.intOrNull ?: return null
            out += n
        }
        return out
    }
}