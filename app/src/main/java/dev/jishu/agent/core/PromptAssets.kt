package dev.jishu.agent.core

import android.content.Context
import java.io.File
import java.security.MessageDigest

/**
 * 提示词分层资产：assets/prompts 的十层规则文本，首启释放到 filesDir/prompts，
 * 用户可编辑 / 开关 / 恢复默认；AgentEngine.systemPrompt 按层序拼接。
 *
 * 设计要点：
 * - 只装「静态规则文本」。动态数据（设备信息、技能列表、MCP、委派角色、用户附加）
 *   不进资产，由 AgentEngine 在对应层之后拼接。
 * - 释放时按哈希基线判断：用户没改过的层跟随 assets 更新，改过的层保留。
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

    /**
     * 释放 / 跟随更新：assets/prompts 全部 .md 同步到 filesDir/prompts。
     *
     * 关键：不能「已存在就跳过」，否则发版后内置层改了文案永远推不到已装用户。
     * 也不能「一律覆盖」，否则会冲掉用户自己编辑过的层。
     * 做法是记录每条已释放默认文本的哈希基线（prefs:base_<layer>）：
     *  - 私有文件内容 == 基线 → 用户没动过，可以安全跟随 assets 更新；
     *  - 私有文件内容 != 基线 → 用户改过，保留；
     *  - 无基线（老版本升上来）→ 只把当前内容记为基线，本次不覆盖。
     */
    fun init(ctx: Context) {
        val d = dir(ctx)
        d.mkdirs()
        LAYERS.forEach { (layer, _) -> syncLayer(ctx, d, layer) }
    }

    /** 单层同步；异常逐层吞掉，不让一个坏层挡住其余层。 */
    private fun syncLayer(ctx: Context, d: File, layer: String) {
        val asset = assetText(ctx, layer) ?: return
        val out = File(d, "$layer.md")
        if (!out.isFile) {
            runCatching {
                out.writeText(asset)
                setBase(ctx, layer, hashOf(asset))
            }
            return
        }
        val cur = runCatching { out.readText() }.getOrNull() ?: return
        when (val base = prefs(ctx).getString("base_$layer", null)) {
            null -> setBase(ctx, layer, hashOf(cur)) // 老用户：记基线，不覆盖
            hashOf(cur) -> if (cur != asset) runCatching { // 没改过 → 跟随新默认
                out.writeText(asset)
                setBase(ctx, layer, hashOf(asset))
            }
            else -> {} // 用户改过，保留
        }
    }

    private fun setBase(ctx: Context, layer: String, h: String) {
        prefs(ctx).edit().putString("base_$layer", h).apply()
    }

    private fun hashOf(text: String): String = runCatching {
        val md = MessageDigest.getInstance("MD5")
        md.digest(text.toByteArray()).joinToString("") {
            (it.toInt() and 0xff).toString(16).padStart(2, '0')
        }
    }.getOrDefault("")

    private fun assetText(ctx: Context, layer: String): String? = runCatching {
        ctx.assets.open("$DIR_NAME/$layer.md").bufferedReader().use { it.readText() }
    }.getOrNull()

    fun isEnabled(ctx: Context, layer: String): Boolean =
        prefs(ctx).getBoolean("enabled_$layer", true)

    fun setEnabled(ctx: Context, layer: String, on: Boolean) {
        prefs(ctx).edit().putBoolean("enabled_$layer", on).apply()
    }

    /** 与内置默认内容不同才算用户改过（不再把「已释放」当成「已修改」）。 */
    fun isModified(ctx: Context, layer: String): Boolean {
        val f = File(dir(ctx), "$layer.md")
        if (!f.isFile) return false
        val cur = runCatching { f.readText() }.getOrNull() ?: return false
        val asset = assetText(ctx, layer) ?: return true
        return cur != asset
    }

    /** 读层内容：私有目录优先，回落 assets 默认；都没有返回 null。 */
    fun read(ctx: Context, layer: String): String? {
        val f = File(dir(ctx), "$layer.md")
        if (f.isFile) return runCatching { f.readText() }.getOrNull()
        return runCatching {
            ctx.assets.open("$DIR_NAME/$layer.md").bufferedReader().use { it.readText() }
        }.getOrNull()
    }

    fun write(ctx: Context, layer: String, text: String): Boolean {
        // 空内容不落盘：编辑框显示异常时点保存不能把整层提示词冲掉，
        // 想停用某层走开关，想回默认走 reset。
        if (text.isBlank()) return false
        return runCatching {
            val f = File(dir(ctx), "$layer.md")
            f.parentFile?.mkdirs()
            f.writeText(text)
            true
        }.getOrNull() ?: false
    }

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
