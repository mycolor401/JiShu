package dev.jishu.agent

import dev.jishu.agent.core.Schedule
import dev.jishu.agent.core.StepState
import dev.jishu.agent.core.TaskItem
import dev.jishu.agent.core.TaskStep
import dev.jishu.agent.core.nextTriggerText
import dev.jishu.agent.core.unfinishedTasks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class OverviewLogicTest {

    private fun at(hour: Int, minute: Int): Long = Calendar.getInstance().apply {
        set(2026, Calendar.DECEMBER, 18, hour, minute, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    /* ---------------- nextTriggerText ---------------- */

    @Test
    fun `停用任务不给时间`() {
        val s = Schedule(mode = "daily", time = "08:00", enabled = false)
        assertEquals("已停用", nextTriggerText(s, at(7, 0)))
    }

    @Test
    fun `daily_今天未到报今天`() {
        val s = Schedule(mode = "daily", time = "08:00", enabled = true)
        assertEquals("今天 08:00", nextTriggerText(s, at(7, 0)))
    }

    @Test
    fun `daily_已过报明天`() {
        val s = Schedule(mode = "daily", time = "08:00", enabled = true)
        assertEquals("明天 08:00", nextTriggerText(s, at(9, 0)))
    }

    @Test
    fun `daily_非法时刻退回人话描述`() {
        val s = Schedule(mode = "daily", time = "abc", enabled = true)
        assertEquals(s.human(), nextTriggerText(s, at(9, 0)))
    }

    @Test
    fun `interval_按上次运行推算剩余分钟`() {
        val now = at(10, 0)
        val s = Schedule(mode = "interval", everyMin = 30, enabled = true, lastRun = now - 10 * 60_000L)
        assertEquals("约 20 分钟后", nextTriggerText(s, now))
    }

    @Test
    fun `interval_从未跑过或已到期报即将`() {
        val now = at(10, 0)
        val never = Schedule(mode = "interval", everyMin = 30, enabled = true, lastRun = 0L)
        assertEquals("即将", nextTriggerText(never, now))
        val overdue = never.copy(lastRun = now - 60 * 60_000L)
        assertEquals("即将", nextTriggerText(overdue, now))
    }

    /* ---------------- unfinishedTasks ---------------- */

    private fun task(id: Long, updated: Long, vararg states: StepState) = TaskItem(
        id = id, title = "任务$id",
        steps = states.map { TaskStep("步", it) },
        createdAt = 0, updatedAt = updated,
    )

    @Test
    fun `过滤无步骤与已收尾_按更新时间倒序`() {
        val empty = task(1, 100)                                        // 无步骤 → 排除
        val done = task(2, 200, StepState.DONE, StepState.DONE)         // 全完成 → 排除
        val failedDone = task(3, 300, StepState.DONE, StepState.FAILED) // 全有结论 → 排除
        val older = task(4, 400, StepState.RUNNING, StepState.PENDING)
        val newer = task(5, 500, StepState.PENDING)
        val out = unfinishedTasks(listOf(empty, done, failedDone, older, newer))
        assertEquals(listOf(5L, 4L), out.map { it.id })
        assertTrue(out.none { it.finished })
    }
}