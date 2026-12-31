package dev.jishu.agent.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigInteger
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.RSAPublicKeySpec
import java.util.Base64
import java.util.UUID

/**
 * Sign in with ChatGPT（SIWC）官方订阅登录，面向开源/本地应用的 token-sharing 流程。
 *
 * 依据官方文档 developers.openai.com/siwc/token-sharing-open-source（2026-09 起开放）：
 * - 首次登录用 client_id=dynamic_agent_client 动态注册，回调返回专属 oaiapp_ client_id 保存复用；
 * - OAuth 授权码 + PKCE S256，系统浏览器打开 auth.openai.com，回调走 127.0.0.1 loopback（端口可变）；
 * - scope 含 chatgpt.tokens.use.direct 才授权用套餐额度，access token 直接 Bearer 调
 *   https://api.openai.com/v1/responses（见 llm/OpenAiClient 的订阅分支）；
 * - 无 client secret，这是 public client，安全性靠 PKCE + loopback + state/nonce。
 *
 * 明确不做的事：不用旧 chatgpt.com/backend-api/codex 私有端点，不冒充 Codex 的 originator，
 * 不把 token 写进日志/备份/URL（id_token_hint 只发给官方授权端点，且不落日志）。
 *
 * 存储：全部账号记录打成一份 JSON，经 [SecretStore]（Keystore AES-GCM）加密后存 Prefs。
 * 与 apiKey 不同，token 加密失败时**拒绝保存**而不是退回明文——refresh token 明文落盘
 * 等于把 30 天的账号续期权交给任何能读到 prefs 文件的人。
 */
object ChatGptAuth {

    const val AUTH_BASE = "https://auth.openai.com"
    const val AUTHORIZE_URL = "$AUTH_BASE/api/accounts/authorize"
    const val TOKEN_URL = "$AUTH_BASE/api/accounts/oauth/token"
    const val DISCOVERY_URL = "$AUTH_BASE/.well-known/openid-configuration"
    const val ISSUER = AUTH_BASE
    const val RESOURCE = "https://api.openai.com/v1"
    const val DYNAMIC_CLIENT_ID = "dynamic_agent_client"
    const val AGENT_NAME_HINT = "机枢"
    const val PLAN_SCOPE = "chatgpt.tokens.use.direct"
    const val SCOPES = "openid profile email offline_access resource.invoke $PLAN_SCOPE"
    const val CALLBACK_PATH = "/auth/callback"

    /**
     * 登录/刷新失败时给用户看的一句话。message 必须能直接显示，不含 token。
     * [networkFailure] 区分「刷新通道网络故障」与「凭据失效」：
     * 前者可切备用档案，后者切了也解决不了账号问题。
     */
    class AuthException(
        message: String,
        val networkFailure: Boolean = false,
    ) : Exception(message)

    /**
     * 一个已注册的 ChatGPT 账号。client_id 与已验证的 sub 绑定，两个账号邮箱相同也分开存。
     * 登出后只清 token、保留映射（clientId/subject/email），下次登录复用同一注册，不新建 client。
     */
    data class Account(
        val id: String,
        val clientId: String,
        val subject: String,
        val email: String = "",
        val name: String = "",
        val accessToken: String = "",
        val refreshToken: String = "",
        val idToken: String = "",
        val scopes: List<String> = emptyList(),
        val expiresAtMs: Long = 0L,
    ) {
        /** 是否已授权用套餐额度。有效 id_token 本身不等于授权，必须看 granted scope。 */
        val planEnabled: Boolean get() = PLAN_SCOPE in scopes
        /** token 是否还在（登出/被撤销后为 false，界面显示「重新登录」）。 */
        val signedIn: Boolean get() = refreshToken.isNotBlank() || accessToken.isNotBlank()
        /** 界面上的账号名：优先邮箱，其次昵称，最后用 client 后缀区分同名账号。 */
        val label: String
            get() = email.ifBlank { name }.ifBlank { "ChatGPT 账号 ${clientId.takeLast(6)}" }
    }

    /* ---------------- 纯逻辑（可单测，不碰 org.json / Android） ---------------- */

    private val secureRandom = SecureRandom()

    /** base64url 无填充，PKCE / state / nonce 共用。 */
    internal fun b64url(bytes: ByteArray): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    internal fun randomToken(byteCount: Int = 32): String =
        b64url(ByteArray(byteCount).also { secureRandom.nextBytes(it) })

    /** PKCE verifier：43~128 字符的 base64url。32 字节随机数编码后正好 43 字符。 */
    internal fun newCodeVerifier(): String = randomToken(32)

    /** S256 challenge = base64url(SHA-256(verifier 的 ASCII 字节))。 */
    internal fun codeChallenge(verifier: String): String =
        b64url(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))

    internal fun formEncode(v: String): String = URLEncoder.encode(v, "UTF-8")

    /**
     * 拼授权 URL。参数集合严格按官方文档：
     * - 新注册：client_id=dynamic_agent_client + agent_name_hint；
     * - 重新授权：已保存的 issued client_id，不带 agent_name_hint，可带 id_token_hint / login_hint；
     * - ext_agent_host_id 两种情况都带（同一台设备恒定）。
     * [promptConsent] 只在用户明确点「启用套餐额度」时传 true（官方要求不要每次登录都强制同意）。
     */
    internal fun buildAuthorizeUrl(
        clientId: String,
        hostId: String,
        redirectUri: String,
        state: String,
        nonce: String,
        challenge: String,
        idTokenHint: String = "",
        loginHint: String = "",
        promptConsent: Boolean = false,
    ): String {
        val params = linkedMapOf(
            "client_id" to clientId,
            "response_type" to "code",
            "redirect_uri" to redirectUri,
            "scope" to SCOPES,
            "resource" to RESOURCE,
            "state" to state,
            "nonce" to nonce,
            "code_challenge_method" to "S256",
            "code_challenge" to challenge,
            "ext_agent_host_id" to hostId,
        )
        if (clientId == DYNAMIC_CLIENT_ID) params["agent_name_hint"] = AGENT_NAME_HINT
        if (idTokenHint.isNotBlank()) params["id_token_hint"] = idTokenHint
        if (loginHint.isNotBlank()) params["login_hint"] = loginHint
        if (promptConsent) params["prompt"] = "consent"
        return AUTHORIZE_URL + "?" + params.entries.joinToString("&") {
            "${it.key}=${formEncode(it.value)}"
        }
    }

    /** 解析回调 query（`a=1&b=2`），值做 URL 解码。重复键取第一个。 */
    internal fun parseQuery(query: String): Map<String, String> =
        query.split('&').filter { it.isNotBlank() }.fold(linkedMapOf()) { acc, pair ->
            val k = pair.substringBefore('=')
            val v = pair.substringAfter('=', "")
            if (k.isNotBlank() && k !in acc) {
                acc[URLDecoder.decode(k, "UTF-8")] = URLDecoder.decode(v, "UTF-8")
            }
            acc
        }

    /** state 比较走常量时间，避免时序侧信道（本机 loopback 风险低，但一行代码的事）。 */
    internal fun stateMatches(expected: String, actual: String?): Boolean =
        actual != null && MessageDigest.isEqual(
            expected.toByteArray(Charsets.UTF_8),
            actual.toByteArray(Charsets.UTF_8),
        )

    /** JWT 三段拆分并解出 header/payload 的原始 JSON 文本；格式不对返回 null。 */
    internal fun splitJwt(jwt: String): Triple<String, String, ByteArray>? {
        val parts = jwt.split('.')
        if (parts.size != 3) return null
        return runCatching {
            val dec = Base64.getUrlDecoder()
            Triple(
                String(dec.decode(parts[0]), Charsets.UTF_8),
                String(dec.decode(parts[1]), Charsets.UTF_8),
                dec.decode(parts[2]),
            )
        }.getOrNull()
    }

    /**
     * RS256 验签：用 JWKS 里的 (n, e) 重建 RSA 公钥，验 `header.payload` 的签名。
     * 手写而不是引 JOSE 库：离线环境加不了依赖，且这里只需要一种算法。
     * alg 必须由调用方先确认是 RS256——绝不按 token 自己声明的 alg 选验法（none/HS256 混淆攻击）。
     */
    internal fun verifyRs256(signingInput: String, signature: ByteArray, modulusB64: String, exponentB64: String): Boolean =
        runCatching {
            val dec = Base64.getUrlDecoder()
            val spec = RSAPublicKeySpec(
                BigInteger(1, dec.decode(modulusB64)),
                BigInteger(1, dec.decode(exponentB64)),
            )
            val key = KeyFactory.getInstance("RSA").generatePublic(spec)
            Signature.getInstance("SHA256withRSA").apply {
                initVerify(key)
                update(signingInput.toByteArray(Charsets.US_ASCII))
            }.verify(signature)
        }.getOrDefault(false)

    /**
     * ID token 的 claims 校验（签名之外的部分），纯函数可单测。
     * @param audValues aud 可能是字符串也可能是数组，调用方统一成列表传入
     * @return null = 通过；非 null = 给用户看的失败原因
     */
    internal fun validateIdClaims(
        iss: String,
        audValues: List<String>,
        expSec: Long,
        nonceClaim: String,
        subject: String,
        expectedClientId: String,
        expectedNonce: String,
        nowSec: Long,
    ): String? = when {
        iss != ISSUER -> "登录校验失败：签发方不匹配"
        expectedClientId !in audValues -> "登录校验失败：令牌不是发给本应用的"
        // 60 秒时钟偏移容忍：手机时间不准时不该把刚发的 token 判过期
        expSec <= nowSec - 60 -> "登录校验失败：令牌已过期，请重试"
        nonceClaim != expectedNonce -> "登录校验失败：nonce 不匹配，请重试"
        subject.isBlank() -> "登录校验失败：令牌缺少账号标识"
        else -> null
    }

    /** refresh 失败里哪些是「token 已死、必须重新登录」，哪些只是临时故障。 */
    internal fun isTerminalRefreshError(errorCode: String): Boolean = errorCode in setOf(
        "invalid_grant", "invalid_refresh_token", "token_expired",
        "refresh_token_expired", "refresh_token_invalidated", "refresh_token_reused",
    )

    /* ---------------- 存储 ---------------- */

    /**
     * 刷新/登录/登出的全局串行锁。refresh token 每次刷新都轮换，
     * 两个并发刷新拿同一个旧 token 去换，后到的那个会被判 reused 而整条会话作废——必须单飞。
     */
    private val mutex = Mutex()

    /** 本机 host id：首次生成 urn:uuid 并持久化，之后恒定（重启/重登不换）。 */
    fun hostId(prefs: Prefs): String {
        prefs.chatGptHostId.takeIf { it.isNotBlank() }?.let { return it }
        val id = "urn:uuid:" + UUID.randomUUID().toString()
        prefs.chatGptHostId = id
        return id
    }

    /** 读全部账号。密文解不开（换机恢复/Keystore 被清）时返回空表，界面引导重新登录。 */
    fun accounts(prefs: Prefs): List<Account> {
        val raw = prefs.chatGptAccountsSealed
        if (raw.isBlank()) return emptyList()
        val plain = SecretStore.open(raw)
        if (plain.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(plain)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                Account(
                    id = o.optString("id"),
                    clientId = o.optString("clientId"),
                    subject = o.optString("subject"),
                    email = o.optString("email"),
                    name = o.optString("name"),
                    accessToken = o.optString("accessToken"),
                    refreshToken = o.optString("refreshToken"),
                    idToken = o.optString("idToken"),
                    scopes = o.optJSONArray("scopes")?.let { s ->
                        (0 until s.length()).map { s.optString(it) }
                    } ?: emptyList(),
                    expiresAtMs = o.optLong("expiresAtMs", 0L),
                ).takeIf { it.id.isNotBlank() && it.clientId.isNotBlank() }
            }
        }.getOrDefault(emptyList())
    }

    fun account(prefs: Prefs, accountId: String): Account? =
        accounts(prefs).firstOrNull { it.id == accountId }

    /**
     * 整表加密落盘。加密失败（seal 退回明文）直接抛错拒绝保存，
     * 绝不让 refresh token 以明文进 prefs 文件。
     */
    private fun saveAccounts(prefs: Prefs, list: List<Account>) {
        val arr = JSONArray()
        list.forEach { a ->
            arr.put(JSONObject().apply {
                put("id", a.id)
                put("clientId", a.clientId)
                put("subject", a.subject)
                put("email", a.email)
                put("name", a.name)
                put("accessToken", a.accessToken)
                put("refreshToken", a.refreshToken)
                put("idToken", a.idToken)
                put("scopes", JSONArray(a.scopes))
                put("expiresAtMs", a.expiresAtMs)
            })
        }
        val sealed = SecretStore.seal(arr.toString())
        if (!SecretStore.isSealed(sealed)) {
            throw AuthException("本机安全存储不可用，无法安全保存登录凭据，已取消保存")
        }
        prefs.chatGptAccountsSealed = sealed
    }

    private fun upsert(prefs: Prefs, account: Account) {
        val list = accounts(prefs).toMutableList()
        val i = list.indexOfFirst { it.id == account.id }
        if (i >= 0) list[i] = account else list.add(account)
        saveAccounts(prefs, list)
    }

    /* ---------------- 网络小工具 ---------------- */

    private val http get() = Http.shortCall

    /** POST 表单，返回 (状态码, 响应体)。网络异常向上抛，由调用方翻译。 */
    private fun postForm(url: String, fields: Map<String, String>): Pair<Int, String> {
        val body = FormBody.Builder().apply { fields.forEach { (k, v) -> add(k, v) } }.build()
        val req = Request.Builder().url(url).post(body)
            .addHeader("Accept", "application/json").build()
        http.newCall(req).execute().use { r ->
            return r.code to BodyLimit.readResponse(r).text
        }
    }

    private fun getJson(url: String): JSONObject {
        val req = Request.Builder().url(url).get()
            .addHeader("Accept", "application/json").build()
        http.newCall(req).execute().use { r ->
            val text = BodyLimit.readResponse(r).text
            if (!r.isSuccessful) throw AuthException("请求 OpenAI 失败（HTTP ${r.code}），请稍后重试")
            return JSONObject(text)
        }
    }

    /** discovery 文档缓存：jwks_uri / revocation_endpoint 只认官方发现文档，不写死猜测路径。 */
    @Volatile
    private var discoveryCache: JSONObject? = null

    private fun discovery(): JSONObject {
        discoveryCache?.let { return it }
        val doc = getJson(DISCOVERY_URL)
        // 发现文档的 issuer 必须与预期一致，否则说明被劫持/配错，宁可失败
        if (doc.optString("issuer") != ISSUER) throw AuthException("登录服务校验失败，请稍后重试")
        discoveryCache = doc
        return doc
    }

    /** 拉 JWKS 并按 kid 找 RSA 公钥参数；kid 不在缓存里时强制刷新一次（密钥轮换）。 */
    @Volatile
    private var jwksCache: JSONObject? = null

    private fun rsaKeyFor(kid: String): Pair<String, String>? {
        fun find(doc: JSONObject?): Pair<String, String>? {
            val keys = doc?.optJSONArray("keys") ?: return null
            for (i in 0 until keys.length()) {
                val k = keys.optJSONObject(i) ?: continue
                if (k.optString("kid") == kid && k.optString("kty") == "RSA") {
                    val n = k.optString("n")
                    val e = k.optString("e")
                    if (n.isNotBlank() && e.isNotBlank()) return n to e
                }
            }
            return null
        }
        find(jwksCache)?.let { return it }
        val jwksUri = discovery().optString("jwks_uri")
            .takeIf { it.startsWith("https://") }
            ?: throw AuthException("登录服务校验失败，请稍后重试")
        val fresh = getJson(jwksUri)
        jwksCache = fresh
        return find(fresh)
    }

    /**
     * 完整验证 ID token：alg=RS256、JWKS 验签、iss/aud/exp/nonce/sub。
     * @return 验证通过的 claims（sub/email/name）
     */
    private fun verifyIdToken(idToken: String, clientId: String, nonce: String): JSONObject {
        val (headerJson, payloadJson, signature) = splitJwt(idToken)
            ?: throw AuthException("登录校验失败：令牌格式不对")
        val header = runCatching { JSONObject(headerJson) }.getOrNull()
            ?: throw AuthException("登录校验失败：令牌格式不对")
        // alg 只认 RS256，绝不跟随 token 自称的算法
        if (header.optString("alg") != "RS256") throw AuthException("登录校验失败：令牌算法不受支持")
        val kid = header.optString("kid")
        val (n, e) = rsaKeyFor(kid) ?: throw AuthException("登录校验失败：找不到验签公钥，请重试")
        val signingInput = idToken.substringBeforeLast('.')
        if (!verifyRs256(signingInput, signature, n, e)) {
            throw AuthException("登录校验失败：签名验证不通过")
        }
        val claims = runCatching { JSONObject(payloadJson) }.getOrNull()
            ?: throw AuthException("登录校验失败：令牌格式不对")
        val audValues = when {
            claims.optJSONArray("aud") != null -> {
                val a = claims.optJSONArray("aud")!!
                (0 until a.length()).map { a.optString(it) }
            }
            else -> listOf(claims.optString("aud"))
        }
        validateIdClaims(
            iss = claims.optString("iss"),
            audValues = audValues,
            expSec = claims.optLong("exp", 0L),
            nonceClaim = claims.optString("nonce"),
            subject = claims.optString("sub"),
            expectedClientId = clientId,
            expectedNonce = nonce,
            nowSec = System.currentTimeMillis() / 1000,
        )?.let { throw AuthException(it) }
        return claims
    }

    /* ---------------- 登录 ---------------- */

    /**
     * 走完整登录：起 loopback 监听 → 打开系统浏览器 → 等回调 → 换 token → 验 ID token → 落盘。
     *
     * @param existingAccountId 重新授权某个已保存账号时传其 id；null = 注册新账号
     * @param promptConsent 用户明确点「启用套餐额度」时 true，普通登录不要强制同意
     * @param openBrowser 由 UI 层用系统浏览器打开 URL（不在这里依赖 Context）
     *
     * 新登录在验证完成前不触碰任何已保存账号；验证失败直接抛错，旧账号原样保留。
     */
    suspend fun signIn(
        prefs: Prefs,
        existingAccountId: String?,
        promptConsent: Boolean = false,
        openBrowser: (String) -> Unit,
    ): Account = withContext(Dispatchers.IO) {
        val existing = existingAccountId?.let { account(prefs, it) }
        if (existingAccountId != null && existing == null) {
            throw AuthException("这个账号记录已不存在，请重新添加账号")
        }
        val hostId = hostId(prefs)
        val state = randomToken()
        val nonce = randomToken()
        val verifier = newCodeVerifier()

        // loopback 监听：随机空闲端口，只绑 127.0.0.1，路径固定 /auth/callback（官方要求）
        val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        // 用户在界面点取消时立刻关监听，别让 accept 挂满超时。
        // 公开 API 里没有「取消一开始就回调」的 Job 钩子（invokeOnCompletion 的
        // onCancelling 参数是内部 API，公开版要等 job 彻底完成才触发，而 accept
        // 正阻塞着、job 完不成），所以起一个子协程守着：父协程被取消时它跟着
        // 取消，finally 关掉 ServerSocket 让 accept 抛 SocketException。
        // 正常结束时在下面 finally 里主动 cancel 它，否则 withContext 会等它。
        val cancelWatcher = launch {
            try {
                awaitCancellation()
            } finally {
                runCatching { server.close() }
            }
        }
        try {
            server.soTimeout = LOGIN_TIMEOUT_MS.toInt()
            val redirectUri = "http://127.0.0.1:${server.localPort}$CALLBACK_PATH"
            val url = buildAuthorizeUrl(
                clientId = existing?.clientId ?: DYNAMIC_CLIENT_ID,
                hostId = hostId,
                redirectUri = redirectUri,
                state = state,
                nonce = nonce,
                challenge = codeChallenge(verifier),
                idTokenHint = existing?.idToken ?: "",
                loginHint = existing?.email ?: "",
                promptConsent = promptConsent,
            )
            openBrowser(url)
            val callback = awaitCallback(server, validate = { cb ->
                stateMatches(state, cb["state"])
            })
            // state 先验，error 后处理：state 不对的回调一律当伪造丢弃
            if (!stateMatches(state, callback["state"])) {
                throw AuthException("登录校验失败：回调状态不匹配，请重试")
            }
            callback["error"]?.let { err ->
                throw AuthException(
                    if (err == "access_denied") "你取消了授权，机枢没有拿到任何权限"
                    else "登录失败（$err），请重试"
                )
            }
            val code = callback["code"]?.takeIf { it.isNotBlank() }
                ?: throw AuthException("登录失败：回调里没有授权码，请重试")
            // 新注册回调必须带 issued client_id；重新授权可不带，带了必须与已保存的一致，
            // 不一致说明浏览器里登的是另一个注册，拒绝而不是偷偷换掉账号映射
            val issuedClientId = if (existing == null) {
                callback["client_id"]?.takeIf { it.isNotBlank() && it != DYNAMIC_CLIENT_ID }
                    ?: throw AuthException("注册未完成：服务端没有返回应用标识，请重试")
            } else {
                val cb = callback["client_id"]
                if (!cb.isNullOrBlank() && cb != existing.clientId) {
                    throw AuthException("浏览器里登录的账号与所选账号不一致，已取消")
                }
                existing.clientId
            }

            val (status, text) = postForm(
                TOKEN_URL,
                mapOf(
                    "grant_type" to "authorization_code",
                    "client_id" to issuedClientId,
                    "code" to code,
                    "code_verifier" to verifier,
                    "redirect_uri" to redirectUri,
                    "resource" to RESOURCE,
                ),
            )
            val token = parseTokenResponse(status, text, "登录")
            val claims = verifyIdToken(token.idToken, issuedClientId, nonce)
            val subject = claims.optString("sub")
            // 重新授权必须还是同一个账号，否则不覆盖旧凭据
            if (existing != null && existing.subject.isNotBlank() && subject != existing.subject) {
                throw AuthException("浏览器里登录的账号与所选账号不一致，已取消")
            }
            val account = Account(
                // 同 client+sub 已有记录就复用其 id（档案引用不断），否则新建
                id = existing?.id
                    ?: accounts(prefs).firstOrNull { it.clientId == issuedClientId && it.subject == subject }?.id
                    ?: "cg_" + UUID.randomUUID().toString().take(12),
                clientId = issuedClientId,
                subject = subject,
                email = claims.optString("email").ifBlank { existing?.email ?: "" },
                name = claims.optString("name").ifBlank { existing?.name ?: "" },
                accessToken = token.accessToken,
                refreshToken = token.refreshToken,
                idToken = token.idToken,
                scopes = token.scopes,
                expiresAtMs = token.expiresAtMs,
            )
            mutex.withLock { upsert(prefs, account) }
            account
        } catch (e: java.net.SocketTimeoutException) {
            throw AuthException("等待浏览器授权超时，请重新点登录")
        } catch (e: AuthException) {
            throw e
        } catch (e: Exception) {
            // 取消时监听被上面的 cancelWatcher 关掉，accept 抛 SocketException 而非
            // CancellationException——按协程是否还活着判断，别把用户主动取消报成登录失败
            if (e is kotlinx.coroutines.CancellationException ||
                !currentCoroutineContext().isActive
            ) throw kotlinx.coroutines.CancellationException("sign-in cancelled")
            throw AuthException("登录失败：${e.message ?: e.javaClass.simpleName}")
        } finally {
            cancelWatcher.cancel()
            runCatching { server.close() }
        }
    }

    /**
     * 等 loopback 回调。非回调路径（如 favicon）回 404 继续等，直到超时。
     * internal 是给 OpenRouterAuth 复用的：两家官方 OAuth 都是浏览器 + loopback，
     * 监听/回页逻辑只写一份，路径与超时由调用方传。
     */
    internal fun awaitCallback(
        server: ServerSocket,
        callbackPath: String = CALLBACK_PATH,
        timeoutMs: Long = LOGIN_TIMEOUT_MS,
        validate: (Map<String, String>) -> Boolean = { true },
    ): Map<String, String> {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            val remaining = deadline - System.currentTimeMillis()
            if (remaining <= 0) break
            // 每次 accept 只等剩余时间：固定 soTimeout 会被杂请求反复续命，
            // 实际超时能拖到两倍，界面一直转圈
            server.soTimeout = remaining.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            val socket: Socket = try {
                server.accept()
            } catch (e: java.net.SocketTimeoutException) {
                break
            }
            // 单条连接的读超时/被 reset 只关它自己继续等：浏览器预连接、
            // 端口探测这类杂连接不该杀掉整个登录。server 被取消关闭时
            // accept 已抛错退出，不会走到这里。
            val params = try {
                socket.use { s ->
                    s.soTimeout = 10_000
                    val reader = s.getInputStream().bufferedReader(Charsets.US_ASCII)
                    val requestLine = reader.readLine() ?: return@use null
                    // 读完请求头，避免浏览器因连接重置显示错误页
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                    }
                    val target = requestLine.split(' ').getOrNull(1) ?: ""
                    val path = target.substringBefore('?')
                    if (path != callbackPath) {
                        respondHtml(s, 404, "Not found")
                        return@use null
                    }
                    val parsed = parseQuery(target.substringAfter('?', ""))
                    if (!validate(parsed)) {
                        // 伪造/过期回调（state 对不上）：回 400 丢弃，继续等真回调，
                        // 不能让它终结登录，也不能先回「登录已返回」的成功页
                        respondHtml(s, 400, "Invalid callback")
                        return@use null
                    }
                    respondHtml(
                        s, 200,
                        "<!doctype html><html lang=\"zh\"><head><meta charset=\"utf-8\">" +
                            "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">" +
                            "<title>机枢</title></head><body style=\"font-family:sans-serif;" +
                            "text-align:center;padding:48px 24px\"><h2>登录已返回机枢</h2>" +
                            "<p>可以关闭这个页面，回到机枢继续。</p></body></html>",
                    )
                    parsed
                }
            } catch (e: java.io.IOException) {
                if (server.isClosed) throw e
                null
            }
            if (params != null) return params
        }
        throw AuthException("等待浏览器授权超时，请重新点登录")
    }

    private fun respondHtml(socket: Socket, status: Int, html: String) {
        val body = html.toByteArray(Charsets.UTF_8)
        val reason = when (status) {
            200 -> "OK"
            400 -> "Bad Request"
            else -> "Not Found"
        }
        val head = "HTTP/1.1 $status $reason\r\n" +
            "Content-Type: text/html; charset=utf-8\r\n" +
            "Content-Length: ${body.size}\r\nConnection: close\r\n\r\n"
        runCatching {
            socket.getOutputStream().apply {
                write(head.toByteArray(Charsets.US_ASCII))
                write(body)
                flush()
            }
        }
    }

    private class TokenSet(
        val accessToken: String,
        val refreshToken: String,
        val idToken: String,
        val scopes: List<String>,
        val expiresAtMs: Long,
    )

    /** 解析 token 端点响应。失败时只带 error 码，不回显响应体（防 token 混进日志/界面）。 */
    private fun parseTokenResponse(status: Int, text: String, action: String): TokenSet {
        val obj = runCatching { JSONObject(text) }.getOrNull()
        if (status !in 200..299 || obj == null) {
            val code = obj?.optString("error")?.takeIf { it.isNotBlank() } ?: "http_$status"
            throw AuthException("$action 失败（$code），请重试")
        }
        val access = obj.optString("access_token")
        if (access.isBlank()) throw AuthException("$action 失败：服务端没返回访问令牌")
        val expiresIn = obj.optLong("expires_in", 3600L).coerceIn(60L, 86_400L)
        return TokenSet(
            accessToken = access,
            refreshToken = obj.optString("refresh_token"),
            idToken = obj.optString("id_token"),
            scopes = obj.optString("scope").split(' ').filter { it.isNotBlank() },
            expiresAtMs = System.currentTimeMillis() + expiresIn * 1000,
        )
    }

    /* ---------------- 取 token / 刷新 ---------------- */

    /**
     * 拿一个可用的 access token：临近过期（60 秒内）或 [forceRefresh] 时先刷新。
     * 刷新单飞：并发调用串行化，后到者复查后直接用新 token，不重复轮换。
     * @throws AuthException 需要重新登录 / 未授权套餐额度 / 网络失败，message 可直接显示
     */
    suspend fun accessToken(prefs: Prefs, accountId: String, forceRefresh: Boolean = false): String {
        val first = account(prefs, accountId)
            ?: throw AuthException("ChatGPT 账号记录不存在，请到 设置 → 模型 → ChatGPT 订阅 重新登录")
        if (!first.planEnabled) {
            throw AuthException("这个账号还没有授权机枢使用 ChatGPT 套餐额度，请到 设置 → 模型 → ChatGPT 订阅 点「启用套餐额度」")
        }
        val freshEnough = first.accessToken.isNotBlank() &&
            first.expiresAtMs > System.currentTimeMillis() + REFRESH_SKEW_MS
        if (!forceRefresh && freshEnough) return first.accessToken
        return mutex.withLock {
            // 锁内复查：等锁期间可能已有别的协程刷新完
            val cur = account(prefs, accountId)
                ?: throw AuthException("ChatGPT 账号记录不存在，请到 设置 → 模型 → ChatGPT 订阅 重新登录")
            val stillFresh = cur.accessToken.isNotBlank() &&
                cur.expiresAtMs > System.currentTimeMillis() + REFRESH_SKEW_MS
            if (!forceRefresh && stillFresh) return@withLock cur.accessToken
            // forceRefresh 时若 token 已被别人换过（与进来时不同）且还新鲜，也直接用
            if (forceRefresh && stillFresh && cur.accessToken != first.accessToken) {
                return@withLock cur.accessToken
            }
            refreshLocked(prefs, cur).accessToken
        }
    }

    /** 刷新并原子替换整组 token。调用方必须持有 [mutex]。 */
    private suspend fun refreshLocked(prefs: Prefs, account: Account): Account =
        withContext(Dispatchers.IO) {
            if (account.refreshToken.isBlank()) {
                throw AuthException("ChatGPT 登录已失效，请到 设置 → 模型 → ChatGPT 订阅 重新登录")
            }
            val (status, text) = try {
                postForm(
                    TOKEN_URL,
                    mapOf(
                        "grant_type" to "refresh_token",
                        "client_id" to account.clientId,
                        "refresh_token" to account.refreshToken,
                        "resource" to RESOURCE,
                        // 不带 scope = 保留原授权（官方要求）
                    ),
                )
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                throw AuthException("刷新 ChatGPT 登录失败（网络），请稍后重试", networkFailure = true)
            }
            if (status !in 200..299) {
                val code = runCatching { JSONObject(text).optString("error") }.getOrDefault("")
                if (isTerminalRefreshError(code)) {
                    // token 已死（被撤销/过期/复用）：清掉本地 token 保留映射，引导重新登录。
                    // 临时故障（5xx/断网）绝不清凭据。
                    upsert(
                        prefs,
                        account.copy(accessToken = "", refreshToken = "", idToken = "", scopes = emptyList(), expiresAtMs = 0L),
                    )
                    throw AuthException("ChatGPT 登录已失效（可能已在 ChatGPT 设置中断开），请到 设置 → 模型 → ChatGPT 订阅 重新登录")
                }
                throw AuthException(
                    "刷新 ChatGPT 登录失败（${code.ifBlank { "HTTP $status" }}），请稍后重试",
                    // 429/5xx 是临时故障不是凭据问题，凭据保留且可切备用
                    networkFailure = status == 429 || status in 500..599,
                )
            }
            val token = parseTokenResponse(status, text, "刷新登录")
            val updated = account.copy(
                accessToken = token.accessToken,
                // 官方每次刷新都轮换 refresh token；万一没返回新的，保留旧的而不是把自己登出
                refreshToken = token.refreshToken.ifBlank { account.refreshToken },
                idToken = token.idToken.ifBlank { account.idToken },
                scopes = token.scopes.ifEmpty { account.scopes },
                expiresAtMs = token.expiresAtMs,
            )
            upsert(prefs, updated)
            updated
        }

    /* ---------------- 登出 ---------------- */

    /**
     * 登出：先尝试远程撤销 refresh token（discovery 的 revocation_endpoint），
     * 再清本地 token、保留账号/client 映射供下次登录复用。
     * @return true = 远程撤销已确认；false = 本地已清但远程未确认（界面要如实告知）
     */
    suspend fun signOut(prefs: Prefs, accountId: String): Boolean = mutex.withLock {
        val account = account(prefs, accountId) ?: return@withLock true
        var confirmed = account.refreshToken.isBlank()
        if (!confirmed) {
            confirmed = withContext(Dispatchers.IO) {
                val endpoint = runCatching {
                    discovery().optString("revocation_endpoint").takeIf { it.startsWith("https://") }
                }.getOrNull() ?: return@withContext false
                // 网络失败/5xx 有界重试；200（含 token 本已失效）即确认
                var attempt = 0
                while (attempt < 3) {
                    val ok = runCatching {
                        val (status, _) = postForm(
                            endpoint,
                            mapOf(
                                "token" to account.refreshToken,
                                "token_type_hint" to "refresh_token",
                                "client_id" to account.clientId,
                            ),
                        )
                        status in 200..299
                    }.getOrDefault(false)
                    if (ok) return@withContext true
                    attempt++
                    if (attempt < 3) delay(1000L * attempt)
                }
                false
            }
        }
        upsert(
            prefs,
            account.copy(accessToken = "", refreshToken = "", idToken = "", scopes = emptyList(), expiresAtMs = 0L),
        )
        confirmed
    }

    /** 彻底删除账号记录（连映射一起）。引用它的档案由界面一并处理。 */
    suspend fun removeAccount(prefs: Prefs, accountId: String) {
        mutex.withLock {
            saveAccounts(prefs, accounts(prefs).filterNot { it.id == accountId })
        }
    }

    private const val LOGIN_TIMEOUT_MS: Long = 300_000L
    private const val REFRESH_SKEW_MS = 60_000L
}
