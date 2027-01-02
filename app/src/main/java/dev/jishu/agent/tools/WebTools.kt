package dev.jishu.agent.tools

import dev.jishu.agent.core.Http
import dev.jishu.agent.core.Risk
import dev.jishu.agent.core.Safe
import dev.jishu.agent.core.ToolRuntime
import dev.jishu.agent.core.ToolSpec
import dev.jishu.agent.core.safe
import dev.jishu.agent.core.safeOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * 抓网页 / HTTP 接口并转成模型能读的纯文本。
 * 模型自己上不了网，这是它唯一的「上网」通道。
 *
 * 限制（写清楚给模型看，避免它反复试）：
 * - 只有 GET，需要 POST / 登录态的接口得用 sh + curl；
 * - 拿不到 JS 渲染后的内容（单页应用可能抓到空壳）；
 * - 正文按 max_chars 截断，超长文档要分段或用 curl 落盘再读。
 */
class WebFetchTool : Tool {

    private val http = Http.web

    override val spec = ToolSpec(
        name = "web_fetch",
        description = """抓取网址返回正文（去标签）。""",
        schema = objectSchema(
            props = mapOf(
                "url" to prop("string", "完整网址，http(s) 开头"),
                "max_chars" to prop("integer", "返回字数上限，默认 12000，最大 40000"),
                "format" to prop("string", "输出格式", listOf("text", "html", "json")),
            ),
            required = listOf("url"),
        ),
        risk = Risk.LOW,
    )

    override suspend fun run(args: JSONObject, rt: ToolRuntime): String = withContext(Dispatchers.IO) {
        val url = args.optString("url").trim()
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            throw ToolError("url 必须以 http:// 或 https:// 开头，收到的是：$url")
        }
        // 本机/局域网地址默认拒绝（提示注入可以让模型去抓本机 DevTools / adb / 路由器页面）
        val allowLocal = dev.jishu.agent.core.Prefs(rt.appCtx).allowLocalNet
        UrlGuard.checkOrThrow(url, allowLocal)
        val maxChars = args.optInt("max_chars", 12000).coerceIn(500, 40000)
        val format = args.optString("format", "text").ifBlank { "text" }.lowercase()

        val req = Request.Builder()
            .url(url)
            .header("User-Agent", UA)
            .header("Accept", "text/html,application/json;q=0.9,*/*;q=0.8")
            .get()
            .build()

        // 重定向后的每一跳也要过地址守卫（入口检查只管初始 URL）
        UrlGuard.guardedClient(http, allowLocal).newCall(req).execute().use { resp ->
            /*
             * 响应体读取必须有硬上限。
             *
             * 旧实现 `resp.body?.string()` 先把**整份**响应读进内存再截断：
             * 对方返回 500MB（或 chunked 无限流）就是一次 OOM 闪退，而且
             * 「让模型去抓这个 URL」本身就能被提示注入利用。
             * BodyLimit 读到 4MB 就停，多读的 1 字节只为判断有没有更多。
             */
            val limit = limitBody(resp)
            val body = limit.text
            val ctype = resp.header("Content-Type").orEmpty()
            val status = resp.code
            if (status >= 400) {
                throw ToolError(
                    "HTTP $status（$url）" +
                        if (body.isNotBlank()) "：\n" + body.take(800) else ""
                )
            }
            val asRaw = format == "html" || format == "json" || ctype.contains("json", true)
            val sb = StringBuilder()
            sb.append("URL: ").append(url).append('\n')
            sb.append("HTTP ").append(status).append(" · ")
                .append(ctype.ifBlank { "未知类型" })
                .append(" · ").append(limit.bytesRead).append(" 字节")
                .append(if (limit.truncated) "（响应过大，已按 ${limit.bytesRead} 字节上限截断）" else "")
                .append('\n')
            if (asRaw) {
                sb.append('\n').append(truncate(body, maxChars))
            } else {
                val (title, text) = htmlToText(body)
                if (title.isNotBlank()) sb.append("标题: ").append(title).append('\n')
                sb.append('\n').append(truncate(text, maxChars))
            }
            sb.toString()
        }
    }

    /** 读响应体，硬上限 4MB（见 [dev.jishu.agent.core.BodyLimit]）。 */
    private fun limitBody(resp: okhttp3.Response): dev.jishu.agent.core.BodyLimit.Result {
        val src = resp.body?.byteStream() ?: return dev.jishu.agent.core.BodyLimit.Result("", false, 0)
        return src.use { dev.jishu.agent.core.BodyLimit.read(it) }
    }

    private fun truncate(s: String, max: Int): String =
        if (s.length <= max) s
        else s.take(max) + "\n…（原文 ${s.length} 字，已截断到 $max 字；可调大 max_chars，或用 sh + curl 落盘再分段读）"

    companion object {
        private const val UA =
            "Mozilla/5.0 (Linux; Android 15; Pixel) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/124.0.0.0 Mobile Safari/537.36"

        private val COMMENT = Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL)
        private val SCRIPT = Regex(
            "<(script|style|noscript|svg|iframe|template)\\b[^>]*>.*?</\\1\\s*>",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )
        private val TITLE = Regex(
            "<title[^>]*>(.*?)</title>",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )
        private val BLOCK = Regex(
            "</?(p|div|section|article|main|header|footer|li|tr|br|h[1-6]|table|ul|ol|pre|blockquote|hr|td|th)\\b[^>]*>",
            RegexOption.IGNORE_CASE,
        )
        private val ANY_TAG = Regex("<[^>]+>")
        private val INNER_WS = Regex("[ \\t\\u000B\\u000C\\r]+")
        private val MANY_NL = Regex("\n{3,}")
        private val NUM_ENTITY = Regex("&#(x?)([0-9a-fA-F]+);")

        /** HTML → (标题, 纯文本)。够用即可：去脚本样式、块级标签换行、实体解码、压空白。 */
        fun htmlToText(html: String): Pair<String, String> {
            val title = TITLE.find(html)?.groupValues?.get(1)
                ?.let { decodeEntities(it).trim() }.orEmpty()
            var s = html.replace(COMMENT, " ").replace(SCRIPT, " ")
            s = BLOCK.replace(s, "\n")
            s = ANY_TAG.replace(s, " ")
            s = decodeEntities(s).replace('\u00a0', ' ')
            s = s.lines()
                .map { INNER_WS.replace(it, " ").trim() }
                .filter { it.isNotEmpty() }
                .joinToString("\n")
            s = MANY_NL.replace(s, "\n\n")
            return title to s.trim()
        }

        private fun decodeEntities(s: String): String {
            var t = s
                .replace("&nbsp;", " ")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&apos;", "'")
                .replace("&amp;", "&")
            t = NUM_ENTITY.replace(t) { m ->
                val hex = m.groupValues[1].isNotEmpty()
                val code = if (hex) m.groupValues[2].toIntOrNull(16)
                else m.groupValues[2].toIntOrNull()
                if (code != null && code in 1..0x10FFFF) String(Character.toChars(code)) else m.value
            }
            return t
        }
    }
}

/**
 * 通用 HTTP 请求：GET / POST / PUT / DELETE / PATCH + 自定义 header + 请求体。
 *
 * web_fetch 只解决「读网页」，真正调接口（提交表单、带 token、发 JSON）都需要这个。
 * 不用再让模型拼 curl —— 拼 curl 既费 token 又容易在引号转义上翻车。
 */
class HttpRequestTool : Tool {

    private val http = Http.web

    override val spec = ToolSpec(
        name = "http_request",
        description = """发起 HTTP 请求，返回状态码、响应头和响应体。""",
        objectSchema(
            mapOf(
                "url" to prop("string", "完整网址，http(s) 开头"),
                "method" to prop("string", "请求方法", listOf("GET", "POST", "PUT", "DELETE", "PATCH")),
                "headers" to prop("object", "请求头 JSON 对象"),
                "body" to prop("string", "请求体原文（POST/PUT/PATCH）"),
                "max_chars" to prop("integer", "响应体字数上限，默认 8000"),
                "timeout_sec" to prop("integer", "超时秒数，默认 45"),
            ),
            listOf("url"),
        ),
        Risk.MEDIUM,
    )

    /**
     * 只读的 GET 不改变任何远端状态，可以和同批只读工具一轮并发（模型常一次抓多个网址）。
     * 写方法仍按 spec 的 MEDIUM 串行，避免「先创建再查询」这类调用被打乱顺序。
     */
    override fun riskFor(args: JSONObject): Risk =
        riskForMethod(args.optString("method", "GET"))

    companion object {
        /**
         * 方法→风险（操作者口径）：GET 放行、POST 回 MEDIUM（折中档免弹）；
         * PUT/PATCH/DELETE 仍 HIGH（改/删远端状态，最重那档）。
         * 抽成纯函数：单测可直接断言，不碰 org.json（Android stub 在 JVM 单测里 not mocked）。
         */
        internal fun riskForMethod(method: String): Risk = when (method.trim().uppercase()) {
            "GET" -> Risk.LOW
            "POST" -> Risk.MEDIUM
            else -> Risk.HIGH
        }
    }

    override suspend fun run(args: JSONObject, rt: ToolRuntime): String = withContext(Dispatchers.IO) {
        val url = args.optString("url").trim()
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            throw ToolError("url 必须以 http:// 或 https:// 开头，收到的是：$url")
        }
        // 本机/局域网地址默认拒绝，理由见 UrlGuard（提示注入可借 GET 探测本机管理端口）
        val allowLocal = dev.jishu.agent.core.Prefs(rt.appCtx).allowLocalNet
        UrlGuard.checkOrThrow(url, allowLocal)
        val method = args.optString("method", "GET").trim().uppercase()
        val maxChars = args.optInt("max_chars", 8000).coerceIn(200, 60000)
        val timeout = args.optInt("timeout_sec", 45).coerceIn(5, 120)

        val bodyStr = args.optString("body")
        val hasBody = method in setOf("POST", "PUT", "PATCH", "DELETE") && args.has("body")

        val contentType = safeOrNull("http.contentType") {
            args.optJSONObject("headers")?.optString("Content-Type")?.takeIf { it.isNotBlank() }
                ?: args.optJSONObject("headers")?.optString("content-type")?.takeIf { it.isNotBlank() }
        }

        val reqBody: okhttp3.RequestBody? = if (!hasBody) null else {
            // 自定义 Content-Type 写错时退回 text/plain，但必须留痕，否则请求体格式诡异时无从排查
            val mt = safe("http.mediaType:$contentType", "text/plain; charset=utf-8".toMediaType()) {
                (contentType ?: "application/json; charset=utf-8").toMediaType()
            }
            bodyStr.toRequestBody(mt)
        }

        val builder = Request.Builder().url(url).method(method, reqBody)
        // 请求头写不进去必须报错：悄悄丢掉 Header 会让模型误以为「已经带上 Authorization」，
        // 然后对着 401 反复猜密钥，实际是本地就没把它发出去。
        val badHeaders = mutableListOf<String>()
        args.optJSONObject("headers")?.let { hs ->
            hs.keys().forEach { k ->
                val v = hs.optString(k)
                if (k.isBlank()) return@forEach
                try {
                    builder.header(k, v)
                } catch (e: IllegalArgumentException) {
                    Safe.warn("http.header:$k", e)
                    badHeaders += "$k（${e.message}）"
                }
            }
        }
        if (badHeaders.isNotEmpty()) {
            throw ToolError(
                "以下请求头格式非法，未发送：" + badHeaders.joinToString("；") +
                    "。常见原因是值里混入了换行、制表符或中文，改正后重试。"
            )
        }
        // 下面两个是我们自己拼的常量头，不可能非法，不需要包 runCatching
        if (reqBody != null && contentType == null) {
            builder.header("Content-Type", "application/json; charset=utf-8")
        }
        if (reqBody == null && !args.has("headers")) {
            builder.header("User-Agent", "JiShu/0.7 (Android)")
        }

        // 重定向后的每一跳也要过地址守卫（入口检查只管初始 URL）
        val client = UrlGuard.guardedClient(
            http.newBuilder()
                .readTimeout(timeout.toLong(), TimeUnit.SECONDS)
                .callTimeout((timeout + 15).toLong(), TimeUnit.SECONDS)
                .build(),
            allowLocal,
        )

        val t0 = System.currentTimeMillis()
        val resp = runCatching { client.newCall(builder.build()).execute() }
            .getOrElse { e -> throw ToolError("请求失败：${e.javaClass.simpleName}: ${e.message}") }
        val ms = System.currentTimeMillis() - t0

        resp.use { r ->
            // 有上限地读（4MB 硬顶）：旧实现 `r.body?.string()` 会把整份响应当内存读进来，
            // 对方给一个超大响应就是一次 OOM。见 BodyLimit。
            val limited = safe("http.body", dev.jishu.agent.core.BodyLimit.Result("", false, 0)) {
                val src = r.body?.byteStream()
                    ?: return@safe dev.jishu.agent.core.BodyLimit.Result("", false, 0)
                src.use { dev.jishu.agent.core.BodyLimit.read(it) }
            }
            val raw = limited.text
            val sb = StringBuilder()
            sb.append(method).append(' ').append(url).append('\n')
            sb.append("状态：HTTP ").append(r.code).append(' ').append(r.message).append("（${ms}ms）\n")
            if (limited.truncated) {
                sb.append("（响应体超过 ${limited.bytesRead} 字节上限，只读了前 ${limited.bytesRead} 字节）\n")
            }

            val interesting = listOf("content-type", "content-length", "location", "set-cookie", "date", "server")
            val picked = interesting.mapNotNull { k ->
                r.header(k)?.let { "$k: ${if (k == "set-cookie") it.take(120) + "…" else it}" }
            }
            if (picked.isNotEmpty()) sb.append("响应头：").append(picked.joinToString(" | ")).append('\n')

            sb.append('\n')
            if (raw.isEmpty()) {
                sb.append("（空响应体）")
            } else if (raw.length > maxChars) {
                sb.append(raw.take(maxChars))
                sb.append("\n…（响应体 ${raw.length} 字，已截断到 $maxChars；可调大 max_chars，或用 sh + curl 落盘再读）")
            } else {
                sb.append(raw)
            }
            sb.toString()
        }
    }
}

/**
 * 网页搜索：给关键词，返回一批「标题 + 链接 + 摘要」。
 * web_fetch / http_request 都要求模型先知道网址；这个工具补上「发现信息」的能力。
 * 默认走 DuckDuckGo 的 HTML 端点（无需 API Key），也可传 endpoint 换 Bing / Searx / 自建。
 */
class WebSearchTool : Tool {

    private val http = Http.web

    override val spec = ToolSpec(
        name = "web_search",
        description = """网页搜索，返回标题/链接/摘要。""",
        schema = objectSchema(
            props = mapOf(
                "query" to prop("string", "搜索关键词"),
                "max_results" to prop("integer", "返回条数，默认 8，最大 20"),
                "endpoint" to prop("string", "自定义搜索端点模板，{q} 占位"),
            ),
            required = listOf("query"),
        ),
        risk = Risk.LOW,
    )

    override suspend fun run(args: JSONObject, rt: ToolRuntime): String = withContext(Dispatchers.IO) {
        val query = args.optString("query").trim()
        if (query.isEmpty()) throw ToolError("web_search 需要 query 参数")
        val maxResults = args.optInt("max_results", 8).coerceIn(1, 20)
        val endpoint = args.optString("endpoint").ifBlank { DEFAULT_ENDPOINT }
        val url = endpoint.replace("{q}", java.net.URLEncoder.encode(query, "UTF-8"))
        // endpoint 是模型可传的参数，同样要过地址守卫（否则能拿它当任意 GET 的跳板）
        val allowLocal = dev.jishu.agent.core.Prefs(rt.appCtx).allowLocalNet
        UrlGuard.checkOrThrow(url, allowLocal)

        val req = Request.Builder()
            .url(url)
            .header("User-Agent", UA)
            .header("Accept", "text/html,application/xhtml+xml,*/*;q=0.8")
            .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
            .get()
            .build()

        val body: String = try {
            // 重定向后的每一跳也要过地址守卫（入口检查只管初始 URL）
            UrlGuard.guardedClient(http, allowLocal).newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext "搜索失败：HTTP ${resp.code} ${resp.message}。可换 endpoint 或用 http_request 自查。"
                }
                // 同样设硬上限：搜索结果页几 MB 已经很大了，再多基本都是异常
                resp.body?.byteStream()?.use {
                    dev.jishu.agent.core.BodyLimit.read(it, 2 * 1024 * 1024).text
                }.orEmpty()
            }
        } catch (e: Exception) {
            return@withContext "搜索请求失败：${e.message ?: "网络错误"}。可换 endpoint、用 http_request，或稍后重试。"
        }

        val results = parseResults(body, maxResults)
        if (results.isEmpty()) {
            val (_, text) = WebFetchTool.htmlToText(body)
            val head = text.take(1500).ifBlank { body.take(1500) }
            return@withContext "未能从搜索结果解析出结构化条目（搜索引擎可能改版或触发验证码）。\n页面纯文本片段：\n$head\n\n建议：换 endpoint、用 web_fetch 直接抓已知网址，或让用户协助搜索。"
        }

        val sb = StringBuilder()
        sb.append("搜索「$query」找到 ${results.size} 条结果：\n")
        results.forEachIndexed { i, r ->
            sb.append("\n${i + 1}. ${r.title}")
            sb.append("\n   链接: ${r.url}")
            if (r.snippet.isNotBlank()) sb.append("\n   摘要: ${r.snippet}")
        }
        sb.append("\n\n需要详情可用 web_fetch 抓对应链接；摘要由搜索引擎生成，关键结论请核实原文。")
        sb.toString()
    }

    private data class Hit(val title: String, val url: String, val snippet: String)

    companion object {
        private const val DEFAULT_ENDPOINT = "https://html.duckduckgo.com/html/?q={q}"
        private const val UA =
            "Mozilla/5.0 (Linux; Android 15; Pixel) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/124.0.0.0 Mobile Safari/537.36"

        private val RESULT_A = Regex(
            """<a[^>]*class="[^"]*result__a[^"]*"[^>]*href="([^"]*)"[^>]*>(.*?)</a>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )
        private val RESULT_SNIPPET = Regex(
            """class="[^"]*result__snippet[^"]*"[^>]*>(.*?)</(?:a|div)>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )
        private val UDDG = Regex("""[?&]uddg=([^&]+)""")

        private fun stripTags(s: String): String =
            s.replace(Regex("<[^>]+>"), " ")
                .replace("&nbsp;", " ").replace("&amp;", "&")
                .replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&#39;", "'")
                .replace(Regex("\\s+"), " ").trim()

        private fun realUrl(href: String): String {
            val h = href.trim()
            val m = UDDG.find(h)
            if (m != null) {
                val enc = m.groupValues[1]
                return safe("url.decode", enc) { java.net.URLDecoder.decode(enc, "UTF-8") }
            }
            if (h.startsWith("http")) return h
            if (h.startsWith("//")) return "https:$h"
            return h
        }

        private fun parseResults(html: String, max: Int): List<Hit> {
            val snippets = RESULT_SNIPPET.findAll(html).map { stripTags(it.groupValues[1]) }.toList()
            val out = ArrayList<Hit>()
            RESULT_A.findAll(html).forEachIndexed { i, m ->
                if (out.size >= max) return@forEachIndexed
                val url = realUrl(m.groupValues[1])
                val title = stripTags(m.groupValues[2])
                if (url.isBlank() || title.isBlank()) return@forEachIndexed
                out.add(Hit(title, url, snippets.getOrNull(i).orEmpty()))
            }
            return out
        }
    }
}
