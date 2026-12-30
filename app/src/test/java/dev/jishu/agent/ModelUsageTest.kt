package dev.jishu.agent

import dev.jishu.agent.core.ModelUsage
import dev.jishu.agent.core.accumulateModelUsage
import dev.jishu.agent.core.usageHostOf
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 按模型分桶记账的纯逻辑单测：host 提取 / 桶累加。
 * JSON 落盘与跨天归零在 Usage 的 IO 层（org.json 是 JVM 桩，不在此覆盖）。
 */
class ModelUsageTest {

    @Test
    fun `host提取_大小写归一_带不带路径都一样`() {
        assertEquals("api.deepseek.com", usageHostOf("https://api.deepseek.com/v1"))
        assertEquals("api.deepseek.com", usageHostOf("https://API.DeepSeek.com"))
        assertEquals("api.siliconflow.cn", usageHostOf("https://api.siliconflow.cn/v1/"))
        assertEquals("127.0.0.1", usageHostOf("http://127.0.0.1:11434/v1"))
    }

    @Test
    fun `解析不了退回原串_不丢账`() {
        assertEquals("not a url", usageHostOf("not a url"))
        assertEquals("", usageHostOf(""))
    }

    @Test
    fun `新桶从零累加`() {
        val u = accumulateModelUsage(null, "api.deepseek.com", "deepseek-chat", 1000, 200, 300)
        assertEquals(1L, u.requests)
        assertEquals(1000L, u.promptTokens)
        assertEquals(200L, u.completionTokens)
        assertEquals(300L, u.cachedTokens)
        assertEquals(1200L, u.totalTokens)
        assertEquals(1L, u.todayRequests)
        assertEquals(1200L, u.todayTokens)
    }

    @Test
    fun `旧桶累加_今日字段跟着涨`() {
        val prev = ModelUsage(
            host = "h", model = "m",
            requests = 5, promptTokens = 5000, completionTokens = 1000, cachedTokens = 2000,
            todayRequests = 2, todayTokens = 800,
        )
        val u = accumulateModelUsage(prev, "h", "m", 100, 50, 0)
        assertEquals(6L, u.requests)
        assertEquals(5100L, u.promptTokens)
        assertEquals(1050L, u.completionTokens)
        assertEquals(2000L, u.cachedTokens)
        assertEquals(3L, u.todayRequests)
        assertEquals(950L, u.todayTokens)
    }

    @Test
    fun `负数归零_缓存不超过输入`() {
        val u = accumulateModelUsage(null, "h", "m", -5, -1, 999)
        assertEquals(0L, u.promptTokens)
        assertEquals(0L, u.completionTokens)
        assertEquals(0L, u.cachedTokens)
        val capped = accumulateModelUsage(null, "h", "m", 100, 10, 500)
        assertEquals(100L, capped.cachedTokens)
    }
}