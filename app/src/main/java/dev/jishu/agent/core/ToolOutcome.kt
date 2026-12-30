package dev.jishu.agent.core

/**
 * 工具输出文本的成败判定（纯 JVM，可单测）。
 *
 * 为什么需要单独收口：ToolRegistry.execute 默认只要 run() 没抛异常就记 ok=true，
 * 但 sh / build_apk / sysctl 这类工具为了把退出码和完整日志交给模型，失败时并不抛异常，
 * 只把失败写进返回文本。若不在这里识别，失败会被当成成功：
 *  - FAIL_HINT（换路引导）不会追加；
 *  - 同工具同参数连败闸门（gateRepeatedFailure）永远看到成功、计数清零；
 *  - Supervisor 的 STUCK / BUILD_FAIL 永远不触发；
 *  - UI / 用量里的工具成功率失真。
 */

/**
 * sh 工具输出：首行形如 `exit=0` / `exit=124（超时 30s，进程已终止） [root]`。
 * exit=0 且没有超时标记才算成功；首行不是 exit=… 的旧格式/其它文本按成功处理，避免误伤。
 */
fun shellOutputOk(output: String): Boolean {
    val first = output.lineSequence().firstOrNull()?.trim().orEmpty()
    if (!first.startsWith("exit=")) return true
    if (first.contains("超时")) return false
    val code = first.removePrefix("exit=").takeWhile { it.isDigit() || it == '-' }
    return code == "0"
}

/**
 * build_apk 输出：脚本只有在 gradle 退出码为 0 时才打印 ===BUILD_OK===。
 * 找不到这个标记（含超时、启动失败、构建失败）一律按失败。
 */
fun buildOutputOk(output: String): Boolean = output.contains("===BUILD_OK===")

/**
 * sysctl 命令 + 读回核验工具：写命令失败（文本里明确写「命令执行失败（exit=…）」）
 * 或读回值不含期望（「已执行但读回值不含期望」）都算失败。
 */
fun sysCtlOutputOk(output: String): Boolean =
    !output.contains("命令执行失败（exit=") && !output.contains("已执行但读回值不含期望")
