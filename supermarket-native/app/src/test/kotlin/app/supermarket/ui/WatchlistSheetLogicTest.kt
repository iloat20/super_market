package app.supermarket.ui

import app.supermarket.model.StockConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 订阅管理的纯规则。重点不是「能加能删」，而是四条曾经出过事的边界：
 * 远端结果串词、同票不同名重复、上限 30、至少留 1。
 */
class WatchlistSheetLogicTest {

    private val moutai = StockConfig("600519", "贵州茅台", "SH")
    private val pufa = StockConfig("600000", "浦发银行", "SH")
    private val cmb = StockConfig("600036", "招商银行", "SH")
    private val aapl = StockConfig("AAPL", "苹果", "US")

    @Test
    fun `remote results are dropped when they answer a previous query`() {
        val merged = WatchlistSheetLogic.merge(
            query = "6000",
            local = emptyList(),
            remote = listOf(pufa),
            remoteFor = "600",
        )
        assertTrue(merged.isEmpty())
    }

    @Test
    fun `local first then remote, deduped by key`() {
        val merged = WatchlistSheetLogic.merge(
            query = "600",
            local = listOf(moutai, pufa),
            remote = listOf(pufa.copy(name = "浦发银行A"), cmb),
            remoteFor = "600",
        )
        assertEquals(listOf(moutai.key, pufa.key, cmb.key), merged.map { it.key })
    }

    @Test
    fun `merged results are capped at 12`() {
        val local = (1..20).map { StockConfig("6000%02d".format(it), "股$it", "SH") }
        val merged = WatchlistSheetLogic.merge("600", local, emptyList(), "600")
        assertEquals(WatchlistSheetLogic.MAX_RESULTS, merged.size)
    }

    @Test
    fun `empty query never returns anything`() {
        val merged = WatchlistSheetLogic.merge("  ", listOf(moutai), listOf(pufa), "600")
        assertTrue(merged.isEmpty())
    }

    @Test
    fun `add by code is offered only for a valid code not already in results`() {
        assertTrue(WatchlistSheetLogic.canAddByCode("600519", listOf(pufa)))
        assertFalse(WatchlistSheetLogic.canAddByCode("600519", listOf(moutai)))
        assertFalse(WatchlistSheetLogic.canAddByCode("6005", listOf(pufa)))
        // 美股字母代码合法但推不出交易所：手输入口不出现，只能走搜索
        assertFalse(WatchlistSheetLogic.canAddByCode("AAPL", emptyList()))
    }

    @Test
    fun `same key with a different name is still a duplicate`() {
        val renamed = moutai.copy(name = "贵州茅台酒")
        val edit = WatchlistSheetLogic.add(listOf(moutai), renamed)
        assertTrue(edit is WatchlistEdit.Rejected)
    }

    @Test
    fun `quota blocks the 31st stock`() {
        val draft = (1..30).map { StockConfig("6000%02d".format(it), "股$it", "SH") }
        assertTrue(WatchlistSheetLogic.add(draft, aapl) is WatchlistEdit.Rejected)
        assertEquals(30, draft.size)
    }

    @Test
    fun `remove keeps at least one stock`() {
        assertTrue(WatchlistSheetLogic.remove(listOf(moutai), moutai) is WatchlistEdit.Rejected)
        val removed = WatchlistSheetLogic.remove(listOf(moutai, pufa), pufa)
        assertTrue(removed is WatchlistEdit.Removed)
        assertEquals(listOf(moutai.key), (removed as WatchlistEdit.Removed).stocks.map { it.key })
    }

    @Test
    fun `move reorders to the final index and clamps out-of-range targets`() {
        val list = listOf(moutai, pufa, cmb)
        assertEquals(
            listOf(pufa.key, moutai.key, cmb.key),
            WatchlistSheetLogic.move(list, 0, 1).map { it.key },
        )
        assertEquals(
            listOf(cmb.key, moutai.key, pufa.key),
            WatchlistSheetLogic.move(list, 2, 0).map { it.key },
        )
        // 目标越过末尾 → 夹到末尾；负数 → 夹到开头
        assertEquals(
            listOf(pufa.key, cmb.key, moutai.key),
            WatchlistSheetLogic.move(list, 0, 99).map { it.key },
        )
        assertEquals(
            listOf(cmb.key, moutai.key, pufa.key),
            WatchlistSheetLogic.move(list, 2, -5).map { it.key },
        )
    }

    @Test
    fun `move is a no-op returning the same instance for invalid or in-place moves`() {
        val list = listOf(moutai, pufa, cmb)
        assertTrue(WatchlistSheetLogic.move(list, 0, 0) === list)
        assertTrue(WatchlistSheetLogic.move(list, -1, 1) === list)
        assertTrue(WatchlistSheetLogic.move(list, 3, 0) === list)
        val single = listOf(moutai)
        assertTrue(WatchlistSheetLogic.move(single, 0, 0) === single)
        val empty = emptyList<StockConfig>()
        assertTrue(WatchlistSheetLogic.move(empty, 0, 1) === empty)
    }

    @Test
    fun `hand typed code maps to market, unsupported codes give null`() {
        assertEquals("SH", WatchlistSheetLogic.addByCode("600519")?.region)
        assertEquals("SZ", WatchlistSheetLogic.addByCode("000001")?.region)
        assertEquals("HK", WatchlistSheetLogic.addByCode("00700")?.region)
        assertNull(WatchlistSheetLogic.addByCode("AAPL")) // 美股必须带交易所，只能搜
        assertNull(WatchlistSheetLogic.addByCode("830799")) // 北交所
        assertNull(WatchlistSheetLogic.addByCode("200011")) // 深 B
        assertNull(WatchlistSheetLogic.addByCode("6005"))
    }
}
