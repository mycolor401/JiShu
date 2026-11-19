package dev.jishu.agent.core

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * 配置对象群：模型档案 / MCP 服务器 / 对话附件。
 *
 * 设计取向：所有配置都能序列化成一段 JSON 存在 SharedPreferences 里，
 * 不引入 DataStore（离线环境没有）、也不引入 Room（同理），迁移逻辑自己写。
 */

/* ---------------- 模型档案 ---------------- */

/**
 * 一个模型档案 = 一套「端点 + 密钥 + 模型名」。
 * 用户可同时存多套（DeepSeek 日常、通义看图、本地 Ollama 跑小任务），设置页里点一下就切。
 */

/**
 * 旧数据缺 id 时的确定性兜底。
 *
 * 曾经这里用随机 newId()：JSON 里没存 id 的记录每次解析都会拿到一个新 id，
 * 于是 upsert 按 id 匹配永远找不到旧记录 → 改一次开关就"复制"出一条一样的。
 * 按业务字段哈希保证同一记录每次解析得到同一 id，upsert 正确原地替换。
 */
internal fun stableId(prefix: String, vararg parts: String): String =
    prefix + "_" + Integer.toHexString(parts.joinToString("\u0000").hashCode())

data class ModelProfile(
    val id: String = newId(),
    val name: String = "新模型",
    val baseUrl: String = "https://api.deepseek.com/v1",
    val apiKey: String = "",
    val model: String = "deepseek-chat",
    /** 是否支持图片输入（视觉模型）。不支持的模型收到图片会报 400，UI 上要提示。 */
    val vision: Boolean = false,
    /** API 协议：openai=Chat Completions（默认，兼容绝大多数）；anthropic=Anthropic Messages；responses=OpenAI Responses。 */
    val apiType: String = "openai",
) {
    /**
     * 序列化。
     * @param sealKey 是否加密 apiKey 后落盘，默认 true（写 SharedPreferences 时用）。
     *   备份导出必须传 false：备份要能换机恢复，而 Keystore 密钥不可迁移，
     *   导出密文到新设备只会解出空串，等于把用户的 key 弄丢了。
     */
    fun toJson(sealKey: Boolean = true): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("baseUrl", baseUrl)
        put("apiKey", if (sealKey) SecretStore.seal(apiKey) else apiKey)
        put("model", model)
        put("vision", vision)
        put("apiType", apiType)
    }

    companion object {
        fun newId(): String = "m_" + UUID.randomUUID().toString().take(8)

        /** 反序列化。apiKey 自动解密：明文（旧数据）原样返回，密文解开，解不开得到空串由用户重填。 */
        fun fromJson(o: JSONObject): ModelProfile = ModelProfile(
            id = o.optString("id").ifBlank { stableId("m", o.optString("name"), o.optString("baseUrl")) },
            name = o.optString("name").ifBlank { "未命名" },
            baseUrl = o.optString("baseUrl"),
            apiKey = SecretStore.open(o.optString("apiKey")),
            model = o.optString("model"),
            vision = o.optBoolean("vision", false),
            apiType = o.optString("apiType").ifBlank { "openai" },
        )

        fun listFromJson(raw: String): List<ModelProfile> = runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { fromJson(arr.getJSONObject(it)) }
        }.getOrDefault(emptyList())

        fun listToJson(list: List<ModelProfile>): String = JSONArray().apply {
            list.forEach { put(it.toJson()) }
        }.toString()

        fun decodeArray(raw: String): List<ModelProfile> = listFromJson(raw)
    }
}

/* ---------------- MCP 服务器 ---------------- */

/**
 * 一个远程 MCP 服务器。目前只支持 Streamable HTTP（JSON-RPC 2.0 over POST），
 * 这也是现在 MCP 官方推荐的远程形态；stdio 形态在手机上没有意义。
 */
data class McpServerConfig(
    val id: String = newId(),
    val name: String = "新 MCP",
    val url: String = "",
    /** 每行一条 `Header: Value`，例如 `Authorization: Bearer xxx` */
    val headers: String = "",
    val enabled: Boolean = true,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("url", url)
        put("headers", headers)
        put("enabled", enabled)
    }

    /** `Authorization: Bearer x` 这种行解析成 Map */
    fun headerMap(): Map<String, String> = headers.lineSequence()
        .map { it.trim() }
        .filter { it.contains(':') }
        .associate { line ->
            val k = line.substringBefore(':').trim()
            val v = line.substringAfter(':').trim()
            k to v
        }

    /** 工具名前缀用的短标识：只保留字母数字，小写 */
    fun slug(): String {
        val base = name.lowercase().filter { it.isLetterOrDigit() }
        return base.ifBlank { "mcp" }.take(12)
    }

    companion object {
        fun newId(): String = "s_" + UUID.randomUUID().toString().take(8)

        fun fromJson(o: JSONObject): McpServerConfig = McpServerConfig(
            id = o.optString("id").ifBlank { stableId("mcp", o.optString("name"), o.optString("url")) },
            name = o.optString("name").ifBlank { "未命名 MCP" },
            url = o.optString("url"),
            headers = o.optString("headers"),
            enabled = o.optBoolean("enabled", true),
        )

        fun listFromJson(raw: String): List<McpServerConfig> = runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { fromJson(arr.getJSONObject(it)) }
        }.getOrDefault(emptyList())

        fun listToJson(list: List<McpServerConfig>): String = JSONArray().apply {
            list.forEach { put(it.toJson()) }
        }.toString()
    }
}

/* ---------------- 对话附件 ---------------- */

/**
 * 用户随消息带上来的一份附件。
 * - 图片：转成 data URL 塞进 message.content 的 image_url 段（多模态）
 * - 文本：内容内联进用户消息正文，模型直接能读
 * - 其它二进制：只给路径，模型需要时用 read / sh 自查
 */
data class Attachment(
    val path: String,
    val name: String,
    val isImage: Boolean,
    val size: Long = 0,
) {
    fun sizeText(): String = when {
        size <= 0 -> ""
        size < 1024 -> "${size}B"
        size < 1024 * 1024 -> "${size / 1024}KB"
        else -> String.format("%.1fMB", size / 1024.0 / 1024.0)
    }
}

/* ---------------- 快捷指令 ---------------- */

/**
 * 一条快捷指令：输入框上方面板里的一个按钮。
 * 点一下只把 [content] 填进输入框（不直接发送），避免误触把半成品指令发出去。
 */
data class QuickCommand(
    val id: String = newId(),
    val label: String = "新指令",
    val content: String = "",
    /** 是否在会话页的快捷条里显示。关掉只是隐藏，指令本身保留，随时可以再打开 */
    val enabled: Boolean = true,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("label", label)
        put("content", content)
        put("enabled", enabled)
    }

    companion object {
        fun newId(): String = "q_" + UUID.randomUUID().toString().take(8)

        fun fromJson(o: JSONObject): QuickCommand = QuickCommand(
            id = o.optString("id").ifBlank { stableId("q", o.optString("label"), o.optString("content")) },
            label = o.optString("label").ifBlank { "未命名" },
            content = o.optString("content"),
            // 老版本存的 JSON 没有这个字段：optBoolean 给默认 true，升级后不会突然全隐藏
            enabled = o.optBoolean("enabled", true),
        )

        fun listFromJson(raw: String): List<QuickCommand> = runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { fromJson(arr.getJSONObject(it)) }
        }.getOrDefault(emptyList())

        /**
         * 把 [item] 合并进 [list]：优先按 id 原地替换。
         *
         * id 匹配不到时再按「名称+内容」兜底找一次——老版本的默认指令存的是随机 id
         * （见 [defaults]），用户设备上可能已经躺着重复项，只靠 id 会继续追加。
         * 抽成纯函数是为了能单测：这个 bug 的表现是「关一次开关就多一条一样的」。
         */
        fun upsertInto(list: List<QuickCommand>, item: QuickCommand): List<QuickCommand> {
            val out = list.toMutableList()
            var i = out.indexOfFirst { it.id == item.id }
            if (i < 0) i = out.indexOfFirst { it.label == item.label && it.content == item.content }
            if (i >= 0) out[i] = item else out.add(item)
            return out
        }

        fun listToJson(list: List<QuickCommand>): String = JSONArray().apply {
            list.forEach { put(it.toJson()) }
        }.toString()

        /**
         * 首次使用时的默认指令，让用户一进来就有东西可点。
         *
         * id 必须用 [stableId] 由名称确定性生成，不能用默认的随机 newId()：
         * defaults() 在用户还没写过 quick_cmds_json 时每次读取都会重新构造一遍，
         * 随机 id 会让 upsert 按 id 永远匹配不到 → 改一次开关就"复制"出一条一样的。
         */
        fun defaults(): List<QuickCommand> = listOf(
            "看屏幕" to "看看我当前屏幕上是什么，用一句话说明。",
            "查电量" to "查一下当前电量和充电状态，顺便说明哪些应用最耗电。",
            "整理下载" to "列出 /sdcard/Download 里超过 30 天的文件，按大小排序，先给我看清单不要删。",
            "查存储" to "分析一下手机存储占用，哪些目录最大，给我可清理的建议。",
        ).map { (label, content) ->
            QuickCommand(id = stableId("q", label), label = label, content = content)
        }
    }
}

/**
 * 一条系统提示词预设。多条可同时启用，全部启用的会在内置系统提示后拼接生效，
 * 让用户能按场景叠加多套风格约束（首次给几套常用的，可改、可关、可删）。
 */
data class PromptItem(
    val id: String = "p_" + UUID.randomUUID().toString().take(8),
    val name: String = "新提示词",
    val content: String = "",
    /** 关闭只是不拼接进系统提示，词条保留，随时可再打开 */
    val enabled: Boolean = true,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("content", content)
        put("enabled", enabled)
    }

    companion object {
        fun newId(): String = "p_" + UUID.randomUUID().toString().take(8)

        fun fromJson(o: JSONObject): PromptItem = PromptItem(
            id = o.optString("id").ifBlank { stableId("sp", o.optString("name")) },
            name = o.optString("name").ifBlank { "未命名" },
            content = o.optString("content"),
            enabled = o.optBoolean("enabled", true),
        )

        fun listFromJson(raw: String): List<PromptItem> = runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { fromJson(arr.getJSONObject(it)) }
        }.getOrDefault(emptyList())

        fun listToJson(list: List<PromptItem>): String = JSONArray().apply {
            list.forEach { put(it.toJson()) }
        }.toString()

        /** 首次使用的几套常用提示词，覆盖最常见的风格与安全诉求 */
        fun defaults(): List<PromptItem> = listOf(
            PromptItem(name = "先结论后解释", content = "回答先给一句话结论，再展开理由和步骤；操作类结果用列表说明做了什么、结果如何。"),
            PromptItem(name = "危险操作先确认", content = "执行删除文件、卸载应用、修改系统设置、发送消息或转账等不可逆操作前，先列清单讲清后果，等我确认再执行。"),
            PromptItem(name = "默认极简", content = "除非我明确要求详细，否则只输出结果和关键信息，不要复述工具输出全文，不要解释过程。"),
        )
    }
}
