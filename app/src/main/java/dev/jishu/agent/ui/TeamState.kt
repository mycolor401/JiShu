package dev.jishu.agent.ui

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.jishu.agent.agent.TeamRunner
import dev.jishu.agent.core.GitRepo
import dev.jishu.agent.core.MemoryStore
import dev.jishu.agent.core.Prefs
import dev.jishu.agent.core.encodeSessionBinding
import dev.jishu.agent.runtime.AndroidToolRuntime
import dev.jishu.agent.store.SessionRepo
import dev.jishu.agent.store.TeamRepo
import dev.jishu.agent.store.TeamTask
import dev.jishu.agent.tools.TeamTaskSpec
import dev.jishu.agent.tools.ToolRegistry
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 多 Agent 团队领域（AppState 拆分第二轮第 8 步，见拆分方案 I 段）。
 *
 * 字段与逻辑原样自 AppState 搬入（含 teamRepo/teamRunner 的持有），AppState
 * 留同名转发，调用点零改动。持有层在 AppState 里的声明位置不变（engine
 * 组装 init 之后）：DispatchTeamTool 的 dispatcher 闭包仍指向 AppState 的
 * teamDispatch 转发，闭包只在工具被调用时求值，那时 team 已构造完成，
 * 与拆分前闭包访问其后声明的 teamRepo 同理。
 *
 * 跨域依赖构造注入：ctx/prefs/repo/registry/memory/gitRepo/scope 在声明处
 * 之前已就绪，直接传值；session/shell/git 持有层声明在本段之后，构造时
 * 还不存在，故当前会话 id、界面提示、git 就绪/worktree 路径/gitBusy/
 * 合并后刷新都走 lambda 延迟求值（与 ModelState/GitState 同款）。
 * notifyTeamStatus/cancelTeamNotify 在 M 域（导航/Hub/通知）未拆，
 * 同样以回调注入，步 9 拆 M 域时再改指。
 * teamTasks/teamConflict 在此可写，AppState 转发层收紧为 private set，
 * 外部可见性与拆分前一致；原 private 的 resolveTeamModel/tierModel/
 * scheduleTeamTask/runTeamTask/teamCleanupStaleBranches/loadTeamConflictsNow
 * 在此仍为 private（AppState 内部无调用点，无需转发）。
 */
class TeamState(
    private val ctx: Context,
    private val prefs: Prefs,
    private val repo: SessionRepo,
    private val registry: ToolRegistry,
    private val memory: MemoryStore,
    private val gitRepo: GitRepo,
    private val scope: CoroutineScope,
    /** 当前会话 id（原 session.sessionId，lambda 延迟求值）。 */
    private val sessionIdProvider: () -> Long,
    /** 工具运行时（原 AppState.runtime()，lambda 延迟求值）。 */
    private val runtimeProvider: () -> AndroidToolRuntime,
    /** 界面提示（原 shell.notice 赋值）。 */
    private val onNotice: (String) -> Unit,
    /** 确保项目 git 就绪（GitState.ensureProjectGit，lambda 延迟求值）。 */
    private val ensureProjectGit: (String) -> Boolean,
    /** worktree 路径（GitState.worktreePathFor，lambda 延迟求值）。 */
    private val worktreePathFor: (String, String) -> String,
    /** git 操作防重入标记的读（GitState.gitBusy，lambda 延迟求值）。 */
    private val isGitBusy: () -> Boolean,
    /** git 操作防重入标记的写（GitState.gitBusy，lambda 延迟求值）。 */
    private val setGitBusy: (Boolean) -> Unit,
    /** 合并后刷新 git 状态（GitState.refreshGitStatus，lambda 延迟求值）。 */
    private val refreshGitStatus: () -> Unit,
    /** 任务状态通知（M 域 notifyTeamStatus，未拆，回调注入）。 */
    private val notifyTeamStatus: (String, String) -> Unit,
    /** 取消任务状态通知（M 域 cancelTeamNotify，未拆，回调注入）。 */
    private val cancelTeamNotify: (String, String) -> Unit,
) {
    /** git 操作防重入标记（原 git.gitBusy，经回调读写 GitState 的同一份状态）。 */
    private var gitBusy: Boolean
        get() = isGitBusy()
        set(v) { setGitBusy(v) }

    /* ================= 多 Agent 团队（CodeForge 移植） =================
     * 一个项目内多个子 Agent 在独立 git 分支 + worktree 并行干活：
     * 模型分三档按任务类型自动分配；全局并行度配额（所有项目共享）；
     * 每项目分支上限，派遣前自动无损清理；单任务可手动指定模型；
     * 子 Agent 干完进 REVIEWED，由主对话逐个审查合并。 */

    val teamRepo = TeamRepo(repo.db)
    private val teamRunner = TeamRunner(
        ctx, prefs, repo, teamRepo, registry,
        File(ctx.filesDir.absolutePath), File(ctx.cacheDir.absolutePath), memory,
    )

    /** 看板用的任务列表（按项目聚合，跨会话）。 */
    var teamTasks by mutableStateOf<List<TeamTask>>(emptyList())

    /** 运行中/排队中任务的 Job：停任务、取消用。 */
    private val teamJobs = mutableMapOf<String, Job>()

    /** 当前正在跑的子 Agent 数（全局计数，配合 teamMaxParallel 轮询排队，额度改动即时生效）。 */
    private val teamRunning = java.util.concurrent.atomic.AtomicInteger(0)

    /** 刷新团队任务缓存。派遣/状态变化/审查操作后调用。 */
    fun refreshTeamTasks() {
        val project = prefs.projectDir
        scope.launch {
            val list = withContext(Dispatchers.IO) {
                if (project.isBlank()) emptyList() else teamRepo.listByProject(project)
            }
            teamTasks = list
        }
    }

    /**
     * 模型分档解析：CODE→强模型；TEST→中档；DOCS/RESEARCH→轻量。
     * 逐级回退：轻空→中、中空→强、强空→空串（引擎回退主对话当前模型）。
     * spec.model 非空（派遣确认里手动指定）时优先，仅本次生效。
     *
     * 返回的是**会话绑定串**（`id` 或 `id|子模型名`，见 [encodeSessionBinding]），
     * 直接喂给 [dev.jishu.agent.store.SessionRepo.setSessionModel]，
     * 引擎侧 [dev.jishu.agent.core.resolveSessionProfile] 负责解析——与主对话的会话绑定走同一条通路，
     * 不必为团队模式另写一套模型选择逻辑。
     */
    private fun resolveTeamModel(type: String, manual: String = ""): String {
        if (manual.isNotBlank()) {
            val raw = manual.trim()
            // 1) 档案 id：直接用
            prefs.profiles.firstOrNull { it.id == raw }?.let { return it.id }
            // 2) 模型名（默认模型或清单里的子模型）：绑到那个档案并带上模型名，
            //    这样同一个档案下换子模型也生效（以前只认档案默认模型）
            prefs.profiles.firstOrNull { it.model == raw || raw in it.models }?.let { p ->
                return encodeSessionBinding(p.id, if (raw == p.model) "" else raw)
            }
            // 3) 档案名：按默认模型用
            prefs.profiles.firstOrNull { it.name == raw }?.let { return it.id }
            // 4) 全都匹配不到（手打错名字）：回退分档解析。
            //    绝不能把一个非档案 id 写进会话——引擎 profileFor 找不到会静默回退当前模型，
            //    用户以为指定成功了，实际跑的是别的模型。
            return tierModel(type)
        }
        return tierModel(type)
    }

    /** 按任务类型取分档绑定串，逐级回退；全空返回空串（引擎回退主对话当前模型）。 */
    private fun tierModel(type: String): String = when (type) {
        TeamTask.TYPE_CODE -> prefs.teamModelStrong
        TeamTask.TYPE_TEST -> prefs.teamModelMedium.ifBlank { prefs.teamModelStrong }
        else -> prefs.teamModelLight
            .ifBlank { prefs.teamModelMedium }
            .ifBlank { prefs.teamModelStrong }
    }

    /**
     * 派遣一批子任务（DispatchTeamTool 与看板 UI 共用入口）。
     * 返回人类可读结果：任务 id 清单 + 调度状态；额度不足时返回错误与清理情况。
     */
    suspend fun teamDispatch(goal: String, specs: List<TeamTaskSpec>): String {
        if (!prefs.gitEnabled) return "错误：多 Agent 团队依赖 git 分支隔离，请在能力页「多 Agent 团队与 Git」卡片里开启 git 分支隔离"
        val project = prefs.projectDir
        if (project.isBlank()) return "错误：未设置项目目录（设置里指定后再派遣）"
        // 项目还不是 git 仓库就地初始化：团队模式的第一站（与主对话建分支共用同一就绪逻辑）
        if (!ensureProjectGit(project)) return "错误：git 就绪失败，请检查项目目录权限"

        // 分支上限检查：超额先自动无损清理已终结任务的残留分支，仍超额才拒绝
        val limit = prefs.teamMaxBranches
        var cleaned = 0
        if (teamRepo.activeBranchCount(project) + specs.size > limit) {
            cleaned = teamCleanupStaleBranches(project)
        }
        val active = teamRepo.activeBranchCount(project)
        if (active + specs.size > limit) {
            return "错误：分支额度不足——项目「${File(project).name}」上限 $limit 个并行分支，" +
                "当前占用 $active，本批 $specs.size（已自动清理 $cleaned 个残留分支仍超额）。" +
                "请先到能力页看板合并或停止部分任务。"
        }

        // 逐任务落 PENDING：分支名 team/<id>，模型按档位（或手动指定）解析
        val created = specs.map { spec ->
            val id = "t-" + java.util.UUID.randomUUID().toString().take(8)
            teamRepo.insert(
                TeamTask(
                    id = id,
                    sessionId = sessionIdProvider(),
                    projectDir = project,
                    title = spec.title,
                    instruction = spec.instruction,
                    type = spec.type,
                    status = TeamTask.STATUS_PENDING,
                    branch = "team/$id",
                    modelId = resolveTeamModel(spec.type, spec.model),
                    characterId = spec.characterId,
                )
            )
            id
        }
        refreshTeamTasks()
        created.forEach { scheduleTeamTask(it) }

        val running = teamRunning.get().coerceAtMost(prefs.teamMaxParallel)
        val queued = created.size - running
        val lines = created.mapNotNull { id -> teamRepo.get(id)?.let { "${it.id} ${it.title}（${it.type}）" } }
        return "已派遣 ${created.size} 个子任务（目标：$goal）。\n" +
            "并行上限 ${prefs.teamMaxParallel}：$running 个已启动${if (queued > 0) "，$queued 个排队等待" else ""}。\n" +
            lines.joinToString("\n") + "\n" +
            "子 Agent 在独立分支工作，完成后进待审查队列，由你逐个审查合并。"
    }

    /** 调度一个任务：轮询等并行额度（全局配额），拿到就跑。 */
    private fun scheduleTeamTask(id: String) {
        val job = scope.launch {
            // 排队等待全局并行额度：轮询而非 Semaphore，teamMaxParallel 改动即时生效
            while (teamRunning.get() >= prefs.teamMaxParallel) { delay(400) }
            teamRunning.incrementAndGet()
            try {
                runTeamTask(id)
            } finally {
                teamRunning.decrementAndGet()
            }
        }
        teamJobs[id] = job
        // 条件删除：打回重做会在旧 job 收尾前注册新 job，直接 remove(id) 会把新 job 误删导致停不掉
        job.invokeOnCompletion { if (teamJobs[id] === job) teamJobs.remove(id) }
    }

    /** 跑一个任务：建 worktree → 子引擎执行 → 状态回流（REVIEWED/回退重排/FAILED）。 */
    private suspend fun runTeamTask(id: String) {
        val task = teamRepo.get(id) ?: return
        teamRepo.update(id) { it.copy(status = TeamTask.STATUS_RUNNING) }
        refreshTeamTasks()
        val rt = runtimeProvider()
        val project = task.projectDir
        val workdir = worktreePathFor(project, task.branch)
        /*
         * 挂工作副本：首轮建分支，重试复用已有分支。
         *
         * 重试时分支一定还在（`git worktree remove` 只摘挂载、不删分支），
         * 若还用 `-b` 会 `fatal: a branch named 'team/x' already exists`（实测 RC=255），
         * 子 Agent 就会在不存在、或残留上一轮内容的目录里干活。
         */
        var wr = gitRepo.worktreeAdd(rt, project, task.branch, workdir, createBranch = task.retries == 0)
        if (wr.code != 0 && !wr.stdout.contains("===GIT_RC=0===")) {
            // 老分支残留了挂载记录：先摘掉再挂（仍不新建分支）
            gitRepo.worktreeRemove(rt, project, workdir)
            wr = gitRepo.worktreeAdd(rt, project, task.branch, workdir, createBranch = false)
        }
        if (wr.code != 0 && !wr.stdout.contains("===GIT_RC=0===")) {
            // 挂不上就别让子 Agent 裸跑：没有隔离工作区的改动会落到主仓库，破坏前提
            teamRepo.update(id) {
                it.copy(
                    status = TeamTask.STATUS_FAILED,
                    result = "工作副本创建失败：${wr.stdout.take(300)}",
                )
            }
            refreshTeamTasks()
            notifyTeamStatus(id, TeamTask.STATUS_FAILED)
            return
        }
        teamRepo.update(id) { it.copy(workdir = workdir) }

        val outcome = teamRunner.runTask(task, task.modelId, task.branch, workdir)
        val brief = outcome.summary.take(2000)
        if (outcome.ok) {
            /*
             * 必须把 worktree 里的改动提交到任务分支，否则「合并」是空操作。
             *
             * 实测：worktree 里改了文件但没 commit，`git merge --no-ff team/x` 返回
             * "Already up to date." 且 RC=0 —— 调用方据此判定成功、标记 MERGED、
             * 然后 worktree remove --force 把改动连副本一起丢掉。用户看到「已合并」，
             * 主分支一个字节都没变。这是静默的数据丢失。
             */
            val committed = withContext(Dispatchers.IO) {
                runCatching { gitRepo.commitAllIfDirty(rt, workdir, "team(${task.id}): ${task.title}") }
                    .getOrDefault(false)
            }
            teamRepo.update(id) {
                it.copy(
                    status = TeamTask.STATUS_REVIEWED,
                    result = if (committed) brief else "$brief\n[提示] 工作副本提交失败，合并前请检查 git 状态",
                )
            }
            notifyTeamStatus(id, TeamTask.STATUS_REVIEWED)
        } else if (task.retries < prefs.teamMaxRetries) {
            // 回退重排：retries+1 重新排队（换不换模型由用户在看板决定，这里原样重试）
            teamRepo.update(id) { it.copy(status = TeamTask.STATUS_PENDING, retries = it.retries + 1, result = "第 ${it.retries + 1} 次失败：${brief.take(300)}") }
            scheduleTeamTask(id)
        } else {
            teamRepo.update(id) { it.copy(status = TeamTask.STATUS_FAILED, result = "回退 ${prefs.teamMaxRetries} 次后仍失败：${brief.take(500)}") }
            notifyTeamStatus(id, TeamTask.STATUS_FAILED)
        }
        refreshTeamTasks()
    }

    /** 看板 UI 的派遣包装：内部起协程跑 suspend 的 teamDispatch，结果落 shell.notice。 */
    fun dispatchTeamFromUi(goal: String, specs: List<TeamTaskSpec>) {
        scope.launch {
            val msg = teamDispatch(goal, specs)
            onNotice(msg.take(300))
        }
    }

    /**
     * 无损清理：删已终结（MERGED/FAILED/STOPPED）任务残留的 worktree + 分支，返回**真正清掉的分支数**。
     *
     * 计数只在分支确实删掉（含「本来就不存在」）时才加一：
     * 原来的 `n++` 无条件执行，即使 worktreeRemove/deleteBranch 都失败也报「已清理 N 个」，
     * 额度检查随后仍然拒绝派遣，用户看到的提示与实际状态自相矛盾。
     */
    private fun teamCleanupStaleBranches(project: String): Int {
        val rt = runtimeProvider()
        var n = 0
        teamRepo.listByProject(project)
            .filter { it.status in setOf(TeamTask.STATUS_MERGED, TeamTask.STATUS_FAILED, TeamTask.STATUS_STOPPED) }
            .forEach { t ->
                if (t.workdir.isNotBlank()) {
                    runCatching { gitRepo.worktreeRemove(rt, project, t.workdir) }
                }
                if (t.branch.isNotBlank()) {
                    val r = runCatching { gitRepo.deleteBranch(rt, project, t.branch) }.getOrNull()
                    val gone = r != null && (r.code == 0 || r.stdout.contains("===GIT_RC=0==="))
                    if (gone) n++
                }
            }
        return n
    }

    /**
     * 审查合并：把任务分支合并进主工作区（--no-ff 保留任务轨迹），成功后释放分支。
     *
     * 和 [GitState.mergeCurrentToMain] 保持同一套保护，三件事：
     *  1. `gitBusy` 防重入——两个任务同时点合并会互相踩主仓库索引；
     *  2. 先跑 [GitRepo.mergeCheck] 只读预检——有冲突就根本不碰 main，
     *     否则会把用户的主仓库留在冲突中间态（MERGE_HEAD 存在、文件带冲突标记），
     *     下一次任何 git 操作都会莫名其妙失败；
     *  3. 合并前先把工作副本的未提交改动提交到任务分支（见 [GitRepo.commitAllIfDirty]），
     *     否则 merge 是空操作、改动被丢弃。
     */
    fun mergeTeamTask(id: String) {
        if (gitBusy) { onNotice("另一个 git 操作正在进行"); return }
        gitBusy = true
        scope.launch {
            try {
                val task = withContext(Dispatchers.IO) { teamRepo.get(id) } ?: return@launch
                val rt = runtimeProvider()
                val project = task.projectDir

                // 1) 先提交工作副本里还没提交的改动
                if (task.workdir.isNotBlank()) {
                    withContext(Dispatchers.IO) {
                        runCatching { gitRepo.commitAllIfDirty(rt, task.workdir, "team(${task.id}): ${task.title}") }
                    }
                }

                // 2) 只读预检
                val chk = withContext(Dispatchers.IO) { gitRepo.mergeCheck(rt, project, task.branch) }
                when (chk.code) {
                    0 -> {
                        // 3) 真正合并
                        val m = withContext(Dispatchers.IO) {
                            gitRepo.merge(rt, project, task.branch, "merge: ${task.title}")
                        }
                        if (m.code == 0 || m.stdout.contains("===GIT_RC=0===")) {
                            teamRepo.update(id) { it.copy(status = TeamTask.STATUS_MERGED) }
                            cancelTeamNotify(id, TeamTask.STATUS_REVIEWED)
                            // 冲突已随合并解决，清掉对应冲突态，避免看板残留旧冲突面板
                            if (teamConflict?.taskId == id) teamConflict = null
                            if (task.workdir.isNotBlank()) {
                                runCatching { gitRepo.worktreeRemove(rt, project, task.workdir) }
                            }
                            runCatching { gitRepo.deleteBranch(rt, project, task.branch) }
                            onNotice("已合并「${task.title}」到主对话")
                        } else {
                            onNotice("合并「${task.title}」失败：${m.stdout.substringBefore("===GIT_RC=").take(200)}")
                        }
                    }
                    1 -> {
                        // 有冲突：预检已 abort，主仓库干净。把冲突清单捞出来给看板
                        onNotice("「${task.title}」与主对话有冲突，未改动主仓库")
                        withContext(Dispatchers.IO) { loadTeamConflictsNow(task.id, project, task.branch) }
                    }
                    else -> onNotice("合并预检失败：${chk.stdout.substringBefore("===GIT_RC=").take(200)}")
                }
            } catch (e: Exception) {
                onNotice("合并出错：${e.message ?: e.javaClass.simpleName}")
            } finally {
                gitBusy = false
                refreshTeamTasks()
                refreshGitStatus()
            }
        }
    }

    /* ---------------- 团队看板增强：子任务改动 + 冲突辅助 ---------------- */

    /** 当前主仓库的合并冲突态：哪个分支合过来的、哪些文件冲突。无冲突为 null。 */
    data class TeamConflict(
        val taskId: String,
        val projectDir: String,
        val branch: String,
        val files: List<String>,
    )

    var teamConflict by mutableStateOf<TeamConflict?>(null)

    /**
     * 子任务详情：分支相对 main 的改动统计 + 提交列表。
     * 回调里回拼好的纯文本，UI 直接塞进 Dialog(加载在 IO，回主线程刷新)。
     */
    fun loadTaskDiff(projectDir: String, branch: String, cb: (String) -> Unit) {
        if (branch.isBlank()) { cb("该任务没有分支信息"); return }
        scope.launch {
            val text = withContext(Dispatchers.IO) {
                val rt = runtimeProvider()
                val stat = runCatching { gitRepo.diffStat(rt, projectDir, branch) }.getOrNull()
                val log = runCatching { gitRepo.logSince(rt, projectDir, branch) }.getOrNull()
                buildString {
                    append("== 改动文件(相对 main) ==\n")
                    append(stat?.stdout?.substringBefore("===GIT_RC=")?.trim().orEmpty().ifBlank { "(无改动或分支不存在)" })
                    append("\n\n== 提交记录 ==\n")
                    append(log?.stdout?.substringBefore("===GIT_RC=")?.trim().orEmpty().ifBlank { "(无提交)" })
                }
            }
            cb(text)
        }
    }

    /** 任务审查页：读分支相对 main 的 unified diff 原文（IO，回主线程回调）。 */
    fun loadTaskDiffText(projectDir: String, branch: String, cb: (String) -> Unit) {
        if (branch.isBlank()) { cb(""); return }
        scope.launch {
            val text = withContext(Dispatchers.IO) {
                runCatching {
                    val rt = runtimeProvider()
                    gitRepo.diff(rt, projectDir, branch).stdout.substringBefore("===GIT_RC=")
                }.getOrDefault("")
            }
            cb(text)
        }
    }

    /** 读当前冲突文件列表(git diff --name-only --diff-filter=U)，有冲突则落 teamConflict。 */
    fun loadTeamConflicts(taskId: String, projectDir: String, branch: String) {
        scope.launch { loadTeamConflictsNow(taskId, projectDir, branch) }
    }

    /**
     * [loadTeamConflicts] 的挂起版：已在 IO/协程里时直接 await，不用再套一层 launch。
     *
     * 为什么需要：mergeTeamTask 现在全程持 gitBusy，如果在里面调 `loadTeamConflicts`
     * （内部再 launch 一个协程），外层 finally 会先把 gitBusy 放开、刷新列表，
     * 内层才把 teamConflict 写进去——看板会出现「提示有冲突但冲突面板空一拍」的闪。
     */
    private suspend fun loadTeamConflictsNow(taskId: String, projectDir: String, branch: String) {
        val files = withContext(Dispatchers.IO) {
            val rt = runtimeProvider()
            val out = runCatching { gitRepo.conflictFiles(rt, projectDir) }.getOrNull()
            out?.stdout?.substringBefore("===GIT_RC=")?.lines()?.map { it.trim() }
                ?.filter { it.isNotEmpty() }.orEmpty()
        }
        teamConflict = if (files.isEmpty()) null else TeamConflict(taskId, projectDir, branch, files)
    }

    /** 某个冲突文件的三方内容：base(:1) / ours(:2) / theirs(:3)，回调用 (base, ours, theirs)。 */
    fun loadConflictStages(projectDir: String, file: String, cb: (String, String, String) -> Unit) {
        scope.launch {
            val t = withContext(Dispatchers.IO) {
                val rt = runtimeProvider()
                fun stage(n: Int): String = runCatching {
                    gitRepo.showStage(rt, projectDir, n, file)
                        .stdout.substringBefore("===GIT_RC=")
                }.getOrDefault("(读取失败)")
                Triple(stage(1), stage(2), stage(3))
            }
            cb(t.first, t.second, t.third)
        }
    }

    /**
     * 冲突裁决：side = "ours"(用主仓库的) / "theirs"(用分支的)。
     * checkout --ours/--theirs + git add，完成后刷新冲突列表。
     */
    fun resolveConflict(file: String, side: String, done: () -> Unit) {
        val c = teamConflict ?: return
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                gitRepo.resolveSide(runtimeProvider(), c.projectDir, file, side)
            }
            if (r) {
                onNotice("已按「${if (side == "ours") "我的" else "它的"}」解决 $file")
                loadTeamConflicts(c.taskId, c.projectDir, c.branch)
            } else {
                onNotice("解决失败，请手动处理")
            }
            done()
        }
    }

    /**
     * 审查打回 / 失败重试：
     *  - REVIEWED → PENDING 重做（retries+1，重新排队）；
     *  - FAILED → PENDING 手动重试：先清掉可能残留的工作副本与分支、回退计数归零，
     *    让 runTeamTask 走「首轮新建分支」路径（旧分支已被清理时 createBranch=false 会挂不上）。
     */
    fun reworkTeamTask(id: String) {
        val task = teamRepo.get(id) ?: return
        if (task.status == TeamTask.STATUS_REVIEWED) {
            cancelTeamNotify(id, TeamTask.STATUS_REVIEWED)
            teamRepo.update(id) { it.copy(status = TeamTask.STATUS_PENDING, retries = it.retries + 1) }
            scheduleTeamTask(id)
            refreshTeamTasks()
            return
        }
        if (task.status != TeamTask.STATUS_FAILED) return
        cancelTeamNotify(id, TeamTask.STATUS_FAILED)
        val rt = runtimeProvider()
        if (task.workdir.isNotBlank()) runCatching { gitRepo.worktreeRemove(rt, task.projectDir, task.workdir) }
        if (task.branch.isNotBlank()) runCatching { gitRepo.deleteBranch(rt, task.projectDir, task.branch) }
        teamRepo.update(id) { it.copy(status = TeamTask.STATUS_PENDING, retries = 0, workdir = "") }
        scheduleTeamTask(id)
        refreshTeamTasks()
    }

    /** 停单个任务：取消协程（排队中的也能停），状态落 STOPPED，分支留给看板清理。 */
    /**
     * 停单个任务：取消协程（排队中的也能停），状态落 STOPPED。
     *
     * 同时把工作副本提交并卸载，只留分支。
     *
     * 为什么不能只改状态就完事：`activeBranchCount` 只算 PENDING/RUNNING/REVIEWED，
     * 所以 STOPPED 任务不占分支额度——但也因此永远不会被派遣前的自动清理碰到，
     * 它的 worktree（一整份项目副本，几十到几百 MB）会一直躺在磁盘上，
     * 直到用户某次派遣超额才被顺手清掉。停得越多，占得越多。
     *
     * 保留分支、删掉副本：分支只是一个 ref（几十字节），且里面可能有子 Agent
     * 已经跑出来的部分成果，用户还想看/想合的话仍在；而 worktree 才是吃盘的。
     * 提交一次再做，是为了让「停之前已经改好的东西」不随副本一起消失。
     */
    fun stopTeamTask(id: String) {
        teamJobs.remove(id)?.cancel()
        cancelTeamNotify(id, TeamTask.STATUS_REVIEWED)
        cancelTeamNotify(id, TeamTask.STATUS_FAILED)
        teamRepo.update(id) { it.copy(status = TeamTask.STATUS_STOPPED) }
        val task = teamRepo.get(id)
        if (task != null && task.workdir.isNotBlank()) {
            val rt = runtimeProvider()
            runCatching { gitRepo.commitAllIfDirty(rt, task.workdir, "team(${task.id}): 停止前快照") }
            runCatching { gitRepo.worktreeRemove(rt, task.projectDir, task.workdir) }
            // 副本没了，把 workdir 字段清掉：否则后续清理会对着一个不存在的路径再摘一次
            teamRepo.update(id) { it.copy(workdir = "") }
        }
        refreshTeamTasks()
    }

    /** 正在跑/排队的团队任务数（退出判据用：它们不在会话回合表里）。 */
    fun runningTeamCount(): Int = teamJobs.size

    /** 停掉全部团队任务（退出 App 前用，逐个走 stopTeamTask 落 STOPPED 状态）。 */
    fun stopAllTeamTasks() {
        teamJobs.keys.toList().forEach { stopTeamTask(it) }
    }

    /** 删任务记录：先停，再删 worktree/分支，最后删库行。 */
    fun deleteTeamTask(id: String) {
        teamJobs.remove(id)?.cancel()
        cancelTeamNotify(id, TeamTask.STATUS_REVIEWED)
        cancelTeamNotify(id, TeamTask.STATUS_FAILED)
        if (teamConflict?.taskId == id) teamConflict = null
        val task = teamRepo.get(id)
        if (task != null && task.branch.isNotBlank()) {
            val rt = runtimeProvider()
            if (task.workdir.isNotBlank()) runCatching { gitRepo.worktreeRemove(rt, task.projectDir, task.workdir) }
            runCatching { gitRepo.deleteBranch(rt, task.projectDir, task.branch) }
        }
        teamRepo.delete(id)
        refreshTeamTasks()
    }
}
