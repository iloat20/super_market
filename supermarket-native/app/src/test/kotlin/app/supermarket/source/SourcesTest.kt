package app.supermarket.source

import org.junit.Assert.assertEquals
import org.junit.Test

/** 注册表：主备链顺序有意义、美股补位、搜索单链。 */
class SourcesTest {

    @Test
    fun `主备链：新浪在前（主）、腾讯在后（备）——换主备只改这一处`() {
        assertEquals(listOf("sina", "tencent"), Sources.defaultChain.map { it.id })
    }

    @Test
    fun `美股补位：东财只声明 US，主链不覆盖或漏行时才出手`() {
        assertEquals("eastmoney-us", Sources.regionBackup.id)
        assertEquals(setOf("US"), Sources.regionBackup.coversMarkets())
    }

    @Test
    fun `搜索单链：东财联想`() {
        assertEquals("eastmoney-suggest", Sources.search.id)
    }
}
