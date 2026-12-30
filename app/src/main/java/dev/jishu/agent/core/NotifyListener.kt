package dev.jishu.agent.core

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * 通知监听服务：把系统通知收进 [NotifyBus]，供 notify_list 工具读取。
 *
 * 需要「通知使用权」授权，Android 不允许应用自己开；已 root 的设备可以用
 * `cmd notification allow_listener` 一键完成（见 [NotifyBootstrap]）。
 */
class NotifyListener : NotificationListenerService() {

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val s = sbn ?: return
        // 别把自己发出去的通知再收回来，否则会自我循环
        if (s.packageName == packageName) return
        val n = s.notification ?: return

        val ex = n.extras ?: return
        val title = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty().trim()
        val text = (
            ex.getCharSequence(Notification.EXTRA_BIG_TEXT)
                ?: ex.getCharSequence(Notification.EXTRA_TEXT)
            )?.toString().orEmpty().trim()
        if (title.isEmpty() && text.isEmpty()) return

        val app = runCatching {
            val ai = packageManager.getApplicationInfo(s.packageName, 0)
            packageManager.getApplicationLabel(ai).toString()
        }.getOrDefault(s.packageName)

        // 变量名不能用 n：上面 s.notification 已占用，同名会编译冲突
        val entry = NotifyBus.N(
            pkg = s.packageName,
            app = app,
            title = title,
            text = text,
            ts = if (s.postTime > 0) s.postTime else System.currentTimeMillis(),
            ongoing = s.isOngoing,
        )
        NotifyBus.add(entry)
        // 场景自动化：通知触发型规则在这里分发。fireAsync 内部只做匹配判断，
        // 命中才起前台服务，不命中零成本；异常绝不能影响通知缓存本身。
        // 常驻通知（音乐进度/下载）不触发：它们每秒更新，会把规则打成筛子。
        if (!entry.ongoing) {
            runCatching { dev.jishu.agent.runtime.RuleEngine.onNotification(this, entry) }
        }
    }

    override fun onListenerConnected() {
        // 连接成功后补读当前还在通知栏里的，避免用户刚授权时「什么也看不到」
        runCatching {
            activeNotifications?.forEach { onNotificationPosted(it) }
        }
    }
}

/**
 * 通知使用权的状态查询与 root 一键授权。
 */
object NotifyBootstrap {

    const val COMPONENT = "dev.jishu.agent/dev.jishu.agent.core.NotifyListener"

    /** 是否已授权（读 secure 设置里的启用列表）。 */
    fun granted(ctx: Context): Boolean = runCatching {
        val cur = Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners").orEmpty()
        cur.split(':').any { it.trim().equals(COMPONENT, ignoreCase = true) || it.trim().startsWith("$PACKAGE/") }
    }.getOrDefault(false)

    private const val PACKAGE = "dev.jishu.agent"

    /** root 一键授权；返回结果文本，失败抛异常。 */
    fun enableViaRoot(): String {
        // allow_listener 是 Android 11+ 官方 cmd，比直接改写 secure settings 更稳
        val direct = shell("su -c \"cmd notification allow_listener $COMPONENT\"").trim()
        val cur = shell("su -c \"settings get secure enabled_notification_listeners\"").trim()
        if (cur.contains(COMPONENT)) return "已开启通知使用权"
        // 老系统没有 allow_listener：退化为手工拼接启用列表
        val list = when {
            cur.isBlank() || cur == "" -> COMPONENT
            else -> "$cur:$COMPONENT"
        }
        shell("su -c \"settings put secure enabled_notification_listeners '$list'\"")
        val check = shell("su -c \"settings get secure enabled_notification_listeners\"").trim()
        if (!check.contains(COMPONENT)) {
            throw IllegalStateException("写入未生效（$direct）：$check")
        }
        return "已写入通知使用权列表"
    }

    private fun shell(cmd: String): String {
        val p = ProcessBuilder("sh", "-c", cmd).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().use { it.readText() }
        p.waitFor()
        return out
    }
}
