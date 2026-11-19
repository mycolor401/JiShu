package dev.jishu.agent.tools

import dev.jishu.agent.core.Prefs
import dev.jishu.agent.core.Risk
import dev.jishu.agent.core.TOOL_OUTPUT_SOFT_LIMIT
import dev.jishu.agent.core.ToolRuntime
import dev.jishu.agent.core.ToolSpec
import org.json.JSONObject

/**
 * 机枢的「万能手」：Linux shell。
 * - root=true 走 su -c（真 root，本宿主特权）
 * - 配了 prootPrefix 时自动包进 proot 容器（如 proot-distro login ubuntu --）
 * 风险分级：普通命令 MEDIUM；root / 破坏性命令自动升 HIGH，每次都要求人工确认。
 */
class ShellTool(private val prefs: Prefs) : Tool {

    override val spec = ToolSpec(
        name = "sh",
        description = """在 Android 设备的 Linux shell 中执行命令。
适用：查看系统状态、操作文件、跑脚本、调用 toybox/pm/am/settings 等系统命令、装依赖。
默认非 root 身份，只能访问本 App 私有目录与已授权共享存储；需要其他应用/系统目录、改系统设置、pm/am 操作时传 root=true。
输出超过 ${TOOL_OUTPUT_SOFT_LIMIT} 字会截断落盘并在返回里给路径，可用 read 分段查看；交互式命令（vim/top）会挂到超时，不要用。""",
        schema = objectSchema(
            props = mapOf(
                "command" to prop("string", "要执行的 shell 命令，可多行；支持管道与 &&"),
                "root" to prop("boolean", "是否以 root 执行（su -c）。默认 false"),
                "timeout" to prop("integer", "超时秒数，1–900，默认 ${prefs.shellTimeout}"),
                "workdir" to prop("string", "工作目录，默认 App 的 files 目录"),
            ),
            required = listOf("command"),
        ),
        risk = Risk.MEDIUM,
    )

    private val destructive = listOf(
        "rm -rf /", "rm -rf /*", "mkfs", "dd if=", "> /dev/block", "chmod -R 777 /",
        "pm uninstall", "pm clear", "settings put", "reboot", "shutdown", "wipe",
        "fastboot", "flash", "mount -o rw,remount", "am force-stop",
    )

    override fun riskFor(args: JSONObject): Risk {
        val cmd = args.optString("command")
        val root = args.optBoolean("root", prefs.useRootByDefault)
        return if (root || destructive.any { cmd.contains(it, ignoreCase = true) }) Risk.HIGH
        else Risk.MEDIUM
    }

    override suspend fun run(args: JSONObject, rt: ToolRuntime): String {
        val cmd = args.optString("command").trim()
        if (cmd.isEmpty()) throw ToolError("command 不能为空")
        val root = args.optBoolean("root", prefs.useRootByDefault)
        val timeout = args.optInt("timeout", prefs.shellTimeout).coerceIn(1, 900)
        val wd = args.optString("workdir").takeIf { it.isNotBlank() }

        val outcome = rt.shell(cmd, root, timeout, wd)
        val sb = StringBuilder()
        sb.append("exit=").append(outcome.code)
        if (outcome.timedOut) sb.append("（超时 ${timeout}s，进程已终止）")
        if (root) sb.append(" [root]")
        sb.append('\n')
        if (outcome.stdout.isNotBlank()) {
            sb.append("--- stdout ---\n").append(outcome.stdout.trimEnd()).append('\n')
        }
        if (outcome.stderr.isNotBlank()) {
            sb.append("--- stderr ---\n").append(outcome.stderr.trimEnd()).append('\n')
        }
        if (outcome.stdout.isBlank() && outcome.stderr.isBlank()) sb.append("（无输出）\n")
        return sb.toString()
    }
}
