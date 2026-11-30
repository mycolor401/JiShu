package dev.jishu.agent

import dev.jishu.agent.core.ChatMessage
import dev.jishu.agent.core.Role
import dev.jishu.agent.core.TOOL_OUTPUT_SOFT_LIMIT
import dev.jishu.agent.core.TRUNC_NOTICE_MARK
import dev.jishu.agent.core.ToolCall
import dev.jishu.agent.core.UsageSnapshot
import dev.jishu.agent.core.estimateHistoryTokens
import dev.jishu.agent.core.estimateTokens
import dev.jishu.agent.core.sanitizeHistory
import dev.jishu.agent.core.trimToolOutput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.8.0 成本优化的回归测试。
 *
 * 这些函数直接决定「每轮发给模型多少字」，写错一个就会静默多花钱或少给上下文，
 * 而界面上看不出异常 —— 所以必须有单测钉住边界。
 */
class CostTest {

    /* ---------------- trimToolOutput：长工具输出截断 ---------------- */

    @Test
    fun `短的输出原样返回，不做任何加工`() {
        val s = "total 0\ndrwxr-xr-x 2 root root 40 cache"
        assertSame(s, trimToolOutput(s))
    }

    @Test
    fun `正好等于上限时也不截断`() {
        val s = "x".repeat(TOOL_OUTPUT_SOFT_LIMIT)
        assertEquals(TOOL_OUTPUT_SOFT_LIMIT, trimToolOutput(s).length)
        assertFalse(trimToolOutput(s).contains("中间省略"))
    }

    @Test
    fun `超长输出保留头尾并注明省略量`() {
        // 头尾放可识别的标记，中间是可被丢掉的大块内容
        // 纯色区要长于实际保留区（默认上限 8000 → 头 4800、尾 3200），
        // 否则中段字符会渗进头部，就测不出「中段被丢弃」了
        val head = "HEAD_" + "h".repeat(5000)
        val mid = "M".repeat(20000)
        val tail = "t".repeat(5000) + "_TAIL"
        val s = head + mid + tail
        val out = trimToolOutput(s)

        assertTrue("必须保留开头", out.startsWith("HEAD_"))
        assertTrue("必须保留结尾（报错和汇总都在末尾）", out.endsWith("_TAIL"))
        assertTrue("必须标记已截断", out.contains(TRUNC_NOTICE_MARK))
        assertTrue("必须说明省略了多少", out.contains("中段省略"))
        assertTrue("必须给原文总长度，模型才知道要不要再查", out.contains("原文共 ${s.length} 字符"))
        assertFalse("中段应被丢弃", out.contains("MMMM"))
        // 正文不超过上限，只额外多了那段提示
        assertTrue(out.length < TOOL_OUTPUT_SOFT_LIMIT + 120)
    }

    @Test
    fun `头尾比例约为 6 比 4`() {
        val s = "a".repeat(5000) + "b".repeat(5000)
        val out = trimToolOutput(s, limit = 1000)
        val notice = out.indexOf("\n" + TRUNC_NOTICE_MARK)
        val headLen = notice
        val tailLen = out.length - out.indexOf("）…\n") - 3
        assertEquals(600, headLen)
        assertTrue("尾部应保留约 400 字符，实际 $tailLen", tailLen in 380..420)
    }

    @Test
    fun `limit 为非正数时视为不截断，避免除零或空串`() {
        val s = "y".repeat(500)
        assertEquals(s, trimToolOutput(s, limit = 0))
        assertEquals(s, trimToolOutput(s, limit = -1))
    }

    /* ---------------- 发送层截断：落库原文不受影响 ---------------- */

    @Test
    fun `sanitizeHistory 截断超长工具结果但不动原始对象`() {
        val big = "z".repeat(30000)
        val origin = listOf(
            ChatMessage(Role.USER, "跑个命令"),
            ChatMessage(
                Role.ASSISTANT, "",
                toolCalls = listOf(ToolCall("c1", "sh", """{"cmd":"ls"}""")),
            ),
            ChatMessage(Role.TOOL, big, toolCallId = "c1", toolName = "sh"),
        )

        val sent = sanitizeHistory(origin)
        val toolMsg = sent.first { it.role == Role.TOOL }

        assertTrue("发出去的那份必须被截短", toolMsg.content.length < big.length)
        assertTrue(toolMsg.content.contains(TRUNC_NOTICE_MARK))
        assertEquals("原始消息对象不能改，用户回看要看全文", 30000, origin[2].content.length)
        assertEquals("工具调用与结果必须仍然配对", 1, sent.count { it.role == Role.TOOL })
    }

    /* ---------------- token 估算 ---------------- */

    @Test
    fun `token 估算按每两字符一个，空串为零`() {
        assertEquals(0, estimateTokens(""))
        // 英文与代码按 3 字符/token
        assertEquals(33, estimateTokens("x".repeat(100)))
        // 汉字按宽字符计：3 字约 2 token（旧的 length/2 只算 1，明显低估）
        assertEquals(2, estimateTokens("中文六"))
        assertEquals(1, estimateTokens("abcd"))   // 4 个字母约 1 token
        assertTrue("中文必须比同长度英文估得更多", estimateTokens("中".repeat(300)) > estimateTokens("x".repeat(300)))
    }

    @Test
    fun `历史估算把工具调用参数也算进去`() {
        val msgs = listOf(
            ChatMessage(Role.USER, "查电量"),
            ChatMessage(
                Role.ASSISTANT, "好的",
                toolCalls = listOf(ToolCall("c1", "sh", "{\"cmd\":\"" + "a".repeat(200) + "\"}")),
            ),
            ChatMessage(Role.TOOL, "23%", toolCallId = "c1", toolName = "sh"),
        )
        val n = estimateHistoryTokens(msgs)
        // ~210 字符的参数按 3 字符/token 约 70 token，加上各条固定开销应在 80 以上
        assertTrue("工具参数必须计入，否则预算失真，实际 $n", n >= 80)
        // 每条约 4 token 的固定开销在，总数应大于纯文本量
        assertTrue(n > estimateTokens("查电量好的23%"))
    }

    /* ---------------- 缓存命中率 ---------------- */

    @Test
    fun `没有输入 token 时命中率报 -1 而不是 0`() {
        val empty = UsageSnapshot()
        assertEquals(-1, empty.cacheHitRate)
        assertEquals(-1, empty.todayCacheHitRate)
        assertTrue(empty.isEmpty)
    }

    @Test
    fun `命中率按整数百分比计算`() {
        val u = UsageSnapshot(
            requests = 2,
            promptTokens = 1000,
            completionTokens = 100,
            cachedTokens = 800,
            todayPrompt = 500,
            todayCached = 250,
        )
        assertEquals(80, u.cacheHitRate)
        assertEquals(50, u.todayCacheHitRate)
        assertEquals(1100, u.totalTokens)
        assertFalse(u.isEmpty)
    }

    @Test
    fun `工具失败率在零调用时为零，不做除法`() {
        assertEquals(0, UsageSnapshot().failRate)
        assertEquals(25, UsageSnapshot(toolCalls = 8, toolFails = 2).failRate)
    }
}
