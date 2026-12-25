package dev.jishu.agent.ui

import dev.jishu.agent.core.ApprovalRequest
import dev.jishu.agent.core.Risk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 审批队列单测。
 *
 * 为什么值得测：旧实现只有一个 slot，两个会话并行各要一次审批时，后到的会把先到的
 * 顶掉——被顶掉那条的引擎还卡在 await() 上，弹窗却再也不会出现（表现是任务莫名卡死）。
 * 这里钉死「排队不丢、先来先答、超时只清自己」三条。
 *
 * 方法名一律用 ASCII：中文方法名生成的 .class 文件名在构建机上会报
 * InvalidPathException（unmappable characters），编不过。
 */
class ApprovalStateTest {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val state = ApprovalState(scope)

    @After
    fun tearDown() {
        state.clear()
        scope.cancel()
    }

    private fun req(token: Long, tool: String = "sh") =
        ApprovalRequest(token = token, toolName = tool, risk = Risk.HIGH, argsPreview = "rm -rf /tmp/x")

    @Test
    fun twoRequestsQueueInOrder() {
        state.show(req(1, "sh"), 300) { }
        state.show(req(2, "write"), 300) { }
        assertEquals(2, state.pendingCount)
        assertEquals(1L, state.approval?.token)
        assertEquals(1L, state.take()?.token)
        assertEquals(2L, state.approval?.token)
        assertEquals(2L, state.take()?.token)
        assertNull(state.approval)
    }

    @Test
    fun duplicateTokenIsIgnored() {
        state.show(req(7), 300) { }
        state.show(req(7), 300) { }
        assertEquals(1, state.pendingCount)
    }

    @Test
    fun clearDropsQueueAndTimers() {
        state.show(req(1), 300) { }
        state.show(req(2), 300) { }
        state.clear()
        assertEquals(0, state.pendingCount)
        assertNull(state.approval)
    }

    @Test
    fun timeoutOnlyRemovesItself() = runBlocking {
        var expired: Long? = null
        // timeoutSec = 0：协程进 while 直接不成立，立刻走超时分支
        state.show(req(1), 0) { expired = it.token }
        state.show(req(2), 300) { }
        delay(200)
        assertEquals(1L, expired)
        assertEquals(1, state.pendingCount)
        assertEquals(2L, state.approval?.token)
        assertNotNull(state.approval)
    }
}
