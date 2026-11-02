package dev.jishu.agent.ui

import android.Manifest
import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.provider.Settings

/**
 * 一条系统权限的可读快照。
 *
 * @param required 缺失时核心能力直接不可用（目前只有无障碍）
 */
data class PermState(
    val key: String,
    val title: String,
    val desc: String,
    val granted: Boolean,
    val required: Boolean,
)

/**
 * 权限查询与跳转。全部走系统设置页，不需要 root，也不静默改系统状态。
 *
 * 说明：无障碍开关在部分 ROM 上由系统自己维护，直接改
 * enabled_accessibility_services 需要 root，普通路径只能引导用户手动开。
 */
object Perms {

    /** 无障碍服务是否已被系统启用（对比 Secure 表里的全量列表，而非只看自身状态） */
    fun accessibilityOn(ctx: Context): Boolean {
        val raw = runCatching {
            Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        }.getOrNull().orEmpty()
        if (raw.isBlank()) return false
        val me = "${ctx.packageName}/${ctx.packageName}.gui.A11yService"
        return raw.split(':').any { it.equals(me, ignoreCase = true) }
    }

    fun notificationsOn(ctx: Context): Boolean =
        if (Build.VERSION.SDK_INT >= 33)
            ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        else true

    /** 是否已加入电池优化白名单（true = 系统不会随便冻结我们） */
    fun batteryUnrestricted(ctx: Context): Boolean = runCatching {
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
        pm.isIgnoringBatteryOptimizations(ctx.packageName)
    }.getOrDefault(false)

    fun exactAlarmOn(ctx: Context): Boolean =
        if (Build.VERSION.SDK_INT >= 31) runCatching {
            val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            am.canScheduleExactAlarms()
        }.getOrDefault(false) else true

    /** 通知使用权（NotificationListener）是否已授权 */
    fun listenerOn(ctx: Context): Boolean = dev.jishu.agent.core.NotifyBootstrap.granted(ctx)

    fun overlayOn(ctx: Context): Boolean = runCatching { Settings.canDrawOverlays(ctx) }.getOrDefault(false)

    /** 「所有文件访问权限」：文件工具读写 /sdcard 的前提（API 30+） */
    fun allFilesOn(ctx: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
            runCatching { Environment.isExternalStorageManager() }.getOrDefault(false)
        else true

    fun snapshot(ctx: Context): List<PermState> = listOf(
        PermState(
            key = "a11y",
            title = "无障碍服务",
            desc = "读屏、点击、滑动都由它执行；不开只能走 shell，界面自动化全废",
            granted = accessibilityOn(ctx),
            required = true,
        ),
        PermState(
            key = "listener",
            title = "通知使用权",
            desc = "读取收到的通知，机枢才能回答「刚才谁给我发消息」",
            granted = listenerOn(ctx),
            required = false,
        ),
        PermState(
            key = "notify",
            title = "通知",
            desc = "定时任务跑完、长任务结束时给你消息",
            granted = notificationsOn(ctx),
            required = false,
        ),
        PermState(
            key = "battery",
            title = "忽略电池优化",
            desc = "锁屏、切后台后长任务不被系统掐断",
            granted = batteryUnrestricted(ctx),
            required = false,
        ),
        PermState(
            key = "alarm",
            title = "精确闹钟",
            desc = "定时任务按点触发，不被系统攒着延后",
            granted = exactAlarmOn(ctx),
            required = false,
        ),
        PermState(
            key = "storage",
            title = "所有文件访问权限",
            desc = "read/ls/write 读写 /sdcard 上的项目文件；不开时这些路径会被系统伪装成「不存在」，只能绕 sh + root",
            granted = allFilesOn(ctx),
            required = false,
        ),
        PermState(
            key = "overlay",
            title = "悬浮窗",
            desc = "部分机型切后台后仍需操作界面时使用",
            granted = overlayOn(ctx),
            required = false,
        ),
    )

    /** 对应权限的系统设置页；任何一步失败都退回应用详情页，保证按钮永远有反应 */
    fun intentFor(ctx: Context, key: String): Intent {
        val i = when (key) {
            "a11y" -> Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            "listener" -> Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
            "notify" -> Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
            "battery" -> Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                .setData(Uri.parse("package:${ctx.packageName}"))
            "alarm" -> if (Build.VERSION.SDK_INT >= 31)
                Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)
                    .setData(Uri.parse("package:${ctx.packageName}"))
            else appDetails(ctx)
            "overlay" -> Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)
                .setData(Uri.parse("package:${ctx.packageName}"))
            "storage" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
                Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
                    .setData(Uri.parse("package:${ctx.packageName}"))
            else appDetails(ctx)
            else -> appDetails(ctx)
        }
        return i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    /**
     * 用 root 直接给本应用开「所有文件访问权限」。
     * 系统页要点好几层，有 root 时一次 appops 就够；写完回读校验。
     */
    fun enableAllFilesViaRoot(ctx: Context): String {
        val pkg = ctx.packageName
        shell("su -c \"appops set $pkg MANAGE_EXTERNAL_STORAGE allow\"")
        val check = shell("su -c \"appops get $pkg MANAGE_EXTERNAL_STORAGE\"").trim()
        if (!check.contains("allow", ignoreCase = true)) throw IllegalStateException("写入未生效：$check")
        return "已授予所有文件访问权限"
    }

    private fun shell(cmd: String): String = runCatching {
        val p = ProcessBuilder("sh", "-c", cmd).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().use { it.readText() }
        p.waitFor()
        out
    }.getOrDefault("")

    fun appDetails(ctx: Context): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
            .setData(Uri.parse("package:${ctx.packageName}"))

    /** 带兜底的跳转：系统没有对应页面时不要抛 ActivityNotFound 崩掉 */
    fun open(ctx: Context, key: String): Boolean = runCatching {
        ctx.startActivity(intentFor(ctx, key))
        true
    }.getOrElse {
        runCatching { ctx.startActivity(appDetails(ctx).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
    }
}
