package dev.jishu.agent.script

import dev.jishu.agent.core.safeOrNull
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * 一个可复用的界面自动化脚本。
 *
 * 存成文件而不是塞进 SharedPreferences：脚本动辄几十行，用户也可能想直接
 * 用文件管理器备份/编辑，落盘成 <files>/scripts/<id>.json 最省事。
 */
data class Script(
    val id: String,
    val name: String,
    val description: String,
    val body: String,
    val createdAt: Long,
    val updatedAt: Long,
    val runCount: Int = 0,
    val lastRunAt: Long = 0L,
    /** 最近一次结果：ok / fail: 原因 */
    val lastStatus: String = "",
    /**
     * 最近一次运行的完整日志。
     * 之前只存在内存里，退出页面或重启 App 就没了 —— 用户回来只看到一行状态，
     * 想复查哪一步出错却拿不到任何细节。落盘后「上次运行结果」才真的可复查。
     */
    val lastLog: String = "",
) {
    fun toJson(): String = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("description", description)
        put("body", body)
        put("createdAt", createdAt)
        put("updatedAt", updatedAt)
        put("runCount", runCount)
        put("lastRunAt", lastRunAt)
        put("lastStatus", lastStatus)
        put("lastLog", lastLog)
    }.toString()

    companion object {
        fun fromJson(s: String): Script? = safeOrNull("script.json.parse") {
            val o = JSONObject(s)
            Script(
                id = o.optString("id").ifBlank { UUID.randomUUID().toString() },
                name = o.optString("name", "未命名脚本"),
                description = o.optString("description", ""),
                body = o.optString("body", ""),
                createdAt = o.optLong("createdAt", System.currentTimeMillis()),
                updatedAt = o.optLong("updatedAt", System.currentTimeMillis()),
                runCount = o.optInt("runCount", 0),
                lastRunAt = o.optLong("lastRunAt", 0L),
                lastStatus = o.optString("lastStatus", ""),
                // 旧数据没有这个字段，默认空串即可，不需要迁移
                lastLog = o.optString("lastLog", ""),
            )
        }
    }
}

/**
 * 脚本仓库：增删改查 + 运行统计。
 *
 * 「按名字查」是这里的关键：模型只会记得「那个发微信的脚本」，
 * 不会记得 UUID，所以 name 必须能直接当句柄用。
 */
class ScriptStore(rootDir: File) {

    private val dir = File(rootDir, "scripts").apply { mkdirs() }

    fun list(): List<Script> =
        (dir.listFiles { f -> f.isFile && f.name.endsWith(".json") } ?: emptyArray())
            .mapNotNull { f -> safeOrNull("script.load:${f.name}") { Script.fromJson(f.readText()) } }
            .sortedByDescending { it.updatedAt }

    fun get(id: String): Script? =
        File(dir, "$id.json").takeIf { it.isFile }
            ?.let { f -> safeOrNull("script.get:$id") { Script.fromJson(f.readText()) } }

    /**
     * 按 id / 名字 / 名字模糊 匹配。同名取最近更新的那个。
     */
    fun find(nameOrId: String): Script? {
        val q = nameOrId.trim()
        if (q.isEmpty()) return null
        get(q)?.let { return it }
        val all = list()
        all.firstOrNull { it.name.equals(q, ignoreCase = true) }?.let { return it }
        all.firstOrNull { it.name.contains(q, ignoreCase = true) }?.let { return it }
        return all.firstOrNull { it.id.startsWith(q) }
    }

    fun save(
        name: String,
        body: String,
        description: String = "",
        id: String? = null,
        // 编辑器保存时说明以输入为准（清空就是清空）；模型侧不传，留空保留旧说明
        descriptionAuthoritative: Boolean = false,
    ): Script {
        val now = System.currentTimeMillis()
        val existing = id?.let { get(it) } ?: find(name)
        val script = if (existing != null) {
            existing.copy(
                name = name,
                body = body,
                description = if (descriptionAuthoritative) description else description.ifBlank { existing.description },
                updatedAt = now,
            )
        } else {
            Script(
                id = UUID.randomUUID().toString(),
                name = name,
                description = description,
                body = body,
                createdAt = now,
                updatedAt = now,
            )
        }
        File(dir, "${script.id}.json").writeText(script.toJson())
        return script
    }

    /** 记录一次运行结果（连同日志一起落盘，重启后仍能复查） */
    fun recordRun(id: String, ok: Boolean, detail: String, log: String = ""): Script? {
        val s = get(id) ?: return null
        val updated = s.copy(
            runCount = s.runCount + 1,
            lastRunAt = System.currentTimeMillis(),
            lastStatus = if (ok) "ok" else "fail: " + detail.take(120),
            // 日志可能很长：留 8000 字符足够定位问题，也不至于让脚本文件无限膨胀
            lastLog = log.take(8000),
        )
        File(dir, "${updated.id}.json").writeText(updated.toJson())
        return updated
    }

    fun delete(nameOrId: String): Boolean {
        val s = find(nameOrId) ?: return false
        return File(dir, "${s.id}.json").delete()
    }
}
