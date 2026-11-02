package dev.jishu.agent.tools

import dev.jishu.agent.core.Risk
import dev.jishu.agent.core.ToolRuntime
import dev.jishu.agent.core.ToolSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * 系统操作原子工具（sys_ctl）：执行一条系统命令，并**读回核验**结果。
 *
 * 与 ShellTool 的分工：ShellTool 是通用 shell，跑完就返回；sys_ctl 面向「改系统设置/属性」
 * 这类操作，执行后自动再跑一条读命令，把改后的值读回来摆事实，确认到底生没生效，
 * 省掉模型自己再 get 一次的往返，也避免「命令 exit=0 但设置没变」被误判成成功。
 *
 * 典型用法：
 *   settings put system screen_brightness 128  → 自动读回 settings get system screen_brightness
 *   setprop persist.xxx 1                       → 自动读回 getprop persist.xxx
 * 也可显式给 verify_cmd + expect 精确核验（例如 svc wifi enable 后读 dumpsys wifi）。
 */
class SysCtlTool : Tool {

    override val spec = ToolSpec(
        name = "sys_ctl",
        description = """执行一条系统操作命令，并读回核验是否生效。
适合改系统设置/属性：settings put、setprop、svc、cmd、pm 等。执行后自动再跑一条读命令对比（可用 verify_cmd/expect 覆盖）。
普通文件/构建操作用 sh；这是专门改系统状态用的，默认 root 执行。""",
        schema = objectSchema(
            props = mapOf(
                "cmd" to prop("string", "要执行的系统命令，如 settings put system screen_brightness 128"),
                "verify_cmd" to prop("string", "可选，核验用的读命令；不给则按 cmd 智能推断（settings put→get、setprop→getprop）"),
                "expect" to prop("string", "可选，期望核验输出包含的字串/值；给了就明确判定是否生效"),
                "root" to prop("boolean", "是否 root 执行，默认 true"),
                "timeout" to prop("integer", "超时秒数，默认 30"),
            ),
            required = listOf("cmd"),
        ),
        risk = Risk.HIGH,
    )

    override suspend fun run(args: JSONObject, rt: ToolRuntime): String = withContext(Dispatchers.IO) {
        val cmd = args.optString("cmd").trim()
        if (cmd.isEmpty()) throw ToolError("cmd 不能为空")
        val root = args.optBoolean("root", true)
        val timeout = args.optInt("timeout", 30).coerceIn(1, 300)
        val verifyCmd = args.optString("verify_cmd").trim().ifBlank { inferVerify(cmd) }
        val expect = args.optString("expect").trim()

        val sb = StringBuilder()
        val o1 = rt.shell(cmd, root, timeout, null)
        sb.append("$ ").append(cmd).append(if (root) "  [root]" else "").append('\n')
        sb.append("exit=").append(o1.code)
        if (o1.timedOut) sb.append("（超时 ${timeout}s，进程已终止）")
        sb.append('\n')
        if (o1.stdout.isNotBlank()) sb.append(o1.stdout.trimEnd()).append('\n')
        if (o1.stderr.isNotBlank()) sb.append("[stderr] ").append(o1.stderr.trimEnd()).append('\n')

        // 命令本身就没成功，没必要读回；直接把失败信息给模型，别假装生效。
        if (o1.code != 0) {
            sb.append("\n⚠️ 命令执行失败（exit=${o1.code}），未做读回核验。请检查命令写法或权限。")
            return@withContext sb.toString()
        }
        if (verifyCmd.isBlank()) {
            sb.append("\n（未推断出读回命令，也未提供 verify_cmd；无法自动核验。需要确认请补 verify_cmd + expect）")
            return@withContext sb.toString()
        }

        val o2 = rt.shell(verifyCmd, root, timeout, null)
        val readBack = o2.stdout.trim()
        sb.append("\n$ ").append(verifyCmd).append("   # 读回核验\n")
        sb.append("exit=").append(o2.code).append('\n')
        if (readBack.isNotBlank()) sb.append(readBack).append('\n') else sb.append("（无输出）\n")

        if (expect.isNotEmpty()) {
            if (readBack.contains(expect)) {
                sb.append("\n✅ 已确认生效：读回值包含期望的「$expect」。")
            } else {
                sb.append("\n⚠️ 已执行但读回值不含期望的「$expect」（读回：${readBack.ifBlank { "空" }}）。可能未生效、需重启、或该设置项需其他权限。")
            }
        } else {
            sb.append("\n请对照上面的读回值，判断是否已生效。")
        }
        return@withContext sb.toString()
    }

    /** 从写命令推断对应的读命令；识别不了返回空串（调用方据此跳过核验）。 */
    private fun inferVerify(cmd: String): String {
        val parts = cmd.trim().split(Regex("\\s+"))
        return when {
            parts.size >= 4 && parts[0] == "settings" && parts[1] == "put" ->
                "settings get ${parts[2]} ${parts[3]}"
            parts.size >= 3 && parts[0] == "setprop" ->
                "getprop ${parts[1]}"
            else -> ""
        }
    }
}
