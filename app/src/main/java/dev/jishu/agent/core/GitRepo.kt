package dev.jishu.agent.core

/**
 * 本地 git 封装：proot 容器内跑命令行 git，与 BuildTool 同链路
 * （ProotEnv.wrap 包容器命令 + ToolRuntime.shell 执行）。
 * 「本地分支隔离开发」的底层原语：绑定项目=git仓库(main)，对话=分支+副本(Phase2)，
 * 未提交提醒/合并/回退靠这里；远程 clone/push/PR 不进此类(那是 Phase4 GitTool，走审批)。
 * 方法均阻塞式，调用方放 IO 协程执行，避免卡主线程。
 */
class GitRepo(private val nativeLibDir: String) {

    private companion object {
        /** 内置 git 落地路径 + 运行环境：bin 进 PATH，lib 进 LD_LIBRARY_PATH（库同目录分发） */
        val GIT_ENV = "export PATH=/opt/jishu-git/bin:${'$'}PATH LD_LIBRARY_PATH=/opt/jishu-git/lib; "
    }

    /** cd 仓库根跑 `git <gitCmd>`；stderr 并入 stdout，末尾打 ===GIT_RC=退出码=== 标记判真实成败。 */
    private fun run(rt: ToolRuntime, repoPath: String, gitCmd: String, timeoutSec: Int = 120): ShellOutcome {
        val guest = GIT_ENV + "cd " + ProotEnv.sq(repoPath) + " || { echo GIT_FAIL_NODIR; exit 2; }; " +
            "git " + gitCmd + " 2>&1; echo \"===GIT_RC=\$?===\""
        return rt.shell(ProotEnv.wrap(nativeLibDir, guest), false, timeoutSec, null)
    }

    /** 是否已是 git 仓库（.git 存在）。 */
    fun isRepo(rt: ToolRuntime, repoPath: String): Boolean {
        val guest = GIT_ENV + "[ -d " + ProotEnv.sq(repoPath) + "/.git ] && echo yes || echo no"
        return rt.shell(ProotEnv.wrap(nativeLibDir, guest), false, 30, null).stdout.trim().endsWith("yes")
    }

    /** 是否已有至少一个 commit（HEAD 可解析）；决定能否作为 worktree 切分支的 base。 */
    fun hasHead(rt: ToolRuntime, repoPath: String): Boolean =
        run(rt, repoPath, "rev-parse --verify HEAD").stdout.contains("===GIT_RC=0===")

    /**
     * 仓库缺 .gitignore 时补一个 Android 标准的，避免初始快照把 build/ .gradle/ *.apk 吞进去。
     * 内容用 base64 经 shell 落盘，绕开多行文本在引号/换行层的转义地狱；已存在则不覆盖。
     */
    fun ensureGitignore(rt: ToolRuntime, repoPath: String) {
        val lines = listOf("*.iml", ".gradle/", "build/", "/build/", "app/build/",
            "local.properties", ".idea/", ".DS_Store", ".cxx/", "captures/", "*.apk", "*.aab")
        val b64 = android.util.Base64.encodeToString(
            (lines.joinToString("\n") + "\n").toByteArray(), android.util.Base64.NO_WRAP)
        val guest = GIT_ENV + "cd " + ProotEnv.sq(repoPath) + " || exit 2; [ -f .gitignore ] || echo " + b64 + " | base64 -d > .gitignore"
        rt.shell(ProotEnv.wrap(nativeLibDir, guest), false, 30, null)
    }

    /** git init(默认 main) + 配 commit 必需 user.name/email；只加版本管理，不动代码内容。 */
    fun init(rt: ToolRuntime, repoPath: String): ShellOutcome {
        val guest = "cd " + ProotEnv.sq(repoPath) + " || { echo GIT_FAIL_NODIR; exit 2; }; " +
            "git init -b main 2>&1 && git config user.name JiShu && git config user.email jishu@local" +
            " && echo GIT_OK_INITED"
        return rt.shell(ProotEnv.wrap(nativeLibDir, guest), false, 60, null)
    }

    /** 已是仓库返回 null，否则 init（幂等）。 */
    fun ensureInited(rt: ToolRuntime, repoPath: String): ShellOutcome? =
        if (isRepo(rt, repoPath)) null else init(rt, repoPath)

    /** 未提交改动（status --porcelain，去 RC 标记）；空串=干净，供「未提交提醒」用。 */
    fun status(rt: ToolRuntime, repoPath: String): String =
        run(rt, repoPath, "status --porcelain").stdout.substringBefore("===GIT_RC=").trimEnd()

    /** 提交全部改动（add -A && commit -m message）。 */
    fun commit(rt: ToolRuntime, repoPath: String, message: String): ShellOutcome =
        run(rt, repoPath, "add -A && git commit -m " + ProotEnv.sq(message), 180)

    /**
     * 从 main 切出新分支，并在 worktreePath 放一份完整工作副本（git worktree，与主仓库共享 .git）。
     * 主目录仍停留在 main，项目对话的改动只落在副本里，与主对话彻底隔离。
     *
     * @param createBranch true=新建分支（首轮）；false=挂到**已存在**的分支上。
     *
     * 为什么需要 createBranch=false：打回重做的第二次及以后，`team/<id>` 分支已经存在。
     * 用 `-b` 再建一次会 `fatal: a branch named 'team/x' already exists`（实测 RC=255），
     * 于是子 Agent 在一个不存在、或残留着上一轮内容的目录里干活。
     * `git worktree remove` 只摘挂载、不删分支，所以重试必须走「挂到已有分支」这条路。
     */
    fun worktreeAdd(
        rt: ToolRuntime,
        mainRepo: String,
        branch: String,
        worktreePath: String,
        createBranch: Boolean = true,
    ): ShellOutcome {
        val create = if (createBranch) "-b " else ""
        val guest = "cd " + ProotEnv.sq(mainRepo) + " || { echo GIT_FAIL_NODIR; exit 2; }; " +
            "git worktree add " + create + ProotEnv.sq(branch) + " " + ProotEnv.sq(worktreePath) + " 2>&1; " +
            "echo \"===GIT_RC=\$?===\""
        return rt.shell(ProotEnv.wrap(nativeLibDir, guest), false, 180, null)
    }

    /** 删除工作副本（--force 容忍副本里有未提交改动）；删对话时用。 */
    fun worktreeRemove(rt: ToolRuntime, mainRepo: String, worktreePath: String): ShellOutcome {
        val guest = "cd " + ProotEnv.sq(mainRepo) + " || { echo GIT_FAIL_NODIR; exit 2; }; " +
            "git worktree remove --force " + ProotEnv.sq(worktreePath) + " 2>&1; " +
            "echo \"===GIT_RC=\$?===\""
        return rt.shell(ProotEnv.wrap(nativeLibDir, guest), false, 120, null)
    }

    /** 强制删除分支（-D，容忍未合并）；删对话时用。 */

    fun deleteBranch(rt: ToolRuntime, mainRepo: String, branch: String): ShellOutcome =
        run(rt, mainRepo, "branch -D " + ProotEnv.sq(branch))

    /**
     * 合并预检：只读地把 branch 并进 main，不碰任何工作区。退出码 0=干净，1=冲突，其它=出错。
     *
     * **不能走 [run]**：run() 会给命令加 `git ` 前缀，而这段脚本第一条是 `rm -rf <临时目录>`，
     * 拼出来就变成 `git rm -rf ...` → `fatal: '...' is outside repository`（实测 RC=128），
     * 临时 worktree 永远清不掉。一旦某次预检被超时打断留下残留目录，
     * 之后每次 `git worktree add` 都会失败 → 恒返回 90「预检失败」，只能手工删目录。
     * 所以这里自己拼 shell，不进 run()。
     */
    fun mergeCheck(rt: ToolRuntime, mainRepo: String, branch: String): ShellOutcome {
        // git 2.33 没有 merge-tree --write-tree，改用「临时 worktree 试合并」：
        // 在主仓库挂一个指向 main 的一次性 worktree，在里面试 merge 目标分支，
        // 用退出码回报是否冲突，最后 abort + 移除 worktree，全程不碰主工作区。
        // 临时目录带 pid+纳秒：两个任务同时点合并时，共用固定路径会互相 rm 掉对方的 worktree
        val wt = "/data/jishu/tmp/mc_wt_" + android.os.Process.myPid() + "_" + (System.nanoTime() % 100000L)
        val guest = GIT_ENV +
            "cd " + ProotEnv.sq(mainRepo) + " || { echo GIT_FAIL_NODIR; exit 2; }; " +
            "rm -rf " + ProotEnv.sq(wt) + " 2>/dev/null; git worktree prune; " +
            "git worktree add --detach " + ProotEnv.sq(wt) + " main >/dev/null 2>&1 || { echo '===GIT_RC=90==='; exit 90; }; " +
            "cd " + ProotEnv.sq(wt) + "; " +
            "if git merge --no-edit --no-commit --no-ff " + ProotEnv.sq(branch) + " >/tmp/mc_out 2>&1; then echo '===GIT_RC=0==='; RC=0; " +
            "else echo '===GIT_RC=1==='; grep -m8 -E 'CONFLICT|Automatic merge failed|error:' /tmp/mc_out; RC=1; fi; " +
            "git merge --abort 2>/dev/null; " +
            "cd " + ProotEnv.sq(mainRepo) + "; git worktree remove --force " + ProotEnv.sq(wt) + " 2>/dev/null; exit \$RC"
        return rt.shell(ProotEnv.wrap(nativeLibDir, guest), false, 120, null)
    }

    /**
     * 把工作副本里所有未提交改动提交到它所在的分支。
     *
     * 为什么必须单独有这一步：`git worktree add -b team/x` 只是把分支指针放在 main 上，
     * 子 Agent 在 worktree 里改的文件**从未被提交**。此时 `git merge --no-ff team/x`
     * 会得到 `Already up to date.` 且 **RC=0**（实测），于是调用方误判为合并成功、
     * 接着 `worktree remove --force` 把改动连同副本一起丢掉 —— 用户看到「已合并」，
     * 主分支一个字节都没变。这是数据丢失，不是体验问题。
     *
     * 无改动时 `git commit` 会返回非 0（nothing to commit），这里当成功处理：
     * 「没有改动」本来就该正常收尾，不该让任务因为「没改东西」而失败。
     */
    fun commitAllIfDirty(rt: ToolRuntime, workdir: String, message: String): Boolean {
        val dirty = status(rt, workdir).isNotBlank()
        if (!dirty) return true
        val r = commit(rt, workdir, message)
        return r.code == 0 || r.stdout.contains("===GIT_RC=0===")
    }

    /** 真正合并 branch 到 main（--no-ff 保留分支拓扑，便于追溯）。 */
    fun merge(rt: ToolRuntime, mainRepo: String, branch: String, message: String): ShellOutcome =
        run(rt, mainRepo, "merge --no-ff " + ProotEnv.sq(branch) + " -m " + ProotEnv.sq(message), 180)

    /* ---------------- 看板增强用的一批只读/裁决操作 ---------------- */

    /** 分支相对 main 的改动统计(diff --stat main...branch)。 */
    fun diffStat(rt: ToolRuntime, mainRepo: String, branch: String): ShellOutcome =
        run(rt, mainRepo, "diff --stat main..." + ProotEnv.sq(branch), 60)

    /** 分支相对 main 的提交列表(log --oneline main..branch)。 */
    fun logSince(rt: ToolRuntime, mainRepo: String, branch: String): ShellOutcome =
        run(rt, mainRepo, "log --oneline main.." + ProotEnv.sq(branch), 60)

    /** 分支相对 main 的逐行改动（unified diff，关闭颜色转义，供 DiffView 解析）。 */
    fun diff(rt: ToolRuntime, mainRepo: String, branch: String): ShellOutcome =
        run(rt, mainRepo, "diff --no-color main..." + ProotEnv.sq(branch), 120)

    /** 当前冲突文件列表(diff --name-only --diff-filter=U)，无冲突时 stdout 为空。 */
    fun conflictFiles(rt: ToolRuntime, mainRepo: String): ShellOutcome =
        run(rt, mainRepo, "diff --name-only --diff-filter=U", 30)

    /** 冲突文件某个 stage 的内容：1=base 2=ours 3=theirs。 */
    fun showStage(rt: ToolRuntime, mainRepo: String, stage: Int, file: String): ShellOutcome =
        run(rt, mainRepo, "show :$stage:" + ProotEnv.sq(file), 30)

    /** 冲突裁决：checkout --ours/--theirs + git add，返回是否成功。 */
    fun resolveSide(rt: ToolRuntime, mainRepo: String, file: String, side: String): Boolean {
        val out = run(
            rt, mainRepo,
            "checkout --$side " + ProotEnv.sq(file) + " && git add " + ProotEnv.sq(file),
            30,
        )
        return out.code == 0 || out.stdout.contains("===GIT_RC=0===")
    }

    /** 最近若干条提交（oid + 标题），供回退选择。 */
    fun log(rt: ToolRuntime, repoPath: String, limit: Int = 30): ShellOutcome =
        run(rt, repoPath, "log --oneline -n " + limit)

    /** 回退到指定 commit（--hard 丢弃其后改动；由用户主动确认后调用）。 */
    fun reset(rt: ToolRuntime, repoPath: String, commit: String): ShellOutcome =
        run(rt, repoPath, "reset --hard " + ProotEnv.sq(commit), 120)
}