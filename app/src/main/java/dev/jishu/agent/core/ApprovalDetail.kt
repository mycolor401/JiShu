package dev.jishu.agent.core

/**
 * 审批详情的纯逻辑：超时口径、全文截断、结构化摘要解析。
 *
 * 为什么单独一份：弹窗与中枢卡必须同口径（同一份全文、同一份摘要、同一个超时），
 * 引擎只负责把参数字段抽出来，拼装规则放这里单测钉死。
 * 全文只进审批 UI 内存：不落日志、不进通知正文（通知只带工具名与会话名）。
 */

/** 审批摘要的一行（标签 + 值），如「目标」→「com.tencent.mm」。值全显不省略。 */
data class ApprovalFact(val label: String, val value: String)

object ApprovalTiming {

    /**
     * 审批超时秒数——**唯一来源**，UI 倒计时与引擎等待共用这一份语义：
     * 只有队首（正在展示的那条）在**应用处于后台**时才倒计时，
     * 前台看着弹窗时暂停（不会被自动拒绝），排队中的不计时、轮到队首才开始。
     * 引擎侧不再设独立的硬超时：它只等 UI 的裁决（允许/拒绝/超时未处理），
     * 避免「UI 还在等、引擎先拒了」或反过来。用户按停止时靠协程取消收尾。
     */
    const val TIMEOUT_SEC = 300

    /** 这一刻队首该不该走一秒：只有队首 + 后台才走。 */
    fun shouldTick(isHead: Boolean, foreground: Boolean): Boolean = isHead && !foreground
}

object ApprovalText {

    /** 全文在审批 UI 内存里的上限（字符）。超了截断并标注总量，不无限吃内存。 */
    const val FULL_LIMIT = 32_768

    /**
     * 把全文夹到 [FULL_LIMIT] 以内，返回（展示文本，总字符数）。
     * 总量 > 展示长度即发生截断，UI 必须把总量标出来，不能装作全文。
     */
    fun capFull(text: String, limit: Int = FULL_LIMIT): Pair<String, Int> {
        val total = text.length
        return if (total <= limit) text to total else text.take(limit) to total
    }

    /**
     * 拼审批全文：主参数原文在前、其余参数逐行附后，保证每个字段都看得见。
     *
     * 为什么不直接给 JSON 原文：长命令在 JSON 里换行/引号全是转义，
     * 用户要审的恰恰是命令后半截，转义后根本没法读。
     * 主参数优先级：command/cmd（命令原文）> content（写文件正文）> text（输入文本）。
     * 没有主参数时全部字段逐行「键：值」。
     *
     * [fields] 是引擎从参数 JSON 抽出的顶层字段（值已字符串化，嵌套结构是其 JSON 文本）。
     * [rawJson] 仅在 fields 为空（参数解析失败）时兜底展示原文。
     */
    fun fullText(fields: Map<String, String>, rawJson: String): String {
        if (fields.isEmpty()) return rawJson.trim()
        val primaryKey = listOf("command", "cmd", "content", "text")
            .firstOrNull { !fields[it].isNullOrBlank() }
        val sb = StringBuilder()
        if (primaryKey != null) {
            sb.append(fields.getValue(primaryKey))
        }
        val rest = fields.filterKeys { it != primaryKey }
        if (rest.isNotEmpty()) {
            if (sb.isNotEmpty()) sb.append("\n\n【其它参数】\n")
            rest.entries.joinTo(sb, "\n") { (k, v) -> "$k：$v" }
        }
        return sb.toString()
    }

    /**
     * 结构化摘要：动作 / 目标 / root / 工作目录 / 来源会话，能解析多少给多少，
     * 解析不到的行直接省略，绝不编造。
     *
     * @param root 本次是否以 root 执行；null = 不确定（省略该行）。
     * @param sessionTitle 来源会话名；空 = 拿不到（省略该行）。
     * @param execNote 执行方式补充（如「proot 容器（非 root）」「无障碍」），空则省略。
     */
    fun facts(
        toolName: String,
        fields: Map<String, String>,
        root: Boolean?,
        sessionTitle: String,
        execNote: String = "",
    ): List<ApprovalFact> {
        val out = ArrayList<ApprovalFact>()
        val action = fields["action"]?.trim().orEmpty()
        if (action.isNotEmpty()) {
            val label = ACTION_LABELS[action.lowercase()]
            out += ApprovalFact("动作", if (label != null) "$label（$action）" else action)
        }
        // 目标：按工具语义挑最能说明「动谁」的字段，只给一行，避免摘要变参数表
        val target = targetOf(toolName, fields, action)
        if (target != null) out += target
        if (root != null) {
            out += ApprovalFact("权限", if (root) "root 执行" else "普通权限（非 root）")
        } else if (execNote.isNotBlank()) {
            out += ApprovalFact("执行方式", execNote)
        }
        val workdir = fields["workdir"]?.trim().orEmpty()
        if (workdir.isNotEmpty()) out += ApprovalFact("工作目录", workdir)
        val displayId = fields["display_id"]?.trim().orEmpty()
        if (displayId.isNotEmpty() && displayId != "0") {
            out += ApprovalFact("目标屏幕", "虚拟屏 display_id=$displayId")
        }
        if (sessionTitle.isNotBlank()) out += ApprovalFact("来源会话", sessionTitle)
        return out
    }

    private fun targetOf(
        toolName: String,
        fields: Map<String, String>,
        action: String,
    ): ApprovalFact? {
        fun f(k: String) = fields[k]?.trim().orEmpty()
        return when {
            toolName == "ui_action" && action == "open_app" && f("package").isNotEmpty() ->
                ApprovalFact("目标 App", f("package"))
            toolName == "ui_action" && action == "input" ->
                // 输入文本本身就是要审的内容，全文区有原文；摘要只点明性质不重复贴一遍
                ApprovalFact("目标", "向当前输入框输入文本（全文见下）")
            toolName == "ui_action" && f("text").isNotEmpty() ->
                ApprovalFact("目标控件", "文字「${f("text")}」")
            toolName == "ui_action" && f("view_id").isNotEmpty() ->
                ApprovalFact("目标控件", "id 含「${f("view_id")}」")
            toolName == "ui_action" && f("desc").isNotEmpty() ->
                ApprovalFact("目标控件", "描述「${f("desc")}」")
            toolName == "ui_action" && f("x").isNotEmpty() && f("y").isNotEmpty() ->
                ApprovalFact(
                    "目标坐标",
                    "(${f("x")}, ${f("y")})" +
                        if (f("x2").isNotEmpty() && f("y2").isNotEmpty()) {
                            " → (${f("x2")}, ${f("y2")})"
                        } else {
                            ""
                        },
                )
            f("path").isNotEmpty() -> ApprovalFact("目标文件", f("path"))
            f("package").isNotEmpty() -> ApprovalFact("目标 App", f("package"))
            f("url").isNotEmpty() -> ApprovalFact("目标 URL", f("url"))
            f("repo").isNotEmpty() -> ApprovalFact(
                "目标仓库",
                f("repo") + if (f("branch").isNotEmpty()) "（分支 ${f("branch")}）" else "",
            )
            f("project").isNotEmpty() -> ApprovalFact("项目目录", f("project"))
            f("dir").isNotEmpty() -> ApprovalFact("目标目录", f("dir"))
            else -> null
        }
    }

    /** 已知 action 的中文名（只收实际存在的枚举，未知 action 原样显示）。 */
    private val ACTION_LABELS = mapOf(
        // ui_action
        "click_text" to "点击控件", "click_id" to "点击控件", "click_desc" to "点击控件",
        "tap" to "点击坐标", "long_press" to "长按", "swipe" to "滑动",
        "input" to "输入文本", "back" to "返回", "home" to "回到主页",
        "recents" to "最近任务", "notifications" to "下拉通知栏",
        "lock" to "锁屏", "open_app" to "打开 App",
        // git_remote
        "push" to "推送到 GitHub", "pull" to "拉取更新", "clone" to "克隆仓库",
        "pr" to "开 Pull Request",
        // vdisplay
        "create" to "创建虚拟屏", "resize" to "改虚拟屏尺寸", "destroy" to "销毁虚拟屏",
        "list" to "查看虚拟屏", "launch" to "在虚拟屏打开 App", "isolate" to "调整应用隔离",
    )
}
