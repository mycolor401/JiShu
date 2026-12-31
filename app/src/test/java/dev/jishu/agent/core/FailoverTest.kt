package dev.jishu.agent.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 备用档案故障转移判定测试。
 * 切错的代价不对称：该切不切只是报错，不该切乱切会重复内容/重复执行工具，
 * 所以「吐过内容绝不切、配置类错误不切」这两条必须钉死。
 */
class FailoverTest {

    @Test
    fun `建连失败 429 5xx 切备用`() {
        assertTrue(Failover.eligible(0, connectFailure = true, emittedContent = false))
        assertTrue(Failover.eligible(429, connectFailure = false, emittedContent = false))
        assertTrue(Failover.eligible(500, connectFailure = false, emittedContent = false))
        assertTrue(Failover.eligible(503, connectFailure = false, emittedContent = false))
        assertTrue(Failover.eligible(599, connectFailure = false, emittedContent = false))
    }

    @Test
    fun `配置类错误不切`() {
        assertFalse(Failover.eligible(400, connectFailure = false, emittedContent = false))
        assertFalse(Failover.eligible(401, connectFailure = false, emittedContent = false))
        assertFalse(Failover.eligible(403, connectFailure = false, emittedContent = false))
        assertFalse(Failover.eligible(404, connectFailure = false, emittedContent = false))
        // 无分类的失败（流中途/鉴权）不切
        assertFalse(Failover.eligible(0, connectFailure = false, emittedContent = false))
    }

    @Test
    fun `吐过内容绝不切`() {
        assertFalse(Failover.eligible(0, connectFailure = true, emittedContent = true))
        assertFalse(Failover.eligible(429, connectFailure = false, emittedContent = true))
        assertFalse(Failover.eligible(503, connectFailure = false, emittedContent = true))
    }

    @Test
    fun `解析备用档案`() {
        val main = ModelProfile(id = "m1", name = "主", fallbackProfileId = "m2")
        val backup = ModelProfile(id = "m2", name = "备")
        assertEquals(backup, Failover.resolve(listOf(main, backup), main))
        // 没填 / 指向自己 / 指向已删除：一律不转移
        assertNull(Failover.resolve(listOf(main, backup), main.copy(fallbackProfileId = "")))
        assertNull(Failover.resolve(listOf(main, backup), main.copy(fallbackProfileId = "m1")))
        assertNull(Failover.resolve(listOf(main), main))
    }
}
