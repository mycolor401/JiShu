package dev.jishu.agent.ui

/** 群聊里的一条消息（模块五） */
data class GroupMsg(
    val isUser: Boolean,
    val name: String,
    val avatar: String,
    val content: String,
    val characterId: String = "",
)

/** 群聊分组（模块五）：几个角色组成一个群，按 mode 调度发言 */
data class GroupChat(
    val id: String,
    val name: String,
    val characterIds: List<String>,
    val mode: String = "round", // round=轮替 / mention=@点名 / summary=圆桌汇总 / smart=智能选人
    val scenario: String = "", // 群设定/场景：全员都能看到的聊天背景（如"深夜大排档"）
) {
    fun toJson(): String = org.json.JSONObject().apply {
        put("id", id)
        put("name", name)
        put("character_ids", org.json.JSONArray(characterIds))
        put("mode", mode)
        put("scenario", scenario)
    }.toString()

    companion object {
        fun fromJson(s: String): GroupChat? {
            val o = runCatching { org.json.JSONObject(s) }.getOrNull() ?: return null
            val name = o.optString("name").ifBlank { return null }
            val ids = mutableListOf<String>()
            val arr = o.optJSONArray("character_ids")
            if (arr != null) for (i in 0 until arr.length()) ids.add(arr.optString(i))
            return GroupChat(
                id = o.optString("id").ifBlank { java.util.UUID.randomUUID().toString() },
                name = name,
                characterIds = ids,
                mode = o.optString("mode").ifBlank { "round" },
                scenario = o.optString("scenario"),
            )
        }

        fun listToJson(list: List<GroupChat>): String =
            org.json.JSONArray(list.map { it.toJson() }).toString()

        fun listFromJson(json: String): List<GroupChat> {
            val arr = runCatching { org.json.JSONArray(json) }.getOrNull() ?: return emptyList()
            return (0 until arr.length()).mapNotNull { fromJson(arr.optString(it)) }
        }
    }
}
