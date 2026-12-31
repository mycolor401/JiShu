package dev.jishu.agent.tools

import dev.jishu.agent.core.GitHubStore
import dev.jishu.agent.core.ProotEnv
import dev.jishu.agent.core.Risk
import dev.jishu.agent.core.ShellOutcome
import dev.jishu.agent.core.ToolRuntime
import dev.jishu.agent.core.ToolRiskPolicy
import dev.jishu.agent.core.ToolSpec
import dev.jishu.agent.store.SessionRepo
import org.json.JSONObject

/**
 * GitHub 远程辅工具（模式A：AI 推送到 GitHub / 开 PR，人在网页端合并）。
 *
 * 安全硬约束：
 * - 整个能力默认关闭，设置里显式开启且填了 token 才能用；
 * - token 只从 GitHubStore（600 文件）读，经 http.extraheader 注入 git（不落 remote 配置），
 *   工具返回前一律把 token 从输出里抹掉，绝不进日志/会话历史；
 * - push / 开 PR 是 Risk.HIGH 必须人工审批；clone/pull 为 MEDIUM（严格档仍弹窗）。
 */
class GitTool(
    private val nativeLibDir: String,
    private val store: GitHubStore,
    private val enabled: () -> Boolean,
    private val repo: SessionRepo,
) : Tool {

    override val spec = ToolSpec(
        name = "git_remote",
        description = """GitHub 远程协作（需设置开启并配 token）。""",
        schema = objectSchema(
            props = mapOf(
                "action" to prop("string", "push / pull / clone / pr"),
                "repo" to prop("string", "仓库 owner/repo（clone 必填）"),
                "branch" to prop("string", "分支名，默认当前分支"),
                "base" to prop("string", "PR 目标分支，默认 main"),
                "title" to prop("string", "PR 标题，默认用分支名"),
                "dir" to prop("string", "clone 目标目录（容器内路径）"),
            ),
            required = listOf("action"),
        ),
        // spec 风险是兜底上限；实际分级按 action 走 riskFor（clone/pull MEDIUM、push/pr HIGH）
        risk = Risk.HIGH,
    )

    override fun riskFor(args: JSONObject): Risk =
        ToolRiskPolicy.gitRemoteRisk(args.optString("action"))

    // 只放行安全字符，杜绝把模型给的仓库名/分支名/目录拼成额外命令
    private val repoRe = Regex("^[A-Za-z0-9._-]+/[A-Za-z0-9._-]+$")
    private val branchRe = Regex("^[A-Za-z0-9._/-]+$")
    private val dirRe = Regex("^/[A-Za-z0-9._/-]+$")

    override suspend fun run(args: JSONObject, rt: ToolRuntime): String {
        // 门控：没开或没 token 直接拒绝，绝不瞎连
        if (!enabled()) return err("GitHub 远程能力未开启：请先在设置里打开并配置 token")
        val token = store.token()
        if (token.isBlank()) return err("尚未配置 GitHub token")

        val action = args.optString("action").trim()
        val wd = repo.sessionBranchWorkdir(rt.sessionId)
        val workdir = wd?.second?.takeIf { it.isNotBlank() }
        val curBranch = wd?.first?.takeIf { it.isNotBlank() } ?: "main"

        return when (action) {
            "push" -> push(args, rt, token, workdir, curBranch)
            "pull" -> pull(args, rt, token, workdir, curBranch)
            "clone" -> clone(args, rt, token)
            "pr" -> pr(args, rt, token, workdir, curBranch)
            else -> err("未知 action：$action（支持 push/pull/clone/pr）")
        }
    }

    /** push：把当前对话分支推到 GitHub；没配 origin 时用 repo 参数现场设置。 */
    private fun push(args: JSONObject, rt: ToolRuntime, token: String, workdir: String?, curBranch: String): String {
        if (workdir.isNullOrBlank() || !dirRe.matches(workdir)) return err("当前对话没有有效的工作副本目录")
        val branch = args.optString("branch").trim().ifEmpty { curBranch }
        if (!branchRe.matches(branch)) return err("非法分支名：$branch")
        val setup = remoteSetup(args.optString("repo").trim()) ?: return err("repo 需为 owner/repo 格式")
        val cmd = "cd $workdir && $setup" +
            "git -c http.extraheader=\"AUTHORIZATION: token $token\" push -u origin $branch 2>&1; echo RC=\$?"
        return out(rt.shell(ProotEnv.wrap(nativeLibDir, cmd), useRoot = false, timeoutSec = 600, workdir = null), token)
    }

    /** pull：把 GitHub 上对应分支的更新拉到当前对话工作副本。 */
    private fun pull(args: JSONObject, rt: ToolRuntime, token: String, workdir: String?, curBranch: String): String {
        if (workdir.isNullOrBlank() || !dirRe.matches(workdir)) return err("当前对话没有有效的工作副本目录")
        val branch = args.optString("branch").trim().ifEmpty { curBranch }
        if (!branchRe.matches(branch)) return err("非法分支名：$branch")
        val cmd = "cd $workdir && " +
            "git -c http.extraheader=\"AUTHORIZATION: token $token\" pull origin $branch 2>&1; echo RC=\$?"
        return out(rt.shell(ProotEnv.wrap(nativeLibDir, cmd), useRoot = false, timeoutSec = 600, workdir = null), token)
    }

    /** clone：把 GitHub 仓库克隆到容器内的目标目录。 */
    private fun clone(args: JSONObject, rt: ToolRuntime, token: String): String {
        val gh = args.optString("repo").trim()
        if (!repoRe.matches(gh)) return err("clone 需要 repo，格式 owner/repo")
        val dir = args.optString("dir").trim()
        if (!dirRe.matches(dir)) return err("clone 需要 dir（容器内绝对路径）")
        val cmd = "git -c http.extraheader=\"AUTHORIZATION: token $token\" clone " +
            "https://github.com/$gh.git $dir 2>&1; echo RC=\$?"
        return out(rt.shell(ProotEnv.wrap(nativeLibDir, cmd), useRoot = false, timeoutSec = 900, workdir = null), token)
    }

    /** pr：先把分支推上去，再调 GitHub API 开 Pull Request。 */
    private fun pr(args: JSONObject, rt: ToolRuntime, token: String, workdir: String?, curBranch: String): String {
        val gh = args.optString("repo").trim()
        if (!repoRe.matches(gh)) return err("pr 需要 repo，格式 owner/repo")
        val branch = args.optString("branch").trim().ifEmpty { curBranch }
        if (!branchRe.matches(branch)) return err("非法分支名：$branch")
        val base = args.optString("base").trim().ifEmpty { "main" }
        if (!branchRe.matches(base)) return err("非法 base 分支名")
        val rawTitle = args.optString("title").trim().ifEmpty { branch }
        // 过滤掉单双引号（code 39/34），避免破坏 shell 单引号包裹的 curl body
        val title = rawTitle.filter { it.code != 39 && it.code != 34 }

        // PR 基于远程分支，先把当前分支推上去
        if (!workdir.isNullOrBlank() && dirRe.matches(workdir)) {
            val setup = "git remote remove origin >/dev/null 2>&1; git remote add origin https://github.com/$gh.git; "
            val pcmd = "cd $workdir && $setup" +
                "git -c http.extraheader=\"AUTHORIZATION: token $token\" push -u origin $branch 2>&1; echo RC=\$?"
            val pushed = rt.shell(ProotEnv.wrap(nativeLibDir, pcmd), useRoot = false, timeoutSec = 600, workdir = null)
            if (pushed.code != 0) return out(pushed, token)
        }

        // 用 JSONObject 构造 body，避免手拼 JSON 的转义地狱
        val body = JSONObject().apply {
            put("title", title)
            put("head", branch)
            put("base", base)
        }.toString()
        val cmd = "curl -s -X POST -H \"Authorization: token $token\" " +
            "-H \"Accept: application/vnd.github+json\" -d '$body' " +
            "https://api.github.com/repos/$gh/pulls"
        return out(rt.shell(ProotEnv.wrap(nativeLibDir, cmd), useRoot = false, timeoutSec = 120, workdir = null), token)
    }

    /** repo 参数可选：给了就校验并生成「重设 origin」的前置命令，没给返回空串，非法返回 null。 */
    private fun remoteSetup(gh: String): String? {
        if (gh.isEmpty()) return ""
        if (!repoRe.matches(gh)) return null
        return "git remote remove origin >/dev/null 2>&1; git remote add origin https://github.com/$gh.git; "
    }

    /** 统一收尾：把 token 从输出里抹掉，再按退出码包成模型可读的文本。 */
    private fun out(r: ShellOutcome, token: String): String {
        val text = (r.stdout + if (r.stderr.isNotBlank()) "\n" + r.stderr else "").replace(token, "***")
        return if (r.code == 0) "OK\n$text" else "FAILED(code=${r.code})\n$text"
    }

    private fun err(msg: String): String = "ERROR: $msg"
}
