package dev.jishu.agent.core

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.charset.Charset

/**
 * 有上限地读一个输入流（HTTP 响应体用）。纯 JVM，可单测。
 *
 * 为什么需要：`web_fetch` / `http_request` 原来先 `resp.body.string()` 把**整个**
 * 响应读进内存、再按 `max_chars` 截断。响应多大由对方决定 —— 一个 500MB 的流
 * （或者一个 chunked 无长度的无限流）会在几秒内把堆撑爆，App 直接 OOM 闪退。
 * 提示注入也能靠「让模型去抓一个超大 URL」制造这个结果。
 *
 * 口径：读到 [maxBytes] 就停（多读 1 字节只为判断「还有没有更多」），
 * 返回文本 + 是否截断 + 实际读到多少字节。**读不完的字节不留在内存里**。
 *
 * 解码：按 UTF-8 解码；截断点可能落在多字节字符中间，转出来的尾巴会有
 * 一个替换符号（），可接受 —— 反正后面还要按 max_chars 再裁一次，
 * 且我们会在文本末尾显式标注「响应过大已截断」。
 */
object BodyLimit {

    /** 默认硬上限：4MB。网页 / JSON 接口够用，再大就不是「看一眼」的场景了。 */
    const val DEFAULT_MAX_BYTES = 4 * 1024 * 1024

    data class Result(
        /** 解出来的文本（可能被截断） */
        val text: String,
        /** true = 原响应比 maxBytes 大，后面的内容没读 */
        val truncated: Boolean,
        /** 实际读了入多少字节 */
        val bytesRead: Int,
    )

    fun read(
        input: InputStream,
        maxBytes: Int = DEFAULT_MAX_BYTES,
        charset: Charset = Charsets.UTF_8,
    ): Result {
        val cap = maxBytes.coerceAtLeast(1)
        val out = ByteArrayOutputStream()
        val buf = ByteArray(32 * 1024)
        var total = 0
        var truncated = false
        while (true) {
            // 留 1 字节余量来探测「还有没有更多」：能读满 cap+1 才说明真被截断了
            val want = minOf(buf.size, cap + 1 - total)
            if (want <= 0) { truncated = true; break }
            val n = input.read(buf, 0, want)
            if (n < 0) break
            if (n == 0) continue
            val keep = minOf(n, cap - total)
            if (keep > 0) out.write(buf, 0, keep)
            total += n
            if (total > cap) { truncated = true; break }
        }
        val bytes = out.toByteArray()
        return Result(String(bytes, charset), truncated, bytes.size)
    }

    /**
     * okhttp 响应体的便捷读法（见 [read]）。
     *
     * 用来替掉散落各处的 `resp.body?.string()` —— 那种写法把**整份**响应读进内存，
     * 对方给多大就吃多大。这些调用点（余额查询、更新检查、媒体生成、模型列表、
     * MCP）响应通常都很小，但「对方返回多大」不由我们决定，同一段提示注入能驱动的
     * 网络出口，就该守同一套上限。
     */
    fun readResponse(resp: okhttp3.Response, maxBytes: Int = DEFAULT_MAX_BYTES): Result {
        val src = resp.body?.byteStream() ?: return Result("", false, 0)
        return src.use { read(it, maxBytes) }
    }
}
