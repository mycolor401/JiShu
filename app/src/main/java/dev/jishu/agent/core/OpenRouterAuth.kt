package dev.jishu.agent.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.net.InetAddress
import java.net.ServerSocket

/**
 * OpenRouter 官方 OAuth 登录（PKCE），给第三方应用用的正规通道。
 *
 * 依据官方文档（openrouter.ai/docs，2026-12 核对）：
 * - 授权页 https://openrouter.ai/auth，参数 callback_url + code_challenge(S256)；
 *   localhost 回调支持任意端口；可选 state 原样带回、key_label 给新建的 Key 起名；
 * - 回调带 ?code=，拿 code + code_verifier POST /api/v1/auth/keys 换 Key；
 * - 无需注册应用、无 client secret，安全性靠 PKCE + loopback + state。
 *
 * 与 ChatGPT 订阅登录的本质区别：换回来的是一把**用户自己的普通 API Key**
 * （在 OpenRouter 控制台可见、可删、走用户自己的余额），不是订阅凭据。
 * 所以它按普通档案 apiKey 存（SecretStore 加密落盘、进备份与其它 Key 一致），
 * 不需要 ChatGptAuth 那套账号表/刷新/撤销。
 */
object OpenRouterAuth {

    const val BASE_URL = "https://openrouter.ai/api/v1"
    const val AUTH_URL = "https://openrouter.ai/auth"
    const val KEYS_URL = "$BASE_URL/auth/keys"
    const val CALLBACK_PATH = "/auth/callback"
    private const val LOGIN_TIMEOUT_MS: Long = 300_000L

    /** 登录失败时给用户看的一句话。message 必须能直接显示，不含 Key/code。 */
    class AuthException(message: String) : Exception(message)

    /**
     * 拼授权 URL。key_label 让用户在 OpenRouter 控制台一眼认出这把 Key 是机枢建的，
     * 不想用了能精准删掉这一把，不误伤其它 Key。
     */
    internal fun buildAuthorizeUrl(callbackUrl: String, challenge: String, state: String): String =
        AUTH_URL +
            "?callback_url=" + ChatGptAuth.formEncode(callbackUrl) +
            "&code_challenge=" + ChatGptAuth.formEncode(challenge) +
            "&code_challenge_method=S256" +
            "&state=" + ChatGptAuth.formEncode(state) +
            "&key_label=" + ChatGptAuth.formEncode("机枢")

    /**
     * 走完整登录：起 loopback 监听 → 打开系统浏览器 → 等回调 → 换 Key。
     * @param openBrowser 由 UI 层用系统浏览器打开 URL，返回是否打开成功
     * @return 用户账号下新建的 API Key，调用方负责存进模型档案
     */
    suspend fun signIn(openBrowser: (String) -> Boolean): String = withContext(Dispatchers.IO) {
        val state = ChatGptAuth.randomToken()
        val verifier = ChatGptAuth.newCodeVerifier()

        // loopback 监听：随机空闲端口，只绑 127.0.0.1。官方支持任意 localhost 端口。
        val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        // 取消时关监听让 accept 抛错退出，原理见 ChatGptAuth.signIn 同处注释。
        val cancelWatcher = launch {
            try {
                awaitCancellation()
            } finally {
                runCatching { server.close() }
            }
        }
        try {
            server.soTimeout = LOGIN_TIMEOUT_MS.toInt()
            val callbackUrl = "http://127.0.0.1:${server.localPort}$CALLBACK_PATH"
            val opened = openBrowser(
                buildAuthorizeUrl(callbackUrl, ChatGptAuth.codeChallenge(verifier), state),
            )
            if (!opened) {
                throw AuthException("没能打开浏览器，请确认设备装有浏览器后重试")
            }
            // 校验口径：带 code 的回调必须 state 对得上（对不上当伪造丢弃继续等）；
            // 用户在授权页点拒绝时官方回调不带 code 也不回传 state，
            // 这种「空回调」放行出来报取消，不能误报成校验失败。
            val callback = ChatGptAuth.awaitCallback(server, CALLBACK_PATH, LOGIN_TIMEOUT_MS) { cb ->
                val hasCode = !cb["code"].isNullOrBlank()
                !hasCode || ChatGptAuth.stateMatches(state, cb["state"])
            }
            if (callback["code"].isNullOrBlank()) {
                throw AuthException("你取消了授权，机枢没有拿到 API Key")
            }
            val code = callback["code"]?.takeIf { it.isNotBlank() }
                ?: throw AuthException("登录失败：回调里没有授权码，请重试")
            exchangeCode(code, verifier)
        } catch (e: java.net.SocketTimeoutException) {
            throw AuthException("等待浏览器授权超时，请重新点登录")
        } catch (e: AuthException) {
            throw e
        } catch (e: ChatGptAuth.AuthException) {
            // awaitCallback 超时抛的是 ChatGptAuth 的异常类型，翻译成本类的，UI 只认一种
            throw AuthException(e.message ?: "登录失败，请重试")
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException ||
                !currentCoroutineContext().isActive
            ) throw kotlinx.coroutines.CancellationException("sign-in cancelled")
            throw AuthException("登录失败：${e.message ?: e.javaClass.simpleName}")
        } finally {
            cancelWatcher.cancel()
            runCatching { server.close() }
        }
    }

    /** code 换 Key。失败只带状态码，不回显响应体（防 Key 混进界面/日志）。 */
    private fun exchangeCode(code: String, verifier: String): String {
        val body = JSONObject()
            .put("code", code)
            .put("code_verifier", verifier)
            .put("code_challenge_method", "S256")
            .toString()
        val req = Request.Builder().url(KEYS_URL)
            .addHeader("Content-Type", "application/json")
            .addHeader("Accept", "application/json")
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()
        Http.shortCall.newCall(req).execute().use { r ->
            val text = BodyLimit.readResponse(r).text
            if (!r.isSuccessful) {
                throw AuthException("登录失败（HTTP ${r.code}），请重试")
            }
            val key = runCatching { JSONObject(text).optString("key") }.getOrDefault("")
            if (key.isBlank()) throw AuthException("登录失败：服务端没返回 API Key，请重试")
            return key
        }
    }
}
