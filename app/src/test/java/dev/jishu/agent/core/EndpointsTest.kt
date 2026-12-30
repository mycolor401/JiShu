package dev.jishu.agent.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 端点归一规则测试。
 *
 * 界面上的「实际请求」预览和真正发请求都走这里，所以这份规则一旦错，
 * 用户看到的地址和实际打出去的地址就会对不上——而且这种错很难从报错里看出来。
 */
class EndpointsTest {

    @Test
    fun `chat 端点三种填法都归一到同一处`() {
        assertEquals(
            "https://api.deepseek.com/v1/chat/completions",
            Endpoints.chat("https://api.deepseek.com/v1"),
        )
        assertEquals(
            "https://api.deepseek.com/v1/chat/completions",
            Endpoints.chat("https://api.deepseek.com"),
        )
        assertEquals(
            "https://api.deepseek.com/v1/chat/completions",
            Endpoints.chat("https://api.deepseek.com/v1/chat/completions"),
        )
    }

    @Test
    fun `尾部斜杠不影响结果`() {
        assertEquals(
            "https://api.deepseek.com/v1/chat/completions",
            Endpoints.chat("https://api.deepseek.com/v1/"),
        )
        assertEquals(
            "https://api.deepseek.com/v1/chat/completions",
            Endpoints.chat("  https://api.deepseek.com/v1/  "),
        )
    }

    @Test
    fun `anthropic 归一到 v1 messages`() {
        assertEquals(
            "https://api.anthropic.com/v1/messages",
            Endpoints.anthropic("https://api.anthropic.com"),
        )
        assertEquals(
            "https://api.anthropic.com/v1/messages",
            Endpoints.anthropic("https://api.anthropic.com/v1"),
        )
        assertEquals(
            "https://api.anthropic.com/v1/messages",
            Endpoints.anthropic("https://api.anthropic.com/v1/messages"),
        )
    }

    @Test
    fun `responses 归一到 v1 responses`() {
        assertEquals(
            "https://api.openai.com/v1/responses",
            Endpoints.responses("https://api.openai.com/v1"),
        )
        assertEquals(
            "https://api.openai.com/v1/responses",
            Endpoints.responses("https://api.openai.com/v1/responses"),
        )
    }

    @Test
    fun `models 端点按 chat 的补全规则换尾巴`() {
        assertEquals(
            "https://api.deepseek.com/v1/models",
            Endpoints.models("https://api.deepseek.com/v1"),
        )
        assertEquals(
            "https://api.deepseek.com/v1/models",
            Endpoints.models("https://api.deepseek.com"),
        )
        assertEquals(
            "https://api.deepseek.com/v1/models",
            Endpoints.models("https://api.deepseek.com/v1/chat/completions"),
        )
    }

    @Test
    fun `forType 按协议分发 未知协议按 openai`() {
        val b = "https://example.com/v1"
        assertEquals("https://example.com/v1/chat/completions", Endpoints.forType("openai", b))
        assertEquals("https://example.com/v1/messages", Endpoints.forType("anthropic", b))
        assertEquals("https://example.com/v1/responses", Endpoints.forType("responses", b))
        // 未知/空协议必须退到 openai，与发请求时的 else 分支一致
        assertEquals("https://example.com/v1/chat/completions", Endpoints.forType("weird", b))
        assertEquals("https://example.com/v1/chat/completions", Endpoints.forType("", b))
    }

    @Test
    fun `预设覆盖三条协议且地址非空`() {
        assertTrue(Endpoints.PRESETS.isNotEmpty())
        Endpoints.PRESETS.forEach { p ->
            assertTrue("${p.label} 地址为空", p.baseUrl.isNotBlank())
            assertTrue("${p.label} 协议非法", p.apiType in Endpoints.TYPES)
        }
        // 三条协议都要有预设，否则选协议时没有可点的样板
        assertTrue(
            "预设未覆盖全部协议",
            Endpoints.TYPES.all { t -> Endpoints.PRESETS.any { it.apiType == t } },
        )
    }

    @Test
    fun `预设地址必须能归一成合法 URL`() {
        // 预设写错地址，用户点一下就得到一个必然 404 的档案
        Endpoints.PRESETS.forEach { p ->
            val url = Endpoints.forType(p.apiType, p.baseUrl)
            assertTrue("${p.label} 归一后不是 http(s)：$url", url.startsWith("http"))
            assertTrue("${p.label} 归一后缺路径", url.length > p.baseUrl.length)
        }
    }

    @Test
    fun `协议清单与标签齐全`() {
        assertEquals(listOf("openai", "anthropic", "responses"), Endpoints.TYPES)
        Endpoints.TYPES.forEach { t ->
            assertTrue("$t 缺标签", Endpoints.typeLabel(t).isNotBlank())
            assertTrue("$t 缺说明", Endpoints.typeHint(t).isNotBlank())
        }
    }

    @Test
    fun transcriptionsEndpointNormalizes() {
        assertEquals(
            "https://api.openai.com/v1/audio/transcriptions",
            Endpoints.transcriptions("https://api.openai.com/v1"),
        )
        assertEquals(
            "https://api.openai.com/v1/audio/transcriptions",
            Endpoints.transcriptions("https://api.openai.com"),
        )
        assertEquals(
            "https://api.deepseek.com/v1/audio/transcriptions",
            Endpoints.transcriptions("https://api.deepseek.com/v1/chat/completions"),
        )
        assertEquals(
            "https://api.example.com/custom/audio/transcriptions",
            Endpoints.transcriptions("https://api.example.com/custom/audio/transcriptions"),
        )
    }
}
