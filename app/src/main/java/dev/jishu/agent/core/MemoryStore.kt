package dev.jishu.agent.core

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 跨会话长期记忆：一个 JSON 文件即可，不需要数据库。
 *
 * 设计取舍：
 * - 用具名 key 而不是流水账，同 key 覆盖写入，避免记忆越滚越乱；
 * - 全量注入系统提示会撑爆上下文，所以只注入最近 N 条摘要，完整内容靠 memory_query。
 */
class MemoryStore(dir: File) {

    private val file = File(dir, "memory.json")
    private val lock = Any()

    data class Entry(
        val key: String,
        val value: String,
        val kind: String,
        val ts: Long,
    )

    fun all(): List<Entry> = synchronized(lock) {
        val arr = read()
        (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let { o ->
                Entry(
                    key = o.optString("key"),
                    value = o.optString("value"),
                    kind = o.optString("kind", "fact"),
                    ts = o.optLong("ts"),
                )
            }
        }.filter { it.key.isNotBlank() }
    }

    fun save(key: String, value: String, kind: String): Entry = synchronized(lock) {
        val arr = read()
        val out = JSONArray()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("key") != key) out.put(o)
        }
        val ts = System.currentTimeMillis()
        out.put(JSONObject().apply {
            put("key", key)
            put("value", value)
            put("kind", kind)
            put("ts", ts)
        })
        write(out)
        Entry(key, value, kind, ts)
    }

    fun delete(key: String): Boolean = synchronized(lock) {
        val arr = read()
        val out = JSONArray()
        var hit = false
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("key") == key) hit = true else out.put(o)
        }
        if (hit) write(out)
        hit
    }

    fun query(q: String): List<Entry> {
        val k = q.trim().lowercase()
        if (k.isEmpty()) return all()
        return all().filter {
            it.key.lowercase().contains(k) ||
                it.value.lowercase().contains(k) ||
                it.kind.lowercase().contains(k)
        }
    }

    /** 注入系统提示的摘要；为空则不注入。 */
    fun promptDigest(maxChars: Int = 1000, maxItems: Int = 30): String {
        // 缓存键带上文件 mtime + 长度：记忆是文件型存储，写入必改 mtime，
        // 所以「没变就直接返回上次的摘要」是安全的。systemPrompt() 一轮会调 6 次，
        // 每次重新 read() + JSONArray.parse 是纯浪费。
        val stamp = runCatching {
            if (file.exists()) file.lastModified() to file.length() else 0L to 0L
        }.getOrDefault(0L to 0L)
        synchronized(digestLock) {
            digestCache?.let { (cachedStamp, cachedChars, cachedItems, cachedText) ->
                if (cachedStamp == stamp && cachedChars == maxChars && cachedItems == maxItems) return cachedText
            }
        }
        val text = buildDigest(maxChars, maxItems)
        synchronized(digestLock) {
            digestCache = Quad(stamp, maxChars, maxItems, text)
        }
        return text
    }

    private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)

    @Volatile private var digestCache: Quad<Pair<Long, Long>, Int, Int, String>? = null
    private val digestLock = Any()

    private fun buildDigest(maxChars: Int, maxItems: Int): String {
        val list = all()
        if (list.isEmpty()) return ""
        val sb = StringBuilder()
        for (e in list.takeLast(maxItems)) {
            val line = "- [${e.kind}] ${e.key}：${e.value}"
            if (sb.length + line.length > maxChars) {
                sb.append("\n- …（另有 ${list.size} 条，用 memory(action=\"query\") 查）")
                break
            }
            if (sb.isNotEmpty()) sb.append('\n')
            sb.append(line)
        }
        return sb.toString()
    }

    private fun read(): JSONArray = runCatching {
        if (file.exists()) JSONArray(file.readText()) else JSONArray()
    }.getOrDefault(JSONArray())

    private fun write(arr: JSONArray) {
        runCatching {
            file.parentFile?.mkdirs()
            file.writeText(arr.toString())
        }
    }
}
