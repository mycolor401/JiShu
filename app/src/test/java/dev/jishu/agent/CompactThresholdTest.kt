package dev.jishu.agent

import dev.jishu.agent.core.MAX_ITERATIONS_CAP
import dev.jishu.agent.core.autoCompactThreshold
import dev.jishu.agent.core.isContextOverflowError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「压缩一直 skip」的根因与修法都钉在这里：
 * 自动阈值过去是窗口 85%（1M 窗口 = 85 万），实测上下文一路滚到 80 万都不触发；
 * 现在改成窗口 50%，并叠加「曾被端点以超窗拒收过」的实测水位。
 */
class CompactThresholdTest {

    @Test
    fun auto_usesHalfOfWindow() {
        assertEquals(500_000, autoCompactThreshold(1_000_000))
        assertEquals(64_000, autoCompactThreshold(128_000))
        assertEquals(16_000, autoCompactThreshold(32_000))
    }

    @Test
    fun auto_neverBelowFloor() {
        // 极小窗口也不能压到 1000 以下，否则每轮都在压缩
        assertTrue(autoCompactThreshold(1000) >= 1_000)
        assertTrue(autoCompactThreshold(8_000) >= 1_000)
    }

    @Test
    fun auto_respectsMeasuredCeiling() {
        // 标称 1M 但实测 34 万就被拒 → 阈值收到 34 万 × 80% = 27.2 万，远低于窗口一半
        assertEquals(272_000, autoCompactThreshold(1_000_000, measuredCeiling = 340_000))
        // 实测水位很高（比窗口一半还高）时不予采用
        assertEquals(500_000, autoCompactThreshold(1_000_000, measuredCeiling = 900_000))
        // 没观测过 = 0，不影响默认行为
        assertEquals(500_000, autoCompactThreshold(1_000_000, measuredCeiling = 0))
    }

    @Test
    fun overflowError_detectsContextMessages() {
        assertTrue(isContextOverflowError("""{"error":{"message":"This model's maximum context length is 128000 tokens"}}"""))
        assertTrue(isContextOverflowError("context_length_exceeded"))
        assertTrue(isContextOverflowError("prompt is too long: 500000 tokens"))
        assertTrue(isContextOverflowError("输入过长，超过上下文长度限制"))
    }

    @Test
    fun overflowError_ignoresOther400() {
        // 实测踩过的坑：temperature 不被支持也是 400，不能当超窗去强压上下文
        val body = """{"error":{"code":"invalid_parameter_error","message":"auto does not support parameter(s): temperature; please remove them from your request"}}"""
        assertFalse(isContextOverflowError(body))
        assertFalse(isContextOverflowError("invalid api key"))
        assertFalse(isContextOverflowError(""))
    }

    @Test
    fun maxIterationsCap_is500() {
        assertEquals(500, MAX_ITERATIONS_CAP)
    }
}
