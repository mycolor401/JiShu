package dev.jishu.agent

import dev.jishu.agent.core.ApprovalPolicy
import dev.jishu.agent.core.Risk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 审批策略单测。
 *
 * 这段逻辑决定「危险操作会不会静默执行」，是整个应用里最不能出错的一环，
 * 所以优先级、白名单、风险隔离三件事都单独钉住。
 */
class ApprovalPolicyTest {

    private val noAllow = emptySet<String>()
    private val noSession = emptyMap<String, Boolean>()

    @Test
    fun lowRisk_neverNeedsApproval() {
        assertFalse(
            ApprovalPolicy.needApproval("shell", Risk.LOW, 0, noAllow, noSession)
        )
    }

    @Test
    fun highRisk_needsApprovalByDefault() {
        assertTrue(
            ApprovalPolicy.needApproval("shell", Risk.HIGH, 0, noAllow, noSession)
        )
    }

    /** 档位 1 = 「中风险放行」：只放过 MEDIUM，HIGH 依旧要问 */
    @Test
    fun level1_passesMediumButNotHigh() {
        assertFalse(ApprovalPolicy.needApproval("ui_click", Risk.MEDIUM, 1, noAllow, noSession))
        assertTrue(ApprovalPolicy.needApproval("shell", Risk.HIGH, 1, noAllow, noSession))
    }

    /** 档位 2 = 「只拦高风险」：MEDIUM/HIGH 都放行 */
    @Test
    fun level2_passesMediumButNotHigh() {
        assertFalse(ApprovalPolicy.needApproval("ui_click", Risk.MEDIUM, 2, noAllow, noSession))
        // 档位拉满也不放行 HIGH：这是有意收紧的安全边界（旧实现会静默放行 root 命令），
        // 旧断言 level2_passesEverything 对应的正是那个已修复的漏洞，故随之更正。
        assertTrue(ApprovalPolicy.needApproval("shell", Risk.HIGH, 2, noAllow, noSession))
    }

    @Test
    fun alwaysAllow_passesOnlyExactToolAndRisk() {
        val key = ApprovalPolicy.key("shell", Risk.HIGH)
        val allowed = setOf(key)
        assertFalse(ApprovalPolicy.needApproval("shell", Risk.HIGH, 0, allowed, noSession))
        // 同名工具换个风险等级不能跟着放行
        assertTrue(ApprovalPolicy.needApproval("shell", Risk.MEDIUM, 0, allowed, noSession))
        // 别的工具也不行
        assertTrue(ApprovalPolicy.needApproval("ui_click", Risk.HIGH, 0, allowed, noSession))
    }

    @Test
    fun sessionAllow_scopedToSameToolAndRisk() {
        val key = ApprovalPolicy.key("bg", Risk.HIGH)
        val session = mapOf(key to true)
        assertFalse(ApprovalPolicy.needApproval("bg", Risk.HIGH, 0, noAllow, session))
        assertTrue(ApprovalPolicy.needApproval("bg", Risk.MEDIUM, 0, noAllow, session))
    }

    /** 会话里「拒绝」不能变成永久放行 */
    @Test
    fun sessionDeny_isNotAllow() {
        val key = ApprovalPolicy.key("bg", Risk.HIGH)
        val session = mapOf(key to false)
        assertTrue(ApprovalPolicy.needApproval("bg", Risk.HIGH, 0, noAllow, session))
    }

    @Test
    fun keyFormat_isStable() {
        assertEquals("shell#HIGH", ApprovalPolicy.key("shell", Risk.HIGH))
    }
}
