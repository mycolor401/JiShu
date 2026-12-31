package dev.jishu.agent.core

/**
 * 上下文窗口推断（纯函数，无 Android 依赖，可直接 JVM 单测）。
 *
 * 为什么要有这个文件：窗口大小以前是设置页里一个全局手填的数字（默认 32000）。
 * 但模型档案是可以随时切的——切到 1M 窗口的模型时忘了改，就会一直按 32k 压缩，
 * 白白丢历史；切到 32k 的小模型时忘了改，就会把请求顶爆拿到 400。
 * 正确的是「窗口是模型属性，不是全局设置」，所以按模型名 + 端点地址推出来，
 * 用户在档案里填了值就以用户为准（0 = 自动）。
 *
 * 取值原则：
 *  - 宁可低估。低估只是早压缩，多花一次摘要；高估是端点直接 400，整轮全废。
 *  - 表里按「模型系列 → 该系列**最小**那档的窗口」来填，同系列型号差异放在更长前缀上覆盖。
 *  - 认不出来的（自建 vLLM、Ollama、随便一个名字）退回 [DEFAULT_WINDOW]。
 */

/** 认不出模型时用的保守值：主流开源模型跑在 ollama/vLLM 上的常见默认上下文。 */
const val DEFAULT_WINDOW = 32_000

/** 推断结果的合法区间，与 Prefs 里 context_limit 的收敛范围一致。 */
private const val MIN_WINDOW = 8_000
private const val MAX_WINDOW = 2_000_000

/**
 * 模型名 → 窗口（token）。
 *
 * 匹配规则：按 [MODEL_WINDOWS] 顺序找**第一个**命中的关键字（所以长前缀要排在前面，
 * 例如 "gpt-4.1" 必须排在 "gpt-4" 之前，否则 1M 的 4.1 会被 8k 的 4 抢先命中）。
 * 显式写进模型名的窗口标记（如 "128k"、"1m"、"[200k]"）优先级最高。
 *
 * @param model 模型名，例如 "deepseek-chat" / "claude-sonnet-4-20250514" / "qwen3-max-1m"
 * @param baseUrl 端点地址，用于识别本地推理（ollama/vLLM 一般给不了大窗口）
 */
fun inferContextWindow(model: String, baseUrl: String = ""): Int {
    val m = model.lowercase()
    val u = baseUrl.lowercase()

    // 0) 模型名里自带窗口标记：qwen-long-1m、glm-4-128k、xxx[32k] 这类，最可信
    explicitWindowTag(m)?.let { return it }

    // 1) 模型系列表（顺序敏感：先长前缀后短前缀）
    for ((key, win) in MODEL_WINDOWS) {
        if (m.contains(key)) return win
    }

    // 2) 本地推理端点：ollama / llama.cpp / vLLM 默认给的窗口通常就是这个量级
    if (u.contains("localhost") || u.contains("127.0.0.1") ||
        u.contains(":11434") || u.contains(":8000") || u.contains(":8080") ||
        u.contains("ollama") || u.contains("llamacpp")
    ) {
        return DEFAULT_WINDOW
    }

    return DEFAULT_WINDOW
}

/**
 * 模型系列 → 窗口。**必须按前缀长度从长到短排**，第一个命中的生效。
 */
private val MODEL_WINDOWS: List<Pair<String, Int>> = listOf(
    // ---- Anthropic：全系 200k（1M beta 需要在请求头里开，默认按 200k 算）----
    "claude-3" to 200_000,
    "claude-4" to 200_000,
    "claude-sonnet" to 200_000,
    "claude-opus" to 200_000,
    "claude-haiku" to 200_000,
    "claude" to 200_000,

    // ---- Google：1.5 Pro 是 2M，其余 Gemini 现代型号 1M ----
    "gemini-1.5-pro" to 2_000_000,
    "gemini-1.0" to 32_000,
    "gemini" to 1_000_000,

    // ---- OpenAI ----
    "gpt-5" to 400_000,
    "gpt-4.1" to 1_000_000,
    "gpt-4o" to 128_000,
    "gpt-4-turbo" to 128_000,
    "gpt-4-32k" to 32_000,
    "gpt-4" to 8_192,
    "gpt-3.5" to 16_385,
    "o1" to 200_000,
    "o3" to 200_000,
    "o4" to 200_000,

    // ---- DeepSeek：V3.1 之后 128k；V4 系列（含 flash）实测端点给到 1M；R1(reasoner) 与 V3 早期 64k ----
    // 顺序敏感：先放特例，再放版本号，最后才是兜底的 "deepseek"。
    "deepseek-reasoner" to 64_000,
    "deepseek-r1" to 64_000,
    "deepseek-v4" to 1_000_000,
    "deepseek-v3.1" to 128_000,
    "deepseek-v3.2" to 128_000,
    "deepseek-flash" to 1_000_000,
    "deepseek-chat" to 128_000,
    "deepseek-v3" to 64_000,
    "deepseek" to 128_000,

    // ---- 通义千问：qwen-long 才是 1M/10M，其余 128k ----
    "qwen-long" to 1_000_000,
    "qwen2.5-1m" to 1_000_000,
    "qwen-turbo" to 128_000,
    "qwen-plus" to 128_000,
    "qwen-max" to 128_000,
    "qwen3" to 128_000,
    "qwen2.5" to 128_000,
    "qwen" to 128_000,

    // ---- 月之暗面 Kimi：128k（kimi-latest 200k，按保守取）----
    "kimi" to 128_000,
    "moonshot" to 128_000,

    // ---- 智谱 GLM：4 系列 128k ----
    "glm-4" to 128_000,
    "glm" to 128_000,

    // ---- 字节豆包 ----
    "doubao" to 128_000,

    // ---- 开源系 ----
    "llama-4" to 1_000_000,
    "llama-3.1" to 128_000,
    "llama-3" to 8_192,
    "llama" to 8_192,
    "mistral-large" to 128_000,
    "mistral" to 32_000,
    "mixtral" to 32_000,
    "yi-" to 32_000,
    "internlm" to 32_000,
    "phi-" to 128_000,
    "gemma" to 8_192,
)

/**
 * 解析模型名里的显式窗口标记：`-1m`、`_128k`、`[200k]`、`(32k)`。
 *
 * 只在标记前一个字符是非字母时才算（避免 "glm-4" 里的数字被误读），
 * 同时要求数字后面紧跟 k/m 且再后面不是字母（"1m" 命中，"1max" 不命中）。
 */
internal fun explicitWindowTag(model: String): Int? {
    val re = Regex("""(?<![a-z0-9])(\d{1,4})\s*([km])(?![a-z])""")
    val hit = re.find(model) ?: return null
    val n = hit.groupValues[1].toIntOrNull() ?: return null
    if (hit.groupValues[2] == "m") {
        // "1m"=1,000,000；但 "4m" 这种多半是版本号不是窗口，超过 3 就当没写
        if (n > 3) return null
        return (n * 1_000_000).coerceAtMost(MAX_WINDOW)
    }
    // "128k" / "200k" / "32k"；<8 的（如 4k）也认，交给 coerceIn 收敛
    return (n * 1_000).coerceIn(MIN_WINDOW, MAX_WINDOW)
}
