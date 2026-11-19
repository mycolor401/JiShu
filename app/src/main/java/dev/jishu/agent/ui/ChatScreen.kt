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

/** 列表末尾的「继续」按钮：发一条极简指令，让模型接着上一轮往下做。 */
@Composable
internal fun ContinueRow(onContinue: () -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
        Row(
            Modifier
                .clip(RoundedCornerShape(50))
                .border(1.dp, Line, RoundedCornerShape(50))
                .clickable { onContinue() }
                .padding(horizontal = 14.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Filled.ArrowUpward, null, tint = Accent, modifier = Modifier.size(13.dp))
            Spacer(Modifier.width(5.dp))
            Text("继续", color = Accent, fontSize = 12.sp, fontWeight = FontWeight.Medium)
        }
    }
}

@Composable
@OptIn(ExperimentalComposeUiApi::class)
fun ChatScreen(state: AppState) {
    // 输入框文字提升到 AppState(state.composer.chatInput)，切页面/切 tab 不再丢
    var attachMenu by remember { mutableStateOf(false) }
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val attachDir = remember { File(ctx.filesDir, "attachments") }
    val listState = state.chatList
    // 「算在底部」的容差：一行半。只给 scrollToBottom 的判底用，不影响精确对齐。
    val bottomSlack = with(LocalDensity.current) { 56.dp.toPx() }
    var showSessions by remember { mutableStateOf(false) }
    // 全屏看图器：非 null 时弹出，first=图片路径列表 second=初始下标。
    // 消息气泡和待发 chip 共用这一个出口，保证两处体验一致。
    var viewer by remember { mutableStateOf<Pair<List<String>, Int>?>(null) }
    // 对话里点文件卡片弹出的文本预览(64KB 上限)，与文件管理页同一套打开策略
    var filePreview by remember { mutableStateOf<File?>(null) }

    // 点消息里的文件卡片：按类型分流打开。附件落在 App 私有目录，
    // FileProvider 已授权 files-path，系统应用读得到。
    val openAttachment: (Attachment) -> Unit = { a ->
        val f = File(a.path)
        when {
            !f.isFile -> state.shell.notice = "文件不存在或已被清理：${a.name}"
            a.name.endsWith(".apk", true) -> runCatching { installApkFile(ctx, f) }
                .onFailure { state.shell.notice = "无法调起安装：${it.message}" }
            isTextLike(f) -> filePreview = f
            else -> runCatching { openFileGeneric(ctx, f) }
                .onFailure { state.shell.notice = "没有能打开这个文件的应用" }
        }
    }
    val clipboard = LocalClipboardManager.current
    // 长按复制：自绘浮条（复制 / 选择文字 / 分享）。
    // 不再用 SelectionContainer 包整行 —— 输入框持焦点时它的选区管理器会把长按事件吃掉，
    // 表现为「有键盘就选不中」，这也是之前长按时好时坏的根因。
    var copyTarget by remember { mutableStateOf<CopyTarget?>(null) }
    // 「选择文字」走原生 TextView 面板：只需要中间某一句时用它
    var selectText by remember { mutableStateOf<String?>(null) }
    // 顶部「模型 / 思考等级」两个切换弹窗
    var showModelPick by remember { mutableStateOf(false) }
    var showThinkPick by remember { mutableStateOf(false) }
    // 「添加未来任务」对话框开关：任务面板未来 Tab 的 + 按钮触发
    var showAddTask by remember { mutableStateOf(false) }
    val focusMgr = LocalFocusManager.current

    // 「重新编辑」把文本投递回来：填进输入框后立刻清空事件，避免重组时重复触发
    LaunchedEffect(state.composer.draftRequest) {
        val d = state.composer.draftRequest
        if (d.isNotEmpty()) {
            state.composer.chatInput = d
            state.composer.draftRequest = ""
        }
    }

    /**
     * 导入是 IO（复制 5MB 文件、解码大图重压），放主线程会卡帧，统一丢 IO 线程。
     * 失败静默跳过——单个文件坏了不该影响其它附件。
     */
    val importUris: (List<Uri>) -> Unit = { uris ->
        if (uris.isNotEmpty()) scope.launch {
            val results = withContext(Dispatchers.IO) {
                uris.map { Attachments.importDetailed(ctx, it, attachDir) }
            }
            val added = results.filterIsInstance<Attachments.ImportResult.Ok>().map { it.att }
            val fails = results.filterIsInstance<Attachments.ImportResult.Fail>()
            if (added.isNotEmpty()) state.composer.pendingAtts = state.composer.pendingAtts + added
            // 有选中的没导入成功要告诉用户具体哪个文件、什么原因，别让它以为发出去了
            if (fails.isNotEmpty()) {
                val detail = fails.take(3).joinToString("；") { "${it.name}（${it.reason}）" }
                val more = if (fails.size > 3) " 等 ${fails.size} 个" else ""
                state.shell.notice = "附件导入失败：$detail$more"
            }
        }
    }

    val imagePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.GetMultipleContents()
    ) { uris -> importUris(uris) }

    val filePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris -> importUris(uris) }

    // 键盘弹出时把快捷条收起来：IME + 快捷条 + 输入框一起挤压会话区，
    // 打字时其实不需要快捷条，让出这一行给消息内容。
    // 注意：本 Activity 用的是 windowSoftInputMode=adjustResize（窗口被缩小，不是 edge-to-edge），
    // 这种情况下 WindowInsets.ime 恒为 0，只能比较「窗口可见区域高度」和「根视图高度」来判断。
    val rootView = LocalView.current
    var keyboardOpen by remember { mutableStateOf(false) }
    DisposableEffect(rootView) {
        val r = Rect()
        val listener = android.view.ViewTreeObserver.OnGlobalLayoutListener {
            rootView.getWindowVisibleDisplayFrame(r)
            val rootH = rootView.rootView.height
            val hidden = rootH - r.bottom
            val open = hidden > rootH * 0.15f
            if (open != keyboardOpen) keyboardOpen = open
        }
        rootView.viewTreeObserver.addOnGlobalLayoutListener(listener)
        onDispose { rootView.viewTreeObserver.removeOnGlobalLayoutListener(listener) }
    }

    /**
     * 系统分享进来的内容（别的 App 长按分享文本/图片给机枢）。
     * 只填进输入框、不自动发送——用户通常还要补一句「总结这个」。
     */
    LaunchedEffect(state.composer.shareTicket) {
        if (state.composer.shareTicket > 0) {
            val t = state.composer.shareText
            val us = state.composer.shareUris
            state.composer.consumeShare()
            if (t.isNotEmpty()) state.composer.chatInput = if (state.composer.chatInput.isBlank()) t else state.composer.chatInput + "\n" + t
            if (us.isNotEmpty()) importUris(us)
        }
    }

    // 一次渲染全部消息：LazyColumn 只组合可见项，几百条也不会卡；
    // 早先的「加载更早」分页按钮点击无响应，已按反馈移除——用户要的是直接看全量历史。
    val groups by remember { derivedStateOf { groupMessages(state.session.messages) } }
    // 这里原本有个 itemCount，读了 state.turn.streamingText 却从头到尾没被使用过。
    // 代价是实打实的：流式每刷一批（60ms），整个 ChatScreen 函数体就失效重组一次，
    // 顶部栏、输入框、LaunchedEffect 全部跟着重跑一遍。已删除。
    // 余额自动刷：进页面查一次，之后每 60 秒一次（refreshBalance 内部有 30 秒节流，不会反复打接口）
    LaunchedEffect(Unit) {
        state.balanceState.refreshBalance()
        while (true) {
            delay(60_000L)
            state.balanceState.refreshBalance()
        }
    }

    // 跟随状态由「用户手势 + 是否还有内容可向下滚」共同决定。
    // 旧写法从布局 offset 反推 follow：手势一碰就关掉，再靠 offset 算回来，
    // 但回弹/流式注入会让那个判定瞬间不成立，follow 就再也不恢复——所以怎么翻都回到底部。
    var follow by remember { mutableStateOf(true) }
    // 进入/切换会话先无条件到底一次（否则打开会话会停在顶部），之后才按 follow 跟随
    var jumpPending by remember(state.session.sessionId) { mutableStateOf(true) }

    // 手指一碰列表就交出控制权：DragInteraction 在手势起始同步派发，抢在滚动 effect 之前
    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect { inter ->
            if (inter is DragInteraction.Start) follow = false
        }
    }
    // 用户把列表拉回底部，就把控制权还回来。
    // 这里不直接用 canScrollForward：它要求严格贴底，差 1px 就不恢复，用户滑到倒数第二行
    // 之后就会永远失去跟随，新内容不再进来。改成「最后一项已可见 + 距底不超过 bottomSlack」，
    // 容差判底的思路取自 CodeForge（它给 200px），这里取 56dp，既宽容又不会把正在读的人拽走。
    LaunchedEffect(listState) {
        snapshotFlow { listState.isNearBottom(bottomSlack) }.collect { near ->
            if (near) follow = true
        }
    }

    // 跟随用「一个常驻协程 + snapshotFlow 合帧」，不再拿 streamingText.length 当 effect key：
    // 后者每来一个 token 就取消并重启一次协程，配合每次全量滚动，是掉帧的主因。
    // snapshotFlow 在 collect 未返回期间只会读到最新值，天然合并高频变化，不会积压帧。
    LaunchedEffect(listState) {
        // 观察 messages.size + streamingText.length 两个真实 state：
        // itemCount 只是本次组合算出的局部量，snapshotFlow 里读到的是旧快照，不能当观察源。
        snapshotFlow { state.session.messages.size to state.turn.streamingText.length }.collect {
            if (jumpPending) {
                jumpPending = false
                listState.scrollToBottom()
                return@collect
            }
            if (!follow) return@collect
            // 合并高频变化：collect 挂起这 50ms 内，snapshotFlow 只保留最新值，
            // 所以 token 连发时不会「一个 token 滚一次」，滚动次数被压到每 50ms 一次；
            // 顺带让这一帧的布局先跑完，滚到的目标高度才是准的（CodeForge 用的是同一招）。
            // 最后一定还会再进来一次，所以流式结束时必定贴底。
            delay(50)
            // 挂起期间用户可能已经接管（拖动会把 follow 关掉），醒来后必须重新确认
            if (!follow || listState.isScrollInProgress) return@collect
            listState.scrollToBottom()
        }
    }

    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize()) {
        ChatHeader(
            state = state,
            onShowModelPick = { showModelPick = true },
            onShowThinkPick = { showThinkPick = true },
            onShowSessions = { showSessions = true },
        )

        // 任务面板固定在消息列表上方：对话翻滚后也能看到做到第几步。
        // 不塞进气泡里，是因为它是「当前状态」而不是某一条历史消息。
        TaskPanel(
            tasks = state.session.tasks,
            onCancel = state::cancelTask,
            onRetry = state::retryTask,
            onDelete = state::deleteTask,
            onStepState = state::setStepState,
            onAdd = { showAddTask = true },
        )

        MessageList(
            state = state,
            groups = groups,
            listState = listState,
            modifier = Modifier.weight(1f),
            focusMgr = focusMgr,
            clipboard = clipboard,
            onSetCopyTarget = { copyTarget = it },
            onPickQuick = { state.composer.chatInput = it },
            onPreviewImages = { paths, idx -> viewer = paths to idx },
            onOpenFile = { openAttachment(it) },
        )

        if (!keyboardOpen) QuickBar(
            // 只显示设置里开着开关的指令。刻意不用 remember 缓存：在设置页改完开关回到对话页要立刻生效
            quicks = state.prefs.quickCommands.filter { it.enabled },
            onPick = { q ->
                // 只填入输入框，不直接发送；输入框已有内容就换行追加，避免把正在写的东西冲掉
                state.composer.chatInput = if (state.composer.chatInput.isBlank()) q.content else state.composer.chatInput.trimEnd() + "\n" + q.content
            },
        )

        Composer(
            value = state.composer.chatInput,
            onChange = { state.composer.chatInput = it },
            compact = keyboardOpen,
            atts = state.composer.pendingAtts,
            onRemove = { i -> state.composer.pendingAtts = state.composer.pendingAtts.filterIndexed { idx, _ -> idx != i } },
            onAdd = { attachMenu = true },
            onSend = {
                val t = state.composer.chatInput.trim()
                if (t.isNotEmpty() || state.composer.pendingAtts.isNotEmpty()) {
                    // 自己发消息一律回到底部，哪怕刚才在翻历史
                    follow = true
                    // 忙时 send 内部会自动掐断当前回合，这里不用分短按/长按
                    state.send(t, state.composer.pendingAtts)
                    state.composer.chatInput = ""
                    state.composer.pendingAtts = emptyList()
                }
            },
            onPreviewImage = { path -> viewer = listOf(path) to 0 },
        )
    }

    // 一键回顶/回底：长对话翻历史时不用手动滑半天。右侧居中一列两个小圆钮，
    // 离开顶部才显示「回顶」、离开底部才显示「回底」，避免在该在的时候还占位。
    val navScope = rememberCoroutineScope()
    val navAtTop by remember { derivedStateOf { listState.firstVisibleItemIndex <= 1 } }
    val navAtBottom by remember { derivedStateOf {
        val li = listState.layoutInfo
        val lastIdx = li.visibleItemsInfo.lastOrNull()?.index ?: 0
        lastIdx >= li.totalItemsCount - 2
    } }
    Column(
        Modifier.align(Alignment.CenterEnd).padding(end = 6.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (!navAtTop) {
            Surface(
                shape = CircleShape,
                color = Card.copy(alpha = 0.92f),
                shadowElevation = 2.dp,
                modifier = Modifier.size(34.dp).clickable { navScope.launch { listState.animateScrollToItem(0) } },
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.ArrowUpward, "回到顶部", tint = TextMain, modifier = Modifier.size(18.dp))
                }
            }
        }
        if (!navAtBottom) {
            Surface(
                shape = CircleShape,
                color = Card.copy(alpha = 0.92f),
                shadowElevation = 2.dp,
                modifier = Modifier.size(34.dp).clickable { navScope.launch { listState.scrollToBottom() } },
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.ArrowDownward, "回到底部", tint = TextMain, modifier = Modifier.size(18.dp))
                }
            }
        }
    }

    // 长按浮条：叠在页面最上层，位置跟着触点走；点空白或点任一项都会收起
    copyTarget?.let { t ->
        CopyToolbar(
            anchorInRoot = Offset(t.anchor.x.toFloat(), t.anchor.y.toFloat()),
            onCopy = {
                clipboard.setText(AnnotatedString(t.text))
                state.shell.notice = "已复制 ${t.text.length} 字"
                copyTarget = null
            },
            onSelect = { selectText = t.text; copyTarget = null },
            onShare = { shareOut(ctx, t.text); copyTarget = null },
            onDismiss = { copyTarget = null },
        )
    }
    }

    // 原生选择面板：选择手柄、系统文本操作条都由系统提供，可自由选任意范围
    selectText?.let { txt ->
        TextSelectSheet(
            text = txt,
            onDismiss = { selectText = null },
            onCopy = { s ->
                clipboard.setText(AnnotatedString(s))
                state.shell.notice = "已复制 ${s.length} 字"
                selectText = null
            },
            onShare = { s -> shareOut(ctx, s); selectText = null },
        )
    }

    if (state.shell.showStopConfirm) {
        // 停止不可撤销：协程一 cancel，这一轮已经跑过的十几次工具调用全部作废。
        // 两个停止入口（顶栏图标 / 进度行文字）都贴着常用点击区，所以统一走二次确认。
        AlertDialog(
            onDismissRequest = { state.shell.showStopConfirm = false },
            containerColor = Card,
            shape = RoundedCornerShape(24.dp),
            title = { Text("停止这一轮？", color = TextMain, fontSize = 17.sp, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "已经执行过的步骤会保留在会话记录里，但这一轮不会继续往下跑。" +
                        "停下后可以直接发新消息重新开始。",
                    color = TextSub,
                    fontSize = 13.sp,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    state.shell.showStopConfirm = false
                    state.stop()
                }) {
                    Text("停止", color = Danger, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                }
            },
            dismissButton = {
                TextButton(onClick = { state.shell.showStopConfirm = false }) {
                    Text("继续跑", color = TextSub, fontSize = 13.sp)
                }
            },
        )
    }

    if (showModelPick) {
        AlertDialog(
            onDismissRequest = { showModelPick = false },
            containerColor = Card,
            shape = RoundedCornerShape(24.dp),
            title = { Text("切换模型", color = TextMain, fontSize = 17.sp, fontWeight = FontWeight.Bold) },
            text = {
                Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState())) {
                    // 最近用过的排前面：模型一多，按配置顺序排等于每次都要在十几项里找同一个
                    val recent = state.prefs.recentProfileIds
                    val ordered = state.prefs.profiles.sortedBy {
                        if (it.id in recent) recent.indexOf(it.id)
                        else recent.size + state.prefs.profiles.indexOf(it)
                    }
                    // 「当前」以本会话生效模型为准；会话绑定失效时回落全局，和引擎的实际选择保持一致
                    val effective = state.sessionModelId
                        .takeIf { id -> state.prefs.profiles.any { it.id == id } }
                        ?: state.prefs.activeProfileId
                    ordered.forEach { p ->
                        val on = p.id == effective
                        Row(
                            Modifier.fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (on) AccentSoft else Color.Transparent)
                                .clickable { state.switchModel(p.id); showModelPick = false }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    p.name,
                                    color = if (on) AccentDeep else TextMain,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                                Text(p.model, color = TextDim, fontSize = 11.sp, maxLines = 1)
                            }
                            if (on) JChip("当前", Color.White, AccentDeep)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showModelPick = false }) {
                    Text("关闭", color = TextSub, fontSize = 12.sp)
                }
            },
        )
    }

    // 思考等级：档位直接对应请求里的 reasoning 强度，说明写清楚免得用户猜
    if (state.git.showRollback) {
        RollbackDialog(state) { state.git.showRollback = false }
    }
    if (showThinkPick) {
        AlertDialog(
            onDismissRequest = { showThinkPick = false },
            containerColor = Card,
            shape = RoundedCornerShape(24.dp),
            title = { Text("思考等级", color = TextMain, fontSize = 17.sp, fontWeight = FontWeight.Bold) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    listOf(
                        "off" to "关 — 跳过思考，最快最省",
                        "low" to "低 — 顺手想一步",
                        "medium" to "中 — 默认，日常权衡",
                        "high" to "高 — 难题多推演，更耗 token",
                    ).forEach { (v, desc) ->
                        val on = state.prefs.thinkingLevel == v
                        Row(
                            Modifier.fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (on) AccentSoft else Color.Transparent)
                                .clickable { state.setThinkingLevel(v); showThinkPick = false }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                desc,
                                color = if (on) AccentDeep else TextMain,
                                fontSize = 13.sp,
                                modifier = Modifier.weight(1f),
                            )
                            if (on) JChip("当前", Color.White, AccentDeep)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showThinkPick = false }) {
                    Text("关闭", color = TextSub, fontSize = 12.sp)
                }
            },
        )
    }

    if (attachMenu) {
        AttachmentDialog(
            onDismiss = { attachMenu = false },
            onPickImages = { attachMenu = false; imagePicker.launch("image/*") },
            onPickFiles = { attachMenu = false; filePicker.launch(arrayOf("*/*")) },
        )
    }

    // 全屏看图器：挂在 ChatScreen 顶层，消息缩略图/待发 chip 点击都走这里
    viewer?.let { (paths, idx) ->
        ImageViewerDialog(
            images = paths,
            startIndex = idx,
            onDismiss = { viewer = null },
        )
    }

    // 文本附件预览：只读前 64KB，超大文本不整体载入
    filePreview?.let { f ->
        val text = remember(f) {
            runCatching {
                f.readTextLimited()
            }.getOrElse { "读取失败：${it.message}" }
        }
        AlertDialog(
            onDismissRequest = { filePreview = null },
            containerColor = Card,
            shape = RoundedCornerShape(20.dp),
            title = {
                Text(f.name, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            },
            text = {
                Box(Modifier.heightIn(max = 420.dp)) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        Text(
                            text,
                            color = TextSub,
                            fontSize = 11.sp,
                            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { filePreview = null }) {
                    Text("关闭", color = AccentDeep, fontSize = 13.sp)
                }
            },
        )
    }

    if (showSessions) {
        SessionDialog(
            search = { q -> state.searchSessions(q) },
            sessionsKey = state.sessionMetas,
            current = state.session.sessionId,
            onPick = { id -> showSessions = false; state.switchSession(id) },
            onDelete = { id -> state.removeSession(id) },
            onExport = { id -> state.exportSession(id) },
            onRename = { id, title -> state.renameSession(id, title) },
            onBindRole = { id, roleId ->
                // 只有当前会话能直接改引擎角色；给别的会话绑角色只写库，切过去时生效
                if (id == state.session.sessionId) {
                    if (roleId.isBlank()) state.unbindSessionCharacter()
                    else state.bindSessionCharacter(roleId)
                } else {
                    state.bindSessionCharacterById(id, roleId)
                }
            },
            characters = state.chars.characters,
            onCompact = { showSessions = false; state.compressNow() },
            onNew = { showSessions = false; state.newSession() },
            onClose = { showSessions = false },
        )
    }

    // 添加未来任务：只收一个标题。步骤留给模型后续用 task_update 补——
    // 用户在这里只负责「把想做的事记下来」，不需要现在就想好分几步。
    if (showAddTask) {
        var title by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAddTask = false },
            containerColor = Card,
            shape = RoundedCornerShape(20.dp),
            title = {
                Text("添加未来任务", color = TextMain, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            },
            text = {
                JField(
                    label = "标题",
                    value = title,
                    onChange = { title = it },
                    placeholder = "例如：把相册导到电脑",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    state.addFutureTask(title)
                    showAddTask = false
                }) { Text("添加", color = AccentDeep, fontWeight = FontWeight.Medium) }
            },
            dismissButton = {
                TextButton(onClick = { showAddTask = false }) { Text("取消", color = TextDim) }
            },
        )
    }

}

/**
 * 对话页顶栏：标题 + 运行状态副标题 + 模型/思考/余额 chip + 右侧动作按钮。
 * 从 ChatScreen 主体拆出：这块只读 state、不碰局部状态，独立后可用 @Preview 单独预览。
 */
@Composable
internal fun ChatHeader(
    state: AppState,
    onShowModelPick: () -> Unit,
    onShowThinkPick: () -> Unit,
    onShowSessions: () -> Unit,
) {
    // 模型与思考等级并到标题行里（余额两侧），正文少占一行空白。
    // 读一下 configVersion，切换后这里才会跟着重组（prefs 本身不是 Compose 状态）。
    val cfgVer = state.shell.configVersion
    val hasProfiles = cfgVer >= 0 && state.prefs.profiles.isNotEmpty()
    // 余额只有提供公开余额接口的厂商才有值，没有的话不占位、不留空档
    val showBalance = state.balanceState.balanceSupported() && (state.balanceState.balance != null || state.balanceState.balanceLoading)
    JHeader(
        title = "对话",
        subtitle = when {
            state.turn.stepPaused -> "已暂停 · 等你决定是否继续"
            // 运行中只说「在干活」，不重复工具名：工具名+参数+轮次已经统一由
            // 消息流底部的 BusyRow 那一行承担，顶栏再喊一遍只会白占一行注意力。
            state.turn.busy -> "运行中…"
            !state.prefs.isConfigured() -> "未配置模型，请先到「设置」填写"
            else -> {
                // 编号按「当前会话内的用户轮次」算，新建会话自动回到 1
                val turn = state.session.messages.count { it.role == Role.USER }
                var base = if (turn == 0) "新会话 · 就绪" else "会话 #$turn · 就绪"
                // 会话绑定了角色：显式告知当前是谁在对话（默认人格不显示）
                if (state.sessionCharacterName.isNotBlank()) base = "角色 ${state.sessionCharacterName} · $base"
                // 分支隔离：项目对话显示所在分支，有未提交改动时显式提醒
                if (state.prefs.gitEnabled && state.git.currentBranch != "main") {
                    base + " · 分支 " + state.git.currentBranch + (if (state.git.gitDirty) " · 有未提交改动" else "")
                } else base
            }
        },
        subtitleColor = when {
            state.turn.busy -> Accent
            !state.prefs.isConfigured() -> Warn
            else -> TextDim
        },
        titleTrailing = {
            if (hasProfiles) {
                // 显示「本会话实际生效」的模型，而不是全局当前档案：
                // 翻旧会话时这两者常常不同，显示错了会让用户以为换个模型没生效
                SwitchChip(state.currentModelName()) { onShowModelPick() }
                if (showBalance) Spacer(Modifier.width(7.dp))
            }
            if (showBalance) BalanceTag(state)
            if (hasProfiles) {
                if (showBalance) Spacer(Modifier.width(7.dp))
                SwitchChip("思考：" + thinkLabel(state.prefs.thinkingLevel)) { onShowThinkPick() }
            }
        },
    ) {
        if (state.turn.stepPaused) {
            JIconButton(Icons.Filled.PlayArrow, "继续", tint = AccentDeep, bg = AccentSoft, border = Color.Transparent) {
                state.continueStep()
            }
        }
        if (state.turn.busy) {
            JIconButton(Icons.Outlined.Stop, "停止", tint = Danger, bg = DangerSoft, border = Color.Transparent) {
                state.shell.showStopConfirm = true
            }
        }
        // 分支隔离：项目对话才有「合并回主对话 / 回退版本」入口
        if (state.prefs.gitEnabled && state.git.currentBranch != "main") {
            JIconButton(Icons.Outlined.Hub, "合并到主对话", modifier = Modifier.padding(start = 8.dp)) {
                state.mergeCurrentToMain()
            }
            JIconButton(Icons.Outlined.Refresh, "回退版本", modifier = Modifier.padding(start = 8.dp)) {
                state.git.showRollback = true
            }
        }
        // 会话入口只留一个：列表 / 搜索 / 切换 / 导出 / 新建 都在同一个弹窗里，
        // 不再让「历史会话」和「新会话」两个按钮抢同一件事。
        JIconButton(Icons.Outlined.ChatBubbleOutline, "会话", modifier = Modifier.padding(start = 8.dp)) {
            onShowSessions()
        }
    }
}

/**
 * 回退对话框：列出当前对话工作副本的提交历史，选一条即 --hard 回退（丢弃其后改动）。
 */
@Composable
internal fun RollbackDialog(state: AppState, onDismiss: () -> Unit) {
    val commits = remember(state.session.sessionId) { state.gitLog() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("回退到历史版本") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "选一条提交回退（--hard 会丢弃它之后的未提交改动，仅影响本对话的工作副本）：",
                    color = TextDim,
                    fontSize = 13.sp,
                )
                Spacer(Modifier.height(8.dp))
                if (commits.isEmpty()) {
                    Text("这个对话还没有提交记录。", color = TextDim, fontSize = 13.sp)
                } else {
                    commits.forEach { (oid, msg) ->
                        TextButton(onClick = { state.rollbackTo(oid); onDismiss() }) {
                            Text(oid.take(7) + "  " + msg, fontSize = 13.sp, color = TextMain)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

/**
 * 加载中的占位骨架。
 *
 * 之前 loading 期间列表什么都不画，界面是一整片空白——用户分不清「在加载」还是
 * 「这个会话就是空的」，冷启动那几百毫秒里像是点了没反应。
 * 骨架给出可辨认的形状，比转圈更能预告接下来会出现什么。
 * 用呼吸透明度而不是扫光渐变：少一层 Brush 绘制，长列表里不额外占帧。
 */
@Composable
internal fun ChatSkeleton(rows: Int = 3) {
    val alpha by rememberInfiniteTransition(label = "skeleton").animateFloat(
        initialValue = 0.32f,
        targetValue = 0.78f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "skeletonAlpha",
    )
    Column(Modifier.fillMaxWidth().padding(top = 10.dp)) {
        repeat(rows) { i ->
            // 交替左右、长短不一：模仿「用户短句 + 助手长段」的真实节奏，
            // 一眼看上去就像在加载一段对话，而不是三根一模一样的灰条。
            val mine = i % 2 == 0
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = if (i == 0) 0.dp else 20.dp),
                horizontalAlignment = if (mine) Alignment.End else Alignment.Start,
            ) {
                Box(
                    Modifier
                        .width(if (mine) 132.dp else 208.dp)
                        .height(12.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background((if (mine) AccentSoft else CardAlt).copy(alpha = alpha)),
                )
                Box(
                    Modifier
                        .padding(top = 8.dp)
                        .width(if (mine) 96.dp else 168.dp)
                        .height(12.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background((if (mine) AccentSoft else CardAlt).copy(alpha = alpha)),
                )
            }
        }
    }
}

/* ---------------- 空状态 ---------------- */

@Composable
internal fun EmptyState(
    onPick: (String) -> Unit,
    configured: Boolean = true,
    onOpenSettings: () -> Unit = {},
) {
    Column(Modifier.fillMaxWidth().padding(top = 26.dp)) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = AccentSoft,
            modifier = Modifier.size(56.dp),
        ) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Icon(Icons.Outlined.Hub, null, tint = Accent, modifier = Modifier.size(28.dp))
            }
        }
        Text(
            "机枢 · 端侧智能体",
            color = TextMain,
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(top = 14.dp),
        )
        // 没配模型时先说这一步：之前空态只讲能干什么，
        // 用户点第一句话发出去才看到报错，等于把最容易卡住的一步藏起来了。
        if (!configured) {
            Surface(
                color = WarnSoft,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
            ) {
                Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                    Text(
                        "还差一步：先配置模型",
                        color = TextMain,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        "填上接口地址、API Key 和模型名就能开始对话。点下面按钮直达设置。",
                        color = TextSub,
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                    Surface(
                        color = Accent,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.padding(top = 10.dp).clickable { onOpenSettings() },
                    ) {
                        Row(
                            Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Outlined.Tune, null, tint = Color.White, modifier = Modifier.size(14.dp))
                            Text(
                                "去设置",
                                color = Color.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.padding(start = 6.dp),
                            )
                        }
                    }
                }
            }
        }
        Text(
            "我能真的操作这台手机：跑 shell（含 root）、读写文件、点屏幕、输入文字、跨 App 完成任务。",
            color = TextSub,
            fontSize = 13.sp,
            lineHeight = 19.sp,
            modifier = Modifier.padding(top = 12.dp),
        )
        // 构建能力单独一段：这是和"会点屏幕"完全不同的卖点，挤在上句末尾会读漏。
        Text(
            "还能在手机里直接编译 APK：内置 JDK 21、Gradle 8.5、Android SDK 与 Maven 依赖，装好构建环境后全程离线可用 —— 改代码、出包、装回手机都能在会话里让它做。",
            color = TextSub,
            fontSize = 13.sp,
            lineHeight = 19.sp,
            modifier = Modifier.padding(top = 8.dp),
        )
        Text(
            "试试这些",
            color = TextDim,
            fontSize = 11.sp,
            modifier = Modifier.padding(start = 2.dp, top = 20.dp, bottom = 8.dp),
        )
        listOf(
            "看看我现在在哪个应用，屏幕上有什么",
            "查一下手机内存和存储还剩多少",
            "把剪贴板内容整理成待办写到文件",
        ).forEach { s ->
            Surface(
                color = Card,
                shape = RoundedCornerShape(14.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, Line),
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp).clickable { onPick(s) },
            ) {
                Row(
                    Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Outlined.ChatBubbleOutline, null, tint = TextDim, modifier = Modifier.size(15.dp))
                    Text(
                        s,
                        color = TextMain,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(start = 10.dp),
                    )
                }
            }
        }
    }
}

@Composable
internal fun BusyRow(
    tool: String,
    iteration: Int = 0,
    maxIterations: Int = 0,
    elapsedMs: Long = 0L,
    onCancel: (() -> Unit)? = null,
) {
    // 长任务的「跑到哪了」要有形状而不只是文字：一轮十几步时，
    // 光看「第 6/8 轮」判断不出还剩多久，进度条至少给出可感的速度
    val hasProgress = iteration > 0 && maxIterations > 0
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Surface(shape = CircleShape, color = AccentSoft, modifier = Modifier.size(22.dp)) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.Hub, null, tint = Accent, modifier = Modifier.size(13.dp))
                }
            }
            // 这一行只负责「跑到哪了」：轮次 + 进度条 + 停止。
            // 「在跑哪个工具、参数是什么」由消息流里的 RunningToolCard 承担，
            // 两处都写工具名等于同一句话说两遍，白白拉长首屏。
            val label = if (tool.isNotEmpty()) "执行中…" else "正在思考…"
            // 只报「第几轮」不报分母：maxIterations 是个很高的天花板（如 200），
            // 写成 6/200 会被读成「才跑了 3%」，而真实剩余量取决于任务本身，分母给不出信息。
            val stepLabel = if (iteration > 0) "$label · 第 $iteration 轮" else label
            // 耗时每秒随 state.turn.clockTick 刷新：长工具静默跑几分钟时，这是唯一在动的信号
            val spentLabel = if (elapsedMs > 0) " · 已用 ${formatElapsed(elapsedMs)}" else ""
            Text(
                stepLabel + spentLabel,
                color = TextSub,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 8.dp).weight(1f),
            )
            if (onCancel != null) {
                // 停止按钮就放在「正在跑」这一行：进度越久越想停，别让它只在顶栏呆着
                Text(
                    "停止",
                    color = Danger,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { onCancel() }
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
        }
        if (hasProgress) {
            Spacer(Modifier.height(6.dp))
            LinearProgressIndicator(
                progress = (iteration.toFloat() / maxIterations).coerceIn(0f, 1f),
                modifier = Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)),
                color = Accent,
                trackColor = Color.White.copy(alpha = 0.7f),
            )
        }
    }
}

/* ---------------- 消息 ---------------- */

