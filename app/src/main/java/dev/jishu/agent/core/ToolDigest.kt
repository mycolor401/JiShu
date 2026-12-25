package dev.jishu.agent.core

/**
 * 工具折叠行「一行结论」的纯逻辑（可 JVM 单测）。
 *
 * 借鉴 Eta：折叠时不能只给「跑了 N 个工具」——那等于什么都没说。
 * 失败给原因，成功给输出里最有信息量的一行（终端取最后一行，其它取第一条正文行）。
 * 常态成功不占行（返回空串）——没有信息就不占版面。
 */

/** 工具自带的头部行：exit=0 / --- stdout --- / stdout: 这类不算内容。 */
private val TOOL_HEADER = Regex("^(exit=|exit code|---|stdout|stderr)", RegexOption.IGNORE_CASE)

/**
 * 从工具输出里挑「一行结论」。
 *
 * @param ok 工具是否成功
 * @param output 工具输出原文
 * @param maxChars 截断长度（超出加省略号）
 * @return 一行人话；没有可说的返回空串（调用方据此不占行）
 */
fun toolConclusion(ok: Boolean, output: String, maxChars: Int = 64): String {
    val lines = output.lineSequence().map { it.trim() }.filter { it.isNotBlank() }.toList()
    if (lines.isEmpty()) return ""
    val pick = if (ok) {
        // 成功：终端类取最后一行（结论在后面），其它取第一条非头部行
        val body = lines.filterNot { TOOL_HEADER.containsMatchIn(it) }
        body.lastOrNull() ?: lines.last()
    } else {
        // 失败：取第一条非头部行——那就是失败原因
        lines.firstOrNull { !TOOL_HEADER.containsMatchIn(it) } ?: lines.first()
    }
    val flat = pick.replace(Regex("\\s+"), " ").trim()
    if (flat.isEmpty()) return ""
    return if (flat.length <= maxChars) flat else flat.take(maxChars) + "…"
}

/**
 * 工具是否需要「慢工具」计时提示（超过阈值才显示秒数）。
 * 阈值 3 秒：比这更快的一闪而过，写出来只是噪声。
 */
fun isSlowTool(ms: Long, thresholdMs: Long = 3000L): Boolean = ms >= thresholdMs

/**
 * 连续同工具分组（借鉴 Eta：连续调用同一工具合并为一个节点）。
 *
 * @param names 按时间序的工具名（null 视为独立的占位名，不与任何合并）
 * @return 半开区间 [start, end) 的分组，顺序与输入一致
 *
 * 规则：相邻且名字相同才合并（中间夹了别的工具就断组）；
 * 名字为空的不合并——否则一堆没名字的会莫名其妙挤成一组。
 */
data class ToolRun(val start: Int, val end: Int, val name: String) {
    val count: Int get() = end - start
}

fun groupConsecutiveTools(names: List<String?>): List<ToolRun> {
    if (names.isEmpty()) return emptyList()
    val out = ArrayList<ToolRun>()
    var i = 0
    while (i < names.size) {
        val n = names[i]
        var j = i + 1
        // 有名字才继续找同名相邻项
        if (!n.isNullOrBlank()) {
            while (j < names.size && names[j] == n) j++
        }
        out.add(ToolRun(i, j, n ?: "工具"))
        i = j
    }
    return out
}