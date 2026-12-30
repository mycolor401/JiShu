package dev.jishu.agent

import dev.jishu.agent.llm.BalanceClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 多厂商余额的纯逻辑单测：厂商识别 / URL 拼接 / 金额规整。
 * 网络请求与 JSON 解析不在此覆盖（org.json 在 JVM 单测里是桩）。
 */
class BalanceVendorTest {

    @Test
    fun `厂商识别_大小写不敏感`() {
        assertEquals("deepseek", BalanceClient.vendorOf("https://api.deepseek.com/v1"))
        assertEquals("siliconflow", BalanceClient.vendorOf("https://api.siliconflow.cn/v1"))
        assertEquals("siliconflow", BalanceClient.vendorOf("https://api.siliconflow.com/v1"))
        assertEquals("moonshot", BalanceClient.vendorOf("https://api.moonshot.cn/v1"))
        assertEquals("moonshot", BalanceClient.vendorOf("https://api.moonshot.ai/v1"))
        assertEquals("moonshot", BalanceClient.vendorOf("https://api.kimi.com/v1"))
        assertNull(BalanceClient.vendorOf("https://api.openai.com/v1"))
        assertNull(BalanceClient.vendorOf("https://open.bigmodel.cn/api/paas/v4"))
        assertNull(BalanceClient.vendorOf("http://127.0.0.1:11434/v1"))
    }

    @Test
    fun `supports与vendorOf同口径`() {
        assertTrue(BalanceClient.supports("https://api.deepseek.com/v1"))
        assertTrue(BalanceClient.supports("https://api.siliconflow.cn/v1"))
        assertTrue(BalanceClient.supports("https://api.moonshot.cn/v1"))
        assertFalse(BalanceClient.supports("https://api.openai.com/v1"))
    }

    @Test
    fun `URL按厂商拼_deepseek不带v1_另两家带`() {
        assertEquals(
            "https://api.deepseek.com/user/balance",
            BalanceClient.balanceUrl("https://api.deepseek.com/v1"),
        )
        assertEquals(
            "https://api.siliconflow.cn/v1/user/info",
            BalanceClient.balanceUrl("https://api.siliconflow.cn/v1"),
        )
        assertEquals(
            "https://api.moonshot.cn/v1/users/me/balance",
            BalanceClient.balanceUrl("https://api.moonshot.cn/v1"),
        )
        // baseUrl 带不带 /v1 都规整到站点根再拼，不会出现 /v1/v1
        assertEquals(
            "https://api.siliconflow.cn/v1/user/info",
            BalanceClient.balanceUrl("https://api.siliconflow.cn"),
        )
        assertNull(BalanceClient.balanceUrl("https://api.openai.com/v1"))
        assertNull(BalanceClient.balanceUrl("not a url"))
    }

    @Test
    fun `金额规整两位小数_解析不了原样返回`() {
        assertEquals("49.59", BalanceClient.formatAmount("49.58894"))
        assertEquals("88.00", BalanceClient.formatAmount("88"))
        assertEquals("0.88", BalanceClient.formatAmount(" 0.88 "))
        assertEquals("abc", BalanceClient.formatAmount("abc"))
        assertEquals("", BalanceClient.formatAmount(""))
    }
}