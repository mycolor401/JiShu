package dev.jishu.agent.core

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * OpenRouter 官方 OAuth 授权 URL 拼装测试。
 * 参数名/取值写错一位，浏览器里就是授权失败，用户只会看到「登录不了」。
 */
class OpenRouterAuthTest {

    @Test
    fun `授权 URL 带齐 PKCE 与回调参数`() {
        val url = OpenRouterAuth.buildAuthorizeUrl(
            callbackUrl = "http://127.0.0.1:54321/auth/callback",
            challenge = "abc-DEF_123",
            state = "state-xyz",
        )
        assertTrue(url.startsWith("https://openrouter.ai/auth?"))
        // callback_url 必须 URL 编码，否则里面的 :// 与端口会把查询串截断
        assertTrue(url.contains("callback_url=http%3A%2F%2F127.0.0.1%3A54321%2Fauth%2Fcallback"))
        assertTrue(url.contains("code_challenge=abc-DEF_123"))
        assertTrue(url.contains("code_challenge_method=S256"))
        assertTrue(url.contains("state=state-xyz"))
        // key_label 让用户在控制台认得出这把 Key 是机枢建的
        assertTrue(url.contains("key_label="))
    }

    @Test
    fun `基址与换 Key 端点是官方地址`() {
        assertTrue(OpenRouterAuth.BASE_URL == "https://openrouter.ai/api/v1")
        assertTrue(OpenRouterAuth.KEYS_URL == "https://openrouter.ai/api/v1/auth/keys")
        // 预设地址必须与登录建档地址一致，否则已有档案匹配不上、会重复建档
        assertTrue(Endpoints.PRESETS.any { it.baseUrl == OpenRouterAuth.BASE_URL })
    }
}
