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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.foundation.clickable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.suqi8.coui.kmp.window.WindowDialog
import dev.jishu.agent.core.ApprovalDecision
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
     * 授权范围由引擎算好随请求下发（grantLabel）：类别/前缀/单条/工具级，
     * 弹窗只负责把范围标清楚，不再自己猜粒度。null = 只能逐次确认。
     */
    val grantLabel = req.grantLabel?.takeIf { it.isNotBlank() }
    val canGrant = grantLabel != null && !isSupervise
    val paused = state.approvalState.approvalPaused
    // 全文默认展开（审的就是全文）；超长时在框内滚动，截断必须标注总量
    var fullOpen by remember(req.token) { mutableStateOf(true) }
    val fullText = req.fullArgs.ifBlank { req.argsPreview }
    val truncated = req.fullArgsTotal > req.fullArgs.length

    // COUI 迁移批3：自绘 Dialog 换 WindowDialog（窗口级、无需 Scaffold 宿主）；
    // 点外部/返回键语义不变，仍是 DENY（不能靠点外绕过审批）。
    WindowDialog(
        show = true,
        backgroundColor = Card,
        onDismissRequest = { state.answerApproval(ApprovalDecision.DENY, req.token) },
    ) {
            // 内边距对齐 JAlertDialog 口径（横 24 / 顶 24 / 底 16），不再自成一套 20
            Column(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 24.dp, bottom = 16.dp)) {
                Text(
                    if (isSupervise) "机枢监督 · 建议暂停" else when (req.risk) {
                        Risk.HIGH -> "高危操作，需要你确认"
                        Risk.MEDIUM -> "写操作，需要你确认"
                        Risk.LOW -> "操作确认"
                    },
                    color = TextMain,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Normal,
                )
                Row(
                    Modifier.padding(top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    JStatusChip(
                        if (isSupervise) "监督" else when (req.risk) {
                            Risk.HIGH -> "高危"
                            Risk.MEDIUM -> "需确认"
                            Risk.LOW -> "只读"
                        },
                        when (req.risk) {
                            Risk.HIGH -> JChipKind.Danger
                            Risk.MEDIUM -> JChipKind.Warn
                            Risk.LOW -> JChipKind.Neutral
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
                    if (paused) {
                        Text(
                            "查看中，不会自动拒绝",
                            color = TextDim,
                            fontSize = 11.sp,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(start = 8.dp),
                        )
                    } else if (remainSec > 0) {
                        Text(
                            "后台 ${remainSec}s 未处理将跳过",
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
                    // 结构化摘要：动作/目标/权限/工作目录/来源会话，值全显不省略
                    if (req.facts.isNotEmpty()) {
                        Surface(color = CardAlt, shape = ChipShape) {
                            Column(
                                Modifier.fillMaxWidth().padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                req.facts.forEach { fact ->
                                    Row(Modifier.fillMaxWidth()) {
                                        Text(
                                            fact.label,
                                            color = TextDim,
                                            fontSize = 11.sp,
                                            lineHeight = 16.sp,
                                            modifier = Modifier.padding(end = 8.dp),
                                        )
                                        Text(
                                            fact.value,
                                            color = TextMain,
                                            fontSize = 11.sp,
                                            lineHeight = 16.sp,
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                }
                            }
                        }
                    }
                    // 完整参数：默认展开、可收起；框内滚动看后半截，截断标注总量
                    Surface(color = CardAlt, shape = ChipShape) {
                        Column(Modifier.fillMaxWidth().padding(12.dp)) {
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clickable { fullOpen = !fullOpen }
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    if (isSupervise) "详情" else "完整参数",
                                    color = TextDim,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    if (fullOpen) "收起" else "展开",
                                    color = TextDim,
                                    fontSize = 11.sp,
                                )
                            }
                            if (fullOpen) {
                                Text(
                                    fullText,
                                    color = TextSub,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    lineHeight = 16.sp,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(max = 260.dp)
                                        .verticalScroll(remember(req.token) { androidx.compose.foundation.ScrollState(0) })
                                        .padding(top = 6.dp),
                                )
                                if (truncated) {
                                    Text(
                                        "参数共 ${req.fullArgsTotal} 字符，超出内存上限，" +
                                            "这里只显示前 ${req.fullArgs.length} 字符；" +
                                            "拿不准就拒绝，让模型拆小了再发。",
                                        color = TextDim,
                                        fontSize = 11.sp,
                                        lineHeight = 16.sp,
                                        modifier = Modifier.padding(top = 6.dp),
                                    )
                                }
                            }
                        }
                    }
                    // 覆盖已有文件时给出逐行 diff：盲签「写文件」是这套 agent 里代价最高的默认行为。
                    // 新建文件没有对照物，引擎会传空串，这里自然不渲染。
                    if (req.diff.isNotBlank()) {
                        Surface(color = CardAlt, shape = ChipShape) {
                            Column(Modifier.fillMaxWidth().padding(12.dp)) {
                                Text(
                                    "改动预览",
                                    color = TextDim,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                                Spacer(Modifier.height(6.dp))
                                // 复用 DiffView（非 lazy：外层已是 verticalScroll）：增删行着色、
                                // 长 hunk 折叠、路径可复制，替换原来逐行 Text 的简陋渲染。
                                DiffView(
                                    diffText = req.diff,
                                    modifier = Modifier.fillMaxWidth(),
                                    lazy = false,
                                )
                            }
                        }
                    }
                    // 授权说明：放在正文最后一行，把「总是允许/本会话」放开的范围说清
                    if (!isSupervise) {
                        if (grantLabel != null) {
                            Text(
                                "「总是允许 / 本会话」记住的范围：$grantLabel。" +
                                    "超出这个范围的操作仍会问你；永久授权可在设置「已授权」里撤销。",
                                color = TextDim,
                                fontSize = 11.sp,
                                lineHeight = 16.sp,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        } else {
                            Text(
                                "这条没有可记住的授权范围，只能逐次确认。",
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
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        JButton(
                            "总是允许",
                            modifier = Modifier.weight(1f),
                            kind = JBtn.Secondary,
                            small = true,
                            onClick = { state.answerApproval(ApprovalDecision.ALLOW_ALWAYS, req.token) },
                        )
                        JButton(
                            "本会话",
                            modifier = Modifier.weight(1f),
                            kind = JBtn.Secondary,
                            small = true,
                            onClick = { state.answerApproval(ApprovalDecision.ALLOW_SESSION, req.token) },
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    JButton(
                        if (isSupervise) "停止" else "拒绝",
                        modifier = Modifier.weight(1f),
                        kind = JBtn.Danger,
                        small = true,
                        onClick = { state.answerApproval(ApprovalDecision.DENY, req.token) },
                    )
                    JButton(
                        if (isSupervise) "继续跑" else "允许这一次",
                        modifier = Modifier.weight(1f),
                        kind = JBtn.Primary,
                        small = true,
                        onClick = { state.answerApproval(ApprovalDecision.ALLOW_ONCE, req.token) },
                    )
                }
            }
    }
}
