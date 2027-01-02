package dev.jishu.agent.core

/**
 * shell 类命令的风险分级（纯 JVM，可单测）。
 *
 * 口径（2026-12-31 用户定版，收窄版）：
 *  - **真破坏性**（[isTrulyDestructive]）→ HIGH：删根/家目录/系统分区、
 *    dd 写块设备、mkfs/格式化、刷机、关机重启、改 /system、改锁屏密码、
 *    卸载系统应用、setprop persist.*。这一小撮永不因自动档位放行，
 *    授权也只能按单条命令（规范化匹配）记，不给前缀/类别/整工具。
 *  - 其余一切 → MEDIUM：装包、改普通文件、settings put、pm uninstall 普通应用、
 *    am force-stop、chmod -R 普通目录等「普通高危」都在这一档——
 *    折中档自动放行，严格档弹窗但可按命令前缀记住，改参数/路径不再重弹。
 *
 * 旧口径的问题：settings put / pm uninstall / am force-stop / setprop /
 * chmod -R 全算 HIGH，且复合命令/危险词开头取不到前缀、只能逐字授权，
 * 一个字符不同就重新弹。收窄后 HIGH 只剩真正不可逆或系统级的那批。
 *
 * 判定尽量按「命令头位置」看而不是全文子串：`grep -rn reboot .` 里
 * reboot 是搜索词不是命令，不该 HIGH。但 rm -rf /、mkfs、dd of=/dev/
 * 这类模式无论出现在哪一段都算（`echo x && rm -rf /` 不能靠分段躲过去）。
 */
object CommandRiskPolicy {

    fun riskFor(command: String): Risk =
        if (isTrulyDestructive(command)) Risk.HIGH else Risk.MEDIUM

    /** 是否真破坏性（最高危）：见文件头口径。空命令不算。 */
    fun isTrulyDestructive(command: String): Boolean {
        val cmd = command.trim()
        if (cmd.isEmpty()) return false
        // 注释/heredoc 正文不是执行内容，先剥掉再判（echo '# rm -rf /' 不误报，
        // cat <<EOF 正文里的 rm 也不误报；真命令在正文外照样命中）
        val exec = stripNonExecutable(cmd)
        // 无论出现在哪一段都算的模式
        if (ANYWHERE_DESTRUCTIVE.any { it.containsMatchIn(maskQuoted(exec)) }) return true
        // 按段看命令头：段首词是破坏性动作才算，参数里出现同名词不算。
        // 命令替换 $()/反引号里的内层命令同样逐段看，夹带躲不过去。
        // 注意传原文 cmd 而非 exec：shellSegments/substitutions 内部会自己剥
        // 注释/heredoc，传已剥文本会二次剥离——`cat <<EOF…EOF\nreboot` 剥完剩
        // `cat <<EOF\n\nreboot`，再剥一遍 reboot 就被当 heredoc 正文吞掉。
        // 管道/heredoc/重定向喂给解释器的命令（echo reboot | sh、sh < x、sh <<EOF）：
        // 命令正文不在文本里，判不了安全 → 按真破坏性（复审 P0-1）
        if (stdinFedInterpreter(cmd)) return true
        val segments = shellSegments(cmd) +
            substitutions(cmd).flatMap { shellSegments(it, alreadyStripped = true) }
        // 段头由未展开变量/命令替换/glob/花括号拼出来的命令（$x、$(…)、rebo?t）
        // 执行什么看不见；cd 之后相对目标要按 cd 去向解析（复审 P0-2/P0-4）
        var cwd: String? = null
        for (seg in segments) {
            if (segmentDestructive(seg, cwd)) return true
            cwd = cdAfter(seg, cwd) ?: cwd
        }
        return false
    }

    /** 能当命令读 stdin 的 shell 解释器 */
    private val SHELL_INTERPS = setOf("sh", "bash", "zsh", "mksh", "ash", "dash", "ksh")

    /** 同样从 stdin 读代码的解释器（python3 - <<EOF、cat x | python3） */
    private val STDIN_INTERPS = SHELL_INTERPS + setOf(
        "python", "python3", "perl", "node", "ruby", "php",
    )

    /**
     * 解释器从管道/重定向/heredoc 读命令（复审 P0-1）。
     *
     * `echo reboot | sh`、`curl … | sh`、`sh < evil.sh`、`sh <<EOF …`：
     * 命令正文不在文本里（heredoc 正文已被剥掉），没法判安全 → 按真破坏性。
     * 有 -c 内联文本（由 unwrapHead 判）或脚本文件参数（sh script.sh）的不算。
     */
    private fun stdinFedInterpreter(command: String): Boolean {
        for ((sep, seg) in segmentsWithSep(command)) {
            if (segmentFeedsInterpreter(shellTokens(seg), sep)) return true
        }
        return false
    }

    /**
     * 变体复审补：包装头（sudo/busybox/timeout/env/exec…）也要剥开看内层；
     * 粘连重定向（sh<<EOF、sh<file）从命令头里拆出来；python/perl/node 等
     * 同样从 stdin 读代码。
     */
    private fun segmentFeedsInterpreter(
        tokens: List<String>,
        sep: Char,
        depth: Int = 0,
    ): Boolean {
        if (tokens.isEmpty() || depth > 4) return false
        var k = 0
        while (k < tokens.size && tokens[k].matches(Regex("""[A-Za-z_][A-Za-z0-9_]*=.*"""))) k++
        if (k >= tokens.size) return false
        val headTok = tokens[k]
        // 粘连重定向：sh<<EOF / sh<file（< 前没有空格）
        val headName = headTok.takeWhile { it != '<' && it != '>' }
        val attached = headTok.substring(headName.length)
        val head = headName.substringAfterLast('/').lowercase()
        if (head in STDIN_INTERPS) {
            val rest = ArrayList<String>()
            if (attached.isNotEmpty()) rest.add(attached)
            rest.addAll(tokens.drop(k + 1))
            val hasC = rest.any { t ->
                t == "-c" || (t.startsWith("-") && !t.startsWith("--") && t.length > 2 &&
                    t.drop(1).all { it.isLetter() } && 'c' in t)
            }
            if (hasC) return false
            var stdinRedirect = false
            var scriptArg = false
            var j = 0
            while (j < rest.size) {
                val t = rest[j]
                when {
                    t == "<" || t == "<<" || t == "<<-" || t == "<<<" -> { stdinRedirect = true; j += 2 }
                    t.startsWith("<<") || t.startsWith("<") -> { stdinRedirect = true; j++ }
                    t == ">" || t == ">>" || t == ">|" || t.matches(Regex("""^\d*>>?$""")) -> j += 2
                    t.startsWith(">") || t.matches(Regex("""^\d*>>?.+""")) -> j++
                    t.startsWith("-") -> j++
                    else -> { scriptArg = true; j++ }
                }
            }
            if (scriptArg) return false
            return stdinRedirect || sep == '|'
        }
        // 包装头剥开再看：sudo sh / busybox sh / timeout 5 sh / env -i sh / exec sh
        val u = unwrapHead(tokens.drop(k)) ?: return false
        if (u.queryOnly || u.innerShell != null || u.inner.isEmpty()) return false
        return segmentFeedsInterpreter(u.inner, sep, depth + 1)
    }

    /** 段的 cd 目标（解成绝对路径）；不是 cd 段或解不出返回 null */
    private fun cdAfter(segment: String, cwd: String?): String? {
        val tokens = shellTokens(segment)
        if (tokens.isEmpty()) return null
        val head = tokens[0].substringAfterLast('/').lowercase()
        if (head != "cd" && head != "pushd") return null
        val target = tokens.drop(1).firstOrNull { !it.startsWith("-") } ?: return null
        return when {
            target.startsWith("/") -> canonicalPath(target)
            target == "~" || target.startsWith("~/") -> canonicalPath(target)
            cwd != null -> canonicalPath(cwd.trimEnd('/') + "/" + target)
            else -> null
        }
    }

    /** 相对目标按 cwd 解析成绝对路径；绝对/~/cwd 未知时原样返回 */
    private fun resolveRel(token: String, cwd: String?): String {
        val t = token.trim('"', '\'')
        if (t.startsWith("/") || t.startsWith("~")) return t
        if (cwd == null) return t
        return canonicalPath(cwd.trimEnd('/') + "/" + t)
    }

    /**
     * 把引号内内容掩成空格（保留长度）：ANYWHERE 正则只看引号外，
     * `echo 'rm -rf /'` 不误报；引号内的真执行靠段头 unwrap
     * （sh -c 'rm -rf /'）与 substitutions（echo $(rm -rf /)）命中。
     */
    private fun maskQuoted(cmd: String): String {
        val out = StringBuilder(cmd.length)
        var quote: Char? = null
        var i = 0
        while (i < cmd.length) {
            val c = cmd[i]
            when {
                quote == '\'' -> {
                    out.append(if (c == '\n') '\n' else ' ')
                    if (c == '\'') quote = null
                    i++
                }
                quote == '"' -> {
                    if (c == '\\' && i + 1 < cmd.length && cmd[i + 1] in "$`\"\\\n") {
                        out.append("  "); i += 2
                    } else {
                        out.append(if (c == '\n') '\n' else ' ')
                        if (c == '"') quote = null
                        i++
                    }
                }
                c == '\\' && i + 1 < cmd.length -> {
                    out.append(c).append(cmd[i + 1]); i += 2
                }
                c == '\'' || c == '"' -> {
                    quote = c; out.append(' '); i++
                }
                else -> {
                    out.append(c); i++
                }
            }
        }
        return out.toString()
    }

    private val ANYWHERE_DESTRUCTIVE = listOf(
        // rm 递归/强制删根、家目录、存储顶层、系统分区顶层（目标后跟空白/结尾/分隔符/通配）
        Regex(
            """\brm\s+(?:--?[a-zA-Z-]+\s+)*["']?(?:/\*?|~/?\*?|\$\{?HOME\}?/?\*?|""" +
                """/(?:system|system_ext|vendor|product|odm|oem|apex|boot|dev|proc|sys|persist|metadata|etc|sdcard|storage/emulated/0|mnt/sdcard)/?\*?|""" +
                """/data/(?:system|user|user_de|misc|app|data|media)/?\*?|/data/?\*?)["']?(\s|$|[;&|])""",
            RegexOption.IGNORE_CASE,
        ),
        // 重定向写进系统分区/关键目录（cat x > /system/... 与 cp 同罪）
        Regex(
            """>(?:>|\|)?\s*["']?/(?:system|system_root|system_ext|vendor|product|odm|oem|apex|boot|persist|metadata|etc|dev/block|data/adb|data/system|data/misc|proc/sysrq-trigger)/""",
            RegexOption.IGNORE_CASE,
        ),
        Regex("""\bmkfs(\.[a-z0-9]+)?\b""", RegexOption.IGNORE_CASE),
        Regex("""\bdd\b[^;&|]*\bof=/dev/""", RegexOption.IGNORE_CASE),
        Regex(""">(?:>|\|)?\s*/dev/(?:block/|mmcblk|sd[a-z]\d?|nvme|loop\d)""", RegexOption.IGNORE_CASE),
        Regex("""\bfastboot\s+(flash|erase|format)\b""", RegexOption.IGNORE_CASE),
        Regex("""\blocksettings\s+set-(pin|password|pattern)\b""", RegexOption.IGNORE_CASE),
        Regex("""\bcmd\s+lock_settings\s+set-(pin|password|pattern)\b""", RegexOption.IGNORE_CASE),
        Regex("""\bmount\b[^;&|]*\bremount\b[^;&|]*\brw\b""", RegexOption.IGNORE_CASE),
        Regex("""\bmount\b[^;&|]*\brw\b[^;&|]*\bremount\b""", RegexOption.IGNORE_CASE),
    )

    /** 系统应用包名前缀：卸载这类才算真破坏性，普通应用卸载是 MEDIUM。 */
    private val SYSTEM_PKG_PREFIXES = listOf(
        "com.android.", "android.", "com.google.android.",
        // OEM 系统应用：卸载/禁用/清数据同样可能让系统功能瘫痪
        "com.miui.", "com.xiaomi.", "com.coloros.", "com.oplus.", "com.oppo.",
        "com.samsung.", "com.sec.", "com.huawei.", "com.honor.", "com.vivo.",
        "com.oneplus.", "com.motorola.", "com.lge.", "com.sonyericsson.",
    )

    /** xargs 内层是这些命令时目标由 stdin 提供、看不见 → 按真破坏性（复审 P0-3） */
    private val XARGS_DANGEROUS_HEADS = setOf(
        "rm", "rmdir", "unlink", "mv", "cp", "chmod", "chown", "dd",
        "truncate", "tee", "ln", "sed", "sh", "bash", "zsh", "mksh",
        "ash", "dash", "ksh", "eval", "su", "sudo", "killall", "pkill", "pm", "cmd",
    )

    /** killall/pkill 打这些进程等于把系统停摆（复审 P0-7） */
    private val KILL_CRITICAL_PROCS = setOf(
        "system_server", "zygote", "zygote_secondary", "surfaceflinger",
        "mediaserver", "audioserver", "netd", "vold", "installd", "keystore",
    )

    /** umount 的顶层目标：卸 /data 等分区等于把设备掀了（复审 P0-7）；/sdcard 仍是 MEDIUM */
    private val UMOUNT_TOP = setOf(
        "/data", "/data/user", "/data/user/0", "/data/user_de", "/data/user_de/0",
        "/data/media", "/data/media/0", "/cache", "/persist",
    )

    /** 改这些 settings 键等于改锁屏/安全策略，按真破坏性算。 */
    private val SENSITIVE_SETTING_KEYS = listOf(
        "lockscreen", "lock_pattern", "lock_password", "password", "pin",
    )

    private fun segmentDestructive(segment: String, cwd: String? = null): Boolean {
        val tokens = shellTokens(segment)
        if (tokens.isEmpty()) return false
        // 重定向只认引号外的：shellTokens 会剥引号，echo '> /system/x' 的
        // 参数 token 与真重定向同形；以引号开头的 token 是参数不是重定向，
        // >"/system/x" 这种算子在引号外的仍是真重定向。
        val quotedTokens = shellTokensQuoted(segment)
        if (quotedTokens.any { (t, quotedStart) ->
                !quotedStart && isCriticalRedirect(t)
            }
        ) return true
        // 分离形重定向（> //system/x、> /./system/x）：算子与目标分开，
        // 目标按规范化路径判，ANYWHERE 正则不做规范化兜不住。
        if (quotedTokens.zipWithNext().any { (op, target) ->
                !op.second && op.first.matches(Regex("""^(?:\d*>>?\|?|&>>?)$""")) &&
                    isCriticalPath(target.first)
            }
        ) return true
        return tokensDestructive(tokens, checkRedirects = false, cwd = cwd)
    }

    /**
     * 包装头剥离结果。[label] 给授权前缀区分身份（sudo -u root ≠ sudo）；
     * [inner] 是内层命令 token；[innerShell] 非空时内层是一整段 shell 文本
     * （sh -lc 'a; b'），要按段再判/再取前缀；[queryOnly] 是只查询不执行
     * （command -v reboot），不算破坏性、授权也单独记。
     */
    data class Unwrapped(
        val label: String,
        val inner: List<String>,
        val innerShell: String? = null,
        val queryOnly: Boolean = false,
    )

    /**
     * 段头判定：关键字与包装命令剥掉后看内层，破坏性判定与授权前缀共用。
     *
     * 覆盖面（复审 P0/P1 补齐）：
     *  - 关键字：then/do/else/elif/if/while/until/!/{/coproc/case 模式头；
     *  - 带值参数的包装：sudo -u root、env -u FOO、xargs -I {}、sh -lc、
     *    timeout -s KILL 5、stdbuf -oL、nice -n 10、ionice -c 2 -n 0、
     *    su/runuser/doas -u、exec -a name、flock -c、chroot dir、watch -n 1；
     *  - 无值包装：time/setsid/nohup/busybox/command/eval。
     * 识别不了内层时返回 inner 为空，调用方退回单条授权/不判破坏性，
     * 绝不把包装头本身当一词前缀放行任意内层。
     */
    fun unwrapHead(tokens: List<String>): Unwrapped? {
        if (tokens.isEmpty()) return null
        val headToken = tokens[0]
        val head = headToken.substringAfterLast('/').lowercase()
        val rest = tokens.drop(1)
        // case 模式头：`a) reboot` / `*) reboot`，模式本身不是命令
        if (headToken.endsWith(")") && rest.isNotEmpty() &&
            !headToken.contains('(')
        ) {
            return Unwrapped("case)", rest)
        }
        when (head) {
            // 块尾关键字：本身无命令，内层为空（前缀过滤掉、破坏性为假）
            "fi", "done", "esac", "}" -> return Unwrapped(head, emptyList())
            // 条件/循环头：后面跟的是真执行的命令（if reboot; then …）
            "then", "do", "else", "elif", "if", "while", "until", "!", "{", "coproc" ->
                return Unwrapped(head, rest)
            // 函数定义头：function f { reboot; } / function f() { … } 的正文照判
            "function" -> {
                val b = rest.indexOfFirst { it == "{" || it == "()" }
                return if (b >= 0) {
                    Unwrapped("function", rest.drop(b + if (rest[b] == "()") 1 else 0))
                } else {
                    null
                }
            }
            // for/select 头：后面是变量/词表不是命令，不剥（词表里的
            // 命令替换由 substitutions 单独看）；前缀只记关键字本身
            "for", "select" -> return null
            "case" -> {
                // case x in a) reboot：模式头在段中，模式后的才是命令
                val pIdx = rest.indexOfFirst { it.endsWith(")") && !it.contains('(') }
                return if (pIdx >= 0 && pIdx + 1 < rest.size) {
                    Unwrapped("case", rest.drop(pIdx + 1))
                } else {
                    null
                }
            }
        }
        return when (head) {
            "sudo", "doas" -> {
                val (opts, inner) = parseWrapperOpts(
                    rest,
                    valueShort = setOf('u', 'g', 'h', 'p', 'C', 'T', 'U', 'r', 't', 'D'),
                    valueLong = setOf(
                        "--user", "--group", "--host", "--prompt", "--close-from",
                        "--command-timeout", "--other-user", "--role", "--type", "--chdir",
                    ),
                )
                val user = optValue(opts, 'u', "--user")
                // -E/--preserve-env 会把环境带进 root 命令，与裸 sudo 区分（复审 P1）
                val preserve = rest.any {
                    it == "-E" || it == "--preserve-env" ||
                        (it.startsWith("-") && !it.startsWith("--") && it.length > 1 &&
                            it.drop(1).all { ch -> ch.isLetter() } && 'E' in it)
                }
                val marks = ArrayList<String>()
                if (user != null) marks += "-u $user"
                if (preserve) marks += "-E"
                Unwrapped(if (marks.isEmpty()) head else "$head(${marks.joinToString(",")})", inner)
            }
            "env" -> {
                val (opts, inner) = parseWrapperOpts(
                    rest,
                    valueShort = setOf('u', 'C', 'S'),
                    valueLong = setOf("--unset", "--chdir", "--split-string"),
                    stopAtAssign = true,
                )
                val split = optValue(opts, 'S', "--split-string")
                val unset = opts.filter { it.first == "-u" || it.first == "--unset" }
                    .map { it.second }
                val label = when {
                    split != null -> "env -S"
                    unset.isNotEmpty() -> "env(-u ${unset.joinToString(",")})"
                    else -> "env"
                }
                if (split != null) Unwrapped(label, shellTokens(split), innerShell = split)
                else Unwrapped(label, inner)
            }
            "xargs" -> {
                val (_, inner) = parseWrapperOpts(
                    rest,
                    valueShort = setOf('I', 'L', 'n', 'P', 's', 'd', 'a', 'E'),
                    valueLong = setOf(
                        "--replace", "--max-lines", "--max-args", "--max-procs",
                        "--max-chars", "--delimiter", "--arg-file", "--eof",
                    ),
                )
                // xargs 无命令时默认 echo
                Unwrapped("xargs", inner.ifEmpty { listOf("echo") })
            }
            "sh", "bash", "zsh", "mksh", "ash", "dash", "ksh" -> {
                val cIdx = rest.indexOfFirst { t ->
                    t == "-c" || (t.startsWith("-") && !t.startsWith("--") &&
                        t.length > 2 && t.drop(1).all { it.isLetter() } && 'c' in t)
                }
                when {
                    cIdx >= 0 && cIdx + 1 < rest.size -> {
                        val script = rest.drop(cIdx + 1).joinToString(" ")
                        Unwrapped("$head -c", shellTokens(script), innerShell = script)
                    }
                    cIdx >= 0 -> Unwrapped("$head -c", emptyList())
                    else -> null // sh script.sh：脚本名即身份，调用方按两词记
                }
            }
            "su", "runuser" -> {
                val (opts, inner) = parseWrapperOpts(
                    rest,
                    valueShort = setOf('c', 's', 'g', 'G', 'u'),
                    valueLong = setOf(
                        "--command", "--shell", "--group", "--supp-group", "--user",
                    ),
                )
                // su root -c reboot：目标用户在 -c 之前，选项解析会先停在
                // 位置参数上，要在剩余 token 里再找 -c/--command
                val cIdx = inner.indexOfFirst { it == "-c" || it == "--command" }
                val cmd = optValue(opts, 'c', "--command")
                    ?: if (cIdx >= 0 && cIdx + 1 < inner.size) {
                        inner.drop(cIdx + 1).joinToString(" ")
                    } else {
                        null
                    }
                when {
                    cmd != null -> {
                        // 目标用户进标签：su root -c ls 与 su shell -c ls 不是同一授权（复审 P1）
                        val user = optValue(opts, 'u', "--user")
                            ?: inner.take(if (cIdx >= 0) cIdx else inner.size)
                                .firstOrNull { !it.startsWith("-") }
                        Unwrapped(
                            if (user != null) "$head($user) -c" else "$head -c",
                            shellTokens(cmd), innerShell = cmd,
                        )
                    }
                    head == "runuser" && inner.isNotEmpty() -> {
                        // runuser -u user -- cmd / runuser user cmd：跳过目标用户
                        val user = optValue(opts, 'u', "--user")
                        val body = if (user != null) inner else inner.drop(1)
                        Unwrapped(
                            if (user != null) "runuser(-u $user)" else "runuser",
                            body,
                        )
                    }
                    inner.size > 1 -> {
                        // su root reboot / su - root reboot：目标用户之后
                        // 的 token 是以该用户执行的命令（Magisk su 语义），
                        // 不能当「切用户」一词前缀放行任意内层。
                        // 内层按 shell 文本判：su root 'reboot; ls' 同罪。
                        val script = inner.drop(1).joinToString(" ")
                        Unwrapped(
                            "su(${inner[0]})", shellTokens(script), innerShell = script,
                        )
                    }
                    else -> null // su / su root：切用户本身即意图，调用方按用户记
                }
            }
            "busybox", "toybox", "toolbox", "nohup", "setsid", "time" -> {
                val inner = rest.dropWhile { it.startsWith("-") }
                Unwrapped(head, inner)
            }
            "pkexec" -> {
                val (opts, inner) = parseWrapperOpts(
                    rest,
                    valueShort = setOf('u'),
                    valueLong = setOf("--user"),
                )
                val user = optValue(opts, 'u', "--user")
                Unwrapped(if (user != null) "pkexec(-u $user)" else "pkexec", inner)
            }
            "fakeroot" -> {
                val (_, inner) = parseWrapperOpts(
                    rest,
                    valueShort = setOf('l', 's', 'i'),
                    valueLong = setOf("--lib", "--save-file", "--load-file"),
                )
                Unwrapped("fakeroot", inner)
            }
            "nsenter" -> {
                val (opts, inner) = parseWrapperOpts(
                    rest,
                    valueShort = setOf('t', 'p', 'U'),
                    valueLong = setOf("--target", "--pid", "--user", "--preserve-credentials"),
                )
                // 目标进程进标签：进 pid1 命名空间与进普通进程不是同一授权
                val target = optValue(opts, 't', "--target")
                Unwrapped(if (target != null) "nsenter(-t $target)" else "nsenter", inner)
            }
            "unshare" -> {
                val (opts, inner) = parseWrapperOpts(
                    rest,
                    valueShort = setOf('S', 'G'),
                    valueLong = setOf(
                        "--map-user", "--map-group", "--map-users", "--map-groups",
                        "--setuid", "--setgid", "--setgroups", "--mount-proc",
                        "--propagation", "--kill-child",
                    ),
                )
                // 映射 root 的形与普通 unshare 不是同一授权
                val mapRoot = rest.any {
                    it == "--map-root-user" || it.startsWith("--map-user") ||
                        it.startsWith("--setuid") ||
                        (it.startsWith("-") && !it.startsWith("--") &&
                            it.drop(1).any { ch -> ch == 'r' || ch == 'S' })
                } || opts.isNotEmpty()
                Unwrapped(if (mapRoot) "unshare(map-root)" else "unshare", inner)
            }
            "setpriv" -> {
                val (opts, inner) = parseWrapperOpts(
                    rest,
                    valueShort = emptySet(),
                    valueLong = setOf(
                        "--reuid", "--regid", "--clear-groups", "--groups",
                        "--keep-groups", "--securebits", "--bounding-set",
                        "--inh-caps", "--ambient-caps", "--no-new-privs",
                        "--selinux-label", "--apparmor-profile", "--landlock-access",
                    ),
                )
                // 目标 uid 进标签：setpriv ls 的授权不能放行 --reuid=0 ls
                val reuid = opts.firstOrNull { it.first == "--reuid" }?.second
                Unwrapped(if (reuid != null) "setpriv(--reuid=$reuid)" else "setpriv", inner)
            }
            "proot" -> {
                val (opts, inner) = parseWrapperOpts(
                    rest,
                    valueShort = setOf('r', 'b', 'q', 'w', 'm', 'k', 'v', 'i', 'S', 'R', 'B'),
                    valueLong = setOf("--rootfs", "--bind", "--qemu", "--cwd", "--kernel-release"),
                )
                // rootfs / 伪 root 进标签，换根目录重新问
                val rootfs = optValue(opts, 'r', "--rootfs")
                val label = when {
                    rootfs != null -> "proot(-r $rootfs)"
                    rest.any { it == "-0" } -> "proot(-0)"
                    else -> "proot"
                }
                Unwrapped(label, inner)
            }
            "sg" -> {
                val (opts, inner) = parseWrapperOpts(
                    rest,
                    valueShort = setOf('c'),
                    valueLong = setOf("--command"),
                )
                val cmd = optValue(opts, 'c', "--command")
                // sg <group> -c <cmd>：-c 在组名之后也要认（同 flock）
                val lateC = inner.indexOfFirst { it == "-c" || it == "--command" }
                when {
                    cmd != null -> Unwrapped("sg -c", shellTokens(cmd), innerShell = cmd)
                    lateC >= 1 && lateC + 1 < inner.size -> {
                        val script = inner.drop(lateC + 1).joinToString(" ")
                        // 组名进标签：sg root -c 与 sg users -c 不是同一授权
                        Unwrapped("sg(${inner[0]}) -c", shellTokens(script), innerShell = script)
                    }
                    inner.size > 1 -> {
                        val script = inner.drop(1).joinToString(" ")
                        Unwrapped("sg(${inner[0]})", shellTokens(script), innerShell = script)
                    }
                    else -> null
                }
            }
            "chrt" -> {
                val (_, inner) = parseWrapperOpts(
                    rest,
                    valueShort = setOf('p', 'T', 'P'),
                    valueLong = setOf("--pid", "--sched-runtime", "--sched-period", "--sched-deadline"),
                )
                // chrt [opts] <priority> <cmd…>；-p 形是改已有进程，无内层
                Unwrapped("chrt", if (inner.size > 1) inner.drop(1) else emptyList())
            }
            "taskset" -> {
                val (opts, inner) = parseWrapperOpts(
                    rest,
                    valueShort = setOf('c', 'p'),
                    valueLong = setOf("--cpu-list", "--pid"),
                )
                // taskset <mask> <cmd…> / taskset -c <list> <cmd…>；
                // -p 形是改已有进程亲和性，无内层
                val hasCpuList = opts.any { it.first == "-c" || it.first == "--cpu-list" }
                Unwrapped(
                    "taskset",
                    when {
                        opts.any { it.first == "-p" || it.first == "--pid" } -> emptyList()
                        hasCpuList -> inner
                        inner.size > 1 -> inner.drop(1)
                        else -> emptyList()
                    },
                )
            }
            "cpulimit" -> {
                val (_, inner) = parseWrapperOpts(
                    rest,
                    valueShort = setOf('l', 'p', 'e', 'P'),
                    valueLong = setOf("--limit", "--pid", "--exe", "--path"),
                )
                Unwrapped("cpulimit", inner)
            }
            "command" -> {
                // -v/-V 只在命令名之前的选项区算查询：command reboot -v
                // 执行的是 reboot，-v 是它的参数，不能标 queryOnly
                val opts = rest.takeWhile { it.startsWith("-") }
                val query = opts.any { it == "-v" || it == "-V" }
                val inner = rest.drop(opts.size)
                Unwrapped(if (query) "command -v" else "command", inner, queryOnly = query)
            }
            "exec" -> {
                val (_, inner) = parseWrapperOpts(
                    rest, valueShort = setOf('a'), valueLong = emptySet(),
                )
                Unwrapped("exec", inner)
            }
            "eval" -> {
                val script = rest.joinToString(" ")
                Unwrapped("eval", shellTokens(script), innerShell = script)
            }
            "timeout" -> {
                val (_, afterOpts) = parseWrapperOpts(
                    rest,
                    valueShort = setOf('k', 's'),
                    valueLong = setOf("--kill-after", "--signal"),
                )
                // 第一个位置参数是时长，之后才是命令
                Unwrapped("timeout", afterOpts.drop(1))
            }
            "stdbuf" -> {
                val (_, inner) = parseWrapperOpts(
                    rest, valueShort = setOf('i', 'o', 'e'), valueLong = emptySet(),
                )
                Unwrapped("stdbuf", inner)
            }
            "nice" -> {
                val (_, inner) = parseWrapperOpts(
                    rest,
                    valueShort = setOf('n'),
                    valueLong = setOf("--adjustment"),
                )
                Unwrapped("nice", inner)
            }
            "ionice" -> {
                val (_, inner) = parseWrapperOpts(
                    rest,
                    valueShort = setOf('c', 'n', 'p', 'P', 'u'),
                    valueLong = setOf("--class", "--classdata", "--pid", "--pgid", "--uid"),
                )
                Unwrapped("ionice", inner)
            }
            "watch" -> {
                val (_, inner) = parseWrapperOpts(
                    rest,
                    valueShort = setOf('n'),
                    valueLong = setOf("--interval"),
                )
                // watch 经 sh -c 执行整串：watch 'reboot; ls' 的内层
                // 是 shell 文本，不是单个命令头。
                val script = inner.joinToString(" ")
                Unwrapped("watch", inner, innerShell = script.ifBlank { null })
            }
            "flock" -> {
                val (opts, inner) = parseWrapperOpts(
                    rest,
                    valueShort = setOf('c', 'w', 'E'),
                    valueLong = setOf("--command", "--timeout", "--conflict-exit-code"),
                )
                val cmd = optValue(opts, 'c', "--command")
                // flock <file> -c <cmd>：-c 在锁文件之后也要认，
                // 否则内层变成 [-c, reboot] 段头不是破坏性动作。
                val lateC = inner.indexOfFirst { it == "-c" || it == "--command" }
                when {
                    cmd != null -> Unwrapped("flock -c", shellTokens(cmd), innerShell = cmd)
                    lateC >= 1 && lateC + 1 < inner.size -> {
                        val script = inner.drop(lateC + 1).joinToString(" ")
                        Unwrapped("flock -c", shellTokens(script), innerShell = script)
                    }
                    // flock <file|fd> <cmd…>：第一个位置参数是锁文件
                    inner.size > 1 -> Unwrapped("flock", inner.drop(1))
                    else -> Unwrapped("flock", emptyList())
                }
            }
            "chroot" -> {
                val (_, inner) = parseWrapperOpts(
                    rest,
                    valueShort = emptySet(),
                    valueLong = setOf("--userspec", "--groups"),
                )
                // chroot <dir> <cmd…>：根目录进标签，换根重新问（复审 P1）
                val dir = inner.firstOrNull() ?: return null
                Unwrapped("chroot($dir)", inner.drop(1))
            }
            else -> null
        }
    }

    /**
     * 解析包装命令的选项：返回 (选项名→值 列表, 剩余 token)。
     * 带值选项三种写法都认：`-u root` / `-uroot` / `--user=root` / `--user root`；
     * 组合短选项 `-nu root` 里 u 在末位带值、 `-nu root` 与 `-un` 区分开。
     * `--` 之后全部是内层命令；[stopAtAssign] 时环境赋值也停（env FOO=1 cmd）。
     */
    private fun parseWrapperOpts(
        rest: List<String>,
        valueShort: Set<Char>,
        valueLong: Set<String>,
        stopAtAssign: Boolean = false,
    ): Pair<List<Pair<String, String>>, List<String>> {
        val opts = ArrayList<Pair<String, String>>()
        var i = 0
        while (i < rest.size) {
            val t = rest[i]
            when {
                t == "--" -> return opts to rest.drop(i + 1)
                t == "-" -> i++ // env - / sudo - ：单横线是选项不是命令
                stopAtAssign && t.matches(Regex("""[A-Za-z_][A-Za-z0-9_]*=.*""")) ->
                    return opts to rest.drop(i)
                t.startsWith("--") -> {
                    val name = t.substringBefore('=')
                    val inline = t.substringAfter('=', "")
                    when {
                        name in valueLong && inline.isNotEmpty() -> {
                            opts += name to inline; i++
                        }
                        name in valueLong && i + 1 < rest.size -> {
                            opts += name to rest[i + 1]; i += 2
                        }
                        else -> i++
                    }
                }
                t.startsWith("-") && t.length > 1 && t[1].isLetterOrDigit() -> {
                    // 组合短选项逐字扫：带值字母若不在末位，其后整串就是值
                    var j = 1
                    var consumedNext = false
                    var stop = false
                    while (j < t.length) {
                        val ch = t[j]
                        if (ch in valueShort) {
                            val inline = t.substring(j + 1)
                            if (inline.isNotEmpty()) {
                                opts += "-$ch" to inline
                            } else if (i + 1 < rest.size) {
                                opts += "-$ch" to rest[i + 1]
                                consumedNext = true
                            }
                            stop = true
                            break
                        }
                        j++
                    }
                    i += if (consumedNext) 2 else 1
                    if (!stop && j < t.length) break
                }
                else -> return opts to rest.drop(i)
            }
        }
        return opts to emptyList()
    }

    private fun optValue(
        opts: List<Pair<String, String>>,
        short: Char,
        long: String,
    ): String? = opts.firstOrNull { it.first == "-$short" || it.first == long }?.second

    /**
     * 按 token 序列判破坏性。包装头/关键字经 [unwrapHead] 剥掉后对内层
     * 递归判定：`sudo -u root reboot`、`then reboot`、`time reboot`、
     * `setsid reboot`、`sh -lc reboot` 与裸 reboot 同罪。
     */
    private fun tokensDestructive(
        tokens: List<String>,
        checkRedirects: Boolean = true,
        cwd: String? = null,
    ): Boolean {
        var i = 0
        // 环境赋值不改变命令本身的破坏性，跳过看命令头
        while (i < tokens.size && tokens[i].matches(Regex("""[A-Za-z_][A-Za-z0-9_]*=.*"""))) i++
        if (i >= tokens.size) return false
        // 重定向写关键路径无论段头在哪都算（ls > /system/x、>"/system/x" reboot）；
        // 段级入口已按 quotedStart 判过（checkRedirects=false），这里只兜
        // 包装头内层 token 里夹带的真重定向。
        if (checkRedirects && tokens.any { isCriticalRedirect(it) }) return true
        val body = stripLeadingRedirects(tokens.drop(i))
        if (body.isEmpty()) return false
        unwrapHead(body)?.let { u ->
            if (u.queryOnly) return false
            // xargs 的参数由 stdin 补，内层是破坏性动作时目标看不见（复审 P0-3）
            if (u.label == "xargs") {
                val ih = u.inner.firstOrNull { !it.startsWith("-") }
                    ?.substringAfterLast('/')?.lowercase().orEmpty()
                if (ih in XARGS_DANGEROUS_HEADS) return true
            }
            return if (u.innerShell != null) {
                // 内层是整段 shell 文本，按段头判：mkfs/fastboot/
                // locksettings/dd/mount 的段头对应物已补齐，
                // sh -c 'mkfs /dev/block/x' 不再漏。不走 ANYWHERE
                // 全文模式，否则 sh -c 'grep mkfs x' 这类参数位置
                // 出现危险词的常规命令会被误判 HIGH。
                shellSegments(u.innerShell).any { segmentDestructive(it, cwd) } ||
                    substitutions(u.innerShell).any { sub ->
                        shellSegments(sub, alreadyStripped = true)
                            .any { segmentDestructive(it, cwd) }
                    }
            } else {
                u.inner.isNotEmpty() && tokensDestructive(u.inner, checkRedirects, cwd)
            }
        }
        val headToken = body[0]
        // 命令头是未展开的变量/命令替换/glob/花括号：执行什么看不见 → 按真破坏性（复审 P0-2/P0-5）
        if (headToken.any { it == '$' || it == '`' || it == '*' || it == '?' || it == '[' || it == '{' }) {
            return true
        }
        val head = headToken.substringAfterLast('/').lowercase()
        val rest = body.drop(1)
        val restLower = rest.map { it.lowercase() }
        if (head == "find") {
            // find /system -delete、find . -exec rm -rf / {} ;
            if ((restLower.contains("-delete") ||
                    restLower.any { it == "-exec" || it == "-execdir" }) &&
                restLower.any { isCriticalPath(it) || isRmCriticalTarget(it) }
            ) return true
            val eIdx = restLower.indexOfFirst { it == "-exec" || it == "-execdir" }
            if (eIdx >= 0 && eIdx + 1 < rest.size) {
                return tokensDestructive(
                    rest.drop(eIdx + 1).takeWhile { it != ";" && it != "+" },
                    checkRedirects,
                    cwd,
                )
            }
            return false
        }
        // ANYWHERE 模式的段头对应物：命令替换/进程替换内层只走段头判定，
        // echo $(mkfs /dev/block/x) 不能因为引号掩码+段头缺失判 MEDIUM。
        if (head.startsWith("mkfs") || head in setOf(
                "mke2fs", "mkswap", "wipefs", "blkdiscard", "make_ext4fs", "make_f2fs",
            )
        ) return true
        return when (head) {
            "reboot", "shutdown", "poweroff", "halt", "wipe", "passwd",
            "setenforce", "insmod", "bootctl" -> true
            // 复审 P0-7 补齐的 Android 命令面
            "magisk" -> restLower.any { it == "--install-module" || it.startsWith("--install-module=") }
            "dpm" -> restLower.any { it.contains("set-device-owner") }
            "sm" -> restLower.firstOrNull() == "format"
            "killall", "pkill" -> restLower.any { it in KILL_CRITICAL_PROCS }
            "fastboot" -> restLower.firstOrNull { !it.startsWith("-") } in
                setOf("flash", "erase", "format")
            "locksettings" -> restLower.any {
                it.startsWith("set-pin") || it.startsWith("set-password") ||
                    it.startsWith("set-pattern") || it == "clear" || it == "set-disabled"
            }
            "mount" -> {
                val joined = restLower.joinToString(",")
                (joined.contains("remount") && joined.contains("rw")) ||
                    // bind 挂载盖住系统分区 / 挂到关键路径同样改系统面
                    rest.any { isCriticalPath(it) }
            }
            "umount" -> rest.any { isCriticalPath(it) || canonicalPath(it) in UMOUNT_TOP }
            "rm" -> {
                // 目标（剥引号后）落在根/家目录/存储顶层/系统路径内即真破坏性，
                // 含单件删除（rm /system/bin/sh）与 --recursive --force / -- 分隔写法；
                // 相对目标按 cd 去向解析（cd /sdcard && rm -rf *，复审 P0-4）
                val targets = rest.filter { !it.startsWith("-") }
                targets.any { isRmCriticalTarget(resolveRel(it, cwd)) }
            }
            "setprop", "resetprop" -> {
                val key = restLower.firstOrNull().orEmpty()
                val value = restLower.getOrNull(1).orEmpty()
                key.startsWith("persist.") || key == "sys.powerctl" || key.startsWith("ctl.") ||
                    value in setOf("reboot", "shutdown", "poweroff")
            }
            "pm" -> {
                // 卸载/禁用/清数据系统应用（含 OEM）才最高危；普通应用是 MEDIUM。
                // 全局参数（--user 0）跳过后取子命令。
                val sub = restLower.firstOrNull { !it.startsWith("-") && it.toIntOrNull() == null }
                sub in setOf("uninstall", "disable", "disable-user", "clear", "hide", "suspend") &&
                    restLower.any { t ->
                        t == "android" || SYSTEM_PKG_PREFIXES.any { t.startsWith(it) }
                    }
            }
            "cmd", "svc" -> {
                // cmd power reboot / svc power reboot / cmd lock_settings set-pin
                // 复审 P0-7 补齐：cmd package uninstall 系统应用、cmd settings put、
                // cmd user remove 等服务面（原来只认 power/lock_settings）
                restLower.zipWithNext().any { (a, b) ->
                    a == "power" && b in setOf("reboot", "shutdown", "poweroff")
                } || (restLower.firstOrNull() == "lock_settings" &&
                    restLower.any { it.startsWith("set-") }) ||
                    (restLower.firstOrNull() == "package" &&
                        restLower.any {
                            it in setOf("uninstall", "clear", "disable", "disable-user", "hide", "suspend")
                        } &&
                        restLower.any { t ->
                            t == "android" || SYSTEM_PKG_PREFIXES.any { t.startsWith(it) }
                        }) ||
                    (restLower.firstOrNull() == "settings" &&
                        restLower.any { it == "put" || it == "delete" } &&
                        restLower.any { t -> SENSITIVE_SETTING_KEYS.any { t.contains(it) } }) ||
                    (restLower.firstOrNull() == "user" && restLower.any { it == "remove" })
            }
            "settings" -> {
                restLower.firstOrNull() in setOf("put", "delete") &&
                    restLower.any { t -> SENSITIVE_SETTING_KEYS.any { t.contains(it) } }
            }
            "chmod", "chown" -> {
                // 递归改权限只有落在系统分区/根/家目录/整存储顶层才真破坏性；
                // 不能借 rm 的顶层集（/data/app 在 rm 是卸光应用，chmod -R 它
                // 只是普通高危 MEDIUM，文件头口径已钉死）。
                // 单件 chmod 000 /system/bin/sh 同样真破坏性（复审 P0-6）。
                rest.any { isCriticalPath(resolveRel(it, cwd)) } ||
                    (restLower.any {
                        it == "--recursive" ||
                            (it.startsWith("-") && !it.startsWith("--") &&
                                it.drop(1).any { ch -> ch == 'r' || ch == 'R' })
                    } &&
                        rest.any {
                            canonicalPath(it.removeSuffix("/*").ifEmpty { "/" }) in CHMOD_TOP_TARGETS
                        })
            }
            "dd" -> {
                // of=/dev/… 写块设备（与 ANYWHERE 口径一致）；of=关键路径同罪
                restLower.any {
                    it.startsWith("of=/dev/") ||
                        isCriticalPath(it.removePrefix("of="))
                }
            }
            // shell 的 monkey/am start 判高；input 回 MEDIUM（操作者口径：更省弹窗，
            // 代价是与 ui_action 的 click/input 不同判，已知并接受）
            "monkey" -> true
            "am" -> restLower.firstOrNull() in setOf("start", "start-activity", "broadcast", "instrument")
            "cp", "mv", "tee", "install", "ln", "touch", "mkdir", "rmdir",
            "truncate", "rsync", "tar", "unzip" -> {
                // 写进系统分区/关键目录（含 ln -sf/touch/mkdir 单件）；
                // 复审 P0-6 补齐 truncate/rsync/tar -C/unzip -d 与
                // --target-directory= 这类带等号写法
                rest.any {
                    isCriticalPath(it.removePrefix("of=")) ||
                        (it.contains('=') && isCriticalPath(it.substringAfter('=')))
                }
            }
            "sed" -> restLower.any { it == "-i" || it.startsWith("-i") || it.startsWith("--in-place") } &&
                rest.any { isCriticalPath(it) }
            else -> false
        }
    }

    /** token 是否为写关键路径的重定向（>/system/x、2>>/vendor/x 形）。 */
    private fun isCriticalRedirect(token: String): Boolean {
        // 含 >| 覆盖重定向（复审 P0-5：cat x >| /system/etc/hosts）
        val m = Regex("""^(?:\d*>>?\|?|&>>?)(.+)$""").find(token) ?: return false
        return isCriticalPath(m.groupValues[1])
    }

    /**
     * 剥掉段头重定向：`>/tmp/x reboot`、`2>/dev/null reboot` 的命令头
     * 是 reboot 不是重定向。分离形（`> /tmp/x reboot`）连目标一起剥。
     */
    fun stripLeadingRedirects(tokens: List<String>): List<String> {
        var i = 0
        while (i < tokens.size) {
            val t = tokens[i]
            when {
                t.matches(Regex("""^(?:\d*>>?\|?|&>>?|\d*<)$""")) -> i += 2
                t.matches(Regex("""^(?:\d*>>?\|?|&>>?|\d*<).+""")) -> i++
                else -> return tokens.drop(i)
            }
        }
        return emptyList()
    }

    /** 系统分区/关键目录根：写进去或递归删都算真破坏性。 */
    private val CRITICAL_ROOTS = listOf(
        "/system", "/system_ext", "/vendor", "/product", "/odm", "/oem",
        "/apex", "/boot", "/persist", "/metadata", "/etc", "/dev/block",
        "/data/system", "/data/misc",
        // 复审 P0-6 补齐
        "/data/adb", "/system_root", "/proc/sysrq-trigger",
    )

    /** rm 顶层目标：删掉等于删根/家目录/整存储/整数据区。 */
    private val RM_TOP_TARGETS = setOf(
        "", "/", "/*", "~", "~/*", "$" + "HOME", "$" + "{HOME}",
        "$" + "HOME/*", "$" + "{HOME}/*",
        "/sdcard", "/storage/emulated", "/storage/emulated/0",
        "/mnt/sdcard", "/data", "/data/media", "/data/media/0",
        "/data/user", "/data/user/0", "/data/user_de", "/data/user_de/0",
        "/data/app", "/data/data", "/proc", "/sys", "/dev",
        "/storage/self", "/storage/self/primary",
    )

    /** chmod/chown 递归的顶层目标：根/家目录/整存储/整数据区（不含 /data/app 等普通目录）。 */
    private val CHMOD_TOP_TARGETS = setOf(
        "/", "~", "/sdcard", "/storage/emulated", "/storage/emulated/0",
        "/mnt/sdcard", "/data", "/data/media", "/data/media/0",
        "/data/user", "/data/user/0", "/data/user_de", "/data/user_de/0",
        "/data/data", "/proc", "/sys", "/dev",
    )

    /**
     * 路径词法规范化：去引号、合并重复斜杠、解 `.`/`..` 段、去尾斜杠。
     * `/system/../system/bin`、`//system`、`/data/./system` 不能靠写法躲判定。
     * 相对路径不解（工作目录未知），只处理绝对路径与 ~/ $HOME 前缀。
     */
    fun canonicalPath(token: String): String {
        var t = token.trim().trim('"', '\'')
        if (t.startsWith("$" + "{HOME}")) t = "~" + t.removePrefix("$" + "{HOME}")
        if (t.startsWith("$" + "HOME")) t = "~" + t.removePrefix("$" + "HOME")
        val absolute = t.startsWith("/")
        val home = t == "~" || t.startsWith("~/")
        if (!absolute && !home) return t.trimEnd('/').ifEmpty { t }
        val parts = ArrayList<String>()
        for (seg in t.split('/')) {
            when (seg) {
                "", "." -> Unit
                ".." -> if (parts.isNotEmpty() && parts.last() != "~") {
                    parts.removeAt(parts.lastIndex)
                }
                else -> parts += seg
            }
        }
        val joined = parts.joinToString("/")
        return when {
            home -> if (joined == "~") "~" else joined
            joined.isEmpty() -> "/"
            else -> "/$joined"
        }
    }

    /** rm 目标是否落在真破坏性范围（顶层/家目录/系统路径）。 */
    private fun isRmCriticalTarget(token: String): Boolean {
        val raw = token.trim('"', '\'')
        // glob/花括号目标可能命中关键路径：rm -rf /syste?、rm -rf {/system,/vendor}（复审 P0-5）
        if (hasGlobChars(raw) && globCouldHitCritical(raw)) return true
        // 通配顶层：/system/*、~/*、/data/* 删的是整个目录内容
        val t = canonicalPath(raw.removeSuffix("/*").ifEmpty { "/" })
        if (t in RM_TOP_TARGETS) return true
        if (raw.trimEnd('/') in RM_TOP_TARGETS) return true
        // 系统面/特殊路径（*_dlkm、/dev 块设备等）与 isCriticalPath 同一口径
        return isCriticalPath(raw)
    }

    private fun isCriticalPath(token: String): Boolean {
        if (hasGlobChars(token) && globCouldHitCritical(token)) return true
        val t = canonicalPath(token.removeSuffix("/*"))
        if (t == "/" || CRITICAL_ROOTS.any { t == it || t.startsWith("$it/") }) return true
        // *_dlkm 分区（/vendor_dlkm 等）与 /dev 块设备（复审 P0-6）
        if (t.endsWith("_dlkm") || t.contains("_dlkm/")) return true
        return Regex("""^/dev/(?:block/|mmcblk|sd[a-z]\d?|nvme|loop\d|dm-\d)""").containsMatchIn(t)
    }

    /** 花括号展开 {a,b} → 多个候选（不处理嵌套） */
    private fun braceExpand(token: String): List<String> {
        val l = token.indexOf('{')
        val r = if (l >= 0) token.indexOf('}', l + 1) else -1
        if (l < 0 || r < 0) return listOf(token)
        val parts = token.substring(l + 1, r).split(',')
        if (parts.size <= 1) return listOf(token)
        return parts.map { token.substring(0, l) + it.trim() + token.substring(r + 1) }
    }

    private fun hasGlobChars(t: String) = t.any { it == '*' || it == '?' || it == '[' || it == '{' }

    /** glob/花括号目标是否可能命中关键路径（/syste? → /system、/data/…/0 → /data/user/0） */
    private fun globCouldHitCritical(token: String): Boolean {
        for (alt in braceExpand(token)) {
            if (!hasGlobChars(alt)) {
                val t = canonicalPath(alt.removeSuffix("/*").ifEmpty { "/" })
                if (t in RM_TOP_TARGETS) return true
                if (CRITICAL_ROOTS.any { t == it || t.startsWith("$it/") }) return true
                continue
            }
            val re = globRegex(alt)
            for (c in CRITICAL_ROOTS + RM_TOP_TARGETS) {
                if (re.matches(c) || re.matches("$c/x")) return true
            }
        }
        return false
    }

    private fun globRegex(pat: String): Regex {
        val sb = StringBuilder("^")
        var i = 0
        while (i < pat.length) {
            val c = pat[i]
            when (c) {
                '*' -> sb.append("[^/]*")
                '?' -> sb.append("[^/]")
                '[' -> {
                    val end = pat.indexOf(']', i + 1)
                    if (end < 0) {
                        sb.append("\\[")
                    } else {
                        sb.append(pat.substring(i, end + 1)); i = end
                    }
                }
                else -> sb.append(Regex.escape(c.toString()))
            }
            i++
        }
        sb.append("$")
        return runCatching { Regex(sb.toString()) }.getOrElse { Regex("^\\Q$pat\\E$") }
    }

    /**
     * 剥掉不执行的部分：注释与 heredoc 正文。
     *
     * 注释：引号外、词首位置的 `#` 到行尾（`echo a#b` 不是注释）。
     * heredoc：`<<EOF`/`<<-EOF`/`<<'EOF'` 之后到定界行之间的正文是数据
     * 不是命令——正文里的 `rm -rf /` 不该触发破坏性判定，正文里的分号/
     * 换行也不该切段。定界行本身一并剥掉，保留换行作分隔。
     * 引号状态机：单引号内无转义；双引号内反斜杠只转义 $ ` " \ 换行；
     * 引号外反斜杠转义下一字符（`\#` 不是注释、`\"` 不开引号）。
     */
    fun stripNonExecutable(
        command: String,
        heredocBodies: MutableList<String>? = null,
    ): String {
        val out = StringBuilder()
        var i = 0
        var quote: Char? = null
        // 待消费的 heredoc 定界符队列（一条命令可带多个）
        val heredocs = ArrayDeque<Pair<String, Boolean>>()
        var arithDepth = 0
        while (i < command.length) {
            val c = command[i]
            if (c == '\u0000') {
                // 字段硬边界（sys_ctl cmd 与 verify_cmd 的分隔符）：
                // 前一字段的注释/未闭合引号/heredoc 绝不能吞掉后一字段，
                // 否则批过的单条键能借注释把 verify 换成 rm -rf /。
                // 状态全重置，边界原样输出：换行会与用户真换行/分号
                // 规范化成同一单条键，\u0000 保留才与伪造形可区分
                // （输入侧的 \u0000 已在授权键入口剥掉）。
                quote = null
                heredocs.clear()
                arithDepth = 0
                out.append('\u0000')
                i++
                continue
            }
            when {
                quote == '\'' -> {
                    out.append(c)
                    if (c == '\'') quote = null
                    i++
                }
                quote == '"' -> {
                    out.append(c)
                    if (c == '\\' && i + 1 < command.length &&
                        command[i + 1] in "$`\"\\\n"
                    ) {
                        out.append(command[i + 1]); i += 2
                    } else {
                        if (c == '"') quote = null
                        i++
                    }
                }
                c == '\\' && i + 1 < command.length -> {
                    out.append(c).append(command[i + 1]); i += 2
                }
                c == '\'' || c == '"' -> {
                    quote = c; out.append(c); i++
                }
                c == '#' && (i == 0 || command[i - 1] in " \t\n;|&()<>") -> {
                    // 注释到行尾（或字段边界），换行保留（仍是命令分隔）
                    while (i < command.length && command[i] != '\n' &&
                        command[i] != '\u0000'
                    ) i++
                }
                c == '$' && command.getOrNull(i + 1) == '(' &&
                    command.getOrNull(i + 2) == '(' -> {
                    // 算术展开 $((1<<EOF)) 里的 << 是移位不是 heredoc
                    arithDepth++
                    out.append("$ (("); i += 3
                }
                arithDepth > 0 && (c == '(' || c == ')') -> {
                    if (c == '(') arithDepth++ else arithDepth--
                    out.append(c); i++
                }
                c == '<' && arithDepth == 0 && command.getOrNull(i + 1) == '<' &&
                    command.getOrNull(i + 2) != '<' &&
                    command.getOrNull(i + 2) != '(' -> {
                    // heredoc 起始：<<[-] [空格] ['"]DELIM['"]
                    var j = i + 2
                    var stripTabs = false
                    if (command.getOrNull(j) == '-') { stripTabs = true; j++ }
                    while (command.getOrNull(j) == ' ' || command.getOrNull(j) == '\t') j++
                    val q = command.getOrNull(j)
                    if (q == '\'' || q == '"') j++
                    val start = j
                    while (j < command.length &&
                        (command[j].isLetterOrDigit() || command[j] in "_-")
                    ) j++
                    val delim = command.substring(start, j)
                    if (delim.isNotEmpty() &&
                        (delim[0].isLetter() || delim[0] == '_')
                    ) {
                        // 闭合引号一并消费：<<'EOF' 的尾引号不能当新开引号，
                        // 否则正文与后续真命令全被吞进引号状态
                        if ((q == '\'' || q == '"') && command.getOrNull(j) == q) j++
                        heredocs.addLast(delim to stripTabs)
                        out.append(command, i, j)
                        i = j
                    } else {
                        out.append(c); i++
                    }
                }
                c == '\n' -> {
                    out.append(c); i++
                    // 换行后逐个消费 heredoc 正文（每份到自己的定界行）
                    while (heredocs.isNotEmpty() && i < command.length) {
                        val (delim, stripTabs) = heredocs.first()
                        // 字段边界截断正文消费：边界后的 verify 是独立
                        // 执行字段，不能当 heredoc 正文吞掉。
                        val nul = command.indexOf('\u0000', i)
                        val lineEnd = command.indexOf('\n', i)
                            .let { if (it < 0) command.length else it }
                        if (nul >= 0 && nul < lineEnd) {
                            heredocBodies?.add(command.substring(i, nul))
                            heredocs.clear()
                            i = nul
                            break
                        }
                        val line = command.substring(i, lineEnd)
                        val cmp = if (stripTabs) line.trimStart('\t') else line
                        i = if (lineEnd < command.length) lineEnd + 1 else lineEnd
                        if (cmp.trimEnd('\r') != delim) heredocBodies?.add(line)
                        if (cmp.trimEnd('\r') == delim) {
                            heredocs.removeFirst()
                            out.append('\n')
                        }
                        // 正文行直接丢弃（不进 out）
                    }
                }
                else -> {
                    out.append(c); i++
                }
            }
        }
        return out.toString()
    }

    /**
     * 把复合命令按顶层分隔符（&& || ; | & 换行）切段。
     * 引号内、命令/进程替换内、反引号内的分隔符不切（内层由
     * [substitutions] 单独提取）；注释与 heredoc 正文先剥。
     * 子 shell 括号作段界：`(ls; reboot)` 两段都看得见段头。
     */
    fun shellSegments(command: String, alreadyStripped: Boolean = false): List<String> =
        segmentsWithSep(command, alreadyStripped).map { it.second }

    /**
     * 同 [shellSegments]，另带每段前的分隔符（首段 '\u0000'；'|' = 被管道喂给下一段）。
     * 「管道喂解释器」（echo reboot | sh）就靠这个 '|' 判出来（复审 P0-1）。
     */
    fun segmentsWithSep(
        command: String,
        alreadyStripped: Boolean = false,
    ): List<Pair<Char, String>> {
        val cmd = if (alreadyStripped) command else stripNonExecutable(command)
        val out = ArrayList<Pair<Char, String>>()
        val sb = StringBuilder()
        var quote: Char? = null
        var substDepth = 0
        var backtick = false
        var i = 0
        var nextSep = '\u0000'
        fun flush(sepAfter: Char = nextSep) {
            val seg = sb.toString().trim()
            if (seg.isNotEmpty()) out += nextSep to seg
            sb.setLength(0)
            nextSep = sepAfter
        }
        while (i < cmd.length) {
            val c = cmd[i]
            if (c == '\u0000') {
                // 字段硬边界：切段且状态全重置（同 stripNonExecutable）
                quote = null
                substDepth = 0
                backtick = false
                flush('\u0000'); i++
                continue
            }
            when {
                quote == '\'' -> {
                    sb.append(c)
                    if (c == '\'') quote = null
                    i++
                }
                quote == '"' -> {
                    if (c == '\\' && i + 1 < cmd.length && cmd[i + 1] in "$`\"\\\n") {
                        sb.append(c).append(cmd[i + 1]); i += 2
                    } else {
                        sb.append(c)
                        if (c == '"') quote = null
                        if (c == '$' && cmd.getOrNull(i + 1) == '(') substDepth++
                        if (c == ')' && substDepth > 0) substDepth--
                        i++
                    }
                }
                backtick -> {
                    sb.append(c)
                    if (c == '\\' && i + 1 < cmd.length) {
                        sb.append(cmd[i + 1]); i += 2
                    } else {
                        if (c == '`') backtick = false
                        i++
                    }
                }
                c == '\\' && i + 1 < cmd.length -> {
                    sb.append(c).append(cmd[i + 1]); i += 2
                }
                c == '\'' || c == '"' -> {
                    quote = c; sb.append(c); i++
                }
                c == '`' -> {
                    backtick = true; sb.append(c); i++
                }
                (c == '$' || c == '<' || c == '>') && cmd.getOrNull(i + 1) == '(' -> {
                    // 命令替换/进程替换：内部不切段，内层单独提取
                    substDepth++
                    sb.append(c).append('('); i += 2
                }
                c == '(' && substDepth == 0 -> {
                    flush(';'); i++
                }
                c == ')' -> {
                    if (substDepth > 0) {
                        substDepth--; sb.append(c)
                    } else {
                        flush(';')
                    }
                    i++
                }
                substDepth > 0 -> {
                    sb.append(c); i++
                }
                c == '&' && cmd.getOrNull(i + 1) == '&' -> {
                    flush(';'); i += 2
                }
                c == '|' && cmd.getOrNull(i + 1) == '|' -> {
                    flush(';'); i += 2
                }
                c == '&' && sb.toString().trimEnd().endsWith(">") -> {
                    // 2>&1 这类重定向合并不是后台分隔
                    sb.append(c); i++
                }
                c == '|' && sb.toString().trimEnd().endsWith(">") -> {
                    // >| 覆写重定向不是管道分隔
                    sb.append(c); i++
                }
                c == ';' || c == '|' || c == '\n' || c == '&' -> {
                    // 单 & 是后台分隔：`ls & rm -rf /` 后半段同样要逐段看
                    flush(if (c == '|') '|' else ';'); i++
                }
                else -> {
                    sb.append(c); i++
                }
            }
        }
        flush('\u0000')
        return out
    }

    /**
     * 提取替换内层命令文本：$(...)、反引号、进程替换 <(...) / >(...)。
     * 前缀授权与破坏性判定都要看内层，否则 `echo $(rm -rf /)`、
     * `diff <(reboot) x` 能夹带。单引号内的不提取；双引号内的 $()/
     * 反引号提取、进程替换在双引号内不是替换不提取。
     * 算术展开 $((...)) 不是命令，不提取（内部嵌套的 $() 仍会扫到）。
     */
    fun substitutions(command: String, alreadyStripped: Boolean = false): List<String> {
        val cmd = if (alreadyStripped) command else stripNonExecutable(command)
        val out = ArrayList<String>()
        var i = 0
        var quote: Char? = null
        while (i < cmd.length) {
            val c = cmd[i]
            when {
                c == '\u0000' -> {
                    // 字段硬边界：引号状态重置，后一字段独立扫
                    quote = null
                    i++
                }
                quote == '\'' -> {
                    if (c == '\'') quote = null
                    i++
                }
                quote == '"' && c == '\\' && i + 1 < cmd.length &&
                    cmd[i + 1] in "$`\"\\\n" -> i += 2
                c == '\\' && quote == null && i + 1 < cmd.length -> i += 2
                c == '\'' && quote == null -> {
                    quote = '\''; i++
                }
                c == '"' -> {
                    quote = if (quote == '"') null else '"'
                    i++
                }
                c == '$' && cmd.getOrNull(i + 1) == '(' &&
                    cmd.getOrNull(i + 2) == '(' -> {
                    // 算术展开：跳过外层一括号，内部继续扫嵌套替换
                    i += 3
                }
                (c == '$' || (quote == null && (c == '<' || c == '>'))) &&
                    cmd.getOrNull(i + 1) == '(' -> {
                    var depth = 1
                    var j = i + 2
                    var innerQuote: Char? = null
                    val sb = StringBuilder()
                    while (j < cmd.length && depth > 0) {
                        val ch = cmd[j]
                        // 字段边界截断未闭合替换：后一字段不能被吞进内层
                        if (ch == '\u0000') break
                        when {
                            innerQuote == '\'' -> {
                                sb.append(ch)
                                if (ch == '\'') innerQuote = null
                                j++
                            }
                            innerQuote == '"' -> {
                                sb.append(ch)
                                if (ch == '\\' && j + 1 < cmd.length &&
                                    cmd[j + 1] in "$`\"\\\n"
                                ) {
                                    sb.append(cmd[j + 1]); j += 2
                                } else {
                                    if (ch == '"') innerQuote = null
                                    j++
                                }
                            }
                            ch == '\\' && j + 1 < cmd.length -> {
                                sb.append(ch).append(cmd[j + 1]); j += 2
                            }
                            ch == '\'' || ch == '"' -> {
                                innerQuote = ch; sb.append(ch); j++
                            }
                            ch == '(' -> {
                                depth++; sb.append(ch); j++
                            }
                            ch == ')' -> {
                                depth--
                                if (depth > 0) sb.append(ch)
                                j++
                            }
                            else -> {
                                sb.append(ch); j++
                            }
                        }
                    }
                    if (sb.isNotBlank()) out += sb.toString()
                    // 内层可能再嵌替换，递归提取
                    out += substitutions(sb.toString(), alreadyStripped = true)
                    i = j
                }
                c == '`' -> {
                    var j = i + 1
                    val sb = StringBuilder()
                    while (j < cmd.length && cmd[j] != '`' && cmd[j] != '\u0000') {
                        if (cmd[j] == '\\' && j + 1 < cmd.length) {
                            sb.append(cmd[j + 1]); j += 2
                        } else {
                            sb.append(cmd[j]); j++
                        }
                    }
                    if (sb.isNotBlank()) {
                        out += sb.toString()
                        out += substitutions(sb.toString(), alreadyStripped = true)
                    }
                    i = j + 1
                }
                else -> i++
            }
        }
        return out
    }

    /**
     * 按空白切 token（引号内空白不切），剥引号并解转义：
     * `r\m` 的命令头就是 rm、`"reboot"` 与 reboot 同头、
     * 单引号内反斜杠是字面量、双引号内只解 $ ` " \ 转义。
     */
    fun shellTokens(segment: String): List<String> =
        shellTokensQuoted(segment).map { it.first }

    /** 同 [shellTokens]，另标每个 token 是否以引号开头（参数 vs 算子之分）。 */
    fun shellTokensQuoted(segment: String): List<Pair<String, Boolean>> {
        val out = ArrayList<Pair<String, Boolean>>()
        val sb = StringBuilder()
        var quote: Char? = null
        var hasContent = false
        var quotedStart = false
        var quoteCandidate = false
        fun flush() {
            if (hasContent) out += sb.toString() to quotedStart
            sb.setLength(0)
            hasContent = false
            quotedStart = false
            quoteCandidate = false
        }
        var i = 0
        while (i < segment.length) {
            val c = segment[i]
            when {
                quote == '\'' -> {
                    if (c == '\'') quote = null else {
                        if (quoteCandidate && sb.isEmpty()) quotedStart = true
                        sb.append(c)
                    }
                    i++
                }
                quote == '"' -> {
                    if (c == '\\' && i + 1 < segment.length &&
                        segment[i + 1] in "$`\"\\\n"
                    ) {
                        if (segment[i + 1] != '\n') {
                            if (quoteCandidate && sb.isEmpty()) quotedStart = true
                            sb.append(segment[i + 1])
                        }
                        i += 2
                    } else {
                        if (c == '"') quote = null else {
                            if (quoteCandidate && sb.isEmpty()) quotedStart = true
                            sb.append(c)
                        }
                        i++
                    }
                }
                c == '\\' && i + 1 < segment.length -> {
                    // 引号外转义：下一字符字面量（空格/引号/# 都算内容）
                    if (segment[i + 1] != '\n') {
                        sb.append(segment[i + 1]); hasContent = true
                    }
                    i += 2
                }
                c == '$' && i + 1 < segment.length && segment[i + 1] == '\'' -> {
                    // $'...' 是 ANSI-C 引号：先解转义再算内容
                    // （$'re\x62oot' 展开后就是 reboot，不能原样留着）
                    var j = i + 2
                    while (j < segment.length) {
                        val ch = segment[j]
                        if (ch == '\\' && j + 1 < segment.length) {
                            when (val e = segment[j + 1]) {
                                'x' -> {
                                    val hex = segment.substring(j + 2)
                                        .takeWhile { it.isDigit() || it.lowercaseChar() in 'a'..'f' }
                                        .take(2)
                                    if (hex.isNotEmpty()) {
                                        hex.toIntOrNull(16)?.let { sb.append(it.toChar()) }
                                        j += 2 + hex.length
                                    } else {
                                        sb.append('x'); j += 2
                                    }
                                }
                                'n' -> { sb.append('\n'); j += 2 }
                                't' -> { sb.append('\t'); j += 2 }
                                'r' -> { sb.append('\r'); j += 2 }
                                else -> { sb.append(e); j += 2 }
                            }
                        } else if (ch == '\'') {
                            j++; break
                        } else {
                            sb.append(ch); j++
                        }
                    }
                    hasContent = true
                    i = j
                }
                c == '$' && i + 1 < segment.length && segment[i + 1] == '"' -> {
                    // $"reboot" 与 "reboot" 同内容
                    i++
                }
                c == '\'' || c == '"' -> {
                    // 空引号（''>/system）不算引号开头：引号里真有内容才标
                    if (!hasContent) quoteCandidate = true
                    quote = c; hasContent = true; i++
                }
                c.isWhitespace() -> {
                    flush(); i++
                }
                else -> {
                    sb.append(c); hasContent = true; i++
                }
            }
        }
        flush()
        return out
    }
}
