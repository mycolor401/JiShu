package dev.jishu.agent.tools

import android.content.Context
import dev.jishu.agent.core.NotifyBootstrap
import dev.jishu.agent.core.NotifyBus
import dev.jishu.agent.core.Risk
import dev.jishu.agent.core.ToolRuntime
import dev.jishu.agent.core.ToolSpec
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 读取最近收到的系统通知。 */
class NotifyListTool(private val ctx: Context) : Tool {

    override val spec = ToolSpec(
        name = "notify_list",
        description = """列出最近收到的通知（谁发了什么消息、哪个应用推送）。
用途：用户说「刚才谁给我发消息」「看看有什么通知」时使用。
需要「通知使用权」，未授权时若设备已 root 会自动开启（否则请提示用户去设置里授权）。
只能看到本应用启动之后收到的通知。""",
        schema = objectSchema(
            props = mapOf(
                "limit" to prop("integer", "最多返回多少条，默认 20，上限 100"),
                "app" to prop("string", "只看某个应用（匹配应用名或包名，包含即可），如「微信」「com.tencent.mm」"),
            ),
            required = emptyList(),
        ),
        risk = Risk.MEDIUM,
    )

    override suspend fun run(args: JSONObject, rt: ToolRuntime): String {
        if (!NotifyBootstrap.granted(ctx)) {
            val opened = runCatching { NotifyBootstrap.enableViaRoot() }
            if (opened.isFailure) {
                throw ToolError(
                    "尚无通知使用权，且自动开启失败。请到 系统设置 → 通知 → 通知使用权 里打开「机枢」" +
                        "（错误：${opened.exceptionOrNull()?.message}）"
                )
            }
            return "刚刚开启了通知使用权（系统需要几秒连接服务）。已收到 ${NotifyBus.size()} 条，" +
                "请稍等 3–5 秒后再调用一次 notify_list。"
        }

        val limit = args.optInt("limit", 20).let { if (it <= 0) 20 else it.coerceAtMost(100) }
        val appFilter = args.optString("app").trim().lowercase()

        var list = NotifyBus.recent(200)
        if (appFilter.isNotEmpty()) {
            list = list.filter {
                it.app.lowercase().contains(appFilter) || it.pkg.lowercase().contains(appFilter)
            }
        }
        if (list.isEmpty()) {
            return if (appFilter.isNotEmpty()) "没有来自「${args.optString("app")}」的通知"
            else "最近没有收到通知（可能刚启动应用，或通知使用权刚开启还没开始收集）"
        }

        val fmt = SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault())
        val shown = list.takeLast(limit)
        return buildString {
            append("最近 ${shown.size} 条通知（共收集 ${list.size} 条）：")
            shown.reversed().forEach { n ->
                val tag = if (n.ongoing) "常驻" else "通知"
                append("\n- [${fmt.format(Date(n.ts))}][$tag][${n.app}] ")
                if (n.title.isNotEmpty()) append(n.title)
                if (n.text.isNotEmpty()) {
                    if (n.title.isNotEmpty()) append("：")
                    append(n.text.take(300))
                }
            }
        }
    }
}

/** 清空已收集的通知缓存（不影响系统通知栏）。 */
class NotifyClearTool : Tool {

    override val spec = ToolSpec(
        name = "notify_clear",
        description = "清空机枢已收集的通知记录（只是本地缓存，不会动系统通知栏）。",
        schema = objectSchema(props = emptyMap(), required = emptyList()),
        risk = Risk.LOW,
    )

    override suspend fun run(args: JSONObject, rt: ToolRuntime): String {
        val n = NotifyBus.size()
        NotifyBus.clear()
        return "已清空 $n 条通知记录"
    }
}
