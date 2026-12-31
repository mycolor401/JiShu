package dev.jishu.agent.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import io.github.suqi8.coui.kmp.basic.LinearProgressIndicator
import io.github.suqi8.coui.kmp.basic.ProgressIndicatorDefaults
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.jishu.agent.core.ApprovalDecision
import dev.jishu.agent.core.RunCard
import dev.jishu.agent.core.RunCenter
import dev.jishu.agent.core.RunKind
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 中枢页的卡片组件（按 [RunCard.kind] 分派渲染）。
 *
 * COUI 重做版：大圆角卡片 + 统一「状态胶囊 → 标题 → 正文 → 操作」层级，
 * 只读 RunCard 与 AppState 的公开动作，不直接碰队列 / 引擎内部；
 * 倒计时与已用时由 HubScreen 的秒针 tick 驱动重算，卡片本身无状态。
 */

/** 分段标题：左标题 + 右计数 */
@Composable
fun HubSectionHeader(title: String, badge: String, color: Color) {
    Row(
        Modifier.fillMaxWidth().padding(top = 8.dp, start = 4.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, color = TextMain, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        if (badge.isNotBlank()) {
            Text(badge, color = color, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        }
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

/** 卡片顶部：状态胶囊（语义 kind 定色，不再手配 fg/bg）+ 右侧时间/倒计时 */
@Composable
private fun CardTopRow(chip: String, kind: JChipKind, trail: String = "", trailColor: Color = TextDim) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        JStatusChip(chip, kind)
        Spacer(Modifier.weight(1f))
        if (trail.isNotBlank()) {
            Text(trail, color = trailColor, fontSize = 11.sp, fontWeight = FontWeight.Medium)
        }
    }
}

@Composable
private fun CardHeadline(text: String, size: Int = 16) {
    Text(
        text,
        color = TextMain,
        fontSize = size.sp,
        fontWeight = FontWeight.SemiBold,
    )
}

/**
 * 审批卡：允许 / 总是允许（标注实际范围）/ 拒绝，按 token 定向处置。
 * 与弹窗同口径：摘要行 + 完整参数可展开滚动，不只给 150 字符预览就让人批。
 */
@Composable
private fun ApprovalHubCard(card: RunCard, app: AppState) {
    var fullOpen by remember(card.token) { mutableStateOf(false) }
    val trail = when {
        card.queued -> "排队中，轮到再计时"
        card.paused -> "查看中，不会自动拒绝"
        card.remainSec > 0 -> "后台 ${card.remainSec}s 未处理将跳过"
        else -> ""
    }
    JCard {
        CardTopRow(
            "需要审批", JChipKind.Danger,
            trail = trail,
            trailColor = if (!card.queued && !card.paused && card.remainSec in 1..15) {
                Danger
            } else {
                TextDim
            },
        )
        CardHeadline(card.title)
        // 结构化摘要（动作/目标/权限/工作目录/来源会话），全显不省略
        card.facts.forEach { line ->
            Text(
                line,
                color = TextSub,
                fontSize = 12.5.sp,
                lineHeight = 18.sp,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Text(
            card.payload.ifBlank { card.subtitle },
            color = TextSub,
            fontSize = 12.5.sp,
            lineHeight = 18.sp,
            fontFamily = FontFamily.Monospace,
            modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        )
        if (card.detail.isNotBlank() && card.detail != card.payload) {
            Text(
                if (fullOpen) "收起完整参数" else "展开完整参数",
                color = AccentDeep,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier
                    .clip(scaledShape(6.dp))
                    .clickable { fullOpen = !fullOpen }
                    .padding(top = 16.dp, end = 12.dp, bottom = 16.dp),
            )
            if (fullOpen) {
                Text(
                    card.detail,
                    color = TextSub,
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 220.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(vertical = 2.dp),
                )
                if (card.detailTotal > card.detail.length) {
                    Text(
                        "参数共 ${card.detailTotal} 字符，这里只显示前 ${card.detail.length} 字符。",
                        color = TextDim,
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                    )
                }
            }
        }
        if (card.source.isNotBlank()) {
            Text(
                "来自 ${card.source} · 点此打开会话",
                color = AccentDeep,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Medium,
                // 裸字热区原本只有字高约 16dp，太难点：padding 把热区撑到约 32dp 高
                // （左对齐不动，只向右/上下扩），clip 让涟漪带圆角不露方角
                modifier = Modifier
                    .clip(scaledShape(6.dp))
                    .clickable { app.openSessionFromHub(card.sessionId) }
                    .padding(top = 8.dp, end = 12.dp, bottom = 8.dp),
            )
        }
        if (card.canAlways && !card.grantLabel.isNullOrBlank()) {
            Text(
                "「总是允许」记住的范围：${card.grantLabel}",
                color = TextDim,
                fontSize = 11.sp,
                lineHeight = 16.sp,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Row(Modifier.fillMaxWidth().padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
        CardTopRow(
            "提问", JChipKind.Warn,
            trail = if (card.remainSec > 0) "${card.remainSec}s 后自动跳过" else "",
            trailColor = if (card.remainSec in 1..15) Danger else TextDim,
        )
        CardHeadline("机枢想问你")
        Text(
            card.payload.ifBlank { card.subtitle },
            color = TextSub,
            fontSize = 13.sp,
            lineHeight = 19.sp,
        )
        if (card.source.isNotBlank()) {
            Text("来自 ${card.source}", color = TextDim, fontSize = 12.5.sp)
        }
        Row(Modifier.fillMaxWidth().padding(top = 2.dp)) {
            JButton("去回答", small = true, kind = JBtn.Primary, modifier = Modifier.weight(1f)) {
                app.openSessionFromHub(card.sessionId)
            }
        }
    }
}

@Composable
private fun TeamReviewHubCard(card: RunCard, app: AppState) {
    JCard {
        CardTopRow("待审查", JChipKind.Warn)
        CardHeadline(card.title)
        Text(card.subtitle, color = TextSub, fontSize = 13.sp, lineHeight = 19.sp)
        if (card.payload.isNotBlank()) {
            Text(
                card.payload.replace(Regex("\\s+"), " ").trim(),
                color = TextDim,
                fontSize = 12.5.sp,
            )
        }
        Row(Modifier.fillMaxWidth().padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
        CardTopRow("失败", JChipKind.Danger)
        CardHeadline(card.title)
        Text(card.subtitle, color = TextSub, fontSize = 13.sp, lineHeight = 19.sp)
        if (card.payload.isNotBlank()) {
            Text(
                card.payload,
                color = TextDim,
                fontSize = 12.5.sp,
            )
        }
        Row(Modifier.fillMaxWidth().padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
        CardTopRow("运行中", JChipKind.Ok, trail = if (elapsed.isNotBlank()) "已用 $elapsed" else "")
        CardHeadline(card.title)
        Text(
            card.subtitle,
            color = TextSub,
            fontSize = 13.sp,
            lineHeight = 19.sp,
        )
        val prog = card.progress
        if (prog != null) {
            LinearProgressIndicator(
                progress = prog,
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(999.dp)),
                height = 6.dp,
                colors = ProgressIndicatorDefaults.progressIndicatorColors(
                    foregroundColor = Accent,
                    backgroundColor = CardAlt,
                ),
            )
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (card.progressText.isNotBlank()) {
                Text(card.progressText, color = AccentDeep, fontSize = 12.5.sp, modifier = Modifier.weight(1f))
            } else {
                Spacer(Modifier.weight(1f))
            }
            Text("点开查看", color = TextDim, fontSize = 12.5.sp)
        }
    }
}

@Composable
private fun TeamRunningHubCard(card: RunCard, app: AppState, now: Long) {
    val elapsed = if (card.startedAt > 0L) RunCenter.formatElapsed(now - card.startedAt) else ""
    JCard(onClick = { app.openTeamBoard(card.taskId) }) {
        CardTopRow("团队运行中", JChipKind.Ok, trail = if (elapsed.isNotBlank()) "已用 $elapsed" else "")
        CardHeadline(card.title)
        Text(card.subtitle, color = TextSub, fontSize = 13.sp, lineHeight = 19.sp)
    }
}

@Composable
private fun TurnDoneHubCard(card: RunCard, app: AppState) {
    val (chipText, chipKind) = when {
        card.ok -> "已完成" to JChipKind.Ok
        card.stopped -> "已停止" to JChipKind.Neutral
        else -> "出错" to JChipKind.Danger
    }
    JCard(onClick = { app.openSessionFromHub(card.sessionId) }) {
        CardTopRow(chipText, chipKind, trail = hhmm(card.updatedAt))
        CardHeadline(card.title, size = 15)
        if (card.subtitle.isNotBlank()) {
            Text(
                card.subtitle,
                color = TextSub,
                fontSize = 13.sp,
                lineHeight = 19.sp,
            )
        }
        if (card.durationMs > 0L) {
            Text("用时 ${RunCenter.formatElapsed(card.durationMs)}", color = TextDim, fontSize = 12.5.sp)
        }
    }
}

@Composable
private fun TeamDoneHubCard(card: RunCard, app: AppState) {
    JCard(onClick = { app.openTeamBoard(card.taskId) }) {
        CardTopRow(
            if (card.ok) "已合并" else "已停止",
            if (card.ok) JChipKind.Ok else JChipKind.Neutral,
            trail = hhmm(card.updatedAt),
        )
        CardHeadline(card.title, size = 15)
        Text(card.subtitle, color = TextSub, fontSize = 13.sp, lineHeight = 19.sp)
    }
}

private fun hhmm(ts: Long): String =
    if (ts <= 0L) "" else SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ts))
