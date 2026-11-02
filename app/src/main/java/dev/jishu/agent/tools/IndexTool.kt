package dev.jishu.agent.tools

import dev.jishu.agent.core.Risk
import dev.jishu.agent.core.ToolRuntime
import dev.jishu.agent.core.ToolSpec
import org.json.JSONObject
import java.io.File

/**
 * 项目索引：一次拿到目录骨架，替代十几次 ls / glob。
 *
 * 为什么值得单独做一个工具：模型摸陌生项目的固定开销是「逐层 ls 猜结构」，
 * 每次往返都要把上一条输出重新塞回上下文。一次给出限深的树 + 规模统计，
 * 后面读文件就能直接命中，省的是往返次数和重复 token。
 *
 * 只读、不落盘为副作用，风险固定 LOW；输出过长会由 ToolRegistry 统一落盘。
 */
class ProjectIndexTool : Tool {
    override val spec = ToolSpec(
        "project_index",
        """扫一个目录并返回结构化索引：限深的目录树 + 目录/文件数量与总体积 + 主要文件类型统计。
接手陌生项目时先跑一次，比反复 ls 更快摸清结构。
规模统计（目录数/文件数/体积/类型）始终覆盖整棵树，不受 depth 限制——depth 只截断树。
自动跳过 .git / build / node_modules / __pycache__ 等无关目录（与构建产物），
输出过长会自动落盘，可用 read 带上返回的路径回看。""",
        objectSchema(
            mapOf(
                "root" to prop("string", "项目根目录，默认 ~/"),
                "depth" to prop("integer", "目录树展开深度，默认 3，范围 1..6（只影响树，不影响规模统计）"),
                "max_entries" to prop("integer", "最多列出多少个目录项，默认 200，范围 20..2000"),
            ),
            emptyList(),
        ),
        Risk.LOW,
    )

    /** 构建产物与依赖目录：统计进去只会虚增体积、挤掉真正有用的条目。 */
    private val skipDirs = setOf(
        ".git", "build", ".gradle", "node_modules", "__pycache__", ".idea",
        ".cache", "dist", "target", ".kotlin", ".git-crypt", "venv", ".venv",
    )

    override suspend fun run(args: JSONObject, rt: ToolRuntime): String {
        val root = resolvePath(rt, args.optString("root").ifBlank { "~/" })
        if (!root.exists()) throw ToolError("目录不存在：${root.absolutePath}")
        if (!root.isDirectory) throw ToolError("${root.absolutePath} 不是目录")
        val depth = args.optInt("depth", 3).coerceIn(1, 6)
        val maxEntries = args.optInt("max_entries", 200).coerceIn(20, 2000)

        val tree = StringBuilder()
        var listed = 0
        var cut = false

        fun walk(dir: File, level: Int) {
            if (level > depth || cut) return
            val children = dir.listFiles() ?: return
            // 目录在前、同类按名字排：让「结构」比「文件清单」更早被看清
            val ordered = children.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
            for (c in ordered) {
                if (c.name in skipDirs) continue
                if (c.isDirectory) {
                    if (listed < maxEntries) {
                        tree.append("  ".repeat(level - 1)).append(c.name).append("/\n")
                        listed++
                    } else cut = true
                    walk(c, level + 1)
                } else {
                    val len = c.length()
                    if (listed < maxEntries) {
                        tree.append("  ".repeat(level - 1)).append(c.name)
                        if (len > 0) tree.append("  ").append(sizeText(len))
                        tree.append('\n')
                        listed++
                    } else cut = true
                }
            }
        }
        walk(root, 1)

        // 规模统计单独全量遍历：树受 depth 限制，但「有多少目录 / 文件」必须覆盖整棵树。
        // 否则 depth=2 这类浅调用会给出「0 个文件」的假数据，模型还得再补一次 find，
        // 正好把这个工具省往返的意义抵消掉。
        val stats = scan(root)

        val sb = StringBuilder()
        sb.append("根目录：").append(root.absolutePath).append('\n')
        sb.append("规模：").append(stats.dirs).append(" 个目录 / ").append(stats.files).append(" 个文件 / ")
            .append(sizeText(stats.bytes))
            .append(
                when {
                    stats.truncated -> "（已扫 $SCAN_BUDGET 项，实际更大）"
                    stats.unreadable > 0 ->
                        "（全量，不受 depth 限制；但有 ${stats.unreadable} 个目录读不到，这个数字偏小）"
                    else -> "（全量，不受 depth 限制）"
                }
            )
            .append('\n')
        if (stats.ext.isNotEmpty()) {
            sb.append("主要类型：")
            stats.ext.entries.sortedByDescending { it.value }.take(8).forEachIndexed { i, (e, n) ->
                if (i > 0) sb.append("，")
                sb.append('.').append(e).append(' ').append(n)
            }
            sb.append('\n')
        }
        sb.append("跳过目录：").append(skipDirs.joinToString(" "))
        sb.append("\n\n")
        if (tree.isNotEmpty()) sb.append(tree) else if (stats.dirs + stats.files > 0) {
            sb.append("（depth=").append(depth).append(" 这一层没有条目；实际有 ")
                .append(stats.dirs).append(" 个目录 / ").append(stats.files)
                .append(" 个文件，把 depth 调大就能看到）\n")
        } else if (stats.unreadable > 0) {
            sb.append("（读不到内容：").append(stats.unreadable)
                .append(" 个目录拒绝访问。常见原因是本应用没有存储访问权限——")
                .append("可在系统设置里给本应用开「所有文件访问权限」，或改用能跑 shell 的通道去看）\n")
        } else sb.append("（这里没有可列出的内容）\n")
        if (cut) {
            sb.append("\n（已列出 ").append(listed).append(" 项后截断；要更细就看子目录，或调大 max_entries / depth）\n")
        }
        return sb.toString()
    }

    /** 全量规模统计结果：树渲染不看它，只被 SCAN_BUDGET 兜住。 */
    private class Stats {
        var dirs = 0
        var files = 0
        var bytes = 0L
        val ext = HashMap<String, Int>()
        var truncated = false
        /** 因权限或异常读不到的目录数：绝不能当成「空目录」静默算 0。 */
        var unreadable = 0
    }

    /**
     * 递归统计整棵树，与 depth 无关。
     *
     * 用显式栈而不是递归函数：/sdcard/Android/data 这类目录层级可以很深，
     * 递归到几百层会把调用栈打爆，而这里只是数个数，栈溢出没有任何意义。
     */
    private fun scan(root: File): Stats {
        val st = Stats()
        val stack = ArrayDeque<File>()
        stack.addLast(root)
        var budget = SCAN_BUDGET
        while (stack.isNotEmpty()) {
            val dir = stack.removeLast()
            val children = try {
                dir.listFiles()
            } catch (e: Exception) {
                null
            }
            if (children == null) {
                // 读不到（权限不足 / 目录刚被删）：不能当成「空目录」静默算 0，
                // 否则调用方会看到「0 个文件」而误以为项目是空的。
                st.unreadable++
                continue
            }
            for (c in children) {
                if (c.name in skipDirs) continue
                if (budget-- <= 0) {
                    st.truncated = true
                    return st
                }
                if (c.isDirectory) {
                    st.dirs++
                    stack.addLast(c)
                } else {
                    st.files++
                    st.bytes += c.length()
                    val e = c.extension.lowercase()
                    if (e.isNotEmpty()) st.ext[e] = (st.ext[e] ?: 0) + 1
                }
            }
        }
        return st
    }

    private companion object {
        /** 全量统计的遍历上限：防止手滑扫 /sdcard 这种超大目录时把 UI 线程拖住。 */
        const val SCAN_BUDGET = 20000
    }

    private fun sizeText(b: Long): String = when {
        b >= 1L shl 20 -> String.format("%.1f MB", b / 1048576.0)
        b >= 1L shl 10 -> String.format("%.1f KB", b / 1024.0)
        else -> "$b B"
    }
}
