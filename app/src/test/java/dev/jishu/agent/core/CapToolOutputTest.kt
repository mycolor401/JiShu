package dev.jishu.agent.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * capToolOutput 的边界用例。
 *
 * 这个函数决定模型在后续轮次里能看到多少工具输出，改错了会以两种方式坏事：
 * 截太狠 → 模型丢掉报错行，反复重试同一个失败命令；
 * 不截   → 一条 logcat 让后面每一轮都多背几万 token。
 * 所以头尾保留比例、省略提示、短文本直通都要盯住。
 */
class CapToolOutputTest {

    @Test
    fun `短文本原样返回不加工`() {
        val s = "ok".repeat(100)
        assertEquals(s, capToolOutput(s))
    }

    @Test
    fun `恰好等于上限不截断`() {
        val s = "x".repeat(8000)
        assertEquals(s, capToolOutput(s))
    }

    @Test
    fun `超长文本截断后长度受控`() {
        val s = "y".repeat(50000)
        val out = capToolOutput(s)
        // 省略提示本身占几十字，所以只断言不超过上限加一点余量
        assertTrue("截断后应仍受控，实际 ${out.length}", out.length < 8000 + 200)
    }

    @Test
    fun `保留开头内容`() {
        val s = "HEAD_MARKER" + "a".repeat(50000)
        val out = capToolOutput(s)
        assertTrue("开头应保留", out.startsWith("HEAD_MARKER"))
    }

    @Test
    fun `保留结尾内容`() {
        val s = "a".repeat(50000) + "TAIL_MARKER"
        val out = capToolOutput(s)
        assertTrue("结尾应保留", out.endsWith("TAIL_MARKER"))
    }

    @Test
    fun `省略提示写明省掉了多少字`() {
        val s = "z".repeat(20000)
        val out = capToolOutput(s)
        // 20000 - 8000 = 12000 字被省略
        assertTrue("应写明省略字数，实际: ${out.take(120)}", out.contains("12000"))
    }

    @Test
    fun `截断结果不含原始中间段`() {
        // 中间放一段独特标记，截断后它必须消失
        val s = "a".repeat(6000) + "MIDDLE_MARKER" + "b".repeat(6000)
        val out = capToolOutput(s)
        assertFalse("中间段应被省略", out.contains("MIDDLE_MARKER"))
    }
}
