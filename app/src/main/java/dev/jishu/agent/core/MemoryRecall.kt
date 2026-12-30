package dev.jishu.agent.core

/**
 * 记忆召回排序（纯 JVM，无依赖）。
 *
 * 为什么需要：MemoryStore 原本只有「子串包含」过滤，命中一堆就按文件顺序返回，
 * 没有相关性排序，也没处理同 key 冲突和时间衰减。结果是"存了但关键时刻召不回"——
 * 最相关的那条可能排在末尾，被 maxItems 截断掉。
 *
 * 本文件只做**分词、排序与消解**，不改 MemoryStore 的存储格式：
 *  - 分词：英文/数字按词，中文连续段拆成 2-gram（单字查询保留单字）；
 *    之前只按空白/标点切，中文整句变成一个词元，换个说法就召不回。
 *  - 相关性分数：关键词命中（key 权重高于 value）+ 覆盖率；
 *  - 时间衰减：越旧的记忆分数越低（半衰期可调）；
 *  - 冲突消解：同 key 只保留最新一条（按 ts）；
 *  - 稳定输出：分数相同按 key 字典序，保证可复现。
 *  - 空查询：直接按最近更新（ts 倒序）返回，不再用可能被压到同一档的时间系数排序。
 */

/** 打分配置。 */
data class RecallConfig(
    /** 时间半衰期（毫秒）；越大衰减越慢。默认 30 天。 */
    val halfLifeMs: Long = 30L * 24 * 60 * 60 * 1000,
    /** key 命中相对 value 命中的权重倍数。 */
    val keyWeight: Float = 2.0f,
    /** 时间衰减的最低系数（避免老记忆直接归零）。 */
    val minTimeFactor: Float = 0.2f,
)

/** 带分数的召回结果。 */
data class ScoredMemory(
    val entry: MemoryStore.Entry,
    val score: Float,
)

object MemoryRecall {

    /** 单次查询最多保留的词元数，避免长句把打分拖成 O(词元×记忆数) 的无谓开销。 */
    private const val MAX_TOKENS = 24

    private fun isCjk(c: Char): Boolean =
        c in '\u4E00'..'\u9FFF' || c in '\u3400'..'\u4DBF' || c in '\uF900'..'\uFAFF'

    /**
     * 把查询串拆成小写词元。
     *  - 英文/数字：按词（≥2 字符；整句只有一个单字符时才保留它，例如查 "a"）；
     *  - 中文连续段：长度 ≥2 时拆成连续 2-gram（「喜欢的颜色」→ 喜欢/欢的/的颜/颜色）；
     *    单字段保留单字（例如查「猫」）；
     *  - 空白与标点只做分隔符。
     */
    internal fun tokens(q: String): List<String> {
        val s = q.lowercase()
        val out = LinkedHashSet<String>()
        val singles = LinkedHashSet<String>()
        val latin = StringBuilder()
        var cjkRun = StringBuilder()

        fun flushLatin() {
            if (latin.isEmpty()) return
            val w = latin.toString()
            latin.setLength(0)
            if (w.length >= 2) out.add(w) else if (w.isNotEmpty()) singles.add(w)
        }

        fun flushCjk() {
            if (cjkRun.isEmpty()) return
            val run = cjkRun.toString()
            cjkRun = StringBuilder()
            if (run.length == 1) {
                out.add(run)
            } else {
                for (i in 0 until run.length - 1) out.add(run.substring(i, i + 2))
            }
        }

        for (ch in s) {
            when {
                isCjk(ch) -> {
                    flushLatin()
                    cjkRun.append(ch)
                }
                ch.isLetterOrDigit() -> {
                    flushCjk()
                    latin.append(ch)
                }
                else -> {
                    flushLatin()
                    flushCjk()
                }
            }
        }
        flushLatin()
        flushCjk()
        // 只有整句没切出任何多字词元时，才退回单字符词元（比如用户只输入了一个字母）
        if (out.isEmpty()) out.addAll(singles)
        return out.toList().take(MAX_TOKENS)
    }

    /**
     * 单条记忆的相关性基础分：命中词元按位置加权，再乘覆盖率奖励。
     * key 命中权重高（key 是记忆的名字，命中它通常最相关）。
     */
    private fun relevance(entry: MemoryStore.Entry, terms: List<String>, cfg: RecallConfig): Float {
        if (terms.isEmpty()) return 0f
        val k = entry.key.lowercase()
        val v = entry.value.lowercase()
        val kind = entry.kind.lowercase()
        var score = 0f
        var hit = 0
        for (t in terms) {
            var touched = false
            if (k.contains(t)) {
                score += cfg.keyWeight
                touched = true
            } else if (v.contains(t)) {
                score += 1.0f
                touched = true
            }
            if (kind.contains(t)) {
                score += 0.3f
                touched = true
            }
            if (touched) hit++
        }
        if (score <= 0f) return 0f
        // 覆盖率奖励：命中的词元比例（全命中比只中一个更相关）
        return score * (1f + hit.toFloat() / terms.size)
    }

    /** 时间衰减：exp(-ln2 * age / halfLife)，压到 [minTimeFactor, 1]。 */
    private fun timeFactor(ts: Long, now: Long, cfg: RecallConfig): Float {
        if (cfg.halfLifeMs <= 0 || ts <= 0) return 1f
        val age = (now - ts).coerceAtLeast(0)
        val f = Math.exp(-Math.log(2.0) * age.toDouble() / cfg.halfLifeMs).toFloat()
        return f.coerceAtLeast(cfg.minTimeFactor)
    }

    /**
     * 冲突消解：同 key 只保留 ts 最大的一条（MemoryStore.save 本就覆盖同 key，
     * 但导入的旧文件可能残留重复，这里兜底）。
     */
    fun dedupeByKey(entries: List<MemoryStore.Entry>): List<MemoryStore.Entry> =
        entries.groupBy { it.key }.values.mapNotNull { group -> group.maxByOrNull { it.ts } }

    /**
     * 召回并排序。
     * @param query 查询词
     * @param entries 候选记忆（通常是 MemoryStore.all()）
     * @param now 当前时间戳（单测传入固定值保证可复现）
     * @param limit 最多返回几条
     */
    fun recall(
        query: String,
        entries: List<MemoryStore.Entry>,
        now: Long = System.currentTimeMillis(),
        limit: Int = 10,
        cfg: RecallConfig = RecallConfig(),
    ): List<ScoredMemory> {
        val terms = tokens(query)
        val unique = dedupeByKey(entries)
        if (terms.isEmpty()) {
            // 空查询 / 纯标点：按最近更新优先（ts 倒序），同为旧条目也不会被时间系数拉平后乱序
            return unique
                .sortedWith(compareByDescending<MemoryStore.Entry> { it.ts }.thenBy { it.key })
                .take(limit)
                .map { e -> ScoredMemory(e, timeFactor(e.ts, now, cfg)) }
        }
        return unique.asSequence()
            .mapNotNull { e ->
                val base = relevance(e, terms, cfg)
                if (base <= 0f) null else ScoredMemory(e, base * timeFactor(e.ts, now, cfg))
            }
            .sortedWith(compareByDescending<ScoredMemory> { it.score }.thenBy { it.entry.key })
            .take(limit)
            .toList()
    }

    /** 只取 Entry，丢掉分数（方便直接喂给 promptDigest 之类）。 */
    fun recallEntries(
        query: String,
        entries: List<MemoryStore.Entry>,
        now: Long = System.currentTimeMillis(),
        limit: Int = 10,
        cfg: RecallConfig = RecallConfig(),
    ): List<MemoryStore.Entry> = recall(query, entries, now, limit, cfg).map { it.entry }

    /**
     * 生成注入系统提示的记忆摘要（纯函数，可单测）。
     *
     * 与旧版差异：
     *  - 先按最近更新排序再取前 [maxItems] 条，预算不够时截掉的是更旧的，最新记忆不会被挤掉；
     *  - 同 key 去重，条数与剩余条数都按去重后的真实数量算；
     *  - 「另有 N 条」写的是**未展示的剩余条数**（旧版误写成记忆总数）。
     */
    fun buildDigest(
        entries: List<MemoryStore.Entry>,
        maxChars: Int = 1000,
        maxItems: Int = 30,
        now: Long = System.currentTimeMillis(),
    ): String {
        if (entries.isEmpty()) return ""
        val unique = dedupeByKey(entries)
        val picked = recallEntries("", unique, now = now, limit = maxItems)
        if (picked.isEmpty()) return ""
        val sb = StringBuilder()
        var appended = 0
        for (e in picked) {
            val line = "- [${e.kind}] ${e.key}：${e.value}"
            if (appended > 0 && sb.length + 1 + line.length > maxChars) break
            if (appended > 0) sb.append('\n')
            sb.append(line)
            appended++
        }
        val remaining = unique.size - appended
        if (remaining > 0) {
            sb.append("\n- …（另有 ").append(remaining).append(" 条，用 memory(action=\"query\") 查）")
        }
        return sb.toString()
    }
}
