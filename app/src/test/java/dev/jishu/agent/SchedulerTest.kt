package dev.jishu.agent

import dev.jishu.agent.core.Schedule
import dev.jishu.agent.runtime.Scheduler
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Calendar

/**
 * 定时任务时间计算单测。
 *
 * 这块最容易出「差一天」「差一分钟」的暗坑：用户设 08:00，如果当前正好 08:00:00.x，
 * 排程应该滚到明天而不是立刻触发（否则会连环触发）。
 */
class SchedulerTest {

    private fun at(hour: Int, minute: Int, second: Int = 0): Long =
        Calendar.getInstance().apply {
            set(2024, Calendar.JANUARY, 1, hour, minute, second)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    private fun hourOf(ms: Long): Int =
        Calendar.getInstance().apply { timeInMillis = ms }.get(Calendar.HOUR_OF_DAY)

    private fun dayOf(ms: Long): Int =
        Calendar.getInstance().apply { timeInMillis = ms }.get(Calendar.DAY_OF_MONTH)

    @Test
    fun daily_timeStillAhead_schedulesToday() {
        val s = Schedule(mode = "daily", time = "08:00")
        val now = at(7, 0)
        val next = Scheduler.nextTriggerAt(s, now)

        assertEquals(1, dayOf(next))
        assertEquals(8, hourOf(next))
    }

    @Test
    fun daily_timeAlreadyPassed_schedulesTomorrow() {
        val s = Schedule(mode = "daily", time = "08:00")
        val now = at(9, 0)
        val next = Scheduler.nextTriggerAt(s, now)

        assertEquals(2, dayOf(next))
        assertEquals(8, hourOf(next))
    }

    /** 同一秒内不能「立刻再触发一次」，必须滚到明天，否则会连环跑 */
    @Test
    fun daily_exactSameSecond_rollsToTomorrow() {
        val s = Schedule(mode = "daily", time = "08:00")
        val now = at(8, 0, 0)
        val next = Scheduler.nextTriggerAt(s, now)

        assertEquals(2, dayOf(next))
        assertEquals(8, hourOf(next))
    }

    @Test
    fun interval_addsMinutes() {
        val s = Schedule(mode = "interval", everyMin = 15)
        val now = at(8, 0)
        val next = Scheduler.nextTriggerAt(s, now)

        assertEquals(now + 15 * 60_000L, next)
    }

    /** 非法 / 空缺的间隔要有下限 1 分钟，不能算出「立即触发」导致死循环 */
    @Test
    fun interval_zeroOrNegative_clampedToOneMinute() {
        val now = at(8, 0)
        val zero = Scheduler.nextTriggerAt(Schedule(mode = "interval", everyMin = 0), now)
        val neg = Scheduler.nextTriggerAt(Schedule(mode = "interval", everyMin = -30), now)

        assertEquals(now + 60_000L, zero)
        assertEquals(now + 60_000L, neg)
    }

    /** 时间串写坏时要有兜底（默认 08:00），不能抛异常 */
    @Test
    fun daily_brokenTimeString_fallsBackToDefault() {
        val now = at(7, 0)
        val next = Scheduler.nextTriggerAt(Schedule(mode = "daily", time = "abc"), now)

        assertEquals(8, hourOf(next))
        assertEquals(1, dayOf(next))
    }
}
