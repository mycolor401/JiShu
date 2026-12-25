package dev.jishu.agent.ui

import androidx.compose.ui.draw.drawBehind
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
import androidx.compose.foundation.layout.offset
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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.PhotoCamera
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
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.ui.graphics.SolidColor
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
import dev.jishu.agent.core.formatCost
import dev.jishu.agent.core.formatTokens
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
import androidx.compose.ui.window.PopupProperties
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

/** 顶部可点小 chip：文字 + 下拉箭头，点开弹选框。 */
@Composable
/**
 * 标题行上的可点 chip。
 *
 * @param modifier 由调用方传 `Modifier.weight(1f, fill = false)`：
 *   绑了子模型后模型 chip 文案变成「buddy · qwenwork/…」这类长串，
 *   原先只有 widthIn(max=130.dp) 而没有 weight，两个 chip 一起把行内剩余空间吃光，
 *   标题「对话」被压成竖排两行（实测截图）。weight + fill=false 的语义是
 *   「最多可以占这么多，但内容短时不撑满」，长文案时按权重分配并 Ellipsis 截断。
 */
internal fun SwitchChip(
    label: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(9.dp),
        color = CardAlt,
        border = androidx.compose.foundation.BorderStroke(1.dp, Line),
        // 标题行里位置有限：模型名过长时截断，不挤压右侧的余额 / 会话按钮
        modifier = modifier.widthIn(max = 130.dp).clip(RoundedCornerShape(9.dp)).clickable(onClick = onClick),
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

/**
 * 输入框内的参数入口：只有文字和下拉箭头，没有背景与描边。
 *
 * 与 [SwitchChip] 的区别就在这——chip 是「独立控件」的画法（底色 + 边框），
 * 适合放在顶栏那种灰底上；放进白色输入胶囊里再套一层浅灰底，
 * 就成了「白块里嵌灰块」，视觉上割裂。这里靠文字色 + ▾ 表达可点，
 * 点击热区仍然有 30dp 高，不用担心点不准。
 */
@Composable
internal fun ParamText(
    label: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Row(
        modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            color = TextSub,
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            /*
             * label 必须参与 weight 分配（fill=false：短名仍按内容宽）。
             *
             * 修「模型名一长整行往上移位」的根因：上一版 label 是普通 Text，
             * 名字长时它独占内容宽、把 " ▾" 挤到 0 宽——Text 拿到 0 宽会把字符
             * 竖着折行（每字符一行），高度暴涨十几 dp，ParamText 变高、整行 Row
             * 被撑高，CenterVertically 重新居中后所有元素错位。
             * 图一里长名后面的 ▾ 直接消失就是这条路的铁证；图二短名 ▾ 在、所以正常。
             * weight 让 " ▾" 先量自然宽度、label 拿剩余并省略号：
             * ▾ 恒可见、高度恒定，行不再随名字长短上下跳。
             */
            modifier = Modifier.weight(1f, fill = false),
        )
        Text(
            " ▾",
            color = TextDim,
            fontSize = 10.sp,
        )
    }
}

/** 把一段文本交给系统分享面板（只分享，不往输入框里塞）。 */
internal fun shareOut(ctx: android.content.Context, text: String) {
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
internal fun Composer(
    value: String,
    onChange: (String) -> Unit,
    compact: Boolean = false,
    atts: List<Attachment>,
    onRemove: (Int) -> Unit,
    onAdd: () -> Unit,
    /** 点麦克风开始语音输入；null 表示该调用点不显示语音按钮 */
    onVoice: (() -> Unit)? = null,
    /** 发送时会带上当前输入框文本（组件自己持有编辑缓冲，不依赖已回写的 value） */
    onSend: (String) -> Unit,
    onPreviewImage: (String) -> Unit = {},
    /** 机枢正在跑且输入框为空时，右侧按钮变成「停止」。null 表示当前没在跑。 */
    onCancel: (() -> Unit)? = null,
    /**
     * 模型与思考等级 chip。从顶栏移到这里：
     * 顶栏原来要挤「标题 + 两个 chip + 余额 + 三四颗圆钮」，591px 屏上反复出现
     * 标题被压成竖排、chip 被 Ellipsis 截断的问题（代码里留过两次回滚记录）。
     * 参考图的做法是把它们放进输入胶囊的下一行——那里横向空间是整屏宽，
     * 而且这两个东西本来就是「发之前最后确认的参数」，紧贴发送键更顺。
     * 传 null 表示没有可用档案配置，整颗 chip 不渲染。
     */
    modelLabel: String? = null,
    onShowModelPick: (() -> Unit)? = null,
    thinkLabel: String? = null,
    onShowThinkPick: (() -> Unit)? = null,
    /** 待引用摘录：非 null 时在输入框上方显示一张带竖线的引用卡 */
    stateQuote: Quote? = null,
    onRemoveQuote: () -> Unit = {},
    /**
     * 忙时的发送语义：插话 / 排队 / 中断并发送（见 [dev.jishu.agent.core.SendMode]）。
     * 长按发送键可切换；[onSendModeChange] 为 null 时整块模式控件不渲染。
     */
    sendMode: dev.jishu.agent.core.SendMode = dev.jishu.agent.core.SendMode.INTERJECT,
    onSendModeChange: ((dev.jishu.agent.core.SendMode) -> Unit)? = null,
) {
    /*
     * 输入缓冲放在组件内（借鉴 Eta 的 state-based TextFieldState 做法）。
     *
     * 原来每按一个键就 onChange 写回 AppState.composer.chatInput —— chatInput 是全局
     * Compose 状态，等于打字时整页跟着重组。现在：本地 text 立即更新（打字零全局写），
     * 停手 250ms 才回写一次；发送/失焦/切页前也会回写，所以「切走不丢、切回来还在」的
     * 语义一条不少（chatInput 仍是持久真源，只是写入频率从每键一次降到每段一次）。
     */
    var text by rememberSaveable { mutableStateOf(value) }
    // 外部写入（快捷指令填入 / 撤回草稿 / 分享 / 发送后清空）时同步进来。
    // 只在 value 真变化时触发——打字时 value 不变，所以不会把正在写的内容冲掉。
    LaunchedEffect(value) { if (value != text) text = value }
    // 节流回写：停手 250ms 才把本地文本写回 AppState
    LaunchedEffect(text) {
        if (text != value) {
            delay(250)
            onChange(text)
        }
    }
    // 离开组合（切 tab / 切会话 / 页面销毁）时立即补一次回写：
    // 上面的 250ms 防抖可能还没到点用户就切走了，不补的话这 250ms 内打的字会丢
    val latestText by rememberUpdatedState(text)
    DisposableEffect(Unit) {
        onDispose { if (latestText != value) onChange(latestText) }
    }

    // 有引用也算「有内容可发」：只引用一段再打两个字就能发，不该因为输入框空而禁用
    val enabled = text.isNotBlank() || atts.isNotEmpty() || stateQuote != null
    /*
     * 右侧按钮三态：
     *  - 有字/有附件 → 发送（↑）
     *  - 空且正在跑   → 停止（■）
     *  - 空且没在跑   → 灰掉的发送（保持位置，不做成消失，否则胶囊会突然缩一截）
     *
     * 为什么把停止放这里：它原来是消息流底部一行 11sp 小字，
     * 而那正是拇指最不顺手的位置；真正想停的时候要往下找。
     * 输入框右侧本来就是拇指落点，又天然是「我现在要不要打断它」的决策位置。
     */
    val showStop = !enabled && onCancel != null
    // 长按发送键弹的「发送语义」菜单开关（见下方 DropdownMenu）
    var sendMenuOpen by remember { mutableStateOf(false) }
    /*
     * 菜单自己接返回键。
     *
     * 菜单传了 focusable=false（为了不抢输入框焦点、不收键盘），代价是
     * PopupLayout 不再注册返回回调 —— 按返回键会直接退到别处而不是关菜单。
     * 这里补一个：菜单开着时返回键只用于关菜单，不往上层传。
     */
    BackHandler(enabled = sendMenuOpen) { sendMenuOpen = false }
    // 不再铺整块白底：整个输入区就是一个白色大胶囊浮在灰底上，
    // 与主流 IM 的「单胶囊」一致；原来白底 + 白输入框 + 两个白圆按钮 = 4 个白块拼在一起。
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {

        if (atts.isNotEmpty()) {
            LazyRow(
                Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 8.dp),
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

        /*
         * 输入胶囊改成「上下两行」：上面整行给文字输入，下面一行放
         * 加号 / 模型 chip / 思考 chip / 发送。
         *
         * 为什么这么排：原来「+ / 输入框 / 发送」挤在一行，输入框只剩中间一条，
         * 多行文本时可视高度被压得很扁；模型与思考 chip 又占着顶栏。
         * 现在输入区拿到整屏宽度，参数 chip 落到拇指最顺手的底部一行。
         */
        val showComposerHighlight = LocalJiShuColors.current.dark
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = Card,
            border = androidx.compose.foundation.BorderStroke(1.dp, Line),
            modifier = Modifier.fillMaxWidth()
                .drawBehind {
                    drawLine(
                        color = Color.White.copy(alpha = if (showComposerHighlight) 0.10f else 0f),
                        start = Offset(0f, 0f),
                        end = Offset(size.width, 0f),
                        strokeWidth = 1.dp.toPx(),
                    )
                }
                .padding(top = 8.dp, bottom = if (compact) 16.dp else 8.dp),
        ) {
            /*
             * 文字左边距 16dp（18dp 试后偏多，回调 2dp）。
             * 其余一律保持 1304 那版原样（top8/bottom2、heightIn 44dp），
             * 不做任何包裹或居中改造。
             */
            Column(Modifier.fillMaxWidth()) {
                // 待引用摘录卡：贴在输入框上方，左侧竖线 + 「引用」标记 + 摘录（最多 3 行）。
                // 放在 Column 内而不是浮层：它属于「我要发出去的东西」，应该参与布局把
                // 输入框往下推，而不是盖住刚打的字。
                stateQuote?.let { q ->
                    QuoteChip(q, onRemove = onRemoveQuote)
                }
                BasicTextFieldLike(
                    value = text,
                    onChange = { text = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 44.dp)
                        .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 2.dp),
                )
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    /*
                     * 底行顺序固定：加号 → 模型 → 思考 → 发送。
                     * 文字区取消了水平内边距，所以这一行的按钮自己留一点边距，
                     * 否则圆形按钮会直接贴住胶囊弧边。
                     */
                    Box(
                        Modifier
                            .padding(start = 5.dp, top = 2.dp)
                            .size(38.dp)
                            .clip(CircleShape)
                            .clickable { onAdd() },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Filled.Add,
                            contentDescription = "添加附件",
                            tint = TextSub,
                            modifier = Modifier.size(21.dp),
                        )
                    }
                    if (onVoice != null) {
                        Box(
                            Modifier
                                .padding(start = 1.dp, top = 2.dp)
                                .size(38.dp)
                                .clip(CircleShape)
                                .clickable { onVoice() },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Outlined.Mic,
                                contentDescription = "语音输入",
                                tint = TextSub,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                    // 模型 / 思考不再套背景胶囊：直接是「文字 + ▾」，
                    // 融进输入框这一行，视觉上属于输入区而不是三个独立控件。
                    if (modelLabel != null && onShowModelPick != null) {
                        // 间距 4→6：模型离加号太近，拉开一点
                        Spacer(Modifier.width(6.dp))
                        ParamText(
                            modelLabel,
                            Modifier.widthIn(max = 140.dp).padding(top = 2.dp),
                            onClick = onShowModelPick,
                        )
                    }
                    if (thinkLabel != null && onShowThinkPick != null) {
                        Spacer(Modifier.width(16.dp))
                        ParamText(thinkLabel, Modifier.padding(top = 2.dp), onClick = onShowThinkPick)
                    }
                    Spacer(Modifier.weight(1f))
                    /*
                     * 发送键 + 发送语义菜单。
                     *
                     * 这里原来有两套入口：底行一个「中断并发送 ▾」chip，以及长按发送键循环切换。
                     * 两个都是毛病：chip 一出现就把发送键挤窄（用户原话「长一点发送按钮都挤压没了」）；
                     * 长按循环是盲的——看不到另外两个选项，也不知道按到第几下。
                     * 现在统一成「长按发送键 → 弹出三项直选」，底行不再出现任何模式文字，
                     * 加号 / 模型 / 思考 / 发送 四样东西的宽度固定不变。
                     */
                    Box {
                        Surface(
                            shape = CircleShape,
                            color = when {
                                showStop -> Accent
                                enabled -> Accent
                                else -> Color.Transparent
                            },
                            modifier = Modifier
                                .padding(end = 5.dp)
                                /*
                                 * 向上提 4dp（用户确认的位置）。
                                 * 用 offset 而不是 padding：offset 只改绘制位置、不参与测量，
                                 * 行高和各元素间距一个都不动；换成 padding(bottom) 会把
                                 * 自身撑高、连带整行重新居中，等于又把别的元素推下去。
                                 */
                                .offset(y = (-2).dp)
                                // 用户要求「等比缩小一点」：发送态与结束态共用这一个圆，
                                // 所以直径一改两个状态一起缩；里面的箭头 / 方块按同比例跟着缩
                                // （40→34 是 0.85 倍：箭头 20→17、方块 13→11、圆角 3→2.5）。
                                .size(34.dp)
                                .clip(CircleShape)
                                /*
                                 * 长按 → 开菜单直选发送语义（插话 / 排队 / 中断并发送）。
                                 *
                                 * 三条守则：
                                 *  1) 停止态（showStop）下长按不做事 —— 那会儿按钮语义是「停止」，
                                 *     长按它去改发送模式只会误触。
                                 *  2) enabled 只在 onClick 里判空：长按必须随时可用，
                                 *     否则「先选好模式再打字」这个顺序做不了。
                                 *  3) 没有可切换的目标（onSendModeChange == null）时不开菜单。
                                 */
                                .combinedClickable(
                                    enabled = enabled || showStop || onSendModeChange != null,
                                    onClick = {
                                        if (showStop) onCancel?.invoke() else {
                                            // 发送时把当前本地文本一起交出去：不依赖回写是否已落到 AppState
                                            val t = text
                                            text = ""
                                            onSend(t)
                                        }
                                    },
                                    onLongClick = {
                                        if (!showStop && onSendModeChange != null) sendMenuOpen = true
                                    },
                                ),
                        ) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                if (showStop) {
                                    // 停止：实心方块，形状上和「发送↑」一眼能分开
                                    Box(
                                        Modifier
                                            .size(11.dp)
                                            .background(Color.White, RoundedCornerShape(2.5.dp))
                                    )
                                } else {
                                    Icon(
                                        Icons.Filled.ArrowUpward,
                                        contentDescription = "发送",
                                        tint = if (enabled) Color.White else TextDim,
                                        modifier = Modifier.size(17.dp),
                                    )
                                }
                            }
                        }

                        if (onSendModeChange != null) {
                            /*
                             * 三项直选菜单。高度预算（用户要求「不能太高」）：
                             * 每项 40dp（默认 48dp 靠 height 压掉）+ 菜单自带上下各 8dp
                             * = 136dp，约 17% 屏；空闲时多一行灰字说明 +约 26dp。
                             * 不再加第二行说明——三项的 label 本身自解释。
                             *
                             * 【focusable 必须显式给 false —— 别改回默认】
                             * M3 的默认 MenuProperties 是 focusable=true（反编译
                             * material3 1.3.2 的 AndroidMenu_androidKt 确认）。
                             * 弹窗一抢焦点，输入框就丢 IME 连接 → 系统收键盘 →
                             * ChatScreen 的 keyboardOpen 变 false → 输入框从 compact
                             * 复位、QuickBar 又冒出来，整块布局跳一下；而且菜单收起后
                             * 得再点一次输入框才能继续打字。用户实测反馈的
                             * 「长按发送键键盘会收回」就是这条。
                             *
                             * focusable=false 之后菜单拿不到焦点，返回键没人接 ——
                             * 所以补一个 BackHandler（见函数体开头），否则按返回键
                             * 会直接退到别处而不是关菜单。
                             */
                            DropdownMenu(
                                expanded = sendMenuOpen,
                                onDismissRequest = { sendMenuOpen = false },
                                containerColor = Card,
                                shape = CardShape,
                                properties = PopupProperties(
                                    focusable = false,
                                    dismissOnBackPress = false,
                                    dismissOnClickOutside = true,
                                ),
                            ) {
                                dev.jishu.agent.core.SendMode.entries.forEach { m ->
                                    val cur = m == sendMode
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                m.label,
                                                color = if (cur) AccentDeep else TextMain,
                                                fontSize = 14.sp,
                                                fontWeight = if (cur) FontWeight.Medium else FontWeight.Normal,
                                            )
                                        },
                                        trailingIcon = if (cur) {
                                            {
                                                Icon(
                                                    Icons.Filled.Check,
                                                    contentDescription = "当前",
                                                    tint = AccentDeep,
                                                    modifier = Modifier.size(17.dp),
                                                )
                                            }
                                        } else null,
                                        onClick = {
                                            sendMenuOpen = false
                                            onSendModeChange(m)
                                        },
                                        contentPadding = PaddingValues(horizontal = 14.dp),
                                        modifier = Modifier.height(40.dp),
                                    )
                                }
                                // 空闲时三态等价（AppState.send 的两个分支都带 turn.busy），
                                // 不说一句的话用户会以为「选了没生效」。
                                if (onCancel == null) {
                                    Text(
                                        "机枢在忙时这三种才有区别",
                                        color = TextDim,
                                        fontSize = 11.sp,
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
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

/** 胶囊内部的无边框多行输入：背景透明，让外层白色胶囊成为唯一的视觉容器。 */
@Composable
private fun BasicTextFieldLike(
    value: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    BasicTextField(
        value = value,
        onValueChange = onChange,
        modifier = modifier,
        textStyle = TextStyle(fontSize = 14.5.sp, color = TextMain),
        cursorBrush = SolidColor(Accent),
        maxLines = 5,
        decorationBox = { inner ->
            /*
             * 这里绝对不能用 Modifier.fillMaxSize()。
             *
             * 1303 踩过的坑：给它 fillMaxSize 后，Box 会吃下父级给的**最大高度**
             * （输入区在 Column 里是非权重子项，拿到的是整屏剩余高度），
             * 输入框当场被撑成整屏大白块。decorationBox 只该按内容高度走。
             * 垂直居中本来就成立：外层 heightIn(min=44) 把最小高度约束传下来，
             * Box 会 respect 这个最小约束并按 CenterStart 居中内容。
             */
            Box(contentAlignment = Alignment.CenterStart) {
                if (value.isEmpty()) {
                    Text(
                        "让机枢做事，或贴一张图和文件",
                        color = TextDim,
                        fontSize = 14.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                inner()
            }
        },
    )
}

/** 输入框上方的快捷指令条：点一下把预设文本填进输入框，不发送。 */
@Composable
internal fun QuickBar(quicks: List<QuickCommand>, onPick: (QuickCommand) -> Unit) {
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
                modifier = Modifier.clip(RoundedCornerShape(999.dp)).clickable { onPick(q) },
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
internal fun BalanceTag(state: AppState) {
    if (!state.balanceState.balanceSupported()) return
    val b = state.balanceState.balance
    val text = when {
        b != null -> b.display()
        state.balanceState.balanceLoading -> "\u2026"
        else -> return
    }
    Text(
        text,
        color = if (b != null && b.available) TextSub else Warn,
        fontSize = 13.sp,
        fontWeight = FontWeight.Medium,
        // 绝不折行：副标题空间紧张时先截副标题文字，余额这个完整单位不能被拆成两行
        maxLines = 1,
        softWrap = false,
    )
}

/**
 * 本会话用量明细：点副标题上的 token 数字打开。
 *
 * 为什么要这个弹窗：副标题行放不下成本与细分（见 [SessionUsageTag] 注释里的宽度核算），
 * 但「这个会话花了多少、缓存省了多少」是用户真会看的信息。
 * 收进弹窗后，主界面只留一个数字，信息一条不丢。
 */
@Composable
internal fun UsageDetailDialog(state: AppState, onDismiss: () -> Unit) {
    val u = state.sessionUsage
    val cost = state.sessionCost()
    val prof = state.effectiveProfile()
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Card,
        shape = CardShape,
        title = { Text("本会话用量", color = TextMain, fontSize = 17.sp, fontWeight = FontWeight.SemiBold) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    JStat(formatTokens(u.totalTokens), "合计 token", Modifier.weight(1f))
                    JStat(u.requests.toString(), "请求数", Modifier.weight(1f))
                }
                Spacer(Modifier.height(10.dp))
                JInfoRow("输入", "${u.promptTokens} tokens")
                JInfoRow("输出", "${u.completionTokens} tokens")
                JInfoRow(
                    "输入缓存命中",
                    if (u.cacheHitRate < 0) "暂无数据（端点未返回缓存字段）"
                    else "${u.cacheHitRate}% · 命中 ${u.cachedTokens} / ${u.promptTokens} tokens",
                )
                // 成本只在档案填了单价时才有意义：没填就说明怎么算，而不是显示 ¥0
                JInfoRow(
                    "估算成本",
                    if (cost != null) {
                        formatCost(cost) + "（按「${prof.name}」单价：输入 " +
                            trimNum(prof.priceIn) + " 元/百万，输出 " + trimNum(prof.priceOut) + " 元/百万）"
                    } else {
                        "未填单价，算不出成本。可在「设置 → 模型档案」里为该档案填输入/输出单价"
                    },
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("关闭", color = AccentDeep, fontSize = 13.sp)
            }
        },
    )
}

/** 单价的回显写法：去掉无意义的尾零（2.0 → "2"）。弹窗里复用，与设置页同一口径。 */
private fun trimNum(v: Double): String =
    if (v <= 0) "0" else if (v % 1.0 == 0.0) v.toLong().toString() else v.toString()

/**
 * 副标题行上的「本会话用量」标签：只显示 token 数（`12.8k`），点开看明细。
 *
 * 为什么不在这里显示成本：副标题行已经被 7 个片段占满——角色名 + 轮次 + 分支 + 未提交标记
 * + 间隔 + 余额 + 用量，最宽情形（分支会话 + 余额 + 成本）实测约 386dp，
 * 而可用宽度只有 328dp，Ellipsis 会把尾部裁掉，被裁的正是余额和用量。
 * 而余额与成本又都是「钱」，挨在一起重复感最强。成本还依赖用户手填单价，多数人看不到却占最宽。
 *
 * 所以：副标题只留「状态 + 一个数字」，成本与细分（输入/输出/缓存/请求数）进点开的明细
 * （见 [UsageDetailDialog]）。信息一条不丢，行宽从 386dp 降到约 300dp。
 *
 * 三档：
 *  - 会话还没花过 token → 整个不渲染，不占位置不留空档
 *  - 有消耗 → 显示 token，可点
 */
@Composable
internal fun SessionUsageTag(state: AppState, onClick: () -> Unit) {
    val u = state.sessionUsage
    if (u.isEmpty) return
    Text(
        formatTokens(u.totalTokens),
        // 比余额轻一档（Normal + TextDim，余额是 Medium + TextSub）：
        // 同样是 Medium 时纯数字比带「¥」的金额视觉上重得多，放一起像两种字。
        // 让余额当锚点、token 做附注，扫读时先看到「还剩多少钱」再看「用了多少」。
        color = TextDim,
        fontSize = 13.sp,
        fontWeight = FontWeight.Normal,
        // 绝不折行：「92.05M」这类数字被挤窄时若允许折行会变成两行数字，把副标题行撑高
        maxLines = 1,
        softWrap = false,
        // 可点：这里只放得下一个数字，细分与成本得有个去处
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .clickable { onClick() }
            .padding(horizontal = 3.dp, vertical = 2.dp),
    )
}

/**
 * 待引用摘录卡：左侧一条主色竖线 + 「引用」小标记 + 摘录正文。
 *
 * 为什么限 3 行：摘录可能很长（整段回答），全展开会把输入框顶到屏幕中间；
 * 3 行足够认出是哪一段，真要看全文点气泡本身就行。
 * 为什么不用气泡样式：它还不是消息，本质是「带在身上的一个片段」，
 * 做成缩进引用条的视觉更符合 IM 的既有心智（Slack/微信引用都长这样）。
 */
@Composable
private fun QuoteChip(q: Quote, onRemove: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 8.dp, top = 2.dp, bottom = 2.dp),
        verticalAlignment = Alignment.Top,
    ) {
        // 竖线：用画的主色细条，不用 border，避免四边都描上
        Box(
            Modifier
                .padding(top = 2.dp, bottom = 2.dp)
                .width(3.dp)
                .height(34.dp)
                .background(Accent, RoundedCornerShape(2.dp))
        )
        Column(Modifier.weight(1f).padding(start = 8.dp)) {
            Text(
                "引用" + if (q.fromUser) " · 你的提问" else " · 我的回答",
                color = AccentDeep,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.Medium,
            )
            Text(
                q.text,
                color = TextSub,
                fontSize = 11.5.sp,
                lineHeight = 15.sp,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 1.dp),
            )
        }
        Box(
            Modifier
                .clickable { onRemove() }
                .padding(horizontal = 6.dp, vertical = 4.dp)
                .align(Alignment.Top),
        ) {
            Icon(Icons.Filled.Close, "取消引用", tint = TextDim, modifier = Modifier.size(13.dp))
        }
    }
}

@Composable
internal fun AttachChip(a: Attachment, onRemove: () -> Unit, onPreview: (() -> Unit) = {}) {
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
                        fontSize = 11.sp,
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
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        Surface(
            shape = CircleShape,
            color = Color(0xB3000000),
            modifier = Modifier.align(Alignment.TopEnd).size(19.dp).clip(CircleShape).clickable { onRemove() },
        ) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Close, "移除", tint = Color.White, modifier = Modifier.size(11.dp))
            }
        }
    }
}

/**
 * 附件来源选择：拍照 / 相册 / 文件。每项都写清楚「会发生什么」，
 * 避免用户不知道图片会被压缩、也不知道文件是怎么给模型的。
 */
@Composable
internal fun AttachmentDialog(
    onDismiss: () -> Unit,
    onPickImages: () -> Unit,
    onPickFiles: () -> Unit,
    onTakePhoto: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Card,
        shape = CardShape,
        title = {
            Text("添加内容", color = TextMain, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        },
        text = {
            Column {
                AttachOption(
                    icon = Icons.Outlined.PhotoCamera,
                    title = "拍照",
                    desc = "调系统相机拍一张，回来进输入框：可以补文字再发，也可以直接发图",
                    onClick = onTakePhoto,
                )
                Spacer(Modifier.height(10.dp))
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
                Spacer(Modifier.height(10.dp))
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
internal fun AttachOption(
    icon: ImageVector,
    title: String,
    desc: String,
    onClick: () -> Unit,
) {
    Surface(
        color = CardAlt,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable { onClick() },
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

/* ---------------- 加载骨架 ---------------- */

/** 待发队列里的一条：点文字取回输入框继续编辑，点 × 移除。 */
@Composable
internal fun PendingChip(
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
                fontSize = 13.sp,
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

