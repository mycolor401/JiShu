package dev.jishu.agent.runtime

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import dev.jishu.agent.MainActivity
import dev.jishu.agent.core.AutoRule
import dev.jishu.agent.core.NotifyBus
import dev.jishu.agent.core.Prefs
import dev.jishu.agent.core.Safe
import dev.jishu.agent.core.nextDailyAt
import dev.jishu.agent.core.ruleCooldownPassed
import dev.jishu.agent.core.ruleMatchesNotification
import dev.jishu.agent.core.safe
import dev.jishu.agent.gui.A11yService
import dev.jishu.agent.script.A11yScriptActions
import dev.jishu.agent.script.ScriptRunner
import dev.jishu.agent.script.ScriptStore
import kotlinx.coroutines.runBlocking
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * 场景自动化引擎：定时 / 通知触发 → 跑脚本 / 跑命令。
 *
 * 复用定时任务的整套保活骨架（AlarmManager → ScheduleReceiver → RunnerService），
 * 只是 action 与 id 空间分开（"rule_" 前缀），互不干扰。
 *
 * 失控防线（都在 core 的纯函数里，有单测）：
 *  - 规则默认停用；通知触发必须带条件；
 *  - 冷却时间：fire 前先 markRuleRun 占位，同一规则在冷却期内绝不重复执行；
 *  - 脚本动作依赖无障碍服务，服务没连就记失败并通知，不静默装死。
 */
object RuleEngine {

    const val ACTION_RULE = "dev.jishu.agent.RULE"
    const val ACTION_BRIEFING = "dev.jishu.agent.BRIEFING"
    const val EXTRA_RULE_ID = "rule_id"

    /** 命令动作的硬超时，与定时任务同口径 */
    private const val TIMEOUT_SEC = 180L

    /* ---------------- 闹钟层 ---------------- */

    fun apply(ctx: Context, r: AutoRule) {
        if (!r.enabled || r.trigger != "schedule" || r.target.isBlank()) {
            cancel(ctx, r.id)
            return
        }
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        val at = nextDailyAt(r.time, System.currentTimeMillis())
        val pi = pending(ctx, r.id)
        runCatching {
            val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
            if (canExact) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        }.onFailure { primary ->
            runCatching { am.set(AlarmManager.RTC_WAKEUP, at, pi) }
                .onFailure { Safe.warn("rule.apply#${r.id}", primary) }
        }
    }

    fun cancel(ctx: Context, id: String) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        runCatching { am.cancel(pending(ctx, id)) }
    }

    /** 每日简报的闹钟（开关关就撤掉）。与规则共用 Receiver，action 区分。 */
    fun applyBriefing(ctx: Context, prefs: Prefs) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        val pi = briefingPending(ctx)
        if (!prefs.briefingEnabled) {
            runCatching { am.cancel(pi) }
            return
        }
        val at = nextDailyAt(prefs.briefingTime, System.currentTimeMillis())
        runCatching {
            val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
            if (canExact) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        }.onFailure { primary ->
            runCatching { am.set(AlarmManager.RTC_WAKEUP, at, pi) }
                .onFailure { Safe.warn("briefing.apply", primary) }
        }
    }

    /** 进 App / 开机 / 改规则后全量重挂（含简报） */
    fun rescheduleAll(ctx: Context) {
        val prefs = Prefs(ctx)
        prefs.autoRules.forEach { apply(ctx, it) }
        applyBriefing(ctx, prefs)
    }

    private fun pending(ctx: Context, id: String): PendingIntent {
        val i = Intent(ctx, ScheduleReceiver::class.java)
            .setAction(ACTION_RULE)
            .putExtra(EXTRA_RULE_ID, id)
        return PendingIntent.getBroadcast(
            ctx, ("rule_$id").hashCode(), i,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun briefingPending(ctx: Context): PendingIntent {
        val i = Intent(ctx, ScheduleReceiver::class.java).setAction(ACTION_BRIEFING)
        return PendingIntent.getBroadcast(
            ctx, "briefing".hashCode(), i,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    /* ---------------- 触发层 ---------------- */

    /**
     * 通知到达（NotifyListener 调用）。命中且冷却已过的规则异步执行。
     * 本方法必须快返回：它跑在通知回调里，不能做 IO 之外的事。
     */
    fun onNotification(ctx: Context, n: NotifyBus.N) {
        val prefs = Prefs(ctx)
        val now = System.currentTimeMillis()
        val hits = prefs.autoRules.filter {
            ruleMatchesNotification(it, n.pkg, n.app, n.title, n.text) && ruleCooldownPassed(it, now)
        }
        hits.forEach { fireAsync(ctx, it.id) }
    }

    /** 交给前台服务执行；服务起不来退线程（与 ScheduleReceiver 同一套兜底）。 */
    fun fireAsync(ctx: Context, id: String) {
        val ok = runCatching { RunnerService.runRule(ctx, id) }
            .onFailure { Safe.warn("rule.startService#$id", it) }
            .isSuccess
        if (!ok) Thread { runCatching { fire(ctx, id) } }.apply { isDaemon = true }.start()
    }

    /* ---------------- 执行层 ---------------- */

    /** 同步执行一条规则：占冷却位 → 跑动作 → 记日志 → 通知结果。 */
    fun fire(ctx: Context, id: String): String {
        val prefs = Prefs(ctx)
        val r = prefs.autoRules.firstOrNull { it.id == id } ?: return "规则不存在"
        if (!r.enabled || r.target.isBlank()) return "规则未启用或没有动作目标"
        val now = System.currentTimeMillis()
        // 冷却只约束通知触发（防刷屏连跑）；定时触发到点就该跑——
        // 否则用户 07:55 手动跑了一次，08:00 的正点闹钟会被冷却误杀
        if (r.trigger == "notify" && !ruleCooldownPassed(r, now)) return "冷却中，跳过"
        // 先占位再执行：执行期间再来触发不会重复跑
        prefs.markRuleRun(id, now)

        val out = when (r.action) {
            "command" -> execCommand(ctx, r)
            else -> execScript(ctx, r)
        }
        appendLog(ctx, r, out)
        notify(ctx, r, out)
        return out
    }

    private fun execScript(ctx: Context, r: AutoRule): String {
        val svc = A11yService.instance
            ?: return "✗ 无障碍服务未连接，脚本「${r.target}」没有执行。到能力页开启后规则会自动恢复。"
        val script = ScriptStore(ctx.filesDir).find(r.target)
            ?: return "✗ 找不到脚本「${r.target}」（可能已被删除或改名）"
        return try {
            val runner = ScriptRunner(
                actions = A11yScriptActions(svc),
                shotDir = File(ctx.cacheDir, "rule-shots"),
            )
            val result = runBlocking { runner.run(script.body) }
            runCatching {
                ScriptStore(ctx.filesDir).recordRun(
                    script.id, result.startsWith("✓"),
                    result.lines().firstOrNull() ?: "", log = result,
                )
            }
            result
        } catch (t: Throwable) {
            Safe.warn("rule.script#${r.id}", t)
            "✗ 脚本执行异常：${t.message}"
        }
    }

    private fun execCommand(ctx: Context, r: AutoRule): String {
        // 自动化规则在后台跑，没有审批兜底：真破坏性命令一律拒绝（复审补遗 12）
        if (dev.jishu.agent.core.CommandRiskPolicy.isTrulyDestructive(r.target)) {
            return "✗ 自动化规则命令被风险策略判为真破坏性，已拒绝执行（需在对话里人工批准）"
        }
        val home = File(ctx.filesDir, "home").apply { mkdirs() }
        return runCatching {
            val pb = if (r.root) ProcessBuilder("su", "-c", r.target)
            else ProcessBuilder("/system/bin/sh", "-c", r.target)
            pb.directory(home)
            pb.environment()["HOME"] = home.absolutePath
            pb.redirectErrorStream(true)
            val p = pb.start()
            val buf = StringBuilder()
            val reader = Thread {
                runCatching {
                    p.inputStream.bufferedReader().use { rd ->
                        val arr = CharArray(4096)
                        while (true) {
                            val n = rd.read(arr)
                            if (n <= 0) break
                            synchronized(buf) { buf.append(arr, 0, n) }
                        }
                    }
                }
            }.apply { isDaemon = true; start() }
            val finished = safe("rule.waitFor", false) { p.waitFor(TIMEOUT_SEC, TimeUnit.SECONDS) }
            if (!finished) runCatching { p.destroyForcibly() }
            runCatching { reader.join(1500) }
            val text = synchronized(buf) { buf.toString() }.trim().ifBlank { "（无输出）" }
            if (finished) text else "$text\n—— 超时 ${TIMEOUT_SEC}s，已强制结束"
        }.getOrElse { "启动失败：${it.message}" }
    }

    /* ---------------- 日志与通知 ---------------- */

    fun logFile(ctx: Context, r: AutoRule): File =
        File(File(ctx.filesDir, "rules").apply { mkdirs() }, "${r.id}.log")

    private fun appendLog(ctx: Context, r: AutoRule, text: String) {
        safe("rule.appendLog#${r.id}", Unit) {
            val f = logFile(ctx, r)
            if (f.isFile && f.length() > 64 * 1024) f.writeText("")
            val ts = SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
            f.appendText("[$ts] ${r.name}\n$text\n\n")
        }
    }

    private fun notify(ctx: Context, r: AutoRule, out: String) {
        safe("rule.notify#${r.id}", Unit) {
            val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
            val ch = "jishu_rule"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm.getNotificationChannel(ch) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(ch, "自动化规则", NotificationManager.IMPORTANCE_DEFAULT)
                )
            }
            val open = PendingIntent.getActivity(
                ctx, ("rule_noti_" + r.id).hashCode(),
                Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val b = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(ctx, ch)
            else @Suppress("DEPRECATION") Notification.Builder(ctx)
            val ok = !out.startsWith("✗")
            nm.notify(
                ("rule_" + r.id).hashCode(),
                b.setContentTitle("自动化：${r.name}")
                    .setContentText(out.lineSequence().firstOrNull { it.isNotBlank() }?.take(80) ?: "已执行")
                    .setSmallIcon(if (ok) android.R.drawable.stat_notify_sync else android.R.drawable.stat_notify_error)
                    .setAutoCancel(true)
                    .setContentIntent(open)
                    .build(),
            )
        }
    }
}