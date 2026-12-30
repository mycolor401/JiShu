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

    @Test
    fun recall_chineseQuery_matchesByBigrams() {
        val entries = listOf(
            entry("常用模型", "deepseek chat", ts = NOW),
            entry("喜欢的颜色", "偏深色主题，不喜欢亮色", kind = "preference", ts = NOW),
        )
        // 查询是口语化整句，和记忆名/内容没有连续子串，靠「喜欢 / 主题」等 2-gram 命中
        val out = MemoryRecall.recall("我喜欢什么主题", entries, now = NOW)
        assertEquals(1, out.size)
        assertEquals("喜欢的颜色", out[0].entry.key)
    }

    @Test
    fun recall_chineseSingleChar() {
        val entries = listOf(
            entry("宠物", "养了一只橘猫，名字叫团子", ts = NOW),
            entry("常用模型", "deepseek chat", ts = NOW),
        )
        val out = MemoryRecall.recall("猫", entries, now = NOW)
        assertEquals(1, out.size)
        assertEquals("宠物", out[0].entry.key)
    }

    @Test
    fun recall_emptyQuery_newestFirstEvenWhenBothDecayed() {
        // 两条都超过半衰期很多，时间系数都被压到 minTimeFactor；仍应按更新时间倒序，
        // 不能因为分数打平就按 key 字典序把旧条目排到前面。
        val cfg = RecallConfig(halfLifeMs = 10L, minTimeFactor = 0.2f)
        val entries = listOf(
            entry("aaaOld", "旧", ts = 100L),
            entry("zzzNew", "新", ts = 900L),
        )
        val out = MemoryRecall.recall("", entries, now = 1000L, cfg = cfg)
        assertEquals("zzzNew", out[0].entry.key)
    }

    @Test
    fun recall_dedupesSameKeyBeforeScoring() {
        val entries = listOf(
            entry("theme", "旧值", ts = 100L),
            entry("theme", "新值", ts = 900L),
            entry("other", "x", ts = 500L),
        )
        val out = MemoryRecall.recall("", entries, now = 1000L)
        assertEquals(2, out.size)
        assertEquals("新值", out.first { it.entry.key == "theme" }.entry.value)
    }

    @Test
    fun digest_newestFirstAndCountsRemaining() {
        val entries = listOf(
            entry("k1", "v1", ts = 1L),
            entry("k2", "v2", ts = 2L),
            entry("k3", "v3", ts = 3L),
        )
        // 每行 "- [fact] k3：v3" 长度 14；maxChars=29 恰好放下 2 行（含换行符）
        val digest = MemoryRecall.buildDigest(entries, maxChars = 29, maxItems = 30, now = 10L)
        assertTrue(digest.contains("k3"))
        assertTrue(digest.contains("k2"))
        assertFalse(digest.contains("k1"))
        assertTrue(digest.indexOf("k3") < digest.indexOf("k2"))
        assertTrue(digest.contains("另有 1 条"))
    }

    @Test
    fun digest_respectsMaxItemsAndRemaining() {
        val entries = (1..5).map { entry("k$it", "v$it", ts = it.toLong()) }
        val digest = MemoryRecall.buildDigest(entries, maxChars = 1000, maxItems = 2, now = 10L)
        assertTrue(digest.contains("k5"))
        assertTrue(digest.contains("k4"))
        assertFalse(digest.contains("k3"))
        assertFalse(digest.contains("k1"))
        assertTrue(digest.contains("另有 3 条"))
    }

    @Test
    fun digest_dedupesSameKey() {
        val entries = listOf(
            entry("theme", "旧", ts = 1L),
            entry("theme", "新", ts = 9L),
        )
        val digest = MemoryRecall.buildDigest(entries, maxChars = 1000, maxItems = 30, now = 10L)
        assertTrue(digest.contains("新"))
        assertFalse(digest.contains("旧"))
        assertFalse(digest.contains("另有"))
    }
}
