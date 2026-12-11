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
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Code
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
        modifier = modifier.widthIn(max = 130.dp).clickable(onClick = onClick),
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
    onSend: () -> Unit,
    onPreviewImage: (String) -> Unit = {},
    /** 机枢正在跑且输入框为空时，右侧按钮变成「停止」。null 表示当前没在跑。 */
    onCancel: (() -> Unit)? = null,
) {
    val enabled = value.isNotBlank() || atts.isNotEmpty()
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

        // 单胶囊：外圈一个白色圆角容器，加号 / 输入框 / 发送都在它内部。
        // 输入框自身去掉背景与边框，融进胶囊，只剩里面的文字。
        Surface(
            // 26dp 在全高 52dp 的容器上正好是半高，看起来像颗药丸；
            // 20dp 保留圆润但不至于"太胶囊"，更接近圆角矩形的手感
            shape = RoundedCornerShape(20.dp),
            color = Card,
            shadowElevation = 2.dp,
            // 键盘弹出时（compact）底部留白从 4dp 加到 16dp：
            // 输入胶囊原来几乎贴着键盘顶沿，打字时手指容易误触到键盘工具栏；
            // 留出一指宽的空隙，视觉上也更像「悬浮在键盘上方」而不是嵌在键盘里。
            modifier = Modifier.fillMaxWidth()
                .padding(top = if (compact) 8.dp else 8.dp, bottom = if (compact) 16.dp else 8.dp),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(start = 6.dp, end = 6.dp, top = 5.dp, bottom = 5.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                Box(
                    Modifier.size(42.dp).clip(CircleShape).clickable { onAdd() },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Filled.Add,
                        contentDescription = "添加附件",
                        tint = TextSub,
                        modifier = Modifier.size(23.dp),
                    )
                }
                /*
                 * 内边距是「能给手指留出位置」的前提，不是纯装饰。
                 *
                 * 原来输入框是 weight(1f) 直接顶到两侧按钮边上，文字与「+」「发送」
                 * 之间只隔一个 0dp 的缝 —— 长文本要挪光标时，手指往行首/行尾点
                 * 很容易落在按钮上，表现就是「想换光标却误触了添加附件或发送」。
                 *
                 * 水平 12dp：大于手指接触面（～9mm）的一半，手抖也不会越界到按钮；
                 * 垂直 9dp：多行时首行不贴胶囊上沿，末行不贴下沿，光标更好点中。
                 *
                 * 不能只在外层 Row 上加 padding —— 那只是把三个元素整体往中间挤，
                 * 文字与按钮之间的相对间距不变，误触照旧。
                 */
                BasicTextFieldLike(
                    value = value,
                    onChange = onChange,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 42.dp)
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                )
                Surface(
                    shape = CircleShape,
                    color = when {
                        showStop -> Accent
                        enabled -> Accent
                        else -> Color.Transparent
                    },
                    modifier = Modifier.size(42.dp).clickable(enabled = enabled || showStop) {
                        if (showStop) onCancel?.invoke() else onSend()
                    },
                ) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        if (showStop) {
                            // 停止：实心方块，形状上和「发送↑」一眼能分开
                            Box(
                                Modifier
                                    .size(14.dp)
                                    .background(Color.White, RoundedCornerShape(3.dp))
                            )
                        } else {
                            Icon(
                                Icons.Filled.ArrowUpward,
                                contentDescription = "发送",
                                tint = if (enabled) Color.White else TextDim,
                                modifier = Modifier.size(21.dp),
                            )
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
        fontSize = 12.sp,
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
        shape = RoundedCornerShape(20.dp),
        title = { Text("本会话用量", color = TextMain, fontSize = 16.sp, fontWeight = FontWeight.SemiBold) },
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
        fontSize = 12.sp,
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

/** 待发附件的小方片：图片给缩略图，文件给类型标签。右上角的 × 单独可点。 */
@Composable
internal fun AttachChip(a: Attachment, onRemove: () -> Unit, onPreview: () -> Unit = {}) {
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

/**
 * 附件来源选择：相册 / 文件 / 工作目录 / 脚本库。每项都写清楚「会发生什么」，
 * 避免用户不知道图片会被压缩、也不知道工作目录里的文件是怎么给的。
 */
@Composable
internal fun AttachmentDialog(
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

