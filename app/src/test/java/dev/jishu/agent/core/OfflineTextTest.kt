package dev.jishu.agent.core

import org.junit.Assert.assertEquals
import org.junit.Test

class OfflineTextTest {
    @Test
    fun removes_spaces_between_chinese_words() {
        assertEquals("今天天气不错", OfflineText.clean("今天 天气 不错"))
        assertEquals("打开设置", OfflineText.clean(" 打开   设置 "))
        assertEquals("", OfflineText.clean("   "))
    }

    @Test
    fun keeps_spaces_around_latin() {
        assertEquals("我用 Kotlin 写代码", OfflineText.clean("我 用 Kotlin 写 代码"))
    }

    @Test
    fun joins_segments_without_cjk_spaces() {
        assertEquals("你好世界", OfflineText.join(listOf("你好", "世界")))
        assertEquals("hello world", OfflineText.join(listOf("hello", "world")))
        assertEquals("你好 hello world 再见", OfflineText.join(listOf("你好", "hello", "world", "再见")))
        assertEquals("", OfflineText.join(listOf("", "  ")))
    }
}
