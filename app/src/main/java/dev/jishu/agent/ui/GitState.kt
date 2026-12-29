package dev.jishu.agent.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.jishu.agent.core.GitRepo
import dev.jishu.agent.core.Prefs
import dev.jishu.agent.mcp.McpManager
import dev.jishu.agent.mcp.McpStatus
import dev.jishu.agent.runtime.AndroidToolRuntime
import dev.jishu.agent.store.SessionRepo
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * 版本控制领域（AppState 拆分第 4 块 + 拆分第二轮第 7 步，见拆分方案 O/R/U 段）。
 *
 * 原来只有 4 个字段的空壳，git 逻辑散在 AppState 的 R 段（开关/仓库就绪/
 * 建分支）与 U 段（清理/状态/合并/回滚）；本步把两段 git 函数与字段原样
 * 搬入，AppState 留同名转发，调用点零改动。R 段的追问/无障碍、U 段的
 * 会话管理主体、团队 mergeTeamTask 的 gitRepo 使用都不在本步范围。
 *
 * 跨域依赖构造注入：gitRepo 在 AppState 里声明于本持有层之前（引擎组装段），
 * 可直接传值；session/shell 虽也声明在前，当前会话 id 与提示仍走 lambda
 * 延迟求值（与 ModelState 的 sessionIdProvider 同款），不把整个 SessionState/
 * UiShellState 塞进来。runtime() 是 AppState 的工厂函数，同样走
 * runtimeProvider lambda（与 EnvState/PluginState 同款）。
 *
 * [mcp]/[mcpStatuses] 与 git 无关，是随方案 O 段（git 持有与 mcp 字段同段）
 * 一并迁入的字段；refreshMcp 逻辑不在本步范围，仍留在 AppState，经转发
 * 读写这两份字段，后续尾巴分流时再定去向。
 *
 * 原 private 的 ensureProjectInited/ensureProjectGit/worktreePathFor/
 * prepareBranchWorkspace/cleanupSessionGit 在此为公开，AppState 以 private
 * 转发保持原可见性（团队派遣/会话创建/删除等 AppState 内调用点不变）；
 * gitEnabled/githubEnabled/mcpStatuses 在此可写，AppState 转发层收紧为
 * private set，外部可见性与拆分前一致。
 *
 * [showRollback] 严格说是 UI 弹窗开关，但它的语义就是 git 回滚面板，
 * 放这里比放 UiShellState 更贴近使用方（GitTool 与回滚按钮都读它）。
 */
class GitState(
    private val prefs: Prefs,
    private val repo: SessionRepo,
    private val scope: CoroutineScope,
    private val gitRepo: GitRepo,
    /** 工具运行时（原 AppState.runtime()，lambda 延迟求值）。 */
    private val runtimeProvider: () -> AndroidToolRuntime,
    /** 当前会话 id（原 session.sessionId，lambda 延迟求值）。 */
    private val sessionIdProvider: () -> Long,
    /** 界面提示（原 shell.notice 赋值）。 */
    private val onNotice: (String) -> Unit,
) {
    /** 当前分支名，git 工具与顶栏 chip 都读它 */
    var currentBranch by mutableStateOf("main")

    /** 工作区是否有未提交改动（决定「撤回」按钮是否可用） */
    var gitDirty by mutableStateOf(false)

    /** git 命令执行中：防连点重复执行 */
    var gitBusy by mutableStateOf(false)

    /** 回滚确认面板是否展开 */
    var showRollback by mutableStateOf(false)

    /** MCP 管理器与各服务器连通状态（随 O 段迁入，见类头说明）。 */
    val mcp = McpManager(prefs)
    var mcpStatuses by mutableStateOf<List<McpStatus>>(emptyList())

    /* ---- git / github 开关的 State 镜像 ----
     * prefs.gitEnabled 是 SharedPreferences 直读，不是 Compose State：
     * 开关 checked 直接绑它的话，点了视觉不动（要等别的事件触发重组才刷新），
     * 表现为"卡、不实时"。这里各维护一份 mutableStateOf 镜像，UI 读镜像，
     * setter 双写（prefs 持久化 + 镜像驱动重组）。 */
    var gitEnabled by mutableStateOf(prefs.gitEnabled)
    var githubEnabled by mutableStateOf(prefs.githubEnabled)

    fun applyGitEnabled(on: Boolean) {
        prefs.gitEnabled = on
        gitEnabled = on
        // 开启时顺手把项目就绪成 git 仓库：用户开了隔离，下一句新建会话就该直接生效。
        // ensureProjectInited 里 runtime() 构造 + git 探测是重 IO(proot 容器 shell)，
        // 之前同步跑在点击回调里，主线程被阻塞几百毫秒——开关"卡一下"的体感来源。
        // 挪到 IO 协程：UI 先翻转，仓库在后台就绪。
        if (on) scope.launch(Dispatchers.IO) { ensureProjectInited() }
    }

    fun applyGithubEnabled(on: Boolean) {
        prefs.githubEnabled = on
        githubEnabled = on
    }

    fun ensureProjectInited() {
        if (!prefs.gitEnabled) return
        val dir = prefs.projectDir
        if (dir.isBlank()) return
        val rt = runtimeProvider()
        if (!gitRepo.isRepo(rt, dir)) {
            val r = gitRepo.init(rt, dir)
            if (r.code == 0 || r.stdout.contains("GIT_OK_INITED")) prefs.projectGitInited = true
        } else {
            prefs.projectGitInited = true
        }
        gitRepo.ensureGitignore(rt, dir)
        // main 还没有任何提交时补一个初始快照，让 main 有 HEAD——worktree 切分支要靠它做 base
        if (prefs.projectGitInited && !gitRepo.hasHead(rt, dir)) {
            gitRepo.commit(rt, dir, "chore: 机枢初始快照")
        }
    }

    /**
     * 新建对话的分支+工作副本：从 main 切出 session-<id> 分支，复制一份完整工作副本到
     * <项目名>.<分支名> 目录（git worktree 与主仓库共享 .git），再回写会话的 branch/workdir。
     */
    /**
     * 确保项目是个可用的 git 仓库（主对话建分支、团队派遣共用）：
     * 不是仓库就地 init，补 .gitignore，没有 HEAD 就落一个初始快照。
     * 返回是否就绪（git 关闭/项目为空返回 false）。
     */
    fun ensureProjectGit(project: String): Boolean {
        if (!prefs.gitEnabled) return false
        if (project.isBlank()) return false
        val rt = runtimeProvider()
        if (!gitRepo.isRepo(rt, project)) {
            val r = gitRepo.init(rt, project)
            if (r.code == 0 || r.stdout.contains("GIT_OK_INITED")) prefs.projectGitInited = true
        }
        gitRepo.ensureGitignore(rt, project)
        if (!gitRepo.hasHead(rt, project)) gitRepo.commit(rt, project, "chore: 机枢初始快照")
        return true
    }

    /** worktree 放项目同级：项目名.分支名（主对话 session 分支与团队 team/ 分支同一套命名，永不互相覆盖）。 */
    fun worktreePathFor(project: String, branch: String): String {
        val projName = File(project).name
        val parent = File(project).parent ?: "/root"
        return parent + "/" + projName + "." + branch
    }

    fun prepareBranchWorkspace(sessionId: Long) {
        val project = prefs.projectDir
        if (!ensureProjectGit(project)) return
        val rt = runtimeProvider()
        val branch = "session-$sessionId"
        val workdir = worktreePathFor(project, branch)
        val r = gitRepo.worktreeAdd(rt, project, branch, workdir)
        if (r.code == 0 || r.stdout.contains("===GIT_RC=0===")) {
            repo.updateSessionBranch(sessionIdProvider(), branch, workdir)
            refreshGitStatus()
        }
    }

    /** 删除会话前清理其 git 分支与工作副本；main 主对话不动（主仓库不能删）。 */
    fun cleanupSessionGit(sessionId: Long) {
        val bw = repo.sessionBranchWorkdir(sessionId) ?: return
        val branch = bw.first
        val workdir = bw.second
        val project = prefs.projectDir
        if (project.isBlank() || branch.isBlank() || branch == "main") return
        val rt = runtimeProvider()
        if (workdir.isNotBlank()) gitRepo.worktreeRemove(rt, project, workdir)
        gitRepo.deleteBranch(rt, project, branch)
    }

    /** 刷新当前对话的 git 状态：所在分支 + 工作副本是否有未提交改动（供界面实时提醒）。 */
    fun refreshGitStatus() {
        val id = sessionIdProvider()
        val bw = repo.sessionBranchWorkdir(id)
        val branch = bw?.first?.ifBlank { "main" } ?: "main"
        val workdir = bw?.second ?: ""
        currentBranch = branch
        if (branch == "main" || workdir.isBlank()) { gitDirty = false; return }
        scope.launch(Dispatchers.IO) {
            gitDirty = gitRepo.status(runtimeProvider(), workdir).isNotBlank()
        }
    }

    /** 当前对话工作副本的提交历史（oid + 标题），供回退选择。 */
    fun gitLog(): List<Pair<String, String>> {
        val id = sessionIdProvider()
        val workdir = repo.sessionBranchWorkdir(id)?.second?.takeIf { it.isNotBlank() } ?: return emptyList()
        val r = gitRepo.log(runtimeProvider(), workdir, 30)
        if (r.code != 0) return emptyList()
        return r.stdout.lines().filter { it.isNotBlank() }.mapNotNull { line ->
            val t = line.trim()
            val oid = t.substringBefore(' ').takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val msg = t.substringAfter(' ', "").ifBlank { "(无标题)" }
            oid to msg
        }
    }

    /** 把当前对话的分支合并回 main：先只读预检冲突，干净才真正合并；main 对话不可合并。 */
    /**
     * 把当前对话的分支合并回 main：先只读预检冲突，干净才真正合并；main 对话不可合并。
     *
     * 合并前必须先提交工作副本的改动。`git worktree add -b session-x` 只是把分支指到 main，
     * 之后所有工具改动都停留在工作区里、从未 commit —— 直接 merge 会得到
     * `Already up to date.` 且 RC=0，代码判为成功、提示「已合并」，
     * 而 main 一个字节都没变。这是和团队任务同源的数据丢失点。
     */
    fun mergeCurrentToMain() {
        val id = sessionIdProvider()
        val bw = repo.sessionBranchWorkdir(id)
        val branch = bw?.first ?: ""
        val workdir = bw?.second ?: ""
        val project = prefs.projectDir
        if (branch.isBlank() || branch == "main" || project.isBlank()) {
            onNotice("只有项目对话能合并回主对话（main）"); return
        }
        if (gitBusy) { onNotice("另一个 git 操作正在进行"); return }
        gitBusy = true
        scope.launch(Dispatchers.IO) {
            try {
                val rt = runtimeProvider()
                if (workdir.isNotBlank()) {
                    runCatching { gitRepo.commitAllIfDirty(rt, workdir, "session($branch): 合并前快照") }
                }
                val chk = gitRepo.mergeCheck(rt, project, branch)
                when (chk.code) {
                    0 -> {
                        val m = gitRepo.merge(rt, project, branch, "merge: " + branch + " -> main")
                        onNotice(if (m.code == 0 || m.stdout.contains("===GIT_RC=0==="))
                            "已合并 " + branch + " 到 main"
                        else "合并失败：" + m.stdout.substringBefore("===GIT_RC=").take(200))
                    }
                    1 -> onNotice("检测到冲突，已停止，未改动 main。可回主对话手动解决。" + chk.stdout.substringBefore("===GIT_RC=").take(200))
                    else -> onNotice("预检失败：" + chk.stdout.substringBefore("===GIT_RC=").take(200))
                }
            } catch (e: Exception) {
                onNotice("合并出错：" + e.message)
            } finally {
                gitBusy = false
                refreshGitStatus()
            }
        }
    }

    /** 回退当前对话工作副本到指定 commit（--hard 丢弃其后改动，需用户确认）。 */
    fun rollbackTo(commit: String) {
        val id = sessionIdProvider()
        val workdir = repo.sessionBranchWorkdir(id)?.second?.takeIf { it.isNotBlank() } ?: return
        if (gitBusy) { onNotice("另一个 git 操作正在进行"); return }
        gitBusy = true
        scope.launch(Dispatchers.IO) {
            try {
                val r = gitRepo.reset(runtimeProvider(), workdir, commit)
                onNotice(if (r.code == 0) "已回退到 " + commit else "回退失败：" + r.stderr.take(200))
            } catch (e: Exception) {
                onNotice("回退出错：" + e.message)
            } finally {
                gitBusy = false
                refreshGitStatus()
            }
        }
    }
}
