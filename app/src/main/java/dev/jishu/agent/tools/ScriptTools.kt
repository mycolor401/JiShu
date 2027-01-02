package dev.jishu.agent.tools

import dev.jishu.agent.core.Risk
import dev.jishu.agent.core.ToolRuntime
import dev.jishu.agent.core.ToolSpec
import dev.jishu.agent.gui.A11yService
import dev.jishu.agent.script.A11yScriptActions
import dev.jishu.agent.script.ScriptRunner
import dev.jishu.agent.script.ScriptStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 把脚本仓库挂在 files 目录下：脚本工具共用同一份存储 */
internal fun scriptStoreOf(rt: ToolRuntime): ScriptStore = ScriptStore(rt.filesDir)

private val DSL_DOC = """
语法：一行一条语句，缩进 2 个空格（禁 Tab），# 开头是注释。
动作：launch(pkg)  wait(ms)  click_text(t)  click_id(id)  click_desc(d)  click_xy(x,y)  long_press(x,y[,ms])  input_text(t)  swipe(x,y,x2,y2[,ms])  back()  home()  recents()  notifications()  screenshot()  log(msg)
条件函数：find_text(t)  find_id(id)  find_desc(d)  package_is(pkg)，可组合 and / or / not
变量：var name = "张三"，用 ${'$'}name 取值，字符串内也能插值
分支：if find_text("在线"): / elif / else:
循环：repeat 3:   while find_text("更多") max_iterations 20:   break
跳转：label loop … goto loop（只能跳顶层 label，用于无限流）
等待/断言：wait_for(text="首页", timeout=15000)   assert_text("已发送", timeout=5000)
注意：click_* 找不到控件会立刻中断脚本；不确定控件在不在时，先用 if find_text(...) 包一层。
"""

/**
 * 脚本库单入口：save / list / read / run / delete。
 *
 * 价值在于 token：一段 20 行的脚本，等价于模型几十次 ui_dump + ui_action，
 * 而且第二次执行是确定性的，不会因为界面上多个相同按钮就点错。
 */
class ScriptTool(private val appCtx: android.content.Context) : Tool {

    override val spec = ToolSpec(
        "script",
        """界面脚本库，一次摸索、长期复用。action：
save 存脚本（name+body 必填，同名覆盖，存前校验语法）
list 列出全部脚本（行数/运行次数/上次结果）
read 读完整正文（name）
run 运行脚本（name；dry_run=true 只做语法检查），返回逐步日志
delete 删除脚本（name）
$DSL_DOC""",
        objectSchema(
            mapOf(
                "action" to prop("string", "操作", listOf("save", "list", "read", "run", "delete")),
                "name" to prop("string", "脚本名或 id（除 list 外都要）"),
                "body" to prop("string", "脚本正文，多行用 \\n 分隔（save 用）"),
                "description" to prop("string", "一句话说明用途（save 用）"),
                "dry_run" to prop("boolean", "只做语法检查，不执行（run 用）"),
            ),
            listOf("action"),
        ),
        Risk.MEDIUM,
    )

    /**
     * 按内容分级（复审 P2/修复方向 6）：run 的脚本里带 click/input 这类等价
     * ui_action HIGH 的动作 → HIGH；save 升 MEDIUM（写脚本库影响后续 run）。
     */
    override fun riskFor(args: JSONObject): Risk {
        return when (args.optString("action").trim().lowercase()) {
            "list", "read" -> Risk.LOW
            "run" -> {
                val name = args.optString("name").trim()
                val body = runCatching {
                    ScriptStore(appCtx.filesDir).find(name)?.body ?: ""
                }.getOrDefault("")
                if (Regex("""\b(click_text|click_id|click_desc|click_xy|long_press|input_text)\b""")
                        .containsMatchIn(body)
                ) Risk.HIGH else Risk.MEDIUM
            }
            else -> Risk.MEDIUM
        }
    }

    override suspend fun run(args: JSONObject, rt: ToolRuntime): String {
        val action = args.optString("action").trim().lowercase()
        return withContext(Dispatchers.IO) {
            when (action) {
                "save" -> save(args, rt)
                "list" -> list(rt)
                "read" -> read(args, rt)
                "run" -> runScript(args, rt)
                "delete" -> delete(args, rt)
                else -> throw ToolError("action 只支持 save/list/read/run/delete，收到「$action」")
            }
        }
    }

    private fun save(args: JSONObject, rt: ToolRuntime): String {
        val name = args.optString("name").trim()
        val body = args.optString("body")
        if (name.isEmpty()) throw ToolError("name 不能为空")
        if (body.isBlank()) throw ToolError("body 不能为空")
        // 先解析一遍：存进去的脚本语法必须是好的，否则用户点了运行才发现写错
        runCatching { dev.jishu.agent.script.ScriptParser.parse(body) }
            .onFailure { throw ToolError("脚本语法有误，未保存：${it.message}") }

        val s = scriptStoreOf(rt).save(
            name = name,
            body = body,
            description = args.optString("description"),
        )
        return "已保存脚本「${s.name}」（${body.lines().count { it.isNotBlank() }} 行）。" +
            "用 script(action=\"run\", name=\"${s.name}\") 运行。"
    }

    private fun list(rt: ToolRuntime): String {
        val all = scriptStoreOf(rt).list()
        if (all.isEmpty()) {
            return "脚本库是空的。可以用 script(action=\"save\") 存一个当前摸索出来的流程。"
        }
        val fmt = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
        return buildString {
            appendLine("共 ${all.size} 个脚本：")
            all.forEach { s ->
                append("• ").append(s.name)
                append("（").append(s.body.lines().count { it.isNotBlank() }).append(" 行")
                append("，运行 ").append(s.runCount).append(" 次")
                if (s.lastRunAt > 0) append("，上次 ").append(fmt.format(Date(s.lastRunAt)))
                append("）")
                if (s.lastStatus.startsWith("fail")) append(" ⚠ ").append(s.lastStatus)
                if (s.description.isNotBlank()) append(" — ").append(s.description)
                appendLine()
            }
        }.trimEnd()
    }

    private fun read(args: JSONObject, rt: ToolRuntime): String {
        val q = args.optString("name").trim()
        if (q.isEmpty()) throw ToolError("要读哪个脚本？传 name")
        val s = scriptStoreOf(rt).find(q)
            ?: throw ToolError("没有找到脚本「$q」，可以先 script(action=\"list\") 看看有哪些")
        return buildString {
            appendLine("# ${s.name}" + if (s.description.isNotBlank()) " — ${s.description}" else "")
            appendLine("id: ${s.id}")
            appendLine("----")
            append(s.body)
        }
    }

    private fun delete(args: JSONObject, rt: ToolRuntime): String {
        val q = args.optString("name").trim()
        if (q.isEmpty()) throw ToolError("要删哪个脚本？传 name")
        val store = scriptStoreOf(rt)
        val s = store.find(q) ?: throw ToolError("没有找到脚本「$q」")
        if (!store.delete(s.id)) throw ToolError("删除失败：${s.name}")
        return "已删除脚本「${s.name}」"
    }

    private suspend fun runScript(args: JSONObject, rt: ToolRuntime): String {
        val q = args.optString("name").trim()
        if (q.isEmpty()) throw ToolError("要运行哪个脚本？传 name")
        val store = scriptStoreOf(rt)
        val s = store.find(q) ?: throw ToolError("没有找到脚本「$q」，可以先 script(action=\"list\")")

        if (args.optBoolean("dry_run", false)) {
            return runCatching { dev.jishu.agent.script.ScriptParser.parse(s.body) }
                .fold(
                    onSuccess = { "✓ 语法检查通过：${s.name}（${s.body.lines().count { it.isNotBlank() }} 行）" },
                    onFailure = { "✗ 语法错误：${it.message}" },
                )
        }

        val svc = A11yService.instance
            ?: throw ToolError("无障碍服务未连接，脚本无法操作界面。请先在系统设置里启用机枢的无障碍服务。")

        val runner = ScriptRunner(
            actions = A11yScriptActions(svc),
            shotDir = File(rt.cacheDir, "script-shots"),
        )
        val result = runner.run(s.body)
        store.recordRun(s.id, result.startsWith("✓"), result.lines().firstOrNull() ?: "", log = result)
        return result
    }
}
