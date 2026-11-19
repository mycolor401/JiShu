package dev.jishu.agent.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.jishu.agent.core.Prefs

/**
 * 角色与群聊领域（AppState 拆分第 10 块，最后一块）。
 *
 * 这块和前九块不同：**它带持久化**。角色卡存 prefs.charactersJson（JSON 字符串），
 * 群聊存 prefs.groupsJson + 每个群独立的 group_msgs_{id}。所以它不是纯内存状态容器，
 * 每个写操作必须「改内存 + 落盘」成对完成——这也是这里保留完整方法而不是
 * 只留裸字段的理由：任何一处只改内存不改盘，重启后用户的编辑就没了。
 *
 * 迁移时需要小心的点（已在实现里保留原来的顺序）：
 * - deleteCharacter 要连带清理群聊成员、并在成员删空时整组删除；
 * - 群聊消息按 id 分键存，读的时候还要搬一次旧版塞在主 prefs 里的历史；
 * - 群聊消息限最近 50 条，控制 SharedPreferences 体积。
 */
class CharacterState(private val prefs: Prefs) {

    /* ---------------- 角色卡 ---------------- */

    var characters by mutableStateOf(CharacterCard.listFromJson(prefs.charactersJson))
        private set

    var activeCharacterId by mutableStateOf(prefs.activeCharacterId)
        private set

    /* ---------------- 我的人设 ---------------- */

    var persona by mutableStateOf(prefs.persona)
        private set

    var usePersona by mutableStateOf(prefs.usePersona)
        private set

    /** 自动委派总开关：开启后主 Agent 可把子任务派给「可委派」的专家角色 */
    var autoDelegate by mutableStateOf(prefs.autoDelegate)
        private set

    /* ---------------- 群聊 ---------------- */

    var groups by mutableStateOf(GroupChat.listFromJson(prefs.groupsJson))
        private set

    var activeGroupId by mutableStateOf("")
        private set

    var groupMessages by mutableStateOf<List<GroupMsg>>(emptyList())
        private set

    var groupSpeaking by mutableStateOf(false)
        private set

    /** 群聊最近一次发言失败的提示；不写进 groupMessages，避免污染下一轮 history */
    var groupError by mutableStateOf<String?>(null)
        private set

    /* ---------------- 角色操作 ---------------- */

    fun saveCharacter(card: CharacterCard) {
        val list = characters.toMutableList()
        val idx = list.indexOfFirst { it.id == card.id }
        if (idx >= 0) list[idx] = card else list.add(card)
        characters = list
        prefs.charactersJson = CharacterCard.listToJson(list)
    }

    /**
     * 删除角色，并清理引用它的群聊。
     *
     * 成员被删后群里还在按旧 id 调度会出现空名字气泡；成员删光的群直接整组删掉，
     * 免得留下一个聊不通的空群。
     */
    fun deleteCharacter(id: String) {
        characters = characters.filter { it.id != id }
        prefs.charactersJson = CharacterCard.listToJson(characters)
        if (activeCharacterId == id) {
            activeCharacterId = ""
            prefs.activeCharacterId = ""
        }
        val affected = groups.filter { id in it.characterIds }
        if (affected.isNotEmpty()) {
            val pruned = affected.associate { g -> g.id to g.copy(characterIds = g.characterIds - id) }
            val empties = pruned.values.filter { it.characterIds.isEmpty() }.map { it.id }.toSet()
            groups = groups.filter { it.id !in empties }.map { pruned[it.id] ?: it }
            prefs.groupsJson = GroupChat.listToJson(groups)
            empties.forEach { prefs.setGroupMsg(groupMsgKey(it), "[]") }
            if (activeGroupId in empties) {
                activeGroupId = ""
                groupMessages = emptyList()
            }
        }
    }

    fun setActiveCharacter(id: String) {
        activeCharacterId = id
        prefs.activeCharacterId = id
    }

    /**
     * 导入角色库 JSON，返回（新增数, 覆盖数）。
     *
     * 两个数分开报：导入一份 id 全相同的备份时，「新增」是 0 但数据确实换新了，
     * 只报新增长得像失败。
     */
    fun importCharacters(json: String): Pair<Int, Int> {
        val imported = CharacterCard.listFromJson(json)
        if (imported.isEmpty()) return 0 to 0
        val list = characters.toMutableList()
        var added = 0
        var updated = 0
        imported.forEach { c ->
            val idx = list.indexOfFirst { it.id == c.id }
            if (idx >= 0) { list[idx] = c; updated++ } else { list.add(c); added++ }
        }
        characters = list
        prefs.charactersJson = CharacterCard.listToJson(list)
        return added to updated
    }

    fun exportCharacters(): String = CharacterCard.listToJson(characters)

    fun activeCharacter(): CharacterCard? = characters.firstOrNull { it.id == activeCharacterId }

    fun savePersona(s: String) {
        persona = s
        prefs.persona = s
    }

    fun setPersonaEnabled(b: Boolean) {
        usePersona = b
        prefs.usePersona = b
    }

    fun setAutoDelegateEnabled(b: Boolean) {
        autoDelegate = b
        prefs.autoDelegate = b
    }

    /* ---------------- 群聊操作 ---------------- */

    fun clearGroupError() {
        groupError = null
    }

    fun updateGroupError(msg: String?) {
        groupError = msg
    }

    fun activeGroup(): GroupChat? = groups.firstOrNull { it.id == activeGroupId }

    fun openGroup(id: String) {
        activeGroupId = id
        groupMessages = loadGroupMessages(id)
    }

    fun closeGroup() {
        activeGroupId = ""
        groupMessages = emptyList()
    }

    fun updateGroupMessages(list: List<GroupMsg>) {
        groupMessages = list
    }

    fun updateGroupSpeaking(b: Boolean) {
        groupSpeaking = b
    }

    fun createGroup(name: String, characterIds: List<String>, mode: String = "round", scenario: String = "") {
        val g = GroupChat(
            id = java.util.UUID.randomUUID().toString(),
            name = name,
            characterIds = characterIds,
            mode = mode,
            scenario = scenario.trim(),
        )
        groups = groups + g
        prefs.groupsJson = GroupChat.listToJson(groups)
        activeGroupId = g.id
        groupMessages = emptyList()
    }

    fun deleteGroup(id: String) {
        groups = groups.filter { it.id != id }
        prefs.groupsJson = GroupChat.listToJson(groups)
        prefs.setGroupMsg(groupMsgKey(id), "[]")
        if (activeGroupId == id) {
            activeGroupId = ""
            groupMessages = emptyList()
        }
    }

    fun setGroupMode(mode: String) {
        val g = activeGroup() ?: return
        groups = groups.map { if (it.id == g.id) g.copy(mode = mode) else it }
        prefs.groupsJson = GroupChat.listToJson(groups)
    }

    /** 群聊消息持久化：按群 id 分键存，限最近 50 条控体积 */
    fun persistGroupMessages(groupId: String) {
        if (groupId.isBlank()) return
        prefs.setGroupMsg(groupMsgKey(groupId), GroupChatLogic.messagesToJson(groupMessages.takeLast(50)))
    }

    private fun groupMsgKey(groupId: String) = "group_msgs_$groupId"

    private fun loadGroupMessages(groupId: String): List<GroupMsg> {
        if (groupId.isBlank()) return emptyList()
        // 旧版本把群聊记录塞在主 prefs(jishu.xml)。读到旧 key 就搬到独立文件，
        // 并把 key 从主文件删掉，之后不再重复搬。
        val legacy = prefs.kv(groupMsgKey(groupId), "")
        val raw = if (legacy.isNotBlank()) {
            prefs.setGroupMsg(groupMsgKey(groupId), legacy)
            prefs.removeKv(groupMsgKey(groupId))
            legacy
        } else {
            prefs.groupMsg(groupMsgKey(groupId), "[]")
        }
        return GroupChatLogic.parseMessages(raw)
    }

    /** 迁移时的绑定改写（旧预设 id → 新专家 id） */
    fun rebindActiveCharacter(id: String) {
        activeCharacterId = id
    }

    /** 迁移后整体替换角色列表并落盘 */
    fun replaceCharacters(list: List<CharacterCard>) {
        characters = list
        prefs.charactersJson = CharacterCard.listToJson(list)
    }
}
