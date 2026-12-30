package dev.jishu.agent

import dev.jishu.agent.core.GlassCfg
import dev.jishu.agent.core.clampGlassAlpha
import dev.jishu.agent.core.headerBarAlpha
import org.junit.Assert.assertEquals
import org.junit.Test

class GlassConfigTest {

    @Test
    fun `不透明度收敛_越界与NaN回落默认`() {
        assertEquals(0.88f, clampGlassAlpha(0.88f))
        assertEquals(0.5f, clampGlassAlpha(0.5f))
        assertEquals(1.0f, clampGlassAlpha(1.0f))
        assertEquals(0.88f, clampGlassAlpha(0.2f))
        assertEquals(0.88f, clampGlassAlpha(1.5f))
        assertEquals(0.88f, clampGlassAlpha(Float.NaN))
    }

    @Test
    fun `顶栏_开关决定是否透_开着用强度值`() {
        assertEquals(1f, headerBarAlpha(false, 0.6f))
        assertEquals(0.6f, headerBarAlpha(true, 0.6f))
        // 开着但强度非法：回落默认而不是崩
        assertEquals(0.88f, headerBarAlpha(true, 9f))
        assertEquals(0.88f, headerBarAlpha(true, Float.NaN))
    }

    @Test
    fun `默认配置_二级页开_对话关`() {
        val d = GlassCfg()
        assertEquals(true, d.top)
        assertEquals(false, d.chat)
        assertEquals(0.88f, d.alpha)
        // 对话页开关独立：只开 chat 时对话页透、二级页不受影响
        val chatOnly = d.copy(chat = true)
        assertEquals(0.88f, headerBarAlpha(chatOnly.chat, chatOnly.alpha))
    }
}