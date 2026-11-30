package dev.jishu.agent.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 窗口推断的回归测试。
 *
 * 这个表被写错过两次，两次都是「按保守值填」的直觉盖过了端点实际给的数：
 *  - v4 系列曾落到兜底的 deepseek=64k，把 1M 窗口的模型硬压成 64k；
 *  - 修的时候只敢填 128k，仍然比端点给的 1M 小一个数量级。
 * 低估窗口的代价是每轮都压缩、白丢历史，而且用户从界面上根本看不出被压了，
 * 所以把真实值钉成测试，改表时必须同步改这里。
 */
class ContextWindowTest {

    @Test
    fun `v4 系列按端点实际窗口 1M`() {
        // 用户端点实测：上下文长度 1M。这串真实模型名是线上在用的那个。
        assertEquals(1_000_000, inferContextWindow("deepseek-v4.1-flash-1017"))
        assertEquals(1_000_000, inferContextWindow("deepseek-v4"))
        assertEquals(1_000_000, inferContextWindow("deepseek-v4-flash"))
    }

    @Test
    fun `推理模型仍是 64k`() {
        // R1 / reasoner 的窗口确实小于 V4，不能被 v4 规则误伤，也不能被兜底抬到 128k。
        assertEquals(64_000, inferContextWindow("deepseek-reasoner"))
        assertEquals(64_000, inferContextWindow("deepseek-r1-0528"))
        assertEquals(64_000, inferContextWindow("deepseek-v3"))
    }

    @Test
    fun `v3_1 之后按 128k`() {
        assertEquals(128_000, inferContextWindow("deepseek-chat"))
        assertEquals(128_000, inferContextWindow("deepseek-v3.1"))
        assertEquals(128_000, inferContextWindow("deepseek-v3.2"))
    }

    @Test
    fun `模型名自带窗口标记优先于系列表`() {
        // 显式标记最可信：用户写 xxx-1m 就是要 1M，哪怕它命中更短的系列前缀。
        assertEquals(1_000_000, inferContextWindow("deepseek-chat-1m"))
        assertEquals(128_000, inferContextWindow("某国产模型-128k"))
    }

    @Test
    fun `认不出的模型退回 32k`() {
        assertEquals(DEFAULT_WINDOW, inferContextWindow("some-private-model"))
        // 空名也要能给出可用值，不能 0（0 会让下游除零/永不压缩）
        assertEquals(DEFAULT_WINDOW, inferContextWindow(""))
    }

    @Test
    fun `版本号里的数字不算窗口标记`() {
        // "v4.1" 里的 4 前面是字母 v，不该被当成窗口；"1max" 的 m 后面跟着 a，也不该命中。
        assertNull(explicitWindowTag("deepseek-v4.1"))
        assertNull(explicitWindowTag("model-1max"))
    }
}
