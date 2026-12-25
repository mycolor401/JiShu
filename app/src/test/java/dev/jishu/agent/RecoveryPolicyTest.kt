package dev.jishu.agent

import dev.jishu.agent.core.*
import org.junit.Assert.*
import org.junit.Test

/** 失败分类与恢复策略单测。 */
class RecoveryPolicyTest {

    @Test
    fun classify_contextLength() {
        assertEquals(FailureKind.CONTEXT_LENGTH, RecoveryPolicy.classify("400 context_length_exceeded"))
        assertEquals(FailureKind.CONTEXT_LENGTH, RecoveryPolicy.classify("maximum context length 128000"))
        assertEquals(FailureKind.CONTEXT_LENGTH, RecoveryPolicy.classify("上下文超长了"))
    }

    @Test
    fun classify_contentFilterAndRate() {
        assertEquals(FailureKind.CONTENT_FILTER, RecoveryPolicy.classify("gateway_content_filter stripped"))
        assertEquals(FailureKind.RATE_LIMIT, RecoveryPolicy.classify("HTTP 429 too many requests"))
    }

    @Test
    fun classify_timeoutNetworkTool() {
        assertEquals(FailureKind.TIMEOUT, RecoveryPolicy.classify("first-byte timeout, cancel call"))
        assertEquals(FailureKind.NETWORK, RecoveryPolicy.classify("connection reset by peer"))
        assertEquals(FailureKind.TOOL_FAIL, RecoveryPolicy.classify("tool failed with error"))
    }

    @Test
    fun classify_unknown() {
        assertEquals(FailureKind.UNKNOWN, RecoveryPolicy.classify("something weird happened"))
    }

    @Test
    fun decide_firstActionPerKind() {
        assertEquals(RecoveryAction.COMPACT_RETRY, RecoveryPolicy.decide(FailureKind.CONTEXT_LENGTH, 0))
        assertEquals(RecoveryAction.RETRY_SAME, RecoveryPolicy.decide(FailureKind.TIMEOUT, 0))
        assertEquals(RecoveryAction.RETRY_BACKOFF, RecoveryPolicy.decide(FailureKind.RATE_LIMIT, 0))
        assertEquals(RecoveryAction.RETRY_BACKOFF, RecoveryPolicy.decide(FailureKind.TOOL_FAIL, 0))
        assertEquals(RecoveryAction.SWITCH_MODEL, RecoveryPolicy.decide(FailureKind.CONTENT_FILTER, 0))
        assertEquals(RecoveryAction.ASK_USER, RecoveryPolicy.decide(FailureKind.UNKNOWN, 0))
    }

    @Test
    fun decide_exceedAttempts_escalates() {
        // TIMEOUT cap=2：第 2 次起升级
        assertEquals(RecoveryAction.RETRY_SAME, RecoveryPolicy.decide(FailureKind.TIMEOUT, 1))
        assertEquals(
            RecoveryAction.SWITCH_MODEL,
            RecoveryPolicy.decide(FailureKind.TIMEOUT, 2, canSwitchModel = true),
        )
        // 不能换模型就问用户
        assertEquals(
            RecoveryAction.ASK_USER,
            RecoveryPolicy.decide(FailureKind.TIMEOUT, 2, canSwitchModel = false),
        )
        // CONTEXT_LENGTH 超限后即使能换模型也不换（换模型解决不了历史太大）
        assertEquals(
            RecoveryAction.ASK_USER,
            RecoveryPolicy.decide(FailureKind.CONTEXT_LENGTH, 1, canSwitchModel = true),
        )
    }

    @Test
    fun maxAttempts_table() {
        assertEquals(2, RecoveryPolicy.maxAttempts(FailureKind.NETWORK))
        assertEquals(3, RecoveryPolicy.maxAttempts(FailureKind.RATE_LIMIT))
        assertEquals(1, RecoveryPolicy.maxAttempts(FailureKind.CONTEXT_LENGTH))
    }

    @Test
    fun decideFromError_withHint() {
        val (action, hint) = RecoveryPolicy.decideFromError("429 too many requests", 0)
        assertEquals(RecoveryAction.RETRY_BACKOFF, action)
        assertTrue(hint.contains("RATE_LIMIT"))
    }
}
