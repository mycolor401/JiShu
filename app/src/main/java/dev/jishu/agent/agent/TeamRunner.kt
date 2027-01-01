package dev.jishu.agent.agent

import android.content.Context
import dev.jishu.agent.core.AgentEvent
import dev.jishu.agent.core.ApprovalBus
import dev.jishu.agent.core.ApprovalDecision
import dev.jishu.agent.core.MemoryStore
import dev.jishu.agent.core.Prefs
import dev.jishu.agent.core.safe
import dev.jishu.agent.tools.ToolRegistry
import dev.jishu.agent.store.SessionRepo
import dev.jishu.agent.store.TeamRepo
import dev.jishu.agent.store.TeamTask
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collect
import java.io.File

/**
 * 多 Agent 团队·子执行引擎（CodeForge 移植）。
 *
 * 一个任务一个独立 [AgentEngine] 实例 + 一个临时会话：
 *  - 模型按档位解析后写进会话（引擎的 profileFor 自动生效）；
 *  - 分支/worktree 工作目录写进会话（工具链的 sessionBranchWorkdir 自动定位）；
 *  - 任务书拼进系统提示，告诉子 Agent 只干这一件事；
 *  - 裁剪掉 dispatch_team / delegate_task，子 Agent 不能再派遣别人（防递归）。
 *
 * 为什么每个任务新建引擎而不是复用主引擎：主引擎的 currentCharacterId、
 * teamTaskBrief、bannedTools 都是实例字段，多任务并行必须互相隔离。
 */
class TeamRunner(
    private val ctx: Context,
    private val prefs: Prefs,
    private val repo: SessionRepo,
    private val teamRepo: TeamRepo,
    private val registry: ToolRegistry,
    private val filesDir: File,
    private val cacheDir: File,
    private val memory: MemoryStore,
) {
    data class TaskOutcome(val ok: Boolean, val summary: String)

    /** 子 Agent 禁用的工具：再派遣团队/再委派角色都会造成递归爆炸。 */
    private val banned = setOf("dispatch_team", "delegate_task")

    /**
     * 跑一个团队任务，返回最终结论。
     *
     * @param profileId 生效的模型档案 id（派遣时按 CODE/TEST/DOCS/RESEARCH 分档解析，空=主对话当前模型）
     * @param branch    独立分支名（team/<taskId>）
     * @param workdir   worktree 工作目录（子 Agent 的全部文件操作都发生在这里）
     */
    suspend fun runTask(
        task: TeamTask,
        profileId: String,
        branch: String,
        workdir: String,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    ): TaskOutcome {
        // 临时会话：分支 + 工作目录 + 模型三件套写进去，引擎/工具链按 sessionId 自动取用
        val session = repo.createSession(
            title = "团队·${task.title}",
            branch = branch,
            workdir = workdir,
            characterId = task.characterId,
        )
        if (profileId.isNotBlank()) repo.setSessionModel(session, profileId)

        // 独立引擎实例：并行任务互不踩状态
        val engine = AgentEngine(ctx, prefs, repo, registry, filesDir, cacheDir, memory).apply {
            teamTaskBrief = buildBrief(task, branch, workdir)
            bannedTools = banned
            // 绑了专家角色：子引擎切到该角色，activeCharacterBlock 会自动把
            // 人设/性格/世界书拼进系统提示——子 Agent 以专家身份干活
            if (task.characterId.isNotBlank()) currentCharacterId = task.characterId
        }

        val sb = StringBuilder()
        var ok = false
        try {
            kotlinx.coroutines.withTimeout(timeoutMs) {
                engine.run(session, task.instruction).collect { ev ->
                    when (ev) {
                        is AgentEvent.AssistantDone -> {
                            sb.clear(); sb.append(ev.message.content); ok = true
                        }
                        is AgentEvent.Error -> sb.append("\n[子任务出错] ${ev.message}")
                        // 子任务审批转发主队列（弹窗/中枢卡同口径），裁决回填本引擎；
                        // 无 UI handler 时立即 TIMEOUT，不挂满 30 分钟任务时限
                        is AgentEvent.ApprovalNeeded -> {
                            val req = ev.request
                            if (!ApprovalBus.forward(req, engine::resolveApproval)) {
                                engine.resolveApproval(req.token, ApprovalDecision.TIMEOUT)
                            }
                        }
                        else -> {}
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e // 取消是正常交棒（用户停任务/杀进程），原样抛给上层
        } catch (e: Exception) {
            sb.append("\n[子任务异常] ${e.javaClass.simpleName}：${e.message}")
        } finally {
            ApprovalBus.cancelSession(session)
            // 临时会话只是任务的跑腿壳：结论已收进 TeamTask.result，产出在 worktree 里，壳可以删
            safe("team.tmpSession.delete", Unit) { repo.deleteSession(session) }
        }
        return TaskOutcome(ok, sb.toString().trim().ifBlank { if (ok) "(子 Agent 未给出文字结论)" else "(子 Agent 未产出)" })
    }

    /** 任务书：拼在子 Agent 系统提示末尾的「最高指示」。 */
    private fun buildBrief(task: TeamTask, branch: String, workdir: String): String = buildString {
        appendLine("【团队任务书·最高优先级】你是主对话派遣出的子执行 Agent，不是主助手。")
        if (task.characterId.isNotBlank()) {
            appendLine("- 你以绑定的专家角色身份执行本任务：保持该角色的专业视角与行文风格，但任务书指令优先。")
        }
        appendLine("- 任务类型：${task.type}；任务标题：${task.title}")
        appendLine("- 你独占独立 git 分支「$branch」和独立工作目录「$workdir」，所有文件操作只发生在这里，绝不碰主对话的工作区。")
        appendLine("- 只干这一件任务，干完用一段简短文字汇报：改了什么、产出在哪、验证结果。不要展开无关工作。")
        appendLine("- 禁止派遣其他 Agent：不可调用 dispatch_team 或 delegate_task，一切自己完成。")
        appendLine("- 遇到阻塞（缺依赖/权限/信息不足）时，把阻塞点和已完成的部分写进结论，不要空转。")
        appendLine("- 工作目录：$workdir")
    }

    companion object {
        /** 单任务整体超时：默认 30 分钟。子 Agent 跑飞也只会占一个并行额度到点为止。 */
        const val DEFAULT_TIMEOUT_MS = 30 * 60 * 1000L
    }
}
