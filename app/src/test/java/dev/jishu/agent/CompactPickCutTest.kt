package dev.jishu.agent

import dev.jishu.agent.core.ChatMessage
import dev.jishu.agent.core.Role
import dev.jishu.agent.core.pickCut
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 自动压缩切点必须保住「最近一条用户指令」。
 *
 * 为什么单独测：按体积累加是从尾部往前算的，尾部一长串 assistant/tool
 * （读文件、构建、查日志）时切点会越过最近那句用户指令，
 * 模型侧上下文只剩工具结果 —— 它知道读过哪些文件，却不知道用户到底要干什么。
 * 表现是答非所问、把做完的事重做、在旧目标上继续加码。
 */
class CompactPickCutTest {

    /** 造一条占字符多的消息，用来精确控制「按体积算」的切点 */
    private fun big(role: Role, chars: Int) = ChatMessage(role, "x".repeat(chars))

    @Test
    fun `最近一条用户指令不会被折进摘要`() {
        // 开头一句用户指令，之后 20 轮 assistant/tool 干活，最后再补一句新指令，
        // 尾部还有大量工具输出把切点往前提 —— 这种情况切点必须停在最后那句 USER 上。
        val history = mutableListOf<ChatMessage>()
        history += big(Role.USER, 50)
        repeat(10) {
            history += big(Role.ASSISTANT, 200)
            history += ChatMessage(Role.TOOL, "y".repeat(400), toolCallId = "c$it")
        }
        history += big(Role.USER, 300) // 最近的用户指令，index 21
        repeat(6) {
            history += big(Role.ASSISTANT, 200)
            history += ChatMessage(Role.TOOL, "z".repeat(400), toolCallId = "d$it")
        }
        val lastUser = history.indexOfLast { it.role == Role.USER }

        // 目标量设小 → 按体积算出的切点会落在尾部附近，超过 lastUser
        val cut = pickCut(history, targetChars = 500)
        assertTrue("切点应有效，实际 $cut", cut in 1 until history.size)
        assertTrue("切点不能越过最近一条 USER（$lastUser），实际 $cut", cut <= lastUser)
        assertEquals(Role.USER, history[cut].role)
    }

    @Test
    fun `用户只在开头说过一句时不能让压缩失效`() {
        // 让步条件：最近 USER 在很前面（会话开头），强保等于放弃压缩。
        // 此时必须仍然给出可用切点，让历史能被折掉——目标靠摘要顶部的
        // 「最新一条用户指令」兜底，而不是靠切点。
        val history = mutableListOf<ChatMessage>()
        history += big(Role.USER, 50)
        repeat(20) {
            history += big(Role.ASSISTANT, 200)
            history += ChatMessage(Role.TOOL, "z".repeat(400), toolCallId = "c$it")
        }
        val cut = pickCut(history, targetChars = 500)
        assertTrue("必须仍能压，实际 $cut", cut in 1 until history.size)
        assertTrue("不能退到会话开头，实际 $cut", cut >= history.size / 3)
        assertTrue("保留区首条不能是 TOOL", history[cut].role != Role.TOOL)
    }

    @Test
    fun `摘要在开头时不把摘要头折回去`() {
        // 首条 SYSTEM 是上一轮的摘要头（id=0），它必须留在原文区被续写，不能被归档
        val history = mutableListOf<ChatMessage>()
        history += ChatMessage(Role.SYSTEM, "旧的归档摘要")
        history += big(Role.USER, 50)
        repeat(8) {
            history += big(Role.ASSISTANT, 200)
            history += ChatMessage(Role.TOOL, "z".repeat(300), toolCallId = "c$it")
        }
        history += big(Role.USER, 300)
        repeat(4) {
            history += big(Role.ASSISTANT, 200)
            history += ChatMessage(Role.TOOL, "z".repeat(300), toolCallId = "e$it")
        }
        val cut = pickCut(history, targetChars = 400)
        assertTrue("切点必须越过摘要头，实际 $cut", cut >= 2)
        assertTrue("切点应有效，实际 $cut", cut < history.size)
        val lastUser = history.indexOfLast { it.role == Role.USER }
        assertTrue("切点不能越过最近一条 USER，实际 cut=$cut user=$lastUser", cut <= lastUser)
    }

    @Test
    fun `切点不会拆散 assistant 与 tool 配对`() {
        val history = mutableListOf<ChatMessage>()
        history += big(Role.USER, 50)
        repeat(12) {
            history += big(Role.ASSISTANT, 150)
            history += ChatMessage(Role.TOOL, "z".repeat(200), toolCallId = "c$it")
        }
        history += big(Role.USER, 100)
        repeat(4) {
            history += big(Role.ASSISTANT, 150)
            history += ChatMessage(Role.TOOL, "z".repeat(200), toolCallId = "d$it")
        }
        val cut = pickCut(history, targetChars = 300)
        assertTrue("切点应有效，实际 $cut", cut in 1 until history.size)
        assertTrue("保留区首条不能是 TOOL", history[cut].role != Role.TOOL)
        val splits = history[cut - 1].role == Role.ASSISTANT && history[cut].role == Role.TOOL
        assertTrue("不能拆散配对，cut=$cut", !splits)
    }
}
