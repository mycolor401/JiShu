package dev.jishu.agent.llm

import dev.jishu.agent.core.ChatMessage
import dev.jishu.agent.core.Http
import dev.jishu.agent.core.ModelProfile
import dev.jishu.agent.core.Prefs
import dev.jishu.agent.core.ToolCall
import dev.jishu.agent.core.ToolSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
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
    data class Failure(val message: String) : StreamEvent()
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

    private fun endpoint(baseUrl: String = prefs.baseUrl): String {
        val base = baseUrl.trimEnd('/')
        return when {
            base.endsWith("/chat/completions") -> base
            base.endsWith("/v1") -> "$base/chat/completions"
            else -> "$base/v1/chat/completions"
        }
    }

    /** Anthropic Messages 端点：统一归到 /v1/messages。 */
    private fun anthropicEndpoint(baseUrl: String = prefs.baseUrl): String {
        val base = baseUrl.trimEnd('/')
        if (base.endsWith("/v1/messages")) return base
        val root = base.removeSuffix("/chat/completions").removeSuffix("/v1")
        return "$root/v1/messages"
    }

    /** OpenAI Responses 端点：统一归到 /v1/responses。 */
    private fun responsesEndpoint(baseUrl: String = prefs.baseUrl): String {
        val base = baseUrl.trimEnd('/')
        if (base.endsWith("/v1/responses")) return base
        val root = base.removeSuffix("/chat/completions").removeSuffix("/v1")
        return "$root/v1/responses"
    }

    /** 模型清单端点：把 chat 端点去掉尾巴换成 /models。 */
    private fun modelsEndpoint(baseUrl: String = prefs.baseUrl): String {
        val base = baseUrl.trimEnd('/')
        return when {
            base.endsWith("/chat/completions") -> base.removeSuffix("/chat/completions") + "/models"
            base.endsWith("/v1") -> "$base/models"
            else -> "$base/v1/models"
        }
    }

    /**
     * 把统一的思考等级翻译成各家端点的原生字段。
     *
     * 各家写法不统一，混发未知字段会被严格端点直接 400，所以按地址分流：
     * - 智谱 GLM：thinking: {type: enabled/disabled}（它默认开着，off 必须显式关）
     * - 通义 DashScope：enable_thinking: true/false（同理默认开）
     * - 其余 OpenAI 兼容（OpenAI o 系、DeepSeek、Kimi、vLLM）：reasoning_effort
     * 关掉时不给 OpenAI 兼容端点发 reasoning_effort —— 不发即默认，发了反而可能被拒。
     */
    private fun applyThinking(body: JSONObject, level: String, baseUrl: String = prefs.baseUrl) {
        val base = baseUrl.lowercase()
        val lvl = level.lowercase()
        val on = lvl.isNotBlank() && lvl != "off"
        when {
            base.contains("bigmodel") || base.contains("zhipu") || base.contains("z.ai") ->
                body.put("thinking", JSONObject().put("type", if (on) "enabled" else "disabled"))
            base.contains("dashscope") || base.contains("aliyun") ->
                body.put("enable_thinking", on)
            on -> body.put("reasoning_effort", lvl)
        }
    }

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
                val text = r.body?.string().orEmpty()
                if (!r.isSuccessful) throw IllegalStateException("HTTP ${r.code}：${text.take(200)}")
                val arr = JSONObject(text).optJSONArray("data") ?: JSONArray()
                (0 until arr.length()).mapNotNull { i ->
                    arr.optJSONObject(i)?.safeStr("id")?.takeIf { it.isNotBlank() }
                }.distinct().sorted()
            }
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
    ): Flow<StreamEvent> {
        // 档案在流开始时就固定下来：请求过程中用户去设置页切模型，不应该让半途的流换端点
        val prof = profile ?: prefs.activeProfile
        // 多协议分流：默认 OpenAI Chat Completions；Anthropic Messages 请求/响应格式不同，走独立路径。
        return when (prof.apiType) {
            "anthropic" -> streamAnthropic(prof, messages, tools)
            "responses" -> streamResponses(prof, messages, tools)
            else -> streamOpenAi(prof, messages, tools)
        }
    }

    /** OpenAI Chat Completions（默认协议，兼容绝大多数端点）。 */
    private fun streamOpenAi(
        prof: ModelProfile,
        messages: List<ChatMessage>,
        tools: List<ToolSpec>,
    ): Flow<StreamEvent> = callbackFlow {
        // strict=true 时用「只保留纯文本」的历史重建请求体，仅在 400 自愈时使用。
        fun buildReq(strict: Boolean): Request {
            val history = if (strict) dev.jishu.agent.core.sanitizeHistoryStrict(messages)
                          else dev.jishu.agent.core.sanitizeHistory(messages)
            val body = JSONObject().apply {
                put("model", prof.model)
                put("stream", true)
                put("messages", JSONArray().apply { history.forEach { put(it.toApiJson()) } })
                if (tools.isNotEmpty()) {
                    put("tools", JSONArray().apply { tools.forEach { put(it.toApiJson()) } })
                    put("tool_choice", "auto")
                }
                put("temperature", 0.3)
                // 思考等级：off 时完全不发（走端点默认），开启时按端点方言翻译
                // 注意 JSONObject().apply{} 里的 this 就是 body，直接传给翻译函数即可
                applyThinking(this, prefs.thinkingLevel, prof.baseUrl)
            }
            return Request.Builder()
                .url(endpoint(prof.baseUrl))
                .addHeader("Authorization", "Bearer ${prof.apiKey}")
                .addHeader("Content-Type", "application/json")
                .addHeader("Accept", "text/event-stream")
                .post(body.toString().toRequestBody("application/json".toMediaType()))
                .build()
        }

        // 取消句柄：awaitClose 要能中断还阻塞在 execute() 里的建连，
        // 否则用户点「停止」后得等满 readTimeout(300s) 才真正退出。
        var activeCall: okhttp3.Call? = null
        val conn = executeWithRetry(
            req = buildReq(false),
            onCall = { activeCall = it },
            onRetryHint = { trySend(StreamEvent.Retry(it)) },
            rebuildOn400 = { buildReq(true) },
        )
        val streamResp = conn.response
        if (streamResp == null) {
            trySend(StreamEvent.Failure(conn.error.ifBlank { "网络请求失败" }))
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

        try {
            val source = streamResp.body!!.source()
            while (!source.exhausted()) {
                val line = source.readUtf8Line() ?: break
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
            trySend(StreamEvent.Failure("流式读取中断：${e.message}（已保留 ${content.length} 字$extra）"))
        } finally {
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
        awaitClose {
            // 先掐断在途请求：execute()/读流阻塞时靠 close() 要等到超时才会返回。
            runCatching { activeCall?.cancel() }
            runCatching { streamResp.close() }
        }
    }.flowOn(Dispatchers.IO)

    private fun streamAnthropic(
        prof: ModelProfile,
        messages: List<ChatMessage>,
        tools: List<ToolSpec>,
    ): Flow<StreamEvent> = callbackFlow {
        // 把「构建 messages 数组 + 请求体」封成函数：400 自愈时能用纯文本历史重建一份再发。
        fun buildReq(strict: Boolean): Request {
        val clean = if (strict) dev.jishu.agent.core.sanitizeHistoryStrict(messages)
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
            put("max_tokens", 8192)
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

        // 取消句柄：awaitClose 要能中断还阻塞在 execute() 里的建连。
        var activeCall: okhttp3.Call? = null
        val conn = executeWithRetry(
            req = buildReq(false),
            onCall = { activeCall = it },
            onRetryHint = { trySend(StreamEvent.Retry(it)) },
            rebuildOn400 = { buildReq(true) },
        )
        val streamResp = conn.response
        if (streamResp == null) {
            trySend(StreamEvent.Failure(conn.error.ifBlank { "网络请求失败" }))
            close()
            return@callbackFlow
        }

        val content = StringBuilder()
        val reasoning = StringBuilder()
        val toolAcc = linkedMapOf<Int, Acc>()
        var finishReason = ""
        var badChunks = 0
        var interrupted = false
        var promptTokens = 0
        var completionTokens = 0
        var curEvent = ""
        try {
            val source = streamResp.body!!.source()
            while (!source.exhausted()) {
                val line = source.readUtf8Line() ?: break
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
                        trySend(StreamEvent.Failure("Anthropic 错误：${err?.safeStr("message") ?: payload}"))
                    }
                }
            }
        } catch (e: Exception) {
            interrupted = true
            trySend(StreamEvent.Failure("流式读取中断：${e.message}（已保留 ${content.length} 字）"))
        } finally {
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
        awaitClose {
            // 先掐断在途请求：execute()/读流阻塞时靠 close() 要等到超时才会返回。
            runCatching { activeCall?.cancel() }
            runCatching { streamResp.close() }
        }
    }.flowOn(Dispatchers.IO)

    /**
     * OpenAI Responses API（POST {base}/v1/responses）。
     * 与 Chat Completions 差异：system 走 instructions；input 是 item 数组；工具调用是
     * function_call item、工具结果是 function_call_output item；SSE 事件为 response.* 系列。
     */
    private fun streamResponses(
        prof: ModelProfile,
        messages: List<ChatMessage>,
        tools: List<ToolSpec>,
    ): Flow<StreamEvent> = callbackFlow {
        // 400 自愈时可重建：strict=true 时丢弃工具调用与结果，只保留纯文本历史。
        fun buildReq(strict: Boolean): Request {
        val clean = if (strict) dev.jishu.agent.core.sanitizeHistoryStrict(messages)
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
                            input.put(JSONObject()
                                .put("type", "function_call")
                                .put("call_id", tc.id)
                                .put("name", tc.name)
                                .put("arguments", tc.arguments.ifBlank { "{}" }))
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
            if (instructions.isNotEmpty()) put("instructions", instructions.toString())
            put("input", input)
            if (tools.isNotEmpty()) {
                put("tools", JSONArray().apply {
                    tools.forEach { t ->
                        put(JSONObject().apply {
                            put("type", "function")
                            put("name", t.name)
                            put("description", t.description)
                            put("parameters", t.schema)
                        })
                    }
                })
            }
        }

        return Request.Builder()
            .url(responsesEndpoint(prof.baseUrl))
            .addHeader("Authorization", "Bearer ${prof.apiKey}")
            .addHeader("Content-Type", "application/json")
            .addHeader("Accept", "text/event-stream")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        }

        // 取消句柄：awaitClose 要能中断还阻塞在 execute() 里的建连。
        var activeCall: okhttp3.Call? = null
        val conn = executeWithRetry(
            req = buildReq(false),
            onCall = { activeCall = it },
            onRetryHint = { trySend(StreamEvent.Retry(it)) },
            rebuildOn400 = { buildReq(true) },
        )
        val streamResp = conn.response
        if (streamResp == null) {
            trySend(StreamEvent.Failure(conn.error.ifBlank { "网络请求失败" }))
            close()
            return@callbackFlow
        }

        val content = StringBuilder()
        val reasoning = StringBuilder()
        val toolAcc = linkedMapOf<String, Acc>()
        var finishReason = ""
        var badChunks = 0
        var interrupted = false
        var promptTokens = 0
        var completionTokens = 0
        try {
            val source = streamResp.body!!.source()
            while (!source.exhausted()) {
                val line = source.readUtf8Line() ?: break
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
                            item.safeStr("name").takeIf { it.isNotBlank() }?.let { acc.name = it }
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
                        val msg = obj.optJSONObject("response")?.optJSONObject("error")?.safeStr("message")
                            ?: obj.optJSONObject("error")?.safeStr("message")
                            ?: obj.safeStr("message")
                        trySend(StreamEvent.Failure("Responses 错误：${msg.ifBlank { payload }}"))
                    }
                }
            }
        } catch (e: Exception) {
            interrupted = true
            trySend(StreamEvent.Failure("流式读取中断：${e.message}（已保留 ${content.length} 字）"))
        } finally {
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
        awaitClose {
            // 先掐断在途请求：execute()/读流阻塞时靠 close() 要等到超时才会返回。
            runCatching { activeCall?.cancel() }
            runCatching { streamResp.close() }
        }
    }.flowOn(Dispatchers.IO)

    /** 建连结果：成功时给 response，失败时给用户能看懂的原因。 */
    private class Conn(val response: okhttp3.Response?, val error: String)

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
    ): Conn {
        var attempt = 0
        var curReq = req
        var healed = false
        while (true) {
            val call = http.newCall(curReq)
            onCall(call)
            try {
                val r = call.execute()
                if (r.isSuccessful) return Conn(r, "")
                val code = r.code
                val errBody = runCatching { r.body?.string().orEmpty() }.getOrDefault("")
                val retryAfter = r.header("Retry-After")?.trim()?.toLongOrNull()
                r.close()
                val error = friendlyHttpError(code, errBody)
                // 400 且带降级重建器：用「丢弃工具调用」的纯文本历史再试一次。
                if (code == 400 && !healed && rebuildOn400 != null) {
                    healed = true
                    onRetryHint("历史结构与服务端不兼容，已降级上下文重试")
                    curReq = rebuildOn400()
                    continue
                }
                if (!retryable(code) || attempt == MAX_RETRY) return Conn(null, error)
                // 服务端给了 Retry-After 就听它的（封顶 30s），没给才用指数退避。
                val waitMs = retryAfter?.let { minOf(it, 30L) * 1000 } ?: backoffMs(attempt)
                attempt++
                onRetryHint("${httpLabel(code)}，${waitMs / 1000}s 后重试（第 $attempt 次）")
                delay(waitMs)
            } catch (e: java.io.IOException) {
                val error = "网络请求失败：${e.message ?: e.javaClass.simpleName}"
                if (attempt == MAX_RETRY) return Conn(null, error)
                val waitMs = backoffMs(attempt)
                attempt++
                onRetryHint("连接失败，${waitMs / 1000}s 后重试（第 $attempt 次）")
                delay(waitMs)
            }
        }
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
            401 -> "API Key 无效或未授权（401），请到 设置 → 我的模型 检查密钥"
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

    /** 设置页的连通性自检：发一条极短的普通请求。 */
    suspend fun testConnection(): String {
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
                val text = r.body?.string().orEmpty()
                if (r.isSuccessful) "连接成功（HTTP ${r.code}）" else "失败 HTTP ${r.code}：${text.take(300)}"
            }
        } catch (e: Exception) {
            "失败：${e.message}"
        }
    }
}
