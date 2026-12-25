package dev.jishu.agent.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 数字输入解析的回归测试。
 *
 * 起因是一个真实的用户可感知 bug：设置页「上下文窗口」的提示写着
 * 「当前生效：128k（按模型名推断）」，用户照着填 `128k`，保存后却变回「自动」。
 * 原因是保存处用 `toIntOrNull()`，对任何带倍率的写法都返回 null，再 `?: 0` 就成了自动。
 * 「填了数字存不住」这类问题不会崩、不会报错，只会静默把用户输入丢掉，所以钉成测试。
 */
class NumberParseTest {

    @Test
    fun `纯数字原样解析`() {
        assertEquals(128000, parseCount("128000"))
        assertEquals(8192, parseCount("8192"))
        assertEquals(0, parseCount("0"))
    }

    @Test
    fun `k 与 m 倍率`() {
        assertEquals(128_000, parseCount("128k"))
        assertEquals(128_000, parseCount("128K"))
        assertEquals(1_000_000, parseCount("1M"))
        assertEquals(1_000_000, parseCount("1m"))
        assertEquals(2_000_000, parseCount("2M"))
    }

    @Test
    fun `小数倍率`() {
        assertEquals(1_500_000, parseCount("1.5M"))
        assertEquals(32_500, parseCount("32.5k"))
    }

    @Test
    fun `中文万`() {
        assertEquals(200_000, parseCount("20万"))
        assertEquals(10_000, parseCount("1万"))
    }

    @Test
    fun `分隔符与空白被忽略`() {
        assertEquals(128_000, parseCount("128,000"))
        assertEquals(128_000, parseCount("128 000"))
        assertEquals(128_000, parseCount(" 128k "))
    }

    @Test
    fun `全角数字也能认`() {
        // 中文输入法在数字键盘之外仍可能给出全角数字
        assertEquals(128000, parseCount("１２８０００"))
        assertEquals(128_000, parseCount("１２８k"))
    }

    @Test
    fun `无法解析返回 null 而不是 0`() {
        // 关键区别：null 让调用方可以决定回落策略，0 会被当成「用户就是要 0」。
        assertNull(parseCount(""))
        assertNull(parseCount("   "))
        assertNull(parseCount("k"))
        assertNull(parseCount("m"))
        assertNull(parseCount("万"))
        assertNull(parseCount("abc"))
        assertNull(parseCount("128kk"))   // 双倍率
        assertNull(parseCount("1.2.3k"))  // 多个小数点
        assertNull(parseCount("1m3"))     // 倍率后还有数字
    }

    @Test
    fun `溢出返回 null 而不是负数`() {
        // 99999m 会超过 Int.MAX_VALUE，必须判失败，不能回绕成负数
        assertNull(parseCount("99999m"))
    }

    @Test
    fun `输入过滤只留合法字符`() {
        assertEquals("128k", sanitizeCountInput("128k"))
        assertEquals("1.5m", sanitizeCountInput("1.5M"))
        assertEquals("20万", sanitizeCountInput("20万"))
        assertEquals("128000", sanitizeCountInput("128,000"))
        // 字母被丢掉，避免用户敲出一定解析失败的串
        assertEquals("128", sanitizeCountInput("abc128xyz"))
    }
}
