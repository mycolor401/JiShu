package dev.jishu.agent.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.util.Base64

/**
 * SIWC 纯逻辑单测：PKCE、授权 URL、回调解析、ID token 验签与 claims 校验。
 * 网络/loopback/Keystore 部分只能真机验，这里钉住所有能离线钉的。
 */
class ChatGptAuthTest {

    @Test
    fun pkce_rfc7636_vector() {
        // RFC 7636 附录 B 的已知向量
        val verifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"
        assertEquals(
            "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGthstw-cM",
            ChatGptAuth.codeChallenge(verifier),
        )
    }

    @Test
    fun verifier_length_and_charset() {
        repeat(20) {
            val v = ChatGptAuth.newCodeVerifier()
            assertTrue(v.length in 43..128)
            assertTrue(v.all { it.isLetterOrDigit() || it in "-._~" })
        }
    }

    @Test
    fun authorizeUrl_newRegistration() {
        val url = ChatGptAuth.buildAuthorizeUrl(
            clientId = ChatGptAuth.DYNAMIC_CLIENT_ID,
            hostId = "urn:uuid:abc",
            redirectUri = "http://127.0.0.1:1455/auth/callback",
            state = "st", nonce = "no", challenge = "ch",
        )
        assertTrue(url.startsWith("https://auth.openai.com/api/accounts/authorize?"))
        val q = ChatGptAuth.parseQuery(url.substringAfter('?'))
        assertEquals("dynamic_agent_client", q["client_id"])
        assertEquals("机枢", q["agent_name_hint"])
        assertEquals("urn:uuid:abc", q["ext_agent_host_id"])
        assertEquals("code", q["response_type"])
        assertEquals("http://127.0.0.1:1455/auth/callback", q["redirect_uri"])
        assertEquals("https://api.openai.com/v1", q["resource"])
        assertEquals("S256", q["code_challenge_method"])
        assertEquals("ch", q["code_challenge"])
        assertTrue(q["scope"]!!.split(' ').contains("chatgpt.tokens.use.direct"))
        assertTrue(q["scope"]!!.split(' ').contains("offline_access"))
        assertNull(q["id_token_hint"])
        assertNull(q["prompt"])
    }

    @Test
    fun authorizeUrl_reauth_omitsAgentHint() {
        val url = ChatGptAuth.buildAuthorizeUrl(
            clientId = "oaiapp_x",
            hostId = "urn:uuid:abc",
            redirectUri = "http://127.0.0.1:54321/auth/callback",
            state = "st", nonce = "no", challenge = "ch",
            idTokenHint = "tok", loginHint = "a@b.com", promptConsent = true,
        )
        val q = ChatGptAuth.parseQuery(url.substringAfter('?'))
        assertEquals("oaiapp_x", q["client_id"])
        assertNull(q["agent_name_hint"])
        assertEquals("tok", q["id_token_hint"])
        assertEquals("a@b.com", q["login_hint"])
        assertEquals("consent", q["prompt"])
    }

    @Test
    fun parseQuery_decodesAndKeepsFirst() {
        val q = ChatGptAuth.parseQuery("code=a%2Bb&state=x+y&state=second&empty=&flag")
        assertEquals("a+b", q["code"])
        assertEquals("x y", q["state"])
        assertEquals("", q["empty"])
        assertEquals("", q["flag"])
    }

    @Test
    fun stateMatches() {
        assertTrue(ChatGptAuth.stateMatches("abc", "abc"))
        assertFalse(ChatGptAuth.stateMatches("abc", "abd"))
        assertFalse(ChatGptAuth.stateMatches("abc", null))
        assertFalse(ChatGptAuth.stateMatches("abc", "abcd"))
    }

    @Test
    fun rs256_verify_roundtrip_and_tamper() {
        val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val pub = kp.public as RSAPublicKey
        val enc = Base64.getUrlEncoder().withoutPadding()
        fun b64(b: ByteArray) = enc.encodeToString(b)
        fun uint(v: java.math.BigInteger): ByteArray {
            val raw = v.toByteArray()
            return if (raw.size > 1 && raw[0].toInt() == 0) raw.copyOfRange(1, raw.size) else raw
        }
        val header = b64("""{"alg":"RS256","kid":"k1"}""".toByteArray())
        val payload = b64("""{"sub":"u1"}""".toByteArray())
        val input = "$header.$payload"
        val sig = Signature.getInstance("SHA256withRSA").apply {
            initSign(kp.private)
            update(input.toByteArray(Charsets.US_ASCII))
        }.sign()
        val n = b64(uint(pub.modulus))
        val e = b64(uint(pub.publicExponent))
        assertTrue(ChatGptAuth.verifyRs256(input, sig, n, e))
        // 篡改 payload 后必须验不过
        val tampered = "$header." + b64("""{"sub":"admin"}""".toByteArray())
        assertFalse(ChatGptAuth.verifyRs256(tampered, sig, n, e))
        // splitJwt 能拆回三段
        val jwt = "$input." + b64(sig)
        val parts = ChatGptAuth.splitJwt(jwt)!!
        assertTrue(parts.first.contains("RS256"))
        assertTrue(parts.second.contains("u1"))
        assertNull(ChatGptAuth.splitJwt("only.two"))
        assertNull(ChatGptAuth.splitJwt("a.!!!.c"))
    }

    @Test
    fun validateIdClaims() {
        fun check(
            iss: String = ChatGptAuth.ISSUER,
            aud: List<String> = listOf("oaiapp_x"),
            exp: Long = 2_000_000_000L,
            nonce: String = "no",
            sub: String = "u1",
        ) = ChatGptAuth.validateIdClaims(iss, aud, exp, nonce, sub, "oaiapp_x", "no", 1_900_000_000L)

        assertNull(check())
        assertNull(check(aud = listOf("other", "oaiapp_x")))
        assertTrue(check(iss = "https://evil.example") != null)
        assertTrue(check(aud = listOf("oaiapp_other")) != null)
        assertTrue(check(exp = 1_800_000_000L) != null)
        assertTrue(check(nonce = "wrong") != null)
        assertTrue(check(sub = "") != null)
    }

    @Test
    fun terminalRefreshErrors() {
        assertTrue(ChatGptAuth.isTerminalRefreshError("invalid_grant"))
        assertTrue(ChatGptAuth.isTerminalRefreshError("refresh_token_reused"))
        assertFalse(ChatGptAuth.isTerminalRefreshError("server_error"))
        assertFalse(ChatGptAuth.isTerminalRefreshError(""))
    }
}
