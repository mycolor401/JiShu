package dev.jishu.agent

import dev.jishu.agent.llm.isNonRetryableSubscriptionError
import dev.jishu.agent.llm.subscriptionErrorMessage
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 订阅通道错误映射单测：官方错误码表逐条钉住文案去向与重试策略。 */
class ChatGptSubscriptionTest {

    @Test
    fun usageLimit_pointsToUsageSettings() {
        val msg = subscriptionErrorMessage("subscription_sharing_usage_limit_exceeded")!!
        assertTrue(msg.contains("Usage"))
        assertTrue(isNonRetryableSubscriptionError(
            """{"error":{"code":"subscription_sharing_usage_limit_exceeded"}}"""
        ))
    }

    @Test
    fun notEligible_noRetryNoReloginLoop() {
        val msg = subscriptionErrorMessage("subscription_sharing_user_not_eligible")!!
        assertTrue(msg.contains("API Key"))
        assertTrue(isNonRetryableSubscriptionError("subscription_sharing_user_not_eligible"))
    }

    @Test
    fun unavailable_isRetryable() {
        assertTrue(subscriptionErrorMessage("subscription_sharing_usage_unavailable") != null)
        assertFalse(isNonRetryableSubscriptionError("subscription_sharing_usage_unavailable"))
        assertFalse(isNonRetryableSubscriptionError("subscription_sharing_user_unavailable"))
    }

    @Test
    fun unsupportedCapability_includesServerMessage() {
        val msg = subscriptionErrorMessage(
            "subscription_sharing_unsupported_capability", "max_output_tokens",
        )!!
        assertTrue(msg.contains("max_output_tokens"))
        assertTrue(isNonRetryableSubscriptionError("subscription_sharing_unsupported_capability"))
    }

    @Test
    fun unknownCode_fallsBack() {
        assertNull(subscriptionErrorMessage("some_other_error"))
        assertNull(subscriptionErrorMessage(""))
        assertFalse(isNonRetryableSubscriptionError("""{"error":{"code":"rate_limit"}}"""))
    }
}
