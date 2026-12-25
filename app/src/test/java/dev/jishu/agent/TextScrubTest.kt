package dev.jishu.agent

import dev.jishu.agent.core.scrubNullPlaceholders
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 空值占位串清洗的回归测试。
 *
 * 这一组用例的目的很直接：以前凡是「出现 4 次 null」的正常内容都会被整段抹掉，
 * 用户贴的判空代码、JSON 示例在会话里会变成残缺片段，还会写回数据库。
 * 现在只允许清「连串占位」，正常文本一个字符都不能动。
 */
class TextScrubTest {

    @Test
    fun keepsKotlinNullChecks() {
        val s = "val x = map[\"k\"] ?: null\n" +
            "require(a != null || b != null)\n" +
            "val y: String? = null\n" +
            "if (y == null) return null"
        assertEquals(s, scrubNullPlaceholders(s))
    }

    @Test
    fun keepsJsonWithNullFields() {
        val s = """{"code":0,"data":null,"msg":null,"next":null,"extra":null}"""
        assertEquals(s, scrubNullPlaceholders(s))
    }

    @Test
    fun keepsLeadingNullMention() {
        val s = "null 是 Kotlin 的空值关键字，判空之后再用，别直接调方法。"
        assertEquals(s, scrubNullPlaceholders(s))
    }

    @Test
    fun keepsShortMention() {
        val s = "这个接口返回 null，记得判空。"
        assertEquals(s, scrubNullPlaceholders(s))
    }

    @Test
    fun stripsRepeatedPlaceholder() {
        val s = "null".repeat(12)
        assertEquals("", scrubNullPlaceholders(s))
    }

    @Test
    fun stripsCommaSeparatedBurst() {
        val s = "回答：null, null, null, null, null, null"
        assertEquals("回答：", scrubNullPlaceholders(s))
    }

    @Test
    fun keepsOccasionalBurstInLongText() {
        // 长正文里偶然出现一次连串，占比不高 → 不当成污染，避免误删
        val body = "这是一段正常的长回答。".repeat(40) + "nullnull"
        assertEquals(body, scrubNullPlaceholders(body))
    }
}
