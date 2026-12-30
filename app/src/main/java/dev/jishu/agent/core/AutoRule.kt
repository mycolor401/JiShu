package dev.jishu.agent.core

import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.UUID

/**
 * 场景自动化规则：触发器 → 动作。
 *
 * 第一版两种触发（定时 / 通知到达）、两种动作（跑脚本 / 跑命令）。
 * 数据与判断逻辑放 core（可 JVM 单测），闹钟与执行在 runtime.RuleEngine。
 *
 * 打扰与失控控制：
 *  - 默认停用，显式开启才生效；
 *  - 冷却时间（分钟）：同一规则两次触发至少间隔这么久，通知刷屏不会连跑脚本；
 *  - 通知触发必须至少给一个条件（包名/关键词），不允许「所有通知都触发」。
 */
data class AutoRule(
    val id: String = UUID.randomUUID().toString().replace("-", "").take(8),
    val name: String = "新规则",
    /** schedule = 每天定点；notify = 通知到达且匹配 */
    val trigger: String = "schedule",
    /** trigger=schedule：每天 HH:mm */
    val time: String = "08:00",
    /** trigger=notify：包名或应用名包含（忽略大小写），空 = 不限 */
    val pkgFilter: String = "",
    /** trigger=notify：标题或正文包含（忽略大小写），空 = 不限 */
    val keyword: String = "",
    /** script = 跑脚本库里的脚本（target=脚本名）；command = 跑 shell（target=命令） */
    val action: String = "script",
    val target: String = "",
    val root: Boolean = false,
    val enabled: Boolean = false,
    val cooldownMin: Int = 10,
    val lastRun: Long = 0L,
) {
    /** 列表行的一句话描述 */
    fun describe(): String {
        val t = when (trigger) {
            "notify" -> "通知" + listOf(
                pkgFilter.takeIf { it.isNotBlank() }?.let { "来自「$it」" },
                keyword.takeIf { it.isNotBlank() }?.let { "含「$it」" },
            ).filterNotNull().joinToString("且").ifBlank { "（无条件）" }
            else -> "每天 $time"
        }
        val a = when (action) {
            "command" -> "跑命令"
            else -> "跑脚本「$target」"
        }
        return "$t → $a"
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("name", name); put("trigger", trigger)
        put("time", time); put("pkgFilter", pkgFilter); put("keyword", keyword)
        put("action", action); put("target", target); put("root", root)
        put("enabled", enabled); put("cooldownMin", cooldownMin); put("lastRun", lastRun)
    }

    companion object {
        fun fromJson(o: JSONObject) = AutoRule(
            id = o.optString("id").ifBlank { UUID.randomUUID().toString().take(8) },
            name = o.optString("name", "新规则"),
            trigger = o.optString("trigger", "schedule"),
            time = o.optString("time", "08:00"),
            pkgFilter = o.optString("pkgFilter"),
            keyword = o.optString("keyword"),
            action = o.optString("action", "script"),
            target = o.optString("target"),
            root = o.optBoolean("root", false),
            enabled = o.optBoolean("enabled", false),
            cooldownMin = o.optInt("cooldownMin", 10).coerceAtLeast(0),
            lastRun = o.optLong("lastRun", 0L),
        )

        fun listFromJson(raw: String): List<AutoRule> = runCatching {
            val arr = JSONArray(raw.ifBlank { "[]" })
            (0 until arr.length()).mapNotNull {
                runCatching { fromJson(arr.getJSONObject(it)) }.getOrNull()
            }
        }.getOrDefault(emptyList())

        fun listToJson(list: List<AutoRule>): String {
            val arr = JSONArray()
            list.forEach { arr.put(it.toJson()) }
            return arr.toString()
        }
    }
}

/**
 * 通知是否命中规则（纯函数）。
 * 两个条件都为空时一律不命中：无条件全量触发几乎必然是误配置，
 * 而且脚本动作本身会产生通知，空条件容易自激。
 */
fun ruleMatchesNotification(
    r: AutoRule,
    pkg: String,
    app: String,
    title: String,
    text: String,
): Boolean {
    if (r.trigger != "notify" || !r.enabled) return false
    if (r.pkgFilter.isBlank() && r.keyword.isBlank()) return false
    val pkgOk = r.pkgFilter.isBlank() ||
        pkg.contains(r.pkgFilter.trim(), ignoreCase = true) ||
        app.contains(r.pkgFilter.trim(), ignoreCase = true)
    val kw = r.keyword.trim()
    val kwOk = kw.isBlank() || title.contains(kw, ignoreCase = true) || text.contains(kw, ignoreCase = true)
    return pkgOk && kwOk
}

/** 冷却是否已过（纯函数）。cooldownMin=0 表示不限制。 */
fun ruleCooldownPassed(r: AutoRule, now: Long): Boolean =
    r.cooldownMin <= 0 || now - r.lastRun >= r.cooldownMin * 60_000L

/**
 * 每天 HH:mm 的下一次触发时刻（纯函数，与 Scheduler.nextTriggerAt 同一口径：
 * 已过今天的点就排明天；非法时刻退回 08:00）。
 */
fun nextDailyAt(time: String, now: Long): Long {
    // 越界值（99:99）必须整体退回默认，不能 coerce 成 23:59——
    // 那会把「填错了」静默变成「每天深夜跑」，比报错更糟
    val h = time.substringBefore(':').toIntOrNull()?.takeIf { it in 0..23 } ?: 8
    val m = time.substringAfter(':', "0").toIntOrNull()?.takeIf { it in 0..59 } ?: 0
    val cal = Calendar.getInstance().apply {
        timeInMillis = now
        set(Calendar.HOUR_OF_DAY, h)
        set(Calendar.MINUTE, m)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }
    if (cal.timeInMillis <= now + 1000) cal.add(Calendar.DAY_OF_YEAR, 1)
    return cal.timeInMillis
}