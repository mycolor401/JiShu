package dev.jishu.agent.tools

import android.Manifest
import android.app.AppOpsManager
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import dev.jishu.agent.core.Risk
import dev.jishu.agent.core.ToolRuntime
import dev.jishu.agent.core.ToolSpec
import dev.jishu.agent.core.safe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * 日历日程查询（context_calendar）。
 * 让模型能回答"我今天/接下来有什么安排"，帮用户排期、避冲突、设提醒锚点。
 * READ_CALENDAR 是 dangerous 权限，需用户在系统设置里授予；未授予时给出明确引导，不静默返回空。
 */
class CalendarTool(private val ctx: Context) : Tool {

    override val spec = ToolSpec(
        name = "context_calendar",
        description = """查询本机日历：未来若干天的日程（标题、起止时间、地点、是否全天）。
用途：回答"我今天/接下来有什么安排"、安排提醒、避开冲突时段。需已授予日历读取权限。""",
        schema = objectSchema(
            props = mapOf(
                "days" to prop("integer", "查未来几天，默认 7，最大 30"),
                "max_events" to prop("integer", "最多返回几条，默认 30"),
            ),
            required = listOf(),
        ),
        risk = Risk.LOW,
    )

    override suspend fun run(args: JSONObject, rt: ToolRuntime): String = withContext(Dispatchers.IO) {
        if (ctx.checkSelfPermission(Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) {
            return@withContext "没有日历读取权限（READ_CALENDAR）。请到 设置→应用→机枢→权限，允许「日历」，然后再试。"
        }
        val days = args.optInt("days", 7).coerceIn(1, 30)
        val maxEvents = args.optInt("max_events", 30).coerceIn(1, 200)
        val now = System.currentTimeMillis()
        val end = now + days * 86400_000L
        val proj = arrayOf(
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
            CalendarContract.Instances.ALL_DAY,
            CalendarContract.Instances.EVENT_LOCATION,
        )
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon()
            .appendPath(now.toString()).appendPath(end.toString()).build()
        val items = ArrayList<String>()
        try {
            ctx.contentResolver.query(uri, proj, null, null, CalendarContract.Instances.BEGIN + " ASC")?.use { c ->
                var n = 0
                while (c.moveToNext() && n < maxEvents) {
                    n++
                    val title = (c.getString(0) ?: "").ifBlank { "(无标题)" }
                    val begin = c.getLong(1)
                    val endT = c.getLong(2)
                    val allDay = c.getInt(3) == 1
                    val loc = c.getString(4)
                    val whenStr = if (allDay) "全天 " + fmtDate(begin)
                        else fmtDateTime(begin) + " ~ " + fmtTime(endT)
                    val line = StringBuilder().append("• ").append(title).append(" | ").append(whenStr)
                    if (!loc.isNullOrBlank()) line.append(" | 地点: ").append(loc)
                    items.add(line.toString())
                }
            }
        } catch (e: Exception) {
            return@withContext "查询日历失败：${e.message ?: "未知错误"}"
        }
        if (items.isEmpty()) return@withContext "未来 $days 天没有日程安排。"
        return@withContext "未来 $days 天共 ${items.size} 条日程：\n" + items.joinToString("\n")
    }

    private fun fmtDate(ms: Long) =
        java.text.SimpleDateFormat("M月d日 E", java.util.Locale.CHINA).format(java.util.Date(ms))

    private fun fmtDateTime(ms: Long) =
        java.text.SimpleDateFormat("M月d日 HH:mm", java.util.Locale.CHINA).format(java.util.Date(ms))

    private fun fmtTime(ms: Long) =
        java.text.SimpleDateFormat("HH:mm", java.util.Locale.CHINA).format(java.util.Date(ms))
}

/**
 * 应用使用统计（context_usage）。
 * PACKAGE_USAGE_STATS 是特殊权限，用户在 设置→安全→有权查看使用情况 里手动授予；
 * 未授予时给出引导，不静默返回空。
 */
class UsageStatsTool(private val ctx: Context) : Tool {

    override val spec = ToolSpec(
        name = "context_usage",
        description = """查询本机应用使用统计：最近几天各应用前台使用时长排行。
用途：回答"我今天刷了多久手机""哪个应用用得最多"、做数字健康回顾。需已授予「有权查看使用情况」。""",
        schema = objectSchema(
            props = mapOf(
                "days" to prop("integer", "统计最近几天，默认 1（今天），最大 7"),
                "top" to prop("integer", "最多返回几个应用，默认 15"),
            ),
            required = listOf(),
        ),
        risk = Risk.LOW,
    )

    override suspend fun run(args: JSONObject, rt: ToolRuntime): String = withContext(Dispatchers.IO) {
        val usm = ctx.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
            ?: return@withContext "设备不支持使用情况统计。"
        if (!hasUsagePermission()) {
            return@withContext "没有「有权查看使用情况」权限。请到 设置→安全→有权查看使用情况（或 设置→应用→特殊权限），为机枢开启，然后再试。"
        }
        val days = args.optInt("days", 1).coerceIn(1, 7)
        val top = args.optInt("top", 15).coerceIn(1, 50)
        val cal = java.util.Calendar.getInstance().apply {
            set(java.util.Calendar.HOUR_OF_DAY, 0)
            set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0)
            set(java.util.Calendar.MILLISECOND, 0)
            add(java.util.Calendar.DAY_OF_YEAR, -(days - 1))
        }
        val start = cal.timeInMillis
        val end = System.currentTimeMillis()
        val pm = ctx.packageManager
        val agg = HashMap<String, Long>()
        try {
            val stats = usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, start, end)
                ?: return@withContext "查询不到使用统计（可能刚授权数据未积累，或该 ROM 限制）。"
            for (s in stats) {
                if (s.totalTimeInForeground > 0) {
                    agg[s.packageName] = (agg[s.packageName] ?: 0L) + s.totalTimeInForeground
                }
            }
        } catch (e: Exception) {
            return@withContext "查询使用统计失败：${e.message ?: "未知错误"}"
        }
        if (agg.isEmpty()) return@withContext "最近 $days 天没有应用使用记录。"
        val sorted = agg.entries.sortedByDescending { it.value }.take(top)
        val total = agg.values.sum()
        val sb = StringBuilder()
        sb.append("最近 $days 天前台使用合计约 ").append(fmtDur(total)).append("，Top ${sorted.size}：\n")
        for ((pkg, ms) in sorted) {
            val name = safe("usage.label:$pkg", pkg) {
                pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
            }
            val pct = if (total > 0) (ms * 100 / total).toInt() else 0
            sb.append("• ").append(name).append("（$pkg） ").append(fmtDur(ms)).append("  ").append(pct).append("%\n")
        }
        return@withContext sb.toString().trimEnd()
    }

    private fun hasUsagePermission(): Boolean {
        val appOps = ctx.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return false
        val mode = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                android.os.Process.myUid(), ctx.packageName,
            )
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                android.os.Process.myUid(), ctx.packageName,
            )
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    private fun fmtDur(ms: Long): String {
        val min = ms / 60000
        val h = min / 60
        val m = min % 60
        return when {
            h > 0 -> "${h}小时${m}分"
            m > 0 -> "${m}分钟"
            else -> "<1分钟"
        }
    }
}
