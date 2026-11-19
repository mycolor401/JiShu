package dev.jishu.agent.ui

/**
 * 群聊纯逻辑（模块五）：消息序列化、发言队列调度、提示词拼装、Markdown 导出。
 *
 * 从 AppState 里抽出来，因为这部分完全由输入决定输出——不读 prefs、不写状态、
 * 不发请求，可以单测，也让 AppState 只保留「谁在什么时候调哪个函数」。
 */
internal object GroupChatLogic {

    // ---------------- 消息序列化 ----------------

    /** 解析存下来的群聊消息 JSON，脏数据逐条跳过(坏一条不影响其余)。 */
    fun parseMessages(raw: String): List<GroupMsg> {
        val arr = runCatching { org.json.JSONArray(raw) }.getOrNull() ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            GroupMsg(
                isUser = o.optBoolean("user"),
                name = o.optString("name"),
                avatar = o.optString("avatar"),
                content = o.optString("content"),
                characterId = o.optString("cid"),
            )
        }
    }

    /**
     * 序列化为 JSON。调用方负责先 takeLast(50)：只留最近 50 条控体积，
     * 否则长群聊的 SharedPreferences 值会越攒越大、每次读写都变慢。
     */
    fun messagesToJson(msgs: List<GroupMsg>): String {
        val arr = org.json.JSONArray()
        msgs.forEach { m ->
            arr.put(org.json.JSONObject().apply {
                put("user", m.isUser)
                put("name", m.name)
                put("avatar", m.avatar)
                put("content", m.content)
                put("cid", m.characterId)
            })
        }
        return arr.toString()
    }

    // ---------------- 发言调度 ----------------

    /**
     * mention 模式：被 @ 的角色先回，再挑一个没被点的接一句，形成对话。
     * 谁都没被 @ 时 target 为 null，只有轮替第一位接话。
     */
    fun mentionPick(chars: List<CharacterCard>, userText: String): List<CharacterCard> {
        val target = chars.firstOrNull { userText.contains("@${it.name}") }
        val rest = chars.filter { it.id != target?.id }
        return listOfNotNull(target) + rest.take(1)
    }

    /**
     * 轮替队列：从上次最后发言者的下一位起，连发 2 人(成员只有 1 人时就 1 人)。
     * lastSpeakerId 传群历史里最后一条非用户消息的角色 id，空串表示还没人说过话。
     */
    fun roundPick(chars: List<CharacterCard>, lastSpeakerId: String): List<CharacterCard> {
        if (chars.isEmpty()) return emptyList()
        val idx = chars.indexOfFirst { it.id == lastSpeakerId }
        return listOf(
            chars[(idx + 1) % chars.size],
            chars[(idx + 2) % chars.size],
        ).distinctBy { it.id }
    }

    /** 智能选人的调度提示词：只问「谁接话」，只让它回一个名字，好解析。 */
    fun smartPickerMessages(chars: List<CharacterCard>, userText: String): List<dev.jishu.agent.core.ChatMessage> {
        val roster = chars.joinToString("\n") {
            "- ${it.name}：${it.description.ifBlank { it.personality }.ifBlank { "群成员" }}"
        }
        return listOf(
            dev.jishu.agent.core.ChatMessage(
                dev.jishu.agent.core.Role.SYSTEM,
                "你在一个多人角色群聊里负责调度。下面是群成员名单和用户刚发起的话题，" +
                    "判断这个话题由谁接话最合适。只回复一个角色名(必须是名单里的原名)，" +
                    "不要任何其他内容。",
            ),
            dev.jishu.agent.core.ChatMessage(dev.jishu.agent.core.Role.USER, "成员名单：\n$roster\n\n话题：$userText"),
        )
    }

    /**
     * 把模型的自由回复对到具体角色：模型常会多说话("我觉得让小明来")，
     * 所以用包含匹配；多个命中时取名单里最先出现的那个。
     */
    fun matchSpeaker(chars: List<CharacterCard>, answer: String): CharacterCard? {
        val a = answer.trim()
        if (a.isBlank()) return null
        return chars.firstOrNull { a.contains(it.name) }
    }

    // ---------------- 提示词 ----------------

    /** 拼某个角色的群聊系统提示词：群背景 + 成员名单 + 本轮发言要求 + 该角色人设。 */
    fun buildSystem(g: GroupChat, chars: List<CharacterCard>, speaker: CharacterCard): String = buildString {
        append("这是一个多人角色群聊「${g.name}」，群里有以下角色：\n")
        if (g.scenario.isNotBlank()) append("\n群设定/当前场景：${g.scenario}\n")
        chars.forEach { c ->
            append("- ${c.name}：${c.description.ifBlank { c.personality }.ifBlank { "群成员" }}。\n")
        }
        append("\n现在轮到 ${speaker.name} 发言。请严格按照 ${speaker.name} 的人设、性格和说话方式，用第一人称直接输出要说的话；不要加角色名前缀，不要解释，不要旁白。如果前面的群友已经说过话，自然地回应、接话或表达不同看法，让对话继续下去。\n")
        if (speaker.systemPrompt.isNotBlank()) append("\n${speaker.name} 的人设：${speaker.systemPrompt}")
        if (speaker.personality.isNotBlank()) append("\n性格：${speaker.personality}")
        if (speaker.scenario.isNotBlank()) append("\n场景：${speaker.scenario}")
        if (speaker.worldBook.isNotBlank()) append("\n世界书：\n${speaker.worldBook}")
    }

    // ---------------- 导出 ----------------

    /** 群聊导出成 Markdown 正文(不含文件读写)。 */
    fun toMarkdown(g: GroupChat, chars: List<CharacterCard>, msgs: List<GroupMsg>): String = buildString {
        append("# 群聊「").append(g.name).append("」导出\n\n")
        if (g.scenario.isNotBlank()) append("> 群设定：").append(g.scenario).append("\n\n")
        val names = g.characterIds.mapNotNull { cid -> chars.firstOrNull { it.id == cid }?.name }
        append("成员：").append(names.joinToString("、")).append("\n\n---\n\n")
        msgs.forEach { m ->
            if (m.isUser) {
                append("**我**：").append(m.content).append("\n\n")
            } else {
                append("**").append(m.name).append("** ").append(m.avatar).append("：").append(m.content).append("\n\n")
            }
        }
    }
}
