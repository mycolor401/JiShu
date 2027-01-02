package dev.jishu.agent.core

/**
 * 审批判定的纯逻辑（不碰 Android、不碰状态，方便单测）。
 *
 * 判定顺序有意为之：先看风险等级，再看用户的全局自动批准档位，
 * 最后才查白名单 —— 这样「总是允许」只对同风险等级生效，
 * 不会因为一次 LOW 的放行连带放开同名工具的 HIGH 用法。
 *
 * 授权粒度从窄到宽：单条命令（规范化匹配，仅真破坏性）→ 命令前缀 →
 * 类别 scope → 工具级。默认档是前缀/类别：同一意图改参数不再重弹；
 * 真破坏性那一小撮（CommandRiskPolicy.isTrulyDestructive）才配单条记。
 */
object ApprovalPolicy {

    /** 审批白名单的 key：工具名 + 风险等级 */
    fun key(toolName: String, risk: Risk): String = "$toolName#${risk.name}"

    /** 命令前缀白名单的 key：工具名 + 风险等级 + 前缀 */
    fun prefixKey(toolName: String, risk: Risk, prefix: String): String =
        "${key(toolName, risk)}#cmd:$prefix"

    /**
     * 类别授权的 key：工具名 + 风险等级 + 类别 scope（见 ToolRiskPolicy.grantScope）。
     * scope 里不放明文路径（build 项目目录先哈希）。
     */
    fun scopeKey(toolName: String, risk: Risk, scope: String): String =
        "${key(toolName, risk)}#scope:$scope"

    /**
     * 整条命令的白名单 key：工具名 + 风险等级 + **规范化后命令的哈希**。
     *
     * 只给真破坏性命令用（见 CommandRiskPolicy.isTrulyDestructive）：
     * 那一小撮不给前缀/类别授权，只能记这一条。但匹配不再逐字：
     * 先 [normalizeCommand]（空白/换行/运算符两侧空格规范化）再哈希，
     * 改个空格不再重弹；换行是分隔符不算空白，改参数/目标仍然是另一条。
     *
     * 旧记录兼容：旧版哈希是「trim 后原文」的哈希，[needApproval] 会同时
     * 查新规范化 key 与旧 key（[legacyFullKey]），已给的授权不会失效重弹。
     */
    fun fullKey(toolName: String, risk: Risk, command: String): String =
        "${key(toolName, risk)}#full:${commandHash(normalizeCommand(command))}"

    /** 旧版逐字 key（trim 后原文哈希），仅用于兼容已存的授权记录。 */
    fun legacyFullKey(toolName: String, risk: Risk, command: String): String =
        "${key(toolName, risk)}#full:${commandHash(command)}"

    /**
     * 命令规范化：引号外连续空白压成单个空格、**换行规范化为分隔符 ` ; `**
     * （换行是命令分隔不是空白：`echo rm -rf /` 与 `echo\nrm -rf /` 绝不能同 key）、运算符
     * （&& || ; | > >> <）两侧统一加空格、去掉尾部分号与首尾空白。
     * 引号内原文不动——`echo "a  b"` 与 `echo "a b"` 是两条不同命令，
     * 不能因为规范化就互相命中。
     */
    fun normalizeCommand(command: String): String {
        // 注释不是命令内容：改注释不重弹；heredoc 正文是数据内容，
        // 以哈希附在末尾区分（正文不同 = 不同命令），正文换行不作分隔符。
        val bodies = ArrayList<String>()
        val stripped = CommandRiskPolicy.stripNonExecutable(command, bodies)
        val sb = StringBuilder()
        var quote: Char? = null
        var pendingSpace = false
        var i = 0
        fun space() {
            if (sb.isNotEmpty() && !sb.endsWith(' ')) sb.append(' ')
            pendingSpace = false
        }
        while (i < stripped.length) {
            val c = stripped[i]
            when {
                quote == '\'' -> {
                    sb.append(c)
                    if (c == '\'') quote = null
                    i++
                }
                quote == '"' -> {
                    // 双引号内反斜杠只转义 $ ` " \ 换行：\" 不闭合引号，
                    // \\ 之后的 " 才闭合——旧实现只看前一字符会判反
                    if (c == '\\' && i + 1 < stripped.length &&
                        stripped[i + 1] in "$`\"\\\n"
                    ) {
                        sb.append(c).append(stripped[i + 1]); i += 2
                    } else {
                        sb.append(c)
                        if (c == '"') quote = null
                        i++
                    }
                }
                c == '\\' && i + 1 < stripped.length -> {
                    if (pendingSpace) space()
                    sb.append(c).append(stripped[i + 1]); i += 2
                }
                c == '\'' || c == '"' -> {
                    if (pendingSpace) space()
                    quote = c
                    sb.append(c)
                    i++
                }
                c == '\n' || c == '\r' -> {
                    // 换行 = 命令分隔符，与分号同权；连续换行只留一个
                    if (sb.isNotEmpty() && !sb.toString().trimEnd().endsWith(";")) {
                        space(); sb.append(";")
                    }
                    pendingSpace = true
                    i++
                }
                c.isWhitespace() -> {
                    pendingSpace = true
                    i++
                }
                c == '&' && stripped.getOrNull(i + 1) == '&' -> {
                    space(); sb.append("&&"); pendingSpace = true; i += 2
                }
                c == '|' && stripped.getOrNull(i + 1) == '|' -> {
                    space(); sb.append("||"); pendingSpace = true; i += 2
                }
                c == ';' || c == '|' -> {
                    space(); sb.append(c); pendingSpace = true; i++
                }
                c == '>' || c == '<' -> {
                    space()
                    sb.append(c)
                    if (stripped.getOrNull(i + 1) == c) {
                        sb.append(c); i++
                    }
                    pendingSpace = true
                    i++
                }
                else -> {
                    if (pendingSpace) space()
                    sb.append(c)
                    i++
                }
            }
        }
        var result = sb.toString().trim().removeSuffix(";").trim()
        if (bodies.isNotEmpty()) {
            result += " <<heredoc:" + bodies.joinToString(",") { "${it.length}:${commandHash(it)}" }
        }
        return result
    }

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
                "$tool · $riskLabel · 命令前缀「${tail.removePrefix("cmd:").replace("\u0000", "")}」"
            tail.startsWith("full:") ->
                "$tool · $riskLabel · 单条命令（规范化匹配）指纹 ${tail.removePrefix("full:").take(8)}…"
            tail.startsWith("scope:") ->
                "$tool · $riskLabel · " +
                    ToolRiskPolicy.scopeLabel(tool, tail.removePrefix("scope:"))
            else -> {
                // 旧版整工具授权里有一批已被收窄失效（ui_action/git_remote/
                // vdisplay/build_apk 的整工具 key、命令类工具的 HIGH 裸 key）：
                // 列表里要明说已失效，用户才知道可以删，而不是以为还生效。
                val riskEnum = runCatching { Risk.valueOf(risk) }.getOrNull()
                val dead = riskEnum != null && !allowToolLevelGrant(tool, riskEnum)
                "$tool · $riskLabel · 整个工具" + if (dead) "（旧版授权，已失效，可删除）" else ""
            }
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
     * 从 shell 命令里取出「可授权的命令前缀」；真破坏性命令返回 null（只能单条记）。
     *
     * 新口径（默认档）：同一意图改参数/路径/文件名不再重弹。
     *  - 适用工具扩到全部命令类：sh / bg / sys_ctl（旧版只有 sh，
     *    sys_ctl/bg 永远只能逐字记）；
     *  - 复合命令按段取前缀再拼：`cd /x && python3 a.py | grep err`
     *    → `python3 + grep`（cd 段不计，换目录不重弹；段序列变了才重弹）；
     *  - 子命令型工具取两词（npm install / git push / pm uninstall /
     *    settings put），其余取命令头一词（python3 a.py 与 python3 b.py 同前缀）；
     *  - 未知命令同样走前缀档，不默认逐字；
     *  - 唯一例外：真破坏性命令（rm -rf /、mkfs、reboot、改 /system…）
     *    返回 null，退回单条规范化授权，每条都要用户点头。
     *
     * 旧前缀记录兼容见 [legacyCommandPrefix]。
     */
    fun commandPrefix(toolName: String, command: String): String? {
        if (toolName !in COMMAND_TOOLS) return null
        val cmd = command.trim()
        if (cmd.isEmpty()) return null
        if (CommandRiskPolicy.isTrulyDestructive(cmd)) return null
        // 命令替换内层命令的前缀一并计入：echo $(date) 与 echo $(cat x) 不同授权
        val allSegments = CommandRiskPolicy.shellSegments(cmd) +
            CommandRiskPolicy.substitutions(cmd)
                .flatMap { CommandRiskPolicy.shellSegments(it, alreadyStripped = true) }
        // 执行性段取不到前缀 → 整条不给前缀（复审 P0-1/P1）：
        // 空前缀段不能再被 filter 丢弃（echo reboot | sh 只剩 echo 会被永久放行）
        val segments = ArrayList<String>()
        for (seg in allSegments) {
            val p = segmentPrefix(seg) ?: return null
            if (p.isNotEmpty()) segments.add(p)
        }
        // cd 段不计入前缀：工作目录是参数不是意图；但整条只有 cd 时保留
        val meaningful = segments.filter { it != "cd" }
        val use = meaningful.ifEmpty { segments }
        if (use.isEmpty()) return null
        return use.joinToString(" + ")
    }

    /**
     * sh/bg 的 root 字段进授权键：批非 root 前缀不能静默放行同前缀
     * root 执行，批非 root 单条（真破坏性）也不能换 root 执行。
     * 非 root 不加标记，旧授权继续生效；root 加标记与旧记录隔离，
     * 旧记录（不分 root）只剩非 root 能命中。
     * workdir 同理：显式工作目录按哈希进键，换目录重新问；
     * 未指定（默认目录）不加标记。
     *
     * 标记带 \u0000 且先剥掉输入里的 \u0000：纯文本标记可伪造——
     * 非 root 命令 `JISHU_ROOT=1 rm x` 的前缀与 root `rm x` 的标记形
     * 同形，批前者等于批后者。\u0000 进不了真命令（execve 截断），
     * 剥掉输入侧的之后只有真标记能带它，撞键不可能。
     */
    fun markedPrefix(prefix: String?, root: Boolean, workdir: String = ""): String? {
        if (prefix == null) return null
        val clean = prefix.replace("\u0000", "")
        val marks = ArrayList<String>()
        if (root) marks += "env:JISHU_ROOT\u0000"
        val wd = workdir.trim()
        if (wd.isNotEmpty()) marks += "wd:${commandHash(wd)}\u0000"
        return if (marks.isEmpty()) clean else marks.joinToString(" + ") + " + " + clean
    }

    /** 单条命令的 root/workdir 标记形（与 [markedPrefix] 同口径）。 */
    fun markedCommand(command: String, root: Boolean, workdir: String = ""): String {
        val clean = command.replace("\u0000", "")
        if (clean.isBlank()) return clean
        val marks = ArrayList<String>()
        if (root) marks += "JISHU_ROOT=1\u0000"
        val wd = workdir.trim()
        if (wd.isNotEmpty()) marks += "JISHU_WD=${commandHash(wd)}\u0000"
        return if (marks.isEmpty()) clean else marks.joinToString(" ") + " " + clean
    }

    /**
     * sys_ctl 授权粒度：cmd 与 verify_cmd **按字段分别**算前缀/破坏性再组合。
     *
     * 不能把两字段拼成一段文本再算：cmd 以未闭合 heredoc 或尾部续行结尾时，
     * 拼在后面的 verify 行会被当正文/参数吞掉，影子字段借道复活。
     * 任一字段真破坏性 → 前缀 null（只能单条记，单条键含两字段全文+root）。
     * 返回 (前缀或 null, 单条匹配用的复合全文)。
     */
    fun sysCtlGrant(
        cmd: String,
        verifyCmd: String,
        root: Boolean,
    ): Pair<String?, String> {
        // 字段自带 \u0000 先剥：分隔符只能由拼接处产生，
        // 否则 cmd 里埋一个就能与另一组 (cmd, verify) 拼出同一单条键。
        val cleanCmd = cmd.replace("\u0000", "")
        val cleanVerify = verifyCmd.replace("\u0000", "")
        val verify = cleanVerify.trim().ifBlank { ToolRiskPolicy.inferVerifyCmd(cleanCmd) }
        val full = ToolRiskPolicy.sysCtlApprovalCommand(cleanCmd, cleanVerify, root)
        val destructive = CommandRiskPolicy.isTrulyDestructive(cleanCmd) ||
            (verify.isNotBlank() && CommandRiskPolicy.isTrulyDestructive(verify))
        if (destructive) return null to full
        val cmdPrefix = commandPrefix("sys_ctl", cleanCmd) ?: return null to full
        val verifyPrefix = if (verify.isBlank()) {
            "noverify"
        } else {
            commandPrefix("sys_ctl", verify) ?: return null to full
        }
        val rootMark = if (root) "env:JISHU_ROOT" else "env:JISHU_NOROOT"
        return "$rootMark + $cmdPrefix + verify:$verifyPrefix" to full
    }

    /**
     * 单段命令的前缀。
     *
     * 收窄规则（审查必修，防一词前缀夹带）：
     *  - 环境赋值计入前缀（LD_PRELOAD=x ls 与 ls 不同授权）；
     *  - sudo 不剥：sudo rm 与 rm 不同授权；
     *  - 路径型命令头用全路径（/data/local/tmp/evil/ls 不命中 ls 的授权）；
     *  - 通用执行器（sh/bash/eval/xargs/find/su/busybox…）不给一词前缀，
     *    必须带内层命令（xargs + rm、find-exec + rm、sh + 脚本名），
     *    内层识别不了返回空（退回单条授权）；
     *  - 子命令型工具跳过全局参数取子命令（git -C path push → git push，
     *    adb -s x shell → adb shell，pm --user 0 uninstall → pm uninstall），
     *    取不到子命令时带首个 flag 区分（git --version ≠ git）。
     * python3/rm 一词前缀是明示设计（改参数不重弹），保留。
     */
    /**
     * 单段前缀。null = 取不到前缀（整条命令不给前缀）；"" = 非执行性段（跳过）。
     */
    private fun segmentPrefix(segment: String): String? {
        val tokens = CommandRiskPolicy.shellTokens(segment)
        if (tokens.isEmpty()) return null
        var i = 0
        val envTokens = ArrayList<String>()
        while (i < tokens.size && tokens[i].matches(Regex("""[A-Za-z_][A-Za-z0-9_]*=.*"""))) {
            // 变量名与取值都进前缀：LD_PRELOAD=evil.so 与 LD_PRELOAD=good.so 不能同授权（复审 P1）
            envTokens += tokens[i]
            i++
        }
        if (i >= tokens.size) return ""  // 纯赋值段，无命令
        val envPart = if (envTokens.isEmpty()) "" else "env:${envTokens.joinToString(",")} + "
        val inner = tokensPrefix(CommandRiskPolicy.stripLeadingRedirects(tokens.drop(i)))
            ?: return null
        if (inner.isEmpty()) return ""
        return envPart + inner
    }

    private fun tokensPrefix(tokens: List<String>): String? {
        if (tokens.isEmpty()) return null
        val headToken = tokens[0]
        val head = headToken.substringAfterLast('/').lowercase()
        val rest = tokens.drop(1)
        // 路径型包装头（/usr/bin/sudo、bin/sh -c）先 unwrap 再记内层，
        // 不能一词全路径放行任意内层；非包装的路径命令全路径即身份
        if (headToken.contains('/') &&
            CommandRiskPolicy.unwrapHead(tokens) == null
        ) return headToken
        // 关键字/包装头与破坏性判定共用 unwrapHead 一份口径：
        // sudo -u root rm、env -u FOO ls、xargs -I {} rm、sh -lc '…'、
        // time/setsid/then/do 包裹的内层都计入前缀，包装身份也区分。
        CommandRiskPolicy.unwrapHead(tokens)?.let { u ->
            if (u.innerShell != null) {
                val inner = ArrayList<String>()
                val sealedSegs = CommandRiskPolicy.shellSegments(u.innerShell) +
                    CommandRiskPolicy.substitutions(u.innerShell)
                        .flatMap {
                            CommandRiskPolicy.shellSegments(it, alreadyStripped = true)
                        }
                for (sg in sealedSegs) {
                    val p = segmentPrefix(sg) ?: return null
                    if (p.isNotEmpty()) inner.add(p)
                }
                val label = if (headToken.contains('/')) {
                    headToken + u.label.removePrefix(head)
                } else {
                    u.label
                }
                return if (inner.isEmpty()) "" else
                    "$label + ${inner.joinToString(" + ")}"
            }
            if (u.inner.isEmpty()) {
                // 块尾关键字（fi/done/esac/}）跳过；包装头取不到内层 → 不给前缀
                return if (u.label in BLOCK_TAIL_KEYWORDS) "" else null
            }
            val innerPrefix = segmentPrefix(u.inner.joinToString(" ")) ?: return null
            val label = if (headToken.contains('/')) {
                headToken + u.label.removePrefix(head)
            } else {
                u.label
            }
            return if (innerPrefix.isEmpty()) "" else "$label + $innerPrefix"
        }
        return when (head) {
            "su" -> {
                // su / su root：切用户本身即意图，按目标用户区分
                "su ${rest.firstOrNull { !it.startsWith("-") } ?: "root"}"
            }
            "sh", "bash", "zsh", "mksh", "ash", "dash", "ksh" -> {
                // sh script.sh：脚本名即身份，换脚本重新问；裸解释器（读 stdin）不给前缀
                val script = rest.firstOrNull { !it.startsWith("-") }
                if (script == null) null else "$head $script"
            }
            ".", "source" -> {
                // source/. 加载脚本：脚本名就是身份，换脚本重新问（复审 P1）
                val script = rest.firstOrNull { !it.startsWith("-") }
                if (script == null) null else "$head $script"
            }
            "find" -> {
                val lower = rest.map { it.lowercase() }
                val eIdx = lower.indexOfFirst { it == "-exec" || it == "-execdir" }
                when {
                    eIdx >= 0 && eIdx + 1 < rest.size -> {
                        val inner = rest.drop(eIdx + 1).takeWhile { it != ";" && it != "+" }
                        if (inner.isEmpty()) null else {
                            val ip = tokensPrefix(inner) ?: return null
                            if (ip.isEmpty()) null else "find-exec + $ip"
                        }
                    }
                    lower.contains("-delete") -> "find-delete"
                    else -> "find"
                }
            }
            "dumpsys" -> {
                // dumpsys 按服务+子命令记：dumpsys battery 的授权不能放行
                // dumpsys deviceidle whitelist +pkg 这类写操作。
                // 第三词只收纯词子命令（activities/whitelist…）或写标志
                // （--reset），包名/数值等参数不计入。
                val svc = rest.firstOrNull { !it.startsWith("-") }?.lowercase()
                if (svc == null) {
                    val first = rest.firstOrNull()?.lowercase()
                    if (first == null) "dumpsys" else "dumpsys $first"
                } else {
                    val after = rest.drop(rest.indexOfFirst { !it.startsWith("-") } + 1)
                    val sub = after.firstOrNull()?.lowercase()
                    val takeSub = sub != null &&
                        (sub.matches(Regex("[a-z][a-z0-9_-]*")) ||
                            sub.startsWith("--"))
                    if (takeSub) "dumpsys $svc $sub" else "dumpsys $svc"
                }
            }
            in SUBCOMMAND_HEADS -> {
                val sub = subcommandOf(rest)
                if (sub != null) {
                    "$head $sub"
                } else {
                    // 没有子命令（如 git --version）：带首个参数区分，不能退化成裸 head
                    val first = rest.firstOrNull()?.lowercase()
                    if (first == null) head else "$head $first"
                }
            }
            else -> head
        }
    }

    /** 块尾关键字：本身不是命令，前缀为空可跳过 */
    private val BLOCK_TAIL_KEYWORDS = setOf("fi", "done", "esac", "}")

    /** 带值的全局参数：跳过时要连值一起跳（git -C path、adb -s serial、pm --user 0）。 */
    private val VALUE_FLAGS = setOf(
        "-C", "-c", "-s", "-H", "-P", "--user", "--prefix", "--git-dir",
        "--work-tree", "--index-url", "--registry", "-t", "--target",
    )

    /** 跳过全局参数后取子命令；取不到返回 null。 */
    private fun subcommandOf(rest: List<String>): String? {
        var i = 0
        while (i < rest.size) {
            val t = rest[i]
            when {
                t in VALUE_FLAGS -> i += 2
                t.startsWith("-") -> i++
                else -> return t.lowercase().takeIf { !it.contains('/') }
            }
        }
        return null
    }

    /** 第二个词是子命令、能代表意图的工具：前缀取两词，换子命令要重新问。 */
    private val SUBCOMMAND_HEADS = setOf(
        "npm", "pnpm", "yarn", "pip", "pip3", "git", "cargo", "go", "gradle",
        "pm", "settings", "am", "cmd", "svc", "apt", "apt-get", "dnf", "brew",
        "docker", "kubectl", "adb", "fastboot",
    )

    /**
     * 旧版前缀算法（单条无元字符、前两词、危险词开头不给），仅用于匹配
     * 已存的旧前缀授权记录，避免升级后用户已给的授权失效重弹一遍。
     */
    fun legacyCommandPrefix(toolName: String, command: String): String? {
        if (toolName != "sh") return null
        val cmd = command.trim()
        if (cmd.isEmpty()) return null
        if (cmd.any { it in ";|&><`$()\n" }) return null
        val tokens = cmd.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return null
        if (tokens[0].lowercase() in LEGACY_DANGEROUS_HEADS) return null
        val two = tokens.take(2).joinToString(" ").lowercase()
        if (two in LEGACY_DANGEROUS_PAIRS) return null
        return tokens.take(2).joinToString(" ")
    }

    private val LEGACY_DANGEROUS_HEADS = setOf(
        "rm", "dd", "mkfs", "su", "sudo", "reboot", "shutdown",
        "wipe", "fastboot", "flash",
    )

    private val LEGACY_DANGEROUS_PAIRS = setOf(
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
     *  - 按类别授权的工具（ui_action / git_remote / vdisplay / build_apk / sys_ctl）
     *    → 走 [scopeKey]，整工具 key 一律不算数：旧版本点「总是允许」写下的
     *    `ui_action#HIGH` 这类条目随之失效，不会悄悄放行输入/点击/push/销毁虚拟屏；
     *  - 其余工具照旧可以工具级授权。
     */
    fun allowToolLevelGrant(toolName: String, risk: Risk): Boolean =
        toolName !in SCOPED_TOOLS && toolName !in COMMAND_TOOLS

    /**
     * 能用参数执行任意 shell 的工具：**全风险**禁整工具授权。
     * 只禁 HIGH 时 bg kill 点一次「总是允许」拿到 bg#MEDIUM 裸 key，
     * 之后 bg start 任意 root 命令（MEDIUM）严格档都不再问——活口必须堵死。
     * 旧 bg#MEDIUM/sh#MEDIUM 裸记录随之失效并在设置页标注。
     */
    private val COMMAND_TOOLS = setOf("sh", "bg", "sys_ctl")

    /** 授权粒度已收窄到类别/逐字命令的工具：整工具永久授权对它们全部失效。 */
    private val SCOPED_TOOLS = setOf("ui_action", "git_remote", "vdisplay", "build_apk", "sys_ctl", "build_env", "app")

    /**
     * 是否需要弹审批。
     * @param risk 本次调用的实际风险（effectiveRisk，可能被参数抬高）
     * @param autoApproveLevel 0=全部审批（除只读） 1=自动放行中风险；高风险恒需确认
     * @param alwaysAllow 永久白名单（跨会话）
     * @param sessionAllowed 本次会话内放行（切会话清空）
     * @param commandPrefix 本次调用的命令前缀（来自 [commandPrefix]）；null = 不按前缀授权
     * @param fullCommand 整条命令原文（用于 [fullKey] 的逐字授权）；null/空 = 不按整条授权
     * @param scope 本次调用的授权类别（ToolRiskPolicy.grantScope）；null = 不按类别授权
     * @param legacyCommandPrefix 旧版算法算出的前缀，仅匹配已存旧记录
     */
    fun needApproval(
        toolName: String,
        risk: Risk,
        autoApproveLevel: Int,
        alwaysAllow: Set<String>,
        sessionAllowed: Map<String, Boolean>,
        commandPrefix: String? = null,
        fullCommand: String? = null,
        scope: String? = null,
        legacyCommandPrefix: String? = null,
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
        // 真破坏性命令不查任何前缀白名单：旧版 chmod -R/mount -o 这类
        // HIGH 前缀记录不能放行现在的真破坏性命令，只能单条规范化匹配。
        val destructive = !fullCommand.isNullOrBlank() &&
            CommandRiskPolicy.isTrulyDestructive(fullCommand)
        // 命令前缀白名单：只对「同工具 + 同风险 + 同前缀」生效。
        // 新旧两种前缀算法都查：旧记录（如 `ls -l` 两词前缀）升级后继续生效。
        for (prefix in if (destructive) {
            emptyList()
        } else {
            listOfNotNull(commandPrefix, legacyCommandPrefix).distinct()
        }) {
            val pk = prefixKey(toolName, risk, prefix)
            if (alwaysAllow.contains(pk)) return false
            if (sessionAllowed[pk] == true) return false
        }
        // 类别白名单：只对「同工具 + 同风险 + 同类别」生效
        // （导航类授权不会放行输入类——两者风险等级也不同，双重隔离）
        if (!scope.isNullOrBlank()) {
            val sk = scopeKey(toolName, risk, scope)
            if (alwaysAllow.contains(sk)) return false
            if (sessionAllowed[sk] == true) return false
        }
        // 整条命令白名单：规范化后相同才命中（真破坏性命令的单条粒度）。
        // 旧版逐字 key 一并查，已存授权不失效。
        if (!fullCommand.isNullOrBlank() && toolName in COMMAND_TOOLS) {
            for (fk in listOf(fullKey(toolName, risk, fullCommand),
                legacyFullKey(toolName, risk, fullCommand)).distinct()) {
                if (alwaysAllow.contains(fk)) return false
                if (sessionAllowed[fk] == true) return false
            }
        }
        return true
    }
}