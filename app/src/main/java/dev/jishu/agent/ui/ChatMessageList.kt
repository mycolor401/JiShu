package dev.jishu.agent.ui

import android.content.Intent
import android.content.Context
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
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
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Upload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import dev.jishu.agent.core.formatElapsed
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

/**
 * 消息列表：空态 / 「加载更早」出口 / 分组渲染（工具结果折成一张卡）/ 流式占位 / 续写提示。
 * 从 ChatScreen 主体拆出：这是主体里最大的一块，独立后主函数只剩状态声明与弹窗调度。
 */
@Composable
internal fun MessageList(
    state: AppState,
    groups: List<MsgGroup>,
    listState: LazyListState,
    modifier: Modifier = Modifier,
    focusMgr: FocusManager,
    clipboard: ClipboardManager,
    onSetCopyTarget: (CopyTarget?) -> Unit,
    onPickQuick: (String) -> Unit,
    onPreviewImages: ((List<String>, Int) -> Unit)? = null,
    onOpenFile: ((Attachment) -> Unit)? = null,
) {
    // 最后一条助手消息的下标，供「末条显示重答按钮/打字光标」判断。
    //
    // 原来这个判断直接写在每个 item 的 lambda 里：state.session.messages.indexOfLast {...}
    // 对整条列表线性扫描，而它被调了两次、又被每个 Step 组各调两次——流式输出时
    // 每 60ms 一次重组，列表 N 条就是 O(N²)。这里提到列表外只算一次，列表增长时
    // 单帧成本从平方降到线性。
    val lastAssistantIdx = remember(groups) {
        var last = -1
        // 跳过本地提示行：否则「已手动停止」会被当成最后一条助手回复，
        // 「重答」按钮就挂到那条灰字上了。
        for (i in state.session.messages.indices) {
            val m = state.session.messages[i]
            if (m.role == Role.ASSISTANT && m.note.isBlank()) last = i
        }
        last
    }

    LazyColumn(
        modifier.fillMaxWidth(),
        state = listState,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 归档摘要卡：压缩只影响「模型看到多少」，原文一条不少地留在下面。
        // 放在列表最顶部而不是插进消息流中间——它不属于任何一轮对话，
        // 混进去会让「重新编辑」「删除第 N 条」这些按下标操作的功能错位。
        if (state.session.compactDigest.isNotBlank()) {
            item(key = "compact-digest", contentType = "digest") {
                CompactSummaryBlock(state.session.compactDigest, state.session.compactArchivedCount)
            }
        }
        // loading 期间不显示空会话引导：消息还在后台加载，EmptyState 露一下就被顶掉，
        // 是一次明显的闪烁。加载完 loading 置 false，该显示引导时自然会显示。
        // 加载中给骨架而不是留白：一片空白分不清「在加载」还是「会话本来就空」。
        if (state.session.messages.isEmpty()) {
            if (state.loading) {
                item(key = "skeleton", contentType = "skeleton") { ChatSkeleton() }
            } else {
                item {
                    EmptyState(
                        onPick = onPickQuick,
                        configured = state.prefs.isConfigured(),
                        onOpenSettings = { state.shell.tabRequest = 3 },
                    )
                }
            }
        }
        // 连续的工具结果折成「一次执行」的卡片：一轮里调了 5 个工具时，
        // 不再刷 5 张单卡把对话冲散，只给一行汇总，点开才看细节。
        //
        // key 用消息自带的稳定 id（不是下标）：撤回末条/重新生成会替换列表尾部，
        // 下标当 key 会让「展开中的工具卡」这类 local state 落到接替位置的新消息上。
        // contentType 按组的种类区分，避免 Compose 把 Step 的槽位复用给 One 导致状态串台。
        itemsIndexed(groups, key = { _, g -> g.key }, contentType = { _, g ->
            when (g) {
                is MsgGroup.Step -> "step"
                is MsgGroup.Tools -> "tools"
                else -> "one"
            }
        }) { _, g ->
            when (g) {
                is MsgGroup.Step -> {
                    StepBlock(
                        assistant = g.assistant,
                        tools = g.tools,
                        index = g.index,
                        streaming = false,
                        isLastAssistant = g.index == lastAssistantIdx,
                        onLongPress = { at, r ->
                            focusMgr.clearFocus()
                            if (g.assistant.text.isNotBlank())
                                onSetCopyTarget(CopyTarget(g.index, g.assistant.text, at, r, user = false))
                        },
                        onCopy = { txt ->
                            if (txt.isNotBlank()) {
                                clipboard.setText(AnnotatedString(txt))
                                state.shell.notice = "已复制 ${txt.length} 字"
                            }
                        },
                        onRetry = if (!state.turn.busy && g.index == lastAssistantIdx)
                            ({ state.regenerate() }) else null,
                        onDelete = { state.deleteMessage(g.index) },
                    )
                    return@itemsIndexed
                }
                is MsgGroup.Tools -> {
                    ToolRunBlock(g.items)
                    return@itemsIndexed
                }
                else -> Unit
            }
            val m = (g as MsgGroup.One).msg
            val i = g.index
            // 只有用户消息能「重新编辑」，且运行中禁用以避免把正在执行的上下文抽掉
            val editAction: (() -> Unit)? =
                if (m.role == Role.USER && !state.turn.busy) ({ state.recallUser(i) }) else null
            // 「重答」只挂在最后一条助手回复上，避免对历史消息误操作
            val retryAction: (() -> Unit)? =
                if (m.role == Role.ASSISTANT && !state.turn.busy && i == lastAssistantIdx)
                    ({ state.regenerate() }) else null
            MessageRow(
                m,
                index = i,
                cfg = state.themeConfig,
                // 长按：先收键盘（别让键盘压住浮条），再按触点定位浮条
                onLongPress = { at, r ->
                    focusMgr.clearFocus()
                    if (m.text.isNotBlank()) {
                        onSetCopyTarget(CopyTarget(i, m.text, at, r, user = m.role == Role.USER))
                    }
                },
                onCopy = { txt ->
                    if (txt.isNotBlank()) {
                        clipboard.setText(AnnotatedString(txt))
                        state.shell.notice = "已复制 ${txt.length} 字"
                    }
                },
                onEdit = editAction,
                onRetry = retryAction,
                onDelete = { state.deleteMessage(i) },
                onPreviewImages = onPreviewImages,
                onOpenFile = onOpenFile,
            )
        }
        // 工具执行中占位：runningTool 非空时列表底部挂一张呼吸卡片，
        // 显示"正在跑哪个工具+参数"，工具结束这条消失、结果卡片顶上——
        // 用户能直接看到 Agent 干活轮到哪一步，不用盯顶栏那行小字。
        if (state.turn.runningTool.isNotEmpty()) {
            item(key = "running-tool-card") { RunningToolRow(state) }
        }
        // 流式气泡：判据只用 state.turn.busy，绝不在这里读 state.turn.streamingText。
        // 只要 LazyColumn 的 content lambda 里出现一次 streamingText 读取，每来一批增量（40ms）
        // 整段 DSL 就失效重跑：重新遍历全部消息、重建每个 item 的 lambda。
        //
        // 进一步：内容交给 LiveStreamSlot，由它自己读 streamingText。
        // 原来的 StreamingRow(state) 虽然也让 content lambda 不读流式状态，
        // 但它自己直接在 item 作用域里读——失效范围仍会覆盖这个 item 的完整内容树，
        // 长对话里每 40ms 重建一次流式气泡的开销依然可观。现在读状态的位置下沉了一层，
        // 失效范围收窄到 LiveStreamSlot 内部，item 骨架（key、size）保持不变。
        if (state.turn.busy) item(key = "live-stream") { LiveStreamSlot(state) }

        // 上一轮结束时模型想继续说但被轮次上限截断：给一个明确的「继续」入口，
        // 而不是只在提示条里让用户自己去想该说什么。
        // 轮次上限、长度截断都走同一个入口：续跑不新增用户消息，历史里不会多出一条「继续」
        val last = state.session.messages.lastOrNull()
        if (!state.turn.busy && (state.turn.turnLimitHit || state.turn.lastTruncated) && last != null &&
            last.role == Role.ASSISTANT && last.text.isNotBlank()
        ) {
            item { ContinueRow(onContinue = { state.continueWriting() }) }
        }
    }
}

/**
 * 流式中的最后一条消息，或「等待条」。
 *
 * 单独拆成 Composable 只有一个目的：让 state.turn.streamingText 的读取发生在这里，
 * 而不是发生在 LazyColumn 的 content lambda 里。重组范围因此从
 * 「整个 ChatScreen + 整段列表 DSL」收缩到「这一个气泡」。
 * 流式掉帧在 UI 侧剩下的最大一块开销就是这个重组范围，不是滚动本身。
 *
 * 调用结构会随内容在 MessageRow / BusyRow 之间切换，Compose 按 group 位置处理这种分支，
 * 不会报错，也不需要额外处理。
 */
/**
 * 等待条（思考/工具执行中）的耗时包装层。
 *
 * 与 RunningToolRow 同样的理由：clockTick 每秒变一次，读取点必须关在最小范围里。
 * 直接写在 StreamingRow 里会让整个流式气泡每秒重组一次，长任务跑几分钟就是白白掉帧。
 *
 * 口径用 turnStartedAt（本回合起点）：等待条回答的是「这次任务跑了多久」，
 * 单个工具的耗时另由消息流里的 RunningToolCard 负责，两处不重复。
 */
@Composable
internal fun BusyRowElapsed(state: AppState) {
    val tick = state.turn.clockTick
    val elapsed = if (state.turn.turnStartedAt > 0) (tick - state.turn.turnStartedAt).coerceAtLeast(0L) else 0L
    BusyRow(
        state.turn.runningTool,
        state.turn.progressIteration,
        state.turn.progressMax,
        elapsedMs = elapsed,
        onCancel = { state.shell.showStopConfirm = true },
    )
}

/**
 * 流式气泡：**只读流式相关的那几个状态**。
 *
 * 为什么单独抽成一个重组域：原来它是 MessageList 里的一句 `StreamingRow(state)`，
 * 而 StreamingRow 读 streamingText —— Compose 的失效范围是「读取状态的那个重组作用域」，
 * 于是每 40ms 刷一次流式文本，整个 MessageList（含全部历史气泡的 item lambda）跟着失效重建。
 *
 * 现在 LazyColumn 的 item 内容只会调用 LiveStreamSlot，它内部再读 streamingText：
 * 失效范围收缩到这一个槽位，历史消息的 item 不动。
 */
@Composable
private fun LiveStreamSlot(state: AppState) {
    val text = state.turn.streamingText
    val reasoning = state.turn.streamingReasoning
    val runningTool = state.turn.runningTool
    val tick = state.turn.clockTick
    val startedAt = state.turn.turnStartedAt
    val progressIteration = state.turn.progressIteration
    val progressMax = state.turn.progressMax
    val theme = state.themeConfig
    if (text.isEmpty() && reasoning.isEmpty()) {
        val elapsed = if (startedAt > 0) (tick - startedAt).coerceAtLeast(0L) else 0L
        BusyRow(
            runningTool,
            progressIteration,
            progressMax,
            elapsedMs = elapsed,
            onCancel = { state.shell.showStopConfirm = true },
        )
        return
    }
    MessageRow(
        UiMessage(
            Role.ASSISTANT,
            text.ifEmpty { "（推理中…）" },
            reasoning = reasoning,
        ),
        streaming = true,
        cfg = theme,
    )
}

@Composable
internal fun StreamingRow(state: AppState) {
    val text = state.turn.streamingText
    val reasoning = state.turn.streamingReasoning
    // 还没吐出正文（纯推理中 / 刚发起请求）：显示工具进度等待条
    if (text.isEmpty() && reasoning.isEmpty()) {
        BusyRowElapsed(state)
        return
    }
    MessageRow(
        UiMessage(
            Role.ASSISTANT,
            text.ifEmpty { "（推理中…）" },
            reasoning = reasoning,
        ),
        streaming = true,
        cfg = state.themeConfig,
    )
}

/** 思考等级的中文短标签（顶部 chip 用，越短越好）。 */
internal fun thinkLabel(v: String): String = when (v) {
    "low" -> "低"
    "medium" -> "中"
    "high" -> "高"
    else -> "关"
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun MessageRow(
    m: UiMessage,
    streaming: Boolean = false,
    index: Int = -1,
    cfg: ThemeConfig = ThemeConfig(),
    selected: Boolean = false,
    onLongPress: ((IntOffset, androidx.compose.ui.geometry.Rect) -> Unit)? = null,
    onSelBounds: ((androidx.compose.ui.geometry.Rect) -> Unit)? = null,
    onCopy: ((String) -> Unit)? = null,
    onEdit: (() -> Unit)? = null,
    onRetry: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
    onPreviewImages: ((List<String>, Int) -> Unit)? = null,
    onOpenFile: ((Attachment) -> Unit)? = null,
) {
    val focus = LocalFocusManager.current
    // 气泡下方一枚克制的图标条（复制 / 重新编辑 / 重答），不做长按浮层

    when (m.role) {
        Role.USER -> Column(
            Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.End,
        ) {
            // 图片在气泡上方单独展示：整屏最宽 290dp，最多并排 3 张
            if (m.images.isNotEmpty()) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(bottom = if (m.text.isBlank()) 0.dp else 6.dp),
                ) {
                    m.images.take(3).forEachIndexed { idx, path ->
                        val bmp = remember(path) { Images.thumbnail(path, 320) }
                        val shape = RoundedCornerShape(14.dp)
                        if (bmp != null) {
                            Image(
                                bmp.asImageBitmap(),
                                contentDescription = "附图",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .size(104.dp)
                                    .clip(shape)
                                    .clickable { onPreviewImages?.invoke(m.images, idx) },
                            )
                        } else {
                            // 解码失败兜底：不能一片空白让用户以为没发出去，
                            // 给个占位(图标+扩展名)，点了照样进查看器看失败原因
                            Box(
                                Modifier
                                    .size(104.dp)
                                    .clip(shape)
                                    .background(CardAlt)
                                    .clickable { onPreviewImages?.invoke(m.images, idx) },
                                contentAlignment = Alignment.Center,
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Icon(
                                        Icons.Filled.BrokenImage,
                                        null,
                                        tint = TextDim,
                                        modifier = Modifier.size(22.dp),
                                    )
                                    Text(
                                        "加载失败",
                                        color = TextDim,
                                        fontSize = 10.sp,
                                        modifier = Modifier.padding(top = 3.dp),
                                    )
                                }
                            }
                        }
                    }
                    if (m.images.size > 3) {
                        Box(
                            Modifier.size(104.dp).clip(RoundedCornerShape(14.dp)).background(CardAlt),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("+${m.images.size - 3}", color = TextSub, fontSize = 14.sp)
                        }
                    }
                }
            }
            // 文件附件在图片下方展示：图标 + 文件名 + 大小，让用户一眼看到自己发了什么
            if (m.files.isNotEmpty()) {
                Column(
                    Modifier.padding(bottom = if (m.text.isBlank()) 0.dp else 6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    m.files.forEach { f ->
                        Row(
                            Modifier
                                .widthIn(max = 290.dp)
                                .background(CardAlt, RoundedCornerShape(12.dp))
                                // 点了能打开：APK 调起安装、文本应用内预览、其余交系统应用
                                .clickable { onOpenFile?.invoke(f) }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Outlined.Description, null, tint = AccentDeep, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    f.name,
                                    color = TextMain,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val sz = f.sizeText()
                                if (sz.isNotEmpty()) {
                                    Text(sz, color = TextDim, fontSize = 10.sp)
                                }
                            }
                        }
                    }
                }
            }
            if (m.text.isNotBlank()) {
                // 用户气泡也能长按自由选中复制：绿底上用半透明白色高亮，避免默认蓝色看不清
                CopyLongPressBox(
                    keyword = m.text,
                    selected = selected,
                    borderColor = Accent,
                    shape = BubbleShape,
                    onLongPress = { at, r -> onLongPress?.invoke(at, r) },
                    onBounds = { r -> onSelBounds?.invoke(r) },
                ) {
                    Text(
                        m.text,
                        color = Color.White,
                        fontSize = 15.sp,
                        lineHeight = (23 * cfg.lineHeightScale).sp,
                        letterSpacing = 0.2.sp,
                        modifier = Modifier
                            .widthIn(max = 290.dp)
                            .background(Accent, BubbleShape)
                            .padding(horizontal = 15.dp, vertical = 11.dp),
                    )
                }
                MsgIcons(
                    onCopy = onCopy?.let { c -> { c(m.text) } },
                    onEdit = onEdit,
                    onRetry = null,
                    onDelete = onDelete,
                )
            }
        }

        Role.ASSISTANT -> Column(Modifier.fillMaxWidth()) {
            if (m.reasoning.isNotBlank()) {
                ReasoningBlock(m.reasoning, streaming, m.reasoningMs)
            }
            // ColorOS 助手气泡：纯白、无描边，靠对称大圆角和留白跟页面分开
            CopyLongPressBox(
                keyword = m.text,
                selected = selected,
                borderColor = Accent,
                shape = BubbleShape,
                onLongPress = { at, r -> onLongPress?.invoke(at, r) },
                onBounds = { r -> onSelBounds?.invoke(r) },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = if (m.reasoning.isNotBlank()) 8.dp else 0.dp),
            ) {
                Surface(color = Card, shape = BubbleShape, modifier = Modifier.fillMaxWidth()) {
                    Column(
                        Modifier.padding(horizontal = 15.dp, vertical = 13.dp),
                    ) {
                        MdText(m.text, cursor = streaming)
                    }
                }
            }
            FileCards(m.text)
            MsgIcons(
                onCopy = onCopy?.let { c -> { c(m.text) } },
                onEdit = null,
                onRetry = onRetry,
            )
        }

        Role.TOOL -> ToolBlock(m, cfg)

        // 压缩摘要：单独一张可展开卡片，告诉用户「早期对话被折成了摘要」而不是丢了
        Role.SYSTEM -> CompactSummaryBlock(m.text)

        else -> Unit
    }
}

/**
 * 归档摘要卡片：早期对话被折进摘要后，展示在列表顶部。
 *
 * 关键信息是「原文没丢」：压缩只决定模型这轮看到多少，
 * 下面的消息列表仍然是完整的。旧实现是删掉原文只留摘要，用户翻不到也没有备份，
 * 文案必须把这一点说清楚，否则用户会以为历史被清了。
 *
 * 默认折叠只露标题，点一下展开摘要全文——不让一条长摘要把最新对话挤出视口。
 * 文本截断到 4000 字，防 Compose 单节点高度上限崩溃。
 */
@Composable
internal fun CompactSummaryBlock(text: String, archivedCount: Int = 0) {
    var open by remember { mutableStateOf(false) }
    Surface(
        color = CardAlt,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable { open = !open },
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("📦", fontSize = 14.sp)
                Spacer(Modifier.width(7.dp))
                Text(
                    if (archivedCount > 0) "前 $archivedCount 条已归档为摘要（原文仍在下方）"
                    else "早期对话已归档为摘要（原文仍在下方）",
                    color = TextSub,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    if (open) "收起" else "展开",
                    color = Accent,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
            if (open && text.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                // 摘要是 compressAt 生成的结构化文本（用户需求 / 执行过的操作 / 关键结论），
                // 截到 4000 字：再长可能撞 Compose 单节点 262143px 高度上限直接崩。
                Text(
                    text.take(4000),
                    color = TextSub,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                )
            }
        }
    }
}

/**
 * 气泡下方的小图标操作条：复制 / 重新编辑 / 重答。
 * 只放图标不铺文字，鼠标/手指点一下就执行，比长按浮层更容易被发现，也不会每条消息拖一行灰字。
 */
@Composable
internal fun MsgIcons(
    onCopy: (() -> Unit)?,
    onEdit: (() -> Unit)?,
    onRetry: (() -> Unit)?,
    onDelete: (() -> Unit)? = null,
) {
    if (onCopy == null && onEdit == null && onRetry == null && onDelete == null) return
    Row(
        Modifier.padding(top = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(1.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onCopy != null) MsgIcon(Icons.Outlined.ContentCopy, "复制", onCopy)
        if (onEdit != null) MsgIcon(Icons.Outlined.Edit, "重新编辑", onEdit)
        if (onRetry != null) MsgIcon(Icons.Outlined.Refresh, "重答", onRetry)
        if (onDelete != null) MsgIcon(Icons.Outlined.Delete, "删除", onDelete)
    }
}

@Composable
internal fun MsgIcon(icon: ImageVector, label: String, onClick: () -> Unit) {
    Box(
        Modifier
            .size(26.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon,
            contentDescription = label,
            tint = TextDim.copy(alpha = 0.8f),
            modifier = Modifier.size(15.dp),
        )
    }
}

@Composable
internal fun ReasoningBlock(reasoning: String, streaming: Boolean, ms: Long = 0) {
    // 默认折叠：思考内容只在用户主动要看时才占版面，和主回答抢注意力没必要
    var expanded by remember { mutableStateOf(false) }
    Surface(
        color = CardAlt,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth().clickable { expanded = !expanded },
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (streaming) "思考中…" else buildString {
                        append("思考过程 · ").append(formatCharCount(reasoning.length))
                        // 「想了多久」是判断模型档位是否划算的直接依据，隐藏它等于让用户盲选
                        if (ms > 0) append(" · ").append(formatThoughtMs(ms))
                    },
                    color = TextDim,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Medium,
                )
                Spacer(Modifier.weight(1f))
                Text(
                    if (expanded) "收起" else "展开",
                    color = AccentDeep,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
            if (expanded) {
                Box {
                    // 思考内容也要能长按选中复制（和正文/代码块一致）——
                    // 之前是裸 Text，长按没反应，用户没法把推理过程复制出去
                    SelectionContainer {
                        Text(
                            reasoning,
                            color = TextDim,
                            fontSize = 11.5.sp,
                            lineHeight = 17.sp,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 300.dp)
                                .verticalScroll(rememberScrollState())
                                .padding(top = 5.dp),
                        )
                    }
                }
            }
        }
    }
}

/**
 * 工具返回普遍很长（日志、源码、dump），默认只留一行摘要：
 * 工具名 + 成败 + 输出量级 + 首个非空行，点开才看全文并限高滚动。
 */
/**
 * 工具执行中占位卡片的外层包装。
 *
 * 为什么不让 LazyColumn 的 item 里直接调 RunningToolCard：
 * 耗时数字要每秒刷新，唯一会变的是 state.turn.clockTick。把 clockTick 的读取
 * 关在这一个 Composable 里，每秒重组的就只有这张卡片，不会牵动整段列表 DSL，
 * 也不会因为新增一个 ticking 的读取点而重跑 MessageList 的 item lambda。
 */
@Composable
internal fun RunningToolRow(state: AppState) {
    val tick = state.turn.clockTick
    val elapsed = if (state.turn.toolStartedAt > 0) (tick - state.turn.toolStartedAt).coerceAtLeast(0L) else 0L
    RunningToolCard(state.turn.runningTool, state.turn.runningToolArgs, elapsed, state.turn.runningToolCount)
}

/**
 * 工具执行中占位卡片：呼吸圆点 + 工具名 + 参数摘要。
 * 与已完成卡片的区别：状态点是脉冲动画(不是静态色点)，没有"成功/失败"。
 * 工具名右侧带实时耗时：跑长命令（构建、下载）时，只有一个在动的数字能说明它没卡死。
 */
@Composable
internal fun RunningToolCard(
    name: String,
    argsPreview: String,
    elapsedMs: Long = 0L,
    parallel: Int = 1,
) {
    val transition = rememberInfiniteTransition(label = "running")
    val alpha by transition.animateFloat(
        initialValue = 0.25f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(700, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "pulse",
    )
    Surface(
        color = Card,
        shape = RoundedCornerShape(14.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, Accent.copy(alpha = 0.4f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 9.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(Accent.copy(alpha = alpha))
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    name,
                    color = TextMain,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                // 并行批次：卡片只留得下一个工具名，不标出来就会被误读成「只有一个工具在跑」
                if (parallel > 1) {
                    Text(
                        "等 $parallel 个",
                        color = Accent.copy(alpha = 0.8f),
                        fontSize = 10.sp,
                        maxLines = 1,
                        modifier = Modifier.padding(start = 6.dp),
                    )
                }
                Text(
                    if (elapsedMs > 0) "执行中 · ${formatElapsed(elapsedMs)}" else "执行中…",
                    color = Accent,
                    fontSize = 10.sp,
                    maxLines = 1,
                    modifier = Modifier.padding(start = 7.dp),
                )
            }
            if (argsPreview.isNotBlank()) {
                Text(
                    argsPreview.take(120),
                    color = TextDim,
                    fontSize = 10.5.sp,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 15.dp, top = 3.dp),
                )
            }
        }
    }
}

@Composable
internal fun ToolBlock(m: UiMessage, cfg: ThemeConfig = ThemeConfig()) {
    var expanded by remember { mutableStateOf(false) }
    val ok = m.toolOk
    val tone = if (ok) Accent else Danger
    val name = m.toolName ?: "tool"
    val summary = remember(m.text) {
        val lines = m.text.lineSequence().map { it.trim() }.filter { it.isNotBlank() }.toList()
        // 跳过 exit=0 / --- stdout --- 这类工具自带的头，摘要留给真正的内容
        val pick = lines.firstOrNull { l ->
            !l.startsWith("exit=") && !l.startsWith("---") &&
                !l.startsWith("stdout", true) && !l.startsWith("stderr", true)
        } ?: lines.firstOrNull().orEmpty()
        pick.replace(Regex("\\s+"), " ").take(80)
    }
    Surface(
        color = Card,
        shape = RoundedCornerShape(14.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, Line),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column {
            Row(
                Modifier.fillMaxWidth().clickable { expanded = !expanded }
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(7.dp).clip(CircleShape).background(tone))
                Spacer(Modifier.width(8.dp))
                Text(
                    name,
                    color = TextMain,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    if (ok) "成功" else "失败",
                    color = tone,
                    fontSize = 10.sp,
                    modifier = Modifier.padding(start = 7.dp),
                )
                if (m.ms > 0) {
                    Text(
                        "· ${formatToolMs(m.ms)}",
                        color = TextDim,
                        fontSize = 10.sp,
                        modifier = Modifier.padding(start = 6.dp),
                    )
                }
                if (m.text.isNotBlank()) {
                    Text(
                        "· ${formatCharCount(m.text.length)}",
                        color = TextDim,
                        fontSize = 10.sp,
                        modifier = Modifier.padding(start = 6.dp),
                    )
                }
                Spacer(Modifier.weight(1f))
                Text(
                    if (expanded) "收起" else "展开",
                    color = AccentDeep,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
            if (!expanded && summary.isNotBlank()) {
                Text(
                    summary,
                    color = TextDim,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 27.dp, end = 12.dp, bottom = 9.dp),
                )
            }
            if (expanded && m.toolArgs.isNotBlank()) {
                Text(
                    "参数：${m.toolArgs}",
                    color = TextDim,
                    fontSize = 10.5.sp,
                    fontFamily = FontFamily.Monospace,
                    lineHeight = 14.sp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 27.dp, end = 12.dp, bottom = 6.dp),
                )
            }
            if (expanded && m.text.isNotBlank()) {
                Box {
                    Text(
                        clipForRender(m.text, 6000),
                        color = TextSub,
                        fontSize = (11 * cfg.codeFontScale).sp,
                        fontFamily = FontFamily.Monospace,
                        lineHeight = (16 * cfg.codeFontScale).sp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp)
                            .verticalScroll(rememberScrollState())
                            .padding(start = 27.dp, end = 12.dp, bottom = 11.dp),
                    )
                }
            }
        }
    }
}

/**
 * Compose 的 Constraints 用 18 位存尺寸，单节点上限 262143px。
 * 思考内容/工具输出动辄上万字，按 17sp 行高算轻松破 40 万 px，
 * 一渲染就抛 IllegalArgumentException: Can't represent a size of ... in Constraints 直接崩。
 * 所以内联只渲染前若干字，不要把整段长文本塞进同一个 Text。
 * 具体实现见 core/UiText.kt 的 clipForRender（有单测覆盖）。
 */

/* ---------------- 会话历史 ---------------- */

internal sealed interface MsgGroup {
    /** LazyColumn 的 key：取组内首条消息的稳定 id，位置变化不影响身份。 */
    val key: Long

    data class One(val msg: UiMessage, val index: Int) : MsgGroup {
        override val key: Long get() = msg.key
    }
    data class Tools(val items: List<UiMessage>) : MsgGroup {
        override val key: Long get() = items.first().key
    }
    /** 一个「步骤」：一条助手进展消息 + 它后面调用的连续工具。
     *  统计行把 思考/工具/失败 概括成一行，点开才看细节（季雨式过程呈现）。 */
    data class Step(
        val assistant: UiMessage,
        val tools: List<UiMessage>,
        val index: Int,
    ) : MsgGroup {
        override val key: Long get() = assistant.key
    }
}

internal fun groupMessages(msgs: List<UiMessage>): List<MsgGroup> {
    if (msgs.isEmpty()) return emptyList()
    // 全部消息一次性分组：不再有分页窗口，base 恒为 0，下标即全量下标。
    val out = ArrayList<MsgGroup>()
    var i = 0
    while (i < msgs.size) {
        val m = msgs[i]
        // 本地提示行（如「已手动停止」）不参与「步骤」聚合：它是分隔标记，
        // 不该被吸进上一条助手消息的工具统计里，也不该带复制/重答图标。
        if (m.note.isNotBlank()) {
            out.add(MsgGroup.One(m, i))
            i++
            continue
        }
        if (m.role == Role.ASSISTANT) {
            // 吃进后续连续的工具结果，构成一个「步骤」：进展消息 + 统计行 + 可展开细节
            var j = i + 1
            while (j < msgs.size && msgs[j].role == Role.TOOL) j++
            out.add(MsgGroup.Step(m, msgs.subList(i + 1, j).toList(), i))
            i = j
        } else if (m.role == Role.TOOL) {
            // 孤立工具（历史里没有前导助手消息）：按老样子合并成「一次执行」
            var j = i
            while (j < msgs.size && msgs[j].role == Role.TOOL) j++
            out.add(MsgGroup.Tools(msgs.subList(i, j).toList()))
            i = j
        } else {
            // index 一律用全量下标：撤回、重答、末条判断都按 state.session.messages 定位
            out.add(MsgGroup.One(m, i))
            i++
        }
    }
    return out
}

/**
 * 一轮里多次工具调用的汇总卡。
 * 只有 1 条时仍按老样子渲染单卡，不额外包一层壳。
 */
@Composable
internal fun ToolRunBlock(items: List<UiMessage>) {
    if (items.size == 1) {
        ToolBlock(items[0])
        return
    }
    // 不用 items 作 key：否则同一步聚组来新工具时 items 变化会重置展开状态(用户反馈「查看每一步」被自动收起)
    var open by remember { mutableStateOf(false) }
    val failCount = items.count { !it.toolOk }
    val totalMs = items.sumOf { it.ms }
    val spent = dev.jishu.agent.core.formatSpentMs(totalMs)

    Surface(
        color = Card,
        shape = RoundedCornerShape(16.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, Line),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column {
            Row(
                Modifier.fillMaxWidth().clickable { open = !open }
                    .padding(horizontal = 13.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.size(7.dp).clip(CircleShape)
                        .background(if (failCount > 0) Danger else Accent)
                )
                Text(
                    "执行了 ${items.size} 步",
                    color = TextMain,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(start = 8.dp),
                )
                Text(
                    "· $spent",
                    color = TextDim,
                    fontSize = 11.sp,
                    modifier = Modifier.padding(start = 5.dp),
                )
                if (failCount > 0) {
                    Text(
                        "· $failCount 步失败",
                        color = Danger,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(start = 5.dp),
                    )
                }
                Spacer(Modifier.weight(1f))
                Text(
                    if (open) "收起" else "查看每一步",
                    color = AccentDeep,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
            if (open) {
                Column(
                    Modifier.padding(start = 8.dp, end = 8.dp, bottom = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items.forEach { ToolBlock(it) }
                }
            }
        }
    }
}

/**
 * 「最后一项已可见，且距底不超过 slackPx」——用于判断要不要把跟随控制权还给用户。
 * 不要求严格贴底：差几像素就断跟随体验很差，判底太严是上一版「一碰就再也不跟」的原因之一。
 */
internal fun LazyListState.isNearBottom(slackPx: Float): Boolean {
    val info = layoutInfo
    val last = info.visibleItemsInfo.lastOrNull() ?: return false
    if (last.index < info.totalItemsCount - 1) return false
    return last.offset + last.size - info.viewportEndOffset <= slackPx
}

/**
 * 真正滚到列表末尾：先定位到最后一项，再把它溢出视口的那段高度滚掉。
 * 只传 index 的 scrollToItem 会把最后一项的「顶部」对齐视口顶部——
 * 遇到超长流式气泡就会永远停在气泡开头，看不到最新吐出来的文字。
 *
 * 滚动一律用 dispatchRawDelta 而不是 scrollBy：前者同步执行、不进协程调度、不抢 scrollMutex，
 * 精确距离照样能算，成本却低得多（scrollBy 是 suspend 的，每次都要过一遍滚动互斥量）。
 */
internal suspend fun LazyListState.scrollToBottom() {
    val info = layoutInfo
    if (info.totalItemsCount == 0) return
    val idx = info.totalItemsCount - 1
    val last = info.visibleItemsInfo.lastOrNull()
    // 流式时的常态：最后一项本来就在视口里，只是底部被新长出来的内容挤出视口一点点。
    // 算出溢出高度，一次 dispatchRawDelta 精确补齐，不重新定位列表、不丢 item 缓存。
    if (last != null && last.index == idx) {
        val gap = last.offset + last.size - info.viewportEndOffset
        if (gap > 0) dispatchRawDelta(gap.toFloat())
        return
    }
    // 兜底：最后一项还没进视口（一次吐出大量内容 / 刚进会话 / 切换会话）
    scrollToItem(idx)
    // dispatchRawDelta 只改滚动位置，布局要到下一帧才更新；不等一帧就重算，
    // 读到的还是旧布局，会把同样的溢出反复滚一遍。补两次足够覆盖长文本/图片的测量延迟。
    repeat(2) {
        withFrameNanos { }
        val after = layoutInfo
        val l = after.visibleItemsInfo.lastOrNull { it.index == idx } ?: return
        val overflow = l.offset + l.size - after.viewportEndOffset
        if (overflow <= 0) return
        dispatchRawDelta(overflow.toFloat())
    }
}

