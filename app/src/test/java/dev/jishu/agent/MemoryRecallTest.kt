package dev.jishu.agent

import dev.jishu.agent.core.MemoryStore
import dev.jishu.agent.core.MemoryRecall
import dev.jishu.agent.core.RecallConfig
import org.junit.Assert.*
import org.junit.Test

/** 记忆召回排序单测：相关性、时间衰减、冲突消解。 */
class MemoryRecallTest {

    private fun entry(key: String, value: String, kind: String = "fact", ts: Long = 1000L) =
        MemoryStore.Entry(key, value, kind, ts)

    private val NOW = 100_000L

    @Test
    fun dedupe_keepsNewest() {
        val entries = listOf(
            entry("theme", "旧值", ts = 100L),
            entry("theme", "新值", ts = 900L),
            entry("model", "deepseek", ts = 500L),
        )
        val out = MemoryRecall.dedupeByKey(entries)
        assertEquals(2, out.size)
        assertEquals("新值", out.first { it.key == "theme" }.value)
    }

    @Test
    fun recall_keyHitOutranksValueHit() {
        val entries = listOf(
            entry("其他key", "里面提到 deepseek 这个词", ts = NOW),
            entry("deepseek配置", "模型相关", ts = NOW),
        )
        val out = MemoryRecall.recall("deepseek", entries, now = NOW)
        assertEquals(2, out.size)
        // key 命中的排前面（keyWeight=2）
        assertTrue(out[0].entry.key.contains("deepseek"))
        assertTrue(out[0].score > out[1].score)
    }

    @Test
    fun recall_coverageBonus() {
        val entries = listOf(
            entry("a", "只中一个 deepseek", ts = NOW),
            entry("b", "deepseek 和 chat 都命中", ts = NOW),
        )
        val out = MemoryRecall.recall("deepseek chat", entries, now = NOW)
        assertEquals("b", out[0].entry.key)
    }

    @Test
    fun recall_timeDecay() {
        val cfg = RecallConfig(halfLifeMs = 1000L, minTimeFactor = 0.2f)
        val entries = listOf(
            entry("fresh", "deepseek", ts = NOW),
            entry("stale", "deepseek", ts = NOW - 5000L),
        )
        val out = MemoryRecall.recall("deepseek", entries, now = NOW, cfg = cfg)
        assertEquals("fresh", out[0].entry.key)
        assertTrue(out[0].score > out[1].score)
        // 老记忆分数 = 新记忆分数 × 最低时间系数（两者相关性相同，只差时间）
        assertEquals(out[0].score * 0.2f, out[1].score, 0.01f)
    }

    @Test
    fun recall_stableOrderOnTie() {
        val entries = listOf(
            entry("beta", "deepseek", ts = NOW),
            entry("alpha", "deepseek", ts = NOW),
        )
        val out = MemoryRecall.recall("deepseek", entries, now = NOW)
        assertEquals("alpha", out[0].entry.key) // 同分按 key 字典序
    }

    @Test
    fun recall_emptyQuery_returnsTimeOrdered() {
        val entries = listOf(
            entry("old", "x", ts = 100L),
            entry("new", "y", ts = NOW),
        )
        val out = MemoryRecall.recall("", entries, now = NOW)
        assertEquals(2, out.size)
        assertEquals("new", out[0].entry.key)
    }

    @Test
    fun recall_limit() {
        val entries = (1..10).map { entry("k$it", "deepseek", ts = NOW) }
        val out = MemoryRecall.recall("deepseek", entries, now = NOW, limit = 3)
        assertEquals(3, out.size)
    }

    @Test
    fun recallEntries_stripsScore() {
        val entries = listOf(entry("theme", "deepseek 配置", ts = NOW))
        val out = MemoryRecall.recallEntries("deepseek", entries, now = NOW)
        assertEquals("deepseek 配置", out[0].value)
    }
}
