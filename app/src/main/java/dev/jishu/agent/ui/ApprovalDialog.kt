package dev.jishu.agent.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.jishu.agent.core.ApprovalDecision
import dev.jishu.agent.core.Risk

/**
 * 审批弹窗。
 *
 * 关键点：它必须挂在 App 根级，而不是对话页内部。
 * 之前放在 ChatScreen 里，用户切到「设置 / 能力」页时 Composable 离开组合，
 * 弹窗根本不渲染，而 AgentEngine 正卡在 defer.await() 上等一个永远不会到的答复 ——
 * 表现为「任务突然没动静了」。挂在根级后，无论当前在哪一页都会挡住用户要答复。
 */
@Composable
fun ApprovalDialog(state: AppState) {
    val req = state.approvalState.approval ?: return
    val remainSec = state.approvalState.approvalRemainSec
    // 第三层监督暂停复用审批弹窗：toolName 带 __supervise 前缀时切换成「继续跑/停止」语义
    val isSupervise = req.toolName.startsWith("__supervise")

    AlertDialog(
        onDismissRequest = { state.answerApproval(ApprovalDecision.DENY) },
        containerColor = Card,
        shape = RoundedCornerShape(24.dp),
        title = {
            Column {
                Text(
                    if (isSupervise) "机枢监督 · 建议暂停" else when (req.risk) {
                        Risk.HIGH -> "高危操作，需要你确认"
                        Risk.MEDIUM -> "写操作，需要你确认"
                        Risk.LOW -> "操作确认"
                    },
                    color = TextMain,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                )
                Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    JChip(
                        if (isSupervise) "监督" else when (req.risk) {
                            Risk.HIGH -> "高危"
                            Risk.MEDIUM -> "需确认"
                            Risk.LOW -> "只读"
                        },
                        when (req.risk) {
                            Risk.HIGH -> Danger
                            Risk.MEDIUM -> Warn
                            Risk.LOW -> AccentDeep
                        },
                        when (req.risk) {
                            Risk.HIGH -> DangerSoft
                            Risk.MEDIUM -> WarnSoft
                            Risk.LOW -> AccentSoft
                        },
                    )
                    Text(
                        if (isSupervise) "检测到跑偏，建议暂停" else req.toolName,
                        color = TextSub,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(start = 8.dp),
                    )
                    if (remainSec > 0) {
                        Text(
                            "  ${remainSec}s 后自动拒绝",
                            color = TextDim,
                            fontSize = 11.sp,
                        )
                    }
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 430.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Surface(color = CardAlt, shape = RoundedCornerShape(12.dp)) {
                    Text(
                        req.argsPreview,
                        color = TextSub,
                        fontSize = 11.5.sp,
                        fontFamily = FontFamily.Monospace,
                        lineHeight = 16.sp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 220.dp)
                            .padding(12.dp),
                    )
                }
                // 覆盖已有文件时给出逐行 diff：盲签「写文件」是这套 agent 里代价最高的默认行为。
                // 新建文件没有对照物，引擎会传空串，这里自然不渲染。
                if (req.diff.isNotBlank()) {
                    Surface(color = CardAlt, shape = RoundedCornerShape(12.dp)) {
                        Column(Modifier.fillMaxWidth().padding(12.dp)) {
                            Text(
                                "改动预览",
                                color = TextDim,
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.Medium,
                            )
                            Spacer(Modifier.height(6.dp))
                            req.diff.lines().forEach { line ->
                                val color = when {
                                    line.startsWith("@@") -> Warn
                                    line.startsWith("+++") || line.startsWith("---") -> TextDim
                                    line.startsWith("+") -> AccentDeep
                                    line.startsWith("-") -> Danger
                                    else -> TextSub
                                }
                                Text(
                                    line,
                                    color = color,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    lineHeight = 15.sp,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            JButton(if (isSupervise) "继续跑" else "允许这一次", onClick = { state.answerApproval(ApprovalDecision.ALLOW_ONCE) })
        },
        dismissButton = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // 监督暂停只给「停止」，不给「总是允许/本会话」——那不是工具白名单语义，避免误导
                if (!isSupervise) {
                    TextButton(onClick = { state.answerApproval(ApprovalDecision.ALLOW_ALWAYS) }) {
                        Text("总是允许", color = AccentDeep, fontSize = 12.sp)
                    }
                    TextButton(onClick = { state.answerApproval(ApprovalDecision.ALLOW_SESSION) }) {
                        Text("本会话", color = TextSub, fontSize = 12.sp)
                    }
                }
                TextButton(onClick = { state.answerApproval(ApprovalDecision.DENY) }) {
                    Text(if (isSupervise) "停止" else "拒绝", color = Danger, fontSize = 13.sp)
                }
            }
        },
    )
}
