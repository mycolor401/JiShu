package dev.jishu.agent.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import dev.jishu.agent.store.TeamTask
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 任务审查子页（P3，tab 9）：通知 / 中枢 / 能力页团队行统一落到这里。
 *
 * 布局：顶栏 → 可折叠摘要区（任务信息/结果/冲突文件）→ DiffView 占满剩余高度 → 底部固定操作栏。
 */
@Composable
fun TaskReviewScreen(state: AppState, onBack: () -> Unit) {
    val taskId = state.shell.reviewTaskId
    var fallback by remember(taskId) { mutableStateOf<TeamTask?>(state.teamRepo.get(taskId)) }
    LaunchedEffect(taskId) {
        state.refreshTeamTasks()
        if (taskId.isNotBlank() && state.teamTasks.none { it.id == taskId }) {
            fallback = withContext(Dispatchers.IO) { state.teamRepo.get(taskId) }
        }
    }
    val task = state.teamTasks.firstOrNull { it.id == taskId } ?: fallback

    Column(Modifier.fillMaxSize()) {
        JHeader(
            title = "任务审查",
            subtitle = if (task == null) "任务不存在或已删除" else {
                val proj = task.projectDir.trimEnd('/').substringAfterLast('/').ifBlank { "未设置项目" }
                val br = task.branch.ifBlank { "无分支" }
                proj + " · " + br
            },
            subtitleColor = if (task == null) Warn else TextDim,
            titleSize = 22.sp,
            titleWeight = FontWeight.Bold,
            titleEllipsize = true,
            titleColor = if (task == null) Warn else TextMain,
            leading = { JIconButton(Icons.Outlined.ArrowBack, "返回") { onBack() } },
            actions = {
                if (task != null) ReviewStatusChip(task.status)
            },
        )

        if (task == null) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("任务不存在或已删除", color = TextSub, fontSize = 14.sp)
                    Spacer(Modifier.height(10.dp))
                    JButton("返回", kind = JBtn.Secondary, small = true, onClick = onBack)
                }
            }
        } else {
            ReviewTaskBody(state, task, onBack)
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.ColumnScope.ReviewTaskBody(
    state: AppState,
    task: TeamTask,
    onBack: () -> Unit,
) {
    var summaryOpen by remember(task.id) { mutableStateOf(true) }
    var conflictFile by remember(task.id) { mutableStateOf<String?>(null) }
    var diffText by remember(task.id) { mutableStateOf("") }
    var loadingDiff by remember(task.id) { mutableStateOf(true) }
    var pendingKey by remember(task.id) { mutableStateOf("") }

    LaunchedEffect(task.id, task.branch) {
        val branch = task.branch
        if (branch.isBlank()) {
            pendingKey = ""
            diffText = ""
            loadingDiff = false
            return@LaunchedEffect
        }
        val myKey = task.id + "|" + branch
        pendingKey = myKey
        loadingDiff = true
        state.loadTaskDiffText(task.projectDir, branch) { text ->
            if (pendingKey == myKey) {
                diffText = text
                loadingDiff = false
            }
        }
    }

    // 摘要区：任务信息 + 结果 + 冲突文件（超出高度在区内滚动）
    Surface(
        color = Card,
        shape = RoundedCornerShape(22.dp),
        border = BorderStroke(1.dp, Line),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 15.dp, vertical = 12.dp)) {
            Row(
                Modifier.fillMaxWidth().clickable { summaryOpen = !summaryOpen },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "任务信息 · " + task.title,
                    color = TextMain,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    if (summaryOpen) "收起 ▲" else "展开 ▼",
                    color = AccentDeep,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
            if (summaryOpen) {
                Spacer(Modifier.height(5.dp))
                Column(
                    Modifier.fillMaxWidth().heightIn(max = 230.dp).verticalScroll(rememberScrollState()),
                ) {
                    Text(
                        "状态 " + reviewStatusLabel(task.status) + " · 类型 " + task.type +
                            " · 重试 " + task.retries + "/" + state.prefs.teamMaxRetries,
                        color = TextSub,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                    )
                    Text(
                        "模型 " + reviewModelLabel(state, task.modelId),
                        color = TextDim,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                    if (task.instruction.isNotBlank()) {
                        Text(
                            "指令",
                            color = TextDim,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(top = 9.dp),
                        )
                        Text(
                            task.instruction,
                            color = TextSub,
                            fontSize = 13.sp,
                            lineHeight = 18.sp,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                    if (task.result.isNotBlank()) {
                        Text(
                            "结果",
                            color = TextDim,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(top = 9.dp),
                        )
                        MdText(
                            task.result,
                            fontSize = 13.sp,
                            lineHeight = 19.sp,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                    val conflict = state.teamConflict
                    if (conflict != null && conflict.taskId == task.id && conflict.files.isNotEmpty()) {
                        Spacer(Modifier.height(7.dp))
                        Surface(
                            color = WarnSoft,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(Modifier.padding(horizontal = 10.dp, vertical = 7.dp)) {
                                Text(
                                    "⚠ 合并冲突（" + conflict.files.size + " 个文件）",
                                    color = Warn,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                                conflict.files.forEach { f ->
                                    Row(
                                        Modifier.fillMaxWidth().clickable { conflictFile = f }.padding(vertical = 5.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text("📄", fontSize = 13.sp)
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            f,
                                            color = TextMain,
                                            fontSize = 12.sp,
                                            modifier = Modifier.weight(1f),
                                        )
                                        Icon(
                                            Icons.Filled.ChevronRight,
                                            null,
                                            tint = TextDim,
                                            modifier = Modifier.size(15.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // diff 主区域
    Surface(
        color = Card,
        shape = RoundedCornerShape(22.dp),
        border = BorderStroke(1.dp, Line),
        modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
        Box(Modifier.fillMaxSize()) {
            when {
                loadingDiff -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("正在加载改动…", color = TextDim, fontSize = 12.sp)
                }
                diffText.isBlank() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        "没有可显示的改动" + (if (task.branch.isBlank()) "（该任务没有分支信息）" else "（分支可能不存在或未产生差异）"),
                        color = TextDim,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(horizontal = 20.dp),
                    )
                }
                else -> DiffView(
                    diffText = diffText,
                    modifier = Modifier.fillMaxSize(),
                    lazy = true,
                    onCopied = { p -> state.shell.notice = "已复制路径：" + p },
                )
            }
        }
    }

    // 底部操作栏
    Surface(
        color = Card,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        border = BorderStroke(1.dp, Line),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            when (task.status) {
                TeamTask.STATUS_REVIEWED -> {
                    JButton("合并", modifier = Modifier.weight(1f), kind = JBtn.Primary) { state.mergeTeamTask(task.id) }
                    JButton("打回重做", modifier = Modifier.weight(1f), kind = JBtn.Secondary) { state.reworkTeamTask(task.id) }
                    JButton("删除", modifier = Modifier.weight(1f), kind = JBtn.Danger) {
                        state.deleteTeamTask(task.id)
                        onBack()
                    }
                }
                TeamTask.STATUS_FAILED -> {
                    JButton("重试", modifier = Modifier.weight(1f), kind = JBtn.Primary) { state.reworkTeamTask(task.id) }
                    JButton("删除", modifier = Modifier.weight(1f), kind = JBtn.Danger) {
                        state.deleteTeamTask(task.id)
                        onBack()
                    }
                }
                TeamTask.STATUS_RUNNING, TeamTask.STATUS_PENDING -> {
                    JButton("停止", modifier = Modifier.weight(1f), kind = JBtn.Danger) { state.stopTeamTask(task.id) }
                    if (task.status != TeamTask.STATUS_RUNNING) {
                        JButton("删除", modifier = Modifier.weight(1f), kind = JBtn.Ghost) {
                            state.deleteTeamTask(task.id)
                            onBack()
                        }
                    }
                }
                else -> {
                    JButton("删除任务", modifier = Modifier.weight(1f), kind = JBtn.Danger) {
                        state.deleteTeamTask(task.id)
                        onBack()
                    }
                }
            }
        }
    }

    val cf = conflictFile
    val conflictNow = state.teamConflict
    if (cf != null && conflictNow != null) {
        TeamConflictFileDialog(state, conflictNow.projectDir, cf) { conflictFile = null }
    }
}

private fun reviewStatusLabel(status: String): String = when (status) {
    TeamTask.STATUS_RUNNING -> "运行中"
    TeamTask.STATUS_REVIEWED -> "待审查"
    TeamTask.STATUS_FAILED -> "失败"
    TeamTask.STATUS_MERGED -> "已合并"
    TeamTask.STATUS_STOPPED -> "已停止"
    else -> "排队中"
}

@Composable
private fun ReviewStatusChip(status: String) {
    val fg: Color
    val bg: Color
    when (status) {
        TeamTask.STATUS_REVIEWED -> { fg = AccentDeep; bg = AccentSoft }
        TeamTask.STATUS_FAILED -> { fg = Danger; bg = DangerSoft }
        TeamTask.STATUS_RUNNING -> { fg = Warn; bg = WarnSoft }
        TeamTask.STATUS_MERGED -> { fg = AccentDeep; bg = CardAlt }
        else -> { fg = TextSub; bg = CardAlt }
    }
    JChip(reviewStatusLabel(status), fg, bg)
}

private fun reviewModelLabel(state: AppState, raw: String): String {
    if (raw.isBlank()) return "跟随主对话"
    val (pid, model) = dev.jishu.agent.core.decodeSessionBinding(raw)
    val prof = state.prefs.profiles.firstOrNull { it.id == pid } ?: return "原档案已删除"
    return if (model.isNotBlank() && model != prof.model) prof.name + " · " + model else prof.name
}

/** 冲突文件三方 diff：base/ours/theirs 三段，底部"用我的/用它的"直接 checkout+add。 */
@Composable
internal fun TeamConflictFileDialog(app: AppState, projectDir: String, file: String, onClose: () -> Unit) {
    var base by remember { mutableStateOf("加载中…") }
    var ours by remember { mutableStateOf("") }
    var theirs by remember { mutableStateOf("") }
    var tab by remember { mutableStateOf(0) }
    LaunchedEffect(file) {
        app.loadConflictStages(projectDir, file) { b, o, t -> base = b; ours = o; theirs = t }
    }
    val titles = listOf("基准 base", "我的 ours", "它的 theirs")
    val bodies = listOf(base, ours, theirs)
    AlertDialog(
        onDismissRequest = onClose,
        containerColor = Card,
        title = { Text("冲突：" + file, fontSize = 15.sp) },
        text = {
            Column {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    titles.forEachIndexed { i, t ->
                        Box(Modifier.clickable { tab = i }) {
                            JChip(t, if (tab == i) AccentDeep else TextSub, if (tab == i) AccentSoft else CardAlt)
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                Box(Modifier.heightIn(min = 120.dp, max = 360.dp).verticalScroll(rememberScrollState())) {
                    Text(
                        bodies[tab].take(20000),
                        color = TextMain, fontSize = 11.sp, fontFamily = FontFamily.Monospace, lineHeight = 15.sp,
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    JButton("取消", small = true, kind = JBtn.Ghost, onClick = onClose)
                    JButton(
                        "用它的", small = true, kind = JBtn.Secondary,
                        modifier = Modifier.padding(start = 8.dp),
                        onClick = { app.resolveConflict(file, "theirs") { onClose() } },
                    )
                    JButton(
                        "用我的", small = true, kind = JBtn.Primary,
                        modifier = Modifier.padding(start = 8.dp),
                        onClick = { app.resolveConflict(file, "ours") { onClose() } },
                    )
                }
            }
        },
        confirmButton = {},
    )
}
