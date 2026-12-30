package dev.jishu.agent.core

/**
 * 最小权限判定（纯 JVM，无依赖）。
 *
 * 为什么需要：机枢在端侧有 root、能点屏幕、能装 APK、能读写任意文件。审批策略
 * （ApprovalPolicy）管的是「要不要问用户」，本文件管的是「默认能碰什么」——
 * 两条正交的线：默认最小权限，高风险动作才升级到人工审批。
 *
 * 不修改任何工具行为，只提供**判定函数**供上层接线：
 *  - 路径访问：读/写某路径是否该被拦、是否需升级审批；
 *  - shell 命令：命令里是否含破坏性/越权模式，给出风险等级。
 *
 * 设计约束：宁可误报（多问一次），不可漏报（静默放行危险路径/命令）。
 */

/** 路径判定的结论。 */
enum class PathVerdict {
    ALLOW,             // 正常放行
    NEED_APPROVAL,     // 可访问，但应升级人工审批
    DENY,              // 默认拒绝（如系统关键分区）
}

/** 命令判定的风险等级，与既有 Risk 对齐。 */
enum class CommandRisk { LOW, MEDIUM, HIGH }

object LeastPrivilege {

    /** App 私有目录前缀（这些是最安全的读写区）。 */
    private val SAFE_PREFIXES = listOf(
        "/data/user/0/dev.jishu.agent/",
        "/data/data/dev.jishu.agent/",
        "/sdcard/Android/data/dev.jishu.agent/",
    )

    /** 默认拒绝的系统关键路径——改了设备可能起不来。 */
    private val DENY_PREFIXES = listOf(
        "/system/", "/vendor/", "/boot", "/dev/block/", "/proc/", "/sys/",
        "/data/system/", "/data/misc/", "/data/user/0/", // 其他 app 私有区
    )

    /**
     * 判定一次路径访问。
     * @param path 绝对路径（~ 展开由调用方负责）
     * @param write 是否写操作
     */
    fun checkPath(path: String, write: Boolean): PathVerdict {
        if (path.isBlank()) return PathVerdict.DENY
        val p = path.trim()

        // 1) 明确拒绝区优先（即使读也要拦：/proc /sys 读会泄露设备状态）
        if (DENY_PREFIXES.any { p.startsWith(it) }) {
            // App 自己的私有区在 SAFE 里先放行，避免被 /data/user/0/ 前缀误伤
            if (SAFE_PREFIXES.any { p.startsWith(it) }) return PathVerdict.ALLOW
            return PathVerdict.DENY
        }
        // 2) App 私有区：读写都放行
        if (SAFE_PREFIXES.any { p.startsWith(it) }) return PathVerdict.ALLOW
        // 3) 外部存储：只读放行，写操作升级审批
        if (p.startsWith("/sdcard/") || p.startsWith("/storage/emulated/")) {
            return if (write) PathVerdict.NEED_APPROVAL else PathVerdict.ALLOW
        }
        // 4) 其他未知路径：写操作要审批，读放行
        return if (write) PathVerdict.NEED_APPROVAL else PathVerdict.ALLOW
    }

    /**
     * 命令里的破坏性模式。命中即 HIGH——这些一旦执行不可逆或影响整机。
     *
     * 第一条 rm 正则以前是 `rm` + 若干 -r/-f + 任意绝对路径 —— 只要目标是绝对路径就命中，
     * 于是「删 /sdcard 下的临时目录」这种日常清理也 HIGH、每次都弹窗。
     * 现在收紧成「根目录，或系统分区那几个顶层目录」才算；普通路径交回 MEDIUM 档位。
     */
    private val HIGH_PATTERNS = listOf(
        // 删根：rm -rf /   或   rm -rf 后跟一个星号
        Regex("""\brm\s+(-[rRfF]+\s+)*/\*?(\s|$|[;&|])"""),
        // 删系统分区的顶层目录（/system /data /vendor /boot …）
        Regex("""\brm\s+(-[rRfF]+\s+)*/(system|data|vendor|boot|proc|sys|dev|persist)\b"""),
        Regex("""\bmkfs\b"""),
        Regex("""\bdd\s+if=.*of=/dev/"""),
        Regex("""\b(reboot|shutdown|poweroff)\b"""),
        Regex("""\bsetprop\b"""),
        Regex("""\b(chmod|chown)\s+-[rR]"""),  // 递归改权限
        Regex("""\bpm\s+(uninstall|clear|disable)"""),
    )

    /** 中等风险：改系统设置、装包、挂卸载。 */
    private val MEDIUM_PATTERNS = listOf(
        Regex("""\bsettings\s+(put|delete)"""),
        Regex("""\bpm\s+install\b"""),
        Regex("""\b(mount|umount)\b"""),
        Regex("""\bsu\s+-c\b"""),
    )

    /** 判定一条 shell 命令的风险等级（大小写不敏感）。 */
    fun classifyCommand(command: String): CommandRisk {
        val c = command.lowercase()
        if (HIGH_PATTERNS.any { it.containsMatchIn(c) }) return CommandRisk.HIGH
        if (MEDIUM_PATTERNS.any { it.containsMatchIn(c) }) return CommandRisk.MEDIUM
        return CommandRisk.LOW
    }

    /** 命令是否该默认拦截（不等审批）——极高危且无解释空间。 */
    fun shouldBlock(command: String): Boolean =
        classifyCommand(command) == CommandRisk.HIGH
}
