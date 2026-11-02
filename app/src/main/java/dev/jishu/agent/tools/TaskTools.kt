package dev.jishu.agent.tools

import dev.jishu.agent.core.Risk
import dev.jishu.agent.core.StepState
import dev.jishu.agent.core.TaskItem
import dev.jishu.agent.core.TaskLogic
import dev.jishu.agent.core.TaskStep
import dev.jishu.agent.core.ToolRuntime
import dev.jishu.agent.core.ToolSpec
import dev.jishu.agent.store.SessionRepo
import org.json.JSONObject

/**
 * 会话任务工具：把用户的一句指令落成可勾选的步骤清单。
 *
 * 状态落 DB（tasks 表），所以上下文被压缩、App 被杀重开，进度都还在 ——
 * 这是它区别于 note（自由文本）的地方：note 是给自己看的草稿，任务是给用户看的进度。
 */
class TaskPlanTool(private val repo: SessionRepo) : Tool {
    override val spec = ToolSpec(
        "task_plan",
        """为一个多步骤指令建立任务清单，之后每完成一步用 task_update 勾掉。
什么时候用：目标需要 3 个以上动作（查资料+改文件+验证、装应用+配权限+试跑）时，先建计划再动手；
一步就能答完的事（问电量、算个数、单次查询）不要建，否则是给用户添噪音。
steps 用多行文本，一行一步，按真实执行顺序写，不要写「第1步」这种前缀，也不要写进「汇报结果」这类空步骤。""",
        objectSchema(
            props = mapOf(
                "title" to prop("string", "任务名，概括这次要达成什么，20 字以内"),
                "steps" to prop("string", "步骤清单，一行一步，按执行顺序"),
            ),
            required = listOf("title", "steps"),
        ),
        Risk.LOW,
    )

    override suspend fun run(args: JSONObject, rt: ToolRuntime): String {
        val title = args.optString("title").trim()
        val steps = TaskLogic.parseStepList(args.optString("steps"))
        if (title.isEmpty()) throw ToolError("title 不能为空：用一句话概括这次要达成的目标")
        if (steps.isEmpty()) throw ToolError("steps 解析后为空：请一行写一步，例如「打开设置\\n找到电池\\n读出电量」")
        val id = repo.createTask(rt.sessionId, title, steps)
        val task = TaskItem(id, title, steps.map { TaskStep(it) }, 0L, 0L)
        return "已建立任务，共 ${steps.size} 步：\n${TaskLogic.render(task)}\n\n" +
            "开始做第 1 步；做完（或失败）立刻用 task_update 更新那一步的状态，不要攒到最后一起标。"
    }
}

class TaskUpdateTool(private val repo: SessionRepo) : Tool {
    override val spec = ToolSpec(
        "task_update",
        """更新任务中某一步的状态。step 是步骤序号（从 1 开始，对应 task_plan 里的行号）。
status 取 running（开始做）/ done（做完了）/ failed（做不了）。某步执行失败就标 failed 并说明原因，
不要跳过不标 —— 未标的步骤会让用户以为还没做完。不传 task_id 时更新本会话最新的任务。
detail 写这一步的关键结果（如「已装 JDK 21，java -version 正常」）或失败原因（如「磁盘空间不足」），
一两句话就够，用户点开步骤时能看到，别把整段输出都塞进来。""",
        objectSchema(
            props = mapOf(
                "task_id" to prop("integer", "任务编号；不传则用本会话最新的任务"),
                "step" to prop("integer", "步骤序号，从 1 开始"),
                "status" to prop("string", "新状态", listOf("running", "done", "failed")),
                "detail" to prop("string", "这一步的关键结果或失败原因，一两句话；用户点开步骤时可见"),
            ),
            required = listOf("step", "status"),
        ),
        Risk.LOW,
    )

    override suspend fun run(args: JSONObject, rt: ToolRuntime): String {
        val tasks = repo.listTasks(rt.sessionId)
        if (tasks.isEmpty()) throw ToolError("本会话还没有任务，先调用 task_plan 建立计划再更新")
        val wantId = args.optInt("task_id", 0)
        val task = if (wantId > 0) {
            tasks.firstOrNull { it.id == wantId.toLong() }
                ?: throw ToolError(
                    "没有编号为 $wantId 的任务。本会话现有：" +
                        tasks.joinToString("、") { "#${it.id} ${it.title}" }
                )
        } else tasks.last()

        val idx = args.optInt("step", 0)
        val state = StepState.of(args.optString("status"))
        if (state == StepState.PENDING) throw ToolError("status 只支持 running / done / failed")
        val detail = args.optString("detail").trim().ifBlank { null }
        val updated = TaskLogic.applyStepUpdate(task.steps, idx, state, detail)
            ?: throw ToolError("步骤序号 $idx 超出范围：这个任务只有 ${task.steps.size} 步")

        repo.updateTaskSteps(task.id, updated)
        val now = task.copy(steps = updated, updatedAt = System.currentTimeMillis())
        val tail = when {
            now.finished && now.failedCount > 0 ->
                "\n任务收尾：有 ${now.failedCount} 步失败，最终回复里要说明是哪几步、卡在哪。"
            now.finished ->
                "\n全部步骤完成，给出结论后停手。"
            else ->
                "\n下一步：" + now.currentIndex.let { i ->
                    if (i < 0) "-" else "${i + 1}. ${now.steps[i].title}"
                }
        }
        return TaskLogic.render(now) + tail
    }
}

class TaskListTool(private val repo: SessionRepo) : Tool {
    override val spec = ToolSpec(
        "task_list",
        "查看本会话的任务与进度。长任务中途、或上下文被压缩后不确定做到第几步，用它确认，不要凭记忆猜。",
        objectSchema(emptyMap(), emptyList()),
        Risk.LOW,
    )

    override suspend fun run(args: JSONObject, rt: ToolRuntime): String {
        val tasks = repo.listTasks(rt.sessionId)
        if (tasks.isEmpty()) return "本会话还没有任务。多步骤指令可以先用 task_plan 建计划。"
        return tasks.joinToString("\n\n") { TaskLogic.render(it) }
    }
}
