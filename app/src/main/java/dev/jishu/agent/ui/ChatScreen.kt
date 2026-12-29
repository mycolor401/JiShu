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
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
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
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Schedule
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
import androidx.compose.ui.zIndex
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.jishu.agent.core.ApprovalDecision
import dev.jishu.agent.core.Attachment
import dev.jishu.agent.core.isBindingDangling
import java.util.Locale
import dev.jishu.agent.core.Attachments
import dev.jishu.agent.core.Images
import dev.jishu.agent.core.Risk
import dev.jishu.agent.core.QuickCommand
import dev.jishu.agent.core.Role
import dev.jishu.agent.core.StepState
import dev.jishu.agent.core.Thinking
import dev.jishu.agent.core.TaskItem
import dev.jishu.agent.core.TaskLogic
import dev.jishu.agent.core.decodeSessionBinding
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
import dev.jishu.agent.ui.voice.VoiceBar
import dev.jishu.agent.ui.voice.rememberVoiceInput

/** 列表末尾的「继续」入口：带颜色可点击小字，点了走 engine.resume 真接上干活。 */
@Composable
internal fun ContinueRow(onContinue: () -> Unit) {
    // 按用户要求：带颜色的可点击「小字」，不要边框胶囊和图标。
    // 点击走 continueWriting → engine.resume 真续写——不往输入框塞字，也不用用户再点发送。
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
        Text(
            "继续 ›",
            color = Accent,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier
                .clickable { onContinue() }
                .padding(horizontal = 12.dp, vertical = 6.dp),
        )
    }
}

@Composable
@OptIn(ExperimentalComposeUiApi::class, ExperimentalFoundationApi::class)
fun ChatScreen(
    state: AppState,
    onOpenDrawer: () -> Unit = {},
) {
    // 输入框文字提升到 AppState(state.composer.chatInput)，切页面/切 tab 不再丢
    var attachMenu by remember { mutableStateOf(false) }
    // 对话页虚拟屏预览开关：持久化到 Prefs，重进 App 保持用户选择
    var vdPreviewOn by remember { mutableStateOf(state.prefs.vdPreviewOnChat) }
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val attachDir = remember { File(ctx.filesDir, "attachments") }
    val listState = state.chatList
    // 记忆管理弹窗（顶栏菜单「记忆」打开）
    var showMemory by remember { mutableStateOf(false) }
    // 语音输入：转写结果只追加进输入框，不自动发送
    val voice = rememberVoiceInput(state) { text ->
        state.composer.chatInput = if (state.composer.chatInput.isBlank()) text
        else state.composer.chatInput.trimEnd() + "\n" + text
    }
    // 离开对话页时停止朗读（切会话 / 切 tab / 退后台都会走 onDispose）
    DisposableEffect(Unit) { onDispose { state.stopSpeaking() } }
    // 「算在底部」的容差：一行半。**只给「回底」按钮的显隐用**（navAtBottom）。
    // 千万别拿它判断「要不要恢复自动跟随」——差一行半就算到底，会让用户往上翻一屏以内
    // 时跟随被悄悄重新打开，下一条流式 token 就把他拽回底部。跟随判定用严格版
    // LazyListState.isAtBottom()（见 ChatMessageList.kt）。
    val bottomSlack = with(LocalDensity.current) { 56.dp.toPx() }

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
    // 长按复制：选区由气泡里的 SelectionContainer 管（字符级 + 原生高亮），
    // 浮条由页面层自绘 —— 不用系统的 ActionMode 工具条（会截边、会残留、会吃返回键）。
    var copyTarget by remember { mutableStateOf<CopyTarget?>(null) }
    // 待引用的摘录：点浮条「引用」时填，输入框上方显示成一张可取消的小卡。
    // 放在 ComposerState 里（不是页面本地 remember）：切 tab、被 ROM 回收后重进不该丢。

    // 顶部「模型 / 思考等级」两个切换弹窗
    var showModelPick by remember { mutableStateOf(false) }
    var showThinkPick by remember { mutableStateOf(false) }
    // 本会话用量明细（点副标题的 token 数字打开）
    var showUsageDetail by remember { mutableStateOf(false) }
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

    /*
     * 拍照：TakePicture 走系统相机 App，本 App 不需要 CAMERA 权限。
     * 照片先落 cache（FileProvider 的 cache-path 已覆盖），回来后走 importUris
     * 统一导入——压缩到长边 1600 落盘 attachments、进输入框待发附件，
     * 与相册图片同一条链路：可补文字再发，也可直接发图。
     * 拍完取消（success=false）时删掉占位文件，不留空壳。
     */
    // 存路径字符串而不是 Uri/File 对象：rememberSaveable 只能存可序列化值。
    // 相机在前台时本 App 进程可能被 ROM 回收，回来重建组合后 remember 会丢——
    // 拍好的照片就导不进来了。Saveable 让路径跨进程死亡存活。
    var photoPath by rememberSaveable { mutableStateOf("") }
    val cameraLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.TakePicture()
    ) { ok ->
        val f = photoPath.takeIf { it.isNotBlank() }?.let { File(it) }
        photoPath = ""
        if (ok && f != null && f.length() > 0) {
            importUris(listOf(Uri.fromFile(f)))
        } else {
            // 取消/失败：清掉 0 字节占位，别让 cache 攒空文件
            runCatching { f?.delete() }
        }
    }
    val takePhoto: () -> Unit = {
        runCatching {
            val dir = File(ctx.cacheDir, "camera").apply { mkdirs() }
            val f = File(dir, "shot_${System.currentTimeMillis()}.jpg")
            val u = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", f)
            photoPath = f.absolutePath
            cameraLauncher.launch(u)
        }.onFailure {
            state.shell.notice = "调起相机失败：${it.message ?: it.javaClass.simpleName}"
        }
    }

    // 键盘弹出时把快捷条收起来：IME + 快捷条 + 输入框一起挤压会话区，
    // 打字时其实不需要快捷条，让出这一行给消息内容。
    // 注意：本 Activity 用的是 windowSoftInputMode=adjustResize（窗口被缩小，不是 edge-to-edge），
    // 这种情况下 WindowInsets.ime 恒为 0，只能比较「窗口可见区域高度」和「根视图高度」来判断。
    val rootView = LocalView.current
    val keyboardOpen = state.shell.keyboardOpen
    DisposableEffect(rootView) {
        val r = Rect()
        val listener = android.view.ViewTreeObserver.OnGlobalLayoutListener {
            rootView.getWindowVisibleDisplayFrame(r)
            val rootH = rootView.rootView.height
            val hidden = rootH - r.bottom
            val open = hidden > rootH * 0.15f
            if (open != state.shell.keyboardOpen) state.shell.keyboardOpen = open
            // 高度也记下来：选择面板是独立窗口，读不到 IME inset，只能用它自己让位
            val kbh = if (open) hidden else 0
            if (kbh != state.shell.keyboardHeightPx) state.shell.keyboardHeightPx = kbh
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
    // 跟随状态放在 AppState 里而不是本地 remember。
    // 本地 remember 在切 tab 时随组合销毁，回来又变成 true，
    // 于是即使你停在中间也会被 snapshotFlow 拉回底部——「切页回来还在底部」就是它。
    // 注意：follow / jumpPending 都不在这里取局部值，而是在滚动 effect 里实时读 state.shell。
    // LaunchedEffect(listState) 只在 listState 换了才重启，闭包捕获的是首帧旧值——
    // 切会话时 requestRestoreScroll 刚把 followBottom 关掉，effect 里还拿着 true，
    // 恢复好的阅读位置立刻又被 scrollToBottom 拽回底部。

    // 手指一碰列表就交出控制权：DragInteraction 在手势起始同步派发，抢在滚动 effect 之前
    //
    // 松手时必须补一次「还回去」的判定，否则跟随会永久失联：
    // 用户本来就在底部、只是往下划一下（已到底，滚不动，canScrollForward 恒 false），
    // Start 照样把 followBottom 置 false，而下面那条 snapshotFlow { isAtBottom() }
    // 是**边沿触发**的——值一直 true 没变过，就永远不会再发一次 true。
    // 结果是 followBottom 卡死在 false：之后每调一次工具、每吐一段思考，内容长高
    // 但列表不再跟随，用户得手动划一次才能看到新内容（用户反馈的「一有动作就回到那个位置」）。
    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect { inter ->
            when (inter) {
                is DragInteraction.Start -> state.shell.followBottom = false
                is DragInteraction.Stop, is DragInteraction.Cancel -> {
                    // 另起协程等惯性停稳，不阻塞 interactionSource 的收集（否则后一次 Start 会迟到）
                    launch {
                        snapshotFlow { listState.isScrollInProgress }.first { !it }
                        // 恢复/跳底请求还没消化完时不插手，交给它们自己的 effect 收尾
                        if (state.shell.restoreScrollSessionId >= 0L) return@launch
                        if (state.shell.jumpToBottomSessionId >= 0L) return@launch
                        // 判底必须严格（不能用 navAtBottom 那个 56dp 容差），理由与下面那条一致：
                        // 容差会让「往上翻一屏」被当成到底，跟随悄悄重新打开，又把人拽回底部。
                        if (!listState.canScrollForward) state.shell.followBottom = true
                    }
                }
            }
        }
    }
    // 用户把列表拉回**真正的**底部，才把控制权还回来。
    //
    // 这里必须是严格判底（canScrollForward == false），不能用带 56dp 容差的 isNearBottom：
    // 那个容差等于「最后一项可见且距底一行半内就算到底」，于是用户往上翻一屏以内，
    // 跟随会悄悄重新打开，下一条流式 token 又把人拽回底部——「你工作时发新消息会强制
    // 回底、导致看不了历史」就是它。宽容的判底留给「回底」按钮显隐（见 navAtBottom）。
    LaunchedEffect(listState) {
        snapshotFlow { listState.isAtBottom() }.collect { atBottom ->
            if (atBottom) state.shell.followBottom = true
        }
    }

    // 跟随用「一个常驻协程 + snapshotFlow 合帧」，不再拿 streamingText.length 当 effect key：
    // 后者每来一个 token 就取消并重启一次协程，配合每次全量滚动，是掉帧的主因。
    // snapshotFlow 在 collect 未返回期间只会读到最新值，天然合并高频变化，不会积压帧。
    LaunchedEffect(listState) {
        // 观察三个真实 state：messages.size、streamingText.length、**列表实际项数**。
        //
        // 第三个不能省。前两个只覆盖「消息变多」和「流式在吐字」，而列表底部还有几种
        // 不长在 messages 里的 item：插话待发气泡（pendingUi）、工具执行中卡（runningTool）、
        // 流式槽（busy）、「继续」入口。它们出现时 messages.size 与 streamingText.length
        // 都可以纹丝不动，snapshotFlow 于是根本不发射 → 不滚动 → 新 item 只露出个头顶
        // 卡在视口下沿（用户截图圈的就是插话气泡：能看到半截，就是没贴底）。
        // totalItemsCount 是这三个里唯一能反映「列表底部多了/少了东西」的量。
        //
        // 注意：这里读的是 layoutInfo（真实快照），不是组合期的局部 itemCount，
        // 所以它在 content 变化后一定会变，能可靠触发。
        // scrollToBottom 自身只改 visibleItemsInfo、不改 totalItemsCount，不会自激成死循环。
        snapshotFlow {
            // 第四个量是 streamingReasoning.length，不能省。
            //
            // 纯推理阶段（正文还没吐字）前三个量全部冻结：
            //   messages.size 不变、streamingText.length 恒为 0、totalItemsCount 不变
            // （思考块是同一个 item 内部在长高，不新增 item）。
            // 结果整个推理过程一次都不触发滚动，思考块往下一路长到视口外，
            // 用户看到的就是「思考中停在往上一点点」——等正文开始输出才补那一下。
            // 加上它之后，思考每吐一批字都会进来一次，跟着贴底。
            // 用嵌套 Pair 而不是自定义四元组：这里只做「变没变」的相等比较，
            // 嵌套 Pair 的 equals 是逐元素比的，语义刚好够，不值得为此加一个数据类。
            Pair(
                Triple(
                    state.session.messages.size,
                    state.turn.streamingText.length,
                    state.turn.streamingReasoning.length,
                ),
                listState.layoutInfo.totalItemsCount,
            )
        }.collect {
            if (state.shell.jumpToBottomSessionId == state.session.sessionId) {
                val sid = state.session.sessionId
                // 等「消息真的到位」再滚，不能只看 totalItemsCount > 0。
                //
                // 那个条件被 loading 期间的一项 ChatSkeleton 占位骗过了：骨架让
                // totalItemsCount 立刻变成 1，旧的 `first { it > 0 }` 当场返回，接着
                // scrollToBottom 在骨架上空跑一次（骨架构不成可滚动区，canScrollForward
                // 恒 false，第一轮就 return）——而这时跳底请求已经被清成 -1，用掉了。
                // 真消息随后到位，列表还停在 index 0，于是这一帧露出第一行；
                // 要等 snapshotFlow 再触发、落进 followBottom 的 delay(50) 分支才补上滚底，
                // 观感就是「先闪一下第一行，再跳到最近对话」。
                // 现在把 loading 一起盯住：等它落回 false、且列表有真实项数，才滚。
                // 1400 只等到了 `!loading && totalItemsCount > 0`，仍会闪一下第一行：
                // layoutInfo 是**上一帧**的测量结果，而 reload() 里 replaceMessages 与
                // loading=false 是同一次主线程写入——snapshotFlow 发出时列表还没重新测量，
                // totalItemsCount 仍是骨架那 1 项，条件被当场满足，scrollToBottom 在骨架
                // 布局上空跑一次就返回（canScrollForward 恒 false），随后列表从 index 0
                // 开始画，那一帧露出了第一行。
                //
                // 现在两道一起做：
                //  1) 条件改为「loading 结束 + 真有消息」（messages.size 是本会话的真值，
                //     不像 layoutInfo 那样慢一帧）；
                //  2) 视觉上遮住：定位于未落定时列表 alpha=0（见 MessageList 的 positioning），
                //     落定后才显形。即便时序上仍有一帧落在 index 0，用户也看不见。
                // 只等 loading 落回 false：空会话（新建会话也置了这个标记）没有内容要滚，
                // 等 messages>0 会白等 3 秒，期间界面被遮罩盖住、空态出不来。
                val snap = withTimeoutOrNull(3000) {
                    snapshotFlow { state.loading to state.session.messages.size }
                        .first { (loading, _) -> !loading }
                }
                val ready = snap != null && snap.second > 0
                // 等待期间用户可能又切走了：只有还停在原会话、请求仍有效时才动它。
                if (state.session.sessionId == sid && state.shell.jumpToBottomSessionId == sid) {
                    // 滚完再清标记（不是滚前清）：MessageList 靠这个标记把列表遮住，
                    // 早清一帧就会把还没滚的那一帧露出来。
                    if (ready) {
                        // 条件满足时内容刚进组合，这一帧的测量还没跑完：
                        // 先让一帧过去再滚；滚完仍可继续下滚就再补一次（最多 4 轮）。
                        var tries = 0
                        while (tries < 4) {
                            withFrameNanos { }
                            listState.scrollToBottom()
                            if (!listState.canScrollForward) break
                            tries++
                        }
                    }
                    // 无论是滚成了还是超时放弃，请求一律作废，免得一直挂着
                    state.shell.jumpToBottomSessionId = -1L
                }
                return@collect
            }
            if (!state.shell.followBottom) return@collect
            // 合并高频变化：collect 挂起这 50ms 内，snapshotFlow 只保留最新值，
            // 所以 token 连发时不会「一个 token 滚一次」，滚动次数被压到每 50ms 一次；
            // 顺带让这一帧的布局先跑完，滚到的目标高度才是准的（CodeForge 用的是同一招）。
            // 最后一定还会再进来一次，所以流式结束时必定贴底。
            delay(50)
            // 挂起期间用户可能已经接管（拖动会把 follow 关掉），醒来后必须重新确认
            if (!state.shell.followBottom || listState.isScrollInProgress) return@collect
            listState.scrollToBottom()
        }
    }

    // 恢复阅读位置：切会话 / 冷启动时把列表滚回上次看到的地方。
    //
    // 时机是这里的关键。消息是从库里异步读的，首帧 totalItemsCount 常是 0，
    // 这时 scrollToItem 会被夹到 0——位置没恢复、请求却已被清掉，等于永久丢一次。
    // 所以先挂起等列表测出「比目标索引还多」的项数再滚。
    // 带会话 id 校验则是为了防「等待期间用户又切走」：没有校验就会把 A 的位置滚到 B 上。
    LaunchedEffect(listState, state.session.sessionId) {
        val sid = state.session.sessionId
        if (sid <= 0L || state.shell.restoreScrollSessionId != sid) return@LaunchedEffect
        val target = state.shell.restoreScrollIndex
        val ready = withTimeoutOrNull(3000) {
            snapshotFlow { listState.layoutInfo.totalItemsCount }.first { it > target }
        } != null
        if (!ready) {
            // 3 秒都等不到（消息加载失败 / 会话被删），放弃这轮恢复，让列表留在原样
            if (state.shell.restoreScrollSessionId == sid) state.shell.clearRestoreScroll()
            return@LaunchedEffect
        }
        if (state.shell.restoreScrollSessionId != sid || state.session.sessionId != sid) return@LaunchedEffect
        listState.scrollToItem(target, state.shell.restoreScrollOffset)
        state.shell.clearRestoreScroll()
        // 滚完再确认一次跟随是关的：scrollToItem 会让 isNearBottom 短暂为真，
        // 那个 collector 可能趁机把 followBottom 打开，下一条流式 token 就把人拽回底部。
        if (!listState.canScrollForward) state.shell.followBottom = true
    }

    // 阅读位置落盘：滚动停下后节流写一次。
    // Prefs.putScrollPos 是整份 JSON 的读-改-写，绝不能挂在逐帧滚动回调上；
    // snapshotFlow 在下游 collect 挂起期间只保留最新值，因此 delay(400) 天然做了防抖。
    LaunchedEffect(listState) {
        snapshotFlow {
            Triple(
                listState.firstVisibleItemIndex,
                listState.firstVisibleItemScrollOffset,
                listState.isScrollInProgress,
            )
        }.collect { (_, _, scrolling) ->
            if (scrolling) return@collect
            // 恢复请求还没消化完时不写：列表此时可能仍停在顶部，
            // 抢先写一次 (0,0) 就把要恢复的记录覆盖掉了。
            if (state.shell.restoreScrollSessionId >= 0L) return@collect
            delay(400)
            if (listState.isScrollInProgress) return@collect
            if (state.shell.jumpToBottomSessionId >= 0L) return@collect
            val sid = state.session.sessionId
            if (sid <= 0L || listState.layoutInfo.totalItemsCount == 0) return@collect
            // 贴底不记录而是清掉记录：「在底部」是默认状态，记下来只会让下次进来卡在半截
            if (listState.canScrollForward) {
                state.prefs.putScrollPos(sid, listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset)
            } else {
                state.prefs.forgetScrollPos(sid)
            }
        }
    }

    // 切 tab / 退到后台时组合销毁，最后一次滚动可能还压在 400ms 的节流窗口里没落盘，
    // 这里补一刀，保证位置不丢。
    DisposableEffect(listState) {
        onDispose {
            val sid = state.session.sessionId
            if (sid > 0L && listState.layoutInfo.totalItemsCount > 0) {
                if (listState.canScrollForward) {
                    state.prefs.putScrollPos(sid, listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset)
                } else {
                    state.prefs.forgetScrollPos(sid)
                }
            }
        }
    }

    // 思考翻译器：把 AppState 的翻译能力通过 CompositionLocal 下发给思考块，
    // 避免给 MessageRow / StepBlock 这些纯渲染组件增加 AppState 依赖
    val translator = remember(state) {
        object : ReasoningTranslator {
            override fun zhOf(raw: String) = state.reasoningZhOf(raw)
            override fun translating(raw: String) = state.isTranslating(raw)
            override fun translate(raw: String) = state.translateReasoning(raw)
        }
    }

    androidx.compose.runtime.CompositionLocalProvider(
        LocalReasoningTranslator provides translator,
        // 浮条开着 = 有气泡处于选中态；浮条一关（返回键 / 点空白 / 复制完）
        // 气泡里的 CopyLongPressBox 就靠这个信号清掉原生高亮
        LocalCopySelectionActive provides (copyTarget != null),
        // 键盘开着时选区容器不许抢焦点（保键盘）；键盘没开时让它拿焦点换回原生拖动手柄
        LocalKeyboardOpen provides keyboardOpen,
        // 浮条「复制」走这个 sink，复制的是真实选区

        // 关掉「焦点把内容滚进视口」：没键盘时长按，列表会跳一下就是这个引起的
        LocalBringIntoViewSpec provides NoScrollIntoSight,
        // 消息操作（朗读 / 全屏阅读）下发给深层 MessageRow，避免逐层加参数
        LocalChatActions provides ChatActions(
            onSpeak = { t -> state.toggleSpeak(t) },
            speakingText = state.speakingText,
            onOpenDoc = { t, i -> state.openDocReader(t, i) },
        ),
    ) {
    Box(Modifier.fillMaxSize()) {
    // 对话页顶栏玻璃（独立开关）：开 = 顶栏+任务面板浮到 Box 层，消息从下面滚过；
    // 关 = 原布局原视觉，一像素都不动。顶栏和任务面板必须一起浮：只浮顶栏的话
    // 任务卡会被滚动的消息穿过去（它自己不是不透明整板）。
    val glassChat = state.glassCfg.chat
    val chatDensity = LocalDensity.current
    var chatTopPx by remember { mutableStateOf(with(chatDensity) { 84.dp.roundToPx() }) }

    @Composable
    fun ChatTopBar(modifier: Modifier = Modifier) {
        Column(
            /*
             * 量高度不再只在玻璃模式做：AskCard 的高度上限要用它扣（chatTopPx 之前
             * 只在 glassChat 时更新，非玻璃模式下一直是 84dp 的初值，顶栏里带任务面板
             * 时真实高度远超这个值，算出来的上限会虚高）。
             */
            modifier.fillMaxWidth().onSizeChanged { chatTopPx = it.height }
        ) {
            ChatHeader(
                state = state,
                onShowSessions = onOpenDrawer,
                onAddTask = { showAddTask = true },
                onShowUsageDetail = { showUsageDetail = true },
                onOpenMemory = { showMemory = true },
                onOpenDrawer = onOpenDrawer,
                vdPreviewOn = vdPreviewOn,
                onToggleVdPreview = {
                    vdPreviewOn = !vdPreviewOn
                    state.prefs.vdPreviewOnChat = vdPreviewOn
                },
                barAlpha = dev.jishu.agent.core.headerBarAlpha(glassChat, state.glassCfg.alpha),
                fadeBottom = glassChat,
            )
            // 顶部状态条：别的会话在运行/等审批、或团队任务需要你处理时出现
            HubStrip(state)
            // 任务面板固定在消息列表上方：对话翻滚后也能看到做到第几步。
            // 不塞进气泡里，是因为它是「当前状态」而不是某一条历史消息。
            // 没有任何任务时整块不渲染；「添加任务」入口在顶栏图标（空态出现）。
            if (state.session.tasks.isNotEmpty()) {
                TaskPanel(
                    tasks = state.session.tasks,
                    onCancel = state::cancelTask,
                    onRetry = state::retryTask,
                    onDelete = state::deleteTask,
                    onStepState = state::setStepState,
                    onAdd = { showAddTask = true },
                    onClearFinished = state::clearFinishedTasks,
                )
            }
        }
    }

    /*
     * 用 BoxWithConstraints 拿到「这一屏还剩多少高」——AskCard 的总高度上限必须由它算。
     *
     * 【为什么不能再让它自由长高（用户实测截图：输入框被压扁，图标变扁条）】
     * 这个 Column 里 MessageList 是 weight(1f)（权重项最后量），AskCard 与底部输入区
     * 都是非权重项、**按声明顺序量**，后量到的子项只拿到父级剩余高度（超出的会被
     * clamp）。键盘一弹（adjustResize 把窗口压矮），卡片把高度吃满 → 轮到 Composer
     * 只剩几十 dp → 38dp 的按钮圈连同里面的图标被压成扁条。
     * 给卡片算一个上限，让它自己内部滚动，输入区就永远拿到完整高度。
     */
    BoxWithConstraints(Modifier.fillMaxSize()) {
    val stageAvailH = maxHeight
    // 玻璃模式顶栏是浮层（align TopStart），不占 Column 的高度，不能再扣一次，
    // 否则卡片上限被白扣一截、利用率变低。
    val topBarDp = if (glassChat) 0.dp else with(chatDensity) { chatTopPx.toDp() }
    /*
     * 底部输入区的**自然高度**（语音条 + 快捷指令条 + 输入胶囊一起量）。
     *
     * 不写死常量：附件缩略图行、引用卡、多行输入（maxLines=5）、键盘开着时
     * QuickBar 收起、字体缩放，哪一个都会改这块的高度，写死必然对不上。
     *
     * 注意量的是「无约束下的自然高度」而不是「被压扁后的实际高度」——
     * 若量实际高度，压扁 → 上报变小 → 卡片上限变大 → 更扁，会自激振荡。
     * 自然高度只跟内容有关，是稳定值，所以能收敛（见下方 unbounded 测量）。
     */
    var composerPx by remember { mutableStateOf(with(chatDensity) { 120.dp.roundToPx() }) }
    val composerDp = with(chatDensity) { composerPx.toDp() }
    /*
     * 卡片上限 = 可用高 − 顶栏 − 输入区，地板 0（不是 72dp）。
     *
     * 不设 72dp 保底：窗口被键盘压到极矮时，硬留 72dp 给卡片会挤掉输入区，
     * 那正是这个 bug 的原始症状。优先级就一条——输入区永远拿满自己那份，
     * 卡片拿剩下的、自己在内部滚动；实在没剩就贴着 0 高（消息区此刻也早被压没了）。
     */
    val askCardMaxH = (stageAvailH - topBarDp - composerDp).coerceAtLeast(0.dp)

    Column(Modifier.fillMaxSize()) {
        if (!glassChat) ChatTopBar()

        // 虚拟屏预览不再插在这里：插在 Column 里会占一行高度、把消息挤下去
        // （用户反馈「占用太大」）。改到下面 Box 层做贴边悬浮窗。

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
            topExtraPad = if (glassChat) with(chatDensity) { chatTopPx.toDp() } else 0.dp,
        )

        /*
         * 模型提问卡片：贴在消息流下方、输入框上方。
         *
         * 位置刻意不放进 QuickBar 那个「键盘开着就收起」的分支里——卡片里有选项，
         * 键盘一弹就消失等于把选项撤了。所以它由 ChatScreen 无条件渲染，
         * 卡片内部自己判断有没有提问、是不是当前会话的（见 AskCard）。
         */
        AskCard(state, maxHeight = askCardMaxH)

        // 输入区与底部导航连成一块白色「操作面板」。
        // 原来输入框直接坐在页面灰底上，而底部导航是纯白 Card，两者硬碰一条边界，
        // 实测截图里下半部分被切成灰/白两段，很突兀。
        // 输入区不再铺整块白底：改为透明，让页面灰底一直延续到底部，
        // 输入框本身做成白色胶囊浮在上面（见 Composer）。这样全局只有一种底色，
        // 不存在「灰消息区 / 白操作区」的色带分界。
        Column(
            Modifier.fillMaxWidth().layout { measurable, constraints ->
                /*
                 * 用 maxHeight=Infinity 量一次拿「内容自然高度」，再把结果按父约束摆——
                 * 报给 AskCard 的是自然高度，不会被「已经被压扁」的高度污染。
                 */
                val p = measurable.measure(constraints.copy(maxHeight = Constraints.Infinity))
                if (p.height != composerPx) composerPx = p.height
                val h = p.height.coerceAtMost(constraints.maxHeight)
                layout(p.width, h) { p.placeRelative(0, 0) }
            }
        ) {
        // 语音输入状态条（IDLE 时整条不渲染）
        VoiceBar(voice)
        if (!keyboardOpen) QuickBar(
            // 只显示设置里开着开关的指令。刻意不用 remember 缓存：在设置页改完开关回到对话页要立刻生效
            quicks = state.prefs.quickCommands.filter { it.enabled },
            onPick = { q ->
                // 只填入输入框，不直接发送；输入框已有内容就换行追加，避免把正在写的东西冲掉
                state.composer.chatInput = if (state.composer.chatInput.isBlank()) q.content else state.composer.chatInput.trimEnd() + "\n" + q.content
            },
        )

        // 插话的操作行已移到消息流里那条待发气泡下方（见 PendingBubble），
        // 输入框上方不再重复渲染一行提示。

        // 读 configVersion：切换档案后这两行要跟着重组（prefs 本身不是 Compose 状态）
        val chatCfgVer = state.shell.configVersion
        val chatHasProfiles = chatCfgVer >= 0 && state.prefs.profiles.isNotEmpty()
        Composer(
            value = state.composer.chatInput,
            onChange = { state.composer.chatInput = it },
            compact = keyboardOpen,
            atts = state.composer.pendingAtts,
            onRemove = { i -> state.composer.pendingAtts = state.composer.pendingAtts.filterIndexed { idx, _ -> idx != i } },
            onAdd = { attachMenu = true },
            onVoice = { voice.start() },
            onSend = { sent ->
                // 文本由 Composer 本地缓冲直接交出来（逐字编辑不再回写 AppState）
                val t = sent.trim()
                val q = state.composer.quote
                if (t.isNotEmpty() || state.composer.pendingAtts.isNotEmpty() || q != null) {
                    // 自己发消息一律回到底部，哪怕刚才在翻历史
                    state.shell.followBottom = true
                    // 引用摘录拼在正文最前面（Markdown 引用块）：模型能明确区分
                    // 「这段是引用、下面才是我的新问题」，不会把它当成新指令的一部分。
                    val body = when {
                        q == null -> t
                        t.isEmpty() -> q.render()
                        else -> q.render() + "\n\n" + t
                    }
                    // 发送模式（插话/排队/中断并发送）：长按发送键弹出菜单直选。
                    // 闲时三态等价——AppState.send 里的分支都要求 turn.busy，闲时自然落到直接发送
                    state.send(body, state.composer.pendingAtts, mode = state.composer.sendMode)
                    /*
                     * 发完立刻把模式复位回「插话」。
                     *
                     * 不复位的话，用户长按选过一次「中断并发送」之后，后面每一条都被按
                     * 「掐断当前回合」发出去，且界面上再没有任何地方能看到当前档位
                     * （底行 chip 已删）。模式是「这一条要怎么发」的一次性意图，不是偏好。
                     */
                    state.composer.sendMode = dev.jishu.agent.core.SendMode.INTERJECT
                    // 发完清空持久真源：Composer 外部同步逻辑会把本地缓冲跟着清成空
                    state.composer.chatInput = ""
                    state.composer.pendingAtts = emptyList()
                    state.composer.quote = null
                }
            },
            stateQuote = state.composer.quote,
            onRemoveQuote = { state.composer.quote = null },
            onPreviewImage = { path -> viewer = listOf(path) to 0 },
            // 输入框为空且机枢在跑时，右侧按钮变成「停止」。
            // 走同一个二次确认弹窗：停止不可撤销，这一轮跑过的步骤都会作废。
            onCancel = if (state.turn.busy) {
                { state.shell.showStopConfirm = true }
            } else null,
            modelLabel = if (chatHasProfiles) state.currentModelName() else null,
            onShowModelPick = { showModelPick = true },
            thinkLabel = if (chatHasProfiles) "思考：" + thinkLabel(state.prefs.thinkingLevel) else null,
            onShowThinkPick = { showThinkPick = true },
            // 忙时的发送语义：插话 / 排队 / 中断并发送。长按发送键弹菜单直选
            sendMode = state.composer.sendMode,
            onSendModeChange = { state.composer.sendMode = it },
        )
        }
    }
    }

    // 玻璃开：顶栏+任务面板浮到 Box 层（消息从下面滚过半透明栏，伪玻璃）；
    // 关：已在 Column 里原位渲染，一像素不动。
    if (glassChat) {
        ChatTopBar(Modifier.align(Alignment.TopStart).zIndex(1f))
    }

    // 虚拟屏悬浮缩略图：贴左边缘、可上下拖动、位置持久化。
    // 必须挂在 Box 层而不是 Column 里——插进消息流会占掉一行高度，把内容整体挤下去
    // （用户反馈「占用太大」）。悬浮在边缘只挡一条窄边，不改变布局。
    if (vdPreviewOn) {
        VdChatPreview(state, onOpenFull = { state.shell.navIntent = NavIntent(Screen.Sub(7)) })
    }

    // 一键回顶/回底：长对话翻历史时不用手动滑半天。右侧居中一列两个小圆钮，
    // 离开顶部才显示「回顶」、离开底部才显示「回底」，避免在该在的时候还占位。
    val navScope = rememberCoroutineScope()
    // 判顶必须用 !canScrollBackward（真正无法再往上滚），不能只看 firstVisibleItemIndex <= 1：
    // 消息按轮分组后 item 数量很少，滚到底部时 firstVisibleItemIndex 仍然是 0，
    // 条件恒成立 →「回顶」被判成「已在顶部」永不绘制（用户反馈「回顶小箭头不见了」）。
    val navAtTop by remember { derivedStateOf { !listState.canScrollBackward } }
    // 用精确判底（最后一项可见且贴底），不再用「最后可见项 >= total-2」：
    // 消息按轮分组后 item 数量很少，那个宽松条件会一直成立，
    // 结果「回底」箭头永远不出现（用户反馈「一键回顶没有回底」）。
    val navAtBottom by remember { derivedStateOf { listState.isNearBottom(bottomSlack) } }
    // 回顶/回底按钮常驻（曾经试过「只在滚动时出现」，结果用户找不到入口，已回退）。
    // 遮挡问题靠不透明底 + 描边解决，不靠隐藏。
    Column(
        Modifier.align(Alignment.CenterEnd).padding(end = 6.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (!navAtTop) {
            Surface(
                shape = CircleShape,
                // 半透明底保留，但绝对不能加 shadowElevation：
                // 圆形小钮上带 elevation 时，阴影是按 outline 近似画的，
                // 实测会渲染成一圈歪多边形轮廓（用户反馈「那圈多边形太难看」）。
                color = Card.copy(alpha = 0.78f),
                modifier = Modifier.size(28.dp).clip(CircleShape).clickable { navScope.launch { listState.animateScrollToItem(0) } },
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.ArrowUpward, "回到顶部", tint = TextSub, modifier = Modifier.size(15.dp))
                }
            }
        }
        if (!navAtBottom) {
            Surface(
                shape = CircleShape,
                color = Card.copy(alpha = 0.78f),
                modifier = Modifier.size(28.dp).clip(CircleShape).clickable { navScope.launch { listState.scrollToBottom() } },
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.ArrowDownward, "回到底部", tint = TextSub, modifier = Modifier.size(15.dp))
                }
            }
        }
    }

    // 长按浮条：锚在气泡上沿中点，位置自算并做双侧钳制；
    // 全屏遮罩点空白即收（无涟漪），点浮条里的按钮先被按钮消费。
    // 只留「复制 / 全选」两项：选区本身已经能在气泡里拖柄调整，不需要再开面板；
    // 分享要走系统分享面板、也只认整段，放在这里是误操作源，已去掉。
    copyTarget?.let { t ->
        CopyToolbar(
            anchorInRoot = Offset(t.anchor.x.toFloat(), t.anchor.y.toFloat()),
            onCopy = {
                // 直接读 registrar 里的真实选区（与焦点无关，键盘开着的长按也能读到），
                // 读不到（选区没建起来 / 反射失效）才退回整条消息。
                val sel = SelectionBridge.selectedText()
                if (sel != null) {
                    clipboard.setText(AnnotatedString(sel))
                    state.shell.notice = "已复制 ${sel.length} 字（选中部分）"
                } else {
                    clipboard.setText(AnnotatedString(t.text))
                    state.shell.notice = "已复制 ${t.text.length} 字（整条）"
                }
                copyTarget = null
            },
            onSelectAll = { SelectionBridge.selectAll() },
            onQuote = { sel ->
                state.composer.quote = Quote(sel.trim(), fromUser = t.user)
                state.shell.notice = "已引用 ${sel.trim().length} 字"
                copyTarget = null
            },
            onDismiss = { copyTarget = null },
        )
    }

    // 返回键：浮条开着就先收浮条（顺带清选区高亮），不再往下退页。
    // 挂在 ChatScreen 而不是 App.kt 根级：根级那个只认系统 TextToolbar 状态，
    // 对自绘浮条一无所知；BackHandler 后注册者优先，这里的注册晚于根级。
    BackHandler(enabled = copyTarget != null) { copyTarget = null }
    }

    if (state.shell.showStopConfirm) {
        // 停止不可撤销：协程一 cancel，这一轮已经跑过的十几次工具调用全部作废。
        // 两个停止入口（顶栏图标 / 进度行文字）都贴着常用点击区，所以统一走二次确认。
        AlertDialog(
            onDismissRequest = { state.shell.showStopConfirm = false },
            containerColor = Card,
            shape = CardShape,
            title = { Text("停止这一轮？", color = Danger, fontSize = 17.sp, fontWeight = FontWeight.Bold) },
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
            shape = CardShape,
            title = { Text("本会话模型", color = TextMain, fontSize = 17.sp, fontWeight = FontWeight.Bold) },
            text = {
                Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState())) {
                    // 最近用过的排前面：模型一多，按配置顺序排等于每次都要在十几项里找同一个
                    val recent = state.prefs.recentProfileIds
                    val ordered = state.prefs.profiles.sortedBy {
                        if (it.id in recent) recent.indexOf(it.id)
                        else recent.size + state.prefs.profiles.indexOf(it)
                    }
                    // 三分支定「当前」：
                    //  1) 会话绑了且档案还在 → 高亮那一项（子模型也高亮）
                    //  2) 会话没绑（空串）      → 高亮「跟随全局」
                    //  3) 会话绑了但档案已删    → 高亮「跟随全局」，并在下方提示原模型没了
                    val boundRaw = state.sessionModelId
                    val (boundId, boundModel) = decodeSessionBinding(boundRaw)
                    // 与引擎/AppState 共用 core.resolveSessionProfile 的同一套判定，
                    // 弹窗高亮的「本会话」必须就是实际发请求用的那个档案
                    val dangling = isBindingDangling(boundRaw, state.prefs.profiles)
                    val boundValid = boundId.isNotBlank() && !dangling
                    val followsGlobal = boundRaw.isBlank()
                    val globalName = state.prefs.activeProfile.name
                    // 当前展开中的档案 id：一个档案下有多个模型时点开看子列表，一次只展开一个
                    var expandedId by remember { mutableStateOf(boundId) }

                    // 「跟随全局」伪条目：解绑的唯一入口。没有它，绑过之后就只能绑另一个档案，
                    // 再也回不到「跟着全局默认走」的状态。
                    Row(
                        Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (followsGlobal || dangling) AccentSoft else Color.Transparent)
                            .clickable {
                                state.switchSessionModel("")
                                showModelPick = false
                            }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "跟随全局",
                                color = if (followsGlobal || dangling) AccentDeep else TextMain,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                "全局默认：$globalName",
                                color = TextDim, fontSize = 11.sp, maxLines = 1,
                            )
                        }
                        if (followsGlobal || dangling) JChip("当前", Color.White, AccentDeep)
                    }

                    if (dangling) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "原来绑定的模型档案已被删除，本会话已回落到全局默认",
                            color = Warn, fontSize = 11.sp, lineHeight = 15.sp,
                        )
                    }

                    Spacer(Modifier.height(4.dp))

                    ordered.forEach { p ->
                        // 本会话绑的就是这个档案（不管指定了哪个子模型）→ 档案行高亮
                        val on = boundValid && p.id == boundId
                        val isGlobalDefault = p.id == state.prefs.activeProfileId
                        // 这个档案下能选的模型：默认模型永远在清单首位，清单里其余项去重后跟上
                        val choices = (listOf(p.model) + p.models).filter { it.isNotBlank() }.distinct()
                        val hasSub = choices.size > 1
                        val expanded = hasSub && expandedId == p.id
                        // 绑定了子模型时把实际用的模型名显示出来，不然用户看不出选了哪个。
                        // 提到 Column 外：子模型列表（Column 层）也要用它判高亮，放内层 Row 里访问不到。
                        // 显示走 ModelName.short：去掉中转前缀、超长中间截断；发请求仍用原值。
                        val shownRaw = if (on && boundModel.isNotBlank() && boundModel != p.model) boundModel else p.model
                        val shown = dev.jishu.agent.core.ModelName.short(shownRaw, 28)
                        Column(Modifier.fillMaxWidth()) {
                            Row(
                                Modifier.fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(if (on && !expanded) AccentSoft else Color.Transparent)
                                    // 有子模型时点档案行 = 展开/收起，不直接绑定（直接绑默认模型会让人误选）
                                    // 没有子模型时点档案行 = 绑定它的默认模型，与原行为一致
                                    .clickable {
                                        if (hasSub) expandedId = if (expanded) "" else p.id
                                        else { state.switchSessionModel(p.id); showModelPick = false }
                                    }
                                    .padding(start = 12.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        // 档案名是用户自己填的，可能很长。这里的「N 个模型 ▲」
                                        // 不设 weight 先拿自然宽，名字拿剩余并单行省略；
                                        // 否则长名字会把计数挤成竖排（审批弹窗踩过同一个坑）。
                                        Text(
                                            p.name,
                                            color = if (on) AccentDeep else TextMain,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false),
                                        )
                                        if (hasSub) {
                                            Spacer(Modifier.width(5.dp))
                                            Text(
                                                "${choices.size} 个模型 " + (if (expanded) "▲" else "▼"),
                                                color = TextDim, fontSize = 11.sp,
                                                maxLines = 1,
                                                softWrap = false,
                                            )
                                        }
                                    }
                                    // shown 已提到 Column 外（子模型列表共用）
                                    Text(shown, color = TextDim, fontSize = 11.sp, maxLines = 1)
                                }
                                if (on) JChip("本会话", Color.White, AccentDeep)
                                // 「设为默认」只改全局，不动本会话绑定。放在行尾而不是合并进点击：
                                // 两个动作影响范围差一个数量级，混在一次点击里迟早误伤。
                                if (!isGlobalDefault) {
                                    Text(
                                        "设为默认",
                                        color = AccentDeep,
                                        fontSize = 11.sp,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .clickable {
                                                state.switchGlobalModel(p.id)
                                                showModelPick = false
                                            }
                                            .padding(horizontal = 8.dp, vertical = 4.dp),
                                    )
                                } else {
                                    Text(
                                        "默认", color = TextDim, fontSize = 11.sp,
                                        modifier = Modifier.padding(horizontal = 8.dp),
                                    )
                                }
                            }
                            // 子模型列表：缩进一层，点一项就把 (档案, 模型) 编码进绑定
                            if (expanded) {
                                choices.forEach { m ->
                                    // 高亮必须拿**原始**模型名比对：shown 是显示简化后的串，
                                    // 拿它比会永远不匹配（去掉前缀后更不可能相等）
                                    val subOn = on && m == shownRaw
                                    Row(
                                        Modifier.fillMaxWidth()
                                            .padding(start = 16.dp)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(if (subOn) AccentSoft else Color.Transparent)
                                            .clickable {
                                                state.switchSessionModel(p.id, if (m == p.model) "" else m)
                                                showModelPick = false
                                            }
                                            .padding(horizontal = 12.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            // 列表里空间宽裕，给 30 字上限
                                            dev.jishu.agent.core.ModelName.short(m, 30),
                                            color = if (subOn) AccentDeep else TextSub,
                                            fontSize = 13.sp,
                                            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                                            modifier = Modifier.weight(1f),
                                        )
                                        if (m == p.model) {
                                            Text("默认", color = TextDim, fontSize = 11.sp, modifier = Modifier.padding(end = 6.dp))
                                        }
                                        if (subOn) JChip("当前", Color.White, AccentDeep)
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showModelPick = false }) {
                    Text("关闭", color = TextSub, fontSize = 13.sp)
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
            shape = CardShape,
            title = { Text("思考等级", color = TextMain, fontSize = 17.sp, fontWeight = FontWeight.Bold) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    // 六档：档位与说明都集中在这里，顺序与 Thinking.LEVELS 一致。
                    // 标签文案由 Thinking.label 提供，避免与设置页各写一份。
                    listOf(
                        Thinking.OFF to "跳过思考，最快最省",
                        Thinking.LOW to "顺手想一步",
                        Thinking.MEDIUM to "默认，日常权衡",
                        Thinking.HIGH to "难题多推演，更耗 token",
                        Thinking.XHIGH to "很深的推演",
                        Thinking.MAX to "最深一档，最慢最贵",
                    ).forEach { (v, desc) ->
                        val on = state.prefs.thinkingLevel == v
                        // 超过该模型原生上限的档位标灰，并提示会被夹住。
                        // 判定同时看地址与模型名：中转地址后面挂的模型才决定方言。
                        val prof = state.effectiveProfile()
                        val cap = Thinking.maxNativeLevel(prof.baseUrl, prof.model)
                        val beyond = cap != null && v != Thinking.OFF &&
                            Thinking.LEVELS.indexOf(v) > Thinking.LEVELS.indexOf(cap)
                        Row(
                            Modifier.fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (on) AccentSoft else Color.Transparent)
                                .clickable { state.setThinkingLevel(v); showThinkPick = false }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                Thinking.label(v) + " — " + desc,
                                color = when {
                                    on -> AccentDeep
                                    beyond -> TextSub.copy(alpha = 0.55f)
                                    else -> TextMain
                                },
                                fontSize = 13.sp,
                                modifier = Modifier.weight(1f),
                            )
                            if (beyond) JChip("会被夹", TextSub, CardAlt)
                            if (on) JChip("当前", Color.White, AccentDeep)
                        }
                    }
                    // 协议层不生效时说实话：切了档位请求体没变，光靠界面勾选会给假预期
                    // 用本会话生效的档案：会话绑 anthropic、全局 openai 时，
                    // 读全局会把提示说反（该提示的不提示，不该提示的瞎提示）
                    val apiType = state.effectiveProfile().apiType
                    if (!Thinking.effective(apiType)) {
                        Spacer(Modifier.height(10.dp))
                        Text(
                            "本会话模型是 " + apiType + " 协议，思考档位对它不生效。",
                            color = TextSub,
                            fontSize = 11.sp,
                            lineHeight = 16.sp,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showThinkPick = false }) {
                    Text("关闭", color = TextSub, fontSize = 13.sp)
                }
            },
        )
    }

    // 本会话用量明细：副标题只放得下一个数字（见 SessionUsageTag 宽度核算），
    // 成本与细分收在这里。点副标题的 token 数字唤起。
    if (showUsageDetail) {
        UsageDetailDialog(state) { showUsageDetail = false }
    }

    if (attachMenu) {
        AttachmentDialog(
            onDismiss = { attachMenu = false },
            onPickImages = { attachMenu = false; imagePicker.launch("image/*") },
            onPickFiles = { attachMenu = false; filePicker.launch(arrayOf("*/*")) },
            onTakePhoto = { attachMenu = false; takePhoto() },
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
            shape = CardShape,
            title = {
                Text(f.name, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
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

    // 记忆管理弹窗（对话页菜单「记忆」进入，不必切到设置）
    if (showMemory) {
        MemoryManagerDialog(state) { showMemory = false }
    }

    // 添加未来任务：只收一个标题。步骤留给模型后续用 task_update 补——
    // 用户在这里只负责「把想做的事记下来」，不需要现在就想好分几步。
    if (showAddTask) {
        var title by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAddTask = false },
            containerColor = Card,
            shape = CardShape,
            title = {
                Text("添加未来任务", color = TextMain, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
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
}

/**
 * 对话页顶栏：标题 + 运行状态副标题 + 模型/思考/余额 chip + 右侧动作按钮。
 * 从 ChatScreen 主体拆出：这块只读 state、不碰局部状态，独立后可用 @Preview 单独预览。
 */
@Composable
internal fun ChatHeader(
    state: AppState,
    onShowSessions: () -> Unit,
    /** 打开左侧会话抽屉（☰ 与标题旁下拉都走它） */
    onOpenDrawer: () -> Unit = {},
    onAddTask: () -> Unit,
    /** 点副标题上的 token 数字：打开用量明细。弹窗状态在 ChatScreen 里，故以回调下传 */
    onShowUsageDetail: () -> Unit,
    /** 三点菜单「记忆」：打开记忆管理弹窗 */
    onOpenMemory: () -> Unit = {},
    vdPreviewOn: Boolean,
    onToggleVdPreview: () -> Unit,
    /** 玻璃叠层时由外层传 zIndex/onSizeChanged；普通布局用默认值 */
    modifier: Modifier = Modifier,
    barAlpha: Float = 1f,
    /** 伪玻璃底部渐变带：只有开了对话页玻璃才开 */
    fadeBottom: Boolean = false,
) {
    // 余额只有提供公开余额接口的厂商才有值，没有的话不占位、不留空档
    val showBalance = state.balanceState.balanceSupported() && (state.balanceState.balance != null || state.balanceState.balanceLoading)
    // 当前会话标题：顶栏标题 + 删除确认弹窗复用同一份
    val currentSessionTitle = state.sessionMetas
        .firstOrNull { it.id == state.session.sessionId }
        ?.title
        ?.takeIf { it.isNotBlank() }
    // 快捷删除当前会话的二次确认（不可逆且连 git 分支一起清）
    var showDeleteConfirm by remember { mutableStateOf(false) }
    val headerTitle = currentSessionTitle ?: "新对话"
    JHeader(
        // 不再显示 24sp「对话」大标题：顶栏主文字直接用当前会话标题（点一下打开会话抽屉切换）。
        title = headerTitle,
        titleSize = 17.sp,
        titleWeight = FontWeight.SemiBold,
        titleEllipsize = true,
        onTitleClick = onShowSessions,
        modifier = modifier,
        barAlpha = barAlpha,
        fadeBottom = fadeBottom,
        leading = {
            // 会话抽屉入口：右上角小红点 = 需要你处理的事项数（审批/提问/待审查/失败）。
            val badge = state.hubBadgeCount()
            Box {
                JIconButton(
                    Icons.Outlined.Menu,
                    if (badge > 0) "会话与任务，$badge 项需要你" else "会话与任务",
                ) { onOpenDrawer() }
                if (badge > 0) {
                    Box(
                        Modifier
                            .align(Alignment.TopEnd)
                            .offset(x = 4.dp, y = (-4).dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(Danger)
                            .padding(horizontal = 4.dp, vertical = 1.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            dev.jishu.agent.core.RunCenter.badgeText(badge),
                            color = Color.White,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                            lineHeight = 10.sp,
                        )
                    }
                }
            }
        },
        // 副标题只写「现在需要用户知道的那一件事」。
        // 顶栏上下留白收紧：对话页是全 App 信息密度最高的一页，16dp 上沿空白把消息区往下压
        // 底边 10→5dp：划线下面那段空白就是它（副标题行到消息列表之间）。
        // 对话页首屏最贵，这段纯空白能省一行的三分之一。
        padTop = 10.dp,
        padBottom = 5.dp,
        // 原来平时也写「会话 #3 · 就绪」——「就绪」是个零信息的词，
        // 正常状态占着一行只是噪音；异常（未配置/运行中/暂停）才展开说明。
        subtitle = when {
            // 临时对话：不落库、不写记忆，离开即删；运行中额外提示
            state.currentEphemeral ->
                if (state.turn.busy) "临时 · 不保存 · 运行中" else "临时 · 不保存"
            state.turn.stepPaused -> "已暂停，等你决定是否继续"
            // 运行中只报「第几轮 · 已用多久」。
            // 原来这行是「运行中… · 第 3 轮 · 已用 2:22」，但副标题用青色显示、
            // 右上角还有在转的呼吸点，"运行中"这个状态已经被表达了三遍，纯属多余；
            // 三个点号连在一起也让一行字变成一串碎片，扫读反而慢。
            state.turn.busy -> {
                val it2 = state.turn.progressIteration
                // 读 clockTick 让这行每秒重组；作用域只到此，不影响消息列表
                val now = state.turn.clockTick
                val started = state.turn.turnStartedAt
                val spent = if (started > 0 && now > started) now - started else 0L
                buildString {
                    if (it2 > 0) append("第 ").append(it2).append(" 轮")
                    // 步级进度：一轮里跑多个工具时「第 3 轮」几秒不动，看起来像卡住。
                    // 带 step 的 Progress 才显示，流式产出阶段 stepTotal=0 不显示。
                    val st = state.turn.progressStep
                    val stt = state.turn.progressStepTotal
                    if (stt > 0 && st > 0) {
                        if (isNotEmpty()) append("  ")
                        append("步骤 ").append(st).append('/').append(stt)
                    }
                    // 耗时只给数字，不带「已用」二字：顶上就这两个值，位置固定，
                    // 用户看两次就知道后面那个是时间，加词头反而把一行撑长。
                    if (spent > 0) {
                        if (isNotEmpty()) append("  ")
                        append(formatElapsed(spent))
                    }
                    if (isEmpty()) append("思考中…")
                }
            }
            !state.prefs.isConfigured() -> "未配置模型，去「设置」填一个"
            // 国际 Agent 风格：空闲时顶栏保持干净，不再常驻「第 N 轮 · token」调试信息；
            // 只在真的需要提醒时才出现（绑了角色 / 处于非主分支）。
            else -> buildString {
                if (state.sessionCharacterName.isNotBlank()) append(state.sessionCharacterName)
                if (state.prefs.gitEnabled && state.git.currentBranch != "main") {
                    if (isNotEmpty()) append(" · ")
                    append(state.git.currentBranch)
                    if (state.git.gitDirty) append("（未提交）")
                }
            }
        },
        subtitleColor = when {
            state.turn.busy -> Accent
            !state.prefs.isConfigured() -> Warn
            else -> TextDim
        },
        // chip 回到标题行（试过挪到副标题行，实测会把副标题挤到被裁字，已回滚）。
        // 宽度核算：标题「对话」≈96px + buddy chip ≈85px + 思考 chip ≈78px + 会话钮 38px
        // + 间距 ≈ 320px，591px 屏上有充足余量，不会真的挤。
        // 标题行只放两个 chip；余额移到副标题行。
        // 原来标题 + 模型 chip + 思考 chip + 余额 + 会话钮 五个元素挤在 591px 一行，
        // 余额还紧贴 chip 没有分隔，视觉上像 chip 的一部分。
        // 两个 chip 水平并列：上一版用 Column 把余额塞在模型 chip 下面，
        // Column 高度变成 chip+余额，底部对齐时整个 chip 组被顶高、标题反被压低，
        // 和另外三页的标题位置对不上。余额改放副标题行（见 subtitleTrailing）。
        // 模型 / 思考 chip 已从顶栏移到输入胶囊内（见 Composer），
        // 标题行直接显示「当前会话标题」，点标题打开会话抽屉切换。
        // 标题旁不再显示「▾」小箭头（用户要求去掉，减少顶栏噪音）。
        // 副标题行只放「状态 + 一个数字」：余额带「¥」是完整单位，占先位；
        // 纯数字的 token 跟在后面做附注。成本与细分进点开的明细（见 UsageDetailDialog）——
        // 全塞这一行的话，分支会话最宽情形约 386dp > 可用 328dp，尾部会被裁掉。
        subtitleTrailing = {
            if (showBalance) {
                BalanceTag(state)
                Spacer(Modifier.width(8.dp))
            }
            SessionUsageTag(state, onShowUsageDetail)
        },
    ) {
        if (state.turn.stepPaused) {
            JIconButton(Icons.Filled.PlayArrow, "继续", tint = AccentDeep, bg = AccentSoft, border = Color.Transparent) {
                state.continueStep()
            }
        }
        // 新建对话：原来藏在「会话」弹窗里要多点一下，笔是通用符号，直接给到顶栏。
        JIconButton(Icons.Outlined.Edit, "新对话", modifier = Modifier.padding(start = 8.dp)) {
            state.newSession()
        }
        /*
         * 其余低频操作收进三点菜单。
         *
         * 原来顶栏平铺「继续 / 合并 / 回退 / 任务 / 预览 / 会话」最多六颗圆钮，
         * 分支隔离时把标题挤到没地方放（代码里留过「标题被压成竖排两行」的回滚记录）。
         * 现在只剩笔 + 三点两颗，其余按项出现条件收进菜单。
         */
        var menuOpen by remember { mutableStateOf(false) }
        Box {
            JIconButton(
                Icons.Outlined.MoreVert,
                "更多",
                modifier = Modifier.padding(start = 8.dp),
            ) { menuOpen = true }
            DropdownMenu(
                expanded = menuOpen,
                onDismissRequest = { menuOpen = false },
                // 背景与圆角跟全 App 的卡片统一：不指定时 DropdownMenu 走 M3 默认的
                // surfaceContainer 色（偏紫灰），和设置页/能力页的白卡 Card + 18dp 圆角对不上。
                containerColor = Card,
                shape = CardShape,
            ) {
                // 从顶栏副标题收进来的用量/余额：低频信息，需要一个去处但不该常驻首屏
                DropdownMenuItem(
                    text = { Text("本会话用量明细", fontSize = 15.sp) },
                    onClick = { menuOpen = false; onShowUsageDetail() },
                )
                if (showBalance) {
                    DropdownMenuItem(
                        text = { Text("账户余额", fontSize = 15.sp) },
                        onClick = { menuOpen = false; onShowUsageDetail() },
                    )
                }
                /*
                 * 顺序（用户 1315 指定）：添加任务 → 压缩上下文 → 虚拟屏预览
                 * → 条件项（合并/回退，主对话不显示）→ 导出当前会话 → 删除当前会话。
                 * 「暂时不显示」的条件项排在虚拟屏预览后面，出现时也不打乱固定项的顺序。
                 * 「历史会话」入口已移到顶栏的当前会话标题，这里不再重复。
                 */
                // 任务入口：一条任务都没有时面板整块不渲染，菜单就是唯一入口
                if (state.session.tasks.isEmpty()) {
                    DropdownMenuItem(
                        text = { Text("添加任务", fontSize = 15.sp) },
                        onClick = { menuOpen = false; onAddTask() },
                    )
                }
                DropdownMenuItem(
                    text = { Text("临时对话", fontSize = 15.sp) },
                    onClick = { menuOpen = false; state.newEphemeralSession() },
                )
                DropdownMenuItem(
                    text = { Text("记忆", fontSize = 15.sp) },
                    onClick = { menuOpen = false; onOpenMemory() },
                )
                DropdownMenuItem(
                    text = { Text("压缩上下文", fontSize = 15.sp) },
                    onClick = { menuOpen = false; state.compressNow() },
                )
                DropdownMenuItem(
                    text = { Text(if (vdPreviewOn) "关闭虚拟屏预览" else "虚拟屏预览", fontSize = 15.sp) },
                    onClick = { menuOpen = false; onToggleVdPreview() },
                )
                // 分支隔离：项目对话才有「合并回主对话 / 回退版本」，主对话不显示。
                if (state.prefs.gitEnabled && state.git.currentBranch != "main") {
                    DropdownMenuItem(
                        text = { Text("合并到主对话", fontSize = 15.sp) },
                        onClick = { menuOpen = false; state.mergeCurrentToMain() },
                    )
                    DropdownMenuItem(
                        text = { Text("回退版本", fontSize = 15.sp) },
                        onClick = { menuOpen = false; state.git.showRollback = true },
                    )
                }
                // 导出当前会话：与下面的「删除」同属对当前会话的操作，挨着放。
                DropdownMenuItem(
                    text = { Text("导出当前会话", fontSize = 15.sp) },
                    onClick = { menuOpen = false; state.exportSession(state.session.sessionId) },
                )
                // 快捷删除当前会话：不可逆且会连 git 分支、工作副本一起清，
                // 所以这里只打开确认弹窗，不直接删。放在菜单最末，避免误触。
                DropdownMenuItem(
                    text = { Text("删除当前会话", fontSize = 15.sp, color = Danger) },
                    onClick = { menuOpen = false; showDeleteConfirm = true },
                )
            }
        }
    }

    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            containerColor = Card,
            shape = CardShape,
            title = { Text("删除当前会话？", color = Danger, fontSize = 17.sp, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "会删除「${currentSessionTitle ?: "当前会话"}」的全部消息，并清理它的 git 分支与工作副本，" +
                        "删除后无法恢复。",
                    color = TextSub,
                    fontSize = 13.sp,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showDeleteConfirm = false
                    state.removeSession(state.session.sessionId)
                }) {
                    Text("删除", color = Danger, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) {
                    Text("取消", color = TextSub, fontSize = 13.sp)
                }
            },
        )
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
        containerColor = Card,
        shape = CardShape,
        title = { Text("回退到历史版本", color = Danger) },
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
    Column(
        Modifier.fillMaxWidth().fillMaxHeight().padding(horizontal = 4.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = AccentSoft,
            border = androidx.compose.foundation.BorderStroke(1.dp, AccentLine),
            modifier = Modifier.size(66.dp),
        ) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Icon(Icons.Outlined.Hub, null, tint = Accent, modifier = Modifier.size(32.dp))
            }
        }
        Text(
            "有什么可以帮你？",
            color = TextMain,
            fontSize = 24.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(top = 14.dp),
        )
        Text(
            "能操作这台手机：跑 shell、读写文件、点屏幕、跨 App 完成任务",
            color = TextSub,
            fontSize = 13.sp,
            lineHeight = 19.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 6.dp, start = 8.dp, end = 8.dp),
        )
        if (!configured) {
            Surface(
                color = WarnSoft,
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.fillMaxWidth().padding(top = 14.dp),
            ) {
                Column(Modifier.padding(horizontal = 15.dp, vertical = 13.dp)) {
                    Text(
                        "还差一步：先配置模型",
                        color = TextMain,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        "填上接口地址、API Key 和模型名就能开始对话。",
                        color = TextSub,
                        fontSize = 12.5.sp,
                        lineHeight = 18.sp,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                    Surface(
                        color = Accent,
                        shape = RoundedCornerShape(999.dp),
                        modifier = Modifier.padding(top = 10.dp).clip(RoundedCornerShape(999.dp)).clickable { onOpenSettings() },
                    ) {
                        Row(
                            Modifier.padding(horizontal = 16.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Outlined.Tune, null, tint = Color.White, modifier = Modifier.size(15.dp))
                            Text(
                                "去设置",
                                color = Color.White,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(start = 6.dp),
                            )
                        }
                    }
                }
            }
        }
        val tips = listOf(
            Icons.Outlined.PhoneAndroid to "看看我现在在哪个应用，屏幕上有什么",
            Icons.Outlined.Memory to "查一下手机内存和存储还剩多少",
            Icons.Outlined.ContentPaste to "把剪贴板内容整理成待办写到文件",
            Icons.Outlined.FolderOpen to "列一下 /sdcard/Download 最近的文件",
        )
        Column(
            Modifier.fillMaxWidth().padding(top = 18.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            tips.chunked(2).forEach { pair ->
                Row(
                    Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    pair.forEach { (icon, text) ->
                        Surface(
                            color = Card,
                            shape = RoundedCornerShape(20.dp),
                            border = androidx.compose.foundation.BorderStroke(1.dp, Line),
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clip(RoundedCornerShape(20.dp))
                                .clickable { onPick(text) },
                        ) {
                            Column(Modifier.padding(horizontal = 12.dp, vertical = 12.dp)) {
                                Icon(icon, null, tint = Accent, modifier = Modifier.size(18.dp))
                                Text(
                                    text,
                                    color = TextMain,
                                    fontSize = 13.sp,
                                    lineHeight = 18.sp,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(top = 8.dp),
                                )
                            }
                        }
                    }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}


/* ---------------- 消息 ---------------- */

