package dev.jishu.agent.tools

import dev.jishu.agent.core.Prefs
import dev.jishu.agent.core.Risk
import dev.jishu.agent.core.TOOL_OUTPUT_SOFT_LIMIT
import dev.jishu.agent.core.ToolRuntime
import dev.jishu.agent.core.ToolSpec
import dev.jishu.agent.core.shellOutputOk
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
        description = """在 Android 的 Linux shell 执行命令（文件/系统状态/脚本/toybox/pm/am/settings）。""",
        schema = objectSchema(
            props = mapOf(
                "command" to prop("string", "shell 命令，可多行，支持管道与 &&"),
                "root" to prop("boolean", "以 root 执行（su -c），默认 false"),
                "timeout" to prop("integer", "超时秒数，1–900，默认 ${prefs.shellTimeout}"),
                "workdir" to prop("string", "工作目录，默认 App files 目录"),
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

    /**
     * 风险分级只看**命令本身**，不看 root 开关。
     *
     * 旧口径是「root=true 就判 HIGH」，后果是灾难性的：本机 root_default=true，
     * 于是每条命令（`ls`、`cd && sed -n`、`cat`）都是 HIGH → 每条都弹窗 →
     * 用户只能一条一条点「总是允许这条命令」，设置页「已授权」列表被几十条
     * `sh·高危·逐字命令 <hash>` 塞满（实测 17 条还在涨）。这不叫安全，叫噪音：
     * 用户被训练成闭眼点允许，真正的危险命令也就混过去了。
     *
     * 现在：只有**破坏性命令**才是 HIGH（提示词里那些 + LeastPrivilege 的高危模式），
     * 其余一律 MEDIUM。MEDIUM 在自动批准档位 >= 1 时直接放行，不再打扰；
     * HIGH 仍然每次人工确认，且只有「命令前缀 / 逐字命令」粒度可授权。
     */
    override fun riskFor(args: JSONObject): Risk =
        dev.jishu.agent.core.CommandRiskPolicy.riskFor(args.optString("command"))

    /** 非零退出 / 超时算失败：让 FAIL_HINT、连败闸门、监督器与 UI 失败计数都能看到真实成败。 */
    override fun successOf(output: String): Boolean = shellOutputOk(output)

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
