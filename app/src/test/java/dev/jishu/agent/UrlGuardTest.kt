package dev.jishu.agent

import dev.jishu.agent.tools.UrlGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 网络工具地址守卫单测。
 *
 * 这段判的是「模型能不能让 App 去抓本机/内网服务」——判定错放行的后果是
 * 提示注入可以读本机 DevTools / adb / 路由器管理页，所以每条规则都钉住。
 */
class UrlGuardTest {

    @Test
    fun loopback_isLocal() {
        assertTrue(UrlGuard.isLocalHost("127.0.0.1"))
        assertTrue(UrlGuard.isLocalHost("127.0.0.53"))
        assertTrue(UrlGuard.isLocalHost("localhost"))
        assertTrue(UrlGuard.isLocalHost("LOCALHOST"))
        assertTrue(UrlGuard.isLocalHost("::1"))
        assertTrue(UrlGuard.isLocalHost("[::1]"))
        assertTrue(UrlGuard.isLocalHost("::1"))
    }

    @Test
    fun privateRanges_areLocal() {
        assertTrue(UrlGuard.isLocalHost("10.0.0.1"))
        assertTrue(UrlGuard.isLocalHost("192.168.1.10"))
        assertTrue(UrlGuard.isLocalHost("172.16.0.1"))
        assertTrue(UrlGuard.isLocalHost("172.31.255.254"))
        // 172.32 已经不是私网段了，不能被误杀
        assertFalse(UrlGuard.isLocalHost("172.32.0.1"))
        assertFalse(UrlGuard.isLocalHost("172.15.0.1"))
    }

    @Test
    fun linkLocalAndMetadata_areLocal() {
        // 云元数据地址 169.254.169.254 必须拦住：那是拿实例凭证的入口
        assertTrue(UrlGuard.isLocalHost("169.254.169.254"))
        assertTrue(UrlGuard.isLocalHost("169.254.0.1"))
    }

    @Test
    fun lanShortNames_and_mdns_areLocal() {
        assertTrue(UrlGuard.isLocalHost("mynas"))
        assertTrue(UrlGuard.isLocalHost("buildbox"))
        assertTrue(UrlGuard.isLocalHost("printer.local"))
        assertTrue(UrlGuard.isLocalHost("foo.localhost"))
    }

    @Test
    fun publicHosts_areNotLocal() {
        assertFalse(UrlGuard.isLocalHost("api.github.com"))
        assertFalse(UrlGuard.isLocalHost("example.com"))
        assertFalse(UrlGuard.isLocalHost("8.8.8.8"))
        assertFalse(UrlGuard.isLocalHost("1.1.1.1"))
        assertFalse(UrlGuard.isLocalHost("172.32.5.5"))
        assertFalse(UrlGuard.isLocalHost("100.63.0.1"))
    }

    @Test
    fun cgnat_isTreatedAsLocal() {
        // 100.64/10 是运营商内网，也常被当内网用
        assertTrue(UrlGuard.isLocalHost("100.64.0.1"))
        assertTrue(UrlGuard.isLocalHost("100.127.255.254"))
    }

    @Test
    fun verdict_publicUrl_allowed() {
        assertEquals(UrlGuard.Verdict.ALLOW, UrlGuard.verdict("https://example.com/a?b=1"))
        assertEquals(UrlGuard.Verdict.ALLOW, UrlGuard.verdict("http://example.com/"))
    }

    @Test
    fun verdict_localUrl_local() {
        assertEquals(UrlGuard.Verdict.LOCAL, UrlGuard.verdict("http://127.0.0.1:9222/json"))
        assertEquals(UrlGuard.Verdict.LOCAL, UrlGuard.verdict("http://192.168.1.1/admin"))
        assertEquals(UrlGuard.Verdict.LOCAL, UrlGuard.verdict("http://169.254.169.254/latest/meta-data/"))
        assertEquals(UrlGuard.Verdict.LOCAL, UrlGuard.verdict("https://localhost:8443/"))
    }

    @Test
    fun verdict_badScheme_rejected() {
        assertEquals(UrlGuard.Verdict.BAD_SCHEME, UrlGuard.verdict("file:///etc/passwd"))
        assertEquals(UrlGuard.Verdict.BAD_SCHEME, UrlGuard.verdict("ftp://example.com/x"))
        assertEquals(UrlGuard.Verdict.BAD_SCHEME, UrlGuard.verdict("not a url"))
    }

    @Test
    fun checkOrThrow_throwsOnLocalWhenNotAllowed() {
        val e = runCatching { UrlGuard.checkOrThrow("http://127.0.0.1:5555", allowLocal = false) }
        assertTrue(e.isFailure)
        // 文案要给模型可操作的信息（去哪儿开开关），不然它只会反复重试同一个地址
        assertTrue(e.exceptionOrNull()!!.message!!.contains("设置"))
    }

    @Test
    fun checkOrThrow_allowsLocalWhenSwitchedOn() {
        UrlGuard.checkOrThrow("http://127.0.0.1:5555", allowLocal = true)
        UrlGuard.checkOrThrow("https://example.com", allowLocal = false)
    }
}
