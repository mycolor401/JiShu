package dev.jishu.agent.tools

import dev.jishu.agent.core.Risk
import dev.jishu.agent.core.ToolRuntime
import dev.jishu.agent.core.ToolSpec
import org.json.JSONObject

/** 派遣任务规格：主对话 AI 填 goal + 一组 tasks，执行器负责分档模型/并行度/分支分配。 */
data class TeamTaskSpec(
    val title: String,
    val instruction: String,
    /** CODE=写代码/重构 TEST=测试 DOCS=文档 RESEARCH=调研。决定模型分档。 */
    val type: String = "CODE",
    /** 单任务手动指定模型（仅本次生效）：模型名或档案 id，空=按 type 分档自动解析。 */
    val model: String = "",
    /** 单任务绑定的专家角色 id（子 Agent 带人设干活）；空=无人设的工程师。 */
    val characterId: String = "",
)

/**
 * 多 Agent 团队派遣（CodeForge 移植）：把一批可并行的子任务派给多个子 Agent，
 * 每个子 Agent 独占独立 git 分支 + worktree 工作目录，干完由主对话逐个审查合并。
 *
 * 工具本身只做参数解析与转发；分档模型、全局并行度配额、每项目分支上限检查 +
 * 自动无损清理、单任务手动指定模型，都在执行器（AppState.TeamExecutor）里做。
 *
 * dispatcher 由 AppState 注入（闭包访问 teamRepo/prefs/git），避免工具层反向依赖 ui 包。
 */
class DispatchTeamTool : Tool {
    /** (goal, tasks) -> 人类可读的派遣结果（任务 id 清单 + 排队/运行状态）。suspend：要建分支、查配额。 */
    var dispatcher: (suspend (String, List<TeamTaskSpec>) -> String)? = null

    override val spec = ToolSpec(
        name = "dispatch_team",
        description = """派遣多个子 Agent 并行完成一个开发目标（一个项目内、独立 git 分支隔离）。
适合：目标可拆成多个相对独立的子任务（如「重构模块A + 给模块B补测试 + 更新文档」），并行提速。
每个子任务必须自包含（写清背景、目标、约束、期望产出），子 Agent 看不到当前对话上下文。
type 按任务性质选：CODE=写代码/重构（强模型），TEST=测试/调研（中档模型），DOCS=文档/翻译（轻量模型）。
role 可选：填专家角色 id，子 Agent 会以该专家的人设执行任务（如测试任务派给测试专家）；不填则是无人设的工程师。
派遣后子 Agent 在独立分支工作，完成后进入待审查队列，由用户在主对话里逐个审查合并。
返回任务 id 清单与调度状态。不要用来派一句话就能答完的小事。""",
        schema = objectSchema(
            props = mapOf(
                "goal" to prop("string", "本轮派遣要完成的总体目标（一句话说清要达成什么）"),
                "tasks" to prop(
                    "array",
                    """子任务清单，每项 {title: 标题, instruction: 自包含任务书, type: CODE|TEST|DOCS|RESEARCH, model: 可选·仅本次生效的模型名或id, role: 可选·专家角色id，子Agent以该人设执行}""",
                ),
            ),
            required = listOf("goal", "tasks"),
        ),
        risk = Risk.MEDIUM,
    )

    override suspend fun run(args: JSONObject, rt: ToolRuntime): String {
        val d = dispatcher ?: return "错误：团队派遣执行器未初始化"
        val goal = args.optString("goal").trim()
        if (goal.isEmpty()) return "错误：goal 不能为空"
        val arr = args.optJSONArray("tasks")
        if (arr == null || arr.length() == 0) return "错误：tasks 不能为空（至少一个子任务）"
        if (arr.length() > MAX_TASKS) return "错误：单次最多派遣 $MAX_TASKS 个子任务（收到 ${arr.length()} 个）"

        val specs = buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val title = o.optString("title").trim()
                val instruction = o.optString("instruction").trim()
                if (title.isEmpty() || instruction.isEmpty()) continue
                val type = o.optString("type").trim().uppercase().ifEmpty { "CODE" }
                    .let { if (it in setOf("CODE", "TEST", "DOCS", "RESEARCH")) it else "CODE" }
                add(TeamTaskSpec(title, instruction, type, o.optString("model").trim(), o.optString("role").trim()))
            }
        }
        if (specs.isEmpty()) return "错误：tasks 解析失败——每项都要有非空 title 和 instruction"
        return try {
            d(goal, specs)
        } catch (e: Throwable) {
            "错误：团队派遣失败：${e.message ?: e.javaClass.simpleName}"
        }
    }

    companion object {
        /** 单次派遣上限：防模型一次倒一堆任务把并行度/分支额度占满。 */
        const val MAX_TASKS = 8
    }
}
