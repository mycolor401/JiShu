package dev.jishu.agent

import dev.jishu.agent.core.ApprovalPolicy
import dev.jishu.agent.core.CommandRisk
import dev.jishu.agent.core.DecisionTrace
import dev.jishu.agent.core.Risk
import org.junit.Assert.*
import org.junit.Test

/** 决策依据结构化单测：理由 token 与真实判定必须一致。 */
class DecisionTraceTest {

    @Test
    fun approval_lowNeverAsks() {
        val d = DecisionTrace.approval("ui_dump", Risk.LOW, autoApproveLevel = 0,
            alwaysAllowed = false, sessionAllowed = false)
        assertEquals("allow", d.verdict)
        assertEquals("LOW_READONLY", d.reason)
    }

    @Test
    fun approval_mediumByLevel() {
        val d = DecisionTrace.approval("sh", Risk.MEDIUM, autoApproveLevel = 1,
            alwaysAllowed = false, sessionAllowed = false)
        assertEquals("allow", d.verdict)
        assertEquals("MEDIUM_AUTO_LEVEL", d.reason)
        val ask = DecisionTrace.approval("sh", Risk.MEDIUM, autoApproveLevel = 0,
            alwaysAllowed = false, sessionAllowed = false)
        assertEquals("ask", ask.verdict)
        assertEquals("MEDIUM_NOT_WHITELISTED", ask.reason)
    }

    @Test
    fun approval_highNeverAutoByLevel() {
        // 档位拉满也不放行 HIGH
        val d = DecisionTrace.approval("sh", Risk.HIGH, autoApproveLevel = 3,
            alwaysAllowed = false, sessionAllowed = false)
        assertEquals("ask", d.verdict)
        assertEquals("HIGH_NOT_WHITELISTED", d.reason)
    }

    @Test
    fun approval_whitelistExempts() {
        val always = DecisionTrace.approval("sh", Risk.HIGH, 0, alwaysAllowed = true, sessionAllowed = false)
        assertEquals("allow", always.verdict)
        assertEquals("ALWAYS_WHITELIST", always.reason)
        val session = DecisionTrace.approval("sh", Risk.HIGH, 0, alwaysAllowed = false, sessionAllowed = true)
        assertEquals("SESSION_ALLOWED", session.reason)
    }

    /**
     * 最关键的一条：decision trace 的结论必须和 ApprovalPolicy 的真实判定一致。
     * 两处逻辑各自演进时，这条测试会立刻炸——否则日志会和行为悄悄背离。
     */
    @Test
    fun approval_matchesApprovalPolicy() {
        for (risk in Risk.values()) {
            for (level in 0..2) {
                for (always in listOf(true, false)) {
                    for (session in listOf(true, false)) {
                        val actual = ApprovalPolicy.needApproval(
                            toolName = "t", risk = risk, autoApproveLevel = level,
                            alwaysAllow = if (always) setOf(ApprovalPolicy.key("t", risk)) else emptySet(),
                            sessionAllowed = if (session) mapOf(ApprovalPolicy.key("t", risk) to true) else emptyMap(),
                        )
                        val trace = DecisionTrace.approval(
                            "t", risk, level, alwaysAllowed = always, sessionAllowed = session,
                        )
                        assertEquals(
                            "risk=$risk level=$level always=$always session=$session",
                            if (actual) "ask" else "allow",
                            trace.verdict,
                        )
                    }
                }
            }
        }
    }

    @Test
    fun compact_skipAndFire() {
        val skip = DecisionTrace.compact(
            fire = false, chars = 100, threshold = 24000, tokenBudget = 100000,
            realPromptTokens = 1000, forceTarget = 0,
        )
        assertEquals("skip", skip.verdict)
        assertEquals("UNDER_THRESHOLD", skip.reason)

        val fire = DecisionTrace.compact(
            fire = true, chars = 30000, threshold = 24000, tokenBudget = 100000,
            realPromptTokens = 1000, forceTarget = 0, cut = 20, targetChars = 12000,
        )
        assertEquals("fire", fire.verdict)
        assertTrue(fire.reason.startsWith("CHARS_ONLY"))
        assertTrue(fire.reason.contains("cut=20"))
    }

    @Test
    fun compact_forcedBy400() {
        val d = DecisionTrace.compact(
            fire = true, chars = 100, threshold = 24000, tokenBudget = 0,
            realPromptTokens = 0, forceTarget = 40000, cut = 5, targetChars = 20000,
        )
        assertTrue(d.reason.startsWith("FORCED_BY_400"))
    }

    @Test
    fun toolGate_verdicts() {
        assertEquals("allow", DecisionTrace.toolGate("ls -la", CommandRisk.LOW).verdict)
        assertEquals("ask", DecisionTrace.toolGate("pm install x", CommandRisk.MEDIUM).verdict)
        assertEquals("deny", DecisionTrace.toolGate("rm -rf /", CommandRisk.HIGH).verdict)
    }

    @Test
    fun format_isKeyValueWithoutSpaces() {
        val d = DecisionTrace.approval("sh", Risk.HIGH, 0, alwaysAllowed = false, sessionAllowed = false)
        val line = d.format()
        assertEquals("kind=APPROVAL subject=sh verdict=ask reason=HIGH_NOT_WHITELISTED", line)
        // reason 不含空格，才能被 k=v 解析（值截到空格）
        assertFalse(d.reason.contains(' '))
    }

    @Test
    fun format_commandSubjectSanitized() {
        val d = DecisionTrace.toolGate("rm  -rf   /sdcard", CommandRisk.HIGH)
        assertFalse(d.format().contains("  "))
        assertTrue(d.format().contains("subject=rm_-rf_/sdcard"))
    }
}
