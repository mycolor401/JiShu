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
        /** 来源：manual = 模型/用户显式 save；auto = 记忆宫殿自动沉淀。旧文件无此字段按 manual。 */
        val source: String = "manual",
        /** 自动沉淀时来自哪个会话（管理页溯源用）；0 = 手动。 */
        val sid: Long = 0L,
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
                    source = o.optString("source", "manual"),
                    sid = o.optLong("sid", 0L),
                )
            }
        }.filter { it.key.isNotBlank() }
    }

    /**
     * 写一条记忆。**返回值就是落盘结果**：null = 写失败（磁盘满 / 无权限 / rename 被拒）。
     *
     * 旧实现返回 `Entry`（永远非 null），调用方无从知道写没写成 —— 磁盘满时
     * 工具照样回「已记住：…」、界面照样提示「已保存」，用户以为存下来了，重启就没了。
     * 1435 起返回可空：调用方必须自己决定怎么报（工具报错、界面提示失败）。
     */
    fun save(
        key: String,
        value: String,
        kind: String,
        source: String = "manual",
        sid: Long = 0L,
    ): Entry? = synchronized(lock) {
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
            put("source", source)
            put("sid", sid)
        })
        if (!write(out)) return null
        Entry(key, value, kind, ts, source, sid)
    }

    fun delete(key: String): Boolean = synchronized(lock) {
        val arr = read()
        val out = JSONArray()
        var hit = false
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("key") == key) hit = true else out.put(o)
        }
        // 有命中且真的写下去了才算删成功：写失败时记忆还在，不能谎报「已删除」
        if (hit) write(out) else false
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

    /**
     * 读长期记忆。
     *
     * 文件损坏（半截写 / 手工改坏）时**先把坏文件改名留存**再退回空数组 ——
     * 旧实现直接返回空数组，于是「下次任一 save 会把整份记忆覆盖成只有新条目的文件」，
     * 用户此前的全部长期记忆就静默没了；留一份 .corrupt 至少还能人工捞回来。
     */
    private fun read(): JSONArray {
        if (!file.exists()) return JSONArray()
        return runCatching { JSONArray(file.readText()) }.getOrElse {
            runCatching {
                val bak = File(file.parentFile, "${file.name}.corrupt")
                if (bak.exists()) bak.delete()
                file.renameTo(bak)
            }
            JSONArray()
        }
    }

    /**
     * 写长期记忆：同目录临时文件 → flush + fsync → 原子 rename 覆盖。
     *
     * 为什么不能用 file.writeText：那是「截断再写」，写到一半崩溃/掉电/空间耗尽会留下
     * 半截 JSON。加上 [read] 解析失败返回空数组，下一次 save 就会把整份记忆覆盖掉。
     * rename 是原子的：要么旧文件完好、要么新文件完整，没有中间态。
     *
     * @return true 表示落盘成功；false 表示失败（调用方可据此提示，不该假装保存成功）
     */
    private fun write(arr: JSONArray): Boolean = runCatching {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.outputStream().use { out ->
            out.write(arr.toString().toByteArray(Charsets.UTF_8))
            out.flush()
            // fsync：数据真的落到存储上再改名，否则掉电后可能拿到「有新文件名、内容为空」的文件
            runCatching { out.fd.sync() }
        }
        if (tmp.length() <= 0L) { tmp.delete(); return false }
        // File.renameTo 在目标已存在时 POSIX 语义就是替换，同分区下是原子操作
        if (tmp.renameTo(file)) return true
        // 极少数文件系统不支持覆盖式 rename：删旧再改名（降级路径，仍有短暂窗口）
        runCatching { file.delete() }
        if (tmp.renameTo(file)) return true
        tmp.delete()
        false
    }.getOrDefault(false)
}
