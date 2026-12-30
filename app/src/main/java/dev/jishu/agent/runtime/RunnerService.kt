package dev.jishu.agent.runtime

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import dev.jishu.agent.MainActivity
import dev.jishu.agent.core.Prefs

/**
 * 长任务保活。
 *
 * 手机上的长任务（跑一个几十秒的脚本、批量操作界面、等待模型多轮工具调用）
 * 最大的敌人不是代码，是系统：切到后台、锁屏、Doze 都会把进程收走。
 * 挂一个前台服务 + 一把短的 partial wakelock，能让任务跑完再走。
 *
 * 只在「有任务在跑」时启动，任务结束就 stop —— 不做常驻，避免耗电和被用户清理。
 */
class RunnerService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null

    /**
     * wakelock 续期：acquire 带 30 分钟超时只拿一次的话，超过 30 分钟的长任务
     * 后半程就裸奔了。服务活着就说明还有活（任务结束会 stop），到期前续上；
     * onDestroy 摘掉回调并释放，不会留尾巴。
     */
    private val renewHandler = Handler(Looper.getMainLooper())
    private val renewWakeLock = object : Runnable {
        override fun run() {
            runCatching { wakeLock?.acquire(WAKELOCK_MS) }
            renewHandler.postDelayed(this, WAKELOCK_RENEW_MS)
        }
    }

    /** 正在执行的定时任务数；归零且没人要求保活时才停服务 */
    private val pendingSchedules = java.util.concurrent.atomic.AtomicInteger(0)
    @Volatile
    private var keepAlive = false

    /**
     * 通知栏同步「机枢正在干什么」。
     *
     * 为什么让前台服务也监听：悬浮胶囊要「悬浮窗」权限，没授权的用户就彻底看不到进度了。
     * 通知本来就在（前台服务必须有），把最新状态刷到它上面是零成本的兜底：
     * 下拉通知栏能看到当前工具、第几轮、生成到第几秒。
     */
    private val notifier = object : dev.jishu.agent.core.CapsuleBus.Listener {
        // 上一次真正发出去的标题/正文：notify() 是跨进程调用，
        // 文案没变还每秒调一次纯属浪费（状态回调一秒可能来好几次）。
        private var lastHead = ""
        private var lastBody = ""

        override fun onState(s: dev.jishu.agent.core.CapsuleBus.State) {
            if (!active) return
            if (!s.active) {
                // 回合结束：没有定时任务在跑就回到「保持运行」的静态文案
                if (pendingSchedules.get() <= 0) {
                    val h = "机枢正在执行任务"
                    val b = "长任务期间保持运行，锁屏或切后台都不会被中断"
                    if (h != lastHead || b != lastBody) {
                        lastHead = h
                        lastBody = b
                        updateNotification(h, b)
                    }
                }
                return
            }
            val sec = ((System.currentTimeMillis() - s.startedAt) / 1000).coerceAtLeast(0)
            val head = if (s.progress in 0f..1f) {
                "${s.title} · ${(s.progress * 100).toInt()}%"
            } else s.title
            val body = "${s.detail}${if (s.detail.isBlank()) "" else " · "}已用 ${sec}s"
            if (head == lastHead && body == lastBody) return
            lastHead = head
            lastBody = body
            updateNotification(head, body)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        active = true
        instance = this
        ensureChannel()
        val text = "长任务期间保持运行，锁屏或切后台都不会被系统中断"
        runCatching { startForeground(NOTI_ID, buildNotification("机枢正在执行任务", text)) }
        // 通知栏同步进度：没给悬浮窗权限的用户，靠这条也能看到当前在哪一步
        dev.jishu.agent.core.CapsuleBus.addListener(notifier)
        runCatching {
            val pm = getSystemService(PowerManager::class.java)
            wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "jishu:run")?.apply {
                setReferenceCounted(false)
                acquire(WAKELOCK_MS)
            }
        }
        renewHandler.postDelayed(renewWakeLock, WAKELOCK_RENEW_MS)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // intent 为 null = 进程被杀后系统 sticky 重启：原来的任务/线程都随进程没了，
        // 这里没有任何活可保，立刻自停，别挂着通知和 wakelock 当僵尸。
        if (intent == null) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        val text = intent.getStringExtra("text")?.takeIf { it.isNotBlank() }
        if (text != null) updateNotification("机枢正在执行任务", text)

        // 定时任务也走这里：广播只有 10 秒预算，命令稍长就会被系统掐断，
        // 前台服务能跑完整条命令，顺便避免「后台启动服务」的限制。
        if (intent?.action == ACTION_RUN_SCHEDULE) {
            intent.getStringExtra(EXTRA_SCHEDULE_ID)?.let {
                pendingSchedules.incrementAndGet()
                runScheduleAsync(it)
            }
        } else if (intent?.action == ACTION_RUN_RULE) {
            intent.getStringExtra(RuleEngine.EXTRA_RULE_ID)?.let {
                pendingSchedules.incrementAndGet()
                runGenericAsync("自动化规则") { RuleEngine.fire(applicationContext, it) }
            }
        } else if (intent?.action == ACTION_BRIEFING) {
            pendingSchedules.incrementAndGet()
            runGenericAsync("每日简报") { BriefingRunner.generate(applicationContext, notifyUser = true) }
        } else if (intent.action == null) {
            // 没有 action 的启动 = 外部要求保活（智能体正在跑长任务）；
            // 未知 action 不算保活请求，别把闩锁误打开
            keepAlive = true
        }
        // 不 sticky：被杀后重启也恢复不了已死的任务，只会留僵尸服务
        return START_NOT_STICKY
    }

    private fun updateNotification(title: String, text: String) {
        runCatching {
            getSystemService(NotificationManager::class.java)
                ?.notify(NOTI_ID, buildNotification(title, text))
        }
    }

    /** 在服务进程内跑一条定时任务；无论成败都要 stopSelf，别留下常驻通知。 */
    private fun runScheduleAsync(id: String) {
        Thread {
            val app = applicationContext
            val prefs = Prefs(app)
            val s = prefs.schedules.firstOrNull { it.id == id }
            try {
                if (s != null && s.enabled && s.command.isNotBlank()) {
                    updateNotification("定时任务：${s.name}", "正在执行…")
                    ScheduleRunner.run(app, prefs, s)
                }
            } catch (t: Throwable) {
                if (s != null) {
                    runCatching { ScheduleRunner.logFile(app, s).appendText("执行异常：${t.message}\n") }
                }
            } finally {
                if (s != null) runCatching { Scheduler.apply(app, s) }
                // 只有当没有其它定时任务在跑、也没有长任务要求保活时才退出，
                // 否则会顺手把用户正在跑的长任务的前台保护一起关掉
                if (pendingSchedules.decrementAndGet() <= 0 && !keepAlive) {
                    runCatching { stopSelf() }
                }
            }
        }.apply { isDaemon = true }.start()
    }

    /**
     * 规则/简报的通用执行壳：与 runScheduleAsync 同一套计数与收尾，
     * 只是执行体换成传入的 block。计数复用 pendingSchedules——
     * 它语义是「服务里还有活在跑」，规则/简报同样需要前台保护。
     */
    private fun runGenericAsync(label: String, block: () -> Unit) {
        Thread {
            try {
                updateNotification(label, "正在执行…")
                block()
            } catch (t: Throwable) {
                dev.jishu.agent.core.Safe.warn("runner.generic:$label", t)
            } finally {
                if (pendingSchedules.decrementAndGet() <= 0 && !keepAlive) {
                    runCatching { stopSelf() }
                }
            }
        }.apply { isDaemon = true }.start()
    }

    override fun onDestroy() {
        active = false
        instance = null
        keepAlive = false
        // 摘掉通知监听，否则服务重启后会挂两份
        runCatching { dev.jishu.agent.core.CapsuleBus.removeListener(notifier) }
        renewHandler.removeCallbacks(renewWakeLock)
        runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
        wakeLock = null
        runCatching { stopForeground(true) }
        super.onDestroy()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL) != null) return
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "任务运行中", NotificationManager.IMPORTANCE_LOW).apply {
                description = "长任务保活通知"
                setShowBadge(false)
            }
        )
    }

    private fun buildNotification(title: String, text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val b = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return b.setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setOngoing(true)
            .setContentIntent(open)
            .build()
    }

    companion object {
        const val ACTION_RUN_SCHEDULE = "dev.jishu.agent.RUN_SCHEDULE"
        const val ACTION_RUN_RULE = "dev.jishu.agent.RUN_RULE"
        const val ACTION_BRIEFING = "dev.jishu.agent.RUN_BRIEFING"
        const val EXTRA_SCHEDULE_ID = "schedule_id"
        private const val CHANNEL = "jishu_run"
        private const val NOTI_ID = 1001
        private const val WAKELOCK_MS = 30L * 60 * 1000
        /** 提前 5 分钟续期，留出主线程忙时的余量 */
        private const val WAKELOCK_RENEW_MS = 25L * 60 * 1000

        @Volatile
        var active: Boolean = false
            private set

        /** 当前存活实例，用于判断「能不能停」 */
        @Volatile
        private var instance: RunnerService? = null

        /** 任务开始前调用；重复调用安全。 */
        fun start(ctx: Context, text: String = "正在执行任务…") {
            runCatching {
                val i = Intent(ctx, RunnerService::class.java).putExtra("text", text)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(i)
                else ctx.startService(i)
            }
        }

        /** 让前台服务去执行一条定时任务（受系统后台限制时由调用方兜底）。 */
        fun runSchedule(ctx: Context, id: String) {
            val i = Intent(ctx, RunnerService::class.java)
                .setAction(ACTION_RUN_SCHEDULE)
                .putExtra(EXTRA_SCHEDULE_ID, id)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(i)
            else ctx.startService(i)
        }

        /** 前台服务执行一条自动化规则。 */
        fun runRule(ctx: Context, id: String) {
            val i = Intent(ctx, RunnerService::class.java)
                .setAction(ACTION_RUN_RULE)
                .putExtra(RuleEngine.EXTRA_RULE_ID, id)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(i)
            else ctx.startService(i)
        }

        /** 前台服务生成每日简报。 */
        fun runBriefing(ctx: Context) {
            val i = Intent(ctx, RunnerService::class.java).setAction(ACTION_BRIEFING)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(i)
            else ctx.startService(i)
        }

        /**
         * 任务结束/出错都要调用，否则通知一直挂着。
         * 但如果此刻还有定时任务在服务里跑，就不能真停 —— 停了它就没有前台保护，
         * 很容易被系统在中途掐断。等它自己跑完再 stopSelf。
         */
        fun stop(ctx: Context) {
            val inst = instance
            // 先清保活闩锁再判断：还有定时任务时靠它收尾时 stopSelf，
            // 闩锁不清的话它永远以为有人保活，服务就再也停不下来。
            inst?.keepAlive = false
            if (inst != null && inst.pendingSchedules.get() > 0) return
            runCatching { ctx.stopService(Intent(ctx, RunnerService::class.java)) }
        }
    }
}
