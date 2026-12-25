package dev.jishu.agent

import dev.jishu.agent.core.BriefingData
import dev.jishu.agent.core.briefingSummary
import dev.jishu.agent.core.buildBriefing
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BriefingTest {

    private fun data(
        events: List<String>? = emptyList(),
        usage: List<String>? = emptyList(),
    ) = BriefingData(
        dateLabel = "12月18日 星期五",
        events = events,
        usageTop = usage,
        notices = listOf("微信 10:00：老板：在吗"),
        todayTokens = 1234567,
        todayRequests = 42,
        activeTasks = 2,
        enabledSchedules = 3,
        enabledRules = 1,
        batteryPct = 54,
        storageFreeGb = 107,
    )

    @Test
    fun `全量数据各段齐全`() {
        val t = buildBriefing(data(events = listOf("09:00 周会"), usage = listOf("微信 90 分钟")))
        assertTrue(t.contains("【今日简报】12月18日"))
        assertTrue(t.contains("09:00 周会"))
        assertTrue(t.contains("微信 90 分钟"))
        assertTrue(t.contains("老板：在吗"))
        assertTrue(t.contains("1.23M tokens"))
        assertTrue(t.contains("进行中任务 2 个"))
        assertTrue(t.contains("电量 54%"))
        assertTrue(t.contains("存储可用 107G"))
    }

    @Test
    fun `未授权与空数据区分表述`() {
        val noPerm = buildBriefing(data(events = null, usage = null))
        assertTrue(noPerm.contains("未授权日历读取"))
        assertTrue(noPerm.contains("未授权使用情况统计"))
        val empty = buildBriefing(data())
        assertTrue(empty.contains("今天没有日程"))
        assertTrue(empty.contains("没有使用记录"))
        assertFalse(empty.contains("未授权"))
    }

    @Test
    fun `未知设备值不显示负数`() {
        val t = buildBriefing(data().copy(batteryPct = -1, storageFreeGb = -1))
        assertTrue(t.contains("电量 未知"))
        assertTrue(t.contains("存储可用 未知"))
        assertFalse(t.contains("-1"))
    }

    @Test
    fun `通知摘要一句话`() {
        val s = briefingSummary(data(events = listOf("a", "b")))
        assertTrue(s.contains("日程 2 项"))
        assertTrue(s.contains("电量 54%"))
        assertTrue(briefingSummary(data(events = null)).contains("日程未授权"))
        assertTrue(briefingSummary(data()).contains("无日程"))
    }
}