package dev.jishu.agent.tools

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import dev.jishu.agent.core.Risk
import dev.jishu.agent.core.ToolRuntime
import dev.jishu.agent.core.ToolSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * 剪贴板读写。
 *
 * 注意 Android 的系统限制（不是本 App 的 bug）：
 * - Android 10+ 只有「当前有焦点的应用」才能读剪贴板，后台读会拿到 null；
 * - 写剪贴板在后台同样可能被拒。
 * 所以这两个工具在 App 处于后台时可能失败，报错信息里会明确让模型知道原因、换别的办法。
 */
private fun clipboard(ctx: Context): ClipboardManager =
    ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        ?: throw ToolError("剪贴板服务不可用")

private const val MAX_CLIP_CHARS = 8000

class ClipGetTool(private val ctx: Context) : Tool {

    override val spec = ToolSpec(
        name = "clip_get",
        description = """读取系统剪贴板里的文本。
用途：用户说「把我刚复制的内容处理一下」「看看我剪贴板里是什么」时使用。
限制：Android 10+ 只有本应用在前台时才能读，后台通常拿到空值——失败时请提示用户回到应用再试。
超长内容（>${MAX_CLIP_CHARS} 字）会被截断。""",
        schema = objectSchema(props = emptyMap(), required = emptyList()),
        risk = Risk.MEDIUM,
    )

    override suspend fun run(args: JSONObject, rt: ToolRuntime): String = withContext(Dispatchers.Main) {
        val cm = clipboard(ctx)
        val clip = cm.primaryClip
            ?: return@withContext "剪贴板为空（或应用不在前台，系统拒绝了读取）。"
        if (clip.itemCount == 0) return@withContext "剪贴板里没有内容"
        val sb = StringBuilder()
        for (i in 0 until clip.itemCount) {
            val item = clip.getItemAt(i)
            val text = item.coerceToText(ctx)?.toString().orEmpty()
            if (text.isNotEmpty() && sb.isNotEmpty()) sb.append("\n---\n")
            sb.append(text)
        }
        if (sb.isEmpty()) return@withContext "剪贴板里没有文本内容（可能是图片或文件）"
        val full = sb.toString()
        if (full.length > MAX_CLIP_CHARS) {
            "剪贴板内容（共 ${full.length} 字，已截断前 $MAX_CLIP_CHARS 字）：\n" + full.take(MAX_CLIP_CHARS)
        } else {
            "剪贴板内容（${full.length} 字）：\n$full"
        }
    }
}

class ClipSetTool(private val ctx: Context) : Tool {

    override val spec = ToolSpec(
        name = "clip_set",
        description = """把文本写入系统剪贴板，用户可以直接粘贴到其它应用。
用途：生成好一段文字/命令/链接后，帮用户直接复制走，省得手动选中。
限制：应用完全在后台时部分系统会拒绝写入。""",
        schema = objectSchema(
            props = mapOf("text" to prop("string", "要写入剪贴板的文本")),
            required = listOf("text"),
        ),
        risk = Risk.MEDIUM,
    )

    override suspend fun run(args: JSONObject, rt: ToolRuntime): String = withContext(Dispatchers.Main) {
        val text = args.optString("text")
        if (text.isEmpty()) throw ToolError("text 不能为空")
        val cm = clipboard(ctx)
        try {
            cm.setPrimaryClip(ClipData.newPlainText("jishu", text))
        } catch (e: Exception) {
            throw ToolError("写入剪贴板失败：${e.message}（应用可能不在前台）")
        }
        // Android 13+ 系统会自己弹「已复制」提示，不用我们再打扰用户
        val suffix = if (Build.VERSION.SDK_INT >= 33) "" else "（系统未显示复制提示）"
        "已写入剪贴板，共 ${text.length} 字$suffix"
    }
}
