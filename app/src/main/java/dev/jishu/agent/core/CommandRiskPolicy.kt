package dev.jishu.agent.core

/**
 * shell 类命令的风险分级（纯 JVM，可单测）。
 *
 * 为什么单独抽出来：**风险分级决定了「弹不弹窗」**，判错的代价是两头都难看 ——
 * 判宽了危险命令静默执行，判严了每条命令都弹窗、用户被训练成闭眼点允许。
 *
 * 1432~1434 的教训：旧口径是「root=true 就判 HIGH」。本机 root_default=true，
 * 于是 `ls`、`cat`、`cd && sed -n` 全是 HIGH → 每条都弹窗 → 每点一次「总是允许这条命令」
 * 就在设置页多一条 `sh·高危·逐字命令 <hash>`（实测涨到十几条还在涨）。
 * root 是执行身份，不是危险程度 —— 判据只能是**命令本身**。
 *
 * 口径：
 *  - 破坏性命令（下面这张表 + LeastPrivilege 的高危正则）→ HIGH，每次人工确认；
 *  - 其余 → MEDIUM（自动批准档位 >= 1 时直接放行）。
 */
object CommandRiskPolicy {

    /**
     * 破坏性命令片段（包含匹配，不看大小写）。
     *
     * 只收「不可逆 / 影响整机」的：清盘、格盘、改系统设置、卸载/清数据、重启、fastboot。
     * 刻意不收 `rm`（不带 -rf 的 rm 是日常）、`chmod`（非递归）之类 ——
     * 那些收进来会让普通命令也每次弹窗。
     */
    private val DESTRUCTIVE = listOf(
        // 注意：**不要**把 "rm -rf /" 放进这张表 —— 它是 contains 匹配，
        // 会把 `rm -rf /sdcard/tmp/foo` 这种日常清理也算成 HIGH，每次弹窗。
        // 「删根 / 删系统分区」交给 LeastPrivilege 的正则判（已收紧到只认根与系统分区）。
        "mkfs", "dd if=", "> /dev/block",
        "chmod -R 777 /", "pm uninstall", "pm clear", "settings put",
        "reboot", "shutdown", "wipe", "fastboot", "flash",
        "mount -o rw,remount", "am force-stop",
    )

    fun riskFor(command: String): Risk {
        val cmd = command.trim()
        if (cmd.isEmpty()) return Risk.MEDIUM
        if (DESTRUCTIVE.any { cmd.contains(it, ignoreCase = true) }) return Risk.HIGH
        // LeastPrivilege 里那批不可逆模式（mkfs / dd of=/dev / reboot / setprop /
        // 递归 chmod / pm uninstall 等）同样抬到 HIGH
        if (LeastPrivilege.classifyCommand(cmd) == CommandRisk.HIGH) return Risk.HIGH
        return Risk.MEDIUM
    }
}
