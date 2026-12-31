package dev.jishu.agent.llm

import dev.jishu.agent.core.ChatMessage
import dev.jishu.agent.core.Http
import dev.jishu.agent.core.ModelProfile
import dev.jishu.agent.core.Prefs
import dev.jishu.agent.core.Role
import dev.jishu.agent.core.Thinking
import dev.jishu.agent.core.ToolCall
import dev.jishu.agent.core.ToolSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import dev.jishu.agent.core.safe
import dev.jishu.agent.core.safeOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * JSONObject.optString 遇到 JSON 空值时会返回「空值的四字母字面量」，
 * 流式分片里 reasoning_content / content 常显式给 null，直接拼就会把那个四字母字面量写进正文和思考过程。
 * 统一走这个安全取值：JSON null 与缺失一律当空串。
 */
internal fun JSONObject.safeStr(key: String): String = if (isNull(key)) "" else optString(key)

/** 订阅通道里全部本地工具所在的 namespace 名（官方要求 function 工具分组进 namespace）。 */
internal const val CHATGPT_TOOL_NAMESPACE = "jishu"

/**
 * 订阅通道结构化错误码 → 用户能照着做的文案（官方 Errors and recovery 表）。
 * 返回 null 表示不是已知的订阅错误码，调用方回落到通用文案。
 */
internal fun subscriptionErrorMessage(code: String, serverMessage: String = ""): String? = when (code) {
    "subscription_sharing_usage_limit_exceeded" ->
        "ChatGPT 套餐用量已达上限（可能是套餐额度，也可能是机枢这个应用的限额）。" +
            "请到 ChatGPT 设置 → Usage 查看用量与限额，恢复后再继续；也可以先切到其他模型档案。"
    "subscription_sharing_usage_unavailable", "subscription_sharing_user_unavailable" ->
        "ChatGPT 套餐用量暂时无法校验，登录凭据已保留，请稍后再试。"
    "subscription_sharing_user_not_eligible" ->
        "当前 ChatGPT 账号/工作区不能用套餐额度跑机枢（资格或策略限制），重试和重新登录都解决不了，" +
            "请换一个账号，或改用自己的 API Key 档案。"
    "subscription_sharing_unsupported_capability" ->
        "这次请求里有订阅通道不支持的内容或工具，已停止发送" +
            (if (serverMessage.isNotBlank()) "（服务端说明：$serverMessage）" else "") +
            "。可以换个说法重试，或切到 API Key 档案。"
    "subscription_sharing_route_not_supported" ->
        "订阅通道不支持这个请求路径，请确认机枢已更新到最新版；仍不行请切到 API Key 档案。"
    "subscription_sharing_invalid_user" ->
        "ChatGPT 登录状态校验失败，请到 设置 → 模型 → ChatGPT 订阅 重新登录。"
    "chatpass_v2_scope_not_authorized", "chatpass_v2_invalid_authorization_context" ->
        "这个账号的授权不包含套餐额度使用权限，请到 设置 → 模型 → ChatGPT 订阅 点「启用套餐额度」重新授权。"
    else -> null
}

/** 订阅错误里重试同一请求毫无意义的（用量/资格/能力/路径），建连重试要跳过。 */
internal fun isNonRetryableSubscriptionError(errBody: String): Boolean =
    listOf(
        "subscription_sharing_usage_limit_exceeded",
        "subscription_sharing_user_not_eligible",
        "subscription_sharing_unsupported_capability",
        "subscription_sharing_route_not_supported",
        "chatpass_v2_scope_not_authorized",
        "chatpass_v2_invalid_authorization_context",
    ).any { errBody.contains(it) }

/**
 * 订阅通道 HTTP 错误文案。先按结构化 error.code 映射；没有 code 时按官方
 * direct-admission 状态表（401/403/503，body 可能只是 {"detail":...}）给提示。
 */
internal fun subscriptionHttpError(code: Int, body: String): String {
    val errCode = runCatching {
        JSONObject(body).optJSONObject("error")?.safeStr("code") ?: ""
    }.getOrDefault("")
    val serverMsg = runCatching {
        JSONObject(body).optJSONObject("error")?.safeStr("message")
            ?: JSONObject(body).safeStr("detail")
    }.getOrDefault("")
    subscriptionErrorMessage(errCode, serverMsg)?.let { return it }
    return when (code) {
        401 -> "ChatGPT 登录未被接受（401），请到 设置 → 模型 → ChatGPT 订阅 检查账号并重新登录"
        403 -> "ChatGPT 套餐通道拒绝了这次请求（403，可能是地区或策略限制）" +
            if (serverMsg.isNotBlank()) "：$serverMsg" else ""
        429 -> "请求过于频繁（429），请稍后再试"
        503 -> "ChatGPT 套餐通道暂时不可用（503），登录凭据已保留，请稍后重试"
        in 500..599 -> "服务端错误（$code），请稍后重试"
        else -> "HTTP $code：" + body.take(500)
    }
}

sealed class StreamEvent {
    data class Delta(val text: String) : StreamEvent()
    data class Reasoning(val text: String) : StreamEvent()
    data class Usage(val promptTokens: Int, val completionTokens: Int, val cachedTokens: Int = 0) : StreamEvent()
    /**
     * @param badChunks 解析失败的分片数（SSE 中途被截断/非 JSON 行）。>0 说明这轮数据链路不稳，
     *        上层值得提示一句，而不是让用户对着「回答莫名其妙变短」猜原因。
     * @param truncated 是否被长度上限截断（finish_reason=length）或流异常提前结束。
     */
    data class Finished(
        val message: ChatMessage,
        val finishReason: String,
        val badChunks: Int = 0,
        val truncated: Boolean = false,
    ) : StreamEvent()
    /**
     * @param httpCode 建连阶段的 HTTP 状态码，0 = 不是 HTTP 失败（网络层/流中途/鉴权等）
     * @param connectFailure 是否建连失败（IOException 重试耗尽）
     * 两者供备用档案故障转移判定（见 core/Failover），界面只看 [message]。
     */
    data class Failure(
        val message: String,
        val httpCode: Int = 0,
        val connectFailure: Boolean = false,
    ) : StreamEvent()
    /** 正在自动重试，提示用（不终止本轮） */
    data class Retry(val hint: String) : StreamEvent()
}

/**
 * OpenAI-compatible Chat Completions 流式客户端。
 * 设计借鉴点（来自 TaiXu）：SSE 正文/推理双通道、指标 usage、原生 function calling 增量拼装。
 */
class OpenAiClient(private val prefs: Prefs) {

    /**
     * 共享的 HTTP 客户端。
     *
     * 提到 companion 是因为原先它是实例字段，而 fetchModels / testConnection 每次都
     * new OpenAiClient(prefs)——等于每次拉模型列表、每次测连通都新建一套连接池和调度线程池，
     * 既浪费又无法复用已经握过手的 TCP/TLS 连接。共享后这些开销只付一次。
     */
    private val http = sharedHttp

    /*
     * 四个端点函数都转发到 [dev.jishu.agent.core.Endpoints]：界面上的地址预览与
     * 真正发请求必须是同一套归一规则，各写一遍迟早对不上。
     */
    private fun endpoint(baseUrl: String = prefs.baseUrl): String =
        dev.jishu.agent.core.Endpoints.chat(baseUrl)

    /** Anthropic Messages 端点：统一归到 /v1/messages。 */
    private fun anthropicEndpoint(baseUrl: String = prefs.baseUrl): String =
        dev.jishu.agent.core.Endpoints.anthropic(baseUrl)

    /** OpenAI Responses 端点：统一归到 /v1/responses。 */
    private fun responsesEndpoint(baseUrl: String = prefs.baseUrl): String =
        dev.jishu.agent.core.Endpoints.responses(baseUrl)

    /** 模型清单端点：把 chat 端点去掉尾巴换成 /models。 */
    private fun modelsEndpoint(baseUrl: String = prefs.baseUrl): String =
        dev.jishu.agent.core.Endpoints.models(baseUrl)

    /**
     * 这个档案是否还允许发思考参数。
     *
     * 被 400 拒过一次的档案会进 Prefs.thinkUnsupportedProfiles，之后直接不发——
     * 旧实现里「off 不发字段」看着安全，实际等于没关；改成显式发 none 之后
     * 又要防着方言不对的端点，所以用一个按 baseUrl|model 记忆的黑名单兜底，
     * 让一次 400 换永久安静，而不是每次请求都先撞一次。
     */
    private fun thinkAllowed(prof: ModelProfile): Boolean =
        Thinking.profileKey(prof.baseUrl, prof.model) !in prefs.thinkUnsupportedProfiles

    /**
     * 拉取这个 key 能用的模型清单（GET {base}/models）。
     * 让用户不必背模型名，端点支持就点选。失败信息原样带回，方便判断是地址错还是 key 错。
     *
     * 地址与 key 可覆盖：设置页编辑的是还没保存的档案，不能只读当前生效档案。
     */
    suspend fun fetchModels(
        baseUrl: String = prefs.baseUrl,
        apiKey: String = prefs.apiKey,
    ): Result<List<String>> = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url(modelsEndpoint(baseUrl))
                .addHeader("Authorization", "Bearer $apiKey")
                .get()
                .build()
            http.newCall(req).execute().use { r ->
                // 有上限地读（见 BodyLimit）：这一条走的是配置里的 baseUrl，同样不该无限读
                val text = dev.jishu.agent.core.BodyLimit.readResponse(r).text
                if (!r.isSuccessful) throw IllegalStateException("HTTP ${r.code}：${text.take(200)}")
                parseModelIds(text)
            }
        }
    }

    /**
     * 解析模型清单响应，两种形状都认：
     * - 标准 OpenAI：data[].id
     * - ChatGPT 订阅通道：models[].slug（只留 visibility=list，保服务端顺序，见官方文档）
     */
    private fun parseModelIds(text: String): List<String> {
        val root = JSONObject(text)
        root.optJSONArray("models")?.let { arr ->
            return (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                if (o.safeStr("visibility").let { it.isNotBlank() && it != "list" }) null
                else o.safeStr("slug").takeIf { it.isNotBlank() }
            }.distinct()
        }
        val arr = root.optJSONArray("data") ?: JSONArray()
        return (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.safeStr("id")?.takeIf { it.isNotBlank() }
        }.distinct().sorted()
    }

    /** ChatGPT 订阅账号可用模型（slug to 展示名）。401 时强制刷新 token 再试一次。 */
    suspend fun fetchChatGptModels(accountId: String): Result<List<Pair<String, String>>> =
        withContext(Dispatchers.IO) {
            runCatching {
                var token = dev.jishu.agent.core.ChatGptAuth.accessToken(prefs, accountId)
                var retried = false
                var result: List<Pair<String, String>>? = null
                while (result == null) {
                    val req = Request.Builder()
                        .url(dev.jishu.agent.core.ChatGptAuth.RESOURCE + "/models")
                        .addHeader("Authorization", "Bearer $token")
                        .get().build()
                    val (code, text) = http.newCall(req).execute().use { r ->
                        r.code to dev.jishu.agent.core.BodyLimit.readResponse(r).text
                    }
                    if (code == 401 && !retried) {
                        retried = true
                        token = dev.jishu.agent.core.ChatGptAuth.accessToken(
                            prefs, accountId, forceRefresh = true,
                        )
                        continue
                    }
                    if (code !in 200..299) {
                        throw IllegalStateException(subscriptionHttpError(code, text))
                    }
                    val arr = JSONObject(text).optJSONArray("models") ?: JSONArray()
                    result = (0 until arr.length()).mapNotNull { i ->
                        val o = arr.optJSONObject(i) ?: return@mapNotNull null
                        if (o.safeStr("visibility").let { it.isNotBlank() && it != "list" }) null
                        else o.safeStr("slug").takeIf { it.isNotBlank() }
                            ?.let { it to o.safeStr("display_name").ifBlank { it } }
                    }.distinctBy { it.first }
                }
                result ?: emptyList()
            }
        }

    /**
     * @param profile 本次请求使用的模型档案。传 null 时用全局当前生效档案；
     *        会话绑定了别的模型时由引擎传入，从而实现「每个会话各自记住自己的模型」。
     */
    fun stream(
        messages: List<ChatMessage>,
        tools: List<ToolSpec>,
        profile: ModelProfile? = null,
        /** 400 降级真的发生时回调，用于让上层立刻压缩（原因见 executeWithRetry 的同名参数） */
        onDegrade: (String) -> Unit = {},
        /**
         * 是否允许切备用档案。标题/记忆/翻译这类辅助调用传 false：
         * 它们有短超时预算，主段重试耗尽后备用段刚起就被腰斩，
         * 还会把会话素材静默发给备用厂商。
         */
        allowFailover: Boolean = true,
    ): Flow<StreamEvent> {
        // 出口统一加无限缓冲：三协议内部都是 callbackFlow + trySend，默认缓冲只有 64，
        // 突发增量或主线程卡顿时 trySend 会静默丢弃——Delta 丢了正文缺字，
        // Finished 丢了 tool_calls 被静默截断。buffer 必须排在 flowOn 之前：
        // 这样抽水协程跑在 IO 线程上，主线程再卡也能把增量搬进无限队列；
        // 排在 flowOn 之后抽水协程跟收集者在主线程，主线程卡住照样丢。
        // 队列总量以一轮回答长度为界（Finished 本就含全文），不会无界膨胀。
        // 档案在流开始时就固定下来：请求过程中用户去设置页切模型，不应该让半途的流换端点
        val prof = profile ?: prefs.activeProfile
        val fallback = (if (!allowFailover) null
            else dev.jishu.agent.core.Failover.resolve(prefs.profiles, prof))
            ?: return streamSingle(prof, messages, tools, onDegrade)
                .buffer(Channel.UNLIMITED).flowOn(Dispatchers.IO)
        // 有备用档案：主档案还没吐内容就因端点不可用失败时，切备用重发一次。
        // 判定口径见 core/Failover（建连失败/429/5xx 才切，吐过内容绝不切）。
        return flow {
            var emittedContent = false
            var failure: StreamEvent.Failure? = null
            try {
                // 内层也要无限缓冲：隔着 flow{} 后 buffer 融合断开，
                // 不加则 callbackFlow 退回默认 64，突发增量可能被 trySend 静默丢弃
                streamSingle(prof, messages, tools, onDegrade)
                    .buffer(Channel.UNLIMITED)
                    .collect { ev ->
                        when (ev) {
                            is StreamEvent.Delta, is StreamEvent.Reasoning,
                            is StreamEvent.Finished ->
                                emittedContent = true
                            // Usage 不算「已回复」：Anthropic 在 message_start 就发 Usage，
                            // 算进去会让流内 overloaded 错误永远切不了备用。
                            // 代价是主档案的 prompt token 与备用段双记——主端点确实
                            // 消费了输入，账面上不算错。
                            is StreamEvent.Usage, is StreamEvent.Retry -> Unit
                            is StreamEvent.Failure -> {
                                // 哨兵只在真的要转移时抛：不转移的 Failure 后面往往
                                // 还跟 Finished(truncated, toolCalls)，吞掉它会丢
                                // 部分工具调用与截断恢复信息。照常 emit 继续收，
                                // 语义与无备用路径完全一致。
                                if (dev.jishu.agent.core.Failover.eligible(
                                        ev.httpCode, ev.connectFailure, emittedContent,
                                    )
                                ) {
                                    failure = ev
                                    throw FailoverSignal
                                }
                            }
                        }
                        emit(ev)
                    }
            } catch (e: FailoverSignal) {
                // 预期内的控制流，下面统一处理 failure
            }
            val f = failure
            if (f != null) {
                dev.jishu.agent.core.EngineLog.log(
                    "http",
                    "failover: ${prof.name} -> ${fallback.name} " +
                        "(code=${f.httpCode} connect=${f.connectFailure})",
                )
                emit(
                    StreamEvent.Retry(
                        "主档案「${prof.name}」暂时不可用，已切换备用档案「${fallback.name}」重试",
                    ),
                )
                // 备用段不传 onDegrade：降级水位是按主档案记的，
                // 备用端点的窗口问题不能污染主档案的压缩判定。
                streamSingle(fallback, messages, tools) {}
                    .buffer(Channel.UNLIMITED)
                    .collect { ev ->
                        // 备用也失败时把两段原因都说清，免得用户拿备用档案的
                        // 报错去查主档案
                        if (ev is StreamEvent.Failure) {
                            emit(
                                ev.copy(
                                    message = "备用档案「${fallback.name}」也失败：${ev.message}" +
                                        "（主档案「${prof.name}」先失败：${f.message}）",
                                ),
                            )
                        } else {
                            emit(ev)
                        }
                    }
            }
        }.buffer(Channel.UNLIMITED).flowOn(Dispatchers.IO)
    }

    /** 故障转移跳出主档案 collect 的哨兵，不携带信息、不出本文件。 */
    private object FailoverSignal : Exception() {
        override fun fillInStackTrace(): Throwable = this
    }

    /** 温度黑名单键：档案指纹 + 温度值，改值自动重新试探。 */
    private fun temperatureKey(prof: ModelProfile): String =
        Thinking.profileKey(prof.baseUrl, prof.model) + "|" + prof.temperature

    /** 该档案当前温度值是否已被端点拒过（拒过就直接不发）。 */
    private fun temperatureUnsupported(prof: ModelProfile): Boolean =
        prof.temperature != null && temperatureKey(prof) in prefs.temperatureUnsupportedProfiles

    /** 单档案分流（不含故障转移）：三条协议 + 订阅通道。 */
    private fun streamSingle(
        prof: ModelProfile,
        messages: List<ChatMessage>,
        tools: List<ToolSpec>,
        onDegrade: (String) -> Unit,
    ): Flow<StreamEvent> {
        // 多协议分流：默认 OpenAI Chat Completions；Anthropic Messages 请求/响应格式不同，走独立路径。
        // 无限缓冲在 stream() 出口统一加，理由见 stream() 的 buffer 注释。
        return when {
            // 订阅档案恒走 Responses + 官方端点，apiType 不参与分流（防手改档案把 token 带偏）
            prof.isChatGpt -> streamResponses(prof, messages, tools, onDegrade)
            prof.apiType == "anthropic" -> streamAnthropic(prof, messages, tools, onDegrade)
            prof.apiType == "responses" -> streamResponses(prof, messages, tools, onDegrade)
            else -> streamOpenAi(prof, messages, tools, onDegrade)
        }
    }

    /** OpenAI Chat Completions（默认协议，兼容绝大多数端点）。 */
    private fun streamOpenAi(
        prof: ModelProfile,
        messages: List<ChatMessage>,
        tools: List<ToolSpec>,
        onDegrade: (String) -> Unit = {},
    ): Flow<StreamEvent> = callbackFlow {
        // 取消句柄必须在建连/读流之前就注册好：旧写法把 awaitClose 写在读流循环之后，
        // 用户点「停止」时生产者还阻塞在 execute()/readUtf8Line() 里，awaitClose 根本没注册，
        // 上游连接不断、服务端继续生成照常计费。invokeOnClose 在收集者取消时立刻掐 Call，
        // 阻塞的 execute/读行随即抛 IOException 退出。AtomicReference 是因为写在 IO 线程、
        // 读在点停止的线程，普通 var 没有可见性保证。
        val activeCall = java.util.concurrent.atomic.AtomicReference<okhttp3.Call?>()
        channel.invokeOnClose { activeCall.get()?.cancel() }
        // strict=true 时用「只保留纯文本」的历史重建请求体，仅在 400 自愈时使用。
        // 用 degradedHistory 而不是 sanitizeHistoryStrict：必须让模型知道工具结果被剥离了，
        // 否则它会以为工具没跑过而反复重做同一件事（见 degradedHistory 注释）。
        // withThinking=false 是 400 的两级自愈里最轻的那一级：只摘思考参数，历史原样。
        //
        // thinkLevel 是**本次请求实际生效的档位**，与 prefs.thinkingLevel 分开：
        // 400 自愈可能会把它降档（端点只认到 high、我们发了 max），
        // 降完之后这一轮就按新档位发，但不改用户设置里的档位。
        var thinkLevel = prefs.thinkingLevel
        // 「关」档能不能真的发 none：被拒过一次后这个档案的关档就不发 none 了，
        // 否则每次切到「关」都先撞一次 400。
        val allowNone = Thinking.profileKey(prof.baseUrl, prof.model) !in prefs.thinkOffUnsupportedProfiles
        // 要不要在请求体里开 stream_options.include_usage：默认开，被 400 拒过一次后
        // 本次请求立刻关闭重发（见 rebuildThinking 里的 stream_options 分支）。
        var wantStreamUsage = true
        // 温度被端点 400 点名拒过（推理模型常见）就记进黑名单（键带温度值，
        // 改值重新试探），之后直接不发，工具循环不用每轮先撞一遍 400。
        var tempStripped = temperatureUnsupported(prof)
        // 历史是否已降级（400 自愈第二级）。必须是状态变量而不是只靠 rebuildOn400
        // 的参数：降级之后再摘温度/摘思考时若重建 buildReq(historyDegraded)，完整历史会
        // 「复活」再撞一次历史 400，而降级配额已烧掉，整轮直接失败。
        var historyDegraded = false
        // 带 tool_calls 的助手消息要不要回传 reasoning_content：默认回传（DeepSeek
        // 思考模式硬要求），被 400 点名拒过一次的档案记住后不再回传。
        var echoReasoning =
            Thinking.profileKey(prof.baseUrl, prof.model) !in prefs.reasoningEchoUnsupportedProfiles
        fun buildReq(strict: Boolean, withThinking: Boolean = true): Request {
            val history = if (strict) dev.jishu.agent.core.degradedHistory(messages)
                          else dev.jishu.agent.core.sanitizeHistory(messages)
            val body = JSONObject().apply {
                put("model", prof.model)
                put("stream", true)
                // 流式默认不带 usage 计数；显式打开后，OpenAI / DeepSeek / 多数兼容网关会在
                // [DONE] 前补一个只含 usage 的收尾块 —— 界面「每句消耗的 token / tok/s」
                // 才有真值可用。个别严格校验请求体的中转会因此 400，下面有一次自动去掉重发。
                if (wantStreamUsage) {
                    put("stream_options", JSONObject().apply { put("include_usage", true) })
                }
                put("messages", JSONArray().apply { history.forEach { put(it.toApiJson(echoReasoning)) } })
                if (tools.isNotEmpty()) {
                    put("tools", JSONArray().apply { tools.forEach { put(it.toApiJson()) } })
                    put("tool_choice", "auto")
                }
                // 温度由档案决定，留空（null）不发、吃端点默认。
                // 以前这里硬编码 0.3 而另外两条协议不发，换协议输出风格就变。
                if (!tempStripped) prof.temperature?.let { put("temperature", it) }
                // 输出上限：档案填了才发，留空（0）就走端点默认。
                // 以前这条分支完全不发 max_tokens，长回答的长度全凭端点心情。
                if (prof.resolvedMaxOutput > 0) put("max_tokens", prof.resolvedMaxOutput)
                // 思考等级：按端点方言翻译，off 也要显式关（不发 ≠ 关，多数端点默认开着）
                Thinking.applyChat(
                    this, thinkLevel, prof.baseUrl,
                    paramsSupported = withThinking && thinkAllowed(prof),
                    allowNone = allowNone,
                    model = prof.model,
                )
            }
            return Request.Builder()
                .url(endpoint(prof.baseUrl))
                .addHeader("Authorization", "Bearer ${prof.apiKey}")
                .addHeader("Content-Type", "application/json")
                .addHeader("Accept", "text/event-stream")
                .post(body.toString().toRequestBody("application/json".toMediaType()))
                .build()
        }

        // 思考参数被端点拒过就记下来：历史降级那一步不该把它又加回去
        var thinkStripped = false
        val conn = executeWithRetry(
            req = buildReq(false),
            // 竞态兜底：取消若发生在 invokeOnClose 注册后、onCall 存句柄前，
            // handler 读到的是 null 且不会再触发——存完发现已取消就自己掐。
            onCall = { activeCall.set(it); if (!isActive) it.cancel() },
            onRetryHint = { trySend(StreamEvent.Retry(it)) },
            // 400 第一级：按错误内容分三种情况处置，**从轻到重**：
            //  a) 档位值非法 → 降一档重发（thinking_effort 合法值集合比想象中小）
            //  b) 不许关闭     → 关档降成最低档（端点强制开思考）
            //  c) 压根不认参数 → 彻底摘掉并永久拉黑该档案
            // 顺序不能颠倒：a/b 都是可恢复的，c 才是最后一档。
            rebuildThinking = { errBody ->
                val key = Thinking.profileKey(prof.baseUrl, prof.model)
                when {
                    // 端点不认 reasoning_content 回传：摘掉重发并记住档案。
                    // 必须排在最前——errorMentionsThinking 也匹配 "reasoning"，
                    // 顺序反了会误判成「不认思考参数」把整个档案的思考拉黑。
                    echoReasoning && errBody.contains("reasoning_content", ignoreCase = true) -> {
                        echoReasoning = false
                        prefs.markReasoningEchoUnsupported(key)
                        dev.jishu.agent.core.EngineLog.log(
                            "http", "400 reasoning_content rejected, retry without echo",
                        )
                        trySend(StreamEvent.Retry("端点不认思考回传，已摘掉重试"))
                        buildReq(historyDegraded, withThinking = !thinkStripped)
                    }
                    Thinking.errorMentionsBadLevel(errBody) -> {
                        val down = Thinking.stepDown(thinkLevel)
                        if (down != null) {
                            thinkLevel = down
                            dev.jishu.agent.core.EngineLog.log(
                                "http", "400 thinking-level: ${thinkLevel} <- $down",
                            )
                            trySend(StreamEvent.Retry("端点不认该思考档位，已降到「${Thinking.label(down)}」重试"))
                            buildReq(historyDegraded)
                        } else null
                    }
                    Thinking.errorRejectsOff(errBody) -> {
                        if (Thinking.normalize(thinkLevel) == Thinking.OFF) {
                            thinkLevel = Thinking.LOW
                            // 只记「关档不可用」，不记「端点不认思考参数」——
                            // 拉黑整个档案会让用户之后切回 low 也毫无反应。
                            prefs.markThinkOffUnsupported(key)
                            dev.jishu.agent.core.EngineLog.log("http", "400 thinking-off-rejected")
                            trySend(StreamEvent.Retry("该端点强制开启思考，「关」已按最低档处理"))
                            buildReq(historyDegraded)
                        } else null
                    }
                    Thinking.errorMentionsThinking(errBody) -> {
                        thinkStripped = true
                        // 记进黑名单：这个档案不认思考参数，以后直接不发，一次 400 换永久安静
                        prefs.markThinkUnsupported(key)
                        buildReq(historyDegraded, withThinking = false)
                    }
                    // 端点不认 stream_options / include_usage：关掉用量统计参数重发，
                    // 不拉黑档案也不降级历史——只是拿不到服务端真值，界面会回退到字数估算。
                    wantStreamUsage && (
                        errBody.contains("stream_options", ignoreCase = true) ||
                            errBody.contains("include_usage", ignoreCase = true)
                        ) -> {
                        wantStreamUsage = false
                        dev.jishu.agent.core.EngineLog.log(
                            "http",
                            "400 stream_options rejected, retry without usage",
                        )
                        trySend(StreamEvent.Retry("端点不认用量统计参数，已关闭后重试"))
                        buildReq(historyDegraded, withThinking = !thinkStripped)
                    }
                    else -> null
                }
            },
            rebuildWithoutThinking = {
                thinkStripped = true
                // 记进黑名单：这个档案不认思考参数，以后直接不发，一次 400 换永久安静
                prefs.markThinkUnsupported(Thinking.profileKey(prof.baseUrl, prof.model))
                buildReq(historyDegraded, withThinking = false)
            },
            rebuildOn400 = { historyDegraded = true; buildReq(true, withThinking = !thinkStripped) },
            onDegrade = onDegrade,
            rebuildWithoutTemperature = {
                if (prof.temperature == null || tempStripped) null
                else {
                    tempStripped = true
                    prefs.markTemperatureUnsupported(temperatureKey(prof))
                    buildReq(historyDegraded, withThinking = !thinkStripped)
                }
            },
        )
        val streamResp = conn.response
        if (streamResp == null) {
            trySend(
                StreamEvent.Failure(
                    conn.error.ifBlank { "网络请求失败" }, conn.code, conn.connectFailure,
                ),
            )
            close()
            return@callbackFlow
        }

        val content = StringBuilder()
        val reasoning = StringBuilder()
        val toolAcc = linkedMapOf<Int, Acc>()
        var finishReason = ""
        // 坏分片计数：SSE 里混进非 JSON 行、或代理在中途插入错误页时，旧代码静默跳过。
        // 结果是「回答莫名变短」却没有任何线索，这里记下来交给上层提示。
        var badChunks = 0
        var interrupted = false
        // 流看门狗：首个 SSE 事件 120s 内没到、或中途 180s 没有任何新事件
        // （服务端假活/静默挂起）就掐断，走 IOException → Failure → StreamBroken
        // → 对话区出带颜色「继续」小字。任意事件（含思考流/心跳注释行）都续命；
        // 180s 给长思考静默期留足余量，又比 readTimeout 300s 早判失败。
        val watchdog = StreamWatchdog(this) { activeCall.get() }
        watchdog.start()

        try {
            val source = streamResp.body!!.source()
            while (isActive && !source.exhausted()) {
                val line = source.readUtf8Line() ?: break
                watchdog.poke()
                if (line.isEmpty() || !line.startsWith("data:")) continue
                val payload = line.removePrefix("data:").trim()
                if (payload == "[DONE]") break
                // 解析失败不再无声：分片坏掉会让这一轮正文缺字，必须能在 engine.log 复盘
                val obj = safeOrNull("llm.sse.parse") { JSONObject(payload) }
                if (obj == null) { badChunks++; continue }

                obj.optJSONObject("usage")?.let { u ->
                    // 缓存命中数有两种写法：OpenAI 及多数兼容端点用 prompt_tokens_details.cached_tokens，
                    // DeepSeek 用顶层 prompt_cache_hit_tokens。两个都读，取较大者。
                    val fromDetails = u.optJSONObject("prompt_tokens_details")?.optInt("cached_tokens", 0) ?: 0
                    val fromDeepSeek = u.optInt("prompt_cache_hit_tokens", 0)
                    val cached = maxOf(fromDetails, fromDeepSeek)
                    trySend(
                        StreamEvent.Usage(
                            promptTokens = u.optInt("prompt_tokens", 0),
                            completionTokens = u.optInt("completion_tokens", 0),
                            cachedTokens = cached,
                        )
                    )
                }

                val choices = obj.optJSONArray("choices") ?: continue
                if (choices.length() == 0) continue
                val ch = choices.getJSONObject(0)
                ch.safeStr("finish_reason").takeIf { it.isNotBlank() && it != "" }
                    ?.let { finishReason = it }

                val delta = ch.optJSONObject("delta") ?: continue

                // 推理内容：DeepSeek/GLM 用 reasoning_content，部分用 reasoning
                val rk = when {
                    delta.has("reasoning_content") -> "reasoning_content"
                    delta.has("reasoning") -> "reasoning"
                    else -> null
                }
                if (rk != null) {
                    val t = delta.safeStr(rk)
                    if (t.isNotEmpty()) { reasoning.append(t); trySend(StreamEvent.Reasoning(t)) }
                }

                val c = delta.safeStr("content")
                if (c.isNotEmpty()) { content.append(c); trySend(StreamEvent.Delta(c)) }

                delta.optJSONArray("tool_calls")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val tc = arr.getJSONObject(i)
                        val idx = tc.optInt("index", i)
                        val acc = toolAcc.getOrPut(idx) { Acc() }
                        tc.safeStr("id").takeIf { it.isNotBlank() }?.let { acc.id = it }
                        tc.optJSONObject("function")?.let { f ->
                            f.safeStr("name").takeIf { it.isNotBlank() }?.let { acc.name = it }
                            f.safeStr("arguments").takeIf { it.isNotEmpty() }?.let { acc.args.append(it) }
                        }
                    }
                }
            }
        } catch (e: Exception) {
            // 流中断：把已累积的内容交还上层，避免整段丢失（学 TaiXu 的中断恢复思路）
            interrupted = true
            val extra = if (badChunks > 0) "，另有 $badChunks 个分片无法解析" else ""
            trySend(
                StreamEvent.Failure(
                    "流式读取中断：${e.message}（已保留 ${content.length} 字$extra）",
                    // 一个字没吐就断（含首字节看门狗掐假活端点）按建连失败算，
                    // 故障转移能切备用；吐过内容后 emittedContent 会挡住转移
                    connectFailure = content.isEmpty() && reasoning.isEmpty() && toolAcc.isEmpty(),
                ),
            )
        } finally {
            watchdog.cancel()
            streamResp.close()
        }

        val calls = toolAcc.entries.sortedBy { it.key }
            .filter { it.value.name.isNotBlank() }
            .map { (idx, a) ->
                val rawArgs = a.args.toString().ifBlank { "{}" }
                // 参数被流中断截断时（例如 `{"path":"/a`），旧行为是把残缺串直接发给工具，
                // 工具报「参数不是合法 JSON」——模型只能猜哪里坏了。这里补一条可自愈的说明。
                val argsJson = if (runCatching { JSONObject(rawArgs) }.isSuccess) rawArgs else {
                    badChunks++
                    "{}"
                }
                ToolCall(
                    id = a.id.ifBlank { "call_${idx}_${System.currentTimeMillis()}" },
                    name = a.name,
                    arguments = argsJson,
                )
            }

        val reason = finishReason.ifBlank { if (calls.isNotEmpty()) "tool_calls" else "stop" }
        trySend(
            StreamEvent.Finished(
                ChatMessage(
                    role = dev.jishu.agent.core.Role.ASSISTANT,
                    content = content.toString(),
                    reasoning = reasoning.toString(),
                    toolCalls = calls,
                ),
                reason,
                badChunks = badChunks,
                truncated = interrupted || reason == "length",
            )
        )
        close()
    }

    private fun streamAnthropic(
        prof: ModelProfile,
        messages: List<ChatMessage>,
        tools: List<ToolSpec>,
        onDegrade: (String) -> Unit = {},
    ): Flow<StreamEvent> = callbackFlow {
        // 取消句柄提前注册，原因见 streamOpenAi 同处注释（awaitClose 在循环后等于没注册）。
        val activeCall = java.util.concurrent.atomic.AtomicReference<okhttp3.Call?>()
        channel.invokeOnClose { activeCall.get()?.cancel() }
        // 温度黑名单与历史降级状态，见 streamOpenAi 同名字段
        var tempStripped = temperatureUnsupported(prof)
        var historyDegraded = false
        // 把「构建 messages 数组 + 请求体」封成函数：400 自愈时能用纯文本历史重建一份再发。
        // 降级走 degradedHistory，让模型知道工具结果被剥离（原因见该函数注释）。
        fun buildReq(strict: Boolean): Request {
        val clean = if (strict) dev.jishu.agent.core.degradedHistory(messages)
                    else dev.jishu.agent.core.sanitizeHistory(messages)
        val systemBuf = StringBuilder()
        val outMsgs = JSONArray()
        val toolResultBuf = ArrayList<JSONObject>()

        fun flushToolResults() {
            if (toolResultBuf.isNotEmpty()) {
                val content = JSONArray()
                toolResultBuf.forEach { content.put(it) }
                outMsgs.put(JSONObject().put("role", "user").put("content", content))
                toolResultBuf.clear()
            }
        }

        for (m in clean) {
            when (m.role) {
                dev.jishu.agent.core.Role.SYSTEM -> {
                    if (m.content.isNotBlank()) {
                        if (systemBuf.isNotEmpty()) systemBuf.append("\n\n")
                        systemBuf.append(m.content)
                    }
                }
                dev.jishu.agent.core.Role.USER -> {
                    flushToolResults()
                    outMsgs.put(JSONObject().put("role", "user").put("content", m.content))
                }
                dev.jishu.agent.core.Role.ASSISTANT -> {
                    flushToolResults()
                    val blocks = JSONArray()
                    if (m.content.isNotBlank()) blocks.put(JSONObject().put("type", "text").put("text", m.content))
                    m.toolCalls.forEach { tc ->
                        val input = runCatching { JSONObject(tc.arguments.ifBlank { "{}" }) }.getOrDefault(JSONObject())
                        blocks.put(JSONObject().put("type", "tool_use").put("id", tc.id).put("name", tc.name).put("input", input))
                    }
                    if (blocks.length() == 0) blocks.put(JSONObject().put("type", "text").put("text", m.content))
                    outMsgs.put(JSONObject().put("role", "assistant").put("content", blocks))
                }
                dev.jishu.agent.core.Role.TOOL -> {
                    val tr = JSONObject().put("type", "tool_result").put("tool_use_id", m.toolCallId ?: "")
                    tr.put("content", m.content.ifBlank { "(无输出)" })
                    toolResultBuf.add(tr)
                }
            }
        }
        flushToolResults()

        val body = JSONObject().apply {
            put("model", prof.model)
            // Anthropic 温度只认 0..1，档案里填的 0..2 在这里夹住，不让请求直接 400
            if (!tempStripped) prof.temperature?.let { put("temperature", it.coerceIn(0.0, 1.0)) }
            put("max_tokens", if (prof.resolvedMaxOutput > 0) prof.resolvedMaxOutput else 8192)
            put("stream", true)
            if (systemBuf.isNotEmpty()) put("system", systemBuf.toString())
            put("messages", outMsgs)
            if (tools.isNotEmpty()) {
                put("tools", JSONArray().apply {
                    tools.forEach { t ->
                        put(JSONObject().apply {
                            put("name", t.name)
                            put("description", t.description)
                            put("input_schema", t.schema)
                        })
                    }
                })
            }
        }

        return Request.Builder()
            .url(anthropicEndpoint(prof.baseUrl))
            .addHeader("x-api-key", prof.apiKey)
            .addHeader("anthropic-version", "2023-06-01")
            .addHeader("Content-Type", "application/json")
            .addHeader("Accept", "text/event-stream")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        }

        val conn = executeWithRetry(
            req = buildReq(false),
            // 竞态兜底：取消若发生在 invokeOnClose 注册后、onCall 存句柄前，
            // handler 读到的是 null 且不会再触发——存完发现已取消就自己掐。
            onCall = { activeCall.set(it); if (!isActive) it.cancel() },
            onRetryHint = { trySend(StreamEvent.Retry(it)) },
            rebuildOn400 = { historyDegraded = true; buildReq(true) },
            onDegrade = onDegrade,
            rebuildWithoutTemperature = {
                if (prof.temperature == null || tempStripped) null
                else {
                    tempStripped = true
                    prefs.markTemperatureUnsupported(temperatureKey(prof))
                    buildReq(historyDegraded)
                }
            },
        )
        val streamResp = conn.response
        if (streamResp == null) {
            trySend(
                StreamEvent.Failure(
                    conn.error.ifBlank { "网络请求失败" }, conn.code, conn.connectFailure,
                ),
            )
            close()
            return@callbackFlow
        }

        val content = StringBuilder()
        val reasoning = StringBuilder()
        val toolAcc = linkedMapOf<Int, Acc>()
        var finishReason = ""
        var badChunks = 0
        var interrupted = false
        // 流看门狗：首个 SSE 事件 120s 内没到、或中途 180s 没有任何新事件
        // （服务端假活/静默挂起）就掐断，走 IOException → Failure → StreamBroken
        // → 对话区出带颜色「继续」小字。任意事件（含思考流/心跳注释行）都续命；
        // 180s 给长思考静默期留足余量，又比 readTimeout 300s 早判失败。
        val watchdog = StreamWatchdog(this) { activeCall.get() }
        watchdog.start()
        var promptTokens = 0
        var completionTokens = 0
        var curEvent = ""
        try {
            val source = streamResp.body!!.source()
            while (isActive && !source.exhausted()) {
                val line = source.readUtf8Line() ?: break
                watchdog.poke()
                if (line.isEmpty()) continue
                if (line.startsWith("event:")) { curEvent = line.removePrefix("event:").trim(); continue }
                if (!line.startsWith("data:")) continue
                val payload = line.removePrefix("data:").trim()
                if (payload == "[DONE]") break
                // 解析失败不再无声：分片坏掉会让这一轮正文缺字，必须能在 engine.log 复盘
                val obj = safeOrNull("llm.sse.parse") { JSONObject(payload) }
                if (obj == null) { badChunks++; continue }

                when (curEvent) {
                    "message_start" -> {
                        obj.optJSONObject("message")?.optJSONObject("usage")?.let { u ->
                            promptTokens = u.optInt("input_tokens", 0)
                            completionTokens = u.optInt("output_tokens", 0)
                            trySend(StreamEvent.Usage(promptTokens, completionTokens))
                        }
                    }
                    "content_block_start" -> {
                        val cb = obj.optJSONObject("content_block")
                        if (cb != null && cb.optString("type") == "tool_use") {
                            val idx = obj.optInt("index", 0)
                            val acc = toolAcc.getOrPut(idx) { Acc() }
                            cb.safeStr("id").takeIf { it.isNotBlank() }?.let { acc.id = it }
                            cb.safeStr("name").takeIf { it.isNotBlank() }?.let { acc.name = it }
                        }
                    }
                    "content_block_delta" -> {
                        val idx = obj.optInt("index", 0)
                        val d = obj.optJSONObject("delta")
                        if (d != null) when (d.optString("type")) {
                            "text_delta" -> { val t = d.safeStr("text"); if (t.isNotEmpty()) { content.append(t); trySend(StreamEvent.Delta(t)) } }
                            "thinking_delta" -> { val t = d.safeStr("thinking"); if (t.isNotEmpty()) { reasoning.append(t); trySend(StreamEvent.Reasoning(t)) } }
                            "input_json_delta" -> { val pj = d.safeStr("partial_json"); if (pj.isNotEmpty()) toolAcc.getOrPut(idx) { Acc() }.args.append(pj) }
                        }
                    }
                    "message_delta" -> {
                        obj.optJSONObject("delta")?.safeStr("stop_reason")?.takeIf { it.isNotBlank() }?.let { finishReason = it }
                        obj.optJSONObject("usage")?.let { u ->
                            val it2 = u.optInt("input_tokens", 0)
                            val ot = u.optInt("output_tokens", 0)
                            if (it2 > 0) promptTokens = it2
                            if (ot > 0) completionTokens = ot
                            trySend(StreamEvent.Usage(promptTokens, completionTokens))
                        }
                    }
                    "error" -> {
                        val err = obj.optJSONObject("error")
                        // 流内错误按 type 映射等价状态码供故障转移判定：
                        // overloaded/rate_limit/api_error 是端点不可用，值得切备用
                        val code = when (err?.safeStr("type")) {
                            "overloaded_error" -> 529
                            "rate_limit_error" -> 429
                            "api_error" -> 500
                            else -> 0
                        }
                        trySend(
                            StreamEvent.Failure(
                                "Anthropic 错误：${err?.safeStr("message") ?: payload}",
                                httpCode = code,
                            ),
                        )
                    }
                }
            }
        } catch (e: Exception) {
            interrupted = true
            trySend(
                StreamEvent.Failure(
                    "流式读取中断：${e.message}（已保留 ${content.length} 字）",
                    connectFailure = content.isEmpty() && reasoning.isEmpty() && toolAcc.isEmpty(),
                ),
            )
        } finally {
            watchdog.cancel()
            streamResp.close()
        }

        val calls = toolAcc.entries.sortedBy { it.key }
            .filter { it.value.name.isNotBlank() }
            .map { (idx, a) ->
                val rawArgs = a.args.toString().ifBlank { "{}" }
                val argsJson = if (runCatching { JSONObject(rawArgs) }.isSuccess) rawArgs else { badChunks++; "{}" }
                ToolCall(id = a.id.ifBlank { "toolu_${idx}_${System.currentTimeMillis()}" }, name = a.name, arguments = argsJson)
            }

        val reason = when (finishReason) {
            "end_turn", "stop_sequence" -> "stop"
            "max_tokens" -> "length"
            "tool_use" -> "tool_calls"
            else -> finishReason.ifBlank { if (calls.isNotEmpty()) "tool_calls" else "stop" }
        }
        trySend(StreamEvent.Finished(
            ChatMessage(
                role = dev.jishu.agent.core.Role.ASSISTANT,
                content = content.toString(),
                reasoning = reasoning.toString(),
                toolCalls = calls,
            ),
            reason,
            badChunks = badChunks,
            truncated = interrupted || reason == "length",
        ))
        close()
    }

    /**
     * OpenAI Responses API（POST {base}/v1/responses）。
     * 与 Chat Completions 差异：system 走 instructions；input 是 item 数组；工具调用是
     * function_call item、工具结果是 function_call_output item；SSE 事件为 response.* 系列。
     */
    private fun streamResponses(
        prof: ModelProfile,
        messages: List<ChatMessage>,
        tools: List<ToolSpec>,
        onDegrade: (String) -> Unit = {},
    ): Flow<StreamEvent> = callbackFlow {
        // 取消句柄提前注册，原因见 streamOpenAi 同处注释（awaitClose 在循环后等于没注册）。
        val activeCall = java.util.concurrent.atomic.AtomicReference<okhttp3.Call?>()
        channel.invokeOnClose { activeCall.get()?.cancel() }
        // 400 自愈时可重建：strict=true 时丢弃工具调用与结果，只保留纯文本历史。
        // 降级走 degradedHistory，让模型知道工具结果被剥离（原因见该函数注释）。
        // withThinking=false 是两级自愈里最轻的一级：只摘思考参数，历史原样。
        //
        // thinkLevel 是**本次请求实际生效的档位**，与 prefs.thinkingLevel 分开：
        // 400 自愈可能会把它降档，降完之后这一轮按新档位发，但不改用户设置。
        var thinkLevel = prefs.thinkingLevel
        // 「关」档能不能真的发 none：被拒过一次后这个档案的关档就不发 none 了。
        val allowNone = Thinking.profileKey(prof.baseUrl, prof.model) !in prefs.thinkOffUnsupportedProfiles
        // ChatGPT 订阅通道：Bearer 用 OAuth access token，端点恒为官方 api.openai.com，
        // 请求体按官方 Preview limitations 收敛（store:false、抑制不支持字段、工具进 namespace）。
        val subscription = prof.isChatGpt
        // 温度黑名单与历史降级状态，见 streamOpenAi 同名字段
        var tempStripped = temperatureUnsupported(prof)
        var historyDegraded = false
        var bearer = prof.apiKey
        if (subscription) {
            bearer = try {
                dev.jishu.agent.core.ChatGptAuth.accessToken(prefs, prof.chatGptAccountId)
            } catch (e: dev.jishu.agent.core.ChatGptAuth.AuthException) {
                // 刷新通道的网络故障（非凭据失效）按建连失败算，可切备用
                trySend(
                    StreamEvent.Failure(
                        e.message ?: "ChatGPT 登录不可用",
                        connectFailure = e.networkFailure,
                    ),
                )
                close()
                return@callbackFlow
            }
        }
        fun buildReq(strict: Boolean, withThinking: Boolean = true): Request {
        val clean = if (strict) dev.jishu.agent.core.degradedHistory(messages)
                    else dev.jishu.agent.core.sanitizeHistory(messages)
        val instructions = StringBuilder()
        val input = JSONArray()

        for (m in clean) {
            when (m.role) {
                dev.jishu.agent.core.Role.SYSTEM -> {
                    if (m.content.isNotBlank()) {
                        if (instructions.isNotEmpty()) instructions.append("\n\n")
                        instructions.append(m.content)
                    }
                }
                dev.jishu.agent.core.Role.USER ->
                    input.put(JSONObject().put("role", "user").put("content", m.content))
                dev.jishu.agent.core.Role.ASSISTANT -> {
                    if (m.toolCalls.isEmpty()) {
                        input.put(JSONObject().put("role", "assistant").put("content", m.content))
                    } else {
                        if (m.content.isNotBlank()) input.put(JSONObject().put("role", "assistant").put("content", m.content))
                        m.toolCalls.forEach { tc ->
                            val item = JSONObject()
                                .put("type", "function_call")
                                .put("call_id", tc.id)
                                .put("name", tc.name)
                                .put("arguments", tc.arguments.ifBlank { "{}" })
                            // 订阅通道的工具都在 namespace 里，回放历史调用要带上 namespace，
                            // 否则服务端对不上工具定义
                            if (subscription) item.put("namespace", CHATGPT_TOOL_NAMESPACE)
                            input.put(item)
                        }
                    }
                }
                dev.jishu.agent.core.Role.TOOL ->
                    input.put(JSONObject()
                        .put("type", "function_call_output")
                        .put("call_id", m.toolCallId ?: "")
                        .put("output", m.content.ifBlank { "(无输出)" }))
            }
        }

        val body = JSONObject().apply {
            put("model", prof.model)
            put("stream", true)
            if (subscription) {
                // 官方要求订阅通道每请求 store:false + stream:true；
                // max_output_tokens 在不支持字段清单里，档案里填了也必须抑制
                put("store", false)
            } else if (prof.resolvedMaxOutput > 0) {
                // Responses API 的输出上限字段名不同：max_output_tokens（不是 max_tokens）
                put("max_output_tokens", prof.resolvedMaxOutput)
            }
            // 温度：档案填了才发；订阅通道不支持该字段，填了也抑制（同 max_output_tokens）
            if (!subscription && !tempStripped) {
                prof.temperature?.let { put("temperature", it) }
            }
            if (instructions.isNotEmpty()) put("instructions", instructions.toString())
            put("input", input)
            if (tools.isNotEmpty()) {
                val fnTools = JSONArray().apply {
                    tools.forEach { t ->
                        put(JSONObject().apply {
                            put("type", "function")
                            put("name", t.name)
                            put("description", t.description)
                            put("parameters", t.schema)
                        })
                    }
                }
                if (subscription) {
                    // 官方要求 function/custom 工具分组进 namespace（或 additional_tools input），
                    // 顶层裸 function 工具在订阅通道会被拒。全部本地工具进一个 namespace。
                    put("tools", JSONArray().put(JSONObject().apply {
                        put("type", "namespace")
                        put("name", CHATGPT_TOOL_NAMESPACE)
                        put("description", "机枢的本地工具：文件、Shell、网络与设备操作")
                        put("tools", fnTools)
                    }))
                } else {
                    put("tools", fnTools)
                }
            }
            // 思考等级：Responses 用 reasoning.effort，none 即显式关闭
            Thinking.applyResponses(
                this, thinkLevel, prof.baseUrl,
                paramsSupported = withThinking && thinkAllowed(prof),
                allowNone = allowNone,
                model = prof.model,
            )
        }

        return Request.Builder()
            // 订阅通道端点写死官方地址：access token 绝不能被档案里的 baseUrl 带到别的主机
            .url(
                if (subscription) dev.jishu.agent.core.ChatGptAuth.RESOURCE + "/responses"
                else responsesEndpoint(prof.baseUrl)
            )
            .addHeader("Authorization", "Bearer $bearer")
            .addHeader("Content-Type", "application/json")
            .addHeader("Accept", "text/event-stream")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        }

        // 思考参数被端点拒过就记下来：历史降级那一步不该把它又加回去
        var thinkStripped = false
        val conn = executeWithRetry(
            req = buildReq(false),
            // 竞态兜底：取消若发生在 invokeOnClose 注册后、onCall 存句柄前，
            // handler 读到的是 null 且不会再触发——存完发现已取消就自己掐。
            onCall = { activeCall.set(it); if (!isActive) it.cancel() },
            onRetryHint = { trySend(StreamEvent.Retry(it)) },
            // 第零级：档位值非法就降档重发，不许关闭就把「关」按最低档发——
            // 这两种都保得住思考能力，不该动「摘掉思考参数」那条不可逆的路。
            rebuildThinking = { errBody ->
                val key = Thinking.profileKey(prof.baseUrl, prof.model)
                when {
                    Thinking.errorMentionsBadLevel(errBody) -> {
                        val down = Thinking.stepDown(thinkLevel)
                        if (down != null) {
                            thinkLevel = down
                            dev.jishu.agent.core.EngineLog.log("http", "400 thinking-level: -> $down")
                            trySend(StreamEvent.Retry("端点不认该思考档位，已降到「${Thinking.label(down)}」重试"))
                            buildReq(historyDegraded)
                        } else null
                    }
                    Thinking.errorRejectsOff(errBody) -> {
                        if (Thinking.normalize(thinkLevel) == Thinking.OFF) {
                            thinkLevel = Thinking.LOW
                            prefs.markThinkOffUnsupported(key)
                            trySend(StreamEvent.Retry("该端点强制开启思考，「关」已按最低档处理"))
                            buildReq(historyDegraded)
                        } else null
                    }
                    Thinking.errorMentionsThinking(errBody) -> {
                        thinkStripped = true
                        prefs.markThinkUnsupported(key)
                        buildReq(historyDegraded, withThinking = false)
                    }
                    else -> null
                }
            },
            // 第一级：只摘思考参数（历史原样），避免一个参数方言不对就掉整段工具历史
            rebuildWithoutThinking = {
                thinkStripped = true
                prefs.markThinkUnsupported(Thinking.profileKey(prof.baseUrl, prof.model))
                buildReq(historyDegraded, withThinking = false)
            },
            rebuildOn400 = { historyDegraded = true; buildReq(true, withThinking = !thinkStripped) },
            onDegrade = onDegrade,
            rebuildWithoutTemperature = {
                if (subscription || prof.temperature == null || tempStripped) null
                else {
                    tempStripped = true
                    prefs.markTemperatureUnsupported(temperatureKey(prof))
                    buildReq(historyDegraded, withThinking = !thinkStripped)
                }
            },
            subscription = subscription,
            // 401 只刷新一次再重试：token 可能刚被撤销/提前失效，刷新成功说明会话还活着；
            // 刷新也失败就把原因（需重新登录）直接报给用户，不循环
            rebuildOn401 = if (!subscription) null else {
                {
                    bearer = dev.jishu.agent.core.ChatGptAuth.accessToken(
                        prefs, prof.chatGptAccountId, forceRefresh = true,
                    )
                    buildReq(historyDegraded, withThinking = !thinkStripped)
                }
            },
        )
        val streamResp = conn.response
        if (streamResp == null) {
            trySend(
                StreamEvent.Failure(
                    conn.error.ifBlank { "网络请求失败" }, conn.code, conn.connectFailure,
                ),
            )
            close()
            return@callbackFlow
        }

        val content = StringBuilder()
        val reasoning = StringBuilder()
        val toolAcc = linkedMapOf<String, Acc>()
        var finishReason = ""
        var badChunks = 0
        var interrupted = false
        // 流看门狗：首个 SSE 事件 120s 内没到、或中途 180s 没有任何新事件
        // （服务端假活/静默挂起）就掐断，走 IOException → Failure → StreamBroken
        // → 对话区出带颜色「继续」小字。任意事件（含思考流/心跳注释行）都续命；
        // 180s 给长思考静默期留足余量，又比 readTimeout 300s 早判失败。
        val watchdog = StreamWatchdog(this) { activeCall.get() }
        watchdog.start()
        var promptTokens = 0
        var completionTokens = 0
        try {
            val source = streamResp.body!!.source()
            while (isActive && !source.exhausted()) {
                val line = source.readUtf8Line() ?: break
                watchdog.poke()
                if (line.isEmpty()) continue
                if (!line.startsWith("data:")) continue
                val payload = line.removePrefix("data:").trim()
                if (payload == "[DONE]") break
                // 解析失败不再无声：分片坏掉会让这一轮正文缺字，必须能在 engine.log 复盘
                val obj = safeOrNull("llm.sse.parse") { JSONObject(payload) }
                if (obj == null) { badChunks++; continue }
                val type = obj.safeStr("type")

                when (type) {
                    "response.output_text.delta" -> {
                        val t = obj.safeStr("delta")
                        if (t.isNotEmpty()) { content.append(t); trySend(StreamEvent.Delta(t)) }
                    }
                    "response.reasoning_summary_text.delta" -> {
                        val t = obj.safeStr("delta")
                        if (t.isNotEmpty()) { reasoning.append(t); trySend(StreamEvent.Reasoning(t)) }
                    }
                    "response.output_item.added" -> {
                        val item = obj.optJSONObject("item")
                        if (item != null && item.optString("type") == "function_call") {
                            val key = item.safeStr("id").ifBlank { obj.safeStr("output_index") }
                            val acc = toolAcc.getOrPut(key) { Acc() }
                            item.safeStr("call_id").takeIf { it.isNotBlank() }?.let { acc.id = it }
                            // namespace 工具的回包 name 应为裸名 + namespace 字段；
                            // 万一服务端给的是 namespace__name 拼法，剥掉前缀对齐本地工具名
                            item.safeStr("name").takeIf { it.isNotBlank() }?.let {
                                acc.name = it.removePrefix(CHATGPT_TOOL_NAMESPACE + "__")
                            }
                        }
                    }
                    "response.function_call_arguments.delta" -> {
                        val key = obj.safeStr("item_id").ifBlank { obj.safeStr("output_index") }
                        val pj = obj.safeStr("delta")
                        if (pj.isNotEmpty()) toolAcc.getOrPut(key) { Acc() }.args.append(pj)
                    }
                    "response.completed" -> {
                        obj.optJSONObject("response")?.let { r ->
                            r.optJSONObject("usage")?.let { u ->
                                promptTokens = u.optInt("input_tokens", 0)
                                completionTokens = u.optInt("output_tokens", 0)
                                trySend(StreamEvent.Usage(promptTokens, completionTokens))
                            }
                            r.safeStr("status").takeIf { it.isNotBlank() }?.let { finishReason = it }
                        }
                    }
                    "response.failed", "error" -> {
                        val errObj = obj.optJSONObject("response")?.optJSONObject("error")
                            ?: obj.optJSONObject("error")
                        val msg = errObj?.safeStr("message") ?: obj.safeStr("message")
                        // 订阅用量错误可能在流已开始后以 response.failed 到达（官方文档），按 code 映射
                        val mapped = if (subscription) {
                            subscriptionErrorMessage(errObj?.safeStr("code") ?: "", msg)
                        } else null
                        val code = when (errObj?.safeStr("code")) {
                            "server_error" -> 500
                            "rate_limit_exceeded" -> 429
                            else -> 0
                        }
                        trySend(
                            StreamEvent.Failure(
                                mapped ?: "Responses 错误：${msg.ifBlank { payload }}",
                                httpCode = code,
                            ),
                        )
                    }
                }
            }
        } catch (e: Exception) {
            interrupted = true
            trySend(
                StreamEvent.Failure(
                    "流式读取中断：${e.message}（已保留 ${content.length} 字）",
                    connectFailure = content.isEmpty() && reasoning.isEmpty() && toolAcc.isEmpty(),
                ),
            )
        } finally {
            watchdog.cancel()
            streamResp.close()
        }

        val calls = toolAcc.entries
            .filter { it.value.name.isNotBlank() }
            .map { (key, a) ->
                val rawArgs = a.args.toString().ifBlank { "{}" }
                val argsJson = if (runCatching { JSONObject(rawArgs) }.isSuccess) rawArgs else { badChunks++; "{}" }
                ToolCall(id = a.id.ifBlank { "fc_${key}_${System.currentTimeMillis()}" }, name = a.name, arguments = argsJson)
            }

        val reason = when (finishReason) {
            "completed" -> if (calls.isNotEmpty()) "tool_calls" else "stop"
            "incomplete" -> "length"
            else -> finishReason.ifBlank { if (calls.isNotEmpty()) "tool_calls" else "stop" }
        }
        trySend(StreamEvent.Finished(
            ChatMessage(
                role = dev.jishu.agent.core.Role.ASSISTANT,
                content = content.toString(),
                reasoning = reasoning.toString(),
                toolCalls = calls,
            ),
            reason,
            badChunks = badChunks,
            truncated = interrupted || reason == "length",
        ))
        close()
    }

    /**
     * 建连结果：成功时给 response，失败时给用户能看懂的原因。
     * [code]/[connectFailure] 是给故障转移判定的结构化分类，见 StreamEvent.Failure。
     */
    private class Conn(
        val response: okhttp3.Response?,
        val error: String,
        val code: Int = 0,
        val connectFailure: Boolean = false,
    )

    /**
     * 建连阶段的重试：429（限流）和 5xx（服务端抖动）值得再试几次，
     * 直接抛给用户只会得到一条看不懂的报错。
     *
     * 三处流式协议（chat/completions、anthropic/messages、responses）原本各抄了一份循环，
     * 结果只有第一份处理 Retry-After、其余两份漏了，改一处还得记着改另外两处。
     * 统一到这里，公共行为只写一遍。
     *
     * @param onCall 每次真正发起请求前回调，调用方拿它存 cancel 句柄，用户点「停止」时能立刻掐断。
     * @param onRetryHint 每次重试前回调一句进度文案。
     * @param rebuildOn400 400 自愈：历史里有孤立的 tool_call / tool_result 时服务端直接拒收，
     *   这里给调用方一次机会用「降级历史」重建请求再发一次。只做一次，避免死循环。
     */
    private suspend fun executeWithRetry(
        req: Request,
        onCall: (okhttp3.Call) -> Unit = {},
        onRetryHint: (String) -> Unit = {},
        rebuildOn400: (() -> Request)? = null,
        /**
         * 降级**真的发生了**时回调。
         *
         * 与 [onRetryHint] 分开的原因：hint 是给人看的一句话（进聊天流），
         * 而这里要驱动引擎行为——降级意味着这次请求的历史**已经超过端点真实窗口**，
         * 上层据此强制压缩一次，不能继续等「上下文阈值」慢慢触发。
         */
        onDegrade: (String) -> Unit = {},
        /**
         * 400 的**第一级**自愈：只摘掉思考参数，历史原样重发。
         *
         * 为什么必须排在历史降级前面：思考参数写错是很常见的失败原因
         * （方言不认 reasoning_effort / thinking / enable_thinking），
         * 而历史降级会剥掉全部工具调用与结果。为了一个参数的方言不对，
         * 让模型以为自己没跑过工具、进而反复重做同一件事，代价完全不成比例。
         * 传 null 表示这条协议压根不发思考参数，没有这一级。
         */
        rebuildWithoutThinking: (() -> Request)? = null,
        /**
         * 400 的**第零级**自愈：按错误体内容判断能不能「换个方式继续思考」。
         *
         * 传错误体进去、返回新的请求（或 null 表示这条路走不通，交给下一级）。
         * 分三种情况：
         *  - 档位值非法（端点只认到 high、我们发了 max）→ 降一档重发；
         *  - 不许关闭（端点强制开思考）→ 关档按最低档发；
         *  - 压根不认参数 → 摘掉思考字段重发（并由调用方拉黑该档案）。
         *
         * 之所以要把它排在「摘掉思考字段」之前：摘字段是**不可逆的降级**，
         * 一次 400 就让这个档案再也发不出思考参数；而前两种情况本来能继续思考，
         * 只是深一点浅一点的差别。把可恢复的情况当成不可恢复来处理，
         * 就是「切回低档也没反应」的根源。
         */
        rebuildThinking: ((String) -> Request?)? = null,
        /**
         * 400 点名 temperature 时摘掉温度重发（只试一次）。
         * 推理类模型常直接拒 temperature 字段；不摘的话用户在档案里填了温度
         * 就每次请求都 400。独立成一级而不是塞进 rebuildThinking，
         * 是因为两者的一次性配额不能互相挤占。
         */
        rebuildWithoutTemperature: (() -> Request?)? = null,
        /** ChatGPT 订阅通道：错误文案走订阅映射，且用量/资格类错误不盲重试。 */
        subscription: Boolean = false,
        /** 401 时刷新凭据重建请求（只试一次）。抛 AuthException 时其 message 直接作为失败原因。 */
        rebuildOn401: (suspend () -> Request?)? = null,
    ): Conn {
        var attempt = 0
        var curReq = req
        var healed = false
        var thinkStripped = false
        var thinkRetried = false
        var tempRetried = false
        var authRetried = false
        while (true) {
            val call = http.newCall(curReq)
            onCall(call)
            try {
                val r = call.execute()
                if (r.isSuccessful) return Conn(r, "")
                val code = r.code
                // 错误体也要有上限：有的网关会把整页 HTML 当 4xx/5xx 报回来
                val errBody = runCatching { dev.jishu.agent.core.BodyLimit.readResponse(r).text }.getOrDefault("")
                val retryAfter = r.header("Retry-After")?.trim()?.toLongOrNull()
                r.close()
                val error = if (subscription) subscriptionHttpError(code, errBody)
                            else friendlyHttpError(code, errBody)
                // 401 刷新一次：订阅 token 可能提前失效。刷新失败（需重新登录）直接报原因。
                if (code == 401 && !authRetried && rebuildOn401 != null) {
                    authRetried = true
                    val alt = try {
                        rebuildOn401()
                    } catch (e: dev.jishu.agent.core.ChatGptAuth.AuthException) {
                        return Conn(
                            null, e.message ?: error,
                            code = if (e.networkFailure) 0 else code,
                            connectFailure = e.networkFailure,
                        )
                    }
                    if (alt != null) {
                        onRetryHint("ChatGPT 登录已刷新，正在重试")
                        curReq = alt
                        continue
                    }
                }
                // 订阅用量/资格/能力类错误：官方要求停，不要先走 400 自愈降级再报错
                if (subscription && isNonRetryableSubscriptionError(errBody)) {
                    return Conn(null, error, code)
                }
                // 400 点名 temperature：摘掉温度重发，排在思考自愈之前——
                // 错误体同时含 reasoning 字样时，先摘温度才是对症的。
                if (code == 400 && !tempRetried && rebuildWithoutTemperature != null &&
                    (errBody.contains("temperature", ignoreCase = true) ||
                        errBody.contains("温度"))
                ) {
                    val alt = rebuildWithoutTemperature()
                    if (alt != null) {
                        tempRetried = true
                        dev.jishu.agent.core.EngineLog.log(
                            "http", "400 temperature rejected, retry without it",
                        )
                        onRetryHint("端点不接受温度参数，已摘掉重试")
                        curReq = alt
                        continue
                    }
                }
                // 400 第零级：先问「能不能换个方式继续思考」。
                // 档位值非法 / 不许关闭，这两种都能救回来，且不需要牺牲这个档案的思考能力。
                if (code == 400 && !thinkRetried && rebuildThinking != null) {
                    val alt = rebuildThinking(errBody)
                    if (alt != null) {
                        thinkRetried = true
                        dev.jishu.agent.core.EngineLog.log(
                            "http",
                            "400 thinking-retry: body=${errBody.take(400).replace('\n', ' ')}",
                        )
                        curReq = alt
                        continue
                    }
                }
                // 400 第一级：错误体点名思考参数时，只摘这一个字段重发，历史不动。
                // 顺便把这个档案记进黑名单，以后不再发，免得每次请求都先撞一次 400。
                if (code == 400 && !thinkStripped && rebuildWithoutThinking != null &&
                    Thinking.errorMentionsThinking(errBody)
                ) {
                    thinkStripped = true
                    // 黑名单由调用方的 rebuildWithoutThinking 记录（这里没有 profile 上下文）
                    dev.jishu.agent.core.EngineLog.log(
                        "http",
                        "400 thinking-strip: body=${errBody.take(400).replace('\n', ' ')}",
                    )
                    onRetryHint("端点不认思考参数，已摘掉重试")
                    curReq = rebuildWithoutThinking()
                    continue
                }
                // 400 第二级：历史结构与服务端不兼容时，才降到「丢弃工具调用」的纯文本历史。
                if (code == 400 && !healed && rebuildOn400 != null) {
                    healed = true
                    // 原始响应体必须落盘：旧代码只把 errBody 丢进给用户看的 error 文案，
                    // 日志里一个字不留，于是「到底是超长还是结构不兼容」事后完全无法复盘。
                    // 实测曾靠「前一次 33.99 万成功、下一次失败」才反推出窗口边界，绕了一大圈。
                    dev.jishu.agent.core.EngineLog.log(
                        "http",
                        "400 degrade: body=${errBody.take(600).replace('\n', ' ')}",
                    )
                    onRetryHint("历史结构与服务端不兼容，已降级上下文重试")
                    onDegrade(errBody)
                    curReq = rebuildOn400()
                    continue
                }
                if (!retryable(code) || attempt == MAX_RETRY) return Conn(null, error, code)
                // 服务端给了 Retry-After 就听它的（封顶 30s），没给才用指数退避。
                val waitMs = retryAfter?.let { minOf(it, 30L) * 1000 } ?: backoffMs(attempt)
                attempt++
                onRetryHint("${httpLabel(code)}，${waitMs / 1000}s 后重试（第 $attempt 次）")
                delay(waitMs)
            } catch (e: java.io.IOException) {
                // 网络感知：真断网时给用户一句准话，而不是笼统的「连接失败」。
                val offline = !prefs.isOnline()
                val error = (if (offline) "网络已断开：" else "网络请求失败：") +
                    (e.message ?: e.javaClass.simpleName)
                if (attempt == MAX_RETRY) return Conn(null, error, connectFailure = true)
                val waitMs = backoffMs(attempt)
                attempt++
                onRetryHint((if (offline) "网络已断开，" else "连接失败，") +
                    "${waitMs / 1000}s 后重试（第 $attempt 次）")
                delay(waitMs)
            }
        }
    }

    /**
     * SSE 流看门狗，三条协议路径共用（此前每条各抄一份首字节版，中途 stall 没人管）。
     *
     * 两段期限：首个事件前 [FIRST_BYTE_TIMEOUT_MS]，之后每次 [poke] 把期限
     * 推到「最后事件 + [STREAM_IDLE_TIMEOUT_MS]」。到点仍无新事件就 cancel
     * 在途 Call，读流抛 IOException 走既有 Failure/StreamBroken 恢复路径。
     * [poke] 由读流线程调用、期限检查在子协程里，共享字段用 @Volatile。
     */
    private class StreamWatchdog(
        private val scope: kotlinx.coroutines.CoroutineScope,
        private val call: () -> okhttp3.Call?,
    ) {
        @Volatile private var lastEventAt = 0L
        private var job: kotlinx.coroutines.Job? = null

        fun poke() { lastEventAt = System.currentTimeMillis() }

        fun start() {
            val startedAt = System.currentTimeMillis()
            job = scope.launch {
                while (isActive) {
                    val last = lastEventAt
                    val deadline = if (last == 0L) startedAt + OpenAiClient.FIRST_BYTE_TIMEOUT_MS
                                   else last + OpenAiClient.STREAM_IDLE_TIMEOUT_MS
                    val wait = deadline - System.currentTimeMillis()
                    if (wait > 0) { delay(wait); continue }
                    // 到点后复查：等待期间可能刚有事件进来把期限推远
                    val last2 = lastEventAt
                    val deadline2 = if (last2 == 0L) startedAt + OpenAiClient.FIRST_BYTE_TIMEOUT_MS
                                    else last2 + OpenAiClient.STREAM_IDLE_TIMEOUT_MS
                    if (System.currentTimeMillis() < deadline2) continue
                    dev.jishu.agent.core.EngineLog.log(
                        "llm",
                        if (last2 == 0L) "first-byte timeout, cancel call"
                        else "stream idle timeout, cancel call",
                    )
                    runCatching { call()?.cancel() }
                    break
                }
            }
        }

        fun cancel() { job?.cancel(); job = null }
    }

    private companion object {
        /**
         * 进程内共享的 OkHttpClient。
         *
         * readTimeout 给到 300 秒：推理模型思考期间可能长时间不发 chunk，
         * 90 秒太短会把正常的长时间思考误判断线。
         * lazy 保证只在第一次真正用到时才建，且线程安全。
         */
        val sharedHttp: OkHttpClient get() = Http.llm

        /** 建连阶段最多重试次数（不含首次请求）。 */
        const val MAX_RETRY = 3

        /** 首字节看门狗：这么久没有任何 SSE 事件到达即判假活断线（120s，避免误伤长思考）。 */
        const val FIRST_BYTE_TIMEOUT_MS = 120_000L

        /** 中途 idle 看门狗：已有事件后这么久没有新事件即判假活（180s，长思考静默留足余量）。 */
        const val STREAM_IDLE_TIMEOUT_MS = 180_000L

        /**
         * 生成会话标题的超时（毫秒）。
         *
         * 正常 1~3 秒就能出结果；设这个闸是因为 stream() 是 callbackFlow，
         * 端点静默挂起或只推 delta 不推结束帧时，collect 会永远挂着——
         * 而起名是在回合收尾的协程里被 await 的，挂住等于那个协程永久泄漏。
         * 超时后宁可退回字符串规则给个粗糙标题，也不能把会话收尾卡死。
         */
        const val TITLE_TIMEOUT_MS = 20_000L

        /** 记忆自动提炼的超时（毫秒）：最多 3 条行文本，正常 3~8 秒；超时静默放弃。 */
        const val MEMORY_EXTRACT_TIMEOUT_MS = 30_000L

        fun retryable(code: Int): Boolean = code == 429 || code in 500..599

        /** 1s / 2s / 4s … 上限 15s，避免把用户晾太久。 */
        fun backoffMs(attempt: Int): Long = (1000L shl attempt.coerceAtMost(4)).coerceAtMost(15_000L)

        fun httpLabel(code: Int): String = when (code) {
            429 -> "触发限流(429)"
            in 500..599 -> "服务端错误($code)"
            else -> "HTTP $code"
        }

        /** 把服务端的英文错误翻译成用户能照着做的提示。 */
        fun friendlyHttpError(code: Int, body: String): String = when (code) {
            401 -> "API Key 无效或未授权（401），请到 设置 → 模型 检查密钥"
            402 -> "账户余额不足（402），请先充值"
            403 -> "无访问权限（403）：模型未开通、或密钥被限制"
            404 -> "接口地址不存在（404），请检查 Base URL 是否填错：" + body.take(200)
            429 -> "请求过于频繁（429），自动重试后仍未成功，请稍后再试或换模型"
            in 500..599 -> "服务端错误（$code），重试多次未成功：" + body.take(300)
            else -> "HTTP $code：" + body.take(800)
        }
    }

    private class Acc {
        var id: String = ""
        var name: String = ""
        val args = StringBuilder()
    }

    /**
     * 用模型给会话起名。
     *
     * 复用 [stream] 而不是另写一套一次性请求：三种协议（OpenAI / Anthropic / Responses）
     * 的请求体、400 自愈、重试、超时全都在那边已经处理好，这里再抄一遍等于把
     * 那些坑重新踩一遍，还很容易在某个方言上漏掉。
     *
     * 为什么不再自己遍历 stream 收 Delta：那样得处理 Finished/Failure/Retry 三种终止，
     * 且拿不到 badChunks 之类的信号。用 collect 到 Finished 为止最省心。
     *
     * @param source 已经构造好的素材（见 core.buildTitleSource）
     * @param profile 会话绑定的档案；null = 全局当前档案
     * @return 清洗过的标题；失败或模型返回空时返回 null，由调用方决定退回什么
     */
    suspend fun generateSessionTitle(
        source: String,
        profile: ModelProfile? = null,
        limit: Int = 12,
    ): String? = withContext(Dispatchers.IO) {
        if (source.isBlank()) return@withContext null
        val msgs = listOf(
            ChatMessage(Role.SYSTEM, dev.jishu.agent.core.titleSystemPrompt(limit)),
            ChatMessage(Role.USER, source),
        )
        val sb = StringBuilder()
        return@withContext try {
            /*
             * 必须包 withTimeout。
             *
             * stream() 是 callbackFlow，正常情况下服务端发完会推 Finished 让流关闭；
             * 但端点异常（静默挂起、只推 delta 不推结束帧）时这个 collect 会一直挂着，
             * 而本函数是在回合收尾的协程里被 await 的——挂住就等于那个协程永久泄漏，
             * 每开一个新会话漏一个。
             *
             * 20 秒是权衡：一次 12 字标题的正常耗时在 1~3 秒，超时后宁可退回
             * 字符串规则给个粗糙标题，也不能让起名把会话收尾卡死。
             * 不能跟随 shellTimeout：那是给用户跑长命令用的，可能设成 900 秒。
             */
            withTimeout(TITLE_TIMEOUT_MS) {
                stream(msgs, emptyList(), profile, allowFailover = false).collect { ev ->
                    when (ev) {
                        is StreamEvent.Delta -> sb.append(ev.text)
                        is StreamEvent.Finished -> {
                            // 有的端点把正文只放在 Finished.message 里，Delta 是空的
                            if (sb.isBlank()) sb.append(ev.message.content)
                        }
                        // 失败就别再等了，直接拿已经收到的部分去清洗
                        is StreamEvent.Failure -> throw TitleAbort(ev.message)
                        else -> Unit
                    }
                }
            }
            dev.jishu.agent.core.sanitizeGeneratedTitle(sb.toString(), limit)
                .takeIf { it.isNotBlank() }
        } catch (e: TitleAbort) {
            // 端点明确报错：若已经吐出一些内容就用它，否则交给调用方兜底
            dev.jishu.agent.core.sanitizeGeneratedTitle(sb.toString(), limit).takeIf { it.isNotBlank() }
        } catch (e: Exception) {
            // 含 TimeoutCancellationException：超时同样只保留已收到的部分
            dev.jishu.agent.core.EngineLog.log("title", "生成会话标题失败：${e.message}")
            dev.jishu.agent.core.sanitizeGeneratedTitle(sb.toString(), limit).takeIf { it.isNotBlank() }
        }
    }

    /** 端点明确报失败时用它跳出 collect，避免把 Failure 当成正常结束继续等。 */
    private class TitleAbort(message: String) : Exception(message)

    /**
     * 记忆宫殿·自动沉淀：从会话素材里提炼候选记忆（行文本，解析在 core.parseMemoryExtraction）。
     *
     * 与 [generateSessionTitle] 同一套收流逻辑（复用 stream 的三协议/重试/超时自愈），
     * 差别只在：输出不做标题式清洗（行格式由解析器容错），超时给 30 秒
     * （最多 3 条记忆比 12 字标题长，正常 3~8 秒）。失败返回 null，调用方静默放弃——
     * 自动沉淀是锦上添花，绝不能因为它失败影响会话收尾。
     */
    suspend fun generateMemoryExtraction(
        source: String,
        existingKeys: List<String>,
        profile: ModelProfile? = null,
    ): String? = withContext(Dispatchers.IO) {
        if (source.isBlank()) return@withContext null
        val msgs = listOf(
            ChatMessage(Role.SYSTEM, dev.jishu.agent.core.memoryExtractSystemPrompt(existingKeys)),
            ChatMessage(Role.USER, source),
        )
        val sb = StringBuilder()
        return@withContext try {
            withTimeout(MEMORY_EXTRACT_TIMEOUT_MS) {
                stream(msgs, emptyList(), profile, allowFailover = false).collect { ev ->
                    when (ev) {
                        is StreamEvent.Delta -> sb.append(ev.text)
                        is StreamEvent.Finished -> if (sb.isBlank()) sb.append(ev.message.content)
                        is StreamEvent.Failure -> throw TitleAbort(ev.message)
                        else -> Unit
                    }
                }
            }
            sb.toString().takeIf { it.isNotBlank() }
        } catch (e: TitleAbort) {
            // 端点报错但已吐出部分行：解析器按行容错，能收几条收几条
            sb.toString().takeIf { it.isNotBlank() }
        } catch (e: Exception) {
            dev.jishu.agent.core.EngineLog.log("memory", "自动提炼失败：${e.message}")
            null
        }
    }

    /** 设置页的连通性自检：发一条极短的普通请求。订阅档案改拉模型清单验证，不耗套餐推理额度。 */
    suspend fun testConnection(): String {
        val prof = prefs.activeProfile
        if (prof.isChatGpt) {
            return fetchChatGptModels(prof.chatGptAccountId).fold(
                onSuccess = { "连接成功（ChatGPT 订阅可用，${it.size} 个模型）" },
                onFailure = { "失败：${it.message}" },
            )
        }
        val body = JSONObject().apply {
            put("model", prefs.model)
            put("messages", JSONArray().apply {
                put(JSONObject().apply { put("role", "user"); put("content", "ping") })
            })
            put("max_tokens", 8)
            put("stream", false)
        }
        val req = Request.Builder()
            .url(endpoint())
            .addHeader("Authorization", "Bearer ${prefs.apiKey}")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        return try {
            http.newCall(req).execute().use { r ->
                val text = dev.jishu.agent.core.BodyLimit.readResponse(r).text
                if (r.isSuccessful) "连接成功（HTTP ${r.code}）" else "失败 HTTP ${r.code}：${text.take(300)}"
            }
        } catch (e: Exception) {
            "失败：${e.message}"
        }
    }
}
