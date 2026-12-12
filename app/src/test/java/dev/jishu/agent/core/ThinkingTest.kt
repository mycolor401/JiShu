package dev.jishu.agent.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 思考档位翻译层的规则测试。
 *
 * 为什么只测纯函数、不测请求体：org.json 在 JVM 单测里是未 mock 的 Android 桩，
 * 一构造 JSONObject 就抛 RuntimeException（见 CostEstimateTest 的同类说明）。
 * 所以把「值域裁剪 / 错误体识别 / 降档阶梯」这些纯逻辑抽出来直接测，
 * 请求体拼装留给真机上的实际请求验证。
 */
class ThinkingTest {

    @Test
    fun `六个档位都被接受 非法值归零`() {
        assertEquals("off", Thinking.normalize("off"))
        assertEquals("low", Thinking.normalize("low"))
        assertEquals("medium", Thinking.normalize("medium"))
        assertEquals("high", Thinking.normalize("high"))
        assertEquals("xhigh", Thinking.normalize("xhigh"))
        assertEquals("max", Thinking.normalize("max"))
        // 大小写与空白要能容错
        assertEquals("xhigh", Thinking.normalize("  XHIGH "))
        // 非法值一律当 off（最省），而不是当成某个合法档
        assertEquals("off", Thinking.normalize("ultra"))
        assertEquals("off", Thinking.normalize(""))
    }

    @Test
    fun `档位标签六档齐全`() {
        assertEquals("关", Thinking.label("off"))
        assertEquals("低", Thinking.label("low"))
        assertEquals("中", Thinking.label("medium"))
        assertEquals("高", Thinking.label("high"))
        assertEquals("超高", Thinking.label("xhigh"))
        assertEquals("最高", Thinking.label("max"))
    }

    @Test
    fun `MiniMax 原生支持到 max`() {
        val base = "https://api.minimax.cn/v1"
        assertEquals("max", Thinking.maxNativeLevel(base))
        assertEquals("xhigh", Thinking.clampToNative("xhigh", base))
        assertEquals("max", Thinking.clampToNative("max", base))
        assertEquals("low", Thinking.clampToNative("low", base))
    }

    @Test
    fun `MiniMax 强制开思考 关档不是 none`() {
        // 关档在 MiniMax 上等于最低档，不能发 none（官方会 400）
        assertTrue(Thinking.forcesThinking("https://api.minimax.cn/v1"))
        assertFalse(Thinking.forcesThinking("https://api.deepseek.com/v1"))
    }

    @Test
    fun `智谱与通义只有开关没有档位`() {
        assertNull(Thinking.maxNativeLevel("https://open.bigmodel.cn/api/paas/v4"))
        assertNull(Thinking.maxNativeLevel("https://dashscope.aliyuncs.com/compatible-mode/v1"))
        assertTrue(Thinking.switchOnly("https://open.bigmodel.cn/api/paas/v4"))
        assertTrue(Thinking.switchOnly("https://dashscope.aliyuncs.com/compatible-mode/v1"))
    }

    @Test
    fun `DeepSeek 官方没有思考参数`() {
        assertNull(Thinking.maxNativeLevel("https://api.deepseek.com/v1"))
        assertTrue(Thinking.noThinkingParam("https://api.deepseek.com/v1"))
    }

    @Test
    fun `OpenAI 官方夹到 high`() {
        // gpt-5 系列只认到 high，xhigh/max 会被夹住而不是直接发出去撞 400
        assertEquals("high", Thinking.maxNativeLevel("https://api.openai.com/v1"))
        assertEquals("high", Thinking.clampToNative("max", "https://api.openai.com/v1"))
        assertEquals("high", Thinking.clampToNative("xhigh", "https://api.openai.com/v1"))
    }

    @Test
    fun `未知端点不预设上限 选什么发什么`() {
        // 中转地址后面挂的往往是 MiniMax/GLM，地址本身看不出厂商。
        // 所以未知端点一律不夹档位，值域判断交给 400 降档阶梯。
        val base = "http://127.0.0.1:3425/v1"
        assertEquals("max", Thinking.maxNativeLevel(base))
        assertEquals("max", Thinking.clampToNative("max", base))
        assertEquals("xhigh", Thinking.clampToNative("xhigh", base))
        assertEquals("high", Thinking.clampToNative("high", base))
    }

    @Test
    fun `模型名能识别厂商 不依赖地址`() {
        // 中转地址 + 带厂商前缀的模型名：判定必须看模型名
        val relay = "http://127.0.0.1:3425/v1"
        assertTrue(Thinking.forcesThinking(relay, "workbuddy/minimax-m2.5"))
        assertEquals("max", Thinking.maxNativeLevel(relay, "workbuddy/minimax-m2.5"))

        assertTrue(Thinking.switchOnly(relay, "glm-5.2"))
        assertNull(Thinking.maxNativeLevel(relay, "glm-5.2"))
        assertTrue(Thinking.isZhipu(relay, "glm-5.2"))

        assertTrue(Thinking.switchOnly(relay, "qwen3.7-max"))
        assertNull(Thinking.maxNativeLevel(relay, "qwen3.7-max"))
        // qwen 走 enable_thinking，不是智谱的 thinking.type
        assertFalse(Thinking.isZhipu(relay, "qwen3.7-max"))
    }

    @Test
    fun `模型名判定优先于地址`() {
        // 地址看着像 MiniMax，模型却是 GLM：模型名更具体，以它为准
        assertTrue(Thinking.switchOnly("https://api.minimax.cn/v1", "glm-5.2"))
        assertFalse(Thinking.forcesThinking("https://api.minimax.cn/v1", "glm-5.2"))
    }

    @Test
    fun `DeepSeek reasoner 模型没有可调思考参数`() {
        // reasoner 恒定开启思考，没有 reasoning_effort 可调
        assertTrue(Thinking.noThinkingParam("http://127.0.0.1:3425/v1", "deepseek-reasoner"))
        assertNull(Thinking.maxNativeLevel("http://127.0.0.1:3425/v1", "deepseek-reasoner"))
    }

    @Test
    fun `关档原样保留 由调用方决定怎么关`() {
        assertEquals("off", Thinking.clampToNative("off", "https://api.minimax.cn/v1"))
        assertEquals("off", Thinking.clampToNative("off", "https://api.openai.com/v1"))
    }

    @Test
    fun `降档阶梯逐级下探直到 low`() {
        assertEquals("xhigh", Thinking.stepDown("max"))
        assertEquals("high", Thinking.stepDown("xhigh"))
        assertEquals("medium", Thinking.stepDown("high"))
        assertEquals("low", Thinking.stepDown("medium"))
        // low 再降就没了，返回 null 让上层走「彻底摘掉」的最后一档
        assertNull(Thinking.stepDown("low"))
        assertNull(Thinking.stepDown("off"))
    }

    @Test
    fun `错误体识别分三种情况`() {
        // 档位值非法：可以降一档重试
        val badLevel = """{"error":{"message":"reasoning_effort must be one of low, medium, high"}}"""
        assertTrue(Thinking.errorMentionsBadLevel(badLevel))

        // 不许关闭：只是关档不可用，其它档照常
        val rejectsOff =
            """{"error":{"message":"model requires adaptive thinking; thinking.type=disabled is not allowed"}}"""
        assertTrue(Thinking.errorRejectsOff(rejectsOff))

        // 压根不认参数：只能摘掉
        val noParam = """{"error":{"message":"unknown parameter reasoning_effort"}}"""
        assertTrue(Thinking.errorMentionsThinking(noParam))
        assertFalse(Thinking.errorMentionsBadLevel(noParam))
    }

    @Test
    fun `档位值非法与不许关闭不会互相误判`() {
        val badLevel = """{"error":{"message":"reasoning_effort must be one of low, medium, high"}}"""
        assertFalse(Thinking.errorRejectsOff(badLevel))
        val rejectsOff =
            """{"error":{"message":"model requires adaptive thinking; thinking.type=disabled is not allowed"}}"""
        assertFalse(Thinking.errorMentionsBadLevel(rejectsOff))
    }

    @Test
    fun `普通报错不该被当成思考问题`() {
        assertFalse(Thinking.errorMentionsThinking("""{"error":{"message":"context length exceeded"}}"""))
        assertFalse(Thinking.errorMentionsBadLevel("""{"error":{"message":"context length exceeded"}}"""))
        assertFalse(Thinking.errorRejectsOff("""{"error":{"message":"context length exceeded"}}"""))
    }

    @Test
    fun `档位顺序表可用于比较高低`() {
        // UI 与翻译层都要按「由低到高」排序，这里钉住顺序，避免以后有人改乱
        assertEquals(
            listOf("off", "low", "medium", "high", "xhigh", "max"),
            Thinking.LEVELS,
        )
    }
}
