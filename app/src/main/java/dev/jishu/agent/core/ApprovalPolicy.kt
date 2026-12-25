package dev.jishu.agent.core

/**
 * 审批判定的纯逻辑（不碰 Android、不碰状态，方便单测）。
 *
 * 判定顺序有意为之：先看风险等级，再看用户的全局自动批准档位，
 * 最后才查白名单 —— 这样「总是允许」只对同风险等级生效，
 * 不会因为一次 LOW 的放行连带放开同名工具的 HIGH 用法。
 *
 * 1429 起白名单多一档粒度：**命令前缀**。
 * 之前点「总是允许」只能放行整个 `sh#HIGH`，放行一次 `npm install` 就等于
 * 放开任意 shell 命令 —— 要么每次重复点确认，要么一次放开整个 shell，都不合理。
 * 现在可以为单条命令前缀（如 `npm install`）单独授权，其它命令照旧要确认。
 */
object ApprovalPolicy {

    /** 审批白名单的 key：工具名 + 风险等级 */
    fun key(toolName: String, risk: Risk): String = "$toolName#${risk.name}"

    /** 命令前缀白名单的 key：工具名 + 风险等级 + 前缀 */
    fun prefixKey(toolName: String, risk: Risk, prefix: String): String =
        "${key(toolName, risk)}#cmd:$prefix"

    /**
     * 整条命令的白名单 key：工具名 + 风险等级 + **命令原文的哈希**。
     *
     * 给「取不到命令前缀」的那类命令用（复合命令 `cd x && python3 -c "..."`、
     * 带管道重定向的、首词是 rm/su 等危险命令的）。
     *
     * 口径是**逐字相同才命中**：用户点一次「总是允许这条命令」，只放开这一条原文；
     * 改一个字符就重新问。这是粒度上唯一安全的中间档 ——
     * 退到工具级（`sh#HIGH`）等于永久放开所有 root 命令（1432 修掉的旧漏洞），
     * 而完全不给授权就是用户现在踩的坑：几十次同样的弹窗只能一次一次点。
     */
    fun fullKey(toolName: String, risk: Risk, command: String): String =
        "${key(toolName, risk)}#full:${commandHash(command)}"

    /**
     * 把白名单 key 翻成人类可读的一行（设置页「已授权」列表用）。
     *
     * 为什么不让界面直接显示原始 key：`sh#HIGH#full:a1b2c3d4e5f6a7b8` 这种串
     * 用户看不出是什么命令、也就没法判断该不该撤销。逐字授权那条尤其重要 ——
     * 用户点过一次「总是允许这条命令」之后，得能在列表里认出是哪一条。
     *
     * 这里只显示哈希前 8 位（不显示命令原文）：命令里可能带 token / 密码，
     * 主动把它渲染到界面上不如留一个指纹 + 一键清除。
     */
    fun describeKey(key: String): String {
        if (key.isBlank()) return key
        val parts = key.split("#")
        val tool = parts.getOrNull(0).orEmpty()
        val risk = parts.getOrNull(1).orEmpty()
        // 前缀 / 逐字命令里本身可能含 #（如 shell 注释），后面的段要整体拼回去
        val tail = if (parts.size > 2) parts.drop(2).joinToString("#") else ""
        val riskLabel = when (risk) {
            "HIGH" -> "高危"
            "MEDIUM" -> "中风险"
            "LOW" -> "只读"
            else -> risk
        }
        return when {
            tail.startsWith("cmd:") ->
                "$tool · $riskLabel · 命令前缀「${tail.removePrefix("cmd:")}」"
            tail.startsWith("full:") ->
                "$tool · $riskLabel · 逐字命令 ${tail.removePrefix("full:").take(8)}…"
            else -> "$tool · $riskLabel · 整个工具"
        }
    }

    /** 命令原文的 SHA-256 前 16 位十六进制（够用且 key 不会太长）。空命令返回空串。 */
    fun commandHash(command: String): String {
        val norm = command.trim()
        if (norm.isEmpty()) return ""
        return runCatching {
            val md = java.security.MessageDigest.getInstance("SHA-256")
            md.digest(norm.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }.take(16)
        }.getOrDefault("")
    }

    /**
     * 从 shell 命令里取出「可授权的命令前缀」；取不到（或不适合按前缀授权）返回 null。
     *
     * 保守规则（任一命中就返回 null，退回工具级授权）：
     *  - 不是 sh 工具；
     *  - 命令含 shell 元字符（; | & > < ` $ ( ) 换行）—— 前两个词不能代表整条命令，
     *    例如 `npm install && rm -rf ~` 授权前缀等于把后半条也放过去了；
     *  - 第一个词命中危险命令（rm / dd / mkfs / pm / settings / reboot / su …）。
     *
     * 其余情况取「第一行的前两个词」：`npm install -g foo` → `npm install`；
     * 单词语句取该词：`ls` → `ls`。
     */
    fun commandPrefix(toolName: String, command: String): String? {
        if (toolName != "sh") return null
        val cmd = command.trim()
        if (cmd.isEmpty()) return null
        // 含元字符 = 复合命令，前缀没有代表性
        if (cmd.any { it in ";|&><`$()\n" }) return null
        val tokens = cmd.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return null
        if (tokens[0].lowercase() in DANGEROUS_HEADS) return null
        val two = tokens.take(2).joinToString(" ").lowercase()
        if (two in DANGEROUS_PAIRS) return null
        return tokens.take(2).joinToString(" ")
    }

    /**
     * 第一个词命中这些就不给前缀授权：这些命令本身（不看参数）就足以造成不可逆后果。
     * 只收「怎么用都危险」的：rm/dd/mkfs/su/reboot/wipe/flash 之类。
     * 刻意不收 pm / settings / chmod —— 它们的危险用法和只读用法靠第二个词就能区分
     * （pm list vs pm uninstall、settings get vs settings put），
     * 收进来会让「pm list」这类只读命令也被迫整工具授权，白丢粒度。
     */
    private val DANGEROUS_HEADS = setOf(
        "rm", "dd", "mkfs", "su", "sudo", "reboot", "shutdown",
        "wipe", "fastboot", "flash",
    )

    /**
     * 「危险用法靠第二个词区分」的那几个命令：只有这两词组合才不许前缀授权
     * （pm list 允许前缀授权，pm uninstall 不允许）。
     */
    private val DANGEROUS_PAIRS = setOf(
        "pm uninstall", "pm clear", "settings put", "am force-stop",
        "chmod 777", "chown root",
    )

    /**
     * 能不能给这个工具「工具级」的授权（即 [key] 那个裸 key）。
     *
     * 高危的**命令类工具**一律不给。判据不是「名字是不是 sh」，而是「这个工具能不能用
     * 参数跑任意 shell」—— 1432 只挡了 sh 一个，于是：
     *  - `sys_ctl{cmd}` 直接 rt.shell(cmd, root=true)：点一次「总是允许」= 永久全开
     *  - `bg{action=start, command}` 写脚本再 nohup：同样能跑任意命令
     * 三个工具共用同一个逃逸面，必须一起挡。
     *
     * 口径：
     *  - 有命令前缀 → 走 [prefixKey]（只放开这一条命令），不受本函数限制；
     *  - 无前缀 → 走 [fullKey]（逐字相同才命中）；
     *  - 其余工具（build_apk / ui_action / vdisplay 等）→ 照旧可以工具级授权。
     */
    fun allowToolLevelGrant(toolName: String, risk: Risk): Boolean =
        !(risk == Risk.HIGH && toolName in COMMAND_TOOLS)

    /** 能用参数执行任意 shell 的工具（工具级授权对它们的 HIGH 用法无效）。 */
    private val COMMAND_TOOLS = setOf("sh", "bg", "sys_ctl")

    /**
     * 是否需要弹审批。
     * @param risk 本次调用的实际风险（effectiveRisk，可能被参数抬高）
     * @param autoApproveLevel 0=全部审批（除只读） 1=自动放行中风险；高风险恒需确认
     * @param alwaysAllow 永久白名单（跨会话）
     * @param sessionAllowed 本次会话内放行（切会话清空）
     * @param commandPrefix 本次调用的命令前缀（来自 [commandPrefix]）；null = 不按前缀授权
     * @param fullCommand 整条命令原文（用于 [fullKey] 的逐字授权）；null/空 = 不按整条授权
     */
    fun needApproval(
        toolName: String,
        risk: Risk,
        autoApproveLevel: Int,
        alwaysAllow: Set<String>,
        sessionAllowed: Map<String, Boolean>,
        commandPrefix: String? = null,
        fullCommand: String? = null,
    ): Boolean {
        // 只读工具永不打扰用户
        if (risk == Risk.LOW) return false
        // 中风险可以按档位放行
        if (risk == Risk.MEDIUM && autoApproveLevel >= 1) return false
        // HIGH 永不因档位自动放行：root 执行、删除文件、改系统设置这类操作
        // 即使把档位拉到最高，也必须每次人工点一次「允许」，只有用户显式
        // 「总是允许」写进白名单才豁免。这是旧实现的漏洞所在 —— 档位 2 曾
        // 连 HIGH 一起静默放行，等于把 root 命令交给了模型自决。
        val k = key(toolName, risk)
        // 工具级白名单要过一道门：高-risk shell 的裸 key 不算数（见 allowToolLevelGrant）。
        // 顺带把历史遗留的 `sh#HIGH` 白名单条目也一并失效 —— 那正是旧漏洞的产物。
        if (allowToolLevelGrant(toolName, risk)) {
            if (alwaysAllow.contains(k)) return false
            if (sessionAllowed[k] == true) return false
        }
        // 命令前缀白名单：只对「同工具 + 同风险 + 同前缀」生效
        if (commandPrefix != null) {
            val pk = prefixKey(toolName, risk, commandPrefix)
            if (alwaysAllow.contains(pk)) return false
            if (sessionAllowed[pk] == true) return false
        }
        // 整条命令白名单：逐字相同才命中（给「取不到前缀」的复合命令一个授权粒度）
        if (!fullCommand.isNullOrBlank()) {
            val fk = fullKey(toolName, risk, fullCommand)
            if (alwaysAllow.contains(fk)) return false
            if (sessionAllowed[fk] == true) return false
        }
        return true
    }
}