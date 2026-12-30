package dev.jishu.agent.ui

import android.content.Intent
import android.content.Context
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Icon
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.basic.LinearProgressIndicator
import io.github.suqi8.coui.kmp.basic.ProgressIndicatorDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import android.graphics.Rect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.jishu.agent.core.ApprovalDecision
import dev.jishu.agent.core.Attachment
import java.util.Locale
import dev.jishu.agent.core.Attachments
import dev.jishu.agent.core.Images
import dev.jishu.agent.core.Risk
import dev.jishu.agent.core.QuickCommand
import dev.jishu.agent.core.Role
import dev.jishu.agent.core.StepState
import dev.jishu.agent.core.TaskItem
import dev.jishu.agent.core.TaskLogic
import dev.jishu.agent.core.clipForRender
import dev.jishu.agent.core.formatCharCount
import dev.jishu.agent.core.formatThoughtMs
import dev.jishu.agent.core.formatToolMs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.BrokenImage
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.runtime.key
import android.graphics.Bitmap

/** 列表末尾的「继续」按钮：发一条极简指令，让模型接着上一轮往下做。 */

/* ---------------- 工具执行分组 ---------------- */

/**
 * 任务面板：借鉴 CodeForge 的三 Tab 结构。
 *
 *   未来任务 —— 手动记下想做的事（无步骤）。等模型用 task_update 补上步骤，
 *               它依据 TaskItem.finished（要求 total > 0）自动流转到「当前任务」，
 *               不需要额外的 kind 字段，数据模型零改动。
 *   当前任务 —— 已开工、但并非每一步都有结论的。
 *   历史任务 —— 每一步都完成或失败了的，最新的排最上面。
 *
 * 整块可折叠：点标题栏收成一行摘要，不再挤占对话区。
 * 默认展开：用户要看任务进度，收起应该是主动行为（旧版默认收起，信息全被藏住）。
 */
@Composable
internal fun TaskPanel(
    tasks: List<TaskItem>,
    onCancel: (Long) -> Unit,
    onRetry: (Long) -> Unit,
    onDelete: (Long) -> Unit,
    onStepState: (Long, Int, StepState) -> Unit,
    onAdd: () -> Unit,
    onClearFinished: () -> Unit,
) {
    // 空态不再整块消失：没有任务的时候「添加未来任务」的入口正是用户最需要的，
    // 之前 tasks.isEmpty() 直接 return 会把入口一起藏掉，用户根本找不到地方记任务。
    val future = tasks.filter { it.total == 0 }
    // 进行中的排最前、其余按最近更新排：同时开几个任务时，正在跑的那个该在第一眼位置。
    val current = tasks.filter { it.total > 0 && !it.finished }
        .sortedWith(
            compareByDescending<TaskItem> { it.current?.state == StepState.RUNNING }
                .thenByDescending { it.updatedAt }
        )
    // 历史按完成时间倒序（没记到时间的退回 updatedAt），最新的在最上面
    val history = tasks.filter { it.finished }
        .sortedByDescending { it.finishedAt ?: it.updatedAt }

    // Tab 选择与折叠态都跨重组/旋转保留：用户切到「历史」翻了一会，
    // 不该因为来了一条新消息就被弹回「未来」。
    var tab by rememberSaveable { mutableStateOf(0) }
    // 默认收起：任务面板是常驻块，一展开就占掉消息列表一大截，
    // 用户进对话第一件事往往是翻历史，不该先被面板挤走半屏。
    // 收起时只剩一行标题栏，点一下才展开——看进度是主动行为。
    var open by rememberSaveable { mutableStateOf(false) }
    // 按 Tab 分桶保存内容区状态：TaskCard 的步骤展开态、列表滚动位置都挂在
    // 当前组合树上，切 Tab 时这些 Composable 直接离开组合，单靠 rememberSaveable
    // 会被丢弃（它只在 Activity 重建这类场景由 SaveableStateRegistry 兜底）。
    // 实测「展开步骤 → 切 Tab → 切回」会折回去，所以用 holder 显式接管。
    val tabStateHolder = rememberSaveableStateHolder()

    Surface(
        // 上间距收到 3dp（下间距 12dp）：收起态那一行更贴近 ChatHeader，
        // 视觉上整体上移一点、更聚拢；下间距放宽到 12dp，是因为任务卡和消息区
        // 之间没有分隔线，6dp 时第一条消息几乎贴着卡片下沿，看着像被卡片压住。
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 8.dp),
        color = Card,
        shape = RoundedCornerShape(14.dp),
    ) {
        // 竖向内边距 6dp：收起态已压成单行（摘要并进标题行），整卡就一行标题的高度。
        Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
            // ---- 标题栏：图标 + 标题 + 计数 + 折叠箭头 ----
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp))
                    .clickable { open = !open }.padding(vertical = 1.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // 不用 ImageVector 图标：避免为一个小图标引 icons 依赖，
                // 一个着色圆角块足以承担「这是任务区」的视觉锚点。
                Box(
                    Modifier.size(15.dp).clip(RoundedCornerShape(4.dp)).background(Line),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(Modifier.size(5.dp).background(TextSub, RoundedCornerShape(2.5.dp)))
                }
                Spacer(Modifier.width(7.dp))
                Text(
                    "任务管理", fontSize = 13.sp, color = TextMain,
                    fontWeight = FontWeight.SemiBold,
                )
                // 收起态摘要并进标题行（原来单独占一行，整卡两行高）：
                // 进行中报「任务名 · 进度」，全部完成报「全部 N 个任务已完成」，
                // 放在标题和计数之间，weight 吃剩余宽度、超长截断，计数和箭头寸土不失。
                if (!open && tasks.isNotEmpty()) {
                    val focus = current.firstOrNull { it.current?.state == StepState.RUNNING }
                        ?: current.firstOrNull()
                    val summary = when {
                        focus != null -> "${focus.title} · ${focus.progressText}"
                        history.isNotEmpty() -> "全部 ${history.size} 个任务已完成"
                        else -> ""
                    }
                    if (summary.isNotEmpty()) {
                        Spacer(Modifier.width(8.dp))
                        Text(
                            summary, fontSize = 11.5.sp,
                            color = if (focus != null) TextSub else TextDim,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    } else {
                        Spacer(Modifier.weight(1f))
                    }
                } else {
                    Spacer(Modifier.weight(1f))
                }
                if (tasks.isEmpty()) {
                    // 空态把入口直接搬到标题栏：面板收起时也能一眼看到、一下点到
                    Row(
                        Modifier.clip(RoundedCornerShape(6.dp))
                            .clickable { onAdd() }.padding(horizontal = 6.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("＋", color = TextMain, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.width(3.dp))
                        Text(
                            "添加任务", color = TextMain, fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                } else {
                    Text("${tasks.size}", fontSize = 13.sp, color = TextMain, fontWeight = FontWeight.Medium)
                    Spacer(Modifier.width(5.dp))
                    Text("✓${history.size}", fontSize = 11.sp, color = TextDim)
                    Spacer(Modifier.width(6.dp))
                }
                Text(if (open) "▲" else "▼", fontSize = 11.sp, color = TextDim)
            }

            if (open) {
                Spacer(Modifier.height(2.dp))
                // ---- 三 Tab：平分宽度，选中项加下划线 ----
                Row(Modifier.fillMaxWidth()) {
                    TaskTab("未来任务", future.size, tab == 0, Modifier.weight(1f)) { tab = 0 }
                    TaskTab("当前任务", current.size, tab == 1, Modifier.weight(1f)) { tab = 1 }
                    TaskTab("历史任务", history.size, tab == 2, Modifier.weight(1f)) { tab = 2 }
                }
                Spacer(Modifier.height(2.dp))

                // 内容区自适应高度，上限 168dp，超出内部滚动。
                // 高度严格跟着内容走：1 个任务就一个任务高，5 个任务顶到 168dp 后内部滚动，
                // 既不撑留白也不会无限拉长把消息列表顶出屏。
                Box(Modifier.fillMaxWidth().heightIn(max = 168.dp)) {
                    // 用 tab 作 key 分桶保存：每个 Tab 的卡片展开态、列表滚动位置
                    // 各自记住，切走再切回来还是原样。
                    tabStateHolder.SaveableStateProvider(tab) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                    when (tab) {
                        0 -> {
                            if (future.isEmpty()) {
                                TaskEmptyTip("暂无未来任务，点下面按钮先记一件")
                            } else {
                                future.forEach { t ->
                                    TaskCard(t, onCancel, onRetry, onDelete, onStepState)
                                    Spacer(Modifier.height(6.dp))
                                }
                            }
                            // 只有「未来任务」Tab 提供添加入口：当前/历史里的任务都由
                            // Agent 的 task_create 产生，手动往里插会打乱它的执行节奏。
                            Row(
                                Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                                    .clickable { onAdd() }.padding(vertical = 10.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("＋", color = TextMain, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    "添加未来任务", color = TextMain, fontSize = 12.5.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                        }
                        1 -> {
                            if (current.isEmpty()) TaskEmptyTip("暂无当前任务")
                            else current.forEach { t ->
                                TaskCard(t, onCancel, onRetry, onDelete, onStepState)
                                Spacer(Modifier.height(6.dp))
                            }
                        }
                        else -> {
                            if (history.isEmpty()) TaskEmptyTip("暂无历史任务")
                            else {
                                history.forEach { t ->
                                    TaskCard(t, onCancel, onRetry, onDelete, onStepState)
                                    Spacer(Modifier.height(6.dp))
                                }
                                // 历史会越攒越多，顶满 168dp 的滚动区后翻起来很累，
                                // 给一个一键清空，数量写进文案里让用户点前就知道删多少。
                                Row(
                                    Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                                        .clickable { onClearFinished() }.padding(vertical = 8.dp),
                                    horizontalArrangement = Arrangement.Center,
                                ) {
                                    Text(
                                        "清空全部历史任务（${history.size}）",
                                        color = TextDim, fontSize = 11.5.sp,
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
    }
}

/** Tab 项：标签 + 计数 + 选中下划线。不用 Material3 TabRow，样式可控且不受主题影响。 */
@Composable
internal fun TaskTab(
    label: String,
    count: Int,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Column(
        // 竖向内边距 3dp → 1dp、下划线间距 2dp → 1dp：Tab 行再压一档（约 30dp → 23dp）。
        // 点击区仍有整行宽度 + 文字高度兜底，不至于难点中。
        modifier.clip(RoundedCornerShape(6.dp)).clickable { onClick() }.padding(vertical = 1.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            "$label ($count)",
            color = if (selected) AccentDeep else TextDim,
            fontSize = 12.5.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        )
        Spacer(Modifier.height(1.dp))
        Box(
            Modifier.width(22.dp).height(2.dp).background(
                if (selected) TextMain else Color.Transparent,
                RoundedCornerShape(1.dp),
            ),
        )
    }
}

/** 空 Tab 的占位提示：居中淡字，避免用户以为面板坏了 */
@Composable
internal fun TaskEmptyTip(text: String) {
    // 空态只留一行文字：之前是「34dp 图标块 + 10dp 间距 + 文字」约 86dp 高，
    // 用户反馈那个灰方块图标多余、且空展开占地方遮挡对话。
    // 现已去掉图标与间距，高度塌到约 38dp——无任务时面板最小展开，尽量不遮挡消息，
    // 有任务时 TaskCard 照常按内容高度显示，不受此处影响。
    Box(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = TextDim, fontSize = 12.sp)
    }
}

/** 单个任务卡片：标题 + 进度 + 耗时 + 操作按钮 + 可展开的步骤清单 */
@Composable
internal fun TaskCard(
    task: TaskItem,
    onCancel: (Long) -> Unit,
    onRetry: (Long) -> Unit,
    onDelete: (Long) -> Unit,
    onStepState: (Long, Int, StepState) -> Unit,
) {
    // 步骤展开态用 rememberSaveable：切 Tab、来新消息、旋屏都不该把用户摊开的步骤又折回去
    var open by rememberSaveable(task.id) { mutableStateOf(false) }
    var expandedStep by rememberSaveable(task.id) { mutableStateOf(-1) }
    val bad = task.finished && task.failedCount > 0
    val running = task.current?.state == StepState.RUNNING
    val dot = when {
        bad -> Danger
        task.finished -> Accent
        running -> Accent
        else -> Warn
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = CardAlt,
        border = androidx.compose.foundation.BorderStroke(1.dp, Line),
    ) {
        // 内边距 10dp → 6dp：用户反馈子任务框「留白太多、占太高」。
        // 原来「标题行 / 进度条 / 操作行」三层各占一段、层与层之间还各有 6~8dp 空隙，
        // 一个只有 0/6 进度的任务就吃掉约 85dp。现在进度条与操作行并成一行，
        // 整张卡塌到约 46dp。
        Column(Modifier.padding(start = 12.dp, end = 10.dp, top = 6.dp, bottom = 6.dp)) {
            // 标题行：点整行展开/收起步骤
            Row(
                Modifier.fillMaxWidth().clickable { open = !open },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(8.dp).background(dot, CircleShape))
                Spacer(Modifier.width(8.dp))
                Text(
                    task.title,
                    fontSize = 13.sp, color = TextMain, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    buildString {
                        append(if (task.finished) task.statusText else "${task.statusText} · ${task.progressText}")
                        task.durationText?.let { append(" · ").append(it) }
                    },
                    fontSize = 12.sp, color = if (bad) Danger else TextSub,
                )
            }
            Spacer(Modifier.height(5.dp))
            // 进度条与操作按钮同一行：进度条吃掉剩余宽度，操作贴右边——
            // 省掉一整行高度，视觉上也不再是「一条空荡荡的进度 + 左下角一大片空白」。
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LinearProgressIndicator(
                    progress = task.progress,
                    modifier = Modifier.weight(1f),
                    height = 4.dp,
                    colors = ProgressIndicatorDefaults.progressIndicatorColors(
                        foregroundColor = if (bad) Danger else Accent,
                        backgroundColor = Line,
                    ),
                )
                if (running || task.failedCount > 0) {
                    Spacer(Modifier.width(8.dp))
                    if (running) {
                        TaskAction("取消", Danger) { onCancel(task.id) }
                    }
                    if (task.failedCount > 0) {
                        TaskAction("重试", TextMain) { onRetry(task.id) }
                    }
                }
                Spacer(Modifier.width(6.dp))
                TaskAction("删除", TextDim) { onDelete(task.id) }
            }
            // 步骤清单：点某一步展开详情，展开后可手动改这一步的状态
            if (open) {
                Spacer(Modifier.height(6.dp))
                task.steps.forEachIndexed { i, stp ->
                    val (mark, markColor) = when (stp.state) {
                        StepState.DONE -> "✓" to Accent
                        StepState.FAILED -> "✕" to Danger
                        StepState.RUNNING -> "▶" to Warn
                        StepState.PENDING -> "○" to TextDim
                    }
                    val isOpen = expandedStep == i
                    val failed = stp.state == StepState.FAILED
                    Column(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp))
                            .clickable { expandedStep = if (isOpen) -1 else i }
                            .padding(vertical = 3.dp),
                    ) {
                        Row(verticalAlignment = Alignment.Top) {
                            Text(mark, fontSize = 13.sp, color = markColor,
                                modifier = Modifier.width(16.dp))
                            Text(
                                "${i + 1}. ${stp.title}",
                                fontSize = 13.sp,
                                color = when {
                                    failed -> Danger
                                    stp.state == StepState.DONE -> TextDim
                                    else -> TextMain
                                },
                                modifier = Modifier.weight(1f),
                            )
                            // 每步耗时：一眼看出是哪一步在拖时间
                            stp.durationMs?.let { d ->
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    TaskLogic.formatDuration(d),
                                    fontSize = 11.sp, color = TextDim,
                                )
                            }
                        }
                        if (isOpen) {
                            Spacer(Modifier.height(5.dp))
                            Column(
                                Modifier.fillMaxWidth()
                                    .background(CardAlt, RoundedCornerShape(6.dp))
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                            ) {
                                if (failed) {
                                    Text(
                                        "失败原因",
                                        fontSize = 11.sp, color = Danger,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Spacer(Modifier.height(2.dp))
                                }
                                Text(
                                    stp.detail
                                        ?: if (failed) "没有记录失败原因" else "这一步没有记录详情",
                                    fontSize = 11.sp,
                                    color = when {
                                        failed -> Danger
                                        stp.detail != null -> TextSub
                                        else -> TextDim
                                    },
                                )
                                Spacer(Modifier.height(6.dp))
                                // 步骤级操作：模型卡住时用户能自己收口，不用整任务重跑
                                Row(
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End,
                                ) {
                                    when (stp.state) {
                                        StepState.RUNNING -> {
                                            StepBtn("完成", Accent) {
                                                onStepState(task.id, i, StepState.DONE)
                                            }
                                            Spacer(Modifier.width(6.dp))
                                            StepBtn("失败", Danger) {
                                                onStepState(task.id, i, StepState.FAILED)
                                            }
                                        }
                                        StepState.PENDING -> StepBtn("开始", TextMain) {
                                            onStepState(task.id, i, StepState.RUNNING)
                                        }
                                        else -> StepBtn("重做", TextDim) {
                                            onStepState(task.id, i, StepState.PENDING)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 任务卡片上的文字按钮（取消/重试/删除） */
@Composable
internal fun TaskAction(label: String, color: Color, onClick: () -> Unit) {
    Text(
        label,
        fontSize = 11.sp, color = color, fontWeight = FontWeight.Medium,
        // 4dp → 2dp 竖向内边距：按钮贴在进度条同一行，不需要那么厚的可点区
        modifier = Modifier.clip(RoundedCornerShape(6.dp))
            .clickable { onClick() }
            .padding(horizontal = 7.dp, vertical = 2.dp),
    )
}

/** 步骤行里的紧凑按钮：比 TaskAction 更小一号，缩在步骤详情块右下角不抢视线 */
@Composable
internal fun StepBtn(label: String, color: Color, onClick: () -> Unit) {
    Text(
        label,
        fontSize = 11.sp, color = color, fontWeight = FontWeight.Medium,
        modifier = Modifier
            .clip(RoundedCornerShape(5.dp))
            .background(color.copy(alpha = 0.10f))
            .clickable { onClick() }
            .padding(horizontal = 9.dp, vertical = 3.dp),
    )
}

/**
 * 一个「步骤」：思考块（上方，默认折叠）+ 助手正文 + 工具统计行 + 可展开的工具详情。
 * 阅读顺序与真实流程对齐：我发消息 → 你想 → 你回答；思考只在上方出现一次，
 * 统计行只报工具数与失败数，点开看每一步 ToolBlock，避免细节刷屏。
 */
@Composable
internal fun StepBlock(
    assistant: UiMessage,
    tools: List<UiMessage>,
    index: Int,
    streaming: Boolean,
    isLastAssistant: Boolean,
    onCopy: (String) -> Unit,
    onRetry: (() -> Unit)?,
    onDelete: (() -> Unit)? = null,
    // 运行中自动展开：否则工具细节收在「调用 N 个工具」一行里，
    // 用户只能干等，看不出已经做完哪几步
    autoExpand: Boolean = false,
    // 点生成出来的图 → 全屏查看。漏传的表现是图能看见但点不开。
    onPreviewImages: ((List<String>, Int) -> Unit)? = null,
) {
    // 展开状态按 index 记忆：各步骤互不干扰，重组不丢；
    // autoExpand 变化时重置（开跑铺开、跑完收起）
    var open by remember(index, autoExpand) { mutableStateOf(autoExpand) }
    val failCount = tools.count { !it.toolOk }
    Column(Modifier.fillMaxWidth()) {
        // 思考在回答之上：流程顺序是「我发消息 → 你想 → 你回答」，
        // 思考块放正文上方才符合这个阅读顺序；默认折叠，点一下才展开占版面。
        if (assistant.reasoning.isNotBlank()) {
            Box(Modifier.padding(bottom = MsgSpace.beforeBubble)) {
                ReasoningBlock(assistant.reasoning, streaming, assistant.reasoningMs)
            }
        }
        // 正文（进展消息）：ColorOS 助手气泡，纯白无描边，支持长按自由选中复制。
        // 中间步骤只有思考没有正文时不画气泡——否则出现一个空白色块。
        if (assistant.text.isNotBlank()) {
        CopyLongPressBox {
            Surface(color = Card, shape = BubbleShape, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(horizontal = 15.dp, vertical = 13.dp)) {
                    MdText(assistant.text, cursor = streaming)
                }
            }
        }
        }
        // 统计行：思考已在正文上方，这里只报工具进度（调用 N 个 · N 个失败 ›）
        if (tools.isNotEmpty()) {
            // 统计行与气泡之间留 6dp：原来紧贴气泡底边，视觉上像气泡的一部分
            Box(Modifier.padding(top = MsgSpace.afterBubble))
            StepStatRow(
                toolCount = tools.size,
                failCount = failCount,
                open = open,
                onToggle = { open = !open },
            )
        }
        // 消息操作图标条（复制 / 重答）
        MsgIcons(
            onCopy = { onCopy(assistant.text) },
            onEdit = null,
            onRetry = onRetry,
            onDelete = onDelete,
        )
        // 展开：每一步工具详情（思考已移到上方，这里不再重复一份）
        if (open) {
            Column(
                Modifier.padding(top = MsgSpace.inside),
                verticalArrangement = Arrangement.spacedBy(MsgSpace.inside),
            ) {
                // showArtifact=false：产物已在折叠区外统一画，这里再画会重复
                tools.forEach { t -> ToolBlock(t, autoExpand = false, showArtifact = false) }
            }
        }
        // 生图/生视频的产物必须画在折叠区外面。
        // 收起态下上面的 forEach 不会执行，ToolBlock 压根不被 compose，
        // MediaArtifact 也就跟着不存在——表现就是「工具跑成功了，但消息里看不到图」。
        // 产物是这一步的实际结果，比任何统计行都该露在明面上。
        tools.forEach { t -> MediaArtifact(t.text, onClick = onPreviewImages) }
    }
}

/** 步骤统计行：把这一步调用的工具数与失败数概括成一行，点开看每步工具详情。 */
@Composable
internal fun StepStatRow(
    toolCount: Int,
    failCount: Int,
    open: Boolean,
    onToggle: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable { onToggle() }
            .padding(horizontal = 6.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(6.dp).clip(CircleShape)
                .background(if (failCount > 0) Danger else Accent)
        )
        Spacer(Modifier.width(7.dp))
        Text(
            text = buildString {
                append("调用 $toolCount 个工具")
                if (failCount > 0) append(" · $failCount 个失败")
            },
            color = TextDim,
            fontSize = 11.sp,
        )
        Spacer(Modifier.weight(1f))
        Text(
            if (open) "收起" else "详情",
            color = TextMain,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

