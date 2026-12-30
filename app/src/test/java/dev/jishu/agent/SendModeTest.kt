package dev.jishu.agent

import dev.jishu.agent.core.SendMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 发送三态的单测。
 *
 * 原来的两条「循环切换」用例（`next()` 绕回第一个 / 循环顺序）已删：
 * next() 本身删掉了 —— 长按发送键不再是盲循环，而是弹菜单直选（见 ChatComposer）。
 */
class SendModeTest {

    @Test
    fun `三种模式都有可显示的中文标签`() {
        SendMode.entries.forEach { m ->
            assertTrue("${m.name} 缺标签", m.label.isNotBlank())
        }
    }

    @Test
    fun `菜单顺序是插话到排队到中断并发送`() {
        // 菜单直接按 entries 顺序渲染，顺序变了等于菜单位置变了，钉住它
        assertEquals(
            listOf("插话", "排队", "中断并发送"),
            SendMode.entries.map { it.label },
        )
    }

    @Test
    fun `默认档是插话`() {
        // ComposerState.sendMode 的初始值；默认档是「不打断当前任务」的那档
        assertEquals(SendMode.INTERJECT, SendMode.entries.first())
    }
}
