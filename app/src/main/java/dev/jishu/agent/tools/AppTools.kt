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
 * 应用管理单入口：list / launch / stop / clear。
 *
 * list 走 PackageManager（不依赖 root、响应快），需要 Manifest 的 QUERY_ALL_PACKAGES；
 * stop / clear 走 am force-stop / pm clear，需要 root。
 */
class AppTool(private val ctx: Context) : Tool {

    override val spec = ToolSpec(
        "app",
        """应用管理。action：
list 列出已安装应用（可用 query 按包名/应用名模糊过滤，system=true 含系统应用，limit 默认 50）
launch 启动应用（package）
stop 强制停止，等同「强行停止」（package，需 root；系统应用停了可能被自动拉起）
clear 清除全部数据，不可撤销，会清登录态/缓存（package + confirm=true，需 root）""",
        objectSchema(
            mapOf(
                "action" to prop("string", "操作", listOf("list", "launch", "stop", "clear")),
                "package" to prop("string", "应用包名，如 com.tencent.mm（list 之外都要）"),
                "query" to prop("string", "按包名或应用名模糊过滤（list 用，留空表示全部）"),
                "system" to prop("boolean", "是否包含系统应用，默认 false（list 用）"),
                "limit" to prop("integer", "最多返回多少个，默认 50，上限 200（list 用）"),
                "confirm" to prop("boolean", "必须传 true 才执行清除（clear 用）"),
            ),
            listOf("action"),
        ),
        Risk.HIGH,
    )

    /** 按 action 定级：clear 不可撤销，stop 改运行态，launch 会切前台，list 只读。 */
    override fun riskFor(args: JSONObject): Risk = when (args.optString("action").trim().lowercase()) {
        "list" -> Risk.LOW
        "clear" -> Risk.HIGH
        else -> Risk.MEDIUM
    }

    override suspend fun run(args: JSONObject, rt: ToolRuntime): String {
        val action = args.optString("action").trim().lowercase()
        return when (action) {
            "list" -> list(args)
            "launch" -> launch(args, rt)
            "stop" -> stop(args, rt)
            "clear" -> clear(args, rt)
            else -> throw ToolError("action 只支持 list/launch/stop/clear，收到「$action」")
        }
    }

    private suspend fun list(args: JSONObject): String = withContext(Dispatchers.IO) {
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
        buildString {
            append("共 ${apps.size} 个应用")
            if (apps.size > limit) append("，只显示前 $limit 个")
            append('\n')
            apps.take(limit).forEach { (ai, label) ->
                append(ai.packageName).append("  ").append(label.ifBlank { "-" }).append('\n')
            }
            append("\n用 app(action=\"launch\", package=包名) 打开；action=\"stop\" 强制停止。")
        }
    }

    private suspend fun launch(args: JSONObject, rt: ToolRuntime): String = withContext(Dispatchers.IO) {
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
            // startActivity 只是过一次 binder，不必占整个工具调用的线程；
            // 真正要挪走的，是下面兜底（resolve-activity + am start）最长 30 秒的阻塞等待。
            // 之前整个函数包在 Dispatchers.Main 里，兜底一触发就把主线程钉死 20 秒，
            // 表现为助手正在跑任务时 App「无响应」、任务被系统打断。
            withContext(Dispatchers.Main) { ctx.startActivity(intent) }
            "已启动 $pkg"
        } catch (e: Exception) {
            // 兜底不能用 monkey：实测 `monkey -p X -c LAUNCHER 1` 注入的事件会让 WindowManager
            // 认为用户旋转了屏幕（Display rotation changed to ROTATION_90），系统随之把
            // accelerometer_rotation 写成 1——表现为「助手启动 App 时自动旋转被打开了」。
            // 改成先解析出 LAUNCHER 组件、再用 am start -n 拉起，同样不需要 root。
            val brief = rt.shell(
                "cmd package resolve-activity --brief -a android.intent.action.MAIN " +
                    "-c android.intent.category.LAUNCHER $pkg | tail -1",
                false, 10, null,
            ).let { (it.stdout + it.stderr).lineSequence().map(String::trim).lastOrNull { s -> s.contains('/') } }
            if (!brief.isNullOrBlank()) {
                val o = rt.shell("am start -n $brief", false, 20, null)
                if (o.code == 0) return@withContext "已通过 am start 启动 $pkg（$brief）"
                throw ToolError(
                    "启动失败：${e.message}；am start 兜底也失败：${(o.stdout + o.stderr).trim().take(300)}"
                )
            }
            throw ToolError(
                "启动失败：${e.message}；解析 $pkg 的 LAUNCHER 组件也没成功（cmd package resolve-activity 无输出）"
            )
        }
    }

    /** am force-stop 需要 root 身份。 */
    private suspend fun stop(args: JSONObject, rt: ToolRuntime): String {
        val pkg = requirePackage(args)
        val o = rt.shell("am force-stop $pkg", true, 30, null)
        val text = (o.stdout + o.stderr).trim()
        if (o.code != 0) {
            throw ToolError("停止失败（exit=${o.code}）：${text.take(400).ifEmpty { "无输出，可能没有 root" }}")
        }
        return "已强制停止 $pkg" + if (text.isNotBlank()) "（$text）" else ""
    }

    /** pm clear 同样需要 root，且不可撤销。 */
    private suspend fun clear(args: JSONObject, rt: ToolRuntime): String {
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
