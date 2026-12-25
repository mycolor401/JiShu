package dev.jishu.agent.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import dev.jishu.agent.core.ApprovalDecision
import dev.jishu.agent.core.ApprovalPolicy
import dev.jishu.agent.core.Risk

/**
 * 审批弹窗。
 *
 * 关键点：它必须挂在 App 根级，而不是对话页内部。
 * 之前放在 ChatScreen 里，用户切到「设置 / 能力」页时 Composable 离开组合，
 * 弹窗根本不渲染，而 AgentEngine 正卡在 defer.await() 上等一个永远不会到的答复 ——
 * 表现为「任务突然没动静了」。挂在根级后，无论当前在哪一页都会挡住用户要答复。
 *
 * 布局注意（踩过）：原来用 AlertDialog 的 confirmButton / dismissButton 两个槽位，
 * 「允许这一次」是 JButton（实心圆角），其余是 TextButton（纯文字），两套按钮视觉不统一；
 * 后来为逐字授权加的一行说明又被塞进 dismissButton 的 Row 里，成了第三个子项，
 * 把那两个 TextButton 挤成竖排窄条、把「拒绝」顶出屏幕。
 * 现在改成自绘 Dialog：正文区放说明，按钮区两行等宽 JButton（同组件、同形状、同高度）。
 */
@Composable
fun ApprovalDialog(state: AppState) {
    val req = state.approvalState.approval ?: return
    val remainSec = state.approvalState.approvalRemainSec
    // 第三层监督暂停复用审批弹窗：toolName 带 __supervise 前缀时切换成「继续跑/停止」语义
    val isSupervise = req.toolName.startsWith("__supervise")

    /*
     * 三种授权粒度，从窄到宽：
     *  1) 有命令前缀（npm install …）→ 只放开这一个前缀；
     *  2) 取不到前缀（复合命令 / 危险命令）→ 放开**这一条命令原文**，
     *     逐字相同才命中（改一个字符就重新问）；
     *  3) 其它工具（build_apk / ui_action 没有命令参数）→ 工具级。
     */
    val prefix = req.cmdPrefix?.takeIf { it.isNotBlank() }
    val exact = req.cmdExact?.takeIf { it.isNotBlank() }
    val canGrant = prefix != null || exact != null ||
        ApprovalPolicy.allowToolLevelGrant(req.toolName, req.risk)
    // 按钮文案要短：现在按钮是半宽（weight 1f），
    // 「总是允许「npm install -g foo」」这种长串会被挤成两行、把按钮撑高。
    // 具体前缀放到正文那行说明里讲，按钮只表达「粒度」。
    val alwaysLabel = when {
        prefix != null -> "总是允许该前缀"
        exact != null -> "总是允许这条命令"
        else -> "总是允许"
    }
    val sessionLabel = "本会话"

    Dialog(onDismissRequest = { state.answerApproval(ApprovalDecision.DENY) }) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = Card,
            shape = RoundedCornerShape(24.dp),
            shadowElevation = 16.dp,
        ) {
            Column(Modifier.padding(20.dp)) {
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
                Row(
                    Modifier.padding(top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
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
                    // 宽度分配（踩过）：这一行有「chip + 工具名 + 倒计时 + 排队数」四样，
                    // 之前谁都没设 weight/maxLines，遇到长工具名（如 mcp_github_list_repositories）
                    // 四样互相抢宽，倒计时被压成「2 9 2 s / 后 / 自 / 动 / 拒 / 绝」竖排。
                    // 现在：非 weight 的（chip、倒计时）先按自然宽测量拿到完整宽度，
                    // 工具名设 weight(1f, fill=false) 拿剩余并在超长时单行省略；
                    // fill=false 保证短名字时仍是原来的自然宽，不撑开。
                    Text(
                        if (isSupervise) "检测到跑偏，建议暂停" else req.toolName,
                        color = TextSub,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .padding(start = 8.dp),
                    )
                    if (remainSec > 0) {
                        Text(
                            "${remainSec}s 后自动拒绝",
                            color = TextDim,
                            fontSize = 11.sp,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(start = 8.dp),
                        )
                    }
                    // 多个会话同时在等审批时，告诉用户后面还排着几条——
                    // 否则答完这一条又弹一条，看着像「点了没反应」。
                    val queued = state.approvalState.pendingCount - 1
                    if (queued > 0) {
                        Text(
                            "· 后面还有 $queued 条",
                            color = TextDim,
                            fontSize = 11.sp,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(start = 6.dp),
                        )
                    }
                }

                Spacer(Modifier.height(14.dp))

                // 正文：只放内容（命令预览 / 改动 diff / 授权说明），
                // 一律不进按钮行 —— 那是上次把按钮挤变形的直接原因。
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
                    // 授权说明：放在正文最后一行，字号比正文小一号、颜色更淡
                    if (!isSupervise) {
                        if (canGrant && exact != null) {
                            // 逐字授权要说清它有多窄：改命令就会被重新问，避免用户以为「点完就全放开了」
                            Text(
                                "「总是允许这条命令」只在命令一模一样时自动通过；改任何一个字符都会重新问你。",
                                color = TextDim,
                                fontSize = 11.sp,
                                lineHeight = 16.sp,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        } else if (!canGrant) {
                            Text(
                                "这条命令没有可授权的粒度（复合命令或危险命令），只能逐次确认",
                                color = TextDim,
                                fontSize = 11.sp,
                                lineHeight = 16.sp,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }

                Spacer(Modifier.height(16.dp))

                // 按钮区：统一 JButton（同一形状/高度），两行等宽。
                // 上一行是「授权」类（只有能给授权时才出现），下一行是「这一次 / 拒绝」。
                if (!isSupervise && canGrant) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        JButton(
                            alwaysLabel,
                            modifier = Modifier.weight(1f),
                            kind = JBtn.Secondary,
                            small = true,
                            onClick = { state.answerApproval(ApprovalDecision.ALLOW_ALWAYS) },
                        )
                        JButton(
                            sessionLabel,
                            modifier = Modifier.weight(1f),
                            kind = JBtn.Secondary,
                            small = true,
                            onClick = { state.answerApproval(ApprovalDecision.ALLOW_SESSION) },
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    JButton(
                        if (isSupervise) "停止" else "拒绝",
                        modifier = Modifier.weight(1f),
                        kind = JBtn.Danger,
                        small = true,
                        onClick = { state.answerApproval(ApprovalDecision.DENY) },
                    )
                    JButton(
                        if (isSupervise) "继续跑" else "允许这一次",
                        modifier = Modifier.weight(1f),
                        kind = JBtn.Primary,
                        small = true,
                        onClick = { state.answerApproval(ApprovalDecision.ALLOW_ONCE) },
                    )
                }
            }
        }
    }
}
