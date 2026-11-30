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
 * 会话任务单入口：plan / update / list。
 *
 * 状态落 DB（tasks 表），所以上下文被压缩、App 被杀重开，进度都还在 ——
 * 这是它区别于 note（自由文本）的地方：note 是给自己看的草稿，任务是给用户看的进度。
 */
class TaskTool(private val repo: SessionRepo) : Tool {

    override val spec = ToolSpec(
        "task",
        """会话任务清单。action：
plan 为多步骤任务建清单（title + steps 必填），3 个以上动作才建，一步能答完的不要建
update 勾某一步状态（step 从 1 起 + status），做完或失败立刻更新，不要攒到最后
list 查看本会话任务与进度
steps 多行文本，一行一步，按执行顺序；不要写「第1步」前缀，也不写「汇报结果」这类空步骤。""",
        objectSchema(
            mapOf(
                "action" to prop("string", "操作", listOf("plan", "update", "list")),
                "title" to prop("string", "任务名，20 字以内（plan 用）"),
                "steps" to prop("string", "步骤清单，一行一步（plan 用）"),
                "task_id" to prop("integer", "任务编号，不传则用本会话最新的（update 用）"),
                "step" to prop("integer", "步骤序号，从 1 开始（update 用）"),
                "status" to prop("string", "新状态（update 用）", listOf("running", "done", "failed")),
                "detail" to prop("string", "关键结果或失败原因，一两句（update 用）"),
            ),
            listOf("action"),
        ),
        Risk.LOW,
    )

    override suspend fun run(args: JSONObject, rt: ToolRuntime): String {
        val action = args.optString("action").trim().lowercase()
        return when (action) {
            "plan" -> plan(args, rt)
            "update" -> update(args, rt)
            "list" -> list(rt)
            else -> throw ToolError("action 只支持 plan/update/list，收到「$action」")
        }
    }

    private fun plan(args: JSONObject, rt: ToolRuntime): String {
        val title = args.optString("title").trim()
        val steps = TaskLogic.parseStepList(args.optString("steps"))
        if (title.isEmpty()) throw ToolError("title 不能为空：用一句话概括这次要达成的目标")
        if (steps.isEmpty()) throw ToolError("steps 解析后为空：请一行写一步，例如「打开设置\\n找到电池\\n读出电量」")
        val id = repo.createTask(rt.sessionId, title, steps)
        val task = TaskItem(id, title, steps.map { TaskStep(it) }, 0L, 0L)
        return "已建立任务，共 ${steps.size} 步：\n${TaskLogic.render(task)}\n\n" +
            "开始做第 1 步；做完（或失败）立刻用 task(action=\"update\") 更新那一步的状态，不要攒到最后一起标。"
    }

    private fun update(args: JSONObject, rt: ToolRuntime): String {
        val tasks = repo.listTasks(rt.sessionId)
        if (tasks.isEmpty()) {
            throw ToolError("本会话还没有任务，先 task(action=\"plan\") 建立计划再更新")
        }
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

    private fun list(rt: ToolRuntime): String {
        val tasks = repo.listTasks(rt.sessionId)
        if (tasks.isEmpty()) {
            return "本会话还没有任务。多步骤指令可以先用 task(action=\"plan\") 建计划。"
        }
        return tasks.joinToString("\n\n") { TaskLogic.render(it) }
    }
}
