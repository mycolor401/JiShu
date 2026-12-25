package dev.jishu.agent.mcp

import dev.jishu.agent.core.Http
import dev.jishu.agent.core.McpServerConfig
import dev.jishu.agent.llm.safeStr
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** MCP 侧的错误，消息直接回灌给模型。 */
class McpException(message: String) : Exception(message)

data class McpToolDef(
    val name: String,
    val description: String,
    val schema: JSONObject,
)

/**
 * 最小可用的 MCP 客户端：Streamable HTTP 传输（JSON-RPC 2.0 over POST）。
 *
 * 只实现三件事——initialize / tools/list / tools/call，因为这是「把远端能力接进 Agent」
 * 的最小闭环。SSE 流式返回（服务端可能不一次性给完）也做了兼容：
 * 逐行读 data: 段，挑出 id 匹配的那条 response，忽略中间的 notifications。
 */
class McpClient(private val cfg: McpServerConfig) {

    /** 共享连接池；MCP 服务端可能跑长工具，读超时给到 90s。 */
    private val http = Http.mcp

    private var sessionId: String? = null
    private var initialized = false
    private var nextId = 1
    private var serverName = ""

    val displayName: String get() = serverName.ifBlank { cfg.name }

    /** 握手；重复调用是幂等的。 */
    fun initialize() {
        if (initialized) return
        val params = JSONObject().apply {
            put("protocolVersion", "2024-11-05")
            put("capabilities", JSONObject())
            put("clientInfo", JSONObject().apply {
                put("name", "JiShu")
                put("version", "0.2.0")
            })
        }
        val result = rpc("initialize", params)
        serverName = result.optJSONObject("serverInfo")?.optString("name").orEmpty()
        // 按协议补一条 initialized 通知（无 id，服务端回 202）
        runCatching { notify("notifications/initialized") }
        initialized = true
    }

    fun listTools(): List<McpToolDef> {
        initialize()
        val result = rpc("tools/list", JSONObject())
        val arr = result.optJSONArray("tools") ?: JSONArray()
        val out = mutableListOf<McpToolDef>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val name = o.optString("name")
            if (name.isBlank()) continue
            out += McpToolDef(
                name = name,
                description = o.optString("description"),
                schema = o.optJSONObject("inputSchema") ?: JSONObject().apply {
                    put("type", "object")
                    put("properties", JSONObject())
                },
            )
        }
        return out
    }

    /** 调用远端工具，返回可直接喂给模型的文本。 */
    fun callTool(name: String, args: JSONObject): String {
        initialize()
        val params = JSONObject().apply {
            put("name", name)
            put("arguments", args)
        }
        val result = rpc("tools/call", params)
        val isError = result.optBoolean("isError", false)
        val text = flatten(result.optJSONArray("content"))
        val body = text.ifBlank { "(工具没有返回内容)" }
        if (isError) throw McpException(body)
        return body
    }

    /** content 可能是 text / image / resource 混合，只取可读部分。 */
    private fun flatten(content: JSONArray?): String {
        if (content == null) return ""
        val sb = StringBuilder()
        for (i in 0 until content.length()) {
            val part = content.optJSONObject(i) ?: continue
            when (part.optString("type")) {
                "text" -> sb.append(part.safeStr("text"))
                "image" -> sb.append("[图片 ${part.optString("mimeType", "image")}，已省略]")
                "resource" -> {
                    val r = part.optJSONObject("resource")
                    sb.append(r?.safeStr("text") ?: "[资源 ${r?.safeStr("uri").orEmpty()}]")
                }
                else -> sb.append(part.safeStr("text"))
            }
            if (i < content.length() - 1) sb.append('\n')
        }
        return sb.toString()
    }

    /* ---------------- JSON-RPC ---------------- */

    private fun rpc(method: String, params: JSONObject?): JSONObject {
        val id = nextId++
        val body = JSONObject().apply {
            put("jsonrpc", "2.0")
            put("id", id)
            put("method", method)
            if (params != null) put("params", params)
        }
        val resp = post(body.toString(), id)
            ?: throw McpException("$method：服务器没有返回 id=$id 的响应")
        val err = resp.optJSONObject("error")
        if (err != null) {
            throw McpException("$method 失败 ${err.optInt("code")}：${err.safeStr("message")}")
        }
        return resp.optJSONObject("result") ?: JSONObject()
    }

    private fun notify(method: String) {
        val body = JSONObject().apply {
            put("jsonrpc", "2.0")
            put("method", method)
        }
        post(body.toString(), null)
    }

    /**
     * 发一次 JSON-RPC。
     *
     * wantId 非空时返回 id 匹配的响应对象；为空表示单向下发通知，不等结果。
     *
     * 注意：MCP 的 Streamable HTTP 允许服务端用 SSE（text/event-stream）回包，
     * 而且这条流往往在给出响应后**不关闭**（留给后续 notification）。
     * 所以这里绝不能 body.string() 一把读完——那会一直阻塞到 readTimeout。
     * 正确做法是逐行读事件，拿到目标响应立刻关流。
     */
    private fun post(json: String, wantId: Int?): JSONObject? {
        val builder = Request.Builder()
            .url(cfg.url)
            .addHeader("Content-Type", "application/json")
            .addHeader("Accept", "application/json, text/event-stream")
            .addHeader("MCP-Protocol-Version", "2024-11-05")
            .post(json.toRequestBody("application/json".toMediaType()))

        cfg.headerMap().forEach { (k, v) -> builder.addHeader(k, v) }
        sessionId?.let { builder.addHeader("Mcp-Session-Id", it) }

        val resp = try {
            http.newCall(builder.build()).execute()
        } catch (e: Exception) {
            throw McpException("连不上 ${cfg.url}：${e.message}")
        }

        resp.use { r ->
            r.header("Mcp-Session-Id")?.takeIf { it.isNotBlank() }?.let { sessionId = it }
            val body = r.body
            if (!r.isSuccessful) {
                // 有上限地读（见 BodyLimit）：body?.string() 会把整份错误页吃进内存
                val errBody = runCatching {
                    dev.jishu.agent.core.BodyLimit.readResponse(r).text
                }.getOrDefault("")
                throw McpException("HTTP ${r.code}：${errBody.take(300)}")
            }
            if (wantId == null || body == null) {
                // 通知类请求：服务端多半回 202 空体，直接放掉即可
                runCatching { body?.close() }
                return null
            }
            val ct = r.header("Content-Type").orEmpty()
            return try {
                if (ct.contains("text/event-stream", true)) {
                    readSseUntil(body, wantId)
                } else {
                    // 非 SSE：有上限地读（SSE 那条分支逐行读到目标响应就关流，本来就不受此限）
                    val raw = dev.jishu.agent.core.BodyLimit.readResponse(r).text
                    body.close()
                    parseResponse(raw, wantId)
                }
            } catch (e: McpException) {
                throw e
            } catch (e: Exception) {
                throw McpException("读取响应失败：${e.message}")
            }
        }
    }

    /** 逐事件读 SSE，命中 wantId 立即返回（关流，不等服务端结束）。 */
    private fun readSseUntil(body: ResponseBody, wantId: Int): JSONObject? {
        val source = body.source()
        val acc = StringBuilder()
        try {
            while (true) {
                val line = source.readUtf8Line() ?: break
                if (line.isEmpty()) {
                    // 空行 = 一个事件结束
                    val hit = trySseEvent(acc.toString(), wantId)
                    acc.setLength(0)
                    if (hit != null) return hit
                    continue
                }
                if (line.startsWith("data:")) {
                    if (acc.isNotEmpty()) acc.append('\n')
                    acc.append(line.removePrefix("data:").trim())
                }
                // event:/id:/retry:/注释行一律忽略
            }
            // 流被服务端正常关闭但末尾没有空行的情况
            return trySseEvent(acc.toString(), wantId)
        } finally {
            runCatching { body.close() }
        }
    }

    private fun trySseEvent(payloadRaw: String, wantId: Int): JSONObject? {
        val payload = payloadRaw.trim()
        if (payload.isEmpty() || payload == "[DONE]") return null
        val o = runCatching { JSONObject(payload) }.getOrNull() ?: return null
        if (o.optInt("id", -1) == wantId && (o.has("result") || o.has("error"))) return o
        return null
    }

    /** 非 SSE：整段就是一个 JSON 响应。 */
    private fun parseResponse(raw: String, wantId: Int): JSONObject? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith("{")) {
            val o = runCatching { JSONObject(trimmed) }.getOrNull()
            if (o != null && o.optInt("id", -1) == wantId && (o.has("result") || o.has("error"))) return o
            if (o != null && (o.has("result") || o.has("error"))) return o
        }
        // 少数服务端即便声明 application/json 也塞了 SSE 分帧，兜底扫一遍
        for (line in trimmed.lineSequence()) {
            val l = line.trim()
            if (!l.startsWith("data:")) continue
            trySseEvent(l.removePrefix("data:"), wantId)?.let { return it }
        }
        return null
    }
}
