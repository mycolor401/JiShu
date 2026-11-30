package dev.jishu.agent.gui

/**
 * 无障碍自助开启。
 *
 * 为什么需要它：Android 在「覆盖安装」时会把该包的辅助服务从
 * enabled_accessibility_services 里剔除，用户每次升级都得手动进系统设置重开一遍。
 * 机枢面向的是已 root 的设备，因此直接用 su 写 secure settings 补齐自己那一项，
 * 不破坏用户已启用的其它服务（李跳跳、CodeForge 等）。
 */
object A11yBootstrap {

    private const val SELF = "dev.jishu.agent/dev.jishu.agent.gui.A11yService"

    /** root 是否可用（执行 su -c id 看是否 uid=0）。 */
    fun hasRoot(): Boolean = runCatching {
        shell("su -c id").contains("uid=0")
    }.getOrDefault(false)

    /**
     * root 可用性的缓存值。
     *
     * 界面在每次重组时都可能问「能不能一键开」，而 su 是一次进程创建，
     * 放在主线程反复问会明显掉帧，所以检测一次就记住；用户装/卸 root 后
     * 传 refresh = true 重新探测即可。
     */
    @Volatile
    private var rootCached: Boolean? = null

    fun hasRootCached(refresh: Boolean = false): Boolean {
        val c = rootCached
        if (c != null && !refresh) return c
        return hasRoot().also { rootCached = it }
    }

    /**
     * 启动自愈：覆盖安装会把本包从 enabled_accessibility_services 里摘掉，
     * 用户每次升级都得手动重开。App 启动时在这里静默补一次。
     *
     * 只处理「服务没连上」这一种情况：服务已活、没有 root，都直接返回 null 不打扰用户。
     * 返回非空字符串表示确实做了修复，交给界面提示一句。
     */
    fun healIfNeeded(): String? {
        if (A11yService.ready()) return null
        if (!hasRootCached()) return null
        val current = runCatching {
            shell("su -c \"settings get secure enabled_accessibility_services\"")
        }.getOrElse { return null }.trim()
        val rewrite = runCatching { enableViaRoot() }.getOrNull() ?: return null
        // 服务重启需要时间（系统会重新 bind 进程），等一小会儿再确认
        runCatching { Thread.sleep(3000) }
        if (!A11yService.ready()) return null
        return if (current.contains(SELF)) {
            "无障碍服务已自动唤醒"
        } else {
            "检测到无障碍服务被系统关闭，已自动恢复（$rewrite）"
        }
    }

    /**
     * 把本服务追加进启用列表（已存在则只重写一遍），并确保无障碍总开关为开。
     * 返回执行结果文本，失败时抛异常由调用方展示。
     */
    fun enableViaRoot(): String {
        val current = shell("su -c \"settings get secure enabled_accessibility_services\"").trim()
        val list = when {
            current.isBlank() || current == "" -> SELF
            current.contains(SELF) -> current
            else -> "$current:$SELF"
        }
        shell("su -c \"settings put secure enabled_accessibility_services '$list'\"")
        shell("su -c \"settings put secure accessibility_enabled 1\"")
        val check = shell("su -c \"settings get secure enabled_accessibility_services\"").trim()
        if (!check.contains(SELF)) throw IllegalStateException("写入未生效：$check")
        return if (list == current) "已在启用列表中，重新下发以唤醒服务" else "已加入启用列表并唤醒服务"
    }

    private fun shell(cmd: String): String {
        val p = ProcessBuilder("sh", "-c", cmd).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().use { it.readText() }
        p.waitFor()
        return out
    }
}
