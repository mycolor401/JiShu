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
 * 剪贴板读写单入口：get / set。
 *
 * 注意 Android 的系统限制（不是本 App 的 bug）：
 * - Android 10+ 只有「当前有焦点的应用」才能读剪贴板，后台读会拿到 null；
 * - 写剪贴板在后台同样可能被拒。
 * 所以这两个操作在 App 处于后台时可能失败，报错信息里会明确原因，方便换别的办法。
 */
private const val MAX_CLIP_CHARS = 8000

class ClipTool(private val ctx: Context) : Tool {

    private fun clipboard(): ClipboardManager =
        ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            ?: throw ToolError("剪贴板服务不可用")

    override val spec = ToolSpec(
        "clip",
        """系统剪贴板。action：
get 读取剪贴板文本（Android 10+ 需本应用在前台，后台读会拿到空）
set 把文本写入剪贴板（text），用户可直接粘贴到其他应用
超长内容（>8000 字）会被截断。""",
        objectSchema(
            mapOf(
                "action" to prop("string", "操作", listOf("get", "set")),
                "text" to prop("string", "要写入剪贴板的文本（set 用）"),
            ),
            listOf("action"),
        ),
        Risk.MEDIUM,
    )

    override suspend fun run(args: JSONObject, rt: ToolRuntime): String {
        val action = args.optString("action").trim().lowercase()
        return when (action) {
            "get" -> get()
            "set" -> set(args)
            else -> throw ToolError("action 只支持 get/set，收到「$action」")
        }
    }

    private suspend fun get(): String = withContext(Dispatchers.Main) {
        val cm = clipboard()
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

    private suspend fun set(args: JSONObject): String = withContext(Dispatchers.Main) {
        val text = args.optString("text")
        if (text.isEmpty()) throw ToolError("text 不能为空")
        val cm = clipboard()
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
