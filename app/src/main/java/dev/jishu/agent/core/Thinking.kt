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
 */
object Thinking {

    const val OFF = "off"
    const val LOW = "low"
    const val MEDIUM = "medium"
    const val HIGH = "high"

    /** 把任意输入收敛到四个合法档位，非法值一律当 off（默认最省）。 */
    fun normalize(level: String): String =
        level.trim().lowercase().let {
            if (it == LOW || it == MEDIUM || it == HIGH) it else OFF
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

    /**
     * OpenAI Chat Completions（含绝大多数兼容方言）。
     *
     * @param paramsSupported 这个档案是否还允许发思考参数。被 400 拒过一次的档案
     *        由上层置 false（见 Prefs.markThinkUnsupported），以后直接不发，
     *        免得每次请求都先撞一次 400 再降级。
     */
    fun applyChat(body: JSONObject, level: String, baseUrl: String, paramsSupported: Boolean) {
        if (!paramsSupported) return
        val base = baseUrl.lowercase()
        val lvl = normalize(level)
        when {
            // 智谱 GLM / z.ai：默认开着，off 必须显式 disabled 才有用
            base.contains("bigmodel") || base.contains("zhipu") || base.contains("z.ai") ->
                body.put("thinking", JSONObject().put("type", if (lvl == OFF) "disabled" else "enabled"))

            // 通义 DashScope：同为默认开，靠布尔开关
            base.contains("dashscope") || base.contains("aliyun") ->
                body.put("enable_thinking", lvl != OFF)

            // DeepSeek 官方没有思考开关字段：思考与否是两个模型名（chat / reasoner）。
            // 发 reasoning_effort 会被直接拒，所以这里一个字段都不加。
            base.contains("api.deepseek.com") -> Unit

            // 其余 OpenAI 兼容：显式 none 才是「真关」，minimal 是部分老端点的兜底值
            else -> body.put("reasoning_effort", if (lvl == OFF) "none" else lvl)
        }
    }

    /** OpenAI Responses 协议：思考用 reasoning.effort，none 即显式关闭。 */
    fun applyResponses(body: JSONObject, level: String, paramsSupported: Boolean) {
        if (!paramsSupported) return
        val lvl = normalize(level)
        body.put("reasoning", JSONObject().put("effort", if (lvl == OFF) "none" else lvl))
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

    /** 从已有请求体里摘掉思考相关字段（兜底用，正常路径是构建时就跳过）。 */
    fun strip(body: JSONObject) {
        listOf("reasoning", "reasoning_effort", "thinking", "enable_thinking").forEach {
            body.remove(it)
        }
    }
}
