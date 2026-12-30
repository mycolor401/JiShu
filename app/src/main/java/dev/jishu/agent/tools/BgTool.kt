package dev.jishu.agent.tools

import dev.jishu.agent.core.Prefs
import dev.jishu.agent.core.Risk
import dev.jishu.agent.core.Safe
import dev.jishu.agent.core.ToolRuntime
import dev.jishu.agent.core.ToolSpec
import dev.jishu.agent.core.safe
import dev.jishu.agent.core.safeOrNull
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile

/**
 * 后台进程：起长驻命令、看它的输出、结束它。
 *
 * 端侧智能体真正缺的是「时间」—— 一次对话里等待一个 30 秒的脚本很浪费，
 * 更常见的需求是「先挂着跑，我干别的，回头给我看结果」。
 * 这里用 nohup 把命令脱离出来，输出落到文件，随时 tail。
 */
class BgTool(private val prefs: Prefs) : Tool {

    override val spec = ToolSpec(
        "bg",
        """后台进程管理：start 启长驻命令（返回 pid/日志路径，经 /system/bin/sh），list/log/kill 查看与结束。
启动后等 1-2 秒再 log 看报错。任务随 App 进程存亡，跨重启用「定时任务」。""",
        objectSchema(
            mapOf(
                "action" to prop("string", "动作", listOf("start", "list", "log", "kill")),
                "command" to prop("string", "start 使用：要执行的 shell 命令"),
                "id" to prop("string", "log / kill 使用：任务 id"),
                "lines" to prop("integer", "log 使用：输出行数，默认 80"),
                "root" to prop("boolean", "是否用 root 执行，默认跟随设置里的 root 开关"),
            ),
            listOf("action"),
        ),
        Risk.MEDIUM,
    )

    /**
     * bg 也能跑任意 shell 命令（start 会把 command 写进脚本再 nohup 执行），
     * 而它原来只声明了 Risk.MEDIUM、没有 riskFor ⇒ 在自动批准档位 >= 1 时
     * **零弹窗**（自动放行 MEDIUM），root 默认又是 true ⇒ 等于一条免审批的 root 后门。
     * 这里补上分级，口径与 ShellTool 一致：破坏性命令才 HIGH。
     */
    override fun riskFor(args: JSONObject): Risk {
        if (args.optString("action").trim().lowercase() != "start") return Risk.MEDIUM
        val cmd = args.optString("command")
        if (cmd.isBlank()) return Risk.MEDIUM
        return dev.jishu.agent.core.CommandRiskPolicy.riskFor(cmd)
    }

    override suspend fun run(args: JSONObject, rt: ToolRuntime): String {
        val dir = File(rt.filesDir, "bg").apply { mkdirs() }
        val reg = File(dir, "registry.jsonl")
        val useRoot = args.optBoolean("root", prefs.useRootByDefault)

        return when (val action = args.optString("action", "list").lowercase()) {
            "start" -> {
                val cmd = args.optString("command").trim()
                if (cmd.isEmpty()) throw ToolError("start 需要 command 参数")
                val id = "bg" + System.currentTimeMillis().toString().takeLast(6)
                val script = File(dir, "$id.sh")
                val log = File(dir, "$id.log")
                script.writeText("#!/system/bin/sh\n$cmd\n")
                log.writeText("")
                // nohup + & ：命令脱离当前 shell，父进程退出后继续跑
                val wrapped = "nohup sh ${script.absolutePath} >> ${log.absolutePath} 2>&1 < /dev/null & echo \$!"
                val out = rt.shell(wrapped, useRoot, 20, null)
                val pid = out.stdout.lineSequence()
                    .map { it.trim() }
                    .lastOrNull { it.isNotEmpty() && it.all(Char::isDigit) }
                    ?: ""
                if (pid.isEmpty()) {
                    throw ToolError("启动失败：${out.stdout.take(400).ifBlank { "没有拿到 pid（exit=${out.code}）" }}")
                }
                append(reg, JSONObject().apply {
                    put("id", id); put("pid", pid); put("cmd", cmd)
                    put("root", useRoot); put("ts", System.currentTimeMillis())
                    put("log", log.absolutePath)
                })
                buildString {
                    append("已在后台启动（${if (useRoot) "root" else "app"} 权限）\n")
                    append("id：$id\npid：$pid\n命令：$cmd\n日志：${log.absolutePath}\n")
                    append("提示：等 1-2 秒再 bg log 看有没有报错；不再需要时 bg kill。")
                }
            }

            "list" -> {
                val items = entries(reg)
                if (items.isEmpty()) return "当前没有后台任务。"
                buildString {
                    append("共 ${items.size} 个后台任务：\n")
                    items.forEach { o ->
                        val pid = o.optString("pid")
                        val alive = alive(rt, pid, o.optBoolean("root", false))
                        val mins = ((System.currentTimeMillis() - o.optLong("ts")) / 60000).coerceAtLeast(0)
                        append("- ${o.optString("id")}  pid=$pid  ${if (alive) "运行中" else "已结束"}  ${mins}分钟前  ${o.optString("cmd").take(60)}\n")
                    }
                }
            }

            "log" -> {
                val id = args.optString("id").ifBlank { entries(reg).lastOrNull()?.optString("id") ?: "" }
                if (id.isBlank()) throw ToolError("没有可查看的任务；先 bg start")
                val o = entries(reg).lastOrNull { it.optString("id") == id }
                    ?: throw ToolError("找不到任务 $id")
                val log = File(o.optString("log"))
                if (!log.isFile) throw ToolError("日志文件不存在：${log.absolutePath}")
                val n = args.optInt("lines", 80).coerceIn(10, 500)
                "任务 $id 最近 $n 行（${if (alive(rt, o.optString("pid"), o.optBoolean("root", false))) "运行中" else "已结束"}）：\n" +
                    tail(log, n)
            }

            "kill" -> {
                val id = args.optString("id").ifBlank { entries(reg).lastOrNull()?.optString("id") ?: "" }
                if (id.isBlank()) throw ToolError("没有可结束的任务")
                val o = entries(reg).lastOrNull { it.optString("id") == id }
                    ?: throw ToolError("找不到任务 $id")
                val pid = o.optString("pid")
                val root = o.optBoolean("root", false)
                if (!alive(rt, pid, root)) return "任务 $id（pid=$pid）已经不在运行了。"
                val out = rt.shell("kill -TERM $pid 2>/dev/null; sleep 0.3; kill -0 $pid 2>/dev/null && kill -9 $pid; echo done", root, 15, null)
                "已结束任务 $id（pid=$pid）"
            }

            else -> throw ToolError("不支持的 action：$action（可用 start / list / log / kill）")
        }
    }

    private fun entries(reg: File): List<JSONObject> = safe("bg.entries:${reg.name}", emptyList<JSONObject>()) {
        reg.readLines().filter { it.isNotBlank() }.mapNotNull {
            safeOrNull("bg.entry.parse:$it") { JSONObject(it) }
        }.takeLast(40)
    }

    private fun append(reg: File, o: JSONObject) {
        runCatching {
            // 记录超过 60 条就只保留最近 40 条，避免无限膨胀
            if (reg.isFile && reg.readLines().size > 60) {
                val keep = reg.readLines().filter { it.isNotBlank() }.takeLast(40)
                reg.writeText(keep.joinToString("\n") + "\n")
            }
            reg.appendText(o.toString() + "\n")
        }.onFailure { Safe.warn("bg.registry.append", it) }
    }

    private fun alive(rt: ToolRuntime, pid: String, root: Boolean): Boolean {
        if (pid.isBlank()) return false
        val out = safeOrNull("bg.alive:$pid") { rt.shell("kill -0 $pid 2>/dev/null && echo Y || echo N", root, 10, null) }
            ?: return false
        return out.stdout.contains("Y")
    }

    private fun tail(f: File, lines: Int): String {
        return runCatching {
            RandomAccessFile(f, "r").use { raf ->
                val len = raf.length()
                val max = 200L * 1024
                val start = (len - max).coerceAtLeast(0)
                raf.seek(start)
                val buf = ByteArray((len - start).toInt())
                raf.readFully(buf)
                val text = String(buf, Charsets.UTF_8)
                val all = text.split('\n')
                all.takeLast(lines + 1).joinToString("\n").ifBlank { "（暂无输出）" }
            }
        }.getOrElse { e -> "（读取日志失败：${e.message}）" }
    }
}
