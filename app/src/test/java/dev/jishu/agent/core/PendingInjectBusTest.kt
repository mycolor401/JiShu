package dev.jishu.agent.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 插话队列按会话隔离的单测。
 *
 * 为什么值得测：队列之前是全局一条，A 会话排的插话会被 B 会话的回合 poll 走
 * （用户实测的「切了会话还显示在运行会话的内容」）。这里是纯内存结构，
 * 能直接断言「谁的话只能被谁取走」，不必起 UI。
 */
class PendingInjectBusTest {

    @Before
    fun clear() {
        PendingInjectBus.clearAll()
    }

    @Test
    fun `一个会话的插话不会被另一个会话取走`() {
        PendingInjectBus.push(1L, "A 的话")
        assertNull("B 不该看到 A 的插话", PendingInjectBus.poll(2L))
        assertEquals("A 的话", PendingInjectBus.poll(1L))
    }

    @Test
    fun `各自队列互不串且按先入先出`() {
        PendingInjectBus.push(1L, "a1")
        PendingInjectBus.push(1L, "a2")
        PendingInjectBus.push(2L, "b1")
        assertEquals("a1", PendingInjectBus.poll(1L))
        assertEquals("b1", PendingInjectBus.poll(2L))
        assertEquals("a2", PendingInjectBus.poll(1L))
    }

    @Test
    fun `清空只影响指定会话`() {
        PendingInjectBus.push(1L, "a")
        PendingInjectBus.push(2L, "b")
        PendingInjectBus.clear(1L)
        assertEquals(0, PendingInjectBus.size(1L))
        assertEquals(1, PendingInjectBus.size(2L))
        assertEquals("b", PendingInjectBus.poll(2L))
    }

    @Test
    fun `按文本移除只摘掉该会话里那一条`() {
        PendingInjectBus.push(1L, "同句话")
        PendingInjectBus.push(2L, "同句话")
        assertTrue(PendingInjectBus.removeFirst(1L, "同句话"))
        assertEquals(0, PendingInjectBus.size(1L))
        assertEquals(1, PendingInjectBus.size(2L))
        assertFalse(PendingInjectBus.removeFirst(1L, "同句话"))
    }

    @Test
    fun `空白文本不入队`() {
        assertTrue(PendingInjectBus.push(1L, "   "))
        assertEquals(0, PendingInjectBus.size(1L))
    }
}
