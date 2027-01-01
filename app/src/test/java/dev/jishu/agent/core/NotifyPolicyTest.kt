package dev.jishu.agent.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 通知策略单测：前台不推、开关生效、回合时长阈值、tag 稳定、文案截断与锁屏隐私。
 */
class NotifyPolicyTest {

    @Test
    fun foregroundNeverNotifies() {
        assertFalse(NotifyPolicy.shouldNotify(true, true))
        assertFalse(NotifyPolicy.shouldNotify(true, false))
        assertTrue(NotifyPolicy.shouldNotify(false, true))
        assertFalse(NotifyPolicy.shouldNotify(false, false))
    }

    @Test
    fun categoryPrefsRespected() {
        val off = NotifyPrefs(needsYou = false, done = false, team = false)
        assertFalse(NotifyPolicy.shouldNotify(NotifyCategory.NEEDS_YOU, off, false))
        assertFalse(NotifyPolicy.shouldNotify(NotifyCategory.DONE, off, false))
        assertFalse(NotifyPolicy.shouldNotify(NotifyCategory.TEAM, off, false))
        val on = NotifyPrefs(true, true, true)
        assertTrue(NotifyPolicy.shouldNotify(NotifyCategory.NEEDS_YOU, on, false))
        assertTrue(NotifyPolicy.shouldNotify(NotifyCategory.TEAM, on, false))
        assertFalse(NotifyPolicy.shouldNotify(NotifyCategory.NEEDS_YOU, on, true))
        val onlyDone = NotifyPrefs(needsYou = false, done = true, team = false)
        assertFalse(NotifyPolicy.shouldNotify(NotifyCategory.TEAM, onlyDone, false))
        assertTrue(NotifyPolicy.shouldNotify(NotifyCategory.DONE, onlyDone, false))
    }

    @Test
    fun turnDoneRequiresTenSecondsWhenSuccessful() {
        assertFalse(NotifyPolicy.shouldNotifyTurnDone(false, true, 9_999L, failed = false))
        assertTrue(NotifyPolicy.shouldNotifyTurnDone(false, true, 10_000L, failed = false))
        // 出错不受时长限制
        assertTrue(NotifyPolicy.shouldNotifyTurnDone(false, true, 1_000L, failed = true))
        // 前台 / 开关关闭
        assertFalse(NotifyPolicy.shouldNotifyTurnDone(true, true, 60_000L, failed = true))
        assertFalse(NotifyPolicy.shouldNotifyTurnDone(false, false, 60_000L, failed = false))
    }

    @Test
    fun tagsAreStable() {
        assertEquals("approval-42", NotifyPolicy.approvalTag(42))
        assertEquals("ask-7", NotifyPolicy.askTag(7))
        assertEquals("turn-3-1700", NotifyPolicy.turnTag(3, 1700))
        assertEquals("team-a1-REVIEWED", NotifyPolicy.teamTag("a1", "REVIEWED"))
    }

    @Test
    fun oneLineNormalizesAndTruncates() {
        assertEquals("a b c", NotifyPolicy.oneLine("a\nb\r\n  c"))
        val out = NotifyPolicy.oneLine("x".repeat(100), 60)
        assertEquals(60, out.length)
        assertTrue(out.endsWith("…"))
        assertEquals("short", NotifyPolicy.oneLine("  short  ", 60))
        assertEquals("", NotifyPolicy.oneLine("   ", 60))
    }

    @Test
    fun bodyIncludesOneLineDetailButPublicTextHidesIt() {
        // 审批通知正文不带参数/命令（可能含 token/路径），只带会话名与超时说明
        val approval = NotifyPolicy.approvalBody("项目 A", 300)
        assertTrue(approval.contains("项目 A"))
        assertFalse(approval.contains("rm -rf"))
        assertTrue(approval.contains("后台 300s 未处理将跳过"))
        val pub = NotifyPolicy.publicText(NotifyPolicy.CHANNEL_NEEDS_YOU)
        assertFalse(pub.contains("rm -rf"))
        assertFalse(pub.contains("secret"))
        assertEquals(NotifyPolicy.PUBLIC_NEEDS_YOU, pub)
        assertEquals(NotifyPolicy.PUBLIC_DONE, NotifyPolicy.publicText(NotifyPolicy.CHANNEL_DONE))
    }

    @Test
    fun textBuildersUsePlainFallbacks() {
        assertEquals("需要你批准：跑命令", NotifyPolicy.approvalTitle("跑命令"))
        assertEquals("机枢想问你", NotifyPolicy.askTitle())
        assertEquals("任务完成", NotifyPolicy.turnTitle(true))
        assertEquals("任务出错", NotifyPolicy.turnTitle(false))
        assertEquals("未命名会话 · 已完成", NotifyPolicy.turnBody("", true, ""))
        assertEquals("高危", NotifyPolicy.riskLabel(Risk.HIGH))
        assertEquals("需确认", NotifyPolicy.riskLabel(Risk.MEDIUM))
        assertTrue(NotifyPolicy.teamReviewTitle("写文档").contains("写文档"))
        assertTrue(NotifyPolicy.teamFailedBody("proj", "回退 3 次后仍失败\n详情").contains("回退 3 次后仍失败"))
    }
}
