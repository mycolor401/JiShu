package dev.jishu.agent.tools

import dev.jishu.agent.core.Risk
import dev.jishu.agent.core.ToolRuntime
import dev.jishu.agent.core.ToolSpec
import org.json.JSONObject

/**
 * 专家委派：把子任务派发给一个"可委派"的专业角色执行并回收结论。
 * runner/rolesProvider 由 AppState 在 engine 建成后注入(闭包访问 engine + 角色库)，
 * 避免 registry 先于 engine 构造的循环依赖。
 */
class DelegateTaskTool : Tool {
    /** (roleId, task) -> 子角色执行结论；AppState 注入，内部做防递归检查。suspend 因为要跑子 Agent 循环。 */
    var runner: (suspend (String, String) -> String)? = null
    /** 当前可委派角色列表：Pair(角色id, 角色名) */
    var rolesProvider: () -> List<Pair<String, String>> = { emptyList() }

    override val spec = ToolSpec(
        name = "delegate_task",
        description = """把独立子任务派给专业角色（专家）执行并回收结论。""",
        schema = objectSchema(
            props = mapOf(
                "role" to prop("string", "专业角色名或 id(见可委派角色列表)"),
                "task" to prop("string", "子任务描述：要做什么、背景、目标、约束、期望产出，自包含写清"),
            ),
            required = listOf("role", "task"),
        ),
        risk = Risk.LOW,
    )

    override suspend fun run(args: JSONObject, rt: ToolRuntime): String {
        val r = runner ?: return "错误：委派执行器未初始化"
        val role = args.optString("role").trim()
        val task = args.optString("task").trim()
        if (role.isEmpty()) return "错误：role 不能为空"
        if (task.isEmpty()) return "错误：task 不能为空"
        val roles = rolesProvider()
        if (roles.isEmpty()) return "错误：当前没有可委派的专业角色(请在能力页-角色里启用并允许委派)"
        val matched = roles.firstOrNull { it.first == role || it.second == role }
            ?: return "错误：找不到可委派角色「$role」。当前可委派：${roles.joinToString("、") { it.second }}"
        return try {
            r(matched.first, task)
        } catch (e: Throwable) {
            "错误：委派「${matched.second}」执行失败：${e.message ?: e.javaClass.simpleName}"
        }
    }
}
