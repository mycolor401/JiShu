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
        // 无论出现在哪一段都算的模式
        if (ANYWHERE_DESTRUCTIVE.any { it.containsMatchIn(cmd) }) return true
        // 按段看命令头：段首词是破坏性动作才算，参数里出现同名词不算。
        // 命令替换 $()/反引号里的内层命令同样逐段看，夹带躲不过去。
        val segments = shellSegments(cmd) +
            substitutions(cmd).flatMap { shellSegments(it) }
        return segments.any { segmentDestructive(it) }
    }

    private val ANYWHERE_DESTRUCTIVE = listOf(
        // rm 递归/强制删根、家目录、存储顶层、系统分区顶层（目标后跟空白/结尾/分隔符/通配）
        Regex(
            """\brm\s+(?:--?[a-zA-Z-]+\s+)*["']?(?:/\*?|~/?\*?|\$\{?HOME\}?/?\*?|""" +
                """/(?:system|vendor|boot|dev|proc|sys|persist|sdcard|storage/emulated/0)/?\*?|""" +
                """/data/(?:system|user|misc|app)/?\*?|/data/?\*?)["']?(\s|$|[;&|])""",
            RegexOption.IGNORE_CASE,
        ),
        // 重定向写进系统分区/关键目录（cat x > /system/... 与 cp 同罪）
        Regex(
            """>>?\s*["']?/(?:system|vendor|boot|persist|dev/block|data/system|data/misc)/""",
            RegexOption.IGNORE_CASE,
        ),
        Regex("""\bmkfs(\.[a-z0-9]+)?\b""", RegexOption.IGNORE_CASE),
        Regex("""\bdd\b[^;&|]*\bof=/dev/""", RegexOption.IGNORE_CASE),
        Regex(""">\s*/dev/block/""", RegexOption.IGNORE_CASE),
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

    /** 改这些 settings 键等于改锁屏/安全策略，按真破坏性算。 */
    private val SENSITIVE_SETTING_KEYS = listOf(
        "lockscreen", "lock_pattern", "lock_password", "password", "pin",
    )

    private fun segmentDestructive(segment: String): Boolean {
        val tokens = shellTokens(segment)
        if (tokens.isEmpty()) return false
        return tokensDestructive(tokens)
    }

    /**
     * 按 token 序列判破坏性。包装头（sudo/su -c/busybox/env/nohup/timeout…）
     * 剥掉后对内层命令递归判定：`su -c reboot`、`busybox reboot` 与裸 reboot 同罪。
     */
    private fun tokensDestructive(tokens: List<String>): Boolean {
        var i = 0
        // 环境赋值不改变命令本身的破坏性，跳过看命令头
        while (i < tokens.size && tokens[i].matches(Regex("""[A-Za-z_][A-Za-z0-9_]*=.*"""))) i++
        if (i >= tokens.size) return false
        val headToken = tokens[i]
        val head = headToken.substringAfterLast('/').lowercase()
        val rest = tokens.drop(i + 1)
        val restLower = rest.map { it.lowercase() }
        // 包装头：找到内层命令起点递归
        when (head) {
            "sudo", "busybox", "nohup", "env", "command", "exec" -> {
                val inner = rest.dropWhile { it.startsWith("-") || it.contains('=') }
                return inner.isNotEmpty() && tokensDestructive(inner)
            }
            "su" -> {
                // su -c <cmd...> / su root -c <cmd>：-c 之后是内层命令
                val cIdx = restLower.indexOf("-c")
                if (cIdx >= 0 && cIdx + 1 < rest.size) {
                    return tokensDestructive(shellTokens(rest.drop(cIdx + 1).joinToString(" ")))
                }
                return false
            }
            "timeout", "stdbuf", "nice", "ionice" -> {
                // timeout 5 reboot / nice -n 10 reboot：跳过参数找内层命令头
                val inner = rest.dropWhile {
                    it.startsWith("-") || it.all { ch -> ch.isDigit() || ch == '.' }
                }
                return inner.isNotEmpty() && tokensDestructive(inner)
            }
            "sh", "bash", "zsh", "mksh", "ash" -> {
                val cIdx = restLower.indexOf("-c")
                if (cIdx >= 0 && cIdx + 1 < rest.size) {
                    return tokensDestructive(shellTokens(rest.drop(cIdx + 1).joinToString(" ")))
                }
                return false
            }
            "eval" -> return rest.isNotEmpty() &&
                tokensDestructive(shellTokens(rest.joinToString(" ")))
            "xargs" -> {
                val inner = rest.dropWhile { it.startsWith("-") }
                return inner.isNotEmpty() && tokensDestructive(inner)
            }
            "find" -> {
                // find /system -delete、find . -exec rm -rf / {} ;
                if (restLower.contains("-delete") &&
                    restLower.any { isCriticalPath(it) || it == "~" || it == "$" + "HOME" }
                ) return true
                val eIdx = restLower.indexOfFirst { it == "-exec" || it == "-execdir" }
                if (eIdx >= 0 && eIdx + 1 < rest.size) {
                    return tokensDestructive(rest.drop(eIdx + 1).takeWhile { it != ";" && it != "+" })
                }
                return false
            }
        }
        return when (head) {
            "reboot", "shutdown", "poweroff", "halt", "wipe", "passwd" -> true
            "rm" -> {
                // 目标（剥引号后）落在根/家目录/存储顶层/系统路径内即真破坏性，
                // 含单件删除（rm /system/bin/sh）与 --recursive --force / -- 分隔写法
                val targets = rest.filter { !it.startsWith("-") }
                targets.any { isRmCriticalTarget(it) }
            }
            "setprop" -> {
                val key = restLower.firstOrNull().orEmpty()
                val value = restLower.getOrNull(1).orEmpty()
                key.startsWith("persist.") || key == "sys.powerctl" ||
                    value in setOf("reboot", "shutdown", "poweroff")
            }
            "pm" -> {
                // 卸载/禁用/清数据系统应用（含 OEM）才最高危；普通应用是 MEDIUM。
                // 全局参数（--user 0）跳过后取子命令。
                val sub = restLower.firstOrNull { !it.startsWith("-") && it.toIntOrNull() == null }
                sub in setOf("uninstall", "disable", "disable-user", "clear") &&
                    restLower.any { t ->
                        t == "android" || SYSTEM_PKG_PREFIXES.any { t.startsWith(it) }
                    }
            }
            "cmd", "svc" -> {
                // cmd power reboot / svc power reboot / cmd lock_settings set-pin
                restLower.zipWithNext().any { (a, b) ->
                    a == "power" && b in setOf("reboot", "shutdown", "poweroff")
                } || (restLower.firstOrNull() == "lock_settings" &&
                    restLower.any { it.startsWith("set-") })
            }
            "settings" -> {
                restLower.firstOrNull() in setOf("put", "delete") &&
                    restLower.any { t -> SENSITIVE_SETTING_KEYS.any { t.contains(it) } }
            }
            "chmod", "chown" -> {
                restLower.any { it == "-r" || it == "--recursive" } &&
                    restLower.any { isCriticalPath(it) }
            }
            "cp", "mv", "tee", "install", "ln", "touch", "mkdir", "rmdir", "dd" -> {
                // 写进 /system /vendor /boot 等系统分区（含 ln -sf/touch/mkdir 单件）
                restLower.any { isCriticalPath(it.removePrefix("of=")) }
            }
            else -> false
        }
    }

    /** rm 目标是否落在真破坏性范围（顶层/家目录/系统路径）。 */
    private fun isRmCriticalTarget(token: String): Boolean {
        val t = token.trim('"', '\'').trimEnd('/')
        if (t in setOf("", "/", "/*", "~", "$" + "HOME", "$" + "{HOME}",
                "/sdcard", "/storage/emulated/0", "/data", "/system", "/vendor",
                "/boot", "/dev", "/proc", "/sys", "/persist", "/data/system",
                "/data/user", "/data/misc", "/data/app")
        ) return true
        return listOf("/system/", "/vendor/", "/boot/", "/persist/", "/dev/block/",
            "/data/system/", "/data/misc/")
            .any { t.startsWith(it) }
    }

    private fun isCriticalPath(token: String): Boolean {
        val t = token.trim('"', '\'')
        return t == "/" || t == "/*" ||
            listOf("/system", "/vendor", "/boot", "/persist", "/dev/block")
                .any { t == it || t.startsWith("$it/") }
    }

    /**
     * 把复合命令按顶层分隔符（&& || ; | & 换行）切段，引号内的分隔符不切。
     * 审批前缀授权与破坏性判定共用这一份切法，两处口径必须一致。
     */
    fun shellSegments(command: String): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        var quote: Char? = null
        var i = 0
        fun flush() {
            val seg = sb.toString().trim()
            if (seg.isNotEmpty()) out += seg
            sb.setLength(0)
        }
        while (i < command.length) {
            val c = command[i]
            when {
                quote != null -> {
                    sb.append(c)
                    if (c == quote && (i == 0 || command[i - 1] != '\\')) quote = null
                    i++
                }
                c == '\'' || c == '"' -> {
                    quote = c
                    sb.append(c)
                    i++
                }
                c == '&' && command.getOrNull(i + 1) == '&' -> {
                    flush(); i += 2
                }
                c == '|' && command.getOrNull(i + 1) == '|' -> {
                    flush(); i += 2
                }
                c == '&' && sb.toString().trimEnd().endsWith(">") -> {
                    // 2>&1 这类重定向合并不是后台分隔
                    sb.append(c); i++
                }
                c == ';' || c == '|' || c == '\n' || c == '&' -> {
                    // 单 & 是后台分隔：`ls & rm -rf /` 后半段同样要逐段看
                    flush(); i++
                }
                else -> {
                    sb.append(c); i++
                }
            }
        }
        flush()
        return out
    }

    /**
     * 提取命令替换的内层命令文本：$(...) 与反引号 `...`。
     * 前缀授权与破坏性判定都要看内层，否则 `echo $(rm -rf /)` 能夹带。
     * 单引号内的 $( 不是替换，不提取；双引号内的是。
     */
    fun substitutions(command: String): List<String> {
        val out = ArrayList<String>()
        var i = 0
        var singleQuote = false
        while (i < command.length) {
            val c = command[i]
            when {
                c == '\'' -> {
                    singleQuote = !singleQuote
                    i++
                }
                singleQuote -> i++
                c == '$' && command.getOrNull(i + 1) == '(' -> {
                    var depth = 1
                    var j = i + 2
                    val sb = StringBuilder()
                    while (j < command.length && depth > 0) {
                        val ch = command[j]
                        if (ch == '(') depth++
                        if (ch == ')') {
                            depth--
                            if (depth == 0) break
                        }
                        sb.append(ch)
                        j++
                    }
                    if (sb.isNotBlank()) out += sb.toString()
                    i = j + 1
                }
                c == '`' -> {
                    val end = command.indexOf('`', i + 1)
                    if (end > i) {
                        val inner = command.substring(i + 1, end)
                        if (inner.isNotBlank()) out += inner
                        i = end + 1
                    } else {
                        i++
                    }
                }
                else -> i++
            }
        }
        return out
    }

    /** 按空白切 token（引号内空白不切），并剥掉 token 两端的引号。 */
    fun shellTokens(segment: String): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        var quote: Char? = null
        fun flush() {
            val t = sb.toString().trim().trim('"', '\'')
            if (t.isNotEmpty()) out += t
            sb.setLength(0)
        }
        for (c in segment) {
            when {
                quote != null -> {
                    if (c == quote) quote = null else sb.append(c)
                }
                c == '\'' || c == '"' -> quote = c
                c.isWhitespace() -> flush()
                else -> sb.append(c)
            }
        }
        flush()
        return out
    }
}
