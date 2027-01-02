package dev.jishu.agent.core

/**
 * 按 action / 参数细分的工具风险分级（纯逻辑，不碰 Android、不碰 org.json，方便单测）。
 *
 * 背景：ui_action / git_remote / build_apk / vdisplay / sys_ctl 曾经整工具恒 HIGH，
 * 滑动、返回、开 App 和输入文本、点支付按钮同级；全局只有严格/折中两档，
 * 结果要么弹窗太勤，要么点一次「总是允许」永久放开整个 ui_action。
 *
 * 定级口径（与 ApprovalPolicy 的档位语义一致）：
 *  - LOW：只读，永不弹窗；
 *  - MEDIUM：有副作用但有界、可逆、不外发 —— 折中档自动放行，严格档仍弹窗，
 *    且可以按类别记「总是允许」（见 [grantScope]）；
 *  - HIGH：可能触发提交/支付/删除、改系统、外发数据或执行任意代码 ——
 *    永不因自动档位放行；普通高危可按类别/前缀记住，真破坏性只能单条记。
 *  - 未知 action 一律 HIGH：宁可多问一次，不能因为没收录就降级。
 *
 * 各工具的 riskFor 只负责从 JSONObject 里抽 action/cmd 等字段转交这里，
 * 定级表只维护一份，弹窗文案、授权粒度、单测都以这里为准。
 */
object ToolRiskPolicy {

    /** ui_action 导航类动作：只移动界面焦点/滚动/打开 App，不输入、不提交。 */
    val UI_NAV_ACTIONS = setOf("back", "home", "recents", "notifications", "swipe", "open_app")

    /**
     * ui_action 分级。
     *  - 导航类（返回/主页/最近/通知/滑动/开 App）MEDIUM：有界可逆；
     *  - 点击类（click_…、tap、long_press）HIGH：点中的可能正是提交/支付/删除控件，
     *    审批时看不出落点后果，按最坏情况定级；
     *  - input HIGH：输入文本可能含密码/验证码/转账金额，且输入后常紧跟提交；
     *  - lock HIGH：锁屏会中断用户当前操作；
     *  - 未知/空 action HIGH。
     */
    fun uiActionRisk(action: String): Risk =
        if (action.trim().lowercase() in UI_NAV_ACTIONS) Risk.MEDIUM else Risk.HIGH

    /**
     * git_remote 分级（实际支持的 action 只有 push/pull/clone/pr，没有 fetch）。
     *  - clone MEDIUM：往容器内新目录写一份副本、不动现有工作区、不外发；
     *    目标目录有字符白名单校验，克隆到已有非空目录会直接失败。
     *  - pull MEDIUM：会改当前工作区文件（合并远程更新），但不外发、
     *    可用 git 还原；严格档仍弹窗，折中档放行。
     *  - push / pr HIGH：把代码外发到 GitHub（pr 还会先 push），不可撤回。
     *  - 未知 HIGH。
     */
    fun gitRemoteRisk(action: String): Risk = when (action.trim().lowercase()) {
        "clone", "pull" -> Risk.MEDIUM
        else -> Risk.HIGH
    }

    /**
     * vdisplay 分级。
     *  - list LOW：只读查看；
     *  - resize MEDIUM：只改自家虚拟屏尺寸，不关屏上应用；
     *  - launch 且 isolate=false MEDIUM：等同 open_app，只是落点在虚拟屏；
     *    isolate=true（默认）会禁该应用通知+拒音频焦点（按 UID 生效，
     *    主屏同一应用也受影响），属于改系统行为，HIGH；
     *  - create HIGH：拉起 root 常驻进程建屏；
     *  - destroy HIGH：屏上应用一并结束，未保存状态丢失；
     *  - isolate HIGH：改应用的通知/音频系统设置；
     *  - 未知 HIGH。
     */
    fun vdisplayRisk(action: String, isolate: Boolean): Risk = when (action.trim().lowercase()) {
        "list" -> Risk.LOW
        "resize" -> Risk.MEDIUM
        "launch" -> if (isolate) Risk.HIGH else Risk.MEDIUM
        else -> Risk.HIGH
    }

    /**
     * sys_ctl 分级：只读命令白名单 MEDIUM，其余 HIGH。
     *
     * sys_ctl 本质是「root 执行一条命令 + 读回核验」，cmd 与 verify_cmd 都会被执行，
     * 所以两个都必须只读才降级。只读判据保守：
     *  - 不含 shell 元字符（; | & > < ` $ ( ) 换行）——含了就不是单条只读命令；
     *  - 首词+次词命中白名单（settings get/list、getprop、pm list/path、
     *    dumpsys 只读服务、cmd 的只读子命令不收——cmd 面太宽，一律 HIGH）。
     * 定 MEDIUM 不定 LOW：它毕竟以 root 跑命令，严格档仍应能拦下，
     * 折中档放行，或按「只读系统查询」类别记一次授权。
     */
    fun sysCtlRisk(cmd: String, verifyCmd: String): Risk =
        if (isReadOnlySysCmd(cmd) && (verifyCmd.isBlank() || isReadOnlySysCmd(verifyCmd))) {
            Risk.MEDIUM
        } else {
            Risk.HIGH
        }

    fun isReadOnlySysCmd(cmd: String): Boolean {
        val c = cmd.trim()
        if (c.isEmpty()) return false
        if (c.any { it in ";|&><`$()\n" }) return false
        val tokens = CommandRiskPolicy.shellTokens(c)
        if (tokens.isEmpty()) return false
        val head = tokens[0].lowercase()
        val second = tokens.getOrNull(1)?.lowercase().orEmpty()
        return when (head) {
            "getprop" -> true
            "settings" -> second == "get" || second == "list"
            "pm" -> second == "list" || second == "path"
            "dumpsys" -> isReadOnlyDumpsys(tokens.drop(1))
            else -> false
        }
    }

    /**
     * dumpsys 只读粒度：按服务收，不整家放行。
     * deviceidle whitelist +pkg、batterystats --reset、activity set-*
     * 这类写子命令一律 HIGH；只收已知只读服务，且额外参数只能是
     * 已知只读子命令词（activities/top/recents…），带 +/-/-- 写标志
     * 或未知子命令都不降级。
     */
    private fun isReadOnlyDumpsys(args: List<String>): Boolean {
        val svc = args.firstOrNull()?.lowercase() ?: return false
        if (svc !in DUMPSYS_READONLY_SERVICES) return false
        val extra = args.drop(1).map { it.lowercase() }
        return extra.all {
            it in DUMPSYS_READONLY_SUBS ||
                it.matches(Regex("[a-z][a-z0-9_]*(\\.[a-z0-9_]+)+")) ||
                it.toIntOrNull() != null
        }
    }

    private val DUMPSYS_READONLY_SERVICES = setOf(
        "battery", "display", "wifi", "meminfo", "cpuinfo", "window",
        "surfaceflinger", "accessibility", "power", "package", "activity",
        "telephony.registry", "connectivity", "netstats", "procstats",
        "usagestats", "alarm", "jobscheduler", "location", "sensorservice",
        "audio", "media_session", "input", "input_method", "notification",
        "device_policy", "appops", "role", "user", "diskstats", "dbinfo",
        "gfxinfo", "framestats", "batterystats", "deviceidle",
    )

    private val DUMPSYS_READONLY_SUBS = setOf(
        "activities", "top", "processes", "recents", "services",
        "broadcasts", "intents", "providers", "permissions", "lru",
        "exit-info", "lastanr", "oom", "all", "help",
    )

    /** sys_ctl 从写命令推断读回命令（工具执行与审批键共用一份口径）。 */
    fun inferVerifyCmd(cmd: String): String {
        val parts = cmd.trim().split(Regex("\\s+"))
        return when {
            parts.size >= 4 && parts[0] == "settings" && parts[1] == "put" ->
                "settings get ${parts[2]} ${parts[3]}"
            parts.size >= 3 && parts[0] == "setprop" ->
                "getprop ${parts[1]}"
            else -> ""
        }
    }

    /**
     * sys_ctl 审批用的复合命令：实际执行的全部字段都进授权键。
     *
     * 影子字段漏洞：旧键只含 cmd，verify_cmd 同样以 root 执行却不进键——
     * 批一次「settings put」前缀，之后 verify_cmd 换成任意命令都不再问。
     * 现在 cmd + 有效 verify_cmd（显式或推断）+ root 标记一起进键：
     * 前缀含两段命令头、单条哈希含全文、破坏性判定看两段。
     * expect/timeout 不执行，不进键。
     */
    fun sysCtlApprovalCommand(cmd: String, verifyCmd: String, root: Boolean): String {
        val c = cmd.trim()
        val verify = verifyCmd.trim().ifBlank { inferVerifyCmd(c) }
        val rootMark = if (root) "JISHU_ROOT=1" else "JISHU_NOROOT=1"
        return if (verify.isBlank()) "$rootMark $c" else "$rootMark $c\u0000$verify"
    }

    /**
     * build_env 分级：status 只读 LOW；prepare（解压 rootfs）与
     * apt_mirror（root 换源 + apt update）都是改系统状态，HIGH；
     * 未知 action HIGH。旧实现除 prepare 外一律 LOW，apt_mirror 等于免审批改源。
     */
    fun envRisk(action: String): Risk =
        if (action.trim().lowercase() == "status") Risk.LOW else Risk.HIGH

    /** app 工具分级：list 只读、launch/stop 普通高危 MEDIUM、clear 清数据 HIGH、未知 HIGH。 */
    fun appRisk(action: String): Risk = when (action.trim().lowercase()) {
        "list" -> Risk.LOW
        "launch", "stop" -> Risk.MEDIUM
        else -> Risk.HIGH
    }

    /**
     * build_apk 分级：恒 HIGH。
     * 它没有 status/list 类只读 action；任何 Gradle 任务（含 help/tasks）
     * 都会求值工程的 settings/build 脚本，等价于在容器内执行任意代码。
     * 降级只能靠授权粒度收窄（按项目目录记，见 [grantScope]），不能靠改等级。
     */
    fun buildApkRisk(): Risk = Risk.HIGH

    /**
     * 这次调用可记的授权类别（scope），null = 没有可记的粒度、只能逐次确认。
     *
     * 口径：普通高危可按类别记住（用户点「总是允许」时范围写在按钮旁），
     * 真破坏性永不给类别——shell 那边由 ApprovalPolicy.commandPrefix 把关，
     * 这里的工具没有真破坏性动作（最重的是销毁虚拟屏/卸载类，属普通高危）。
     *  - ui_action：导航类记 "nav"；点击类记 "click"、输入记 "input"
     *    （与导航分开记，放开滑动不连带放开输入）；lock 不给记；
     *  - git_remote：拉取类记 "fetch"；push 记 "push"、开 PR 记 "pr"（分开）；
     *  - vdisplay：按 action 分别记（resize/launch/create/destroy/isolate）；
     *  - sys_ctl 只读查询记 "read"；写命令走命令前缀/单条粒度；
     *  - build_apk 按项目目录记 "proj:<目录哈希>"，换项目重新问；
     *    目录为空（会话工作副本回退）不给记，免得跨会话放开所有回退项目；
     *  - build_env 按 action 记（prepare/apt_mirror 分开）。
     *
     * [target] 只 build_apk 用（项目目录原文，只进哈希不进 key 明文）。
     */
    fun grantScope(toolName: String, risk: Risk, action: String, target: String = ""): String? {
        val a = action.trim().lowercase()
        return when (toolName) {
            "ui_action" -> when {
                risk == Risk.MEDIUM && a in UI_NAV_ACTIONS -> "nav"
                a in UI_CLICK_ACTIONS -> "click"
                a == "input" -> "input"
                else -> null
            }
            "git_remote" -> when (a) {
                "clone", "pull" -> if (risk == Risk.MEDIUM) "fetch" else null
                "push" -> "push"
                "pr" -> "pr"
                else -> null
            }
            "vdisplay" ->
                if (a in setOf("resize", "launch", "create", "destroy", "isolate")) {
                    "act:$a"
                } else {
                    null
                }
            "sys_ctl" ->
                if (risk == Risk.MEDIUM) "read" else null
            "build_apk" -> {
                val hash = ApprovalPolicy.commandHash(target)
                if (risk == Risk.HIGH && hash.isNotEmpty()) "proj:$hash" else null
            }
            "build_env" ->
                if (a == "prepare" || a == "apt_mirror") "act:$a" else null
            "app" -> {
                // 授权绑到具体包名（复审补遗 11）：批 com.a 的 clear 不能放行 com.b
                val h = ApprovalPolicy.commandHash(target)
                if (h.isNotEmpty() && (a == "clear" || a == "stop")) "act:$a:$h" else null
            }
            "bg" ->
                // start 走命令前缀；list/log/kill 按 action 记类别，
                // 绝不给 bg 整工具授权（kill 的授权不能放行 start 任意命令）
                if (a == "list" || a == "log" || a == "kill") "act:$a" else null
            else -> null
        }
    }

    /** ui_action 点击类动作（可能触发提交/支付/删除，HIGH，但可按类别记住）。 */
    val UI_CLICK_ACTIONS = setOf("click_text", "click_id", "click_desc", "tap", "long_press")

    /** scope 的人类可读范围（弹窗/中枢卡「总是允许」标注、设置页已授权列表共用）。 */
    fun scopeLabel(toolName: String, scope: String): String = when {
        scope == "nav" -> "界面导航类动作（返回/主页/最近/通知/滑动/打开 App，不含输入与点击）"
        scope == "click" -> "界面点击类动作（点击控件/坐标/长按，可能触发提交或删除）"
        scope == "input" -> "向输入框输入文本"
        scope == "fetch" -> "Git 拉取类（clone/pull，不含 push/开 PR）"
        scope == "push" -> "Git push（推送到 GitHub，不含开 PR）"
        scope == "pr" -> "开 Pull Request（含先 push 分支）"
        scope == "read" -> "只读系统查询（settings get/getprop/pm list 等）"
        scope == "act:resize" -> "虚拟屏改尺寸（resize）"
        scope == "act:launch" -> "在虚拟屏打开 App（含隔离设置）"
        scope == "act:create" -> "创建虚拟屏（create）"
        scope == "act:destroy" -> "销毁虚拟屏（destroy，屏上应用一并结束）"
        scope == "act:isolate" -> "调整应用隔离（isolate，禁通知/拒音频焦点）"
        scope == "act:prepare" -> "安装/准备 Linux 构建环境（prepare）"
        scope == "act:apt_mirror" -> "Linux 环境换 apt 镜像源（apt_mirror）"
        scope == "act:clear" -> "清除应用全部数据（clear，不可撤销）"
        scope == "act:stop" -> "强制停止应用（stop）"
        scope == "act:list" -> "查看后台任务列表（list）"
        scope == "act:log" -> "查看后台任务日志（log）"
        scope == "act:kill" -> "结束后台任务（kill，不含启动新命令）"
        scope.startsWith("proj:") -> "同一项目目录的构建（指纹 ${scope.removePrefix("proj:").take(8)}…）"
        scope.startsWith("act:") -> "$toolName 的 ${scope.removePrefix("act:")} 动作"
        else -> "$toolName 的 $scope 类别"
    }
}
