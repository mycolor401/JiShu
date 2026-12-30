package dev.jishu.agent

import dev.jishu.agent.core.AutoRule
import dev.jishu.agent.core.nextDailyAt
import dev.jishu.agent.core.ruleCooldownPassed
import dev.jishu.agent.core.ruleMatchesNotification
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class AutoRuleTest {

    private fun at(hour: Int, minute: Int): Long = Calendar.getInstance().apply {
        set(2026, Calendar.DECEMBER, 18, hour, minute, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    private fun notifyRule(pkg: String = "", kw: String = "", enabled: Boolean = true) = AutoRule(
        trigger = "notify", pkgFilter = pkg, keyword = kw,
        action = "script", target = "打卡", enabled = enabled,
    )

    /* ---------------- ruleMatchesNotification ---------------- */

    @Test
    fun `包名或应用名命中_忽略大小写`() {
        val r = notifyRule(pkg = "tencent")
        assertTrue(ruleMatchesNotification(r, "com.tencent.mm", "微信", "标题", "正文"))
        val byApp = notifyRule(pkg = "微信")
        assertTrue(ruleMatchesNotification(byApp, "com.tencent.mm", "微信", "t", "x"))
        assertFalse(ruleMatchesNotification(byApp, "com.other", "其它", "t", "x"))
    }

    @Test
    fun `关键词命中标题或正文`() {
        val r = notifyRule(kw = "老板")
        assertTrue(ruleMatchesNotification(r, "p", "a", "老板发来消息", ""))
        assertTrue(ruleMatchesNotification(r, "p", "a", "微信", "老板：在吗"))
        assertFalse(ruleMatchesNotification(r, "p", "a", "同事", "吃饭去"))
    }

    @Test
    fun `两条件是与关系`() {
        val r = notifyRule(pkg = "微信", kw = "老板")
        assertTrue(ruleMatchesNotification(r, "com.tencent.mm", "微信", "老板", ""))
        // 应用对但内容不对
        assertFalse(ruleMatchesNotification(r, "com.tencent.mm", "微信", "广告", ""))
        // 内容对但应用不对
        assertFalse(ruleMatchesNotification(r, "com.other", "短信", "老板", ""))
    }

    @Test
    fun `空条件一律不命中_防自激`() {
        val r = notifyRule()
        assertFalse(ruleMatchesNotification(r, "p", "a", "t", "x"))
    }

    @Test
    fun `停用或非通知触发不命中`() {
        assertFalse(ruleMatchesNotification(notifyRule(pkg = "p", enabled = false), "p", "a", "t", "x"))
        val sched = AutoRule(trigger = "schedule", pkgFilter = "p", enabled = true)
        assertFalse(ruleMatchesNotification(sched, "p", "a", "t", "x"))
    }

    /* ---------------- ruleCooldownPassed ---------------- */

    @Test
    fun `冷却期内拒绝_期外放行_零冷却不限`() {
        val now = at(10, 0)
        val r = AutoRule(cooldownMin = 10, lastRun = now - 5 * 60_000L)
        assertFalse(ruleCooldownPassed(r, now))
        assertTrue(ruleCooldownPassed(r.copy(lastRun = now - 10 * 60_000L), now))
        assertTrue(ruleCooldownPassed(r.copy(cooldownMin = 0), now))
        // 从没跑过（lastRun=0）必然放行
        assertTrue(ruleCooldownPassed(r.copy(lastRun = 0), now))
    }

    /* ---------------- nextDailyAt ---------------- */

    @Test
    fun `未到点排今天_已过排明天`() {
        val now = at(7, 0)
        val today = nextDailyAt("08:00", now)
        assertEquals(at(8, 0), today)
        val tomorrow = nextDailyAt("08:00", at(9, 0))
        assertEquals(at(8, 0) + 86400_000L, tomorrow)
    }

    @Test
    fun `非法时刻退回八点`() {
        assertEquals(at(8, 0), nextDailyAt("abc", at(7, 0)))
        assertEquals(at(8, 0), nextDailyAt("99:99", at(7, 0)))
    }

    /* ---------------- describe ---------------- */

    @Test
    fun `描述包含触发与动作`() {
        val r = AutoRule(trigger = "notify", pkgFilter = "微信", keyword = "老板", action = "script", target = "回复")
        val d = r.describe()
        assertTrue(d.contains("微信") && d.contains("老板") && d.contains("回复"))
        val s = AutoRule(trigger = "schedule", time = "08:30", action = "command", target = "ls")
        assertTrue(s.describe().contains("08:30") && s.describe().contains("命令"))
    }
}