package dev.jishu.agent

import dev.jishu.agent.runtime.ScheduleRunner
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 定时任务结果拼装单测。
 *
 * summarize 决定「日志里看到什么」。三种情况都要能一眼看出发生了什么事：
 * 正常输出、空输出、超时被杀。
 */
class ScheduleRunnerTest {

    @Test
    fun normalOutput_keepsBodyAndCost() {
        val text = ScheduleRunner.summarize("hello\nworld", timedOut = false, costSec = 3)

        assertTrue(text.contains("hello"))
        assertTrue(text.contains("world"))
        assertTrue(text.contains("耗时 3s"))
    }

    @Test
    fun blankOutput_marksAsEmpty() {
        val text = ScheduleRunner.summarize("   \n", timedOut = false, costSec = 0)

        assertTrue(text.contains("（无输出）"))
        assertTrue(text.contains("耗时 0s"))
    }

    @Test
    fun timedOut_marksTimeoutAndIgnoresCost() {
        val text = ScheduleRunner.summarize("partial", timedOut = true, costSec = 180)

        assertTrue(text.contains("partial"))
        assertTrue(text.contains("超时"))
        assertTrue(text.contains("180"))
        assertTrue(!text.contains("耗时"))
    }

    /** 超时阈值必须是正数，否则 waitFor 会立刻返回 */
    @Test
    fun timeoutIsSane() {
        assertTrue(ScheduleRunner.TIMEOUT_SEC > 0)
    }
}
