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
    fun `非 v1 版本段基址只补动作段不塞 v1`() {
        // 智谱 paas/v4、火山方舟 api/v3 与 api/coding/v3、Gemini v1beta/openai：
        // 补成 …/v4/v1/chat/completions 必然 404
        assertEquals(
            "https://open.bigmodel.cn/api/paas/v4/chat/completions",
            Endpoints.chat("https://open.bigmodel.cn/api/paas/v4"),
        )
        assertEquals(
            "https://ark.cn-beijing.volces.com/api/v3/chat/completions",
            Endpoints.chat("https://ark.cn-beijing.volces.com/api/v3"),
        )
        assertEquals(
            "https://ark.cn-beijing.volces.com/api/coding/v3/chat/completions",
            Endpoints.chat("https://ark.cn-beijing.volces.com/api/coding/v3"),
        )
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions",
            Endpoints.chat("https://generativelanguage.googleapis.com/v1beta/openai"),
        )
        // models 清单同口径
        assertEquals(
            "https://open.bigmodel.cn/api/paas/v4/models",
            Endpoints.models("https://open.bigmodel.cn/api/paas/v4"),
        )
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/openai/models",
            Endpoints.models("https://generativelanguage.googleapis.com/v1beta/openai"),
        )
    }

    @Test
    fun `自定义路径基址保持老行为补 v1`() {
        // 老用户填 …/custom 期望 …/custom/v1/chat/completions，不能悄悄改
        assertEquals(
            "https://example.com/custom/v1/chat/completions",
            Endpoints.chat("https://example.com/custom"),
        )
        assertEquals(
            "https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions",
            Endpoints.chat("https://dashscope.aliyuncs.com/compatible-mode/v1"),
        )
        assertEquals(
            "https://api.stepfun.com/step_plan/v1/chat/completions",
            Endpoints.chat("https://api.stepfun.com/step_plan/v1"),
        )
        // 裸 /openai、/inference 结尾的中转基址保持补 /v1（只有 v1beta/openai 是 Gemini 形态）
        assertEquals(
            "https://relay.example.com/openai/v1/chat/completions",
            Endpoints.chat("https://relay.example.com/openai"),
        )
        assertEquals(
            "https://relay.example.com/inference/v1/chat/completions",
            Endpoints.chat("https://relay.example.com/inference"),
        )
        // 裸 …/responses 前缀基址保持补 /v1/responses
        assertEquals(
            "https://relay.example.com/responses/v1/responses",
            Endpoints.responses("https://relay.example.com/responses"),
        )
    }

    @Test
    fun `responses 与 anthropic 的订阅端点形态`() {
        assertEquals(
            "https://ark.cn-beijing.volces.com/api/v3/responses",
            Endpoints.responses("https://ark.cn-beijing.volces.com/api/v3"),
        )
        assertEquals(
            "https://api.openai.com/v1/responses",
            Endpoints.responses("https://api.openai.com"),
        )
        // Anthropic 形态的订阅基址：…/anthropic、…/coding 都补 /v1/messages
        assertEquals(
            "https://open.bigmodel.cn/api/anthropic/v1/messages",
            Endpoints.anthropic("https://open.bigmodel.cn/api/anthropic"),
        )
        assertEquals(
            "https://api.kimi.com/coding/v1/messages",
            Endpoints.anthropic("https://api.kimi.com/coding"),
        )
        assertEquals(
            "https://coding.dashscope.aliyuncs.com/apps/anthropic/v1/messages",
            Endpoints.anthropic("https://coding.dashscope.aliyuncs.com/apps/anthropic"),
        )
        // 版本段基址切 anthropic 只补 /messages，不双拼 /v4/v1/messages；完整路径原样
        assertEquals(
            "https://open.bigmodel.cn/api/paas/v4/messages",
            Endpoints.anthropic("https://open.bigmodel.cn/api/paas/v4"),
        )
        assertEquals(
            "https://example.com/v4/messages",
            Endpoints.anthropic("https://example.com/v4/messages"),
        )
    }

    @Test
    fun `订阅预设必须带条款说明且地址不重复`() {
        val subs = Endpoints.PRESETS.filter { it.label.contains("订阅") }
        assertTrue("订阅预设缺失", subs.size >= 6)
        subs.forEach { p ->
            assertTrue("${p.label} 缺条款说明", p.note.isNotBlank())
            assertTrue("${p.label} 说明须声明非官方支持", p.note.contains("不是") && p.note.contains("官方支持"))
        }
        // 编辑页靠 baseUrl 匹配选中预设显示说明，地址重复会串说明
        val urls = Endpoints.PRESETS.map { it.baseUrl }
        assertEquals("预设地址重复", urls.size, urls.distinct().size)
    }

    @Test
    fun `DeepSeek 预设用现行模型名`() {
        val ds = Endpoints.PRESETS.first { it.label == "DeepSeek" }
        // deepseek-chat 已退役，预设再填它等于给用户一个必然报错的档案
        assertEquals("deepseek-flash", ds.model)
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

    @Test
    fun presetsHaveBrandTagsAndOfficialSignup() {
        // 21 家预设：每家都要有品牌色/字形/1-3 个标签/官方注册入口
        assertEquals(21, Endpoints.PRESETS.size)
        // 已逐个核对的官方域名白名单：注册链接只能落到这些域名
        val officialHosts = setOf(
            "platform.deepseek.com",
            "bailian.console.aliyun.com",
            "open.bigmodel.cn",
            "platform.moonshot.cn",
            "www.minimaxi.com",
            "console.volcengine.com",
            "platform.stepfun.com",
            "cloud.siliconflow.cn",
            "aistudio.google.com",
            "openrouter.ai",
            "console.x.ai",
            "platform.openai.com",
            "console.anthropic.com",
            "www.kimi.com",
            "ollama.com",
            "docs.vllm.ai",
        )
        Endpoints.PRESETS.forEach { preset ->
            assertTrue(preset.label, (preset.brandColor ushr 24) == 0xFFL)
            assertTrue(preset.label, preset.glyph.isNotBlank())
            assertTrue(preset.label, preset.tags.size in 1..3)
            assertTrue(preset.label, preset.tags.all { it.isNotBlank() })
            assertTrue(preset.label, preset.signupUrl.startsWith("https://"))
            val host = preset.signupUrl.removePrefix("https://").substringBefore('/')
            assertTrue("${preset.label} 注册域名不在官方白名单: $host", host in officialHosts)
            assertTrue(preset.label, preset.signupLabel.isNotBlank())
        }
        // 订阅类入口文案必须是「开通订阅」，不能写成注册/获取 Key 误导
        Endpoints.PRESETS.filter { it.label.contains("订阅") }.forEach { preset ->
            assertEquals(preset.label, "开通订阅", preset.signupLabel)
            assertTrue(preset.label, preset.tags.contains("订阅"))
        }
    }

    @Test
    fun presetForBaseUrlMatchesWithTrailingSlash() {
        assertEquals(
            "DeepSeek",
            Endpoints.presetForBaseUrl("https://api.deepseek.com/v1/")?.label,
        )
        assertEquals(null, Endpoints.presetForBaseUrl("https://example.com/v1"))
        assertEquals(null, Endpoints.presetForBaseUrl(""))
    }
}
