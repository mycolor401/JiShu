package dev.jishu.agent.core

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import dev.jishu.agent.MainActivity
import dev.jishu.agent.store.TeamTask

/**
 * 系统通知出口：双渠道（需要你 HIGH / 完成 DEFAULT）+ 深链 + 锁屏隐私文案。
 *
 * 只负责「怎么发、怎么撤」，不发不发、发什么文案由调用方按 [NotifyPolicy] 决定。
 * 所有系统调用包在 runCatching 里：渠道被用户关闭、权限被收回、厂商 ROM 限制
 * 都只能让通知静默失败，绝不能把回合收尾/审批流程炸掉。
 */
object AgentNotifier {

    /** 点击通知后交给 MainActivity 的深链参数 */
    const val EXTRA_OPEN_SESSION = "open_session"
    const val EXTRA_OPEN_TEAM = "open_team"

    private const val SMALL_ICON = android.R.drawable.stat_notify_chat

    /** 创建（或补齐）两个通知渠道；启动时与每次发送前都会调用，幂等。 */
    fun ensureChannels(ctx: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        runCatching {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (nm.getNotificationChannel(NotifyPolicy.CHANNEL_NEEDS_YOU) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        NotifyPolicy.CHANNEL_NEEDS_YOU,
                        "机枢 · 需要你处理",
                        NotificationManager.IMPORTANCE_HIGH,
                    ).apply {
                        description = "审批、提问、团队任务待审查时提醒"
                        lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                        enableVibration(true)
                    }
                )
            }
            if (nm.getNotificationChannel(NotifyPolicy.CHANNEL_DONE) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        NotifyPolicy.CHANNEL_DONE,
                        "机枢 · 任务完成",
                        NotificationManager.IMPORTANCE_DEFAULT,
                    ).apply {
                        description = "后台回合结束、团队任务失败提醒"
                        lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                    }
                )
            }
        }
    }

    fun notifyApproval(
        ctx: Context,
        token: Long,
        toolLabel: String,
        risk: Risk,
        argsPreview: String,
        sessionId: Long,
        sessionTitle: String,
        remainSec: Int,
    ) {
        send(
            ctx = ctx,
            tag = NotifyPolicy.approvalTag(token),
            channel = NotifyPolicy.CHANNEL_NEEDS_YOU,
            title = NotifyPolicy.approvalTitle(toolLabel),
            body = NotifyPolicy.approvalBody(sessionTitle, argsPreview, remainSec),
            sessionId = sessionId,
        )
    }

    fun cancelApproval(ctx: Context, token: Long) {
        cancel(ctx, NotifyPolicy.approvalTag(token))
    }

    fun notifyAsk(
        ctx: Context,
        id: Long,
        prompt: String,
        sessionId: Long,
        sessionTitle: String,
        remainSec: Int,
    ) {
        send(
            ctx = ctx,
            tag = NotifyPolicy.askTag(id),
            channel = NotifyPolicy.CHANNEL_NEEDS_YOU,
            title = NotifyPolicy.askTitle(),
            body = NotifyPolicy.askBody(sessionTitle, prompt, remainSec),
            sessionId = sessionId,
        )
    }

    fun cancelAsk(ctx: Context, id: Long) {
        cancel(ctx, NotifyPolicy.askTag(id))
    }

    fun notifyTurnDone(
        ctx: Context,
        sid: Long,
        sessionTitle: String,
        ok: Boolean,
        summary: String,
        startedAt: Long,
    ) {
        send(
            ctx = ctx,
            tag = NotifyPolicy.turnTag(sid, startedAt),
            channel = NotifyPolicy.CHANNEL_DONE,
            title = NotifyPolicy.turnTitle(ok),
            body = NotifyPolicy.turnBody(sessionTitle, ok, summary),
            sessionId = sid,
        )
    }

    fun notifyTeamReview(ctx: Context, taskId: String, title: String, projectName: String) {
        send(
            ctx = ctx,
            tag = NotifyPolicy.teamTag(taskId, TeamTask.STATUS_REVIEWED),
            channel = NotifyPolicy.CHANNEL_NEEDS_YOU,
            title = NotifyPolicy.teamReviewTitle(title),
            body = NotifyPolicy.teamReviewBody(projectName),
            teamId = taskId,
        )
    }

    fun notifyTeamFailed(ctx: Context, taskId: String, title: String, projectName: String, result: String) {
        send(
            ctx = ctx,
            tag = NotifyPolicy.teamTag(taskId, TeamTask.STATUS_FAILED),
            channel = NotifyPolicy.CHANNEL_DONE,
            title = NotifyPolicy.teamFailedTitle(title),
            body = NotifyPolicy.teamFailedBody(projectName, result),
            teamId = taskId,
        )
    }

    fun cancelTeam(ctx: Context, taskId: String, status: String) {
        cancel(ctx, NotifyPolicy.teamTag(taskId, status))
    }

    private fun cancel(ctx: Context, tag: String) {
        runCatching {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            nm.cancel(tag, tag.hashCode())
        }
    }

    private fun send(
        ctx: Context,
        tag: String,
        channel: String,
        title: String,
        body: String,
        sessionId: Long = 0L,
        teamId: String = "",
    ) {
        runCatching {
            ensureChannels(ctx)
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val intent = Intent(ctx, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                if (sessionId > 0L) putExtra(EXTRA_OPEN_SESSION, sessionId)
                if (teamId.isNotBlank()) putExtra(EXTRA_OPEN_TEAM, teamId)
            }
            val pi = PendingIntent.getActivity(
                ctx,
                tag.hashCode(),
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val pub = build(
                ctx, channel, "机枢", NotifyPolicy.publicText(channel), pi,
                vis = Notification.VISIBILITY_PUBLIC,
            )
            val n = build(
                ctx, channel, title, body, pi,
                vis = Notification.VISIBILITY_PRIVATE,
                publicVersion = pub,
            )
            nm.notify(tag, tag.hashCode(), n)
        }
    }

    private fun build(
        ctx: Context,
        channel: String,
        title: String,
        text: String,
        pi: PendingIntent,
        vis: Int,
        publicVersion: Notification? = null,
    ): Notification {
        val b = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(ctx, channel)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(ctx)
        }
        b.setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setSmallIcon(SMALL_ICON)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .setVisibility(vis)
            .setShowWhen(true)
        if (publicVersion != null) b.setPublicVersion(publicVersion)
        return b.build()
    }
}
