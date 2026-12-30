package dev.jishu.agent.tools

/**
 * 网络工具的目标地址守卫（纯 JVM，可单测）。
 *
 * 为什么需要：`web_fetch` / `http_request` 是模型能自己发起的唯一网络出口。
 * 提示注入可以让模型去抓 `http://127.0.0.1:9222/json`（Chrome DevTools）、
 * `http://127.0.0.1:5555`（adb）、`http://169.254.169.254/...`（云元数据）
 * 或局域网里的路由器管理页 —— 那些服务默认信任「来自本机的请求」，
 * 让模型代为访问等于绕过了它们的鉴权，而且返回内容还会被当上下文读进去。
 *
 * 口径：
 *  - 回环 / 链路本地 / 私网段：默认**拒绝**；
 *  - 用户可以显式打开「允许访问本机与局域网」（[Prefs.allowLocalNet]）——
 *    自己有本机服务要调、或自建 NAS 接口时确实用得上；
 *  - 主机名字面量判据，不做 DNS 解析：解析结果可能变化（DNS 重绑定），
 *    解析一次也挡不住；字面量至少拦住「直接写 IP/名字」的那条路。
 *  - `.local` / 无点号主机名（mDNS / 局域网短名）按私网处理。
 */
object UrlGuard {

    /** 判定结果。 */
    enum class Verdict {
        /** 公网地址，放行 */
        ALLOW,
        /** 本机 / 局域网 / 链路本地 —— 需要用户明确允许才放行 */
        LOCAL,
        /** 不是合法的 http(s) 地址 */
        BAD_SCHEME,
    }

    fun verdict(url: String): Verdict {
        val u = runCatching { okhttp3.HttpUrl.Companion.run { url.toHttpUrlOrNull() } }.getOrNull()
            ?: return Verdict.BAD_SCHEME
        if (!u.scheme.equals("http", true) && !u.scheme.equals("https", true)) return Verdict.BAD_SCHEME
        return if (isLocalHost(u.host)) Verdict.LOCAL else Verdict.ALLOW
    }

    /** 这个 host 是不是本机 / 内网 / 链路本地 / 局域网短名。 */
    fun isLocalHost(rawHost: String): Boolean {
        val host = rawHost.lowercase().trim().trimEnd('.')
        if (host.isEmpty()) return true
        if (host == "localhost" || host == "::1" || host == "0:0:0:0:0:0:0:1") return true
        if (host.endsWith(".local") || host.endsWith(".localhost")) return true
        // IPv6 字面量（带方括号或裸写）
        val v6 = host.removePrefix("[").removeSuffix("]")
        if (v6.contains(':')) {
            if (v6 == "::1" || v6 == "::") return true
            // fc00::/7 唯一本地地址、fe80::/10 链路本地
            val first = v6.substringBefore(':')
            if (first.length in 2..4) {
                val w = first.toIntOrNull(16) ?: -1
                if (w in 0xfc00..0xfdff || w in 0xfe80..0xfebf) return true
            }
            return false
        }
        // IPv4 字面量
        val parts = host.split('.')
        if (parts.size == 4 && parts.all { it.isNotEmpty() && it.all(Char::isDigit) && it.toInt() <= 255 }) {
            val a = parts[0].toInt()
            val b = parts[1].toInt()
            if (a == 127) return true              // 回环
            if (a == 0) return true                // 0.0.0.0/8
            if (a == 10) return true               // 私网
            if (a == 169 && b == 254) return true  // 链路本地（含云元数据）
            if (a == 192 && b == 168) return true  // 私网
            if (a == 172 && b in 16..31) return true
            if (a == 100 && b in 64..127) return true // CGNAT 100.64/10，运营商内网也常被当内网用
            return false
        }
        // 无点号 = 局域网短名（mynas、buildbox）；有点号但不是 IP = 公网域名
        return !host.contains('.')
    }

    /**
     * 工具入口用的检查：不通过就抛 [ToolError]，错误文案直接告诉模型该怎么办
     * （模型看不懂「被拒绝」，看得懂「这个地址属于内网，需要用户在设置里打开开关」）。
     */
    fun checkOrThrow(url: String, allowLocal: Boolean) {
        when (verdict(url)) {
            Verdict.ALLOW -> return
            Verdict.BAD_SCHEME ->
                throw ToolError("url 必须是合法的 http(s) 地址，收到的是：$url")
            Verdict.LOCAL -> {
                if (allowLocal) return
                throw ToolError(
                    "拒绝访问本机/局域网地址（$url）：这类地址指向的是本机或内网服务，" +
                        "默认不允许模型访问。确实需要的话，请用户在「设置 → 网络」里打开" +
                        "「允许访问本机与局域网」后重试；公网地址不受此限制。"
                )
            }
        }
    }

    /**
     * 带重定向守卫的客户端。
     *
     * 为什么光在入口 checkOrThrow 不够：那只检查模型给的**初始 URL**。
     * OkHttp 默认 followRedirects=true，`https://attacker.example/r` 回一个
     * `Location: http://127.0.0.1:9222/json` 就直接打到本机 DevTools 了 ——
     * 判了一次入口，真正的请求却落在被禁的内网地址上。
     *
     * 这里加一个 network interceptor：**每一次**真的发出去的请求（含重定向后的每一跳）
     * 都过一次地址判定，不合格就抛 IOException 中断整条链。
     * 用 network interceptor 而不是 application interceptor：后者只跑一次（重定向前），
     * 重定向后的新请求不经过它。
     *
     * 允许本地时直接返回原 client —— 那时没有守卫的必要。
     */
    fun guardedClient(base: okhttp3.OkHttpClient, allowLocal: Boolean): okhttp3.OkHttpClient {
        if (allowLocal) return base
        return base.newBuilder()
            .addNetworkInterceptor { chain ->
                val u = chain.request().url
                val v = verdict(u.toString())
                if (v != Verdict.ALLOW) {
                    // 可能是初始地址，也可能是重定向后的跳转地址：文案都盖上
                    // （入口 checkOrThrow 已经拦过初始地址，所以走到这里基本就是重定向）
                    throw java.io.IOException(
                        "目标地址被拒绝：${u.host} 属于本机/局域网地址（可能由重定向跳转而来）"
                    )
                }
                chain.proceed(chain.request())
            }
            .build()
    }
}
