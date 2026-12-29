package dev.jishu.agent.ui

import androidx.compose.animation.core.spring
import androidx.compose.animation.core.Spring
import androidx.compose.animation.animateContentSize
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
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.CallSplit
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.VolumeUp
import androidx.compose.material.icons.outlined.VolumeOff
import androidx.compose.material.icons.outlined.OpenInFull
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
import dev.jishu.agent.core.formatTokens
import dev.jishu.agent.core.formatToolMs
import dev.jishu.agent.core.estimateTokens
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
    /** 玻璃叠层时顶栏+任务面板浮在列表上方，这里补实测高度做顶部留白；普通布局为 0 */
    topExtraPad: androidx.compose.ui.unit.Dp = 0.dp,
) {
    // 最后一条助手消息的下标，供「末条显示重答按钮/打字光标」判断。
    //
    // 原来这个判断直接写在每个 item 的 lambda 里：state.session.messages.indexOfLast {...}
    // 对整条列表线性扫描，而它被调了两次、又被每个 Step 组各调两次——流式输出时
    // 每 60ms 一次重组，列表 N 条就是 O(N²)。这里提到列表外只算一次，列表增长时
    // 单帧成本从平方降到线性。
    // 正在进行的轮次：列表里最后一个 Turn 组 + 回合确实在跑。它的内容按「流式形态」渲染
    // （思考块保持尾部预览、过程暂不折叠、不画操作图标与时间戳），让「流式气泡 → 落库消息」
    // 的交接在高度上零变化；整轮结束（busy=false）时统一收尾折叠。
    // 判据必须是「最后一个组就是本轮的 Turn 组」：新一轮刚发出、助手还没落第一条消息时，
    // 列表末尾是这个提问的 One 组——此时不能把上一轮当成在跑（否则上一轮的思考块会突然展开）。
    val busyNow = state.turn.busy
    val runningGroupIdx = if (busyNow && groups.lastOrNull() is MsgGroup.Turn) groups.lastIndex else -1
    val lastAssistantIdx = remember(groups) {
        var last = -1
        // 跳过本地提示行：否则「已手动停止」会被当成最后一条助手回复，
        // 「重答」按钮就挂到那条灰字上了。
        // 还要跳过「只有思考、没有正文」的中间轮助手消息（现在它们会进 messages）：
        // 那种消息不画气泡也不画图标条，把 lastAssistantIdx 给它等于把「重答」按钮弄丢。
        for (i in state.session.messages.indices) {
            val m = state.session.messages[i]
            if (m.role == Role.ASSISTANT && m.note.isBlank() && m.text.isNotBlank()) last = i
        }
        last
    }

    // 「定位还没落定」：跳底/恢复阅读位置的请求在排队，而真消息已经进组合了。
    // 这段时间里 LazyColumn 的首个可见项还是 index 0（scrollToBottom 要等下一帧
    // 的测量结果才算得准），直接把列表画出来，用户看到的就是「闪一下第一行再跳底」。
    // 所以这段时间先 alpha=0 藏住、盖一层骨架；等定位协程滚完清掉请求标记才显形。
    val hiding = !state.loading && state.session.messages.isNotEmpty() &&
        (state.shell.jumpToBottomSessionId == state.session.sessionId ||
            state.shell.restoreScrollSessionId == state.session.sessionId)

    // 兜底：hiding 依赖 ChatScreen 那两个定位协程把请求标记清掉才会解除。
    // 万一那边没清到（等待超时被取消、时序变故），列表会一直 alpha=0 —— 那就是
    // 「界面一片空白」这种比闪一下严重得多的故障。这里 1.5 秒后强制解开，
    // 只当保险用：正常路径清标记只要十几帧（<300ms），远到不了这个超时。
    LaunchedEffect(hiding) {
        if (!hiding) return@LaunchedEffect
        delay(1500)
        if (state.shell.jumpToBottomSessionId == state.session.sessionId) {
            state.shell.jumpToBottomSessionId = -1L
        }
        if (state.shell.restoreScrollSessionId == state.session.sessionId) {
            state.shell.clearRestoreScroll()
        }
    }

    Box(modifier.fillMaxWidth()) {
    // 对话排版三项缩放（设置→外观：字号 / 行距 / 代码字号）一次提供给整段消息流：
    // fontScale 只乘字号不动 dp，行距与代码字号走 CompositionLocal 给 MdText 读。
    ChatFontScale(
        scale = state.themeConfig.chatFontScale,
        lineScale = state.themeConfig.lineHeightScale,
        codeScale = state.themeConfig.codeFontScale,
    ) {
    LazyColumn(
        Modifier.fillMaxSize().graphicsLayer { alpha = if (hiding) 0f else 1f },
        state = listState,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 2.dp + topExtraPad, bottom = 14.dp),
        verticalArrangement = Arrangement.spacedBy(MsgSpace.between),
    ) {
        // loading 期间不显示空会话引导：消息还在后台加载，EmptyState 露一下就被顶掉，
        // 是一次明显的闪烁。加载完 loading 置 false，该显示引导时自然会显示。
        // 加载中给骨架而不是留白：一片空白分不清「在加载」还是「会话本来就空」。
        // 归档摘要卡：压缩只影响「模型看到多少」，原文一条不少地留在下面。
        // 放列表最顶部而不是插进消息流中间——它不属于任何一轮对话，
        // 混进去会让「重新编辑」「删除第 N 条」这些按下标操作的功能错位。
        if (state.session.compactDigest.isNotBlank()) {
            item(key = "compact-digest", contentType = "digest") {
                CompactSummaryBlock(state.session.compactDigest, state.session.compactArchivedCount)
            }
        }
        if (state.session.messages.isEmpty()) {
            if (state.loading) {
                item(key = "skeleton", contentType = "skeleton") { ChatSkeleton() }
            } else {
                item {
                    Box(Modifier.fillParentMaxHeight()) {
                        EmptyState(
                            onPick = onPickQuick,
                            configured = state.prefs.isConfigured(),
                            onOpenSettings = { state.shell.navIntent = NavIntent(Screen.Settings) },
                        )
                    }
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
                is MsgGroup.Turn -> "turn"
                else -> "one"
            }
        }) { gIdx, g ->
            when (g) {
                is MsgGroup.Turn -> {
                    TurnBlock(
                        g = g,
                        state = state,
                        lastAssistantIdx = lastAssistantIdx,
                        running = gIdx == runningGroupIdx,
                        focusMgr = focusMgr,
                        clipboard = clipboard,
                        onPreviewImages = onPreviewImages,
                        onOpenFile = onOpenFile,
                        onSetCopyTarget = onSetCopyTarget,
                    )
                    return@itemsIndexed
                }
                is MsgGroup.Step -> {
                    StepBlock(
                        assistant = g.assistant,
                        tools = g.tools,
                        index = g.index,
                        streaming = false,
                        isLastAssistant = g.index == lastAssistantIdx,
                        onLongPress = { at, r ->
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
                        onPreviewImages = onPreviewImages,
                    )
                    return@itemsIndexed
                }
                is MsgGroup.Tools -> {
                    ToolRunBlock(g.items, onPreviewImages = onPreviewImages)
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
                // 长按：直接进入选择文字。刻意不收键盘——打字时想复制一段，
                // 键盘一收整屏重排，用户还得等键盘缩回去再选，手就被打断了。
                onLongPress = { at, r ->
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
        /*
         * 插话（排队待发）：像普通用户气泡一样排在消息流最底部，下面挂一行
         * "↳ 插话 · 下一步生效　立即发送　撤回"。
         *
         * 为什么不用输入框上方那一条提示：那里离消息流很远，用户发完看不出
         * 「这句话到底进没进去」。图三那种做法把插的话语当成一条真实消息显示出来，
         * 立刻能确认内容与顺序，操作按钮也跟着这句话走。
         */
        val pend = state.pendingUi
        if (pend.isNotEmpty()) {
            itemsIndexed(pend, key = { _, p -> "pend-${p.key}" }) { idx, p ->
                PendingBubble(
                    p = p,
                    onSendNow = { state.sendPendingNow(idx) },
                    onRecall = { state.recallPending(idx) },
                )
            }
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
        // 判据必须带上 reasoning：中间轮/被截断的那轮常常只有思考没有正文，
        // 自从「纯思考助手消息也进 messages」之后，last 很可能就是那条空正文的消息——
        // 只看 text 会让「继续」按钮在撞轮次上限/断线时凭空消失。
        if (!state.turn.busy && (state.turn.turnLimitHit || state.turn.lastTruncated || state.turn.streamBroken) &&
            last != null && last.role == Role.ASSISTANT && last.note.isBlank() &&
            (last.text.isNotBlank() || last.reasoning.isNotBlank())
        ) {
            // 断线（streamBroken）也走同一入口：continueWriting → engine.resume 真接上干活，
            // 不进输入框、不新增用户消息。
            item { ContinueRow(onContinue = { state.continueWriting() }) }
        }
    }
    // 定位未落定期间盖一层骨架：列表已 alpha=0 藏住，这层占位让画面不是一片空白，
    // 观感是「骨架 → 直接出现在最近对话底部」，中间那帧 index 0 的内容看不见。
    if (hiding) {
        Box(Modifier.fillMaxWidth()) { ChatSkeleton() }
    }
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
 * 调用结构会随内容在 MessageRow 与「什么都不画」之间切换，Compose 按 group 位置处理这种分支，
 * 不会报错，也不需要额外处理。
 */

/**
 * 消息流的纵向节奏。
 *
 * 原来这些间距是散在各处的 2/4/6/8/10/12dp 魔数，改一处要全文搜索。
 * 收敛成四个常量后，「气泡和附属信息贴多近」「两条消息隔多远」各只有一个答案。
 */
/**
 * 思考翻译器的传递通道。
 *
 * 为什么用 CompositionLocal 而不是给每个组件加参数：ReasoningBlock 的调用点分散在
 * MessageRow / StepBlock / TurnReportCard 三处，而这些组件本身都不需要 AppState
 * （它们只渲染一条消息）。为了一个可选功能把 AppState 塞进三个组件的签名不划算。
 */
interface ReasoningTranslator {
    fun zhOf(raw: String): String?
    fun translating(raw: String): Boolean
    fun translate(raw: String)
}

val LocalReasoningTranslator =
    androidx.compose.runtime.compositionLocalOf<ReasoningTranslator?> { null }

internal object MsgSpace {
    /** 相邻两条消息之间（原 12dp：一屏只能塞下两条，列表看着像断了，收到 8dp） */
    val between: androidx.compose.ui.unit.Dp = 8.dp
    /** 气泡 → 它自己的附属行（工具统计、操作图标） */
    val afterBubble: androidx.compose.ui.unit.Dp = 4.dp
    /** 思考条 → 正文气泡（原 10dp，思考块与气泡之间空得能塞一行字，收到 6dp） */
    val beforeBubble: androidx.compose.ui.unit.Dp = 6.dp
    /** 块内部展开内容之间 */
    val inside: androidx.compose.ui.unit.Dp = 6.dp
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
    val theme = state.themeConfig
    /*
     * 还没吐字（纯推理中 / 请求刚发出）时**什么都不画**。
     *
     * 这里原来挂一条等待条（"执行中… · 已用 2:22" + 进度条 + 停止）。
     * 三样东西后来都搬走了：
     *  - 轮次与已用时长 → 顶栏副标题（"运行中… · 第 3 轮 · 已用 2:22"）
     *  - 停止 → 输入框右侧按钮（空输入时就是停止键）
     *  - 「在跑哪个工具」→ 消息流里的 RunningToolCard
     * 剩下的「执行中…」什么都没有，纯粹占掉一行高度，还让气泡区往下跳。
     */
    if (text.isEmpty() && reasoning.isEmpty()) return
    Column(Modifier.fillMaxWidth()) {
        MessageRow(
            // 思考块已经写着「思考中…」时不再补一行「（推理中…）」：
            // 落库后的纯思考消息没有这行文字，留着它交接瞬间会多一行高度、把屏幕顶一下。
            UiMessage(
                Role.ASSISTANT,
                text,
                reasoning = reasoning,
            ),
            streaming = true,
            cfg = theme,
        )
        // 正在生成的这条：实时速度与已产出估算 token（真值要等流结束的 usage）
        StreamMeta(state)
    }
}

@Composable
internal fun StreamingRow(state: AppState) {
    val text = state.turn.streamingText
    val reasoning = state.turn.streamingReasoning
    // 还没吐出正文（纯推理中 / 刚发起请求）时不画等待条：
    // 那条「执行中… · 已用 Xs」的信息已全部并入顶栏副标题（见 ChatHeader），
    // 这里再画一遍等于同一句话说两遍。真正的空态由消息列表自己保持一致。
    if (text.isEmpty() && reasoning.isEmpty()) return
    Column(Modifier.fillMaxWidth()) {
        MessageRow(
            UiMessage(
                Role.ASSISTANT,
                text,
                reasoning = reasoning,
            ),
            streaming = true,
            cfg = state.themeConfig,
        )
        StreamMeta(state)
    }
}

/**
 * 流式气泡下的实时生成统计：速度 + 已产出估算 token。
 *
 * 单独成一个重组域：只读 turn.genSpeed / genOutTokens（40ms 刷新一次），
 * 失效范围就停在这个小 Text 上，不带着整条流式消息一起重组。
 * 数字此时都是估算（服务端 usage 要到流结束才回），所以带 ≈。
 */
@Composable
private fun StreamMeta(state: AppState) {
    val tok = state.turn.genOutTokens
    val spd = state.turn.genSpeed
    if (tok <= 0 && spd <= 0) return
    Text(
        buildString {
            if (tok > 0) append("输出 ≈").append(formatTokens(tok.toLong()))
            if (spd > 0) {
                if (isNotEmpty()) append(" · ")
                append(spd).append(" tok/s")
            }
        },
        color = TextDim.copy(alpha = 0.85f),
        fontSize = 10.sp,
        textAlign = androidx.compose.ui.text.style.TextAlign.End,
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp, end = 2.dp),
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
    /**
     * 正在进行的这一轮里的消息：思考块保持「尾部窗口」预览，与流式气泡同高，
     * 交接（流式条目 → 落库消息）在视觉上零变化；同时不画操作图标条与时间戳——
     * 流式气泡本来就没有它们，交接时冒出来多出一截高度，正是屏幕上下晃的来源。
     */
    liveTail: Boolean = false,
    index: Int = -1,
    cfg: ThemeConfig = ThemeConfig(),
    selected: Boolean = false,
    onLongPress: ((IntOffset, androidx.compose.ui.geometry.Rect) -> Unit)? = null,
    onSelBounds: ((androidx.compose.ui.geometry.Rect) -> Unit)? = null,
    onCopy: ((String) -> Unit)? = null,
    onEdit: (() -> Unit)? = null,
    onRetry: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
    /** 从这条消息分叉出新会话（原会话完整保留） */
    onFork: (() -> Unit)? = null,
    /** 这一轮有几版回答时的位置：(当前第几版 0 起, 总版数)；null = 只有一版，不画切换条 */
    variantPos: Pair<Int, Int>? = null,
    /** 切到上一版 / 下一版回答（null = 到头了，按钮置灰） */
    onPrevVariant: (() -> Unit)? = null,
    onNextVariant: (() -> Unit)? = null,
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
                        // 附图小卡缩小一档（104→84dp）、圆角跟着气泡走（14→12dp）：
                        // 104dp 的方块压在气泡上方太抢眼，一条图能占掉半屏宽度；
                        // 圆角与气泡 20dp/用户气泡视觉量级接近，看起来更协调。
                        val shape = RoundedCornerShape(12.dp)
                        if (bmp != null) {
                            Image(
                                bmp.asImageBitmap(),
                                contentDescription = "附图",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .size(84.dp)
                                    .clip(shape)
                                    .clickable { onPreviewImages?.invoke(m.images, idx) },
                            )
                        } else {
                            // 解码失败兜底：不能一片空白让用户以为没发出去，
                            // 给个占位(图标+扩展名)，点了照样进查看器看失败原因
                            Box(
                                Modifier
                                    .size(84.dp)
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
                                        fontSize = 11.sp,
                                        modifier = Modifier.padding(top = 3.dp),
                                    )
                                }
                            }
                        }
                    }
                    if (m.images.size > 3) {
                        Box(
                            Modifier.size(84.dp).clip(RoundedCornerShape(12.dp)).background(CardAlt),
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
                                // clip 在 clickable 之前：background 只裁背景，涟漪仍按矩形画
                                .clip(RoundedCornerShape(12.dp))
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
                                    fontSize = 13.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val sz = f.sizeText()
                                if (sz.isNotEmpty()) {
                                    Text(sz, color = TextDim, fontSize = 11.sp)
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
                    // 浅色气泡：选区高亮走默认主题色
                    onLight = false,
                ) {
                    var userExpanded by remember(m.text) { mutableStateOf(false) }
                    val userLong = m.text.length > 600
                    // 长按命中判定：这段文字登记到当前 CopyLongPressBox 的文本表里
                    val bubbleHit = rememberTextHitTarget()
                    Column(
                        Modifier
                            .widthIn(max = 300.dp)
                            .background(Card, BubbleShape)
                            .border(1.dp, Line, BubbleShape)
                            .padding(horizontal = 15.dp, vertical = 11.dp),
                    ) {
                        Text(
                            m.text,
                            color = TextMain,
                            fontSize = 15.sp,
                            lineHeight = (23 * cfg.lineHeightScale).sp,
                            letterSpacing = 0.2.sp,
                            maxLines = if (userLong && !userExpanded) 12 else Int.MAX_VALUE,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.textHitTarget(bubbleHit),
                            onTextLayout = { bubbleHit?.layout = it },
                        )
                        if (userLong) {
                            Text(
                                if (userExpanded) "收起" else "展开全文（${m.text.length} 字）",
                                color = AccentDeep,
                                fontSize = 11.sp,
                                modifier = Modifier
                                    .padding(top = 6.dp)
                                    .clickable { userExpanded = !userExpanded },
                            )
                        }
                    }
                }
                // 操作图标与时间并成一排，省掉单独一行
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MsgIcons(
                        onCopy = onCopy?.let { c -> { c(m.text) } },
                        onEdit = onEdit,
                        onRetry = null,
                        onDelete = onDelete,
                        onFork = onFork,
                    )
                    MsgStamp(
                        m.createdAt, "", alignEnd = true,
                        modifier = Modifier.padding(start = 4.dp),
                    )
                }
            }
        }

        Role.ASSISTANT -> Column(Modifier.fillMaxWidth()) {
            if (m.reasoning.isNotBlank()) {
                ReasoningBlock(
                    m.reasoning, streaming, m.reasoningMs,
                    translated = LocalReasoningTranslator.current?.zhOf(m.reasoning),
                    translating = LocalReasoningTranslator.current?.translating(m.reasoning) == true,
                    onTranslate = LocalReasoningTranslator.current?.let { t -> { t.translate(m.reasoning) } },
                    live = liveTail,
                )
            }
            // ColorOS 助手气泡：纯白、无描边，靠对称大圆角和留白跟页面分开。
            // 正文为空时不画气泡：agent 的中间步骤常常只有思考 + 工具调用，
            // 无条件画会留下一个空白白块（实测截图里整屏都是空气泡）。
            if (m.text.isNotBlank()) {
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
                // 国际 Agent 风格：助手正文直接排在页面上，不再套白卡
                Column(Modifier.fillMaxWidth().padding(horizontal = 2.dp, vertical = 2.dp)) {
                    MdText(m.text, cursor = streaming)
                }
            }
            }
            // 产物卡片只在流式结束后画，不能在 streaming 时画。
            //
            // 它挂在气泡**下面**：流式过程中气泡每 40ms 长高一次，卡片就被往下推一次，
            // 用户看到的就是产物卡片一跳一跳地往下掉。而且中途的半截路径还会被
            // extractOutputFiles 正则匹配到（`/sdcard/Download/JiShu-v1.2.8(122`），
            // isFile 判否 → 卡片先消失再出现，又多一层闪。
            //
            // 解析本身也不便宜：每 40ms 对全文跑一遍正则 + 对每个候选做一次 isFile/长度，
            // 全是主线程磁盘 IO。等流结束再画，一次就够。
            if (!streaming) FileCards(m.text)
            // 多版回答切换条（借鉴 dsh-Go）：只有这一轮有多版时才出现。
            // 放在操作条上方一行，和气泡连着看是「这条答案的版本」，不抢正文。
            variantPos?.let { (pos, total) ->
                if (total > 1) {
                    VariantStrip(
                        pos = pos,
                        total = total,
                        onPrev = onPrevVariant,
                        onNext = onNextVariant,
                    )
                }
            }
            // 操作图标与「时间 · 用量」并成同一排：图标在左、统计在右，省掉单独一行。
            // 正文为空时也不画操作条：没有东西可复制，图标只是噪音。
            // liveTail（当前轮里、还没收尾）也先不画图标：流式气泡没有它，交接时冒出来会顶高。
            // createdAt<=0（流式中）不渲染统计：流式阶段的实时统计由 StreamMeta 负责。
            // 统计行在 liveTail 下照样画：与流式气泡底下的 StreamMeta 同高，交接时抵消不跳动。
            val showActions = m.text.isNotBlank() && !liveTail
            if (showActions || m.createdAt > 0L) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (showActions) {
                        val actions = LocalChatActions.current
                        MsgIcons(
                            onCopy = onCopy?.let { c -> { c(m.text) } },
                            onEdit = null,
                            onRetry = onRetry,
                            onSpeak = if (streaming) null else actions?.let { a -> { a.onSpeak(m.text) } },
                            speakActive = !streaming && actions != null && actions.speakingText == m.text.trim(),
                            onFullscreen = actions
                                ?.takeIf { index >= 0 && !streaming && dev.jishu.agent.core.AnnotationFormat.shouldOfferFullscreen(m.text) }
                                ?.let { a -> { a.onOpenDoc(m.text, index) } },
                        )
                    }
                    if (m.createdAt > 0L) {
                        val usage = remember(
                            m.promptTokens, m.completionTokens, m.cachedTokens, m.genMs, m.text, m.reasoning
                        ) { msgUsageText(m) }
                        Box(
                            Modifier.weight(1f).padding(start = if (showActions) 8.dp else 0.dp),
                            contentAlignment = Alignment.CenterEnd,
                        ) {
                            MsgStamp(
                                m.createdAt, m.model, alignEnd = true,
                                usageShort = usage.first, usageFull = usage.second,
                            )
                        }
                    }
                }
            }
        }

        Role.TOOL -> ToolBlock(m, cfg, onPreviewImages = onPreviewImages)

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
            .clip(RoundedCornerShape(14.dp))
            .clickable { open = !open },
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("📦", fontSize = 15.sp)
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
                    fontSize = 13.sp,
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
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                )
            }
        }
    }
}

/**
 * 排队待发的插话气泡（图三那种形态）。
 *
 * 它长得和普通用户气泡一样（右对齐、主题色底），因为**它就是一条用户消息**，
 * 只是还没轮到发给模型。区别是下方不挂「复制/编辑」图标，而是一行明确的操作：
 *
 *   ↳ 插话 · 下一步生效　　立即发送　撤回
 *
 * 「立即发送」= 掐断当前回合让这条现在生效；「撤回」= 从队列拿回输入框继续编辑。
 * 这两个动作必须贴着这条消息，用户才知道自己在操作哪一句。
 */
@Composable
internal fun PendingBubble(
    p: AppState.PendingMsg,
    onSendNow: () -> Unit,
    onRecall: () -> Unit,
) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
        Text(
            p.text,
            color = Color.White,
            fontSize = 15.sp,
            lineHeight = 23.sp,
            letterSpacing = 0.2.sp,
            modifier = Modifier
                .widthIn(max = 290.dp)
                // 半透明一点：它是「已发出但还没生效」的中间态，
                // 和已生效的用户气泡能一眼分开，又不至于像禁用态那样读不清
                .background(Accent.copy(alpha = 0.55f), BubbleShape)
                .padding(horizontal = 15.dp, vertical = 11.dp),
        )
        Row(
            Modifier.padding(top = MsgSpace.afterBubble),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                // 排队的那条要等这一轮完全跑完才发，和「插话·下一步生效」必须能一眼分开，
                // 否则用户会以为它已经被模型看到了
                if (p.mode == dev.jishu.agent.core.SendMode.QUEUE) "↳ 排队 · 本轮结束后发送"
                else "↳ 插话 · 下一步生效",
                color = TextDim,
                fontSize = 11.sp,
            )
            Spacer(Modifier.width(14.dp))
            Text(
                "立即发送",
                color = AccentDeep,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .clickable { onSendNow() }
                    .padding(horizontal = 6.dp, vertical = 3.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                "撤回",
                color = AccentDeep,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .clickable { onRecall() }
                    .padding(horizontal = 6.dp, vertical = 3.dp),
            )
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
    /** 从这条消息分叉出新会话（原会话完整保留，另起一条路对比问法） */
    onFork: (() -> Unit)? = null,
    /** 朗读 / 停止朗读（null = 不显示喇叭） */
    onSpeak: (() -> Unit)? = null,
    speakActive: Boolean = false,
    /** 全屏阅读 + 批注（长回复才提供） */
    onFullscreen: (() -> Unit)? = null,
) {
    if (onCopy == null && onEdit == null && onRetry == null && onDelete == null && onFork == null &&
        onSpeak == null && onFullscreen == null) return
    // 低频操作收进「更多」，默认只露最常用的两个：
    // 原来每条消息恒定铺 4 个图标，一屏 3 条就是 12 个，实测截图里整页都是小图标，
    // 而且删除用的红色警告三角看起来像个报错。现在默认只显示 复制（+ 末条的重答），
    // 「重新编辑 / 删除」收进长按气泡菜单和这里的展开项。
    var more by remember { mutableStateOf(false) }
    Row(
        // 上 4dp / 下由列表自身 12dp 间距承担：原来 2dp 时图标几乎贴着气泡下沿
        Modifier.padding(top = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(1.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onCopy != null) MsgIcon(Icons.Outlined.ContentCopy, "复制", onCopy)
        if (onRetry != null) MsgIcon(Icons.Outlined.Refresh, "重答", onRetry)
        if (onSpeak != null) {
            MsgIcon(
                if (speakActive) Icons.Outlined.VolumeOff else Icons.Outlined.VolumeUp,
                if (speakActive) "停止朗读" else "朗读",
                onSpeak,
                active = speakActive,
            )
        }
        val secondary = listOfNotNull(
            onEdit?.let { Icons.Outlined.Edit to ("重新编辑" to it) },
            onFork?.let { Icons.Outlined.CallSplit to ("分支" to it) },
            onFullscreen?.let { Icons.Outlined.OpenInFull to ("全屏阅读" to it) },
            onDelete?.let { Icons.Outlined.Delete to ("删除" to it) },
        )
        if (secondary.isNotEmpty()) {
            if (more) {
                secondary.forEach { (icon, pair) -> MsgIcon(icon, pair.first, pair.second) }
            } else {
                MsgIcon(Icons.Outlined.MoreHoriz, "更多", { more = true })
            }
        }
    }
}

/**
 * 消息时间戳（借鉴 dsh-Go：轻点任意一条消息展开它的发送时间，AI 回复同步显示模型名）。
 *
 * 收起态一行淡灰短时间（"今天 14:05"），点一下展开成完整日期+秒+模型名。
 * 默认收起是刻意的：每条气泡下都挂一串完整日期很吵，用户平时并不关心；
 * 需要核对「当时几点、用的哪个模型」时才点开——这个动作本身也很轻。
 *
 * createdAt=0（流式中/老数据）不占行。
 */
@Composable
internal fun MsgStamp(
    createdAt: Long,
    model: String,
    alignEnd: Boolean,
    /** 收起态附在时间后面的用量摘要（如「输入 28.0k · 输出 601 · 105 tok/s」）；空 = 不显示 */
    usageShort: String = "",
    /** 展开态附在完整日期+模型名后面的用量明细（多带缓存命中数） */
    usageFull: String = "",
    modifier: Modifier = Modifier,
) {
    if (createdAt <= 0L) return
    var open by remember { mutableStateOf(false) }
    val now = remember(createdAt) { System.currentTimeMillis() }
    val short = remember(createdAt, now, usageShort) {
        // 当天省掉「今天」前缀：这一行要和操作图标挤在同一排，越短越好
        dev.jishu.agent.core.formatMsgTime(createdAt, now).removePrefix("今天 ") +
            if (usageShort.isNotBlank()) " · $usageShort" else ""
    }
    val full = remember(createdAt, model, usageFull) {
        dev.jishu.agent.core.formatMsgTimeFull(createdAt, model) +
            if (usageFull.isNotBlank()) " · $usageFull" else ""
    }
    Box(
        modifier
            .clip(RoundedCornerShape(6.dp))
            .clickable { open = !open }
            .padding(horizontal = 2.dp, vertical = 2.dp),
    ) {
        Text(
            if (open) full else short,
            color = TextDim.copy(alpha = 0.75f),
            fontSize = 10.sp,
            // 展开态带输入/缓存明细，窄屏会超一行；收起态保持单行省略
            maxLines = if (open) 3 else 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = if (alignEnd) androidx.compose.ui.text.style.TextAlign.End
            else androidx.compose.ui.text.style.TextAlign.Start,
        )
    }
}

/**
 * 一条助手回复的用量摘要：(收起态, 展开态)。
 *
 * 口径：
 *  - 出 = completionTokens（服务端真值）或 正文+思考 的字数估算（加 ≈ 前缀）；
 *  - 速度 = 出 × 1000 / genMs（首个增量 → 流结束的窗口），genMs 不足 300ms 不报——
 *    太短的一段除出来动辄几千 tok/s，没有参考价值；
 *  - 入 = promptTokens（整段上下文），缓存命中数只放在展开态里。
 */
internal fun msgUsageText(m: UiMessage): Pair<String, String> {
    val real = m.completionTokens > 0
    val outTok = if (real) m.completionTokens else estimateTokens(m.text) + estimateTokens(m.reasoning)
    val speed = if (m.genMs >= 300L && outTok > 0) {
        Math.round(outTok * 1000.0 / m.genMs).toInt().coerceAtLeast(1)
    } else 0
    val short = buildString {
        if (m.promptTokens > 0) {
            append("输入 ").append(formatTokens(m.promptTokens.toLong()))
            if (outTok > 0 || speed > 0) append(" · ")
        }
        if (outTok > 0) {
            append("输出 ")
            if (!real) append("≈")
            append(formatTokens(outTok.toLong()))
            if (speed > 0) append(" · ")
        }
        if (speed > 0) append(speed).append(" tok/s")
    }
    val full = buildString {
        if (m.promptTokens > 0) {
            append("输入 ").append(formatTokens(m.promptTokens.toLong())).append(" tok")
            if (m.cachedTokens > 0) {
                append("（缓存命中 ").append(formatTokens(m.cachedTokens.toLong())).append("）")
            }
        }
        if (outTok > 0) {
            if (isNotEmpty()) append(" · ")
            append("输出 ")
            if (!real) append("≈")
            append(formatTokens(outTok.toLong())).append(" tok")
        }
        if (speed > 0) {
            if (isNotEmpty()) append(" · ")
            append(speed).append(" tok/s")
        }
    }
    return short to full
}

/**
 * 多版回答切换条（借鉴 dsh-Go：「上一版回答 / 下一版回答」）。
 *
 * 只在「这一轮有多版」时出现（[variantPos] 非 null 且 total > 1）。
 * 到头的方向按钮置灰不可点：明确告诉用户「已经没有更早的版本了」，
 * 而不是点了没反应让人以为坏了。
 */
@Composable
internal fun VariantStrip(
    pos: Int,
    total: Int,
    onPrev: (() -> Unit)?,
    onNext: (() -> Unit)?,
) {
    Row(
        Modifier.fillMaxWidth().padding(top = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.End,
    ) {
        VariantArrow(left = true, enabled = onPrev != null, onClick = onPrev)
        Text(
            "${pos + 1} / $total",
            color = TextDim,
            fontSize = 11.sp,
            modifier = Modifier.padding(horizontal = 6.dp),
        )
        VariantArrow(left = false, enabled = onNext != null, onClick = onNext)
    }
}

@Composable
private fun VariantArrow(left: Boolean, enabled: Boolean, onClick: (() -> Unit)?) {
    Box(
        Modifier
            .size(26.dp)
            .clip(CircleShape)
            .clickable(enabled = enabled) { onClick?.invoke() },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            if (left) "‹" else "›",
            color = if (enabled) Accent else TextDim.copy(alpha = 0.45f),
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
internal fun MsgIcon(icon: ImageVector, label: String, onClick: () -> Unit, active: Boolean = false) {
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
            // 统一灰色：删除是低频操作，用红色警告色会让整页看起来像在报错；朗读中用主色提示
            tint = if (active) Accent else TextDim.copy(alpha = 0.8f),
            modifier = Modifier.size(15.dp),
        )
    }
}

@Composable
internal fun ReasoningBlock(
    reasoning: String,
    streaming: Boolean,
    ms: Long = 0,
    /** 已翻译的中文；null 表示还没译过 */
    translated: String? = null,
    translating: Boolean = false,
    /** 点「译成中文」时回调；为 null 则不显示翻译入口 */
    onTranslate: (() -> Unit)? = null,
    /**
     * 当前进行中轮次里的「落库后、整轮未结束」状态：思考已完成但保持尾部 4 行预览。
     * 和 streaming=true 的区别只在标题文案（「思考过程 · N 字 · 想了 X 秒」而不是「思考中…」），
     * 高度与排版完全一致，所以流式块换成落库消息的那一帧不会跳。
     */
    live: Boolean = false,
) {
    // 三态（借鉴 Eta 的思考展示）：
    //  - 折叠：非流式默认（用户主动展开才占版面）
    //  - 尾部窗口：流式中自动露最近 4 行 + 顶部渐隐，能看出「正在想」
    //  - 全展开：用户点开后一直展开，不再自动切换
    // 默认折叠：思考内容只在用户主动要看时才占版面，和主回答抢注意力没必要
    var expanded by remember { mutableStateOf(false) }
    // 用户手动点过就尊重用户选择：流式结束不强收、流式开始不强开
    var userToggled by remember { mutableStateOf(false) }
    val tailMode = (streaming || live) && !userToggled && !expanded
    // 译文/原文切换：译过之后默认显示中文，但原文不能藏——
    // 代码路径、专有名词可能被意译走样，要能对照
    var showOriginal by remember { mutableStateOf(false) }
    val hasZh = translated != null
    val shown = if (hasZh && !showOriginal) translated!! else reasoning
    Surface(
        color = CardAlt,
        shape = RoundedCornerShape(12.dp),
        // 思考块可点整块展开：涟漪要裁进圆角，否则四角露出灰色方角
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable {
            expanded = !expanded
            userToggled = true
        },
    ) {
        Column(
            // 竖向内边距 8dp → 4dp：折叠态那条灰框原来约 34dp 高，
            // 里面只有一行 10.5sp 的字，上下各留 8dp 像个小色块。收到 4dp 后约 24dp。
            Modifier
                .padding(horizontal = 12.dp, vertical = 4.dp)
                .animateContentSize(
                    animationSpec = spring(stiffness = Spring.StiffnessMedium),
                ),
        ) {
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
                // 翻译入口只在展开时出现：折叠时用户还没打算读这段思考，
                // 展开后才是「这段英文看不懂」的真实时刻。
                if (expanded && onTranslate != null) {
                    val label = when {
                        translating -> "翻译中…"
                        hasZh && !showOriginal -> "看原文"
                        hasZh && showOriginal -> "看译文"
                        else -> "译成中文"
                    }
                    Text(
                        label,
                        color = if (hasZh) AccentDeep else Accent,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(enabled = !translating) {
                                // 三态：未译就译；已译则来回切原文/译文
                                if (hasZh) showOriginal = !showOriginal else onTranslate()
                            }
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                }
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
                            shown,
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
            } else if (tailMode) {
                // 尾部窗口（借鉴 Eta）：流式中自动露最近 4 行 + 顶部渐隐。
                // 起止用 StartEllipsis：从尾部开始截，露的永远是「最新想的」那几行。
                // 不放进 SelectionContainer：流式中内容每 40ms 在变，选区会反复被冲掉。
                Box(Modifier.padding(top = 5.dp)) {
                    Text(
                        shown,
                        color = TextDim,
                        fontSize = 11.5.sp,
                        lineHeight = 17.sp,
                        maxLines = 4,
                        overflow = TextOverflow.StartEllipsis,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    // 顶部渐隐：让「上面还有内容」一眼可见。用 CardAlt 同色渐变盖住顶部 14dp。
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(14.dp)
                            .align(Alignment.TopStart)
                            .background(
                                Brush.verticalGradient(
                                    0f to CardAlt,
                                    1f to CardAlt.copy(alpha = 0f),
                                )
                            )
                    )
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
    /*
     * 状态点用静态色，不做呼吸动画。
     *
     * 原来是 rememberInfiniteTransition + 700ms REVERSE 的无限 alpha 呼吸。
     * 它只要在屏幕上就让 RenderThread 按刷新率（本机 120Hz）持续重绘，
     * 实测带这张卡片时 RenderThread 稳定 57~61% 单核、整进程 94~104%，
     * 而不带时掉回 1~5%——跑一条长命令就是几十分钟的满帧白烧电。
     *
     * 这台机器上同一课已经上过一次：CapsuleOverlay 的胶囊早先也是无限呼吸，
     * 实测待机 RenderThread 25.9%、整进程 47~53%，最后改成静态圆点。
     * 那边靠「计时秒数在跳」表达存活感，这张卡片右下的「执行中 · 12s」同理——
     * 秒数每秒在跳，就足以说明它还活着，不需要一个常驻的高刷动画再说一遍。
     *
     * 注意别再改成「1Hz 硬切 alpha」：那是胶囊试过的中间方案，CPU 是降了，
     * 但每秒一次的跳变观感就是一闪一闪，比呼吸更差。
     */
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
                        .background(Accent)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    name,
                    color = TextMain,
                    fontSize = 13.sp,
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
                        fontSize = 11.sp,
                        maxLines = 1,
                        modifier = Modifier.padding(start = 6.dp),
                    )
                }
                Text(
                    if (elapsedMs > 0) "执行中 · ${formatElapsed(elapsedMs)}" else "执行中…",
                    color = Accent,
                    fontSize = 11.sp,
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
internal fun ToolBlock(
    m: UiMessage,
    cfg: ThemeConfig = ThemeConfig(),
    // 运行中自动展开：用户要的是「现在做到哪了」，收起状态只剩一行工具名，
    // 得点开才知道细节，等于让人一边等一边点。
    autoExpand: Boolean = false,
    /** 点生成出来的图 → 全屏查看。默认空实现，不打断现有的 6 处调用 */
    onPreviewImages: ((List<String>, Int) -> Unit)? = null,
    /**
     * 是否在卡片内自己画产物图。
     *
     * 折叠容器（ToolStrip / ToolRunBlock / StepBlock）现在把产物提到折叠区外面画——
     * 否则收起态整张 ToolBlock 根本不被 compose，生图结果一张都看不见（用户反馈的
     * 「生成了但消息里不显示」）。这时要让内部的 ToolBlock 别画第二份，避免展开后
     * 同一张图上下出现两遍。
     */
    showArtifact: Boolean = true,
) {
    var expanded by remember(m.key, autoExpand) { mutableStateOf(autoExpand) }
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
        // 浅灰底 + 10dp 小圆角：对话正文是「白底 20dp 大圆角气泡」，
        // 工具输出原来也是白底大圆角，两者只差一条描边，扫读时分不出来。
        color = CardAlt,
        shape = RoundedCornerShape(10.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, Line),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            Modifier.animateContentSize(
                animationSpec = spring(stiffness = Spring.StiffnessMedium),
            ),
        ) {
            Row(
                Modifier.fillMaxWidth().clickable { expanded = !expanded }
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(7.dp).clip(CircleShape).background(tone))
                Spacer(Modifier.width(8.dp))
                /*
                 * 名称必须吃剩余宽度并自己 ellipsize，不能让它先量。
                 *
                 * 修的是截图里那个「· 872 字」竖排成一行一个字的错位：
                 * 原布局里 name 没有权重、尾部几个 Text 也没有 maxLines，
                 * Row 先量不可伸缩的子项，名字短的没事；一旦名字长到
                 * mcp_github_get_file_contents 这种，剩余宽度被压到几像素，
                 * 后面的「· 872 字」就被挤成逐字符换行 —— 看着像文字竖排错位。
                 *
                 * 现在：名字 weight(1f) + maxLines=1 + ellipsize，尾部元信息
                 * softWrap=false 强制单行。宁可截断工具名，也不能让数字畸形。
                 */
                Text(
                    name,
                    color = TextMain,
                    fontSize = 13.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Text(
                    if (ok) "成功" else "失败",
                    color = tone,
                    fontSize = 11.sp,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.padding(start = 7.dp),
                )
                if (m.ms > 0) {
                    Text(
                        "· ${formatToolMs(m.ms)}",
                        color = TextDim,
                        fontSize = 11.sp,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(start = 6.dp),
                    )
                }
                if (m.text.isNotBlank()) {
                    Text(
                        "· ${formatCharCount(m.text.length)}",
                        color = TextDim,
                        fontSize = 11.sp,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(start = 6.dp),
                    )
                }
                Spacer(Modifier.weight(1f))
                Text(
                    if (expanded) "收起" else "展开",
                    color = AccentDeep,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    softWrap = false,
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
            // 生图/生视频的产物：直接把图摊在卡片里，不用用户点开去文件管理器找。
            // 收起态也画 —— 产物就是这次工具调用的「结果」，比任何摘要都直观。
            if (showArtifact) MediaArtifact(m.text, onClick = onPreviewImages)
        }
    }
}

/**
 * 从工具输出里认出刚生成的图片/视频，内联一张缩略图。
 *
 * 为什么按文本匹配而不是给 ToolResult 加字段：工具输出是唯一跨进程、跨会话、
 * 还能从数据库重放的东西（历史消息只有文本）。加字段意味着改 messages 表、
 * 改备份格式、改所有历史数据的兼容；而产物路径本来就明明白白写在输出里
 * （「已生成图片：/sdcard/Pictures/JiShu/img_xxx.png」），认它最省事也最可靠。
 *
 * 视频不给预览帧：抽帧要 MediaMetadataRetriever 解码，主线程上几百毫秒起步，
 * 而视频本来就不能在聊天流里播放，给个「已生成」的条目 + 点击打开就够。
 */
@Composable
internal fun MediaArtifact(text: String, onClick: ((List<String>, Int) -> Unit)? = null) {
    val path = remember(text) { extractMediaArtifact(text) }
    if (path == null) return
    val isVideo = path.endsWith(".mp4", true) || path.endsWith(".webm", true)
    val bmp = if (isVideo) null else remember(path) { Images.thumbnail(path, 720) }
    val ctx = LocalContext.current
    /*
     * 视频不能走 onPreviewImages —— 那条路通向 ImageViewerDialog，它用
     * BitmapFactory 解码，喂 mp4 只会得到「图片无法解码」。视频交给系统播放器，
     * 由 FileProvider 授权，点开就能播。
     */
    fun open() {
        if (isVideo) {
            // 视频交给系统播放器（openFile 内部走 FileProvider + ACTION_VIEW）
            runCatching { openFile(ctx, File(path)) }
        } else {
            onClick?.invoke(listOf(path), 0)
        }
    }
    Box(
        Modifier
            .fillMaxWidth()
            .padding(start = 27.dp, end = 12.dp, top = 2.dp, bottom = 11.dp),
    ) {
        if (bmp != null) {
            Image(
                bmp.asImageBitmap(),
                contentDescription = "生成结果",
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 260.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { open() },
            )
        } else {
            // 视频 / 解码失败：一行可点条目，点开后交给系统播放器或查看器
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(Card, RoundedCornerShape(10.dp))
                    // clip 在 clickable 之前：background 只裁背景不裁涟漪，
                    // 不补这条，点击时四角会露出方角（和上面图片分支同样的写法）
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { open() }
                    .padding(horizontal = 10.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    if (isVideo) "▶" else "🖼",
                    color = AccentDeep,
                    fontSize = 13.sp,
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    path.substringAfterLast('/'),
                    color = TextMain,
                    fontSize = 11.5.sp,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

/** 从工具输出里取出第一个「已生成」的媒体文件路径；不是媒体工具或文件已不在就返回 null。 */
internal fun extractMediaArtifact(text: String): String? {
    // 解析是纯函数（core/UiText.kt，有单测）；这里只补一次「文件还在不在」。
    // 历史消息里可能留着早已删掉的路径，那时不该画出空卡片。
    val p = dev.jishu.agent.core.parseMediaArtifactPath(text) ?: return null
    return if (File(p).isFile) p else null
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

    /**
     * 一整轮：用户一句话 → 模型所有思考与工具调用 → 最终结论。
     *
     * 为什么需要它：agent 每跑一轮迭代就产生一组「思考 + 工具」，
     * 跑三十轮就是三十个 Step 块，消息流被彻底刷屏，用户根本找不到结论。
     * 按轮聚合后，一整轮只出一个「过程报告 + 结论」，
     * 中间那几十步收进报告卡，点开才逐个看。
     */
    data class Turn(
        /** 这一轮的用户发言；「继续」这类没有新用户消息的轮次为 null */
        val user: UiMessage?,
        /** 用户消息在 messages 里的下标（撤回/编辑按它定位） */
        val userIndex: Int,
        /** 过程：除结论外的全部项（助手进展 + 工具），按原始时间序 */
        val process: List<UiMessage>,
        /** 过程里包含的工具调用 */
        val tools: List<UiMessage>,
        /** 结论：这一轮最后一条有正文的助手消息 */
        val answer: UiMessage?,
        val answerIndex: Int,
        /**
         * 这条用户提问是会话里第几条用户消息（0 起）。
         *
         * 界面按它查多版位置（`AppState.switchAnswerVariant` 也按它定位这一轮）——
         * 界面下标不能用：消息流里混着不落库的本地提示行，下标和库里的口径对不上。
         */
        val userOrdinal: Int = 0,
    ) : MsgGroup {
        /**
         * LazyColumn 的 key。**必须唯一**，重复会直接抛
         * IllegalArgumentException("Key ... was already used")。
         *
         * 原来只回退到 `answer?.key ?: 0L`。自从「纯思考助手消息也进 messages」之后，
         * 「继续」这类没有 USER 的轮次如果全程只有思考（撞轮次上限/断线），
         * user 与 answer 都是 null → 两条这样的轮次都会拿 0L → 渲染时崩溃。
         * 再回退到 process 首条的 key（body 非空，它一定在）即可保证唯一。
         */
        override val key: Long get() = user?.key ?: answer?.key ?: process.firstOrNull()?.key ?: 0L
    }
}

/**
 * 把消息流切成「轮」。
 *
 * 一轮 = 一条用户消息 + 它之后直到下一条用户消息之前的全部助手动作。
 * 这样 agent 跑三十轮迭代也只是**一个**过程报告，不再三十个块铺满屏幕。
 *
 * 轮内再区分「过程」和「结论」：最后一条有正文的助手消息是结论，
 * 其余（中间进展 + 它们的思考 + 全部工具调用）都归过程。
 */
internal fun groupMessages(msgs: List<UiMessage>): List<MsgGroup> {
    if (msgs.isEmpty()) return emptyList()
    val out = ArrayList<MsgGroup>()
    // 用户消息序号（0 起）：多版回答按它定位，界面下标不能用（混着提示行）
    var userOrdinal = -1
    var i = 0
    while (i < msgs.size) {
        val m = msgs[i]
        // 本地提示行（如「已手动停止」）：单独成行，不并入任何轮
        if (m.note.isNotBlank()) {
            out.add(MsgGroup.One(m, i))
            i++
            continue
        }
        // SYSTEM（旧的压缩摘要）：单独成行
        if (m.role == Role.SYSTEM) {
            out.add(MsgGroup.One(m, i))
            i++
            continue
        }

        val user = if (m.role == Role.USER) m else null
        // 用户消息序号递增：只数 USER 角色（注入的看图消息在 toUiMessage 时已被丢掉，
        // 所以数和 userMessageAnchorId 的口径一致）
        if (user != null) userOrdinal++
        val userIndex = i
        // 本轮范围：[start, end)
        val start = if (user != null) i + 1 else i
        var end = start
        while (end < msgs.size && msgs[end].role != Role.USER && msgs[end].note.isBlank() &&
            msgs[end].role != Role.SYSTEM
        ) end++

        // 只有用户消息、后面什么都没有（刚发出去还没回复）：直接单独成行
        if (start >= end) {
            out.add(MsgGroup.One(m, i))
            i = end.coerceAtLeast(i + 1)
            continue
        }

        val body = msgs.subList(start, end)
        // 结论 = 最后一条有正文的助手消息
        val answerOffset = body.indexOfLast { it.role == Role.ASSISTANT && it.text.isNotBlank() }
        val answer = if (answerOffset >= 0) body[answerOffset] else null
        val answerIdx = if (answerOffset >= 0) start + answerOffset else -1
        // 过程 = 除结论外的全部项（助手进展 + 工具），保持原始顺序：
        // 拆成两个列表会丢掉「先思考再调工具」的交替关系，展开时顺序全乱。
        val process = body.filterIndexed { idx, _ -> idx != answerOffset }
        val tools = process.filter { it.role == Role.TOOL }

        out.add(
            MsgGroup.Turn(
                user = user,
                userIndex = userIndex,
                process = process,
                tools = tools,
                answer = answer,
                answerIndex = answerIdx,
                userOrdinal = if (user != null) userOrdinal else -1,
            )
        )
        i = end
    }
    return out
}

/**
 * 一轮里多次工具调用的汇总卡。
 * 只有 1 条时仍按老样子渲染单卡，不额外包一层壳。
 */
@Composable
internal fun ToolRunBlock(
    items: List<UiMessage>,
    autoExpand: Boolean = false,
    onPreviewImages: ((List<String>, Int) -> Unit)? = null,
) {
    if (items.size == 1) {
        ToolBlock(items[0], autoExpand = autoExpand, onPreviewImages = onPreviewImages)
        return
    }
    // 不用 items 作 key：否则同一步聚组来新工具时 items 变化会重置展开状态(用户反馈「查看每一步」被自动收起)
    // autoExpand 变化时才重置：运行开始自动铺开，跑完自动收回
    var open by remember(autoExpand) { mutableStateOf(autoExpand) }
    val failCount = items.count { !it.toolOk }
    val totalMs = items.sumOf { it.ms }
    val spent = dev.jishu.agent.core.formatSpentMs(totalMs)

    Surface(
        color = CardAlt,
        shape = RoundedCornerShape(14.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, Line),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            Modifier.animateContentSize(
                animationSpec = spring(stiffness = Spring.StiffnessMedium),
            ),
        ) {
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
                    fontSize = 13.sp,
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
                    items.forEach { ToolBlock(it, showArtifact = false) }
                }
            }
            // 同上：产物露在折叠区外，收起态也能看见生成的图
            items.forEach { MediaArtifact(it.text, onClick = onPreviewImages) }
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
 * 严格判底：列表已经无法再向前滚动，即真正贴在底部。
 *
 * 只用于「要不要把跟随新消息的控制权还给用户」。这里必须严格，不能用带容差的
 * [isNearBottom]：容差意味着距底一行半内都算到底，用户往上翻一屏以内时跟随会
 * 悄悄重新打开，下一条流式 token 就把人拽回底部（用户反馈的「发新消息强制回底、
 * 看不了历史」正是它）。带容差的那版留给「回底」按钮的显隐——按钮上宽容是对的，
 * 跟随上宽容是致命的。
 */
internal fun LazyListState.isAtBottom(): Boolean = !canScrollForward

/**
 * 真正滚到列表末尾：先定位到最后一项，再把它溢出视口的那段高度滚掉。
 * 只传 index 的 scrollToItem 会把最后一项的「顶部」对齐视口顶部——
 * 遇到超长流式气泡就会永远停在气泡开头，看不到最新吐出来的文字。
 *
 * 滚动一律用 dispatchRawDelta 而不是 scrollBy：前者同步执行、不进协程调度、不抢 scrollMutex，
 * 精确距离照样能算，成本却低得多（scrollBy 是 suspend 的，每次都要过一遍滚动互斥量）。
 */
internal suspend fun LazyListState.scrollToBottom() {
    // 最多尝试 3 轮：每轮重新读一次 layoutInfo，补齐上一轮漏下的差值。
    //
    // 为什么必须循环补：单次补差会稳定残留一小截，表现就是「滚是滚了，但离底还差
    // 半条气泡」——用户截图圈的那条插话气泡只露出个头顶，正是这个残差。
    // 残差来自两个地方，都躲不掉：
    //  1) 本次调用读到的 layoutInfo 是上一帧的测量结果，这一帧新长出来的文字还没算进去；
    //  2) dispatchRawDelta 只吃「可滚动范围内」的增量，列表刚插入新 item 时可用范围还是旧的。
    // 再补一轮，读到的就是新测量结果，差多少补多少，直到真的滚不动为止。
    //
    // 用 canScrollForward 做终止条件而不是固定次数：内容比视口短时第一轮就为 false，
    // 直接返回，不会白转三圈。
    repeat(3) {
        val info = layoutInfo
        if (info.totalItemsCount == 0) return
        val idx = info.totalItemsCount - 1
        val last = info.visibleItemsInfo.lastOrNull()
        // 流式时的常态：最后一项本来就在视口里，只是底部被新长出来的内容挤出视口一点点。
        // 算出溢出高度，一次 dispatchRawDelta 精确补齐，不重新定位列表、不丢 item 缓存。
        if (last != null && last.index == idx) {
            val gap = last.offset + last.size - info.viewportEndOffset
            if (gap > 0) dispatchRawDelta(gap.toFloat())
        } else {
            // 兜底：最后一项还没进视口（一次吐出大量内容 / 刚进会话 / 切换会话）。
            // 只传 index 的 scrollToItem 会把最后一项的「顶部」对齐视口顶部——
            // 遇到超长流式气泡就会永远停在气泡开头，所以下一轮还要按 gap 再补。
            scrollToItem(idx)
        }
        // 滚不动了才算真到底。注意这里必须重新读一次，用刚 dispatch 过的旧值会误判。
        if (!canScrollForward) return
        // 等一帧，让这一帧长出来的内容参与测量，下一轮算出的 gap 才是准的
        withFrameNanos { }
    }
}


/**
 * 一整轮的呈现：用户提问 → 过程报告卡 → 结论。
 *
 * 这是解决「跑几十个工具就刷屏」的核心：无论中间调用了多少工具、迭代了多少轮，
 * 消息流里始终只有这三块。中间那几十步全部收进过程报告卡，默认只显示一行汇总，
 * 想看细节再点开——想看过程和不想被刷屏这两个诉求，靠「汇总行 + 按需展开」同时满足。
 */
@Composable
internal fun TurnBlock(
    g: MsgGroup.Turn,
    state: AppState,
    lastAssistantIdx: Int,
    /** 这一轮还在跑（列表里最后一个 Turn 组 + 回合 busy） */
    running: Boolean = false,
    focusMgr: FocusManager,
    // 复制必须真的写剪贴板。之前这个块的 onCopy 只写了「已复制 N 字」的提示，
    // 消息一从 One 重编成 Turn，复制图标就变成只弹提示、剪贴板不动——
    // 用户看到的是「复制坏了」，而长按浮条那条路是好的。
    clipboard: ClipboardManager,
    // 用户自己发的图和文件：回复到达前后必须都能点开，
    // 漏传这两个回调的表现是「发出去时能点，助手一回复就点不动了」。
    onPreviewImages: ((List<String>, Int) -> Unit)? = null,
    onOpenFile: ((Attachment) -> Unit)? = null,
    // 长按复制靠这个回调把「复制哪条、锚点在哪」抛给页面层弹浮条。
    // 漏传的表现是：长按只有震动，没有复制条（震动在 CopyLongPressBox 里，
    // 浮条在页面层，中间断了一环就只剩前者）。
    onSetCopyTarget: (CopyTarget?) -> Unit,
) {
    // 三处复制按钮共用。提示语写在真实写入之后，不再出现「说复制了但没复制」。
    val copy: (String) -> Unit = { txt ->
        if (txt.isNotBlank()) {
            clipboard.setText(AnnotatedString(txt))
            state.shell.notice = "已复制 ${txt.length} 字"
        }
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MsgSpace.between)) {
        // ---- 用户提问 ----
        g.user?.let { u ->
            MessageRow(
                m = u,
                index = g.userIndex,
                cfg = state.themeConfig,
                onLongPress = { at, r ->
                    if (u.text.isNotBlank()) {
                        onSetCopyTarget(CopyTarget(g.userIndex, u.text, at, r, user = true))
                    }
                },
                onCopy = copy,
                onPreviewImages = onPreviewImages,
                onOpenFile = onOpenFile,
                onEdit = if (!state.turn.busy) ({ state.recallUser(g.userIndex) }) else null,
                onDelete = { state.deleteMessage(g.userIndex) },
                onFork = if (!state.turn.busy) ({ state.forkFromMessage(g.userIndex) }) else null,
            )
        }

        // ---- 过程：无正文的步折叠成卡，带正文的步一律平铺 ----
        // 助手每迭代一次（一条消息 + 它调的一批工具）= 一步。
        //
        // 旧规则是「折前 N 步、只把最后一步平铺」，结果用户看到的正是那一屏：
        // 中间几轮**模型说的话**（「下载慢这事我实测定位…」）全被吞进折叠卡，
        // 不点开就只剩工具行。现在改成：带正文的步永远平铺，只把「纯思考 + 工具」
        // 的连续段折进卡里（且段内留最后一步平铺，正在发生的仍然看得见）。
        val proc = g.process
        // remember(proc)：过程列表没变时不必每帧重算切分（组合期重算本身是小开销，
        // 但这段在 TurnBlock 里、流式期间会跟着列表整体重组，能省就省）。
        val steps = remember(proc) { dev.jishu.agent.core.stepRanges(proc.map { it.role }) }
        val segments = remember(proc, running) {
            val hasText = steps.map { r ->
                r.any { proc[it].role == Role.ASSISTANT && proc[it].text.isNotBlank() }
            }
            // 运行中不折叠：折叠会把上一步平铺的思考收进卡片（高度骤降），下一步的流式思考
            // 又把它长回来——每步一次「旧思考消失、新思考出现」的上下晃动就是这么来的。
            // 折叠统一放到整轮结束后一次完成（那时 running 变 false）。
            dev.jishu.agent.core.planProcess(
                steps, hasText,
                minFold = if (running) Int.MAX_VALUE else 3,
            )
        }
        segments.forEach { seg ->
            when (seg) {
                is dev.jishu.agent.core.ProcSegment.Folded -> TurnReportCard(
                    process = proc.subList(seg.start, seg.end),
                    running = false,
                    steps = seg.steps,
                    onPreviewImages = onPreviewImages,
                )
                is dev.jishu.agent.core.ProcSegment.Flat -> ProcFlatRange(
                    proc = proc,
                    from = seg.start,
                    to = seg.end,
                    state = state,
                    copy = copy,
                    liveTail = running,
                    onPreviewImages = onPreviewImages,
                    onOpenFile = onOpenFile,
                    onSetCopyTarget = onSetCopyTarget,
                )
            }
        }

        // ---- 结论 ----
        // 多版回答的位置：只有这一轮有备选版时才有值（variantPos 表里只放多版的）
        val vPos = if (g.userOrdinal >= 0) state.session.variantPos[g.userOrdinal] else null
        g.answer?.let { a ->
            MessageRow(
                m = a,
                index = g.answerIndex,
                // 运行中的结论保持「流式形态」（思考尾部预览、不画图标/时间戳），收尾统一恢复
                liveTail = running,
                // 这里**绝不能**传 streaming = true。
                //
                // 曾经写成 state.turn.busy && g.answerIndex == lastAssistantIdx，
                // 意图是「最后一条答案在跑时显示打字光标」，但它认错了对象：
                //  - 引擎是在每个 assistant 消息**整条完成后**才落库、才进 session.messages 的，
                //    所以 g.answer 永远是已经写完的消息，不是在流的那条；
                //  - 真正在流的内容由列表底部的 LiveStreamSlot 单独渲染（它读 turn.streamingText）。
                // 结果是这条已完成的答案被挂上「思考中…」标题和光标 █，一直骗到下一次
                // assistant 落库、lastAssistantIdx 前移才恢复成「思考过程 · N 字」——
                // 用户看到的就是「这一步早想完了还写着思考中，得等下一步完成才变」。
                streaming = false,
                cfg = state.themeConfig,
                onLongPress = { at, r ->
                    if (a.text.isNotBlank()) {
                        onSetCopyTarget(CopyTarget(g.answerIndex, a.text, at, r, user = false))
                    }
                },
                onCopy = copy,
                onPreviewImages = onPreviewImages,
                onOpenFile = onOpenFile,
                onRetry = if (!state.turn.busy && g.answerIndex == lastAssistantIdx)
                    ({ state.regenerate() }) else null,
                onDelete = { state.deleteMessage(g.answerIndex) },
                // 多版回答切换（借鉴 dsh-Go）：只有这一轮有多版时才画条
                variantPos = vPos,
                onPrevVariant = if (vPos != null && !state.turn.busy &&
                    dev.jishu.agent.core.AnswerVariants.canStep(vPos.first, vPos.second, -1)
                ) ({ state.switchAnswerVariant(g.userOrdinal, -1) }) else null,
                onNextVariant = if (vPos != null && !state.turn.busy &&
                    dev.jishu.agent.core.AnswerVariants.canStep(vPos.first, vPos.second, +1)
                ) ({ state.switchAnswerVariant(g.userOrdinal, +1) }) else null,
            )
        }
    }
}

/**
 * 过程区里「平铺」的一段（一步，或不足折叠门槛的几步）。
 *
 * 与折叠卡的区别：正文直接展开在消息流里，用户不用点。所以这里按原始顺序
 * 逐个渲染——连续的工具合成一行 [ToolStrip]，助手消息走 [MessageRow]
 * （它内部已经会渲染思考块，这里绝不能再单独调 ReasoningBlock，
 * 否则同一步的思考会显示两遍）。
 */
@Composable
private fun ProcFlatRange(
    proc: List<UiMessage>,
    from: Int,
    to: Int,
    state: AppState,
    copy: (String) -> Unit,
    liveTail: Boolean = false,
    onPreviewImages: ((List<String>, Int) -> Unit)?,
    onOpenFile: ((Attachment) -> Unit)?,
    onSetCopyTarget: (CopyTarget?) -> Unit,
) {
    var i = from
    while (i < to) {
        val item = proc[i]
        when {
            item.role == Role.TOOL -> {
                var j = i
                val run = ArrayList<UiMessage>()
                while (j < to && proc[j].role == Role.TOOL) {
                    run.add(proc[j]); j++
                }
                ToolStrip(run, onPreviewImages = onPreviewImages)
                i = j
            }
            item.role == Role.ASSISTANT -> {
                if (item.text.isNotBlank() || item.reasoning.isNotBlank()) {
                    MessageRow(
                        m = item,
                        index = -1,
                        liveTail = liveTail,
                        cfg = state.themeConfig,
                        // 中间进展也要能长按复制：内容同样是模型说的话。
                        // index 传 -1（这类消息不在可编辑列表里），复制本身不需要下标。
                        onLongPress = { at, r ->
                            if (item.text.isNotBlank()) {
                                onSetCopyTarget(CopyTarget(-1, item.text, at, r, user = false))
                            }
                        },
                        onCopy = copy,
                        onPreviewImages = onPreviewImages,
                        onOpenFile = onOpenFile,
                    )
                }
                i++
            }
            else -> i++
        }
    }
}

/**
 * 一批工具调用压成一行。
 *
 * 为什么不做成大卡片：几十次工具调用是常态，每步一张卡会把消息流撑爆；
 * 但完全不显示又让人不知道它在干什么。一行「跑了 3 个工具 · 47s」既保留
 * 「这一刻在执行」的信息，又不打断对话节奏，点开才看逐个细节。
 */
@Composable
internal fun ToolStrip(
    items: List<UiMessage>,
    onPreviewImages: ((List<String>, Int) -> Unit)? = null,
) {
    var open by remember { mutableStateOf(false) }
    val failCount = items.count { !it.toolOk }
    val totalMs = items.sumOf { it.ms }
    val spent = if (totalMs > 0) dev.jishu.agent.core.formatSpentMs(totalMs) else ""
    // 折叠态一行结论（借鉴 Eta）：失败给原因、成功给输出里最有信息量的一行。
    // 原来是「跑了 N 个工具 · 1.7s」——等于什么都没说，用户必须点开才知道干了啥。
    val conclusion = remember(items) {
        val last = items.lastOrNull() ?: return@remember ""
        val slowest = items.maxByOrNull { it.ms }
        val pick = if (items.any { !it.toolOk }) items.lastOrNull { !it.toolOk } ?: last
                   else slowest ?: last
        val body = dev.jishu.agent.core.toolConclusion(pick.toolOk, pick.text)
        if (body.isEmpty()) "" else "${pick.toolName ?: "工具"}：$body"
    }
    // 慢工具计时（>3s）才显示：一闪而过的秒数是噪声
    val slowNote = remember(items) {
        val slowest = items.maxByOrNull { it.ms } ?: return@remember ""
        if (dev.jishu.agent.core.isSlowTool(slowest.ms))
            "${slowest.toolName ?: "工具"} ${dev.jishu.agent.core.formatSpentMs(slowest.ms)}"
        else ""
    }
    // 连续同工具合并（借鉴 Eta）：展开后不再是十几张一模一样的卡，
    // 而是「grep × 4」一个可点开的节点。只有连续同名才合，中间夹了别的就断组。
    val groups = remember(items) {
        dev.jishu.agent.core.groupConsecutiveTools(items.map { it.toolName })
    }
    Column(Modifier.fillMaxWidth()) {
        Row(
            // 竖向内边距 3dp → 1dp：这行「跑了 N 个工具 · 1.7s」和上下两个块
            // 之间原本叠出 3+3+列表间距 十几 dp 的空，收到 1dp 后就贴着排。
            Modifier
                .clip(RoundedCornerShape(8.dp))
                .clickable { open = !open }
                .padding(vertical = 1.dp, horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(5.dp).clip(CircleShape)
                    .background(if (failCount > 0) Danger else Accent)
            )
            Text(
                buildString {
                    append("跑了 ${items.size} 个工具")
                    // 有合并时把组数也报出来：让用户知道下面看到的是节点不是散卡
                    if (groups.size < items.size) append("（${groups.size} 组）")
                    if (spent.isNotEmpty()) append(" · $spent")
                    if (failCount > 0) append(" · $failCount 失败")
                    if (!open && slowNote.isNotEmpty()) append(" · 最慢 $slowNote")
                },
                color = TextDim,
                fontSize = 11.sp,
                modifier = Modifier.padding(start = 6.dp).weight(1f),
            )
            Text(
                if (open) "收起" else "详情",
                color = AccentDeep,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
            )
        }
        // 折叠态的第二行：一行结论。展开时不给（展开后每个 ToolBlock 自己带摘要）
        if (!open && conclusion.isNotEmpty()) {
            Text(
                conclusion,
                color = TextDim,
                fontSize = 10.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 13.dp, end = 2.dp, bottom = 1.dp),
            )
        }
        if (open) {
            Column(
                Modifier.padding(top = 5.dp),
                verticalArrangement = Arrangement.spacedBy(MsgSpace.inside),
            ) {
                groups.forEach { g ->
                    if (g.count == 1) {
                        ToolBlock(items[g.start], showArtifact = false)
                    } else {
                        ToolGroupNode(g.name, items.subList(g.start, g.end))
                    }
                }
            }
        }
        // 产物（生图/生视频）必须露在折叠区外面：
        // 收起态下 ToolBlock 压根不被 compose，图也就跟着不存在——
        // 用户看到的就是「跑了几十个工具，但生成的图在消息里找不到」。
        // 展开时内部 ToolBlock 关掉 showArtifact，避免同一张图出现两遍。
        items.forEach { MediaArtifact(it.text, onClick = onPreviewImages) }
    }
}

/**
 * 连续同工具合并节点（借鉴 Eta：连续调用同一工具合成一个节点）。
 *
 * 一轮里模型常常连调 4~5 次同一工具（grep 换关键词、read 翻几个文件）——
 * 展开后铺十几张一模一样的卡，扫读成本高。这里折成一个「grep × 4」节点，
 * 点开才逐个 [ToolBlock]。count==1 时不走这里（调用处直接用 ToolBlock）。
 */
@Composable
internal fun ToolGroupNode(
    name: String,
    items: List<UiMessage>,
) {
    var open by remember { mutableStateOf(false) }
    val failCount = items.count { !it.toolOk }
    val totalMs = items.sumOf { it.ms }
    val spent = if (totalMs > 0) dev.jishu.agent.core.formatSpentMs(totalMs) else ""
    val tone = if (failCount > 0) Danger else Accent
    Column(Modifier.fillMaxWidth()) {
        Surface(
            color = CardAlt,
            shape = RoundedCornerShape(10.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, Line),
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                .clickable { open = !open },
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(7.dp).clip(CircleShape).background(tone))
                Spacer(Modifier.width(8.dp))
                Text(
                    name,
                    color = TextMain,
                    fontSize = 13.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Text(
                    "× ${items.size}",
                    color = tone,
                    fontSize = 11.sp,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.padding(start = 6.dp),
                )
                if (spent.isNotEmpty()) {
                    Text(
                        "· $spent",
                        color = TextDim,
                        fontSize = 11.sp,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(start = 6.dp),
                    )
                }
                if (failCount > 0) {
                    Text(
                        "· $failCount 失败",
                        color = Danger,
                        fontSize = 11.sp,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(start = 6.dp),
                    )
                }
                Spacer(Modifier.weight(1f))
                Text(
                    if (open) "收起" else "展开",
                    color = AccentDeep,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
        if (open) {
            Column(
                Modifier.padding(top = 5.dp, start = 10.dp),
                verticalArrangement = Arrangement.spacedBy(MsgSpace.inside),
            ) {
                items.forEach { ToolBlock(it, showArtifact = false) }
            }
        }
    }
}

/**
 * 过程区里「只有思考 + 工具、没有正文」的那几步的折叠卡。
 *
 * 什么时候出现：连续的「无正文步」达到 3 步以上时，折掉前面几步、最后一步仍平铺在下面
 * （正在发生的仍看得见）。带正文的助手消息永远平铺，不会进这张卡——
 * 排布规则在 core/ChatLogic.planProcess 里（纯函数，可单测）。
 *
 * @param process 被折叠的那些消息（按时间序，含思考消息与工具结果）
 * @param running 这一轮是否还在跑（标题文案用）
 * @param steps   折叠了多少步（步 = 一条助手消息 + 它调的一批工具）
 */
@Composable
internal fun TurnReportCard(
    process: List<UiMessage>,
    running: Boolean,
    steps: Int = 0,
    onPreviewImages: ((List<String>, Int) -> Unit)? = null,
) {
    var open by remember { mutableStateOf(false) }
    val tools = process.filter { it.role == Role.TOOL }
    val thinkCount = process.count { it.role == Role.ASSISTANT && it.reasoning.isNotBlank() }
    val failCount = tools.count { !it.toolOk }
    // 耗时 = 工具 + 思考。旧版只算工具，于是卡片写「0.9s」而点开每一步都十几秒，
    // 4 次思考的四十多秒整个消失，数字对不上（用户截图里那张卡就是这样）。
    val toolMs = tools.sumOf { it.ms }
    val thinkMs = process.filter { it.role == Role.ASSISTANT }.sumOf { it.reasoningMs }
    val title = dev.jishu.agent.core.processSummaryTitle(
        steps = steps,
        thinkCount = thinkCount,
        toolCount = tools.size,
        failCount = failCount,
        spentMs = toolMs + thinkMs,
        running = running,
    )

    Surface(
        color = CardAlt,
        shape = RoundedCornerShape(12.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, Line),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column {
            Row(
                Modifier.fillMaxWidth().clickable { open = !open }
                    .padding(horizontal = 13.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.size(7.dp).clip(CircleShape)
                        .background(if (failCount > 0) Danger else Accent)
                )
                Text(
                    title,
                    color = TextMain,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 8.dp).weight(1f),
                )
                Text(
                    if (open) "收起" else "展开",
                    color = AccentDeep,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
            if (open) {
                Column(
                    Modifier.padding(start = 13.dp, end = 13.dp, bottom = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(MsgSpace.inside),
                ) {
                    process.forEach { item ->
                        when (item.role) {
                            Role.TOOL -> ToolBlock(item, onPreviewImages = onPreviewImages, showArtifact = false)
                            Role.ASSISTANT -> {
                                if (item.reasoning.isNotBlank()) {
                                    ReasoningBlock(
                                        item.reasoning, false, item.reasoningMs,
                                        translated = LocalReasoningTranslator.current?.zhOf(item.reasoning),
                                        translating = LocalReasoningTranslator.current?.translating(item.reasoning) == true,
                                        onTranslate = LocalReasoningTranslator.current?.let { t -> { t.translate(item.reasoning) } },
                                    )
                                }
                                if (item.text.isNotBlank()) {
                                    Text(
                                        item.text,
                                        color = TextSub,
                                        fontSize = 13.sp,
                                        lineHeight = 18.sp,
                                    )
                                }
                            }
                            else -> Unit
                        }
                    }
                }
            }
            // 产物（生图/生视频）必须露在展开区外面，理由与 ToolStrip 完全一致：
            // 收起态下 ToolBlock 压根不会被 compose，里面画的图也跟着不存在；
            // 展开时又传了 showArtifact=false，所以这里若不补一遍，被折叠的步里
            // 生成的图就彻底看不见了（用户反馈过的「生成了但消息里不显示」）。
            process.forEach { MediaArtifact(it.text, onClick = onPreviewImages) }
        }
    }
}
