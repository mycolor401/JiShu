package dev.jishu.agent.tools

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import dev.jishu.agent.core.Risk
import dev.jishu.agent.core.ToolRuntime
import dev.jishu.agent.core.ToolSpec
import dev.jishu.agent.core.safe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** 包名只允许字母数字点下划线，避免模型拼出的字符串直接进 shell 造成注入。 */
private fun requirePackage(args: JSONObject): String {
    val pkg = args.optString("package").trim()
    if (pkg.isEmpty()) throw ToolError("package 不能为空")
    if (!Regex("^[A-Za-z0-9._]+$").matches(pkg)) {
        throw ToolError("包名不合法：$pkg（只允许字母、数字、点、下划线）")
    }
    return pkg
}

/**
 * 列出已安装应用。
 * 走 PackageManager 而不是 `pm list packages`：不依赖 root，响应也快。
 * 需要 Manifest 里的 QUERY_ALL_PACKAGES 才能看到全部包（Android 11+ 包可见性限制）。
 */
class AppListTool(private val ctx: Context) : Tool {

    override val spec = ToolSpec(
        name = "app_list",
        description = """列出手机上已安装的应用（包名 + 应用名）。
用途：用户说「打开微信」「把那个游戏关了」时，先用它确认包名，再用 app_launch / app_stop。
query 可按包名或应用名模糊过滤（不区分大小写）。""",
        schema = objectSchema(
            props = mapOf(
                "query" to prop("string", "按包名或应用名模糊过滤，可留空表示全部"),
                "system" to prop("boolean", "是否包含系统应用，默认 false"),
                "limit" to prop("integer", "最多返回多少个，默认 50，上限 200"),
            ),
            required = emptyList(),
        ),
        risk = Risk.LOW,
    )

    override suspend fun run(args: JSONObject, rt: ToolRuntime): String = withContext(Dispatchers.IO) {
        val q = args.optString("query").trim().lowercase()
        val withSystem = args.optBoolean("system", false)
        val limit = args.optInt("limit", 50).coerceIn(1, 200)
        val pm = ctx.packageManager
        val apps = pm.getInstalledApplications(0)
            .filter { withSystem || (it.flags and ApplicationInfo.FLAG_SYSTEM) == 0 }
            .map { it to safe("app.label:${it.packageName}", "") { pm.getApplicationLabel(it).toString() } }
            .filter { (ai, label) ->
                q.isEmpty() || ai.packageName.lowercase().contains(q) || label.lowercase().contains(q)
            }
            .sortedBy { it.second }
        if (apps.isEmpty()) return@withContext "没有匹配的应用（query=${q.ifEmpty { "空" }}）"
        val sb = StringBuilder()
        sb.append("共 ${apps.size} 个应用")
        if (apps.size > limit) sb.append("，只显示前 $limit 个")
        sb.append('\n')
        apps.take(limit).forEach { (ai, label) ->
            sb.append(ai.packageName).append("  ").append(label.ifBlank { "-" }).append('\n')
        }
        sb.append("\n用 app_launch(package=包名) 打开；app_stop(package=包名) 强制停止。")
        sb.toString()
    }
}

/** 启动应用：优先走 PackageManager 的启动意图，拿不到再用 monkey 兜底。 */
class AppLaunchTool(private val ctx: Context) : Tool {

    override val spec = ToolSpec(
        name = "app_launch",
        description = """启动一个应用。
用途：用户说「打开微信」时使用；不知道包名就先调 app_list 查。
失败时自动用 monkey 兜底尝试一次。""",
        schema = objectSchema(
            props = mapOf("package" to prop("string", "应用包名，如 com.tencent.mm")),
            required = listOf("package"),
        ),
        risk = Risk.MEDIUM,
    )

    override suspend fun run(args: JSONObject, rt: ToolRuntime): String = withContext(Dispatchers.Main) {
        val pkg = requirePackage(args)
        val pm = ctx.packageManager
        val intent = pm.getLaunchIntentForPackage(pkg)
        if (intent == null) {
            // 没有 LAUNCHER 入口的包（系统组件、服务型应用）只能给模型一条明确出路
            throw ToolError(
                "应用 $pkg 没有可启动的入口（可能不是普通应用）。" +
                    "可以先用 sh 执行 `cmd package resolve-activity --brief $pkg` 查它的 Activity。"
            )
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            ctx.startActivity(intent)
            "已启动 $pkg"
        } catch (e: Exception) {
            val o = rt.shell("monkey -p $pkg -c android.intent.category.LAUNCHER 1", false, 20, null)
            if (o.code == 0) "已通过 monkey 启动 $pkg"
            else throw ToolError(
                "启动失败：${e.message}；monkey 兜底也失败：${(o.stdout + o.stderr).trim().take(300)}"
            )
        }
    }
}

/** 强制停止应用：am force-stop 需要 root 身份。 */
class AppStopTool(private val ctx: Context) : Tool {

    override val spec = ToolSpec(
        name = "app_stop",
        description = """强制停止一个应用（相当于系统设置里的「强行停止」）。
需要 root。用途：用户说「把 xx 关掉」「结束那个应用」。
注意：部分系统应用被停后会被系统自动拉起。""",
        schema = objectSchema(
            props = mapOf("package" to prop("string", "应用包名")),
            required = listOf("package"),
        ),
        risk = Risk.MEDIUM,
    )

    override suspend fun run(args: JSONObject, rt: ToolRuntime): String {
        val pkg = requirePackage(args)
        val o = rt.shell("am force-stop $pkg", true, 30, null)
        val text = (o.stdout + o.stderr).trim()
        if (o.code != 0) {
            throw ToolError("停止失败（exit=${o.code}）：${text.take(400).ifEmpty { "无输出，可能没有 root" }}")
        }
        return "已强制停止 $pkg" + if (text.isNotBlank()) "（$text）" else ""
    }
}

/** 清除应用数据：pm clear 同样需要 root，且不可撤销，风险 HIGH。 */
class AppClearTool(private val ctx: Context) : Tool {

    override val spec = ToolSpec(
        name = "app_clear",
        description = """清除一个应用的全部数据（等同于「清除数据」，不可撤销）。
需要 root。会删掉该应用的登录态、缓存、本地文件。
只在用户明确要求「清空 xx 的数据」时使用；不确定就先问。""",
        schema = objectSchema(
            props = mapOf(
                "package" to prop("string", "应用包名"),
                "confirm" to prop("boolean", "必须传 true，表示确认这是不可撤销操作"),
            ),
            required = listOf("package", "confirm"),
        ),
        risk = Risk.HIGH,
    )

    override suspend fun run(args: JSONObject, rt: ToolRuntime): String {
        val pkg = requirePackage(args)
        if (!args.optBoolean("confirm", false)) {
            throw ToolError("这是不可撤销操作，需要传 confirm=true 才会执行")
        }
        val o = rt.shell("pm clear $pkg", true, 60, null)
        val text = (o.stdout + o.stderr).trim()
        if (o.code != 0) {
            throw ToolError("清除失败（exit=${o.code}）：${text.take(400).ifEmpty { "无输出，可能没有 root" }}")
        }
        return "已清除 $pkg 的数据" + if (text.isNotBlank()) "（$text）" else ""
    }
}
