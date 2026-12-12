package app.supermarket.store

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class JsonFileStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    // ==================== 基本读写 ====================

    @Test
    fun `read missing key returns null`() = runBlocking {
        val store = JsonFileStore(tmp.root, "state.json")
        assertNull(store.read("nope"))
    }

    @Test
    fun `write then read round-trips`() = runBlocking {
        val store = JsonFileStore(tmp.root, "state.json")
        store.write("k1", "v1")
        store.write("k2", "v2")
        assertEquals("v1", store.read("k1"))
        assertEquals("v2", store.read("k2"))
    }

    @Test
    fun `remove deletes key`() = runBlocking {
        val store = JsonFileStore(tmp.root, "state.json")
        store.write("k", "v")
        store.remove("k")
        assertNull(store.read("k"))
    }

    @Test
    fun `file format is Dart isomorphic key-value JSON object`() = runBlocking {
        val store = JsonFileStore(tmp.root, "state.json")
        store.write("watchlist.v1", """[{"c":"000651"}]""")
        val raw = File(tmp.root, "state.json").readText()
        // 外层是 JSON 对象，值是字符串（与 Dart `jsonEncode(Map<String,String>)` 同构）
        assertTrue(raw.startsWith("{"))
        assertTrue(raw.contains("watchlist.v1"))
        assertTrue(raw.contains("""[{\\"c\\":\\"000651\\"}]""") || raw.contains("""[{\"c\":\"000651\"}]"""))
    }

    // ==================== 原子写 ====================

    @Test
    fun `atomic write leaves no tmp after success`() = runBlocking {
        val store = JsonFileStore(tmp.root, "state.json")
        store.write("k", "v")
        assertFalse("tmp 应被 rename 走", File(tmp.root, "state.json.tmp").exists())
        assertTrue(File(tmp.root, "state.json").exists())
    }

    @Test
    fun `stale tmp from killed write does not corrupt state`() = runBlocking {
        // 先写入合法状态
        val store = JsonFileStore(tmp.root, "state.json")
        store.write("k", "good")

        // 模拟中途被杀：留下一个未 rename 的半截 tmp
        File(tmp.root, "state.json.tmp").writeText("{corrupted half")

        // 新实例（或缓存失效后）读取：主文件仍完好
        val store2 = JsonFileStore(tmp.root, "state.json")
        assertEquals("good", store2.read("k"))
    }

    @Test
    fun `successful write replaces any stale tmp`() = runBlocking {
        File(tmp.root, "state.json.tmp").writeText("garbage")
        val store = JsonFileStore(tmp.root, "state.json")
        store.write("k", "v")
        assertFalse(File(tmp.root, "state.json.tmp").exists())
        assertEquals("v", store.read("k"))
    }

    // ==================== 损坏 → .bak ====================

    @Test
    fun `corrupt file is renamed to bak and treated as empty`() = runBlocking {
        File(tmp.root, "state.json").writeText("{not valid json!!")
        val store = JsonFileStore(tmp.root, "state.json")
        assertNull("损坏存档应视为空", store.read("k"))
        assertTrue("坏文件应留档 .bak", File(tmp.root, "state.json.bak").exists())
    }

    @Test
    fun `corrupt backup keeps latest damage`() = runBlocking {
        File(tmp.root, "state.json").writeText("corrupt-1")
        val store = JsonFileStore(tmp.root, "state.json")
        store.read("k") // 触发损坏处理 → .bak

        File(tmp.root, "state.json").writeText("corrupt-2")
        val store2 = JsonFileStore(tmp.root, "state.json")
        store2.read("k") // 再次损坏

        assertEquals("corrupt-2", File(tmp.root, "state.json.bak").readText())
    }

    // ==================== 写失败回滚缓存 ====================

    @Test
    fun `write failure rolls back memory cache`() = runBlocking {
        // 让 directory 路径本身是个文件：mkdirs/写 tmp 都会失败
        val notADir = File(tmp.root, "iamfile")
        notADir.writeText("x")
        val store = JsonFileStore(notADir, "state.json")

        val threw = runCatching { store.write("k", "v") }.isFailure
        assertTrue("写盘应失败", threw)
        assertNull("失败的写不能留在缓存里", store.read("k"))
    }

    @Test
    fun `write failure restores previous value`() = runBlocking {
        val store = JsonFileStore(tmp.root, "state.json")
        store.write("k", "original")
        assertEquals("original", store.read("k")) // 预热缓存

        // 把目标文件换成目录：rename 必败（缓存仍持有旧值，不会再读盘）
        File(tmp.root, "state.json").delete()
        File(tmp.root, "state.json").mkdir()

        val threw = runCatching { store.write("k", "changed") }.isFailure
        assertTrue(threw)
        // 缓存应仍为 original（写失败回滚）
        assertEquals("original", store.read("k"))
    }

    // ==================== 并发写串行 ====================

    @Test
    fun `concurrent writes are serialized and none lost`() = runBlocking {
        val store = JsonFileStore(tmp.root, "state.json")
        val n = 50
        (1..n).map { i ->
            async(Dispatchers.IO) {
                store.write("key$i", "value$i")
            }
        }.awaitAll()

        for (i in 1..n) {
            assertEquals("value$i", store.read("key$i"))
        }
        // 磁盘上的内容也是完整的
        val onDisk = JsonFileStore(tmp.root, "state.json")
        for (i in 1..n) {
            assertEquals("value$i", onDisk.read("key$i"))
        }
    }

    // ==================== 首读单飞 ====================

    @Test
    fun `concurrent first reads share one cache instance`() = runBlocking {
        File(tmp.root, "state.json").writeText("""{"k":"shared"}""")
        val store = JsonFileStore(tmp.root, "state.json")
        val results = (1..20).map {
            async(Dispatchers.IO) { store.read("k") }
        }.awaitAll()
        assertTrue(results.all { it == "shared" })
    }
}
