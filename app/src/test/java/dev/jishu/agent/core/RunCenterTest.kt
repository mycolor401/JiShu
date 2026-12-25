package dev.jishu.agent.core

import dev.jishu.agent.store.TeamTask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 中枢运行模型单测（纯逻辑，JVM 可跑）。
 *
 * 钉死的规则：NEEDS_YOU 永远最前且内部按「审批→提问→待审查→失败」+ 紧迫度排序；
 * RUNNING 置顶优先 + 开始时间升序；DONE 按结束时间降序且最多 10 条；
 * 同一会话正在跑时过滤旧完成记录；角标与计时文案格式稳定。
 */
class RunCenterTest {

    private fun approval(token: Long, remain: Int = 60) =
        ApprovalSnap(token, "跑命令", "高危", "rm -rf /tmp/x", 1L, "会话", remain, false)

    private fun team(id: String, status: String, at: Long, title: String = "任务$id") =
        TeamSnap(id, title, "proj", status, "结果", createdAt = 1000L, updatedAt = at)

    private fun turn(sid: Long, startedAt: Long, pinned: Boolean = false) =
        TurnSnap(
            sid = sid,
            title = "会话$sid",
            iteration = 2,
            maxIterations = 10,
            step = 1,
            stepTotal = 4,
            runningTool = "sh",
            startedAt = startedAt,
            pinned = pinned,
        )

    private fun finish(sid: Long, at: Long, ok: Boolean = true, pinned: Boolean = false) =
        FinishSnap(sid, "会话$sid", ok, at, "完成摘要", pinned, 5000L)

    @Test
    fun needsYouAlwaysFirst() {
        val input = HubInput(
            approvals = listOf(approval(1)),
            ask = AskSnap(9, "问一个问题", 2, "会话2", 100),
            teamTasks = listOf(
                team("a", TeamTask.STATUS_REVIEWED, 50),
                team("b", TeamTask.STATUS_FAILED, 60),
            ),
            busyTurns = listOf(turn(3, 10)),
            finishes = listOf(finish(4, 20)),
        )
        val snap = RunCenter.build(input, 1000L)
        assertEquals(RunBucket.NEEDS_YOU, snap.cards.first().bucket)
        val need = snap.needsYou
        assertEquals(4, need.size)
        assertEquals(
            listOf(RunKind.APPROVAL, RunKind.ASK, RunKind.TEAM_REVIEW, RunKind.TEAM_FAILED),
            need.map { it.kind },
        )
        assertEquals(4, snap.needYouCount)
        assertEquals(4, RunCenter.needYouCount(snap))
        assertEquals(1, snap.runningCount)
    }

    @Test
    fun approvalsSortedByRemainingUrgency() {
        val input = HubInput(approvals = listOf(approval(1, 120), approval(2, 10), approval(3, 60)))
        val snap = RunCenter.build(input, 0L)
        assertEquals(listOf(2L, 3L, 1L), snap.needsYou.map { it.token })
    }

    @Test
    fun teamNeedYouSortedByUpdatedAtAsc() {
        val input = HubInput(
            teamTasks = listOf(
                team("a", TeamTask.STATUS_REVIEWED, 300),
                team("b", TeamTask.STATUS_REVIEWED, 100),
            )
        )
        val snap = RunCenter.build(input, 0L)
        assertEquals(listOf("b", "a"), snap.needsYou.map { it.taskId })
    }

    @Test
    fun runningPinnedFirstThenStartedAt() {
        val input = HubInput(busyTurns = listOf(turn(1, 200), turn(2, 300, pinned = true), turn(3, 100)))
        val snap = RunCenter.build(input, 0L)
        assertEquals(listOf(2L, 3L, 1L), snap.running.map { it.sessionId })
    }

    @Test
    fun doneSortedDescAndTruncatedToLimit() {
        val finishes = (1..15).map { finish(it.toLong(), at = it * 100L) }
        val snap = RunCenter.build(HubInput(finishes = finishes), 0L)
        assertEquals(RunCenter.DONE_LIMIT, snap.done.size)
        assertEquals(15L, snap.done.first().sessionId)
        assertEquals(6L, snap.done.last().sessionId)
        assertEquals(RunCenter.DONE_LIMIT, snap.cards.size)
        // 时钟倒序：前一条的结束时间 ≥ 后一条
        assertTrue(snap.done[0].updatedAt >= snap.done[1].updatedAt)
    }

    @Test
    fun finishFilteredWhenSameSessionBusy() {
        val input = HubInput(
            busyTurns = listOf(turn(7, 10)),
            finishes = listOf(finish(7, 20), finish(8, 30)),
        )
        val snap = RunCenter.build(input, 0L)
        assertEquals(listOf(8L), snap.done.map { it.sessionId })
        assertFalse(snap.cards.any { it.kind == RunKind.TURN_DONE && it.sessionId == 7L })
    }

    @Test
    fun teamRunningAndDoneMapping() {
        val input = HubInput(
            teamTasks = listOf(
                team("p", TeamTask.STATUS_PENDING, 10),
                team("r", TeamTask.STATUS_RUNNING, 20),
                team("m", TeamTask.STATUS_MERGED, 30),
                team("s", TeamTask.STATUS_STOPPED, 40),
            )
        )
        val snap = RunCenter.build(input, 0L)
        assertEquals(2, snap.running.size)
        assertEquals(2, snap.done.size)
        assertTrue(snap.done.first { it.taskId == "m" }.ok)
        assertFalse(snap.done.first { it.taskId == "m" }.stopped)
        assertTrue(snap.done.first { it.taskId == "s" }.stopped)
        assertFalse(snap.done.first { it.taskId == "s" }.ok)
    }

    @Test
    fun turnProgressAndSubtitle() {
        val snap = RunCenter.build(HubInput(busyTurns = listOf(turn(1, 100))), 0L)
        val card = snap.running.first()
        assertEquals(RunKind.TURN_RUNNING, card.kind)
        assertEquals(0.25f, card.progress ?: -1f, 0.0001f)
        assertEquals("1/4 步", card.progressText)
        assertTrue(card.subtitle.contains("第 2 轮"))
        assertTrue(card.subtitle.contains("正在跑 sh"))
    }

    @Test
    fun badgeTextCapsAtNinePlus() {
        assertEquals("0", RunCenter.badgeText(0))
        assertEquals("9", RunCenter.badgeText(9))
        assertEquals("9+", RunCenter.badgeText(10))
        assertEquals("9+", RunCenter.badgeText(99))
    }

    @Test
    fun formatElapsed() {
        assertEquals("0s", RunCenter.formatElapsed(0))
        assertEquals("59s", RunCenter.formatElapsed(59_999))
        assertEquals("1m5s", RunCenter.formatElapsed(65_000))
        assertEquals("1h1m", RunCenter.formatElapsed(3_660_000))
    }

    @Test
    fun finishCardKeepsDurationAndStatus() {
        val f = FinishSnap(5, "会话5", ok = false, at = 10_000L, summary = "出错了", durationMs = 4_000L)
        val snap = RunCenter.build(HubInput(finishes = listOf(f)), 0L)
        val card = snap.done.first()
        assertEquals(RunKind.TURN_DONE, card.kind)
        assertFalse(card.ok)
        assertEquals(4_000L, card.durationMs)
        assertEquals(6_000L, card.startedAt)
    }
}
