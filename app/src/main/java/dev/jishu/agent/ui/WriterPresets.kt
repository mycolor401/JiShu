package dev.jishu.agent.ui

import android.content.Context

/**
 * 内置写作角色卡：assets/presets/writers 下的 json 原样解析成 CharacterCard。
 *
 * 与专家预设库（assets/experts 下的 md）分开放：
 *  - 专家库的 md 只能承载 name/description/正文，正文会被塞进 systemPrompt，
 *    personality / scenario / mes_example / character_book / post_history_instructions
 *    这些字段全部丢失。写作卡恰恰靠 character_book（世界设定）和
 *    post_history_instructions（每轮重申不降级）撑着，走 md 会被削成半张卡。
 *  - json 是角色卡的原生格式，和角色页导出/导入完全一致，改卡只要动 assets。
 *
 * 灌入策略与专家库一致：按 id 差集补齐，不覆盖用户在 App 里改过的同 id 卡。
 */
object WriterPresets {

    private const val DIR = "presets/writers"

    fun loadAll(ctx: Context): List<CharacterCard> {
        val names = runCatching {
            ctx.assets.list(DIR)?.filter { it.endsWith(".json") }?.sorted()
        }.getOrNull() ?: return emptyList()
        return names.mapNotNull { name ->
            runCatching {
                val text = ctx.assets.open("$DIR/$name").bufferedReader().use { it.readText() }
                CharacterCard.fromJson(text)
            }.getOrNull()
        }
    }
}
