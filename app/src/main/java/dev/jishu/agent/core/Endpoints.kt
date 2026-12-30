package dev.jishu.agent.core

/**
 * 三条协议各自把「用户填的地址」归一成什么请求 URL。
 *
 * 抽出来有两个原因：
 *
 * 1. **界面要能预览**。模型编辑弹窗里用户填 `https://api.deepseek.com`，
 *    实际请求的是 `…/v1/chat/completions`——这个补全规则以前只藏在
 *    `OpenAiClient` 的四个 private 函数里，界面上看不到也说不清，
 *    用户填错一级路径就 404。现在编辑页直接显示归一后的完整 URL。
 *
 * 2. **只有一份实现**。预览和真正发请求必须是同一套规则，
 *    各写一遍的话，界面显示的 URL 和实际请求的 URL 迟早对不上。
 *    `OpenAiClient` 的四个私有函数现在只是转发到这里。
 */
object Endpoints {

    /** 支持的协议清单，顺序即界面上的展示顺序。 */
    val TYPES = listOf("openai", "anthropic", "responses")

    /** 协议的中文/官方名，供界面展示。 */
    fun typeLabel(apiType: String): String = when (apiType) {
        "anthropic" -> "Anthropic Messages"
        "responses" -> "OpenAI Responses"
        else -> "OpenAI Chat Completions"
    }

    /** 协议的一句话说明：选错协议会 404/400，说清楚免得来回试。 */
    fun typeHint(apiType: String): String = when (apiType) {
        "anthropic" -> "走 /v1/messages，用 x-api-key 鉴权。Claude 官方及兼容网关用这条。"
        "responses" -> "走 /v1/responses。OpenAI 新协议（gpt-5 系列等）用这条。"
        else -> "走 /v1/chat/completions。绝大多数厂商与中转都用这条。"
    }

    private fun base(baseUrl: String): String = baseUrl.trim().trimEnd('/')

    /** OpenAI Chat Completions：接受根地址、/v1、以及写全的完整路径。 */
    fun chat(baseUrl: String): String {
        val b = base(baseUrl)
        return when {
            b.endsWith("/chat/completions") -> b
            b.endsWith("/v1") -> "$b/chat/completions"
            else -> "$b/v1/chat/completions"
        }
    }

    /** Anthropic Messages：统一归到 /v1/messages。 */
    fun anthropic(baseUrl: String): String {
        val b = base(baseUrl)
        if (b.endsWith("/v1/messages")) return b
        val root = b.removeSuffix("/chat/completions").removeSuffix("/v1")
        return "$root/v1/messages"
    }

    /** OpenAI Responses：统一归到 /v1/responses。 */
    fun responses(baseUrl: String): String {
        val b = base(baseUrl)
        if (b.endsWith("/v1/responses")) return b
        val root = b.removeSuffix("/chat/completions").removeSuffix("/v1")
        return "$root/v1/responses"
    }

    /** 模型清单：把 chat 端点去掉尾巴换成 /models。 */
    fun models(baseUrl: String): String {
        val b = base(baseUrl)
        return when {
            b.endsWith("/chat/completions") -> b.removeSuffix("/chat/completions") + "/models"
            b.endsWith("/v1") -> "$b/models"
            else -> "$b/v1/models"
        }
    }

    /**
     * 语音转写（OpenAI 兼容 /audio/transcriptions）。
     * 接受根地址、/v1、以及写全的 chat/completions 或 transcriptions 完整路径。
     */
    fun transcriptions(baseUrl: String): String {
        val b = base(baseUrl)
        return when {
            b.endsWith("/audio/transcriptions") -> b
            b.endsWith("/chat/completions") -> b.removeSuffix("/chat/completions") + "/audio/transcriptions"
            b.endsWith("/v1") -> "$b/audio/transcriptions"
            else -> "$b/v1/audio/transcriptions"
        }
    }

    /** 按协议取实际请求地址（预览用）。未知协议按 openai 处理，与发请求时一致。 */
    fun forType(apiType: String, baseUrl: String): String = when (apiType) {
        "anthropic" -> anthropic(baseUrl)
        "responses" -> responses(baseUrl)
        else -> chat(baseUrl)
    }

    /**
     * 厂商预设：点一下填好地址与协议，省得抄 URL。
     *
     * [model] 只在比较确定时填。填错的模型名比不填更糟——用户会以为配好了，
     * 一发请求就 400，还以为是 key 的问题。拿不准的一律留空，
     * 让用户用「获取可用模型」从端点自己拉。
     */
    data class VendorPreset(
        val label: String,
        val baseUrl: String,
        val apiType: String,
        val model: String = "",
    )

    val PRESETS = listOf(
        VendorPreset("MiniMax", "https://api.minimax.cn/v1", "openai", "MiniMax-M3.1-Flash"),
        VendorPreset("DeepSeek", "https://api.deepseek.com/v1", "openai", "deepseek-chat"),
        VendorPreset("通义千问", "https://dashscope.aliyuncs.com/compatible-mode/v1", "openai", "qwen-plus"),
        VendorPreset("智谱 GLM", "https://open.bigmodel.cn/api/paas/v4", "openai", "glm-4-plus"),
        VendorPreset("Kimi", "https://api.moonshot.cn/v1", "openai"),
        VendorPreset("OpenAI", "https://api.openai.com/v1", "responses"),
        VendorPreset("Anthropic", "https://api.anthropic.com", "anthropic"),
        VendorPreset("Ollama 本地", "http://127.0.0.1:11434/v1", "openai"),
        VendorPreset("vLLM 本地", "http://127.0.0.1:8000/v1", "openai"),
    )
}
