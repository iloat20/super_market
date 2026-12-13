package app.supermarket.store

import app.supermarket.core.StoreNative
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.io.IOException

/**
 * 极简的「键 → 文本」持久化。
 *
 * 抽成接口是为了可测：测试里用 [MemoryKeyValueStore]，不碰真实磁盘。
 */
interface KeyValueStore {
    suspend fun read(key: String): String?
    suspend fun write(key: String, value: String)
    suspend fun remove(key: String)
}

/**
 * 内存实现：测试用，也可作为「拿不到目录」时的降级实现。
 */
class MemoryKeyValueStore(
    initial: Map<String, String> = emptyMap(),
) : KeyValueStore {

    private val data = initial.toMutableMap()

    /** 写次数：测试用它断言「没必要的写盘不会发生」 */
    var writes: Int = 0
        private set

    override suspend fun read(key: String): String? = data[key]

    override suspend fun write(key: String, value: String) {
        data[key] = value
        writes++
    }

    override suspend fun remove(key: String) {
        data.remove(key)
    }
}

/**
 * 落到应用私有目录下的单个 JSON 文件里，**语义照搬 Flutter `FileKeyValueStore`**：
 *
 * - **原子写**：先写同目录 `.tmp` 再 `rename`。直接覆盖目标文件时 App 在写入
 *   中途被杀会留下半截 JSON——下次启动整个存档被静默重置。同分区 rename 是
 *   原子的，目标文件要么是旧内容要么是完整新内容。
 * - **写队列串行**（[Mutex]）：两个 write 并发时一旦交错（A 写 tmp → A rename →
 *   B 写 tmp → B rename），B 的 rename 会因 tmp 已被 A 搬走而失败——那次落盘
 *   就丢了。排队后互不干扰；排到后面的成员总是把**当时最新的**缓存全量写下去。
 * - **首读单飞**：并发首读共享同一次读盘的同一个缓存实例。
 * - **写失败回滚内存缓存**：缓存比磁盘「新」会让后续读取看到一份从未保存成功
 *   的状态，而后面排队的写盘会把这笔没存成的改动顺手带上。
 * - **损坏改名 `.bak` 留档**：静默重置等于静默丢数据，留一份现场才查得下去。
 *
 * 文件格式与 Dart 版**同构**：JSON 对象 `{"key": "string-value"}`，
 * 保证将来可读 Flutter 旧数据。
 *
 * @param directory 目录（不存在会自动创建）
 * @param fileName 文件名；带源 id 的命名（如 `symbols_sina_state.json`）可防换源后
 *   读到上一个源格式的缓存。订阅列表等用户数据用不带源 id 的名字。
 */
class JsonFileStore(
    private val directory: File,
    private val fileName: String,
) : KeyValueStore {

    private val mutex = Mutex()
    private var cache: MutableMap<String, String>? = null

    private val file: File get() = File(directory, fileName)
    private val tmpFile: File get() = File(directory, "$fileName.tmp")

    override suspend fun read(key: String): String? = withContext(Dispatchers.IO) {
        mutex.withLock { loadLocked()[key] }
    }

    override suspend fun write(key: String, value: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val data = loadLocked()
            val existed = data.containsKey(key)
            val previous = data[key]
            data[key] = value
            try {
                writeAllLocked(data)
            } catch (e: Throwable) {
                // 只有在缓存里仍是「我们写进去的那一笔」时才回滚：并发写同一个 key
                // 时，后到的那笔已经覆盖了它，回滚会连带把别人的改动抹掉。
                if (data[key] == value) {
                    if (existed) {
                        data[key] = previous!!
                    } else {
                        data.remove(key)
                    }
                }
                throw e
            }
        }
    }

    override suspend fun remove(key: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val data = loadLocked()
            val removed = data.remove(key) ?: return@withLock
            try {
                writeAllLocked(data)
            } catch (e: Throwable) {
                // 与 write 同款回滚
                if (!data.containsKey(key)) {
                    data[key] = removed
                }
                throw e
            }
        }
    }

    // ── 内部（调用方须持 mutex） ──────────────────────────

    private fun loadLocked(): MutableMap<String, String> {
        cache?.let { return it }
        val loaded = loadFromDisk()
        cache = loaded
        return loaded
    }

    private fun loadFromDisk(): MutableMap<String, String> {
        val target = file
        return try {
            if (!target.exists()) {
                mutableMapOf()
            } else {
                val raw = target.readText()
                if (raw.isBlank()) {
                    mutableMapOf()
                } else {
                    parseMap(raw)
                }
            }
        } catch (_: Throwable) {
            // 存档损坏不应该让 App 起不来：丢弃它，后续写入会重建。
            // 丢之前先把坏文件改名留档（.bak）——静默重置等于静默丢数据。
            try {
                val bak = File(directory, "$fileName.bak")
                if (bak.exists()) bak.delete()
                if (target.exists()) replaceFile(target, bak)
            } catch (_: Throwable) {
                // 留档失败不影响重置
            }
            mutableMapOf()
        }
    }

    private fun writeAllLocked(data: Map<String, String>) {
        if (!directory.exists()) directory.mkdirs()
        // 原生快路径：编码 + fsync + rename 一次做完，Java 侧不再为每个值建 String。
        // 返回 false（库不可用/写失败）就往下走原来的 Kotlin 实现，语义完全一致。
        if (StoreNative.writeJsonMap(
                finalPath = file.absolutePath,
                tmpPath = tmpFile.absolutePath,
                keys = data.keys.toTypedArray(),
                values = data.values.toTypedArray(),
            )
        ) {
            return
        }
        val json = encodeMap(data)
        tmpFile.outputStream().use { out ->
            out.write(json.toByteArray(Charsets.UTF_8))
            out.flush()
            out.fd.sync()
        }
        // 落盘用「临时文件 + rename」保证读到的永远是完整 JSON：
        // rename(2) 在 Linux/Android 上是原子替换，这正是 nio 的 ATOMIC_MOVE 做的事。
        // 不能用 java.nio.file.Files.move —— 它 API 26 才有，而 core library desugaring 不覆盖 nio.file。
        replaceFile(tmpFile, file)
    }

    /**
     * 用 [from] 原子替换 [to]。两个文件是同一目录里的兄弟（`.tmp` 与正式文件）。
     *
     * 只用 `File.renameTo`，不碰 `java.nio.file`：后者 API 26 才有，而 core library
     * desugaring 不覆盖 nio.file —— 用它在 Android 7.x 上会直接 `NoClassDefFoundError`。
     * 在 Android/Linux 上 `renameTo` 就是 `rename(2)`：覆盖已有文件、原子完成，
     * 与 nio 的 `ATOMIC_MOVE` 等价。
     *
     * 失败**不退化**成「先删目标再拷贝」：写失败时调用方要回滚内存缓存，先删后拷的话
     * 一次失败就把用户存档删了（`JsonFileStoreTest.write failure restores previous value` 钉这条）。
     */
    private fun replaceFile(from: File, to: File) {
        if (from.renameTo(to)) return
        // 走到这里只剩两种可能：目标是目录（存档坏了），或宿主不是 Linux
        // （JVM 单测跑在 Windows，那里的 rename 不覆盖已存在文件）。
        // 只对「目标是个普通文件」退化一次，其余原样抛。
        if (!to.isFile || !to.delete()) {
            throw IOException("rename failed: ${from.name} -> ${to.name}")
        }
        if (!from.renameTo(to)) throw IOException("rename failed after delete: ${from.name} -> ${to.name}")
    }

    companion object {
        private val json = Json {
            ignoreUnknownKeys = true
            isLenient = true
        }

        /** 解析 `{"key":"value"}`。结构不对抛异常（调用方按损坏处理）。 */
        internal fun parseMap(raw: String): MutableMap<String, String> {
            val element = json.parseToJsonElement(raw)
            val obj = element as? JsonObject
                ?: throw IllegalStateException("存档不是 JSON 对象")
            val map = mutableMapOf<String, String>()
            for ((k, v) in obj) {
                val primitive = v as? JsonPrimitive
                    ?: throw IllegalStateException("存档值不是字符串")
                map[k] = primitive.content
            }
            return map
        }

        /** 编码成紧凑 JSON 对象（与 Dart `jsonEncode` 同构）。 */
        internal fun encodeMap(data: Map<String, String>): String {
            val entries = data.entries.joinToString(",") { (k, v) ->
                "${json.encodeToString(JsonPrimitive.serializer(), JsonPrimitive(k))}:" +
                    json.encodeToString(JsonPrimitive.serializer(), JsonPrimitive(v))
            }
            return "{$entries}"
        }
    }
}
