package dev.jishu.agent.core

/**
 * 记忆召回排序（纯 JVM，无依赖）。
 *
 * 为什么需要：MemoryStore.query 现在只是「子串包含」过滤，命中一堆就按文件顺序返回，
 * 没有相关性排序，也没处理同 key 冲突和时间衰减。结果是"存了但关键时刻召不回"——
 * 最相关的那条可能排在末尾，被 maxItems 截断掉。
 *
 * 本文件只做**排序与消解**，不改 MemoryStore 的存储格式：
 *  - 相关性分数：关键词命中（key 权重高于 value）+ 覆盖率；
 *  - 时间衰减：越旧的记忆分数越低（半衰期可调）；
 *  - 冲突消解：同 key 只保留最新一条（按 ts）；
 *  - 稳定输出：分数相同按 key 字典序，保证可复现。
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

    /** 把查询串拆成小写词元，过滤太短的词。 */
    private fun tokens(q: String): List<String> =
        q.lowercase().split(Regex("[\\s,，。.、/]+")).filter { it.length >= 2 }.distinct()

    /**
     * 单条记忆的相关性基础分：命中多少个词元 × 位置权重。
     * key 命中权重高（key 是记忆的名字，命中它通常最相关）。
     */
    private fun relevance(entry: MemoryStore.Entry, terms: List<String>, cfg: RecallConfig): Float {
        if (terms.isEmpty()) return 0f
        val k = entry.key.lowercase()
        val v = entry.value.lowercase()
        val kind = entry.kind.lowercase()
        var score = 0f
        for (t in terms) {
            if (k.contains(t)) score += cfg.keyWeight
            else if (v.contains(t)) score += 1.0f
            if (kind.contains(t)) score += 0.3f
        }
        // 覆盖率奖励：命中的词元比例（全命中比只中一个更相关）
        val hitCount = terms.count { k.contains(it) || v.contains(it) || kind.contains(it) }
        return score * (1f + hitCount.toFloat() / terms.size)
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
        return unique.asSequence()
            .map { e ->
                val base = relevance(e, terms, cfg)
                val score = if (terms.isEmpty()) timeFactor(e.ts, now, cfg)
                            else base * timeFactor(e.ts, now, cfg)
                ScoredMemory(e, score)
            }
            .filter { it.score > 0f }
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
}
