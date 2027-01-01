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

    /**
     * 地址尾巴是不是「已经带了版本/协议段」——是的话只补动作段，不再塞 /v1。
     *
     * 只认 /v1 时，一批真实厂商地址会被补成双层路径必然 404：
     * 智谱 …/api/paas/v4、火山方舟 …/api/v3 与 …/api/coding/v3、
     * Gemini …/v1beta/openai。
     * 判据收窄到版本段（v数字）与 Gemini 的 …/v1beta/openai 形态，
     * 不把任意自定义路径都当完整基址——老用户填 …/custom、…/openai
     * 期望的是补 /v1，这个既有行为不能悄悄改掉。
     */
    private fun hasVersionTail(b: String): Boolean {
        val segs = b.split('/')
        val last = segs.lastOrNull() ?: return false
        if (Regex("""v\d+(beta|alpha)?""").matches(last)) return true
        // Gemini OpenAI 兼容基址 …/v1beta/openai：只认这一形态，
        // 裸 /openai 结尾的中转基址保持补 /v1 的老行为
        return last == "openai" &&
            Regex("""v\d+(beta|alpha)""").matches(segs.getOrNull(segs.size - 2) ?: "")
    }

    /** OpenAI Chat Completions：接受根地址、带版本段的基址、以及写全的完整路径。 */
    fun chat(baseUrl: String): String {
        val b = base(baseUrl)
        return when {
            b.endsWith("/chat/completions") -> b
            hasVersionTail(b) -> "$b/chat/completions"
            else -> "$b/v1/chat/completions"
        }
    }

    /** Anthropic Messages：完整路径原样，版本段基址只补 /messages，其余归到 /v1/messages。 */
    fun anthropic(baseUrl: String): String {
        val b = base(baseUrl)
        if (b.endsWith("/messages")) return b
        val root = b.removeSuffix("/chat/completions")
        // …/v1 -> …/v1/messages；…/paas/v4 -> …/paas/v4/messages（与 responses 同口径，
        // 不再双拼 /v4/v1/messages）；…/anthropic、…/coding、根地址 -> 补 /v1/messages
        return if (hasVersionTail(root)) "$root/messages" else "$root/v1/messages"
    }

    /** OpenAI Responses：基址带版本段时直接补 /responses，否则归到 /v1/responses。 */
    fun responses(baseUrl: String): String {
        val b = base(baseUrl)
        // 完整路径原样返回，但只认「版本段/responses」形态：
        // 裸 …/responses 前缀基址保持补 /v1/responses 的老行为
        if (b.endsWith("/responses") && hasVersionTail(b.removeSuffix("/responses"))) return b
        val root = b.removeSuffix("/chat/completions")
        return if (hasVersionTail(root)) "$root/responses" else "$root/v1/responses"
    }

    /** 模型清单：把 chat 端点去掉尾巴换成 /models，版本段判据与 [chat] 一致。 */
    fun models(baseUrl: String): String {
        val b = base(baseUrl)
        return when {
            b.endsWith("/chat/completions") -> b.removeSuffix("/chat/completions") + "/models"
            hasVersionTail(b) -> "$b/models"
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
            hasVersionTail(b) -> "$b/audio/transcriptions"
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
     *
     * [note] 是选中该预设时在编辑页全显的说明。订阅 Key 类预设必须写清条款边界：
     * 这类套餐的官方口径是「订阅 + 专用 Key + 专用端点」，机枢只是按官方端点发请求，
     * 不是任何厂商的官方支持工具；说明里不许暗示官方支持，也不做请求头/UA 伪装。
     */
    data class VendorPreset(
        val label: String,
        val baseUrl: String,
        val apiType: String,
        val model: String = "",
        val note: String = "",
        /**
         * 品牌识别色（ARGB）。认不出品牌标志时的色块底色；
         * 原版 logo 见 VendorIcon / docs/vendor-icons-NOTICE.md。
         */
        val brandColor: Long = 0xFF8A8F98,
        /** 图标字形：认不出品牌时的色块首字。 */
        val glyph: String = "",
        /** 1-3 个真实属性标签（订阅/API Key/国产/聚合…），不标不存在的权益。 */
        val tags: List<String> = emptyList(),
        /** 官方注册/获取 Key/开通订阅链接（只用官方域名，拿不准只给主页）。 */
        val signupUrl: String = "",
        /** 入口文案：注册/获取 Key、开通订阅、登录授权、官网下载等。 */
        val signupLabel: String = "注册/获取 Key",
    )

    /** 按档案的 baseUrl 反查预设（容忍尾斜杠），档案列表借它显示品牌图标。 */
    fun presetForBaseUrl(baseUrl: String): VendorPreset? {
        val b = baseUrl.trim().trimEnd('/')
        if (b.isEmpty()) return null
        return PRESETS.firstOrNull { it.baseUrl == b }
    }

    /**
     * 档案归属厂商：先精确匹配预设地址，再按域名/端口认合法变体
     * （根地址、完整路径、国际站、本地局域网 IP），认不出返回 null（自定义）。
     * 订阅端点与主品牌同域名时靠路径先判，避免订阅档案串到主品牌。
     */
    fun presetForProfile(baseUrl: String): VendorPreset? {
        presetForBaseUrl(baseUrl)?.let { return it }
        val b = baseUrl.trim().lowercase()
        if (b.isEmpty()) return null
        fun byLabel(label: String) = PRESETS.firstOrNull { it.label == label }
        return when {
            "openrouter.ai" in b -> byLabel("OpenRouter")
            "/api/coding" in b && "bigmodel" in b -> byLabel("GLM Coding Plan（订阅）")
            "api.kimi.com" in b -> byLabel("Kimi Code（订阅）")
            "coding.dashscope" in b -> byLabel("通义 Coding Plan（订阅）")
            "/api/coding" in b && "volces" in b -> byLabel("豆包 Coding Plan（订阅）")
            "step_plan" in b -> byLabel("阶跃 Step Plan（订阅）")
            "api.minimaxi.com" in b -> byLabel("MiniMax Token Plan（订阅）")
            "deepseek.com" in b -> byLabel("DeepSeek")
            "dashscope" in b -> byLabel("通义千问")
            "bigmodel.cn" in b -> byLabel("智谱 GLM")
            "moonshot" in b || "kimi" in b -> byLabel("Kimi")
            "minimax" in b -> byLabel("MiniMax")
            "volces.com" in b -> byLabel("豆包（火山方舟）")
            "stepfun" in b -> byLabel("阶跃星辰")
            "siliconflow" in b -> byLabel("硅基流动")
            "generativelanguage.googleapis.com" in b -> byLabel("Gemini（AI Studio）")
            "api.x.ai" in b -> byLabel("Grok（xAI）")
            "api.openai.com" in b -> byLabel("OpenAI")
            "anthropic.com" in b -> byLabel("Anthropic")
            ":11434" in b -> byLabel("Ollama 本地")
            ":8000" in b -> byLabel("vLLM 本地")
            else -> null
        }
    }

    val PRESETS = listOf(
        // —— 按量付费（API Key）——
        VendorPreset("DeepSeek", "https://api.deepseek.com/v1", "openai", "deepseek-flash",
            brandColor = 0xFF4D6BFE, glyph = "D", tags = listOf("国产", "API Key", "OpenAI 兼容"),
            signupUrl = "https://platform.deepseek.com"),
        VendorPreset("通义千问", "https://dashscope.aliyuncs.com/compatible-mode/v1", "openai", "qwen-plus",
            brandColor = 0xFF6C3CE9, glyph = "通", tags = listOf("国产", "API Key", "OpenAI 兼容"),
            signupUrl = "https://bailian.console.aliyun.com"),
        VendorPreset("智谱 GLM", "https://open.bigmodel.cn/api/paas/v4", "openai", "glm-4-plus",
            brandColor = 0xFF3859FF, glyph = "智", tags = listOf("国产", "API Key", "OpenAI 兼容"),
            signupUrl = "https://open.bigmodel.cn"),
        VendorPreset("Kimi", "https://api.moonshot.cn/v1", "openai",
            brandColor = 0xFF16191E, glyph = "K", tags = listOf("国产", "API Key", "OpenAI 兼容"),
            signupUrl = "https://platform.moonshot.cn"),
        VendorPreset("MiniMax", "https://api.minimax.cn/v1", "openai", "MiniMax-M3.1-Flash",
            brandColor = 0xFFD92B4F, glyph = "M", tags = listOf("国产", "API Key", "OpenAI 兼容"),
            signupUrl = "https://www.minimaxi.com"),
        VendorPreset(
            "豆包（火山方舟）", "https://ark.cn-beijing.volces.com/api/v3", "openai",
            note = "填火山方舟的 API Key（按量付费）。模型名填控制台里的模型 ID 或推理接入点 ID，" +
                "也可以先填好 Key 用「获取可用模型」拉清单。",
            brandColor = 0xFF1664FF, glyph = "豆", tags = listOf("国产", "API Key", "OpenAI 兼容"), signupUrl = "https://console.volcengine.com"
        ),
        VendorPreset("阶跃星辰", "https://api.stepfun.com/v1", "openai",
            brandColor = 0xFF0057FF, glyph = "阶", tags = listOf("国产", "API Key", "OpenAI 兼容"),
            signupUrl = "https://platform.stepfun.com"),
        VendorPreset(
            "硅基流动", "https://api.siliconflow.cn/v1", "openai",
            note = "国内站地址。国际站是 api.siliconflow.com，两站账号与 Key 不互通，别混填。",
            brandColor = 0xFF6E29F6, glyph = "硅", tags = listOf("国产", "聚合", "API Key"), signupUrl = "https://cloud.siliconflow.cn"
        ),
        VendorPreset(
            "Gemini（AI Studio）",
            "https://generativelanguage.googleapis.com/v1beta/openai", "openai",
            note = "填 Google AI Studio 的 API Key，按量计费。注意：Gemini Pro 订阅额度不能用在这里，" +
                "Google 不开放第三方应用使用订阅额度，借用订阅凭据有封号风险，机枢不做这种接入。",
            brandColor = 0xFF4285F4, glyph = "G", tags = listOf("API Key", "OpenAI 兼容"), signupUrl = "https://aistudio.google.com"
        ),
        VendorPreset(
            "OpenRouter", "https://openrouter.ai/api/v1", "openai",
            note = "可以手填 OpenRouter 的 API Key，也可以在模型页点 OpenRouter 厂商用「登录 OpenRouter」" +
                "官方授权自动建 Key，不用自己去控制台抄。",
            brandColor = 0xFF3F3F46, glyph = "OR", tags = listOf("聚合", "API Key", "可登录授权"), signupUrl = "https://openrouter.ai", signupLabel = "注册/登录"
        ),
        VendorPreset(
            "Grok（xAI）", "https://api.x.ai/v1", "openai",
            note = "填 xAI 的 API Key，按量计费。模型名用「获取可用模型」拉清单后点选。",
            brandColor = 0xFF000000, glyph = "X", tags = listOf("API Key", "OpenAI 兼容"), signupUrl = "https://console.x.ai"
        ),
        VendorPreset("OpenAI", "https://api.openai.com/v1", "responses",
            brandColor = 0xFF0D0D0D, glyph = "O", tags = listOf("API Key", "Responses 协议"),
            signupUrl = "https://platform.openai.com"),
        VendorPreset("Anthropic", "https://api.anthropic.com", "anthropic",
            brandColor = 0xFFC15F3C, glyph = "A", tags = listOf("API Key", "Anthropic 协议"),
            signupUrl = "https://console.anthropic.com"),
        // —— 订阅 Key（Coding/Token Plan）：专用 Key + 专用端点，与按量 Key 不互通 ——
        VendorPreset(
            "GLM Coding Plan（订阅）", "https://open.bigmodel.cn/api/coding/paas/v4", "openai",
            note = "填 GLM Coding Plan 的订阅 Key，与按量付费的 API Key 不互通，地址也必须用这个订阅端点。" +
                "官方条款要求套餐仅用于官方支持的工具与交互式编程场景，机枢不是智谱官方支持工具，" +
                "是否在机枢里用请自行判断条款风险；不要把请求伪装成其他客户端。",
            brandColor = 0xFF3859FF, glyph = "智", tags = listOf("订阅", "Coding Plan", "国产"), signupUrl = "https://open.bigmodel.cn", signupLabel = "开通订阅"
        ),
        VendorPreset(
            "Kimi Code（订阅）", "https://api.kimi.com/coding/v1", "openai",
            note = "填 Kimi Code 会员控制台生成的订阅 Key（只显示一次），与 Moonshot 按量 Key 不互通。" +
                "套餐限交互式编程场景；官方明确要求保持真实客户端身份，篡改请求头/UA 可能被停用权益，" +
                "机枢不会做任何伪装，也不是 Kimi/Moonshot 官方支持工具，请自行判断条款风险。" +
                "可用模型随会员档位不同，用「获取可用模型」拉清单点选。",
            brandColor = 0xFF16191E, glyph = "K", tags = listOf("订阅", "Coding Plan", "国产"), signupUrl = "https://www.kimi.com", signupLabel = "开通订阅"
        ),
        VendorPreset(
            "通义 Coding Plan（订阅）", "https://coding.dashscope.aliyuncs.com/v1", "openai",
            note = "填通义 Coding Plan 的订阅 Key（sk-sp- 开头），与按量付费的 sk- Key 不互通。" +
                "官方条款限交互式编程使用，禁止自动化脚本、自定义后端与非交互式批量调用，" +
                "且套餐数据可能用于模型训练；机枢不是阿里云官方支持工具，请自行判断条款风险。",
            brandColor = 0xFF6C3CE9, glyph = "通", tags = listOf("订阅", "Coding Plan", "国产"), signupUrl = "https://bailian.console.aliyun.com", signupLabel = "开通订阅"
        ),
        VendorPreset(
            "豆包 Coding Plan（订阅）", "https://ark.cn-beijing.volces.com/api/coding/v3", "openai",
            note = "填火山方舟 Coding Plan 的订阅 Key，地址必须用这个订阅端点：" +
                "指到按量地址 /api/v3 会改走按量付费、扣余额而不是套餐额度。套餐限交互式编程场景，" +
                "机枢不是火山引擎官方支持工具，请自行判断条款风险。",
            brandColor = 0xFF1664FF, glyph = "豆", tags = listOf("订阅", "Coding Plan", "国产"), signupUrl = "https://console.volcengine.com", signupLabel = "开通订阅"
        ),
        VendorPreset(
            "阶跃 Step Plan（订阅）", "https://api.stepfun.com/step_plan/v1", "openai",
            note = "填阶跃 Step Plan 的订阅 Key。国内站（api.stepfun.com）与海外站（api.stepfun.ai）" +
                "的 Key 不互通。套餐限交互式编程场景，机枢不是阶跃官方支持工具，请自行判断条款风险。",
            brandColor = 0xFF0057FF, glyph = "阶", tags = listOf("订阅", "Step Plan", "国产"), signupUrl = "https://platform.stepfun.com", signupLabel = "开通订阅"
        ),
        VendorPreset(
            "MiniMax Token Plan（订阅）", "https://api.minimaxi.com/v1", "openai",
            note = "填 MiniMax Token/M Plan 的订阅 Key（sk-cp- 开头），与按量付费 Key 不互通，" +
                "填错会直接鉴权失败。套餐限交互式编程场景，机枢不是 MiniMax 官方支持工具，" +
                "请自行判断条款风险。",
            brandColor = 0xFFD92B4F, glyph = "M", tags = listOf("订阅", "Token Plan", "国产"), signupUrl = "https://www.minimaxi.com", signupLabel = "开通订阅"
        ),
        // —— 本地 ——
        VendorPreset("Ollama 本地", "http://127.0.0.1:11434/v1", "openai",
            brandColor = 0xFF111111, glyph = "Ol", tags = listOf("本地运行", "开源", "无需 Key"),
            signupUrl = "https://ollama.com", signupLabel = "官网下载"),
        VendorPreset("vLLM 本地", "http://127.0.0.1:8000/v1", "openai",
            brandColor = 0xFF1B7FC1, glyph = "v", tags = listOf("本地运行", "开源", "无需 Key"),
            signupUrl = "https://docs.vllm.ai", signupLabel = "官网文档"),
    )
}
