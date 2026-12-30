package dev.jishu.agent.runtime

import android.Manifest
import android.app.AppOpsManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.CalendarContract
import dev.jishu.agent.MainActivity
import dev.jishu.agent.core.BriefingData
import dev.jishu.agent.core.NotifyBus
import dev.jishu.agent.core.Prefs
import dev.jishu.agent.core.Safe
import dev.jishu.agent.core.Usage
import dev.jishu.agent.core.briefingSummary
import dev.jishu.agent.core.buildBriefing
import dev.jishu.agent.core.safe
import dev.jishu.agent.core.unfinishedTasks
import dev.jishu.agent.store.SessionRepo
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * 每日简报的采集与落盘（规则版，零模型成本）。
 *
 * 拼装逻辑在 core.buildBriefing（纯函数，有单测）；这里只负责把各路数据读出来：
 * 日历 / 昨日使用 / 通知缓存 / 用量账本 / 任务与自动化 / 电量存储。
 * 每一路都独立 runCatching：任何一路没权限或读失败，简报照样出，缺的那格写明原因。
 *
 * 产物：files/briefing/latest.txt（总览卡直接读它）+ 可选一条通知。
 * 「让机枢解读」是用户在总览页的显式动作（把文本填进对话输入框），不在这里花模型钱。
 */
object BriefingRunner {

    fun file(ctx: Context): File =
        File(File(ctx.filesDir, "briefing").apply { mkdirs() }, "latest.txt")

    /** 读最近一次简报；还没生成过返回空串。 */
    fun readLatest(ctx: Context): String =
        runCatching { file(ctx).takeIf { it.isFile }?.readText().orEmpty() }.getOrDefault("")

    /** 同步生成（调用方保证在 IO 线程）。返回简报全文。 */
    fun generate(ctx: Context, notifyUser: Boolean): String {
        val prefs = Prefs(ctx)
        val now = System.currentTimeMillis()
        val snap = Usage.snapshot(prefs)

        val events = readTodayEvents(ctx, now)
        val usageTop = readYesterdayUsage(ctx, now)
        val notices = NotifyBus.recent(5).reversed().map { n ->
            val t = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(n.ts))
            "${n.app} $t：${n.title.ifBlank { n.text }.take(40)}"
        }
        val activeTasks = runCatching {
            val repo = SessionRepo(ctx)
            unfinishedTasks(repo.listSessions().take(30).flatMap { repo.listTasks(it.id) }).size
        }.getOrDefault(0)

        var battery = -1
        var freeGb = -1L
        runCatching {
            val i = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            battery = i?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        }
        runCatching {
            val st = StatFs(Environment.getDataDirectory().path)
            freeGb = st.availableBytes / (1024L * 1024 * 1024)
        }

        val data = BriefingData(
            dateLabel = SimpleDateFormat("M月d日 EEEE", Locale.CHINA).format(Date(now)),
            events = events,
            usageTop = usageTop,
            notices = notices,
            todayTokens = snap.todayTokens,
            todayRequests = snap.todayRequests,
            activeTasks = activeTasks,
            enabledSchedules = prefs.schedules.count { it.enabled },
            enabledRules = prefs.autoRules.count { it.enabled },
            batteryPct = battery,
            storageFreeGb = freeGb,
        )
        val text = buildBriefing(data)
        safe("briefing.write", Unit) { file(ctx).writeText(text) }
        if (notifyUser) notify(ctx, briefingSummary(data))
        return text
    }

    /** 今日日程；null = 没权限（与「没有日程」区分）。 */
    private fun readTodayEvents(ctx: Context, now: Long): List<String>? {
        if (ctx.checkSelfPermission(Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) return null
        return runCatching {
            val end = Calendar.getInstance().apply {
                timeInMillis = now
                set(Calendar.HOUR_OF_DAY, 23); set(Calendar.MINUTE, 59)
                set(Calendar.SECOND, 59); set(Calendar.MILLISECOND, 999)
            }.timeInMillis
            val uri = CalendarContract.Instances.CONTENT_URI.buildUpon()
                .appendPath(now.toString()).appendPath(end.toString()).build()
            val proj = arrayOf(
                CalendarContract.Instances.TITLE,
                CalendarContract.Instances.BEGIN,
                CalendarContract.Instances.ALL_DAY,
                CalendarContract.Instances.EVENT_LOCATION,
            )
            val out = ArrayList<String>()
            ctx.contentResolver.query(uri, proj, null, null, CalendarContract.Instances.BEGIN + " ASC")?.use { c ->
                while (c.moveToNext() && out.size < 8) {
                    val title = (c.getString(0) ?: "").ifBlank { "(无标题)" }
                    val allDay = c.getInt(2) == 1
                    val whenStr = if (allDay) "全天"
                    else SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(c.getLong(1)))
                    val loc = c.getString(3)
                    out.add("$whenStr $title${if (!loc.isNullOrBlank()) "（$loc）" else ""}")
                }
            }
            out
        }.getOrElse {
            Safe.warn("briefing.calendar", it)
            null
        }
    }

    /** 昨日应用使用 Top5；null = 没权限。 */
    private fun readYesterdayUsage(ctx: Context, now: Long): List<String>? {
        val appOps = ctx.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return null
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), ctx.packageName)
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), ctx.packageName)
        }
        if (mode != AppOpsManager.MODE_ALLOWED) return null
        return runCatching {
            val usm = ctx.getSystemService(Context.USAGE_STATS_SERVICE) as? android.app.usage.UsageStatsManager
                ?: return null
            val cal = Calendar.getInstance().apply {
                timeInMillis = now
                set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            }
            val todayStart = cal.timeInMillis
            val yesterdayStart = todayStart - 86400_000L
            val stats = usm.queryUsageStats(android.app.usage.UsageStatsManager.INTERVAL_DAILY, yesterdayStart, todayStart)
                ?: return emptyList()
            val agg = HashMap<String, Long>()
            stats.forEach { s ->
                if (s.totalTimeInForeground > 0) agg[s.packageName] = (agg[s.packageName] ?: 0L) + s.totalTimeInForeground
            }
            val pm = ctx.packageManager
            agg.entries.sortedByDescending { it.value }.take(5).map { (pkg, ms) ->
                val name = safe("briefing.label:$pkg", pkg) {
                    pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
                }
                "$name ${ms / 60_000L} 分钟"
            }
        }.getOrElse {
            Safe.warn("briefing.usage", it)
            null
        }
    }

    private fun notify(ctx: Context, summary: String) {
        safe("briefing.notify", Unit) {
            val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
            val ch = "jishu_briefing"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm.getNotificationChannel(ch) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(ch, "每日简报", NotificationManager.IMPORTANCE_DEFAULT)
                )
            }
            val open = PendingIntent.getActivity(
                ctx, "briefing_noti".hashCode(),
                Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val b = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(ctx, ch)
            else @Suppress("DEPRECATION") Notification.Builder(ctx)
            nm.notify(
                "briefing".hashCode(),
                b.setContentTitle("今日简报")
                    .setContentText(summary)
                    .setSmallIcon(android.R.drawable.stat_notify_chat)
                    .setAutoCancel(true)
                    .setContentIntent(open)
                    .build(),
            )
        }
    }
}