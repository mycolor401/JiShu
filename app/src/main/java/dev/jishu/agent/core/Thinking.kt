package dev.jishu.agent.core

import org.json.JSONObject

/**
 * 思考等级 → 各家端点原生字段的翻译层。
 *
 * 之所以要单独抽出来，是因为旧实现有三个互相独立的毛病：
 *
 * 1. **只接了一条协议**。翻译函数只在 OpenAI Chat Completions 分支里调用，
 *    Anthropic 与 Responses 两条协议的请求体里连字段都没碰过——
 *    用户切到那两个协议时，四个档位是纯装饰。
 * 2. **off 被实现成「不发字段」**。注释写着「不发即默认」，可多数端点（DeepSeek 中转、
 *    智谱、通义）默认就是开着思考的，不发等于没关。于是「关」这一档在最常见的
 *    OpenAI 兼容分支上等于没接线，界面照样蹦思考过程。
 * 3. **档位值被原样透传**。low/medium/high 直接当 reasoning_effort 发出去，
 *    端点不认就 400；而 400 又会触发「剥掉全部工具调用」的历史降级。
 *    一个参数方言写错，代价是模型失忆 + 反复重做同一件事。
 *
 * 所以这里的原则是：**能显式关就显式关，关不了就别发，发错了要能被单独摘掉**。
 *
 * ---
 *
 * 【2026-12 增补：xhigh / max 两档】
 *
 * MiniMax 的 M4 / M3.1-Flash 原生支持五档思考深度：
 * `low < medium < high < xhigh < max`，省略时默认 `max`。
 * 之前机枢最高只到 `high`，等于把 MiniMax 用户锁在官方中位。
 *
 * 但「加两档」不是加两个常量就完事，因为**各家的值域根本不一致**：
 *
 * | 端点 | 原生值域 | 关档可行？ |
 * |---|---|---|
 * | MiniMax M4 / M3.1-Flash | low/medium/high/xhigh/max | **不可**（强制开思考，none 与 disabled 都 400）|
 * | OpenAI 官方 Responses | minimal/low/medium/high | 可（none）|
 * | 智谱 GLM / 通义 | 无档位，只有开关 | 可（disabled / enable_thinking=false）|
 * | DeepSeek 官方 | 无思考参数，靠模型名区分 | 不适用 |
 * | Anthropic 协议 | 本就不支持 | 不适用 |
 * | 其余 OpenAI 兼容 | low/medium/high，部分支持 xhigh | 可（none）|
 *
 * 所以这里的做法是**按端点裁剪值域**，而不是把档位原样丢出去等 400：
 * 能原生支持的发高档；不认档位的只发开关；强制开思考的端点把「关」降级成最低档。
 * 真正判断不了的情况（某个中转自己实现了一套档位）交给 [OpenAiClient] 的
 * 400 降档阶梯兜底，而不是在这里猜。
 */
object Thinking {

    const val OFF = "off"
    const val LOW = "low"
    const val MEDIUM = "medium"
    const val HIGH = "high"
    const val XHIGH = "xhigh"
    const val MAX = "max"

    /** 全部合法档位，由低到高。UI 顺序以此为准。 */
    val LEVELS = listOf(OFF, LOW, MEDIUM, HIGH, XHIGH, MAX)

    /** 参与「思考深度」排序的档位（不含 off）。 */
    private val DEPTHS = listOf(LOW, MEDIUM, HIGH, XHIGH, MAX)

    /**
     * 各档位的默认中文标签，供设置页与聊天页共用。
     * 两处 UI 之前各写了一份字符串，改档位时容易漏改一处。
     */
    fun label(level: String): String = when (normalize(level)) {
        LOW -> "低"
        MEDIUM -> "中"
        HIGH -> "高"
        XHIGH -> "超高"
        MAX -> "最高"
        else -> "关"
    }

    /** 把任意输入收敛到六个合法档位，非法值一律当 off（默认最省）。 */
    fun normalize(level: String): String =
        level.trim().lowercase().let {
            if (it in LEVELS) it else OFF
        }

    fun isOn(level: String): Boolean = normalize(level) != OFF

    /**
     * 档案指纹：用于记住「这个端点不认思考参数」。
     *
     * 用 baseUrl+model 而不是 profile.id：同一个中转地址下换模型，能不能关思考
     * 往往是模型级的差异（同一家可能一个模型认 reasoning_effort、另一个不认）。
     */
    fun profileKey(baseUrl: String, model: String): String =
        baseUrl.trim().trimEnd('/').lowercase() + "|" + model.trim()

    /* ---------------- 端点方言判定 ---------------- */

    /**
     * 端点的思考方言。
     *
     * 判定必须同时看**地址**和**模型名**，而且是**模型名优先、地址兜底**。
     *
     * 为什么必须看模型名：现在大量请求走的是中转/聚合地址（自建 127.0.0.1 网关、
     * 各种 one-api 类转发），地址里根本没有厂商信息，但后面的模型名往往带着
     * 厂商前缀——`workbuddy/minimax-m2.5`、`qwenwork/flash`、`glm-5.2`。
     * 只看地址的话，这些请求会被当成「未知端点」，于是 MiniMax 的五档用不上、
     * 智谱/通义的开关键也认不出来。
     *
     * 为什么模型名优先：模型名比地址更具体。一个地址后面挂什么模型，
     * 才是决定用哪个字段的决定因素——同一个 `api.minimax.cn` 上既可能有
     * MiniMax 自家模型，也可能有别人转发来的 GLM。所以模型名能定的时候以它为准，
     * 模型名定不了（不认识的名字、空名字）才退回地址判断。
     */
    enum class Dialect {
        /** MiniMax：reasoning_effort 五档，强制开思考，关档只能用最低档代替。 */
        MINIMAX,

        /** 智谱 GLM：thinking.type = enabled / disabled，只有开关没有档位。 */
        ZHIPU,

        /** 通义 Qwen：enable_thinking 布尔开关，只有开关没有档位。 */
        QWEN,

        /** DeepSeek reasoner：恒定开启思考，没有任何可调的思考参数。 */
        NO_PARAM,

        /** OpenAI 官方：reasoning.effort，gpt-5 系列只认到 high。 */
        OPENAI_OFFICIAL,

        /** 其余 OpenAI 兼容：reasoning_effort，值域不预设上限。 */
        GENERIC,
    }

    private fun modelOf(model: String): String = model.trim().lowercase()

    /** 解析这个档案的思考方言：模型名优先，模型名不认识才看地址。 */
    fun dialect(baseUrl: String, model: String = ""): Dialect {
        val m = modelOf(model)
        // —— 第一优先：模型名 ——
        when {
            // DeepSeek reasoner：恒定思考，没有可调参数
            m.contains("deepseek") && m.contains("reasoner") -> return Dialect.NO_PARAM
            m.contains("minimax") -> return Dialect.MINIMAX
            m.contains("glm") -> return Dialect.ZHIPU
            // qwen / qwq 走通义的 enable_thinking
            m.contains("qwen") || m.contains("qwq") -> return Dialect.QWEN
        }
        // —— 第二优先：地址 ——
        val base = baseUrl.lowercase()
        return when {
            base.contains("bigmodel") || base.contains("zhipu") || base.contains("z.ai") -> Dialect.ZHIPU
            base.contains("dashscope") || base.contains("aliyun") -> Dialect.QWEN
            base.contains("minimax") -> Dialect.MINIMAX
            base.contains("api.deepseek.com") -> Dialect.NO_PARAM
            base.contains("api.openai.com") -> Dialect.OPENAI_OFFICIAL
            else -> Dialect.GENERIC
        }
    }

    /** 该端点是否强制开思考（关档无效，只能用最低档代替）。 */
    fun forcesThinking(baseUrl: String, model: String = ""): Boolean =
        dialect(baseUrl, model) == Dialect.MINIMAX

    /** 该端点的思考是不是只有开关、没有档位（智谱 / 通义）。 */
    fun switchOnly(baseUrl: String, model: String = ""): Boolean =
        dialect(baseUrl, model) in listOf(Dialect.ZHIPU, Dialect.QWEN)

    /**
     * 该端点是智谱系（用 `thinking.type`），而不是通义系（用 `enable_thinking`）。
     *
     * 两家的开关字段名不同，发错了就是 400，所以必须分开判。
     */
    fun isZhipu(baseUrl: String, model: String = ""): Boolean =
        dialect(baseUrl, model) == Dialect.ZHIPU

    /** 该端点压根没有思考参数（DeepSeek 官方靠模型名区分）。 */
    fun noThinkingParam(baseUrl: String, model: String = ""): Boolean =
        dialect(baseUrl, model) == Dialect.NO_PARAM

    /**
     * 该端点原生支持的最高档位。
     *
     * @return null = 不认档位（只有开关，或压根没有思考参数）
     */
    fun maxNativeLevel(baseUrl: String, model: String = ""): String? = when (dialect(baseUrl, model)) {
        // MiniMax：官方五档全认
        Dialect.MINIMAX -> MAX
        // 智谱 / 通义 / DeepSeek：思考是布尔开关或模型名，没有档位
        Dialect.ZHIPU, Dialect.QWEN, Dialect.NO_PARAM -> null
        // OpenAI 官方：gpt-5 系列到 high 为止（部分新模支持 xhigh，保守夹到 high）
        Dialect.OPENAI_OFFICIAL -> HIGH
        // 其余（含各种中转地址）：**不预设上限**。
        //
        // 之前的实现默认夹到 xhigh，理由是「max 留给明确支持的端点，避免撞 400」。
        // 但这等于替用户把档位按住：中转后面挂的就是 MiniMax M4，
        // 用户选「最高」却被悄悄降成「超高」，界面上还看不出差别。
        // 现在改成「选什么发什么」，把值域判断交给 400 降档阶梯——
        // 端点真不认就会降一档重试（max→xhigh→high→medium→low），
        // 而认的话就直接吃满用户要的深度。
        Dialect.GENERIC -> MAX
    }

    /**
     * 把用户选的档位夹到该端点支持的范围内。
     *
     * @return null = 该端点不认档位（调用方只发开关）
     */
    fun clampToNative(level: String, baseUrl: String, model: String = ""): String? {
        val lvl = normalize(level)
        if (lvl == OFF) return OFF
        val cap = maxNativeLevel(baseUrl, model) ?: return null
        val idx = DEPTHS.indexOf(lvl)
        val capIdx = DEPTHS.indexOf(cap)
        if (idx < 0) return cap
        return DEPTHS[minOf(idx, capIdx)]
    }

    /* ---------------- 请求体翻译 ---------------- */

    /**
     * OpenAI Chat Completions（含绝大多数兼容方言）。
     *
     * @param paramsSupported 这个档案是否还允许发思考参数。被 400 拒过一次的档案
     *        由上层置 false（见 Prefs.markThinkUnsupported），以后直接不发，
     *        免得每次请求都先撞一次 400 再降级。
     * @param allowNone 端点是否接受「显式关闭」。被拒过一次后上层置 false，
     *        此时「关」档就不再发 none——否则每次都撞同一个 400。
     */
    fun applyChat(
        body: JSONObject,
        level: String,
        baseUrl: String,
        paramsSupported: Boolean,
        allowNone: Boolean = true,
        model: String = "",
    ) {
        if (!paramsSupported) return
        val lvl = normalize(level)
        when {
            // 智谱 GLM / z.ai：默认开着，off 必须显式 disabled 才有用
            switchOnly(baseUrl, model) && isZhipu(baseUrl, model) ->
                body.put("thinking", JSONObject().put("type", if (lvl == OFF && allowNone) "disabled" else "enabled"))

            // 通义 DashScope：同为默认开，靠布尔开关
            switchOnly(baseUrl, model) ->
                body.put("enable_thinking", !(lvl == OFF && allowNone))

            // DeepSeek 官方没有思考开关字段：思考与否是两个模型名（chat / reasoner）。
            // 发 reasoning_effort 会被直接拒，所以这里一个字段都不加。
            noThinkingParam(baseUrl, model) -> Unit

            // MiniMax：强制开思考，「关」等价于最低档；档位原生五档全认
            forcesThinking(baseUrl, model) -> {
                val eff = when (lvl) {
                    OFF -> LOW
                    else -> clampToNative(lvl, baseUrl, model) ?: LOW
                }
                body.put("reasoning_effort", eff)
            }

            // 其余 OpenAI 兼容：显式 none 才是「真关」，minimal 是部分老端点的兜底值。
            // 档位先按端点值域夹一次，避免高档直接撞 400。
            else -> {
                val clamped = clampToNative(lvl, baseUrl, model)
                when {
                    clamped == null -> Unit // 不认档位：什么都不发
                    clamped == OFF -> if (allowNone) body.put("reasoning_effort", "none")
                    else -> body.put("reasoning_effort", clamped)
                }
            }
        }
    }

    /** OpenAI Responses 协议：思考用 reasoning.effort，none 即显式关闭。 */
    fun applyResponses(
        body: JSONObject,
        level: String,
        baseUrl: String,
        paramsSupported: Boolean,
        allowNone: Boolean = true,
        model: String = "",
    ) {
        if (!paramsSupported) return
        val lvl = normalize(level)
        val clamped = clampToNative(lvl, baseUrl, model)
        val eff = when {
            clamped == null -> null
            clamped == OFF -> if (allowNone) "none" else null
            else -> clamped
        }
        if (eff != null) body.put("reasoning", JSONObject().put("effort", eff))
    }

    /**
     * Anthropic Messages：**刻意什么都不做**。
     *
     * 开启 thinking 后，服务端要求后续每一轮都把带 signature 的 thinking 块原样回传，
     * 否则直接 400。而 ChatMessage.reasoning 只存了文本、没存 signature，
     * 硬开会把每个多轮会话打成 400 → 历史降级 → 模型失忆。
     * 等历史层能存 signature 再补这条路径，宁可现在不生效也不做半个假支持。
     */
    fun applyAnthropic(body: JSONObject, level: String) {
        // 故意留空：Anthropic 默认就不思考，off 无需额外字段。
    }

    /**
     * 该协议下档位是否真的会改变请求体。UI 用它决定要不要提示「此协议不生效」。
     */
    fun effective(apiType: String): Boolean = when (apiType) {
        "anthropic" -> false
        else -> true
    }

    /* ---------------- 400 自愈辅助 ---------------- */

    /**
     * 400 错误体是否在抱怨思考参数。
     *
     * 命中就只摘掉思考字段重发一次——绝不能因为一个参数的方言不对，
     * 就把整段工具调用历史剥掉（那是让模型以为自己没跑过工具）。
     */
    fun errorMentionsThinking(errBody: String): Boolean {
        val b = errBody.lowercase()
        return listOf("reasoning", "thinking", "budget_tokens", "effort").any { b.contains(it) }
    }

    /**
     * 400 错误体是否在说「这个档位值不合法」（而不是「不认这个字段」）。
     *
     * 为什么要区分：档位值不合法（端点只认到 high、我们发了 max）是可以**降一档重试**
     * 的 recoverable 情况；而「端点压根不认思考参数」只能彻底摘掉。
     * 早期实现把两者混为一谈，结果一次高档位失败就把整个档案永久拉黑，
     * 用户之后切回 low/medium 也再也发不出思考参数——调档位毫无反应且无提示。
     */
    fun errorMentionsBadLevel(errBody: String): Boolean {
        val b = errBody.lowercase()
        val bad = listOf(
            "invalid", "not supported", "unsupported", "not valid", "must be",
            "unknown", "out of range", "expect", "allowed values", "one of",
        )
        val names = listOf("xhigh", "max", "high", "medium", "low", "none")
        return names.any { b.contains(it) } && bad.any { b.contains(it) }
    }

    /**
     * 400 错误体是否在说「关档不被允许」（端点强制开思考）。
     *
     * 命中后不该把整个档案拉黑——只是「关」这一档不可用，
     * 其它档位照常。把这两件事混在一起，正是「调档位毫无反应」的根源。
     */
    fun errorRejectsOff(errBody: String): Boolean {
        val b = errBody.lowercase()
        val saysNo = listOf(
            "not allowed", "cannot be disabled", "can't be disabled", "must be enabled",
            "requires adaptive", "adaptive thinking", "cannot disable", "can't disable",
        )
        return saysNo.any { b.contains(it) }
    }

    /**
     * 把档位往下退一档，用于「值域非法」的 400 自愈。
     *
     * 只降档位、不摘字段：降完还能继续思考，只是没那么深。
     * 退到 low 还不行就返回 null，由上层走「彻底摘掉」的最后一档。
     */
    fun stepDown(level: String): String? = when (normalize(level)) {
        MAX -> XHIGH
        XHIGH -> HIGH
        HIGH -> MEDIUM
        MEDIUM -> LOW
        else -> null
    }

    /** 从已有请求体里摘掉思考相关字段（兜底用，正常路径是构建时就跳过）。 */
    fun strip(body: JSONObject) {
        listOf("reasoning", "reasoning_effort", "thinking", "enable_thinking").forEach {
            body.remove(it)
        }
    }
}
