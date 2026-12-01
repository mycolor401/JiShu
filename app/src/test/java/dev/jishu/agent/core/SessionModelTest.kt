package dev.jishu.agent.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「每个会话各用各的模型」的判定回归测试。
 *
 * 这条规则被三个地方共用：引擎发请求、界面判能力、余额查询。
 * 曾经它是两份各写一遍的等价实现（AgentEngine.profileFor / AppState.effectiveProfile），
 * 看着一模一样，但只要有一处改动漏了，就会长出「界面说这个模型不支持图片、
 * 引擎实际拿另一个模型发请求」这类查不出来的鬼故事。现在抽成 resolveSessionProfile 一份，
 * 下面把这些分支钉死：改规则必须先改这里。
 */
class SessionModelTest {

    private val global = ModelProfile(id = "m_global", name = "全局默认", model = "deepseek-chat")
    private val vision = ModelProfile(id = "m_vision", name = "看图模型", model = "qwen-vl", vision = true)
    private val local = ModelProfile(id = "m_local", name = "本地小模型", model = "ollama-7b")
    private val profiles = listOf(global, vision, local)

    @Test
    fun `未绑定时跟随全局`() {
        // 空串是「本会话没特别要求」，新会话默认就是这个状态
        assertEquals(global, resolveSessionProfile("", profiles, global))
    }

    @Test
    fun `绑定了就用绑定的那个`() {
        assertEquals(vision, resolveSessionProfile("m_vision", profiles, global))
        assertEquals(local, resolveSessionProfile("m_local", profiles, global))
    }

    @Test
    fun `绑定悬空时回落全局而不是崩溃`() {
        // 档案被用户删了：库里还留着 id。没有回落这里就会拿到空档案或抛异常
        assertEquals(global, resolveSessionProfile("m_deleted", profiles, global))
    }

    @Test
    fun `绑定指向的档案与全局同名但 id 不同时不串味`() {
        // 判定按 id 而不是名字：用户可能建了两个都叫「DeepSeek」的档案（不同 key/端点）
        val sameName = global.copy(id = "m_other", model = "deepseek-chat")
        assertEquals(sameName, resolveSessionProfile("m_other", listOf(global, sameName), global))
    }

    @Test
    fun `空档案列表时也不崩`() {
        // 极端情况：用户删光了所有档案，此时 activeProfile 返回一个兜底空档案
        assertEquals(global, resolveSessionProfile("m_vision", emptyList(), global))
    }

    @Test
    fun `悬空判定的三种情形`() {
        assertFalse("未绑定不算悬空", isBindingDangling("", profiles))
        assertFalse("绑了且档案在，不算悬空", isBindingDangling("m_vision", profiles))
        assertTrue("绑了但档案已删，是悬空", isBindingDangling("m_deleted", profiles))
        assertTrue("档案全删光时，任何绑定都悬空", isBindingDangling("m_vision", emptyList()))
    }

    @Test
    fun `悬空判定与解析结果一致`() {
        // 这两个函数必须口径一致：界面用 isBindingDangling 决定要不要提示「原模型已删除」，
        // 引擎用 resolveSessionProfile 决定发谁。若不一致，就会出现「提示说回落了、实际还在用旧的」
        listOf("", "m_vision", "m_deleted").forEach { id ->
            val resolved = resolveSessionProfile(id, profiles, global)
            if (isBindingDangling(id, profiles)) {
                assertEquals("悬空时必须回落全局", global, resolved)
            } else if (id.isNotBlank()) {
                assertEquals("没悬空就必须用绑定的", id, resolved.id)
            }
        }
    }
}
