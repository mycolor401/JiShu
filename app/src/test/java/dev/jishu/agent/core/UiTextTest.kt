package dev.jishu.agent.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * UiText.kt 里界面格式化函数的边界用例。
 *
 * 这些数字直接决定用户怎么判断「模型值不值得等」「内容有没有被截断」：
 * - 耗时进位错了，用户会误判模型快慢；
 * - 字数/截断提示丢了，用户会误以为模型只输出了这么点内容。
 * 之前这些逻辑是 ChatScreen 的 private 函数，没法测，抽到 core 后在这里守住。
 */
class UiTextTest {

    // ---------------- 工具耗时 ----------------

    @Test
    fun `工具耗时不足一秒用毫秒`() {
        assertEquals("0ms", formatToolMs(0))
        assertEquals("860ms", formatToolMs(860))
        assertEquals("999ms", formatToolMs(999))
    }

    @Test
    fun `工具耗时整秒也带一位小数`() {
        assertEquals("1.0s", formatToolMs(1000))
        assertEquals("1.5s", formatToolMs(1500))
        assertEquals("12.3s", formatToolMs(12_340))
    }

    @Test
    fun `工具耗时小数位用点号不随系统语言变`() {
        // 有的地区小数点是逗号，界面会显示成 1,5s —— 这是回归防线
        assertTrue(formatToolMs(1500).contains("."))
    }

    // ---------------- 思考耗时 ----------------

    @Test
    fun `思考耗时不足一秒带空格单位`() {
        assertEquals("0 ms", formatThoughtMs(0))
        assertEquals("860 ms", formatThoughtMs(860))
        assertEquals("999 ms", formatThoughtMs(999))
    }

    @Test
    fun `思考耗时超过一秒用秒`() {
        assertEquals("1.0 s", formatThoughtMs(1000))
        assertEquals("1.2 s", formatThoughtMs(1234))
        assertEquals("65.0 s", formatThoughtMs(65_000))
    }

    @Test
    fun `思考与工具耗时口径能区分开`() {
        // 两者刻意不同，防止把数字看错；这条断言就是防止以后被「统一」掉
        assertTrue(formatThoughtMs(1500) != formatToolMs(1500))
    }

    // ---------------- 字数 ----------------

    @Test
    fun `不足一千字按原数显示`() {
        assertEquals("0 字", formatCharCount(0))
        assertEquals("860 字", formatCharCount(860))
        assertEquals("999 字", formatCharCount(999))
    }

    @Test
    fun `超过一千字折成 k`() {
        assertEquals("1.0k 字", formatCharCount(1000))
        assertEquals("1.2k 字", formatCharCount(1234))
        assertEquals("9.9k 字", formatCharCount(9999))
        assertEquals("123.4k 字", formatCharCount(123_456))
    }

    @Test
    fun `字数不出现四舍五入进位成 10 k 的错乱`() {
        // 9999 若按四舍五入会变成 10.0k，但小数部分取自 (n%1000)/100，仍是 9 → 9.9k
        assertEquals("9.9k 字", formatCharCount(9999))
    }

    // ---------------- 内联裁剪 ----------------

    @Test
    fun `短文本原样返回`() {
        val s = "hello 世界"
        assertEquals(s, clipForRender(s))
    }

    @Test
    fun `恰好等于上限不裁剪`() {
        val s = "x".repeat(INLINE_TEXT_LIMIT)
        assertEquals(s, clipForRender(s))
    }

    @Test
    fun `超限截断并写明省略字数`() {
        val s = "x".repeat(INLINE_TEXT_LIMIT + 500)
        val out = clipForRender(s)
        assertTrue("应保留开头", out.startsWith("xxxx"))
        assertTrue("应提示省略 500 字，实际: ${out.takeLast(60)}", out.contains("已省略 500 字"))
        assertTrue("应写明总字数", out.contains("共 ${s.length} 字"))
    }

    @Test
    fun `截断后长度受控`() {
        val s = "y".repeat(200_000)
        val out = clipForRender(s)
        // 正文 + 一小段提示，避免超长文本把 Compose 的 Constraints 撑爆
        assertTrue("截断后仍应受控，实际 ${out.length}", out.length < INLINE_TEXT_LIMIT + 100)
    }

    @Test
    fun `自定义上限生效`() {
        val s = "a".repeat(100)
        val out = clipForRender(s, 10)
        assertTrue(out.startsWith("a".repeat(10)))
        assertTrue(out.contains("已省略 90 字"))
    }
}
