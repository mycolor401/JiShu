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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
    // 默认后台 + 快节拍：超时类用例不用真等 300 秒
    @Volatile private var foreground = false
    private val state = ApprovalState(scope, foreground = { foreground }, tickMs = 20L)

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

    @Test
    fun pendingSnapshotCarriesAllFields() {
        val r = ApprovalRequest(
            token = 11, toolName = "sh", risk = Risk.MEDIUM, argsPreview = "npm install foo",
            sessionId = 5L, cmdPrefix = "npm install",
            grantLabel = "命令前缀「npm install」",
            fullArgs = "npm install foo", fullArgsTotal = 15,
        )
        state.show(r, 300) { }
        val list = state.pending()
        assertEquals(1, list.size)
        val s = list.first()
        assertEquals(11L, s.token)
        assertEquals("sh", s.toolName)
        assertEquals(Risk.MEDIUM, s.risk)
        assertEquals("npm install foo", s.argsPreview)
        assertEquals(5L, s.sessionId)
        assertTrue(s.remainSec in 299..300)
        assertTrue(s.canAlways)
        assertTrue(s.isHead)
        assertEquals("npm install foo", s.fullArgs)
    }

    @Test
    fun canAlwaysFalseWhenNoGrantGranularity() {
        state.show(req(3, "sh"), 300) { }
        assertFalse(state.pending().first().canAlways)
    }

    @Test
    fun takeByTokenRemovesOnlyThatEntry() {
        state.show(req(1), 300) { }
        state.show(req(2), 300) { }
        state.show(req(3), 300) { }
        val taken = state.take(2)
        assertEquals(2L, taken?.token)
        assertEquals(2, state.pendingCount)
        // 队首仍是第一条
        assertEquals(1L, state.approval?.token)
        assertEquals(listOf(1L, 3L), state.pending().map { it.token })
        // 不存在的 token 不影响队列
        assertNull(state.take(999))
        assertEquals(2, state.pendingCount)
        // 无参 take() 仍取队首
        assertEquals(1L, state.take()?.token)
        assertEquals(3L, state.take()?.token)
        assertNull(state.approval)
    }

    @Test
    fun takeByTokenRemovesQueuedWithoutTimeout() = runBlocking {
        var expired: Long? = null
        state.show(req(1), 300) { }
        state.show(req(2), 1) { expired = it.token }
        assertEquals(2L, state.take(2)?.token)
        delay(200)
        assertNull(expired)
        assertEquals(1, state.pendingCount)
        assertEquals(1L, state.approval?.token)
    }

    @Test
    fun queuedRequestDoesNotTickUntilHead() = runBlocking {
        var expired: Long? = null
        // 队首 300 秒占着，第二条只有 1 秒额度：排队期间不许先过期
        state.show(req(1), 300) { }
        state.show(req(2), 1) { expired = it.token }
        delay(250)
        assertNull(expired)
        assertEquals(2, state.pendingCount)
        val snap = state.pending()
        assertEquals(1, snap[1].remainSec)
        assertFalse(snap[1].isHead)
        // 答掉队首，第二条成为队首才开始倒计时并最终超时
        assertEquals(1L, state.take()?.token)
        delay(400)
        assertEquals(2L, expired)
        assertEquals(0, state.pendingCount)
    }

    @Test
    fun foregroundPausesHeadCountdown() = runBlocking {
        var expired: Long? = null
        foreground = true
        state.show(req(1), 1) { expired = it.token }
        delay(250)
        // 前台看着弹窗：不自动拒绝，remain 不动
        assertNull(expired)
        assertEquals(1, state.pendingCount)
        assertTrue(state.approvalPaused)
        assertTrue(state.pending().first().paused)
        // 切后台才开始走秒并超时
        foreground = false
        delay(400)
        assertEquals(1L, expired)
        assertEquals(0, state.pendingCount)
    }

    @Test
    fun headNotifyOnBackgroundTransitionAndPromotion() = runBlocking {
        val notified = ArrayList<Long>()
        state.onHeadNeedsNotify = { req, _ -> notified += req.token }
        foreground = true
        state.show(req(1), 300) { }
        state.show(req(2), 300) { }
        delay(120)
        // 前台到达不通知，排队的不通知
        assertTrue(notified.isEmpty())
        foreground = false
        delay(120)
        // 转后台补发队首
        assertEquals(listOf(1L), notified)
        // 答掉队首，晋升的第二条在后台补发
        assertEquals(1L, state.take()?.token)
        delay(120)
        assertEquals(listOf(1L, 2L), notified)
    }

    @Test
    fun resolverStoredAndConsumedOnce() {
        var resolved: Long? = null
        state.show(req(9), 300, resolver = { token, _ -> resolved = token }) { }
        val r = state.consumeResolver(9)
        assertNotNull(r)
        r?.invoke(9, dev.jishu.agent.core.ApprovalDecision.ALLOW_ONCE)
        assertEquals(9L, resolved)
        assertNull(state.consumeResolver(9))
        // 清会话摘除 resolver，不泄漏
        state.show(req(10), 300, resolver = { _, _ -> }) { }
        state.clearForSession(0L)
        assertNull(state.consumeResolver(10))
    }

    @Test
    fun clearResolvesTimeoutForAll() {
        val expired = ArrayList<Long>()
        state.show(req(1), 300) { expired += it.token }
        state.show(
            ApprovalRequest(
                token = 2, toolName = "sh", risk = Risk.HIGH,
                argsPreview = "x", sessionId = 7L,
            ),
            300,
        ) { expired += it.token }
        state.clear()
        assertEquals(listOf(1L, 2L), expired)
        assertEquals(0, state.pendingCount)
    }

    @Test
    fun clearForSessionResolvesTimeoutOnlyThatSession() {
        val expired = ArrayList<Long>()
        state.show(req(1), 300) { expired += it.token }
        state.show(
            ApprovalRequest(
                token = 2, toolName = "sh", risk = Risk.HIGH,
                argsPreview = "x", sessionId = 7L,
            ),
            300,
        ) { expired += it.token }
        state.clearForSession(7L)
        assertEquals(listOf(2L), expired)
        assertEquals(1, state.pendingCount)
    }
}
