package dev.jishu.agent

import dev.jishu.agent.core.formatMsgTime
import dev.jishu.agent.core.formatMsgTimeFull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

/** 消息时间格式化的单测（显式传 UTC，避免受机器时区影响）。 */
class MessageTimeTest {

    private val utc = TimeZone.getTimeZone("UTC")

    /** 2026-12-19 14:05:31 UTC（date -u -d @1797689131 校过） */
    private val base = 1797689131000L

    @Test
    fun `今天显示今天加时分`() {
        val now = base + 3600_000L   // 同一天晚一小时
        assertEquals("今天 14:05", formatMsgTime(base, now, utc))
    }

    @Test
    fun `今年非今天显示月日加时分`() {
        val now = base + 30L * 86400_000L   // 30 天后，仍在 2026 年（到 2027-01-18 跨年，改用 10 天）
        val sameYearNow = base + 10L * 86400_000L
        assertEquals("12月19日 14:05", formatMsgTime(base, sameYearNow, utc))
    }

    @Test
    fun `跨年显示完整日期`() {
        val nextYear = base + 30L * 86400_000L
        assertEquals("2026-12-19 14:05", formatMsgTime(base, nextYear, utc))
    }

    @Test
    fun `0 或负数返回空串`() {
        assertEquals("", formatMsgTime(0L, base, utc))
        assertEquals("", formatMsgTime(-5L, base, utc))
    }

    @Test
    fun `展开态带秒`() {
        assertEquals("2026-12-19 14:05:31", formatMsgTimeFull(base, "", utc))
    }

    @Test
    fun `展开态带模型名`() {
        assertEquals("2026-12-19 14:05:31 · deepseek-chat", formatMsgTimeFull(base, "deepseek-chat", utc))
    }

    @Test
    fun `展开态空模型不多挂分隔符`() {
        val s = formatMsgTimeFull(base, "   ", utc)
        assertTrue(!s.contains("·"))
    }

    @Test
    fun `展开态0返回空串`() {
        assertEquals("", formatMsgTimeFull(0L, "m", utc))
    }
}
