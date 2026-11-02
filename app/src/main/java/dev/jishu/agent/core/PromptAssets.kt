package dev.jishu.agent.core

import android.content.Context
import java.io.File

/**
 * 提示词分层资产：assets/prompts 的十层规则文本，首启释放到 filesDir/prompts，
 * 用户可编辑 / 开关 / 恢复默认；AgentEngine.systemPrompt 按层序拼接。
 *
 * 设计要点：
 * - 只装「静态规则文本」。动态数据（设备信息、技能列表、MCP、委派角色、用户附加）
 *   不进资产，由 AgentEngine 在对应层之后拼接。
 * - 释放时跳过已存在文件：用户改过的层不会被 assets 更新覆盖。
 * - 读层时私有目录优先，回落 assets 默认；reset = 删私有文件回落默认。
 */
object PromptAssets {

    const val DIR_NAME = "prompts"
    private const val PREF = "prompt_layers"

    /** 层定义：资产文件名(去 .md) → 展示标题。顺序即拼装顺序。 */
    val LAYERS: List<Pair<String, String>> = listOf(
        "00-identity" to "身份",
        "10-environment" to "运行环境",
        "20-tool-selection" to "工具选择",
        "30-task-management" to "任务管理",
        "40-discipline" to "纪律",
        "50-workflow" to "工作流程",
        "60-output-style" to "输出风格",
        "70-skills-and-mcp" to "技能与 MCP",
        "80-delegation" to "自动委派",
        "90-user-extras" to "用户附加",
    )

    private fun dir(ctx: Context): File = File(ctx.filesDir, DIR_NAME)

    private fun prefs(ctx: Context) =
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    /** 首启释放：assets/prompts 全部 .md 拷到 filesDir/prompts，已存在不覆盖。 */
    fun init(ctx: Context) {
        val d = dir(ctx)
        d.mkdirs()
        runCatching {
            ctx.assets.list(DIR_NAME)?.forEach { name ->
                if (!name.endsWith(".md")) return@forEach
                val out = File(d, name)
                if (out.isFile) return@forEach // 用户改过，保留
                ctx.assets.open("$DIR_NAME/$name").use { input ->
                    out.outputStream().use { output -> input.copyTo(output) }
                }
            }
        }
    }

    fun isEnabled(ctx: Context, layer: String): Boolean =
        prefs(ctx).getBoolean("enabled_$layer", true)

    fun setEnabled(ctx: Context, layer: String, on: Boolean) {
        prefs(ctx).edit().putBoolean("enabled_$layer", on).apply()
    }

    /** 私有目录有该文件 = 已释放且用户可能改过。 */
    fun isModified(ctx: Context, layer: String): Boolean =
        File(dir(ctx), "$layer.md").isFile

    /** 读层内容：私有目录优先，回落 assets 默认；都没有返回 null。 */
    fun read(ctx: Context, layer: String): String? {
        val f = File(dir(ctx), "$layer.md")
        if (f.isFile) return runCatching { f.readText() }.getOrNull()
        return runCatching {
            ctx.assets.open("$DIR_NAME/$layer.md").bufferedReader().use { it.readText() }
        }.getOrNull()
    }

    fun write(ctx: Context, layer: String, text: String): Boolean = runCatching {
        val f = File(dir(ctx), "$layer.md")
        f.parentFile?.mkdirs()
        f.writeText(text)
        true
    }.getOrNull() ?: false

    /** 删私有文件 → 之后 read 回落 assets 默认。 */
    fun reset(ctx: Context, layer: String) {
        File(dir(ctx), "$layer.md").takeIf { it.isFile }?.delete()
    }

    /** 取某层内容；被禁用返回 null。 */
    fun layer(ctx: Context, layer: String): String? =
        if (isEnabled(ctx, layer)) read(ctx, layer)?.takeIf { it.isNotBlank() } else null

    data class LayerInfo(
        val name: String,
        val title: String,
        val enabled: Boolean,
        val modified: Boolean,
    )

    fun list(ctx: Context): List<LayerInfo> = LAYERS.map { (n, t) ->
        LayerInfo(n, t, isEnabled(ctx, n), isModified(ctx, n))
    }
}
