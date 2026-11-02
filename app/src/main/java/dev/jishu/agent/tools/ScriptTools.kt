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

/** 把脚本仓库挂在 files 目录下：所有 script_* 工具共用同一份存储 */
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
 * 脚本库：把「每次都要重新摸索的一套点击流程」固化成可复用的脚本。
 *
 * 价值在于 token：一段 20 行的脚本，等价于模型几十次 ui_dump + ui_action，
 * 而且第二次执行是确定性的，不会因为界面上多个相同按钮就点错。
 */
class ScriptSaveTool : Tool {
    override val spec = ToolSpec(
        "script_save",
        """把一段界面自动化脚本存进脚本库（同名会覆盖更新）。
以后用 script_run 一句话就能重跑，不用再一步步摸界面。

$DSL_DOC""",
        objectSchema(
            mapOf(
                "name" to prop("string", "脚本名字，后续用它来运行（如「微信发消息」「每日签到」）"),
                "body" to prop("string", "脚本正文，多行用 \\n 分隔"),
                "description" to prop("string", "一句话说明这个脚本是干什么的"),
            ),
            listOf("name", "body"),
        ),
        Risk.LOW,
    )

    override suspend fun run(args: JSONObject, rt: ToolRuntime): String = withContext(Dispatchers.IO) {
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
        "已保存脚本「${s.name}」（${body.lines().count { it.isNotBlank() }} 行）。用 script_run(name=\"${s.name}\") 运行。"
    }
}

class ScriptListTool : Tool {
    override val spec = ToolSpec(
        "script_list",
        "列出脚本库里的所有脚本：名字、说明、行数、运行次数、最近一次结果。",
        objectSchema(emptyMap(), emptyList()),
        Risk.LOW,
    )

    override suspend fun run(args: JSONObject, rt: ToolRuntime): String = withContext(Dispatchers.IO) {
        val all = scriptStoreOf(rt).list()
        if (all.isEmpty()) return@withContext "脚本库是空的。可以用 script_save 存一个当前摸索出来的流程。"
        val fmt = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
        buildString {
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
}

class ScriptReadTool : Tool {
    override val spec = ToolSpec(
        "script_read",
        "读取一个脚本的完整内容（想看它到底怎么写的、或者要改一行再存回去时用）。",
        objectSchema(
            mapOf("name" to prop("string", "脚本名字或 id")),
            listOf("name"),
        ),
        Risk.LOW,
    )

    override suspend fun run(args: JSONObject, rt: ToolRuntime): String = withContext(Dispatchers.IO) {
        val q = args.optString("name").trim()
        val s = scriptStoreOf(rt).find(q) ?: throw ToolError("没有找到脚本「$q」，可以先 script_list 看看有哪些")
        buildString {
            appendLine("# ${s.name}" + if (s.description.isNotBlank()) " — ${s.description}" else "")
            appendLine("id: ${s.id}")
            appendLine("----")
            append(s.body)
        }
    }
}

class ScriptDeleteTool : Tool {
    override val spec = ToolSpec(
        "script_delete",
        "删除一个脚本。删之前确认名字对不对（script_list 能看全）。",
        objectSchema(
            mapOf("name" to prop("string", "脚本名字或 id")),
            listOf("name"),
        ),
        Risk.MEDIUM,
    )

    override suspend fun run(args: JSONObject, rt: ToolRuntime): String = withContext(Dispatchers.IO) {
        val q = args.optString("name").trim()
        val s = scriptStoreOf(rt).find(q) ?: throw ToolError("没有找到脚本「$q」")
        if (scriptStoreOf(rt).delete(s.id)) "已删除脚本「${s.name}」" else throw ToolError("删除失败：${s.name}")
    }
}

class ScriptRunTool : Tool {
    override val spec = ToolSpec(
        "script_run",
        """运行脚本库里的脚本，返回逐步执行日志和结果。
这是「一次摸索、长期复用」的关键：脚本跑起来是确定性的，不像现场 ui_dump 那样依赖模型每次的判断。

失败时日志会指出第几行、哪个动作、界面返回了什么，按提示改脚本或先手工把界面弄到正确状态再跑。""",
        objectSchema(
            mapOf(
                "name" to prop("string", "脚本名字或 id"),
                "dry_run" to prop("boolean", "只做语法检查，不真的执行（默认 false）"),
            ),
            listOf("name"),
        ),
        Risk.MEDIUM,
    )

    override suspend fun run(args: JSONObject, rt: ToolRuntime): String = withContext(Dispatchers.IO) {
        val q = args.optString("name").trim()
        val store = scriptStoreOf(rt)
        val s = store.find(q) ?: throw ToolError("没有找到脚本「$q」，可以先 script_list")
        if (args.optBoolean("dry_run", false)) {
            return@withContext runCatching { dev.jishu.agent.script.ScriptParser.parse(s.body) }
                .fold(
                    onSuccess = { "✓ 语法检查通过：${s.name}（${s.body.lines().count { it.isNotBlank() }} 行）" },
                    onFailure = { "✗ 语法错误：${it.message}" },
                )
        }

        val svc = A11yService.instance
        if (svc == null) {
            throw ToolError("无障碍服务未连接，脚本无法操作界面。请先在系统设置里启用机枢的无障碍服务。")
        }

        val shots = File(rt.cacheDir, "script-shots")
        val runner = ScriptRunner(
            actions = A11yScriptActions(svc),
            shotDir = shots,
        )
        val result = runner.run(s.body)
        val ok = result.startsWith("✓")
        store.recordRun(s.id, ok, result.lines().firstOrNull() ?: "", log = result)
        result
    }
}
