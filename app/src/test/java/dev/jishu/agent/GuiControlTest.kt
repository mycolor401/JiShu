package dev.jishu.agent

import dev.jishu.agent.core.GuiControl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GuiControlTest {

    @Test
    fun `GUI工具判定_看屏与操作屏都算_shell不算`() {
        assertTrue(GuiControl.isGui("ui_dump"))
        assertTrue(GuiControl.isGui("ui_action"))
        assertTrue(GuiControl.isGui("ui_ocr"))
        assertTrue(GuiControl.isGui("screenshot"))
        assertFalse(GuiControl.isGui("sh"))
        assertFalse(GuiControl.isGui("read"))
        assertFalse(GuiControl.isGui("web_fetch"))
        assertFalse(GuiControl.isGui("memory"))
    }

    @Test
    fun `观察类工具清单`() {
        assertTrue(GuiControl.isObserve("ui_dump"))
        assertTrue(GuiControl.isObserve("ui_find"))
        assertTrue(GuiControl.isObserve("ui_ocr"))
        assertTrue(GuiControl.isObserve("screenshot"))
        // 动作类不算观察：执行完不该刷新观察记录
        assertFalse(GuiControl.isObserve("ui_action"))
    }

    @Test
    fun `同会话续跑不换epoch`() {
        // 会话 7 已持锁（epoch=3），再拿一次还是 3
        assertEquals(3L to 7L, GuiControl.claim(3L, 7L, 7L))
        // 新会话 8 拿到控制权：epoch 必须 +1，会话 7 的观察随之作废
        assertEquals(4L to 8L, GuiControl.claim(3L, 7L, 8L))
    }

    @Test
    fun `观察过时判定`() {
        // 当前 epoch=4，本会话最后观察记在 epoch=3 → 过时
        assertTrue(GuiControl.isStale(3L, 4L))
        // 观察与当前同代 → 有效
        assertFalse(GuiControl.isStale(4L, 4L))
        // 没观察过（null）不拦：不能因为没按推荐顺序用工具就拦住正常操作
        assertFalse(GuiControl.isStale(null, 99L))
    }

    @Test
    fun `控制权首次取得从0开始变1`() {
        assertEquals(1L to 5L, GuiControl.claim(0L, -1L, 5L))
    }
}