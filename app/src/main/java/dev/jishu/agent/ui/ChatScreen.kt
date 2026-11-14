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
@Composable
private fun ContinueRow(onContinue: () -> Unit) {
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
    // 输入框文字提升到 AppState(state.chatInput)，切页面/切 tab 不再丢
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
            !f.isFile -> state.notice = "文件不存在或已被清理：${a.name}"
            a.name.endsWith(".apk", true) -> runCatching { installApkFile(ctx, f) }
                .onFailure { state.notice = "无法调起安装：${it.message}" }
            isTextLike(f) -> filePreview = f
            else -> runCatching { openFileGeneric(ctx, f) }
                .onFailure { state.notice = "没有能打开这个文件的应用" }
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
    LaunchedEffect(state.draftRequest) {
        val d = state.draftRequest
        if (d.isNotEmpty()) {
            state.chatInput = d
            state.draftRequest = ""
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
            if (added.isNotEmpty()) state.pendingAtts = state.pendingAtts + added
            // 有选中的没导入成功要告诉用户具体哪个文件、什么原因，别让它以为发出去了
            if (fails.isNotEmpty()) {
                val detail = fails.take(3).joinToString("；") { "${it.name}（${it.reason}）" }
                val more = if (fails.size > 3) " 等 ${fails.size} 个" else ""
                state.notice = "附件导入失败：$detail$more"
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
    LaunchedEffect(state.shareTicket) {
        if (state.shareTicket > 0) {
            val t = state.shareText
            val us = state.shareUris
            state.consumeShare()
            if (t.isNotEmpty()) state.chatInput = if (state.chatInput.isBlank()) t else state.chatInput + "\n" + t
            if (us.isNotEmpty()) importUris(us)
        }
    }

    // 一次渲染全部消息：LazyColumn 只组合可见项，几百条也不会卡；
    // 早先的「加载更早」分页按钮点击无响应，已按反馈移除——用户要的是直接看全量历史。
    val groups by remember { derivedStateOf { groupMessages(state.messages) } }
    // 这里原本有个 itemCount，读了 state.streamingText 却从头到尾没被使用过。
    // 代价是实打实的：流式每刷一批（60ms），整个 ChatScreen 函数体就失效重组一次，
    // 顶部栏、输入框、LaunchedEffect 全部跟着重跑一遍。已删除。
    // 余额自动刷：进页面查一次，之后每 60 秒一次（refreshBalance 内部有 30 秒节流，不会反复打接口）
    LaunchedEffect(Unit) {
        state.refreshBalance()
        while (true) {
            delay(60_000L)
            state.refreshBalance()
        }
    }

    // 跟随状态由「用户手势 + 是否还有内容可向下滚」共同决定。
    // 旧写法从布局 offset 反推 follow：手势一碰就关掉，再靠 offset 算回来，
    // 但回弹/流式注入会让那个判定瞬间不成立，follow 就再也不恢复——所以怎么翻都回到底部。
    var follow by remember { mutableStateOf(true) }
    // 进入/切换会话先无条件到底一次（否则打开会话会停在顶部），之后才按 follow 跟随
    var jumpPending by remember(state.sessionId) { mutableStateOf(true) }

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
        snapshotFlow { state.messages.size to state.streamingText.length }.collect {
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
            tasks = state.tasks,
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
            onPickQuick = { state.chatInput = it },
            onPreviewImages = { paths, idx -> viewer = paths to idx },
            onOpenFile = { openAttachment(it) },
        )

        if (!keyboardOpen) QuickBar(
            // 只显示设置里开着开关的指令。刻意不用 remember 缓存：在设置页改完开关回到对话页要立刻生效
            quicks = state.prefs.quickCommands.filter { it.enabled },
            onPick = { q ->
                // 只填入输入框，不直接发送；输入框已有内容就换行追加，避免把正在写的东西冲掉
                state.chatInput = if (state.chatInput.isBlank()) q.content else state.chatInput.trimEnd() + "\n" + q.content
            },
        )

        Composer(
            value = state.chatInput,
            onChange = { state.chatInput = it },
            compact = keyboardOpen,
            atts = state.pendingAtts,
            onRemove = { i -> state.pendingAtts = state.pendingAtts.filterIndexed { idx, _ -> idx != i } },
            onAdd = { attachMenu = true },
            onSend = {
                val t = state.chatInput.trim()
                if (t.isNotEmpty() || state.pendingAtts.isNotEmpty()) {
                    // 自己发消息一律回到底部，哪怕刚才在翻历史
                    follow = true
                    // 忙时 send 内部会自动掐断当前回合，这里不用分短按/长按
                    state.send(t, state.pendingAtts)
                    state.chatInput = ""
                    state.pendingAtts = emptyList()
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
                state.notice = "已复制 ${t.text.length} 字"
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
                state.notice = "已复制 ${s.length} 字"
                selectText = null
            },
            onShare = { s -> shareOut(ctx, s); selectText = null },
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
    if (state.showRollback) {
        RollbackDialog(state) { state.showRollback = false }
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
                f.inputStream().buffered().use { it.readNBytes(64 * 1024).toString(Charsets.UTF_8) }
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
            current = state.sessionId,
            onPick = { id -> showSessions = false; state.switchSession(id) },
            onDelete = { id -> state.removeSession(id) },
            onExport = { id -> state.exportSession(id) },
            onRename = { id, title -> state.renameSession(id, title) },
            onBindRole = { id, roleId ->
                // 只有当前会话能直接改引擎角色；给别的会话绑角色只写库，切过去时生效
                if (id == state.sessionId) {
                    if (roleId.isBlank()) state.unbindSessionCharacter()
                    else state.bindSessionCharacter(roleId)
                } else {
                    state.bindSessionCharacterById(id, roleId)
                }
            },
            characters = state.characters,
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
private fun ChatHeader(
    state: AppState,
    onShowModelPick: () -> Unit,
    onShowThinkPick: () -> Unit,
    onShowSessions: () -> Unit,
) {
    // 模型与思考等级并到标题行里（余额两侧），正文少占一行空白。
    // 读一下 configVersion，切换后这里才会跟着重组（prefs 本身不是 Compose 状态）。
    val cfgVer = state.configVersion
    val hasProfiles = cfgVer >= 0 && state.prefs.profiles.isNotEmpty()
    // 余额只有提供公开余额接口的厂商才有值，没有的话不占位、不留空档
    val showBalance = state.balanceSupported() && (state.balance != null || state.balanceLoading)
    JHeader(
        title = "对话",
        subtitle = when {
            state.stepPaused -> "已暂停 · 等你决定是否继续"
            state.busy && state.runningTool.isNotEmpty() -> "正在执行 ${state.runningTool}"
            state.busy -> "思考中…"
            !state.prefs.isConfigured() -> "未配置模型，请先到「设置」填写"
            else -> {
                // 编号按「当前会话内的用户轮次」算，新建会话自动回到 1
                val turn = state.messages.count { it.role == Role.USER }
                var base = if (turn == 0) "新会话 · 就绪" else "会话 #$turn · 就绪"
                // 会话绑定了角色：显式告知当前是谁在对话（默认人格不显示）
                if (state.sessionCharacterName.isNotBlank()) base = "角色 ${state.sessionCharacterName} · $base"
                // 分支隔离：项目对话显示所在分支，有未提交改动时显式提醒
                if (state.prefs.gitEnabled && state.currentBranch != "main") {
                    base + " · 分支 " + state.currentBranch + (if (state.gitDirty) " · 有未提交改动" else "")
                } else base
            }
        },
        subtitleColor = when {
            state.busy -> Accent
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
        if (state.stepPaused) {
            JIconButton(Icons.Filled.PlayArrow, "继续", tint = AccentDeep, bg = AccentSoft, border = Color.Transparent) {
                state.continueStep()
            }
        }
        if (state.busy) {
            JIconButton(Icons.Outlined.Stop, "停止", tint = Danger, bg = DangerSoft, border = Color.Transparent) {
                state.stop()
            }
        }
        // 分支隔离：项目对话才有「合并回主对话 / 回退版本」入口
        if (state.prefs.gitEnabled && state.currentBranch != "main") {
            JIconButton(Icons.Outlined.Hub, "合并到主对话", modifier = Modifier.padding(start = 8.dp)) {
                state.mergeCurrentToMain()
            }
            JIconButton(Icons.Outlined.Refresh, "回退版本", modifier = Modifier.padding(start = 8.dp)) {
                state.showRollback = true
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
private fun RollbackDialog(state: AppState, onDismiss: () -> Unit) {
    val commits = remember(state.sessionId) { state.gitLog() }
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
 * 消息列表：空态 / 「加载更早」出口 / 分组渲染（工具结果折成一张卡）/ 流式占位 / 续写提示。
 * 从 ChatScreen 主体拆出：这是主体里最大的一块，独立后主函数只剩状态声明与弹窗调度。
 */
@Composable
private fun MessageList(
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
    // 原来这个判断直接写在每个 item 的 lambda 里：state.messages.indexOfLast {...}
    // 对整条列表线性扫描，而它被调了两次、又被每个 Step 组各调两次——流式输出时
    // 每 60ms 一次重组，列表 N 条就是 O(N²)。这里提到列表外只算一次，列表增长时
    // 单帧成本从平方降到线性。
    val lastAssistantIdx = remember(groups) {
        var last = -1
        for (i in state.messages.indices) if (state.messages[i].role == Role.ASSISTANT) last = i
        last
    }

    LazyColumn(
        modifier.fillMaxWidth(),
        state = listState,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // loading 期间不显示空会话引导：消息还在后台加载，EmptyState 露一下就被顶掉，
        // 是一次明显的闪烁。加载完 loading 置 false，该显示引导时自然会显示。
        if (state.messages.isEmpty() && !state.loading) item { EmptyState(onPick = onPickQuick) }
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
                                state.notice = "已复制 ${txt.length} 字"
                            }
                        },
                        onRetry = if (!state.busy && g.index == lastAssistantIdx)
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
                if (m.role == Role.USER && !state.busy) ({ state.recallUser(i) }) else null
            // 「重答」只挂在最后一条助手回复上，避免对历史消息误操作
            val retryAction: (() -> Unit)? =
                if (m.role == Role.ASSISTANT && !state.busy && i == lastAssistantIdx)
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
                        state.notice = "已复制 ${txt.length} 字"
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
        if (state.runningTool.isNotEmpty()) {
            item(key = "running-tool-card") {
                RunningToolCard(state.runningTool, state.runningToolArgs)
            }
        }
        // 流式气泡：判据只用 state.busy，绝不在这里读 state.streamingText。
        // 只要 LazyColumn 的 content lambda 里出现一次 streamingText 读取，每来一批增量（60ms）
        // 整段 DSL 就失效重跑：重新遍历全部消息、重建每个 item 的 lambda。
        // 「显示气泡还是显示等待条」的判断下推进 StreamingRow，content lambda 就不再被流式刷新打动。
        if (state.busy) item { StreamingRow(state) }

        // 上一轮结束时模型想继续说但被轮次上限截断：给一个明确的「继续」入口，
        // 而不是只在提示条里让用户自己去想该说什么。
        // 轮次上限、长度截断都走同一个入口：续跑不新增用户消息，历史里不会多出一条「继续」
        val last = state.messages.lastOrNull()
        if (!state.busy && (state.turnLimitHit || state.lastTruncated) && last != null &&
            last.role == Role.ASSISTANT && last.text.isNotBlank()
        ) {
            item { ContinueRow(onContinue = { state.continueWriting() }) }
        }
    }
}

/**
 * 流式中的最后一条消息，或「等待条」。
 *
 * 单独拆成 Composable 只有一个目的：让 state.streamingText 的读取发生在这里，
 * 而不是发生在 LazyColumn 的 content lambda 里。重组范围因此从
 * 「整个 ChatScreen + 整段列表 DSL」收缩到「这一个气泡」。
 * 流式掉帧在 UI 侧剩下的最大一块开销就是这个重组范围，不是滚动本身。
 *
 * 调用结构会随内容在 MessageRow / BusyRow 之间切换，Compose 按 group 位置处理这种分支，
 * 不会报错，也不需要额外处理。
 */
@Composable
private fun StreamingRow(state: AppState) {
    val text = state.streamingText
    val reasoning = state.streamingReasoning
    // 还没吐出正文（纯推理中 / 刚发起请求）：显示工具进度等待条
    if (text.isEmpty() && reasoning.isEmpty()) {
        BusyRow(
            state.runningTool,
            state.progressIteration,
            state.progressMax,
            onCancel = { state.stop() },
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
        cfg = state.themeConfig,
    )
}


/** 思考等级的中文短标签（顶部 chip 用，越短越好）。 */
private fun thinkLabel(v: String): String = when (v) {
    "low" -> "低"
    "medium" -> "中"
    "high" -> "高"
    else -> "关"
}

/** 顶部可点小 chip：文字 + 下拉箭头，点开弹选框。 */
@Composable
private fun SwitchChip(label: String, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(9.dp),
        color = CardAlt,
        border = androidx.compose.foundation.BorderStroke(1.dp, Line),
        // 标题行里位置有限：模型名过长时截断，不挤压右侧的余额 / 会话按钮
        modifier = Modifier.widthIn(max = 130.dp).clickable(onClick = onClick),
    ) {
        Text(
            label + " ▾",
            color = TextSub,
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
        )
    }
}

/** 把一段文本交给系统分享面板（只分享，不往输入框里塞）。 */
private fun shareOut(ctx: android.content.Context, text: String) {
    if (text.isBlank()) return
    val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(android.content.Intent.EXTRA_TEXT, text)
    }
    runCatching {
        ctx.startActivity(
            android.content.Intent.createChooser(send, "分享到").apply {
                addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        )
    }
}

/* ---------------- 输入区 ---------------- */

@Composable
@OptIn(ExperimentalFoundationApi::class)
private fun Composer(
    value: String,
    onChange: (String) -> Unit,
    compact: Boolean = false,
    atts: List<Attachment>,
    onRemove: (Int) -> Unit,
    onAdd: () -> Unit,
    onSend: () -> Unit,
    onPreviewImage: (String) -> Unit = {},
) {
    val enabled = value.isNotBlank() || atts.isNotEmpty()
    Column(Modifier.fillMaxWidth().background(Card)) {
        // 消息区（页面底色）到输入区的过渡用极淡渐变，不再画 1dp 硬分隔线
        Box(
            Modifier.fillMaxWidth().height(if (compact) 6.dp else 14.dp)
                .background(Brush.verticalGradient(listOf(Bg, Card)))
        )

        if (atts.isNotEmpty()) {
            LazyRow(
                Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(atts.size) { i ->
                    AttachChip(
                        atts[i],
                        onRemove = { onRemove(i) },
                        onPreview = { onPreviewImage(atts[i].path) },
                    )
                }
            }
        }

        Row(
            Modifier.fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = if (compact) 6.dp else 10.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            Surface(
                shape = CircleShape,
                color = CardAlt,
                border = androidx.compose.foundation.BorderStroke(1.dp, Line),
                modifier = Modifier.size(46.dp).clickable { onAdd() },
            ) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(
                        Icons.Filled.Add,
                        contentDescription = "添加附件",
                        tint = TextSub,
                        modifier = Modifier.size(21.dp),
                    )
                }
            }
            Box(Modifier.width(8.dp))
            OutlinedTextField(
                value = value,
                onValueChange = onChange,
                modifier = Modifier.weight(1f),
                placeholder = {
                    Text("让机枢做事，或贴一张图和文件", color = TextDim, fontSize = 13.sp)
                },
                maxLines = 5,
                shape = FieldShape,
                textStyle = TextStyle(fontSize = 14.sp, color = TextMain),
                // 右下角给换行键而不是「发送」：长文本编辑时更需要回车换行，发送走右侧发送按钮
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Default),
                keyboardActions = KeyboardActions(),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = CardAlt,
                    unfocusedContainerColor = CardAlt,
                    focusedBorderColor = Line,
                    unfocusedBorderColor = Color.Transparent,
                    cursorColor = Accent,
                ),
            )
            Box(Modifier.width(10.dp))
            Surface(
                shape = CircleShape,
                color = if (enabled) Accent else Color(0xFFE4E7EB),
                // 单击发送：不忙即发，忙时由 send 内部自动掐断当前回合
                modifier = Modifier.size(46.dp).clickable(enabled = enabled) { onSend() },
            ) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(
                        Icons.Filled.ArrowUpward,
                        contentDescription = "发送",
                        tint = if (enabled) Color.White else TextDim,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

/** 输入框上方的快捷指令条：点一下把预设文本填进输入框，不发送。 */
@Composable
private fun QuickBar(quicks: List<QuickCommand>, onPick: (QuickCommand) -> Unit) {
    if (quicks.isEmpty()) return
    LazyRow(
        Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 9.dp, bottom = 1.dp),
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        items(quicks.size) { i ->
            val q = quicks[i]
            Surface(
                color = AccentSoft,
                shape = RoundedCornerShape(999.dp),
                modifier = Modifier.clickable { onPick(q) },
            ) {
                Text(
                    q.label.ifBlank { "未命名" },
                    color = AccentDeep,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                )
            }
        }
    }
}

/**
 * 标题栏右侧的余额小标签，紧挨着标题，不占正文空间。
 * 只有 DeepSeek 这类提供公开余额接口的厂商才显示；其它厂商不占位置，也不编假数字。
 * 没有刷新按钮：进页面查一次，之后每 60 秒自动刷，每轮对话结束也会刷。
 */
@Composable
private fun BalanceTag(state: AppState) {
    if (!state.balanceSupported()) return
    val b = state.balance
    val text = when {
        b != null -> b.display()
        state.balanceLoading -> "\u2026"
        else -> return
    }
    Text(
        text,
        color = if (b != null && b.available) TextSub else Warn,
        fontSize = 12.sp,
        fontWeight = FontWeight.Medium,
    )
}

/** 待发附件的小方片：图片给缩略图，文件给类型标签。右上角的 × 单独可点。 */
@Composable
private fun AttachChip(a: Attachment, onRemove: () -> Unit, onPreview: () -> Unit = {}) {
    // 缩略图提到 Box 外层算：图片解出来了 chip 就是 64dp 方块(点它看大图)，
    // 解不出/非图片(以及解码失败的图)走自适应宽的文件条——显示真名，不再只给个扩展名。
    val bmp = if (a.isImage) remember(a.path) { Images.thumbnail(a.path, 160) } else null
    Box(
        Modifier
            .height(64.dp)
            .then(
                if (bmp != null) {
                    Modifier.width(64.dp).clickable { onPreview() }
                } else {
                    Modifier.widthIn(min = 64.dp, max = 150.dp)
                },
            ),
    ) {
        val shape = RoundedCornerShape(13.dp)
        if (bmp != null) {
            Image(
                bmp.asImageBitmap(),
                contentDescription = a.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(64.dp).clip(shape),
            )
        } else {
            Surface(
                color = CardAlt,
                shape = shape,
                border = androidx.compose.foundation.BorderStroke(1.dp, Line),
                modifier = Modifier.fillMaxSize(),
            ) {
                Column(
                    Modifier.fillMaxSize().padding(horizontal = 9.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(Icons.Outlined.Description, null, tint = AccentDeep, modifier = Modifier.size(18.dp))
                    // 第一行真名(截断)，第二行扩展名+大小——选没选错一眼能确认
                    Text(
                        a.name,
                        color = TextMain,
                        fontSize = 10.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 3.dp),
                    )
                    val meta = buildString {
                        append(a.name.substringAfterLast('.', "FILE").uppercase().take(5))
                        val sz = a.sizeText()
                        if (sz.isNotEmpty()) append(" · ").append(sz)
                    }
                    Text(
                        meta,
                        color = TextDim,
                        fontSize = 9.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        Surface(
            shape = CircleShape,
            color = Color(0xB3000000),
            modifier = Modifier.align(Alignment.TopEnd).size(19.dp).clickable { onRemove() },
        ) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Close, "移除", tint = Color.White, modifier = Modifier.size(11.dp))
            }
        }
    }
}

/** 附件来源选择：相册 / 文件。每项都写清楚「会发生什么」，避免用户不知道图片会被压缩。 */
@Composable
private fun AttachmentDialog(
    onDismiss: () -> Unit,
    onPickImages: () -> Unit,
    onPickFiles: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Card,
        shape = RoundedCornerShape(24.dp),
        title = {
            Text("添加内容", color = TextMain, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        },
        text = {
            Column {
                AttachOption(
                    icon = Icons.Outlined.Image,
                    title = "图片",
                    desc = "从相册多选。发送前自动压到长边 1280，一张约 100KB，省流量也不吃上下文",
                    onClick = onPickImages,
                )
                Spacer(Modifier.height(10.dp))
                AttachOption(
                    icon = Icons.Outlined.Description,
                    title = "文件",
                    desc = "文本类（代码、日志、md、json）直接内联给模型读；其它格式只给路径，模型需要时自己去打开",
                    onClick = onPickFiles,
                )
                Text(
                    "注意：图片需要当前模型支持视觉输入，否则会被忽略。",
                    color = TextDim,
                    fontSize = 10.5.sp,
                    lineHeight = 15.sp,
                    modifier = Modifier.padding(top = 12.dp, start = 2.dp),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("取消", color = TextSub, fontSize = 13.sp) }
        },
    )
}

@Composable
private fun AttachOption(
    icon: ImageVector,
    title: String,
    desc: String,
    onClick: () -> Unit,
) {
    Surface(
        color = CardAlt,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth().clickable { onClick() },
    ) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Surface(shape = CircleShape, color = AccentSoft, modifier = Modifier.size(34.dp)) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(icon, null, tint = AccentDeep, modifier = Modifier.size(17.dp))
                }
            }
            Column(Modifier.weight(1f).padding(start = 10.dp)) {
                Text(title, color = TextMain, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    desc,
                    color = TextDim,
                    fontSize = 10.5.sp,
                    lineHeight = 15.sp,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
    }
}

/* ---------------- 空状态 ---------------- */

@Composable
private fun EmptyState(onPick: (String) -> Unit) {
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
        Text(
            "我能真的操作这台手机：跑 shell（含 root）、读写文件、点屏幕、输入文字、跨 App 完成任务。",
            color = TextSub,
            fontSize = 13.sp,
            lineHeight = 19.sp,
            modifier = Modifier.padding(top = 6.dp),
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
private fun BusyRow(
    tool: String,
    iteration: Int = 0,
    maxIterations: Int = 0,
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
            // 轮次文案让「跑了很久」变得可解释：用户能看到它是在第 6/8 轮干活，而不是卡死
            val label = if (tool.isNotEmpty()) "正在执行 $tool…" else "正在思考…"
            Text(
                if (hasProgress) "$label · 第 $iteration/$maxIterations 轮" else label,
                color = TextSub,
                fontSize = 12.sp,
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MessageRow(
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
 * 压缩摘要卡片：早期对话被 compactIfNeeded 折成一条 SYSTEM 消息后，展示在列表顶部。
 * 默认折叠只露标题，点一下展开摘要全文——既让用户知道「前面是被压缩、不是丢失」，
 * 又不让一条长摘要把最新对话挤出视口。文本截断到 4000 字，防 Compose 单节点高度上限崩溃。
 */
@Composable
private fun CompactSummaryBlock(text: String) {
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
                    "早期对话已压缩为摘要",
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
private fun MsgIcons(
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
private fun MsgIcon(icon: ImageVector, label: String, onClick: () -> Unit) {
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
private fun ReasoningBlock(reasoning: String, streaming: Boolean, ms: Long = 0) {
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
                        append("思考过程 · ").append(fmtCount(reasoning.length))
                        // 「想了多久」是判断模型档位是否划算的直接依据，隐藏它等于让用户盲选
                        if (ms > 0) append(" · ").append(fmtSec(ms))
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
 * 工具执行中占位卡片：呼吸圆点 + 工具名 + 参数摘要。
 * 与已完成卡片的区别：状态点是脉冲动画(不是静态色点)，没有"成功/失败"。
 */
@Composable
private fun RunningToolCard(name: String, argsPreview: String) {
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
                )
                Text(
                    "执行中…",
                    color = Accent,
                    fontSize = 10.sp,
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

/** 毫秒格式化：<1s 显示 ms，否则显示 s(一位小数)。工具卡片耗时用。 */
private fun fmtMs(ms: Long): String =
    if (ms < 1000) "${ms}ms" else String.format("%.1fs", ms / 1000.0)

@Composable
private fun ToolBlock(m: UiMessage, cfg: ThemeConfig = ThemeConfig()) {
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
                        "· ${fmtMs(m.ms)}",
                        color = TextDim,
                        fontSize = 10.sp,
                        modifier = Modifier.padding(start = 6.dp),
                    )
                }
                if (m.text.isNotBlank()) {
                    Text(
                        "· ${fmtCount(m.text.length)}",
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
 */
private const val INLINE_TEXT_LIMIT = 4000

private fun clipForRender(s: String, limit: Int = INLINE_TEXT_LIMIT): String =
    if (s.length <= limit) s
    else s.substring(0, limit) + "\n\n… 已省略 ${s.length - limit} 字（共 ${s.length} 字）"

/** 1234 → 1.2 s / 860 ms：思考耗时口径与工具耗时保持一致 */
private fun fmtSec(ms: Long): String =
    if (ms < 1000) "$ms ms" else String.format(java.util.Locale.US, "%.1f s", ms / 1000.0)

/** 1234 → 1.2k 字：长内容只报量级，避免把字数写成一长串 */
private fun fmtCount(n: Int): String =
    if (n < 1000) "$n 字" else "${n / 1000}.${(n % 1000) / 100}k 字"

/* ---------------- 会话历史 ---------------- */

@Composable
private fun SessionDialog(
    search: (String) -> List<dev.jishu.agent.store.SessionHit>,
    sessionsKey: List<dev.jishu.agent.store.SessionMeta>,
    current: Long,
    onPick: (Long) -> Unit,
    onDelete: (Long) -> Unit,
    onExport: (Long) -> Unit,
    onRename: (Long, String) -> Unit,
    onBindRole: (Long, String) -> Unit,
    characters: List<CharacterCard>,
    onCompact: () -> Unit,
    onNew: () -> Unit,
    onClose: () -> Unit,
) {
    // 重命名 / 绑角色 的弹中层状态：哪个会话正在改、输入框里是什么
    var renamingId by remember { mutableStateOf<Long?>(null) }
    var renameText by remember { mutableStateOf("") }
    var bindingId by remember { mutableStateOf<Long?>(null) }
    var q by remember { mutableStateOf("") }
    // 用 sessionMetas 做 remember 的 key：删除/新建会话后缓存一更新，列表立刻重算。
    // 旧代码用 tick 做 key 且在 onDelete 里 tick++，但 refreshSessions 是异步的——
    // tick++ 先触发重组读到旧缓存，等协程真正更新 sessionMetas 时 key 里没它，不再重算，
    // 于是删除的会话要关掉对话框再打开才消失。sessionsKey 进 key 后这条竞态链就断了。
    val list = remember(q, sessionsKey) { search(q) }
    val fmt = remember { java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.getDefault()) }

    AlertDialog(
        onDismissRequest = onClose,
        containerColor = Card,
        shape = RoundedCornerShape(24.dp),
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("会话", color = TextMain, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.weight(1f))
                Text("${list.size} 个", color = TextDim, fontSize = 12.sp)
            }
        },
        text = {
            Column(Modifier.fillMaxWidth()) {
                JField("搜索会话", q, { q = it }, placeholder = "标题或聊天内容里的关键词")
                Spacer(Modifier.height(10.dp))
                if (list.isEmpty()) {
                    Text(
                        if (q.isBlank()) "还没有会话" else "没搜到包含「$q」的会话",
                        color = TextDim, fontSize = 13.sp,
                    )
                } else {
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.heightIn(max = 360.dp),
                    ) {
                        items(list, key = { it.meta.id }) { hit ->
                            val s = hit.meta
                            val active = s.id == current
                            Surface(
                                color = if (active) AccentSoft else CardAlt,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.fillMaxWidth().clickable { onPick(s.id) },
                            ) {
                                Row(
                                    Modifier.padding(start = 12.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            s.title.ifBlank { "未命名会话" },
                                            color = if (active) AccentDeep else TextMain,
                                            fontSize = 13.5.sp,
                                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                            maxLines = 1,
                                        )
                                        Text(
                                            "${fmt.format(java.util.Date(s.updatedAt))} · ${s.messageCount} 条",
                                            color = TextDim,
                                            fontSize = 11.sp,
                                            maxLines = 1,
                                        )
                                        if (hit.snippet.isNotBlank()) {
                                            Text(
                                                hit.snippet,
                                                color = TextSub,
                                                fontSize = 11.sp,
                                                maxLines = 2,
                                            )
                                        }
                                    }
                                    IconButton(
                                        onClick = { renamingId = s.id; renameText = s.title },
                                        modifier = Modifier.size(32.dp),
                                    ) {
                                        Icon(Icons.Outlined.Edit, "重命名", tint = TextSub, modifier = Modifier.size(17.dp))
                                    }
                                    IconButton(onClick = { bindingId = s.id }, modifier = Modifier.size(32.dp)) {
                                        Icon(Icons.Outlined.Hub, "绑定角色", tint = TextSub, modifier = Modifier.size(17.dp))
                                    }
                                    IconButton(onClick = { onExport(s.id) }, modifier = Modifier.size(32.dp)) {
                                        Icon(Icons.Outlined.Upload, "导出", tint = AccentDeep, modifier = Modifier.size(17.dp))
                                    }
                                    IconButton(onClick = { onDelete(s.id) }, modifier = Modifier.size(32.dp)) {
                                        Icon(Icons.Outlined.Delete, "删除", tint = Danger, modifier = Modifier.size(17.dp))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onNew) { Text("新建会话", color = AccentDeep, fontSize = 13.sp) }
        },
        dismissButton = {
            Row {
                TextButton(onClick = { onCompact(); onClose() }) {
                    Text("压缩上下文", color = AccentDeep, fontSize = 13.sp)
                }
                TextButton(onClick = onClose) { Text("关闭", color = TextSub, fontSize = 13.sp) }
            }
        },
    )

    // 重命名弹层：预填当前标题，空标题不落库
        if (renamingId != null) {
            AlertDialog(
                onDismissRequest = { renamingId = null },
                title = { Text("重命名会话", fontSize = 15.sp) },
                text = {
                    OutlinedTextField(
                        value = renameText,
                        onValueChange = { renameText = it },
                        singleLine = true,
                        label = { Text("会话标题") },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = AccentDeep,
                            cursorColor = AccentDeep,
                        ),
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        onRename(renamingId!!, renameText)
                        renamingId = null
                    }) { Text("保存", color = AccentDeep) }
                },
                dismissButton = {
                    TextButton(onClick = { renamingId = null }) { Text("取消", color = TextDim) }
                },
            )
        }
        // 绑角色弹层：列全部角色 + 「默认人格」解绑项
        if (bindingId != null) {
            AlertDialog(
                onDismissRequest = { bindingId = null },
                title = { Text("会话绑定角色", fontSize = 15.sp) },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        Text(
                            "绑定后本会话按该角色的人设/世界书/剧情记忆对话。选「默认人格」解绑。",
                            color = TextDim, fontSize = 12.sp,
                        )
                        Spacer(Modifier.height(8.dp))
                        // 默认人格（解绑）
                        Row(
                            Modifier.fillMaxWidth().clickable {
                                onBindRole(bindingId!!, "")
                                bindingId = null
                            }.padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("🎭", fontSize = 18.sp)
                            Spacer(Modifier.width(10.dp))
                            Text("默认人格", color = TextMain, fontSize = 13.5.sp)
                        }
                        characters.filter { it.enabled }.forEach { c ->
                            Row(
                                Modifier.fillMaxWidth().clickable {
                                    onBindRole(bindingId!!, c.id)
                                    bindingId = null
                                }.padding(vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(c.avatar, fontSize = 18.sp)
                                Spacer(Modifier.width(10.dp))
                                Column {
                                    Text(c.name, color = TextMain, fontSize = 13.5.sp)
                                    if (c.description.isNotBlank()) {
                                        Text(
                                            c.description, color = TextDim, fontSize = 11.sp,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { bindingId = null }) { Text("取消", color = TextDim) }
                },
            )
        }
}

/* ---------------- 工具执行分组 ---------------- */

/** 一条消息的渲染单元：单条消息、「连续的一串工具结果」、或一个「步骤」 */
/** 对话页文件输出：AI 回复里出现真实文件路径时，渲染可打开/可安装的卡片。 */
@Composable
private fun FileCards(text: String) {
    val files = remember(text) { extractOutputFiles(text) }
    if (files.isEmpty()) return
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        files.forEach { f -> FileCard(f) }
    }
}

private val OUTPUT_EXTS = setOf(
    "apk", "zip", "txt", "md", "json", "log", "csv", "xml", "yaml", "yml",
    "kt", "java", "py", "js", "ts", "html", "css", "sh", "sql", "pdf",
)

/** 从回复文本提取真实存在的文件路径（/sdcard 与 App 私有目录），最多 3 个。 */
private fun extractOutputFiles(text: String): List<File> {
    val re = Regex("(/sdcard/[^\\s\"'`（）、。，；]+|/data/user/0/[^\\s\"'`（）、。，；]+)")
    return re.findAll(text)
        .map { File(it.value) }
        .filter { it.isFile && it.extension.lowercase() in OUTPUT_EXTS }
        .distinctBy { it.absolutePath }
        .take(3)
        .toList()
}

@Composable
private fun FileCard(f: File) {
    val ctx = LocalContext.current
    val isApk = f.extension.lowercase() == "apk"
    Surface(
        color = CardAlt, shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
    ) {
        Row(
            Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Outlined.Description, null,
                tint = AccentDeep, modifier = Modifier.size(22.dp),
            )
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    f.name, fontSize = 12.sp, color = TextMain,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "${fmtSize(f.length())} · ${f.parent ?: ""}", fontSize = 10.sp, color = TextDim,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            TextButton(onClick = { if (isApk) installApk(ctx, f) else openFile(ctx, f) }) {
                Text(if (isApk) "安装" else "打开", fontSize = 12.sp, color = AccentDeep)
            }
        }
    }
}

private fun installApk(ctx: Context, f: File) {
    runCatching {
        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".fileprovider", f)
        ctx.startActivity(
            Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        )
    }
}

private fun openFile(ctx: Context, f: File) {
    runCatching {
        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".fileprovider", f)
        val mime = MimeTypeMap.getSingleton()
            .getMimeTypeFromExtension(f.extension.lowercase()) ?: "*/*"
        ctx.startActivity(
            Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        )
    }
}

private fun fmtSize(bytes: Long): String = when {
    bytes >= 1024L * 1024 * 1024 -> "%.1f GB".format(bytes / 1024.0 / 1024 / 1024)
    bytes >= 1024L * 1024 -> "%.1f MB".format(bytes / 1024.0 / 1024)
    bytes >= 1024L -> "%.1f KB".format(bytes / 1024.0)
    else -> "$bytes B"
}

private sealed interface MsgGroup {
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

private fun groupMessages(msgs: List<UiMessage>): List<MsgGroup> {
    if (msgs.isEmpty()) return emptyList()
    // 全部消息一次性分组：不再有分页窗口，base 恒为 0，下标即全量下标。
    val out = ArrayList<MsgGroup>()
    var i = 0
    while (i < msgs.size) {
        val m = msgs[i]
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
            // index 一律用全量下标：撤回、重答、末条判断都按 state.messages 定位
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
private fun ToolRunBlock(items: List<UiMessage>) {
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
private fun TaskPanel(
    tasks: List<TaskItem>,
    onCancel: (Long) -> Unit,
    onRetry: (Long) -> Unit,
    onDelete: (Long) -> Unit,
    onStepState: (Long, Int, StepState) -> Unit,
    onAdd: () -> Unit,
) {
    if (tasks.isEmpty()) return
    val future = tasks.filter { it.total == 0 }
    val current = tasks.filter { it.total > 0 && !it.finished }
    val history = tasks.filter { it.finished }

    // Tab 选择与折叠态都跨重组/旋转保留：用户切到「历史」翻了一会，
    // 不该因为来了一条新消息就被弹回「未来」。
    var tab by rememberSaveable { mutableStateOf(0) }
    // 默认收起：任务面板是常驻块，一展开就占掉消息列表一大截，
    // 用户进对话第一件事往往是翻历史，不该先被面板挤走半屏。
    // 收起时只剩一行标题栏，点一下才展开——看进度是主动行为。
    var open by rememberSaveable { mutableStateOf(false) }

    Surface(
        // 上间距收到 3dp（下间距仍 6dp）：收起态那一行更贴近 ChatHeader，
        // 视觉上整体上移一点、更聚拢；与下方消息的距离不变，不挤压对话。
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 3.dp, bottom = 6.dp),
        color = Card,
        shape = RoundedCornerShape(14.dp),
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            // ---- 标题栏：图标 + 标题 + 计数 + 折叠箭头 ----
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp))
                    .clickable { open = !open }.padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // 不用 ImageVector 图标：避免为一个小图标引 icons 依赖，
                // 一个着色圆角块足以承担「这是任务区」的视觉锚点。
                Box(
                    Modifier.size(15.dp).clip(RoundedCornerShape(4.dp)).background(AccentSoft),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(Modifier.size(5.dp).background(AccentDeep, RoundedCornerShape(2.5.dp)))
                }
                Spacer(Modifier.width(7.dp))
                Text(
                    "任务管理", fontSize = 13.sp, color = TextMain,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.weight(1f))
                Text("${tasks.size}", fontSize = 12.sp, color = AccentDeep, fontWeight = FontWeight.Medium)
                Spacer(Modifier.width(5.dp))
                Text("✓${history.size}", fontSize = 11.sp, color = TextDim)
                Spacer(Modifier.width(6.dp))
                Text(if (open) "▲" else "▼", fontSize = 9.sp, color = TextDim)
            }

            if (open) {
                Spacer(Modifier.height(6.dp))
                // ---- 三 Tab：平分宽度，选中项加下划线 ----
                Row(Modifier.fillMaxWidth()) {
                    TaskTab("未来任务", future.size, tab == 0, Modifier.weight(1f)) { tab = 0 }
                    TaskTab("当前任务", current.size, tab == 1, Modifier.weight(1f)) { tab = 1 }
                    TaskTab("历史任务", history.size, tab == 2, Modifier.weight(1f)) { tab = 2 }
                }
                Spacer(Modifier.height(4.dp))

                // 内容区自适应高度，上限 168dp，超出内部滚动。
                // 高度严格跟着内容走：1 个任务就一个任务高，5 个任务顶到 168dp 后内部滚动，
                // 既不撑留白也不会无限拉长把消息列表顶出屏。
                Box(Modifier.fillMaxWidth().heightIn(max = 168.dp)) {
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
                                Text("＋", color = AccentDeep, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    "添加未来任务", color = AccentDeep, fontSize = 12.5.sp,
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
                            else history.asReversed().forEach { t ->
                                TaskCard(t, onCancel, onRetry, onDelete, onStepState)
                                Spacer(Modifier.height(6.dp))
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
private fun TaskTab(
    label: String,
    count: Int,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Column(
        modifier.clip(RoundedCornerShape(6.dp)).clickable { onClick() }.padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            "$label ($count)",
            color = if (selected) AccentDeep else TextDim,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        )
        Spacer(Modifier.height(4.dp))
        Box(
            Modifier.width(22.dp).height(2.dp).background(
                if (selected) Accent else Color.Transparent,
                RoundedCornerShape(1.dp),
            ),
        )
    }
}

/** 空 Tab 的占位提示：居中淡字，避免用户以为面板坏了 */
@Composable
private fun TaskEmptyTip(text: String) {
    // 空态只留一行文字：之前是「34dp 图标块 + 10dp 间距 + 文字」约 86dp 高，
    // 用户反馈那个灰方块图标多余、且空展开占地方遮挡对话。
    // 现已去掉图标与间距，高度塌到约 38dp——无任务时面板最小展开，尽量不遮挡消息，
    // 有任务时 TaskCard 照常按内容高度显示，不受此处影响。
    Box(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = TextDim, fontSize = 12.5.sp)
    }
}


/** 单个任务卡片：标题 + 进度 + 耗时 + 操作按钮 + 可展开的步骤清单 */
@Composable
private fun TaskCard(
    task: TaskItem,
    onCancel: (Long) -> Unit,
    onRetry: (Long) -> Unit,
    onDelete: (Long) -> Unit,
    onStepState: (Long, Int, StepState) -> Unit,
) {
    var open by remember(task.id) { mutableStateOf(false) }
    var expandedStep by remember(task.id) { mutableStateOf(-1) }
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
        color = if (task.finished && !bad) CardAlt else AccentSoft,
        border = androidx.compose.foundation.BorderStroke(1.dp, Line),
    ) {
        Column(Modifier.padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 10.dp)) {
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
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(
                progress = task.progress,
                modifier = Modifier.fillMaxWidth().height(4.dp),
                color = if (bad) Danger else Accent,
                trackColor = Color.White.copy(alpha = 0.75f),
            )
            // 操作按钮行：按任务状态显示可用操作
            Spacer(Modifier.height(6.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (running) {
                    TaskAction("取消", Danger) { onCancel(task.id) }
                    Spacer(Modifier.width(6.dp))
                }
                if (task.failedCount > 0) {
                    TaskAction("重试", AccentDeep) { onRetry(task.id) }
                    Spacer(Modifier.width(6.dp))
                }
                TaskAction("删除", TextDim) { onDelete(task.id) }
            }
            // 步骤清单：点某一步展开详情，展开后可手动改这一步的状态
            if (open) {
                Spacer(Modifier.height(10.dp))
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
                            Text(mark, fontSize = 12.sp, color = markColor,
                                modifier = Modifier.width(16.dp))
                            Text(
                                "${i + 1}. ${stp.title}",
                                fontSize = 12.sp,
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
                                    fontSize = 10.sp, color = TextDim,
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
                                        fontSize = 10.sp, color = Danger,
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
                                        StepState.PENDING -> StepBtn("开始", AccentDeep) {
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
private fun TaskAction(label: String, color: Color, onClick: () -> Unit) {
    Text(
        label,
        fontSize = 11.sp, color = color, fontWeight = FontWeight.Medium,
        modifier = Modifier.clip(RoundedCornerShape(6.dp))
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 4.dp),
    )
}

/** 步骤行里的紧凑按钮：比 TaskAction 更小一号，缩在步骤详情块右下角不抢视线 */
@Composable
private fun StepBtn(label: String, color: Color, onClick: () -> Unit) {
    Text(
        label,
        fontSize = 10.sp, color = color, fontWeight = FontWeight.Medium,
        modifier = Modifier
            .clip(RoundedCornerShape(5.dp))
            .background(color.copy(alpha = 0.10f))
            .clickable { onClick() }
            .padding(horizontal = 9.dp, vertical = 3.dp),
    )
}

/**
 * 「最后一项已可见，且距底不超过 slackPx」——用于判断要不要把跟随控制权还给用户。
 * 不要求严格贴底：差几像素就断跟随体验很差，判底太严是上一版「一碰就再也不跟」的原因之一。
 */
private fun LazyListState.isNearBottom(slackPx: Float): Boolean {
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
private suspend fun LazyListState.scrollToBottom() {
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

/**
 * 一个「步骤」：助手进展消息 + 统计行 + 可展开的思考/工具细节（季雨式过程呈现）。
 * 统计行把 思考次数·工具数·失败数 概括成一行，点开才展开 ReasoningBlock 与每一步 ToolBlock，
 * 让用户随时知道「走到哪了、这步背后干了多少活、有没有失败」，又不会被细节刷屏。
 */
@Composable
private fun StepBlock(
    assistant: UiMessage,
    tools: List<UiMessage>,
    index: Int,
    streaming: Boolean,
    isLastAssistant: Boolean,
    onLongPress: (androidx.compose.ui.unit.IntOffset, androidx.compose.ui.geometry.Rect) -> Unit,
    onCopy: (String) -> Unit,
    onRetry: (() -> Unit)?,
    onDelete: (() -> Unit)? = null,
) {
    // 展开状态按 index 记忆：各步骤互不干扰，重组不丢
    var open by remember(index) { mutableStateOf(false) }
    val thinkCount = if (assistant.reasoning.isNotBlank()) 1 else 0
    val failCount = tools.count { !it.toolOk }
    Column(Modifier.fillMaxWidth()) {
        // 正文（进展消息）：ColorOS 助手气泡，纯白无描边，支持长按自由选中复制
        CopyLongPressBox(
            keyword = assistant.text,
            selected = false,
            borderColor = Accent,
            shape = BubbleShape,
            onLongPress = { at, r -> onLongPress(at, r) },
        ) {
            Surface(color = Card, shape = BubbleShape, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(horizontal = 15.dp, vertical = 13.dp)) {
                    MdText(assistant.text, cursor = streaming)
                }
            }
        }
        // 统计行：思考 N 次 · 调用 N 个工具 · N 个失败 ›
        if (thinkCount > 0 || tools.isNotEmpty()) {
            StepStatRow(
                thinkCount = thinkCount,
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
        // 展开：思考过程 + 每一步工具详情
        if (open) {
            Column(
                Modifier.padding(top = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (assistant.reasoning.isNotBlank()) {
                    ReasoningBlock(assistant.reasoning, streaming, assistant.reasoningMs)
                }
                tools.forEach { t -> ToolBlock(t) }
            }
        }
    }
}

/** 步骤统计行：把一步背后的 思考/工具/失败 概括成一行，点开看细节。 */
@Composable
private fun StepStatRow(
    thinkCount: Int,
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
                if (thinkCount > 0) append("思考 $thinkCount 次")
                if (thinkCount > 0 && toolCount > 0) append(" · ")
                if (toolCount > 0) {
                    append("调用 $toolCount 个工具")
                    if (failCount > 0) append(" · $failCount 个失败")
                }
            },
            color = TextDim,
            fontSize = 11.sp,
        )
        Spacer(Modifier.weight(1f))
        Text(
            if (open) "收起" else "详情",
            color = AccentDeep,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

/** 待发队列里的一条：点文字取回输入框继续编辑，点 × 移除。 */
@Composable
private fun PendingChip(
    p: AppState.PendingMsg,
    onEdit: () -> Unit,
    onRemove: () -> Unit,
) {
    Surface(
        color = CardAlt,
        shape = RoundedCornerShape(12.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, Line),
    ) {
        Row(
            Modifier.padding(start = 10.dp, end = 5.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(6.dp).clip(CircleShape).background(Accent))
            Spacer(Modifier.width(6.dp))
            Text(
                p.text,
                color = TextMain,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 150.dp).clickable { onEdit() },
            )
            Icon(
                Icons.Filled.Close,
                contentDescription = "移除待发",
                tint = TextDim,
                modifier = Modifier.size(20.dp).clip(CircleShape).clickable { onRemove() }.padding(3.dp),
            )
        }
    }
}

/**
 * 全屏看图器：点消息缩略图或待发 chip 弹出。黑底、原图(长边压 2048)居中，
 * 左右滑或点箭头切图，单击关闭，双击 1x↔2.5x 缩放，放大后可拖动看细节。
 * 解码失败不黑屏——明确告诉用户「这张图打不开」并附文件名，便于反馈。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ImageViewerDialog(
    images: List<String>,
    startIndex: Int = 0,
    onDismiss: () -> Unit,
) {
    if (images.isEmpty()) return
    val scope = rememberCoroutineScope()
    val pager = rememberPagerState(initialPage = startIndex.coerceIn(images.indices)) { images.size }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.97f)),
        ) {
            HorizontalPager(state = pager, modifier = Modifier.fillMaxSize()) { page ->
                val path = images[page]
                // key(path)：切页即重建，缩放/位移状态跟着图走，不会串到下一张
                key(path) {
                    val bmp = remember(path) { Images.thumbnail(path, 1280) }
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        if (bmp != null) {
                            ZoomableImage(bmp = bmp, onTap = onDismiss)
                        } else {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.padding(32.dp),
                            ) {
                                Icon(
                                    Icons.Filled.BrokenImage,
                                    null,
                                    tint = Color.White.copy(alpha = 0.35f),
                                    modifier = Modifier.size(56.dp),
                                )
                                Text(
                                    "图片无法解码",
                                    color = Color.White.copy(alpha = 0.6f),
                                    fontSize = 14.sp,
                                    modifier = Modifier.padding(top = 10.dp),
                                )
                                Text(
                                    path.substringAfterLast('/'),
                                    color = Color.White.copy(alpha = 0.35f),
                                    fontSize = 11.sp,
                                    modifier = Modifier.padding(top = 4.dp),
                                )
                            }
                        }
                    }
                }
            }
            // 顶部：返回 + 序号 + 文件名(避开状态栏)
            Row(
                Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Filled.ArrowBack, contentDescription = "关闭", tint = Color.White)
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        "${pager.currentPage + 1} / ${images.size}",
                        color = Color.White,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        images[pager.currentPage].substringAfterLast('/'),
                        color = Color.White.copy(alpha = 0.5f),
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            // 底部操作提示(避开导航栏)
            Text(
                "单击关闭 · 双击缩放 · 左右滑动切换",
                color = Color.White.copy(alpha = 0.4f),
                fontSize = 11.sp,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 20.dp),
            )
            // 多张时才出左右箭头；首/末张对应方向自动隐藏
            if (images.size > 1 && pager.currentPage > 0) {
                ViewerNavButton(
                    icon = Icons.Filled.ChevronLeft,
                    desc = "上一张",
                    modifier = Modifier.align(Alignment.CenterStart),
                    onClick = { scope.launch { pager.animateScrollToPage(pager.currentPage - 1) } },
                )
            }
            if (images.size > 1 && pager.currentPage < images.size - 1) {
                ViewerNavButton(
                    icon = Icons.Filled.ChevronRight,
                    desc = "下一张",
                    modifier = Modifier.align(Alignment.CenterEnd),
                    onClick = { scope.launch { pager.animateScrollToPage(pager.currentPage + 1) } },
                )
            }
        }
    }
}

/** 查看器里的半透明小圆箭头，不抢画面焦点。 */
@Composable
private fun ViewerNavButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    desc: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Box(
        modifier
            .padding(horizontal = 10.dp)
            .size(40.dp)
            .clip(CircleShape)
            .background(Color.White.copy(alpha = 0.12f))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = desc, tint = Color.White, modifier = Modifier.size(24.dp))
    }
}

/**
 * 可缩放的单图：单击回调(关闭)、双击 1x↔2.5x，放大后拖动看细节。
 * 1x 时不消费拖动，把横向拖动让给外层 Pager 切图。
 */
@Composable
private fun ZoomableImage(bmp: Bitmap, onTap: () -> Unit) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    Box(
        Modifier
            .fillMaxSize()
            // 放大后才挂 transformable：1x 时它会把横向 drag 消费掉，Pager 就切不了页。
            // 条件挂载让 1x 状态的拖动直达 Pager，放大后再由这里转成平移。
            .then(
                if (scale > 1f) {
                    Modifier.transformable(
                        state = rememberTransformableState { zoom, pan, _ ->
                            val next = (scale * zoom).coerceIn(1f, 4f)
                            scale = next
                            offset = if (next > 1f) offset + pan else Offset.Zero
                        },
                    )
                } else {
                    Modifier
                },
            )
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { onTap() },
                    onDoubleTap = {
                        if (scale > 1f) {
                            scale = 1f
                            offset = Offset.Zero
                        } else {
                            scale = 2.5f
                            offset = Offset.Zero
                        }
                    },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        Image(
            bmp.asImageBitmap(),
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer(
                    scaleX = scale,
                    scaleY = scale,
                    translationX = offset.x,
                    translationY = offset.y,
                ),
        )
    }
}
