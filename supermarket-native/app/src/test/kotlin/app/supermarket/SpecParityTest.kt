package app.supermarket

import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import app.supermarket.common.QuoteFreshness
import app.supermarket.glass.GlassMembrane
import app.supermarket.glass.GlassPalette
import app.supermarket.glass.GlassRadius
import java.io.File
import org.junit.Test
import org.junit.Assert.assertEquals

/**
 * `docs/SPEC.md` 的可执行部分：表格里的每个 token 都必须等于代码里的真值。
 *
 * 为什么值得写：迁移期 SPEC 是唯一的「照抄依据」，但它是一份 Markdown——
 * 代码改了、文档忘了改，就变成两份互相矛盾的规格。这里把文档表格解析出来
 * 和编译期常量逐条比对，**任一侧漂移都会红**，而且报错直接指出是哪一条。
 *
 * 加令牌的流程：代码里加常量 → SPEC.md 表格加一行 → 本文件 `expected` 里加一条。
 * 三步缺一步就失败（`expected` 少写会报「文档里有代码不认识」）。
 */
class SpecParityTest {

    private val specFile: File = sequenceOf(
        File("docs/SPEC.md"),
        File("../docs/SPEC.md"),
        File("../../docs/SPEC.md"),
    ).firstOrNull { it.isFile } ?: error("找不到 docs/SPEC.md（工作目录 ${File(".").absolutePath}）")

    /** 文档表格 → Map（纯函数，便于给守卫本身写测试） */
    private fun parseTokens(lines: List<String>): Map<String, String> {
        val begin = lines.indexOfFirst { it.contains("<!-- spec-tokens:begin -->") }
        val end = lines.indexOfFirst { it.contains("<!-- spec-tokens:end -->") }
        spec(begin >= 0 && end > begin, "SPEC.md 缺少 spec-tokens 标记块")

        val out = LinkedHashMap<String, String>()
        for (line in lines.subList(begin + 1, end)) {
            val trimmed = line.trim()
            if (!trimmed.startsWith("|")) continue
            val cells = trimmed.trim('|').split('|').map { it.trim() }
            if (cells.size < 2) continue
            val key = cells[0]
            val value = cells[1]
            // 跳过表头与分隔行
            if (key == "key" || key.all { it == '-' }) continue
            spec(key.isNotBlank() && value.isNotBlank(), "SPEC 行格式错误：$line")
            val previous = out.put(key, value)
            spec(previous == null, "SPEC 里 $key 重复出现")
        }
        return out
    }

    /** 两份 token 表的差异描述；空列表 = 一致。 */
    private fun diff(
        documented: Map<String, String>,
        expected: Map<String, String>,
    ): List<String> {
        val problems = mutableListOf<String>()
        (documented.keys - expected.keys).forEach { problems += "文档有、代码不认识：$it" }
        (expected.keys - documented.keys).forEach { problems += "代码有、文档没写：$it" }
        expected.keys.filter { it in documented && documented[it] != expected[it] }.forEach {
            problems += "$it：文档=${documented[it]} / 代码=${expected[it]}"
        }
        return problems
    }

    /** JUnit 的 assertTrue 是 (message, condition)，读起来别扭；统一成 (condition, message) */
    private fun spec(condition: Boolean, message: String) {
        if (!condition) throw AssertionError(message)
    }

    private fun color(c: androidx.compose.ui.graphics.Color): String =
        "%08X".format(c.toArgb())

    private fun dp(d: androidx.compose.ui.unit.Dp): String = d.value.toInt().toString()

    private fun ms(millis: Long): String = millis.toString()

    @Test
    fun specTokensMatchCode() {
        // key → 代码真值（字符串形式，与文档写法一致）
        val expected = linkedMapOf(
            "glass.palette.ink" to color(GlassPalette.ink),
            "glass.palette.inkSoft" to color(GlassPalette.inkSoft),
            "glass.palette.up" to color(GlassPalette.up),
            "glass.palette.down" to color(GlassPalette.down),
            "glass.palette.flat" to color(GlassPalette.flat),
            "glass.palette.stroke" to color(GlassPalette.stroke),
            "glass.palette.strokeSoft" to color(GlassPalette.strokeSoft),
            "glass.palette.shadow" to color(GlassPalette.shadow),
            "glass.palette.shadowSoft" to color(GlassPalette.shadowSoft),
            "glass.palette.action" to color(GlassPalette.action),
            "glass.palette.background" to color(GlassPalette.background),
            "glass.radius.card" to dp(GlassRadius.Card),
            "glass.radius.sheet" to dp(GlassRadius.Sheet),
            "glass.radius.watchlist" to dp(GlassRadius.Watchlist),
            "glass.membrane.card" to GlassMembrane.CARD.toString(),
            "glass.membrane.sheet" to GlassMembrane.SHEET.toString(),
            "config.maxStocks" to AppConfig.PUBLIC_SOURCE_MAX_STOCKS.toString(),
            "config.pollIntervalMs" to ms(AppConfig.POLL_INTERVAL.inWholeMilliseconds),
            "config.pollFailoverAfter" to AppConfig.POLL_FAILOVER_AFTER.toString(),
            "config.pollBackoffMaxMs" to ms(AppConfig.POLL_BACKOFF_MAX.inWholeMilliseconds),
            "config.pollSettleAfterCloseMs" to ms(AppConfig.POLL_SETTLE_AFTER_CLOSE.inWholeMilliseconds),
            "config.restTimeoutMs" to ms(AppConfig.REST_TIMEOUT.inWholeMilliseconds),
            "config.maxRawBytes" to AppConfig.MAX_RAW_BYTES.toString(),
            "config.httpIdleTimeoutMs" to ms(AppConfig.HTTP_IDLE_TIMEOUT.inWholeMilliseconds),
            "config.httpMaxPerHost" to AppConfig.HTTP_MAX_PER_HOST.toString(),
            "config.symbolCacheTtlDays" to AppConfig.SYMBOL_CACHE_TTL.inWholeDays.toString(),
            "config.catalogRequestGapMs" to ms(AppConfig.CATALOG_REQUEST_GAP.inWholeMilliseconds),
            "config.catalogMaxPages" to AppConfig.CATALOG_MAX_PAGES.toString(),
            "config.catalogPageSize" to AppConfig.CATALOG_PAGE_SIZE.toString(),
            "config.catalogRetries" to AppConfig.CATALOG_RETRIES.toString(),
            "config.catalogConcurrency" to AppConfig.CATALOG_CONCURRENCY.toString(),
            "config.symbolRetryCooldownMinutes" to AppConfig.SYMBOL_RETRY_COOLDOWN.inWholeMinutes.toString(),
            "config.searchDebounceMs" to ms(AppConfig.SEARCH_DEBOUNCE.inWholeMilliseconds),
            "config.catalogWarmupDelayMs" to ms(AppConfig.CATALOG_WARMUP_DELAY.inWholeMilliseconds),
            "config.klineCacheTtlMs" to ms(AppConfig.KLINE_CACHE_TTL.inWholeMilliseconds),
            "config.klineDeltaProbe" to AppConfig.KLINE_DELTA_PROBE.toString(),
            "config.klineLruMax" to AppConfig.KLINE_LRU_MAX.toString(),
            "config.quoteStaleAfterMs" to QuoteFreshness.STALE_AFTER_MILLIS.toString(),
        )

        val documented = parseTokens(specFile.readLines())

        println("spec: 文档 ${documented.size} 条 token，代码 ${expected.size} 条")

        val problems = diff(documented, expected)
        spec(problems.isEmpty(), problems.joinToString("\n"))
        assertEquals(expected.size, documented.size)
    }

    /**
     * 守卫本身也要有测试：一个永远返回「一致」的解析器比没有解析器更危险。
     * 这里喂三份故意造假的文档，要求 diff 精确指出三类漂移。
     */
    @Test
    fun guardCatchesDrift() {
        val expected = linkedMapOf("glass.palette.ink" to "FF10131A", "config.maxStocks" to "30")

        // 1) 值被改
        val wrongValue = mapOf("glass.palette.ink" to "FF10131B", "config.maxStocks" to "30")
        spec(diff(wrongValue, expected).size == 1, "值漂移没被抓到：${diff(wrongValue, expected)}")

        // 2) 代码有的文档没写
        val missing = mapOf("glass.palette.ink" to "FF10131A")
        spec(diff(missing, expected).any { it.contains("代码有、文档没写") }, "缺行没被抓到")

        // 3) 文档有的代码不认识（比如文档写了代码里删掉的令牌）
        val extra = linkedMapOf(
            "glass.palette.ink" to "FF10131A",
            "config.maxStocks" to "30",
            "glass.palette.ghost" to "FFFFFFFF",
        )
        spec(diff(extra, expected).any { it.contains("文档有、代码不认识") }, "多行没被抓到")

        // 4) 真文档的解析是幂等的（跑两遍结果一致，说明没被表头/分隔行污染）
        val once = parseTokens(specFile.readLines())
        val twice = parseTokens(specFile.readLines())
        assertEquals(once, twice)
        spec(once.keys.none { it == "key" || it.all { c -> c == '-' } }, "表头/分隔行被当成 token 了")
    }

    /** 文档本身要立得住：关键章节不能丢（删 Flutter 后这是唯一出处） */
    @Test
    fun specHasRequiredSections() {
        val text = specFile.readText()
        listOf(
            "## 1. 可执行规格",
            "## 2. 玻璃：唯一入口与八道描边",
            "## 3. 版式与几何",
            "## 4. 时段与市场",
            "## 5. 数值格式化",
            "## 6. 数据源与容错",
            "## 7. 与 Flutter 的已知偏离",
            "## 8. 文件映射",
            "## 9. 本文件不负责的部分",
        ).forEach { spec(text.contains(it), "SPEC.md 缺章节：$it") }

        // 三条玻璃禁令必须字面在场（它们是踩坑结论，散了就没人知道）
        spec(text.contains("不做背景模糊"), "SPEC 丢了「不做背景模糊」")
        spec(text.contains("不用 `MaskFilter.blur`"), "SPEC 丢了「不用 MaskFilter.blur」")
        spec(text.contains("调色板") || text.contains("fill: Color"), "SPEC 丢了底膜单色/渐变口径")
    }
}




