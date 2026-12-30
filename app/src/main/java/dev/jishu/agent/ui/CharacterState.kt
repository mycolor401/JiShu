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
class CharacterState(
    private val prefs: Prefs,
    /** 迁移时把会话绑定改指向新角色 id（原 AppState 直调 repo.rebindCharacter，拆分第二轮第 3 步改为回调注入）。 */
    private val rebindSessionCharacter: (String, String) -> Unit = { _, _ -> },
) {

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

    /* ---------------- 拆分第二轮第 3 步搬入：迁移与单卡导入导出 ---------------- */

    /**
     * 旧内置预设合并迁移：把早期 6 个硬编码预设换成对应的专家条目。
     *
     * 为什么不能直接删：老用户可能已经把它设成会话角色、或调过启用/委派开关。
     * 所以先把开关与绑定关系搬到新 id 上，再删旧条目；新条目不存在（用户自己删过专家）
     * 就整体跳过，绝不凭空删掉用户还在用的角色。
     *
     * 幂等：迁完旧 id 就不在库里了，重复调用什么都不做。
     */
    fun migrateLegacyPresets() {
        val list = CharacterCard.listFromJson(prefs.charactersJson).toMutableList()
        val byId = list.associateBy { it.id }
        var changed = false

        LEGACY_PRESET_ALIASES.forEach { (legacyId, expertId) ->
            val legacy = byId[legacyId] ?: return@forEach
            val expert = byId[expertId]
            if (expert == null) {
                // 对应专家不在库里（用户删过），保留旧条目，用户自己决定
                return@forEach
            }
            // 开关：用户在旧条目上的选择优先（旧条目是用户实际在用的那个）
            val merged = expert.copy(
                enabled = expert.enabled || legacy.enabled,
                delegatable = expert.delegatable || legacy.delegatable,
                // 会话绑定稍后统一改指向新 id，这里只搬开关
            )
            val idx = list.indexOfFirst { it.id == expertId }
            list[idx] = merged
            list.removeAll { it.id == legacyId }
            changed = true

            // 绑定关系改指向新 id：全局选用、会话
            if (prefs.activeCharacterId == legacyId) prefs.activeCharacterId = expertId
            runCatching { rebindSessionCharacter(legacyId, expertId) }
        }

        if (changed) {
            replaceCharacters(list)
            rebindActiveCharacter(prefs.activeCharacterId)
        }
    }

    /** 导入单张角色卡：PNG 字节（SillyTavern 标准 tEXt chara 块） */
    fun importCardBytes(bytes: ByteArray): CharacterCard? {
        val c = CharacterCardIO.readPngCard(bytes) ?: return null
        val fresh = c.copy(id = java.util.UUID.randomUUID().toString())
        saveCharacter(fresh)
        return fresh
    }

    /** 导入单张角色卡：JSON 文本 */
    fun importCardJson(text: String): CharacterCard? {
        val c = CharacterCard.fromJson(text.trim()) ?: return null
        val fresh = c.copy(id = java.util.UUID.randomUUID().toString())
        saveCharacter(fresh)
        return fresh
    }

    /** 导出角色卡为 PNG 字节（内嵌 chara 数据） */
    fun exportCardPng(card: CharacterCard): ByteArray? = CharacterCardIO.writePngCard(card)
}
