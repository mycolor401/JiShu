package dev.jishu.agent.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.jishu.agent.core.ApprovalDecision
import dev.jishu.agent.core.RunCard
import dev.jishu.agent.core.RunCenter
import dev.jishu.agent.core.RunKind
import dev.jishu.agent.store.SessionMeta
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 中枢页的卡片组件（按 [RunCard.kind] 分派渲染）。
 *
 * 原则：卡片只读 RunCard 与 AppState 的公开动作，不直接碰队列 / 引擎内部；
 * 倒计时与已用时由 HubScreen 的秒针 tick 驱动重算，卡片本身无状态。
 */

/** 分段标题：左标题 + 右计数 */
@Composable
fun HubSectionHeader(title: String, badge: String, color: Color) {
    Row(
        Modifier.fillMaxWidth().padding(top = 4.dp, start = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, color = TextMain, fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        Text(badge, color = color, fontSize = 11.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
fun HubRunCard(card: RunCard, app: AppState, now: Long) {
    when (card.kind) {
        RunKind.APPROVAL -> ApprovalHubCard(card, app)
        RunKind.ASK -> AskHubCard(card, app)
        RunKind.TEAM_REVIEW -> TeamReviewHubCard(card, app)
        RunKind.TEAM_FAILED -> TeamFailedHubCard(card, app)
        RunKind.TURN_RUNNING -> TurnRunningHubCard(card, app, now)
        RunKind.TEAM_RUNNING -> TeamRunningHubCard(card, app, now)
        RunKind.TURN_DONE -> TurnDoneHubCard(card, app)
        RunKind.TEAM_DONE -> TeamDoneHubCard(card, app)
    }
}

/** 审批卡：允许 / 总是允许（可授权粒度时出现）/ 拒绝，按 token 定向处置 */
@Composable
private fun ApprovalHubCard(card: RunCard, app: AppState) {
    JCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            JChip("审批", Danger, DangerSoft)
            Spacer(Modifier.width(8.dp))
            Text(
                card.title,
                color = TextMain,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (card.remainSec > 0) {
                Text(
                    "${card.remainSec}s",
                    color = if (card.remainSec <= 15) Danger else TextDim,
                    fontSize = 11.sp,
                    modifier = Modifier.padding(start = 6.dp),
                )
            }
        }
        Text(
            card.payload.ifBlank { card.subtitle },
            color = TextSub,
            fontSize = 12.sp,
            fontFamily = FontFamily.Monospace,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (card.source.isNotBlank()) {
            Text(
                "来自 ${card.source} · 点此打开会话",
                color = AccentDeep,
                fontSize = 11.sp,
                modifier = Modifier.clickable { app.openSessionFromHub(card.sessionId) },
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            JButton("允许", small = true, kind = JBtn.Primary, modifier = Modifier.weight(1f)) {
                app.answerApproval(ApprovalDecision.ALLOW_ONCE, card.token)
            }
            if (card.canAlways) {
                JButton("总是允许", small = true, kind = JBtn.Secondary, modifier = Modifier.weight(1f)) {
                    app.answerApproval(ApprovalDecision.ALLOW_ALWAYS, card.token)
                }
            }
            JButton("拒绝", small = true, kind = JBtn.Danger, modifier = Modifier.weight(1f)) {
                app.answerApproval(ApprovalDecision.DENY, card.token)
            }
        }
    }
}

/** 提问卡：中枢不内联回答（AskBus 是单槽），只负责把人带到对应会话的 AskCard */
@Composable
private fun AskHubCard(card: RunCard, app: AppState) {
    JCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            JChip("提问", Warn, WarnSoft)
            Spacer(Modifier.width(8.dp))
            Text("机枢想问你", color = TextMain, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            if (card.remainSec > 0) {
                Text("${card.remainSec}s", color = if (card.remainSec <= 15) Danger else TextDim, fontSize = 11.sp)
            }
        }
        Text(
            card.payload.ifBlank { card.subtitle },
            color = TextSub,
            fontSize = 12.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (card.source.isNotBlank()) {
            Text("来自 ${card.source}", color = TextDim, fontSize = 11.sp)
        }
        Row(Modifier.fillMaxWidth()) {
            JButton("去回答", small = true, kind = JBtn.Primary) {
                app.openSessionFromHub(card.sessionId)
            }
        }
    }
}

@Composable
private fun TeamReviewHubCard(card: RunCard, app: AppState) {
    JCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            JChip("待审查", Warn, WarnSoft)
            Spacer(Modifier.width(8.dp))
            Text(
                card.title,
                color = TextMain,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
        Text(card.subtitle, color = TextSub, fontSize = 12.sp)
        if (card.payload.isNotBlank()) {
            Text(
                card.payload.replace(Regex("\\s+"), " ").trim(),
                color = TextDim,
                fontSize = 11.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            JButton("审查", small = true, kind = JBtn.Primary, modifier = Modifier.weight(1f)) {
                app.openTeamBoard(card.taskId)
            }
            JButton("打回", small = true, kind = JBtn.Secondary, modifier = Modifier.weight(1f)) {
                app.reworkTeamTask(card.taskId)
            }
        }
    }
}

@Composable
private fun TeamFailedHubCard(card: RunCard, app: AppState) {
    JCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            JChip("失败", Danger, DangerSoft)
            Spacer(Modifier.width(8.dp))
            Text(
                card.title,
                color = TextMain,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
        Text(card.subtitle, color = TextSub, fontSize = 12.sp)
        if (card.payload.isNotBlank()) {
            Text(
                card.payload,
                color = TextDim,
                fontSize = 11.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            JButton("重试", small = true, kind = JBtn.Primary, modifier = Modifier.weight(1f)) {
                app.reworkTeamTask(card.taskId)
            }
            JButton("查看", small = true, kind = JBtn.Ghost, modifier = Modifier.weight(1f)) {
                app.openTeamBoard(card.taskId)
            }
        }
    }
}

@Composable
private fun TurnRunningHubCard(card: RunCard, app: AppState, now: Long) {
    val elapsed = if (card.startedAt > 0L) RunCenter.formatElapsed(now - card.startedAt) else ""
    JCard(onClick = { app.openSessionFromHub(card.sessionId) }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            JChip("运行中", AccentDeep, AccentSoft)
            Spacer(Modifier.width(8.dp))
            Text(
                card.title,
                color = TextMain,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (elapsed.isNotBlank()) {
                Text("已用 $elapsed", color = TextDim, fontSize = 11.sp)
            }
        }
        Text(
            card.subtitle,
            color = TextSub,
            fontSize = 12.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        val prog = card.progress
        if (prog != null) {
            LinearProgressIndicator(
                progress = prog,
                modifier = Modifier.fillMaxWidth().height(4.dp),
                color = Accent,
                trackColor = CardAlt,
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (card.progressText.isNotBlank()) {
                Text(card.progressText, color = AccentDeep, fontSize = 11.sp, modifier = Modifier.weight(1f))
            } else {
                Spacer(Modifier.weight(1f))
            }
            Text("点开查看", color = TextDim, fontSize = 11.sp)
        }
    }
}

@Composable
private fun TeamRunningHubCard(card: RunCard, app: AppState, now: Long) {
    val elapsed = if (card.startedAt > 0L) RunCenter.formatElapsed(now - card.startedAt) else ""
    JCard(onClick = { app.openTeamBoard(card.taskId) }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            JChip("团队", AccentDeep, AccentSoft)
            Spacer(Modifier.width(8.dp))
            Text(
                card.title,
                color = TextMain,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (elapsed.isNotBlank()) {
                Text("已用 $elapsed", color = TextDim, fontSize = 11.sp)
            }
        }
        Text(card.subtitle, color = TextSub, fontSize = 12.sp)
    }
}

@Composable
private fun TurnDoneHubCard(card: RunCard, app: AppState) {
    val (chipText, chipFg, chipBg) = when {
        card.ok -> Triple("完成", AccentDeep, AccentSoft)
        card.stopped -> Triple("已停止", TextSub, CardAlt)
        else -> Triple("出错", Danger, DangerSoft)
    }
    JCard(onClick = { app.openSessionFromHub(card.sessionId) }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            JChip(chipText, chipFg, chipBg)
            Spacer(Modifier.width(8.dp))
            Text(
                card.title,
                color = TextMain,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            val tm = hhmm(card.updatedAt)
            if (tm.isNotBlank()) Text(tm, color = TextDim, fontSize = 11.sp)
        }
        if (card.subtitle.isNotBlank()) {
            Text(
                card.subtitle,
                color = TextSub,
                fontSize = 12.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (card.durationMs > 0L) {
            Text("用时 ${RunCenter.formatElapsed(card.durationMs)}", color = TextDim, fontSize = 11.sp)
        }
    }
}

@Composable
private fun TeamDoneHubCard(card: RunCard, app: AppState) {
    val fg = if (card.ok) AccentDeep else TextSub
    val bg = if (card.ok) AccentSoft else CardAlt
    JCard(onClick = { app.openTeamBoard(card.taskId) }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            JChip(if (card.ok) "已合并" else "已停止", fg, bg)
            Spacer(Modifier.width(8.dp))
            Text(
                card.title,
                color = TextMain,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            val tm = hhmm(card.updatedAt)
            if (tm.isNotBlank()) Text(tm, color = TextDim, fontSize = 11.sp)
        }
        Text(card.subtitle, color = TextSub, fontSize = 12.sp)
    }
}

/** 空状态「开始」卡：仿输入框文案，点主体一键开新对话 */
@Composable
fun HubStartCard(app: AppState) {
    JCard(onClick = { app.newSession(); app.shell.navIntent = NavIntent(Screen.Home) }) {
        Text("问点什么，或把活交给机枢…", color = TextSub, fontSize = 14.sp)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            JChip("新建对话", AccentDeep, AccentSoft, onClick = { app.newSession(); app.shell.navIntent = NavIntent(Screen.Home) })
            JChip("新建团队", AccentDeep, AccentSoft, onClick = { app.openTeamBoard() })
            JChip("定时任务", TextSub, CardAlt, onClick = {
                app.shell.settingsOpen = "auto"
                app.shell.navIntent = NavIntent(Screen.Settings)
            })
        }
    }
}

/** 置顶会话横向 chips：点一下进入对应会话 */
@Composable
fun PinnedSessionsRow(app: AppState, pinned: List<SessionMeta>) {
    JCard {
        JCardTitle("置顶会话") {
            Text("${pinned.size} 个", color = TextDim, fontSize = 11.sp)
        }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            pinned.forEach { m ->
                JChip(
                    m.title.ifBlank { "未命名会话" },
                    AccentDeep,
                    AccentSoft,
                    onClick = { app.openSessionFromHub(m.id) },
                )
            }
        }
    }
}

private fun hhmm(ts: Long): String =
    if (ts <= 0L) "" else SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ts))
