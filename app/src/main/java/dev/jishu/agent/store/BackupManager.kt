package dev.jishu.agent.store

import android.content.Context
import android.net.Uri
import dev.jishu.agent.core.ChatMessage
import dev.jishu.agent.core.ModelProfile
import dev.jishu.agent.core.Prefs
import dev.jishu.agent.core.Role
import dev.jishu.agent.core.ToolCall
import org.json.JSONArray
import org.json.JSONObject

/**
 * 会话备份导入导出。
 *
 * 导出：所有会话 + 消息 + 模型配置（profiles / activeProfileId）打成单个 JSON，经 SAF Uri 落盘，
 *   不硬编码路径，兼容分区存储。文件名由调用方通过 CreateDocument 指定。
 * 导入：读回 JSON，profiles 按 id 合并（已存在则跳过，不覆盖用户现有配置），
 *   会话按 id 跳过已存在（同设备重复导入不产生重复会话；换机恢复则全新导入）。
 *
 * 不含 tasks / checkpoints：前者是会话内临时 todo，后者绑定本地文件路径，跨设备无意义。
 */
object BackupManager {
    private const val VERSION = 1

    data class ImportResult(val sessions: Int, val skipped: Int, val profiles: Int)

    /** 导出全部会话 + 模型配置到 [out]，返回导出的会话数。 */
    fun export(ctx: Context, repo: SessionRepo, prefs: Prefs, out: Uri): Int {
        val sessions = JSONArray()
        repo.listSessions().forEach { s ->
            val msgs = JSONArray()
            repo.loadMessages(s.id).forEach { msgs.put(msgToJson(it)) }
            sessions.put(JSONObject().apply {
                put("id", s.id)
                put("title", s.title)
                put("updatedAt", s.updatedAt)
                // 会话绑定的模型档案：不导出的话「导回去全变跟随全局」，
                // 用户为每个会话单独挑的模型在恢复后无声消失
                put("modelProfile", s.modelProfile)
                put("messages", msgs)
            })
        }
        val profiles = JSONArray()
        // 备份导出必须写明文 apiKey：Keystore 密钥不能跨设备/跨恢复，导出密文等于丢 key。
        // 代价是备份文件本身含明文密钥，属于「用户自己有权知道」的取舍，UI 导出时已提示妥善保管。
        // 例外是 ChatGPT 订阅档案：OAuth token 绝不进备份（账号记录根本不在导出范围），
        // apiKey 强制清空、账号引用由 toJson(sealKey=false) 剥掉，导入后重新登录即可。
        prefs.profiles.forEach {
            profiles.put((if (it.isChatGpt) it.copy(apiKey = "") else it).toJson(sealKey = false))
        }
        val root = JSONObject().apply {
            put("version", VERSION)
            put("app", "jishu")
            put("exportedAt", System.currentTimeMillis())
            put("activeProfileId", prefs.activeProfileId)
            put("profiles", profiles)
            put("sessions", sessions)
        }
        val bytes = root.toString().toByteArray(Charsets.UTF_8)
        ctx.contentResolver.openOutputStream(out)?.use { it.write(bytes) }
            ?: throw IllegalStateException("无法写入目标文件（可能未授权或路径无效）")
        return sessions.length()
    }

    /** 从 [input] 读回备份并合并进本地，返回导入统计。 */
    fun import(ctx: Context, repo: SessionRepo, prefs: Prefs, input: Uri): ImportResult {
        val text = ctx.contentResolver.openInputStream(input)?.use { it.readBytes() }?.toString(Charsets.UTF_8)
            ?: throw IllegalStateException("无法读取备份文件（可能未授权或文件无效）")
        val root = JSONObject(text)
        if (root.optInt("version", 0) > VERSION) {
            throw IllegalStateException("备份版本过新，请升级机枢后再导入")
        }

        // profiles 按 id 合并：已存在跳过（不覆盖），不存在新增
        val existingIds = prefs.profiles.map { it.id }.toSet()
        var importedProfiles = 0
        val parr = root.optJSONArray("profiles") ?: JSONArray()
        for (i in 0 until parr.length()) {
            val p = ModelProfile.fromJson(parr.getJSONObject(i))
            if (p.id !in existingIds) {
                prefs.upsertProfile(p)
                importedProfiles++
            }
        }
        val aid = root.optString("activeProfileId")
        if (aid.isNotBlank() && prefs.profiles.any { it.id == aid }) prefs.selectProfile(aid)

        // 会话按 id 跳过已存在
        val existSessionIds = repo.listSessions().map { it.id }.toSet()
        var imported = 0
        var skipped = 0
        val sarr = root.optJSONArray("sessions") ?: JSONArray()
        for (i in 0 until sarr.length()) {
            val so = sarr.getJSONObject(i)
            val sid = so.optLong("id", -1L)
            if (sid <= 0 || sid in existSessionIds) {
                skipped++
                continue
            }
            // 绑定的档案必须真实存在，且格式认 `id` 与 `id|model` 两种（见 core.encodeSessionBinding）：
            // 老备份没有该字段读成空串；万一档案没跟着导进来（用户在备份里删过），
            // 置空回落全局，不留悬空 id。只校验档案 id，子模型名失效由 resolveSessionProfile 回落到档案默认
            val boundProfile = so.optString("modelProfile")
                .takeIf { it.isNotBlank() && prefs.profiles.any { p -> p.id == dev.jishu.agent.core.decodeSessionBinding(it).first } }
                .orEmpty()
            repo.importSession(
                id = sid,
                title = so.optString("title").ifBlank { "导入会话" },
                updatedAt = so.optLong("updatedAt", System.currentTimeMillis()),
                messages = parseMessages(so.optJSONArray("messages")),
                modelProfile = boundProfile,
            )
            imported++
        }
        return ImportResult(imported, skipped, importedProfiles)
    }

    private fun msgToJson(m: ChatMessage) = JSONObject().apply {
        put("role", m.role.name)
        put("content", m.content)
        put("reasoning", m.reasoning)
        put("toolCallId", m.toolCallId ?: JSONObject.NULL)
        put("toolName", m.toolName ?: JSONObject.NULL)
        put("toolOk", m.toolOk)
        put("ms", m.ms)
        // v18 消息级用量：导出/导入都带上，备份恢复后每条回复的 token/速度仍在
        if (m.promptTokens > 0) put("promptTokens", m.promptTokens)
        if (m.completionTokens > 0) put("completionTokens", m.completionTokens)
        if (m.cachedTokens > 0) put("cachedTokens", m.cachedTokens)
        if (m.genMs > 0) put("genMs", m.genMs)
        if (m.toolCalls.isNotEmpty()) {
            put("toolCalls", JSONArray().apply {
                m.toolCalls.forEach { tc ->
                    put(JSONObject().apply { put("id", tc.id); put("name", tc.name); put("arguments", tc.arguments) })
                }
            })
        }
        if (m.images.isNotEmpty()) {
            put("images", JSONArray().apply { m.images.forEach { img -> put(img) } })
        }
    }

    private fun parseMessages(arr: JSONArray?): List<ChatMessage> {
        if (arr == null) return emptyList()
        val out = mutableListOf<ChatMessage>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val role = runCatching { Role.valueOf(o.optString("role")) }.getOrDefault(Role.USER)
            val calls = mutableListOf<ToolCall>()
            o.optJSONArray("toolCalls")?.let { ca ->
                for (j in 0 until ca.length()) {
                    val co = ca.optJSONObject(j) ?: continue
                    calls.add(ToolCall(co.optString("id"), co.optString("name"), co.optString("arguments").ifBlank { "{}" }))
                }
            }
            val imgs = mutableListOf<String>()
            o.optJSONArray("images")?.let { ia ->
                for (j in 0 until ia.length()) imgs.add(ia.optString(j))
            }
            out.add(ChatMessage(
                role = role,
                content = o.optString("content"),
                reasoning = o.optString("reasoning"),
                toolCalls = calls,
                toolCallId = if (o.isNull("toolCallId")) null else o.optString("toolCallId").ifBlank { null },
                toolName = if (o.isNull("toolName")) null else o.optString("toolName").ifBlank { null },
                images = imgs,
                toolOk = o.optBoolean("toolOk", true),
                ms = o.optLong("ms", 0),
                promptTokens = o.optInt("promptTokens", 0),
                completionTokens = o.optInt("completionTokens", 0),
                cachedTokens = o.optInt("cachedTokens", 0),
                genMs = o.optLong("genMs", 0),
            ))
        }
        return out
    }
}
