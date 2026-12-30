package dev.jishu.agent.ui

import android.Manifest
import android.app.AlarmManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.provider.Settings
import dev.jishu.agent.gui.A11yService

/**
 * 一条系统权限的可读快照。
 *
 * @param required 缺失时核心能力直接不可用（目前只有无障碍）
 * @param a11yState 仅无障碍项有值：区分「没启用」「启用但服务没连上」两档
 * @param priority 同档内的展示顺序，数字小的排前面
 */
data class PermState(
    val key: String,
    val title: String,
    val desc: String,
    val granted: Boolean,
    val required: Boolean,
    val a11yState: A11yService.State? = null,
    val priority: Int = 100,
) {
    /** 状态短语：给列表右侧显示用，比布尔值信息量大。 */
    val statusText: String
        get() = when {
            a11yState == A11yService.State.CONNECTED -> "已启用"
            a11yState == A11yService.State.ENABLED -> "未连接"
            granted -> "已开启"
            else -> "未开启"
        }

    /** 已启用但服务还没连上：需要重启服务而不是再跳一次设置。 */
    val needsReconnect: Boolean
        get() = a11yState == A11yService.State.ENABLED
}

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

    /** 无障碍三态：没启用 / 启用但没连上 / 真能用。 */
    fun a11yState(ctx: Context): A11yService.State =
        if (accessibilityOn(ctx)) A11yService.state(ctx) else A11yService.State.OFF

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

    /** 日历读取：dangerous 权限，只能走运行时弹窗 */
    fun calendarOn(ctx: Context): Boolean =
        ctx.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    /** 麦克风（语音输入）：dangerous 权限，只能走运行时弹窗 */
    fun micOn(ctx: Context): Boolean =
        ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** 应用使用统计：appops 型，设置页里单独授权 */
    fun usageOn(ctx: Context): Boolean = runCatching {
        val am = ctx.getSystemService(Context.APP_OPS_SERVICE) as android.app.AppOpsManager
        val mode = if (Build.VERSION.SDK_INT >= 29)
            am.unsafeCheckOpNoThrow(
                android.app.AppOpsManager.OPSTR_GET_USAGE_STATS,
                android.os.Process.myUid(),
                ctx.packageName,
            )
        else
            @Suppress("DEPRECATION")
            am.checkOpNoThrow(
                android.app.AppOpsManager.OPSTR_GET_USAGE_STATS,
                android.os.Process.myUid(),
                ctx.packageName,
            )
        mode == android.app.AppOpsManager.MODE_ALLOWED
    }.getOrDefault(false)

    /**
     * 权限全量快照，已按「必开优先 → 未授予优先 → 常规顺序」排好。
     *
     * 排序理由：一进权限页最该看见的是「还没开、且不开就废」的那几项，
     * 已开的不需要占视线，放在下面当确认。
     */
    fun snapshot(ctx: Context): List<PermState> {
        val state = a11yState(ctx)
        return listOf(
            PermState(
                key = "a11y",
                title = "无障碍服务",
                desc = when (state) {
                    A11yService.State.CONNECTED -> "读屏、点击、滑动都由它执行，当前可用"
                    A11yService.State.ENABLED -> "已在系统里启用，但服务还没连上；切换一下开关或重启机枢即可"
                    A11yService.State.OFF -> "读屏、点击、滑动都由它执行；不开只能走 shell，界面自动化全废"
                },
                granted = state == A11yService.State.CONNECTED,
                required = true,
                a11yState = state,
                priority = 1,
            ),
            PermState(
                key = "storage",
                title = "所有文件访问权限",
                desc = "read/ls/write 读写 /sdcard 上的项目文件；不开时这些路径会被系统伪装成「不存在」，只能绕 sh + root",
                granted = allFilesOn(ctx),
                required = false,
                priority = 2,
            ),
            PermState(
                key = "listener",
                title = "通知使用权",
                desc = "读取收到的通知，机枢才能回答「刚才谁给我发消息」",
                granted = listenerOn(ctx),
                required = false,
                priority = 3,
            ),
            PermState(
                key = "notify",
                title = "通知",
                desc = "定时任务跑完、长任务结束时给你消息",
                granted = notificationsOn(ctx),
                required = false,
                priority = 4,
            ),
            PermState(
                key = "battery",
                title = "忽略电池优化",
                desc = "锁屏、切后台后长任务不被系统掐断",
                granted = batteryUnrestricted(ctx),
                required = false,
                priority = 5,
            ),
            PermState(
                key = "alarm",
                title = "精确闹钟",
                desc = "定时任务按点触发，不被系统攒着延后",
                granted = exactAlarmOn(ctx),
                required = false,
                priority = 6,
            ),
            PermState(
                key = "overlay",
                title = "悬浮窗",
                desc = "部分机型切后台后仍需操作界面时使用",
                granted = overlayOn(ctx),
                required = false,
                priority = 7,
            ),
            PermState(
                key = "calendar",
                title = "日历读取",
                desc = "context_calendar 查未来日程；不开时按日程做规划只能靠你口述",
                granted = calendarOn(ctx),
                required = false,
                priority = 8,
            ),
            PermState(
                key = "usage",
                title = "应用使用统计",
                desc = "context_usage 看今天哪些 App 用得多；不开时读不到使用时长",
                granted = usageOn(ctx),
                required = false,
                priority = 9,
            ),
            PermState(
                key = "mic",
                title = "麦克风（语音输入）",
                desc = "对话页语音输入录音；不开时只能用键盘打字（API 转写与系统识别都需要）",
                granted = micOn(ctx),
                required = false,
                priority = 10,
            ),
        ).sortedWith(
            compareByDescending<PermState> { it.required }
                .thenBy { it.granted }
                .thenBy { it.priority }
        )
    }

    /**
     * 日历是 dangerous 权限，只能由 Activity 弹系统授权框。
     * 返回 false 表示 context 不是 Activity，调用方需退回应用详情页。
     */
    fun requestCalendar(ctx: Context): Boolean {
        val act = ctx as? android.app.Activity ?: return false
        return runCatching {
            act.requestPermissions(arrayOf(Manifest.permission.READ_CALENDAR), REQ_CALENDAR)
            true
        }.getOrDefault(false)
    }

    /** 麦克风是 dangerous 权限：与日历同一套运行时申请路径（Compose 页也可用 ActivityResult 直接申请）。 */
    fun requestMic(ctx: Context): Boolean {
        val act = ctx as? android.app.Activity ?: return false
        return runCatching {
            act.requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
            true
        }.getOrDefault(false)
    }

    const val REQ_CALENDAR = 0x0C0A
    const val REQ_MIC = 0x0C0B

    /** Settings.ACTION_ACCESSIBILITY_DETAILS_SETTINGS 的字面量（部分 android.jar 里没有该常量）。 */
    const val ACTION_A11Y_DETAILS = "android.settings.ACCESSIBILITY_DETAILS_SETTINGS"

    /** 对应权限的系统设置页；任何一步失败都退回应用详情页，保证按钮永远有反应 */
    fun intentFor(ctx: Context, key: String): Intent {
        val i = when (key) {
            // 直达本应用的无障碍详情页，省掉「已下载的应用 → 机枢」那两层查找。
            // 用字面量而不是 Settings.ACTION_ACCESSIBILITY_DETAILS_SETTINGS：
            // 该常量在部分 android.jar（含构建容器的精简包）里不存在，编译期解析不到。
            // 值本身是系统固定 action，运行时再 resolve 一次，厂商没这页面就退回列表页。
            "a11y" -> {
                val detail = Intent(ACTION_A11Y_DETAILS)
                    .putExtra(
                        Intent.EXTRA_COMPONENT_NAME,
                        ComponentName(ctx.packageName, "${ctx.packageName}.gui.A11yService"),
                    )
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                    detail.resolveActivity(ctx.packageManager) != null
                ) detail else Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            }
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
            "calendar" -> appDetails(ctx)
            "mic" -> appDetails(ctx)
            "usage" -> Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)
            else -> appDetails(ctx)
        }
        return i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    /**
     * 用 root 直接开某一项权限，写完回读校验，失败抛异常。
     *
     * 为什么值得做：这些系统页在 ColorOS 上层层嵌套，用户点三四层还可能点错；
     * 有 root 时一条 appops / pm grant 就能落定，回读校验保证不是「以为开了」。
     */
    fun enableViaRoot(ctx: Context, key: String): String {
        val pkg = ctx.packageName
        return when (key) {
            "a11y" -> dev.jishu.agent.gui.A11yBootstrap.enableViaRoot()
            "listener" -> dev.jishu.agent.core.NotifyBootstrap.enableViaRoot()
            "storage" -> {
                shell("su -c \"appops set $pkg MANAGE_EXTERNAL_STORAGE allow\"")
                verify("MANAGE_EXTERNAL_STORAGE", "所有文件访问权限") { allFilesOn(ctx) }
                "已授予所有文件访问权限"
            }
            "notify" -> {
                shell("su -c \"pm grant $pkg android.permission.POST_NOTIFICATIONS\"")
                verify("POST_NOTIFICATIONS", "通知") { notificationsOn(ctx) }
                "已授予通知权限"
            }
            "battery" -> {
                shell("su -c \"dumpsys deviceidle whitelist +$pkg\"")
                verify("battery_whitelist", "忽略电池优化") { batteryUnrestricted(ctx) }
                "已加入电池优化白名单"
            }
            "alarm" -> {
                shell("su -c \"appops set $pkg SCHEDULE_EXACT_ALARM allow\"")
                verify("SCHEDULE_EXACT_ALARM", "精确闹钟") { exactAlarmOn(ctx) }
                "已允许精确闹钟"
            }
            "overlay" -> {
                shell("su -c \"appops set $pkg SYSTEM_ALERT_WINDOW allow\"")
                verify("SYSTEM_ALERT_WINDOW", "悬浮窗") { overlayOn(ctx) }
                "已授予悬浮窗权限"
            }
            "calendar" -> {
                shell("su -c \"pm grant $pkg android.permission.READ_CALENDAR\"")
                verify("READ_CALENDAR", "日历读取") { calendarOn(ctx) }
                "已授予日历读取权限"
            }
            "usage" -> {
                shell("su -c \"appops set $pkg GET_USAGE_STATS allow\"")
                verify("GET_USAGE_STATS", "应用使用统计") { usageOn(ctx) }
                "已授予应用使用统计"
            }
            "mic" -> {
                shell("su -c \"pm grant $pkg android.permission.RECORD_AUDIO\"")
                verify("RECORD_AUDIO", "麦克风") { micOn(ctx) }
                "已授予麦克风权限"
            }
            else -> throw IllegalArgumentException("未知权限项：$key")
        }
    }

    /** 没有 root 也能尝试的 key 集合（其余必须用户手动点）。 */
    fun rootSupportable(key: String): Boolean = key != "calendar"

    /**
     * P2 的一键全开：把所有未开启项按顺序用 root 补上。
     * 单项失败不中断，最后汇总「成功几项 / 哪几项没成」，避免一项卡死全盘。
     */
    fun enableAllViaRoot(ctx: Context): String {
        val todo = snapshot(ctx).filter { !it.granted && rootSupportable(it.key) }
        if (todo.isEmpty()) return "没有需要补开的权限"
        val ok = mutableListOf<String>()
        val bad = mutableListOf<String>()
        todo.forEach { ps ->
            runCatching { enableViaRoot(ctx, ps.key) }
                .onSuccess { ok += ps.title }
                .onFailure { bad += "${ps.title}（${it.message ?: "失败"}）" }
            // 系统绑定服务/白名单生效有延迟，逐项之间留一点时间
            runCatching { Thread.sleep(350) }
        }
        return buildString {
            if (ok.isNotEmpty()) append("已开启：").append(ok.joinToString("、"))
            if (bad.isNotEmpty()) {
                if (isNotEmpty()) append("；")
                append("未成功：").append(bad.joinToString("、"))
            }
        }
    }

    private fun verify(op: String, label: String, check: () -> Boolean) {
        if (!check()) {
            val raw = shell("su -c \"appops get ${op}\"").trim()
            throw IllegalStateException("写入未生效：$label（${raw.ifBlank { "回读为空" }}）")
        }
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
