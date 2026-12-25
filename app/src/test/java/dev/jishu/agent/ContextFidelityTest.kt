package dev.jishu.agent

import dev.jishu.agent.core.*
import org.junit.Assert.*
import org.junit.Test

/** 上下文保真单测：关键信息压后是否还在。 */
class ContextFidelityTest {

    private fun user(t: String) = ChatMessage(Role.USER, t)
    private fun asst(t: String, reasoning: String = "") = ChatMessage(Role.ASSISTANT, t, reasoning = reasoning)

    @Test
    fun autoFacts_extractGoalAndPath() {
        val history = listOf(
            user("帮我改造 /sdcard/Download/JiShu/app/src/main/java 下的 UI"),
            asst("决定使用玻璃拟态", "读了 /data/user/0/dev.jishu.agent/files/theme.kt"),
        )
        val facts = autoCriticalFacts(history)
        assertTrue(facts.any { it.label == "用户目标" })
        assertTrue(facts.any { it.label == "关键路径" && it.keywords.any { k -> k.contains("JiShu") } })
    }

    @Test
    fun fidelity_allPreserved() {
        val facts = listOf(CriticalFact("目标", listOf("改造", "ui")))
        val r = checkCompactFidelity(
            visible = listOf(user("继续改造 UI，不要停")),
            digest = "# 摘要\n之前在改 UI",
            facts = facts,
        )
        assertTrue(r.missing.isEmpty())
        assertTrue(r.ok)
        assertTrue(r.digestHasHeader)
        assertEquals(1.0, r.preservedRatio, 0.0001)
    }

    @Test
    fun fidelity_missingFact() {
        val facts = listOf(
            CriticalFact("目标", listOf("改造")),
            CriticalFact("模型名", listOf("deepseek-chat")),
        )
        val r = checkCompactFidelity(listOf(user("继续改造")), "", facts)
        assertEquals(1, r.missing.size)
        assertEquals("模型名", r.missing[0])
        assertEquals(0.5, r.preservedRatio, 0.0001)
        assertFalse(r.ok) // digest 空但 header 判定为 true，missing 非空 → ok=false
    }

    @Test
    fun fidelity_digestWithoutHeader_notOk() {
        val r = checkCompactFidelity(emptyList(), "一段没有标题的摘要正文", emptyList())
        assertFalse(r.digestHasHeader)
        assertFalse(r.ok)
    }

    @Test
    fun fidelity_exactFlag() {
        val facts = listOf(CriticalFact("精确", listOf("FooBar"), exact = true))
        val r1 = checkCompactFidelity(listOf(user("foobar 小写")), "", facts)
        assertEquals(1, r1.missing.size) // exact 模式下小写不算命中
        val r2 = checkCompactFidelity(listOf(user("FooBar 原样")), "", facts)
        assertTrue(r2.missing.isEmpty())
    }
}
