package dev.jishu.agent

import dev.jishu.agent.core.StepState
import dev.jishu.agent.core.TaskItem
import dev.jishu.agent.core.TaskLogic
import dev.jishu.agent.core.TaskStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.6.0 任务管理的单测：步骤解析、落库编解码、状态机与进度口径。
 * 这些都是纯函数，跑在 JVM 上，不依赖 Android（TaskLogic 刻意没用 org.json）。
 */
class TaskLogicTest {

    @Test
    fun `解析模型给的带编号步骤`() {
        val raw = """
            1. 打开设置
            2) 进入电池页面
            - 读出电量百分比
            * 汇报结果
        """.trimIndent()
        assertEquals(
            listOf("打开设置", "进入电池页面", "读出电量百分比", "汇报结果"),
            TaskLogic.parseStepList(raw),
        )
    }

    @Test
    fun `空行和纯空白不算步骤`() {
        assertEquals(listOf("第一步", "第二步"), TaskLogic.parseStepList("第一步\n\n   \n第二步\n"))
    }

    @Test
    fun `超长步骤被截断且最多十二步`() {
        val many = (1..20).joinToString("\n") { "第 $it 步" }
        assertEquals(12, TaskLogic.parseStepList(many).size)
        val long = TaskLogic.parseStepList("x".repeat(200)).first()
        assertTrue(long.endsWith("…"))
        assertEquals(81, long.length)
    }

    @Test
    fun `编解码往返保留状态与标题`() {
        val steps = listOf(
            TaskStep("查电量", StepState.DONE),
            TaskStep("看温度", StepState.FAILED),
            TaskStep("汇报", StepState.PENDING),
        )
        assertEquals(steps, TaskLogic.decodeSteps(TaskLogic.encodeSteps(steps)))
    }

    @Test
    fun `标题里的换行不会变成假步骤`() {
        val encoded = TaskLogic.encodeSteps(listOf(TaskStep("第一行\n第二行")))
        assertEquals(1, encoded.lines().size)
        assertEquals(1, TaskLogic.decodeSteps(encoded).size)
    }

    @Test
    fun `没有状态前缀的旧数据按待做处理`() {
        val steps = TaskLogic.decodeSteps("裸标题")
        assertEquals(1, steps.size)
        assertEquals(StepState.PENDING, steps[0].state)
    }

    @Test
    fun `越界序号返回 null 而不是静默改错行`() {
        val steps = listOf(TaskStep("a"), TaskStep("b"))
        assertNull(TaskLogic.applyStepUpdate(steps, 0, StepState.DONE))
        assertNull(TaskLogic.applyStepUpdate(steps, 3, StepState.DONE))
        // applyStepUpdate 会自动记时间，所以只校验状态不校验整体相等
        val updated = TaskLogic.applyStepUpdate(steps, 2, StepState.DONE)
        assertEquals(2, updated?.size)
        assertEquals(StepState.PENDING, updated?.get(0)?.state)
        assertEquals(StepState.DONE, updated?.get(1)?.state)
    }

    @Test
    fun `进行中的步骤优先作为当前步骤`() {
        // 序号 1 已完成，序号 3 被标成 running：当前步骤应是 3 而不是第一个 PENDING
        val task = task(
            TaskStep("a", StepState.DONE),
            TaskStep("b", StepState.PENDING),
            TaskStep("c", StepState.RUNNING),
        )
        assertEquals(2, task.currentIndex)
        assertEquals("c", task.current?.title)
        assertEquals("1/3", task.progressText)
        assertFalse(task.finished)
        assertEquals("进行中", task.statusText)
    }

    @Test
    fun `全部有结论即视为结束`() {
        val ok = task(TaskStep("a", StepState.DONE), TaskStep("b", StepState.DONE))
        assertTrue(ok.finished)
        assertEquals(1f, ok.progress)
        assertEquals("已完成", ok.statusText)
        assertNull(ok.current)

        // 失败也算有结论：任务不会永远停在「进行中」，但状态词要说清有失败
        val bad = task(TaskStep("a", StepState.DONE), TaskStep("b", StepState.FAILED))
        assertTrue(bad.finished)
        assertEquals("有 1 步失败", bad.statusText)
        assertEquals(1, bad.failedCount)
    }

    @Test
    fun `渲染文本里勾选标记与序号对得上`() {
        val text = TaskLogic.render(task(TaskStep("a", StepState.DONE), TaskStep("b", StepState.FAILED)))
        assertTrue(text.contains("任务 #7"))
        assertTrue(text.contains("✔ 1. a"))
        assertTrue(text.contains("✘ 2. b"))
    }

    private fun task(vararg steps: TaskStep) =
        TaskItem(id = 7L, title = "查手机状态", steps = steps.toList(), createdAt = 0L, updatedAt = 0L)
}
