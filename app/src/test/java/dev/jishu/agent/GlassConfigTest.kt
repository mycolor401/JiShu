package dev.jishu.agent

import dev.jishu.agent.core.GlassCfg
import dev.jishu.agent.core.bottomBarAlpha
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
    fun `底栏_开关关等于无面板`() {
        assertEquals(0f, bottomBarAlpha(false, 0.9f))
        assertEquals(0.9f, bottomBarAlpha(true, 0.9f))
        assertEquals(0.88f, bottomBarAlpha(true, 0.1f))
    }

    @Test
    fun `默认配置_三页开_对话与底栏关`() {
        val d = GlassCfg()
        assertEquals(true, d.top)
        assertEquals(false, d.chat)
        assertEquals(false, d.bottom)
        assertEquals(0.88f, d.alpha)
        // 对话页开关独立：只开 chat 时对话页透、底栏仍无面板
        val chatOnly = d.copy(chat = true)
        assertEquals(0.88f, headerBarAlpha(chatOnly.chat, chatOnly.alpha))
        assertEquals(0f, bottomBarAlpha(chatOnly.bottom, chatOnly.alpha))
    }
}