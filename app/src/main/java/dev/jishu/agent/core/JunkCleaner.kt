package dev.jishu.agent.core

/**
 * 私有目录垃圾清理：分类规则（纯函数，可 JVM 单测）。
 *
 * 背景：机枢干完活经常留下构建日志、代码备份、工具输出、截图、一次性脚本，
 * 越攒越多（实测 tmp 73M / checkpoints 94M / shots 31M）。这里把「什么算垃圾、
 * 留多久」定成显式规则，扫描与删除在 UI 的 IO 协程里按规则执行。
 *
 * 安全边界（规则层就锁死，不靠调用方自觉）：
 *  - 只认列出的目录与文件名形态，其余一律返回 null（rootfs/repos/memory.json/
 *    credentials/skills/构建脚本等永远不会命中）；
 *  - 每类都有保留期：新文件不动，正在干的活不会被清掉；
 *  - 检查点按目录整体判定，目录 mtime 即最后一次写入时间。
 */

/** 一条待清理项。path 是绝对路径；size 对目录是递归合计。 */
data class JunkItem(val path: String, val size: Long, val category: String)

private const val DAY = 86400_000L

/**
 * 判定一个文件/目录是不是垃圾。
 * @param parent 相对 files 的父目录名（""=files 根；cache 下用 "cache/xxx"）
 * @param name 文件/目录名
 * @param isDir 是否目录
 * @param ageMs 距最后修改的毫秒数
 * @return 类别名；null = 不是垃圾，不许删
 */
fun classifyJunk(parent: String, name: String, isDir: Boolean, ageMs: Long): String? {
    when (parent) {
        "tmp" -> {
            if (!isDir && name.endsWith(".log") && ageMs > DAY) return "构建与运行日志"
            val backup = name.endsWith(".kt") || name.contains(".before") ||
                name.contains(".bak") || name.endsWith(".gradle.bak1366")
            if (!isDir && backup && ageMs > 3 * DAY) return "代码备份"
            if (isDir && name.startsWith("apkchk") && ageMs > 3 * DAY) return "临时产物"
        }
        "tool_out" -> if (!isDir && ageMs > DAY) return "工具输出缓存"
        "shots" -> if (!isDir && ageMs > 3 * DAY) return "历史截图"
        "bg" -> if (!isDir && name.endsWith(".log") && ageMs > 3 * DAY) return "后台任务日志"
        "checkpoints" -> if (isDir && ageMs > 7 * DAY) return "过期检查点"
        "cache/script-shots", "cache/rule-shots" ->
            if (!isDir && ageMs > DAY) return "脚本截图"
        "" -> {
            if (isDir) return null
            // 一次性 UI 修补脚本：do_/fix_/scan_ 等前缀 + .py，干完活就没用了
            val scratch = Regex("^(do_|fix_|scan_|wire_|add_|remove_|clean_|rollback_|fade_).*\\.py$")
            if (scratch.matches(name) && ageMs > 3 * DAY) return "一次性脚本"
            // 根目录的 .kt 是写进项目前的中转副本，项目里才是事实源
            if (name.endsWith(".kt") && ageMs > 3 * DAY) return "源码中转副本"
            if (name in setOf("logcat_all.txt", "_exectest") && ageMs > 3 * DAY) return "调试残留"
        }
    }
    return null
}

/** 扫描范围：只进这些目录（相对 files；"" 表示根目录的散文件，不递归进子目录）。 */
val junkScanDirs = listOf("tmp", "tool_out", "shots", "bg", "checkpoints", "cache/script-shots", "cache/rule-shots", "")

/** 字节数转人话（B/K/M/G，一位小数）。纯函数。 */
fun humanSize(bytes: Long): String {
    val b = bytes.coerceAtLeast(0)
    return when {
        b < 1024 -> "${b}B"
        b < 1024 * 1024 -> String.format(java.util.Locale.US, "%.1fK", b / 1024.0)
        b < 1024L * 1024 * 1024 -> String.format(java.util.Locale.US, "%.1fM", b / (1024.0 * 1024))
        else -> String.format(java.util.Locale.US, "%.2fG", b / (1024.0 * 1024 * 1024))
    }
}