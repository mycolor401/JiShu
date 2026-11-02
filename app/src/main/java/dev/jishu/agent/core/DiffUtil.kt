package dev.jishu.agent.core

/**
 * 写文件前的改动预览。
 *
 * 目的很具体：审批弹窗里让用户看到「这次到底要改哪几行」，而不是只看到一个 160 字的
 * 参数预览。模型要覆盖一个 800 行的配置文件时，参数预览里只有文件名和开头几行新内容，
 * 用户点「允许」其实是在盲签 —— 这是真实发生过的误覆盖来源。
 *
 * 实现上刻意不追求完整 diff：
 *  - 只做行级 LCS，不做字符级精细对齐（文件里改一个字就整行标红，够用来判断风险）；
 *  - 超长文件退化成统计摘要，避免在手机上做 O(n·m) 的 DP 把 UI 卡住；
 *  - 输出有硬上限，避免把几万行差异塞进弹窗。
 */
object DiffUtil {

    /** LCS 的动态规划上限（单元数）。超出就走统计摘要。 */
    private const val MAX_CELLS = 1_500_000

    /** 默认最多展示的 diff 行数（不含统计头）。 */
    private const val DEFAULT_MAX_LINES = 80

    /** 变更块前后各保留的上下文行数。 */
    private const val CONTEXT = 2

    data class Stats(val added: Int, val removed: Int) {
        val isEmpty: Boolean get() = added == 0 && removed == 0
        fun label(): String = "+$added −$removed"
    }

    /** 只算增删行数，用于「小改动也值得提示」的判断与状态栏展示。 */
    fun stats(oldText: String, newText: String): Stats {
        val a = oldText.lines()
        val b = newText.lines()
        var same = 0
        val counts = HashMap<String, Int>()
        a.forEach { counts[it] = (counts[it] ?: 0) + 1 }
        for (line in b) {
            val c = counts[line] ?: 0
            if (c > 0) {
                same++
                counts[line] = c - 1
            }
        }
        return Stats(added = b.size - same, removed = a.size - same)
    }

    /**
     * 生成 unified 风格的预览。
     *
     * @return 空串表示没有可见差异（内容完全相同）；否则返回带统计头的多行文本。
     */
    fun preview(
        oldText: String,
        newText: String,
        maxLines: Int = DEFAULT_MAX_LINES,
    ): String {
        if (oldText == newText) return ""
        val a = oldText.split('\n')
        val b = newText.split('\n')
        val st = stats(oldText, newText)
        val head = "共 ${st.added} 行新增、${st.removed} 行删除"
        if (st.isEmpty) return head

        // 规模过大：不做逐行对齐，只给摘要 + 新内容开头，避免 ANR
        if (a.size.toLong() * b.size.toLong() > MAX_CELLS) {
            return buildString {
                append(head).append("\n（文件较长，仅显示摘要）\n")
                append("改动前的开头：\n")
                a.take(3).forEach { append("  ").append(it.take(120)).append('\n') }
                append("改动后的开头：\n")
                b.take(3).forEach { append("  ").append(it.take(120)).append('\n') }
            }.trimEnd()
        }

        val ops = lcsOps(a, b)
        return buildString {
            append(head).append('\n')
            var shown = 0
            var i = 0
            while (i < ops.size && shown < maxLines) {
                val op = ops[i]
                if (op.kind == ' ') {
                    // 上下文：只在它后面紧邻变更时才值得显示，且合并连续上下文
                    val nextChanged = i + 1 < ops.size && ops[i + 1].kind != ' '
                    if (nextChanged) {
                        for (k in (i - CONTEXT + 1).coerceAtLeast(0)..i) {
                            if (ops[k].kind == ' ' && !ops[k].emitted) {
                                ops[k].emitted = true
                                append("  ").append(ops[k].text.take(200)).append('\n')
                                shown++
                            }
                        }
                    }
                    i++
                    continue
                }
                append(if (op.kind == '+') "+ " else "- ").append(op.text.take(200)).append('\n')
                shown++
                // 变更后补一点上下文
                var k = i + 1
                var ctx = 0
                while (k < ops.size && ops[k].kind == ' ' && ctx < CONTEXT) {
                    append("  ").append(ops[k].text.take(200)).append('\n')
                    shown++
                    ctx++
                    k++
                }
                i = k
            }
            if (i < ops.size) append("…（差异过长，已截断展示）\n")
        }.trimEnd()
    }

    private class Op(val kind: Char, val text: String) {
        var emitted = false
    }

    /** 标准 LCS 回溯，输出 ' '/'+'/'-' 序列。 */
    private fun lcsOps(a: List<String>, b: List<String>): List<Op> {
        val n = a.size
        val m = b.size
        val dp = Array(n + 1) { IntArray(m + 1) }
        for (i in n - 1 downTo 0) {
            for (j in m - 1 downTo 0) {
                dp[i][j] = if (a[i] == b[j]) dp[i + 1][j + 1] + 1
                else maxOf(dp[i + 1][j], dp[i][j + 1])
            }
        }
        val out = ArrayList<Op>(n + m)
        var i = 0
        var j = 0
        while (i < n && j < m) {
            when {
                a[i] == b[j] -> { out.add(Op(' ', a[i])); i++; j++ }
                dp[i + 1][j] >= dp[i][j + 1] -> { out.add(Op('-', a[i])); i++ }
                else -> { out.add(Op('+', b[j])); j++ }
            }
        }
        while (i < n) { out.add(Op('-', a[i])); i++ }
        while (j < m) { out.add(Op('+', b[j])); j++ }
        return out
    }
}
