package dev.jishu.agent.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.jishu.agent.core.Prefs

/**
 * 角色领域（AppState 拆分第 10 块，最后一块）。
 *
 * 这块和前九块不同：**它带持久化**。角色卡存 prefs.charactersJson（JSON 字符串），
 * 所以它不是纯内存状态容器，每个写操作必须「改内存 + 落盘」成对完成——
 * 这也是这里保留完整方法而不是只留裸字段的理由：任何一处只改内存不改盘，
 * 重启后用户的编辑就没了。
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

    /* ---------------- 角色操作 ---------------- */

    fun saveCharacter(card: CharacterCard) {
        val list = characters.toMutableList()
        val idx = list.indexOfFirst { it.id == card.id }
        if (idx >= 0) list[idx] = card else list.add(card)
        characters = list
        prefs.charactersJson = CharacterCard.listToJson(list)
    }

    /** 删除角色卡。 */
    fun deleteCharacter(id: String) {
        characters = characters.filter { it.id != id }
        prefs.charactersJson = CharacterCard.listToJson(characters)
        if (activeCharacterId == id) {
            activeCharacterId = ""
            prefs.activeCharacterId = ""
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
