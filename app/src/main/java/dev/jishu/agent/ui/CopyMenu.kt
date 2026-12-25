package dev.jishu.agent.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.relocation.BringIntoViewResponder
import androidx.compose.foundation.relocation.bringIntoViewResponder
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.platform.TextToolbar
import androidx.compose.ui.platform.TextToolbarStatus
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt

/**
 * 一次长按复制请求：哪条消息、复制什么、触点在哪（窗口坐标，用来定位浮动菜单）。
 */
data class CopyTarget(
    val index: Int,
    val text: String,
    val anchor: IntOffset,
    /** 消息在窗口里的矩形，用来把可选中文本"就位"覆盖在原气泡上 */
    val rect: Rect = Rect.Zero,
    /** 用户气泡（绿底白字）和助手气泡（白底深字）配色不同 */
    val user: Boolean = false,
)

/**
 * 一条待引用的摘录。
 *
 * 为什么只用一条、不做列表：输入框上方是条窄带，堆两条以上就会把输入区顶得很高；
 * 而且「引用」在对话场景里基本是单焦点——用户在针对某一句话追问。
 * 再点一次「引用」就直接替换，语义比追加清楚，也不会留下忘记删的旧摘录。
 */
data class Quote(
    /** 摘录正文（用户实际选中的那段，已去首尾空白） */
    val text: String,
    /** 摘录来自谁的发言，拼进消息时标在引用块末尾，模型能分清是用户说的还是自己说的 */
    val fromUser: Boolean,
) {
    /** 拼进消息正文的引用块：Markdown 引用语法，模型和渲染器都认。 */
    fun render(): String {
        val who = if (fromUser) "引自你之前的提问" else "引自你自己的回答"
        // 多行摘录逐行加 "> "，否则折行后只有第一行属于引用块
        val body = text.trim().lines().joinToString("\n") { "> $it" }
        return "$body\n> —— $who"
    }
}

/**
 * 沉默的系统文本工具条。
 *
 * SelectionContainer 选完字会调 LocalTextToolbar.showMenu()，默认实现是借系统
 * ActionMode 弹一个 PopupWindow（「复制 / 全选」那个白盒子）。它有三个毛病：
 * 位置由系统按选区矩形算，靠屏幕右边时会被裁掉；每个气泡各持一份 SelectionManager，
 * 旧的不收就一直叠着；它自己吃掉返回键后选区还留在屏上，再按一次返回直接退出 App。
 *
 * 这里做成完全静默：不再借系统 ActionMode，工具条改由页面层自绘（位置自算 + 可钳制）。
 *
 * 为什么不再从 showMenu 里抓 onCopyRequested：那个回调只在 SelectionManager
 * 持有焦点时才会被调（updateSelectionToolbar 第一件事就是查 hasFocus），
 * 而我们要保键盘就必须禁焦点 —— 键盘开着时永远抓不到；更糟的是所有气泡共用一个
 * 槽位，会去调用上一个（可能已销毁的）气泡残留的旧选区，表现就是「点了复制没反应」。
 * 现在改由 [SelectionBridge] 直接读 registrar 里的 subselections，与焦点无关。
 */
private object SilentTextToolbar : TextToolbar {
    override val status: TextToolbarStatus get() = TextToolbarStatus.Hidden
    override fun hide() {}
    override fun showMenu(
        rect: Rect,
        onCopyRequested: (() -> Unit)?,
        onPasteRequested: (() -> Unit)?,
        onCutRequested: (() -> Unit)?,
        onSelectAllRequested: (() -> Unit)?,
    ) {}
}

/**
 * 让「滚进视口」的滚动距离恒为 0。
 *
 * 选区容器拿到焦点时，Compose 会沿祖先链发 bringIntoView 请求，消息列表那个
 * LazyColumn 收到后自己滚一段 —— 表现就是「没键盘时长按，页面会跳一下，
 * 有时往上有时往下」（往上还是往下取决于气泡此刻在视口里偏上还是偏下）。
 *
 * 之前试过在气泡层挂空 responder 来拦，仍然会跳（请求还是穿透到了列表）。
 * 这里改成从滚动源头掐死：LazyColumn 的 ContentInViewNode 在计算滚动距离时会读
 * LocalBringIntoViewSpec，把这个 spec 换成恒定 0，任何 bringIntoView 都滚不动。
 * 由 ChatScreen 在整个对话页提供。
 */
@OptIn(ExperimentalFoundationApi::class)
internal object NoScrollIntoSight : androidx.compose.foundation.gestures.BringIntoViewSpec {
    override fun calculateScrollDistance(
        proposedScrollDistance: Float,
        parentPosition: Float,
        childPosition: Float,
    ): Float = 0f
}

/** 当前有没有气泡处在「已选中」态（由页面层 copyTarget 驱动）。关掉时用来清选区。 */
val LocalCopySelectionActive = compositionLocalOf { false }

/**
 * 吞掉焦点带出来的「把我滚进视口」请求。
 *
 * 键盘没开时选区容器会拿焦点（为的是原生拖动手柄）。焦点一进来，Compose 就会沿着
 * 祖先链发 bringIntoView 请求，消息列表那个 LazyColumn 收到后自己滚一段 ——
 * 表现就是「没键盘时长按，页面会跳一下，有时往上有时往下」（往上跳还是往下跳
 * 取决于气泡此刻在视口里偏上还是偏下）。
 *
 * 这里挂一个空 responder 把它拦在气泡这一层：焦点照拿（手柄照出），但一像素都不滚。
 */
@Suppress("DEPRECATION")
object SwallowBringIntoView : BringIntoViewResponder {
    override fun calculateRectForParent(rect: Rect): Rect = rect
    override suspend fun bringChildIntoView(localRect: () -> Rect?) {
        // 故意什么都不做
    }
}

/**
 * 软键盘现在是否弹着。
 *
 * 用来决定选区容器「能不能抢焦点」，因为这两件事互斥：
 *  - 抢到焦点（hasFocus=true）→ SelectionContainer 才画拖动手柄、手柄才能拖，
 *    但输入框会失焦 → stopInput → 键盘收起；
 *  - 不抢焦点（canFocus=false）→ 键盘留住，但手柄不画（只能整段复制/选择文字面板）。
 * 所以按键盘状态切换：键盘没开时没东西可收，放心让它拿焦点，换回原生的手柄与拖动；
 * 键盘开着时才禁用焦点，保键盘。这个状态由 ChatScreen 从 shell.keyboardOpen 提供。
 */
val LocalKeyboardOpen = compositionLocalOf { false }

/**
 * 可选中的消息容器（长按 → 原地字符级选中 → 页面层自绘浮条）。
 *
 * 三处关键设计，都是被实测的坑逼出来的（Compose 1.8.3）：
 *
 * 1. **`focusProperties { canFocus = false }`**：SelectionManager 在长按选词、
 *    全选时都会调 `focusRequester.requestFocus()` 抢输入框焦点，焦点一走
 *    `TextInputService.stopInput()` → `hideSoftInput`，键盘当场收起（升到 1.8.3
 *    也照样，bytecode 里仍是 `requestFocus-3ESFkO8$default`）。把焦点能力关掉，
 *    选区照建（startSelection 不查 hasFocus），键盘不动。
 * 2. **屏蔽系统工具条**（见上 SilentTextToolbar），工具条交给页面层。
 * 3. **关闭用 `key(resetTick)` 重建**：SelectionManager 的 onRelease 才会清
 *    subselections（高亮），而它只在失焦时才被调 —— 我们把焦点关了，就得靠
 *    丢弃整棵 SelectionContainer 来清高亮。只置 selection = null 清不掉。
 *
 * 另外：不用 keyword 做 key。流式输出时文本每 40ms 变一次，key 一变整棵子树
 * 被重建，用户正选着的字会瞬间消失。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun CopyLongPressBox(
    /** 调用方用来标识「这是哪条消息」（不参与 key，仅保留语义） */
    keyword: Any?,
    /** 兼容旧调用点，现在不再使用（选区由 SelectionContainer 管） */
    selected: Boolean = false,
    /** 兼容旧调用点，现在不再使用 */
    borderColor: Color = Color.Transparent,
    /** 兼容旧调用点，现在不再使用 */
    shape: Shape = RoundedCornerShape(0.dp),
    /** 选区建立时回调：给页面层的浮条一个锚点（气泡上沿中点 + 气泡矩形） */
    onLongPress: (IntOffset, Rect) -> Unit = { _, _ -> },
    /** 兼容旧调用点，现在不再使用 */
    onBounds: ((Rect) -> Unit)? = null,
    /** 深色底（用户气泡）上用白色高亮，浅色底上用主色 */
    onLight: Boolean = false,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    // 高亮配色：浅色底（助手气泡）用主色，深色底（用户气泡绿底白字）用半透明白，
    // 默认蓝在绿底上看不清。
    //
    // Accent 是 @Composable getter，必须先取到局部再进 remember 的普通 lambda——
    // 直接在 remember {} 里读会编译报「@Composable invocations can only happen…」。
    // 同时把它作为 remember 的一个 key：换主题时主色变了，配色要跟着重算。
    val accent = Accent
    val colors = remember(onLight, accent) {
        if (onLight) {
            TextSelectionColors(
                handleColor = Color.White,
                backgroundColor = Color.White.copy(alpha = 0.30f),
            )
        } else {
            TextSelectionColors(
                handleColor = accent,
                backgroundColor = accent.copy(alpha = 0.28f),
            )
        }
    }

    // 清选区用的重建计数：+1 → key 变 → 整棵 SelectionContainer 重建 → 高亮归零
    var resetTick by remember { mutableStateOf(0) }
    // 组件在根布局里的位置与矩形：长按回调要的是根坐标，触点要给浮条定位
    val winPos = remember { mutableStateOf(Offset.Zero) }
    val bounds = remember { mutableStateOf(Rect.Zero) }
    val active = LocalCopySelectionActive.current
    // 键盘开着才禁焦点（保键盘）；键盘没开就没东西可收，让它拿焦点换回原生拖动手柄
    val kbOpen = LocalKeyboardOpen.current
    val cb by rememberUpdatedState(onLongPress)
    // 由「选中」转「关掉」时才清：初次组合 active 也是 false，别白重建一次
    var wasActive by remember { mutableStateOf(active) }
    // 本气泡自己的 registrar。**不能**在组合期就登记到 SelectionBridge 的全局槽位——
    // 每个气泡组合时都会写一次，最后组合的（列表尾部那条）会把前面全盖掉，
    // 于是长按中间那条永远读到空选区，「复制 / 全选 / 引用」全部退化成整条复制。
    // 改成：组合期只记到自己这个字段，等**长按真的发生**时才登记到全局。
    val myRegistrar = remember { mutableStateOf<Any?>(null) }

    // 页面层把浮条关掉（返回键 / 点空白 / 复制完成）后，这里跟着清高亮
    LaunchedEffect(active) {
        if (wasActive && !active) resetTick++
        wasActive = active
    }

    CompositionLocalProvider(
        LocalTextSelectionColors provides colors,
        // 系统 ActionMode 工具条彻底静默，改由页面层自绘浮条（位置自算 + 可钳制）
        LocalTextToolbar provides SilentTextToolbar,
    ) {
        key(resetTick) {
            SelectionContainer(
                modifier = modifier
                    .onGloballyPositioned {
                        winPos.value = it.positionInRoot()
                        bounds.value = it.boundsInRoot()
                    }
                    // 拦住焦点引发的滚动：不然拿焦点（键盘没开时）会让列表跳一下
                    .bringIntoViewResponder(SwallowBringIntoView)
                    // 键盘开着时不许抢焦点（抢了键盘就收）；键盘没开时让它拿焦点，
                    // 才画得出原生拖动手柄。复制/全选不再依赖焦点——走 SelectionBridge 直读 registrar
                    .focusProperties { canFocus = !kbOpen }
                    // 自己再做一层「不消费事件」的长按检测，只为了拿触点坐标去定位浮条
                    // 并通知页面层；选区本身仍由 SelectionContainer 原生手势建
                    // （pass = Initial 且全程不 consume，下游的选词手势照常收到）
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown(
                                requireUnconsumed = false,
                                pass = PointerEventPass.Initial,
                            )
                            val held = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                                var cancelled = false
                                while (!cancelled) {
                                    val ev = awaitPointerEvent(PointerEventPass.Initial)
                                    val ch = ev.changes.firstOrNull { it.id == down.id }
                                    if (ch == null || !ch.pressed) {
                                        cancelled = true
                                    } else if ((ch.position - down.position).getDistance() >
                                        viewConfiguration.touchSlop
                                    ) {
                                        cancelled = true
                                    }
                                }
                            }
                            // 超时 = 手指没抬也没划走 → 判定长按成立
                            if (held == null) {
                                // 先把这个气泡的 registrar 登记到全局槽位，再通知页面层弹浮条：
                                // 之后浮条上的「复制 / 全选 / 引用」都读它，不会读到别的气泡。
                                SelectionBridge.attach(myRegistrar.value)
                                val p = winPos.value
                                cb(
                                    IntOffset(
                                        (p.x + down.position.x).roundToInt(),
                                        (p.y + down.position.y).roundToInt(),
                                    ),
                                    bounds.value,
                                )
                            }
                        }
                    },
            ) {
                // LocalSelectionRegistrar 由 SelectionContainer 提供给 children，在这里读一次拿实例。
                // 但**只记到自己这个气泡的字段**，不登记全局槽位：
                // 组合期每个气泡都会执行这里，全局槽位会被最后一个覆盖。
                // 真正的登记推迟到长按发生的那一刻（见上面的 pointerInput）。
                val registrar = SelectionBridge.rememberRegistrar()
                SideEffect { myRegistrar.value = registrar }
                DisposableEffect(registrar) {
                    onDispose {
                        if (myRegistrar.value === registrar) myRegistrar.value = null
                        SelectionBridge.detach(registrar)
                    }
                }
                content()
            }
        }
    }
}

/**
 * 长按后浮在触点上方的小工具条。
 *
 * focusable=false 很关键：拿到焦点会把输入框的焦点抢走、键盘跟着收起，
 * 用户明确要求"打字时也能复制"，所以这里只做不抢焦点的浮层，
 * 点浮层以外的地方由 dismissOnClickOutside 自动收起（等于"点未选区取消"）。
 */
@Composable
fun CopyToolbar(
    anchorInRoot: Offset,
    onCopy: () -> Unit,
    onSelectAll: () -> Unit,
    onDismiss: () -> Unit,
    /** 引用选中的那段：留空则不显示这一项（个别调用点只要复制） */
    onQuote: ((String) -> Unit)? = null,
) {
    // 不用系统 Popup：Popup 走 WindowManager，长按松手的 ACTION_OUTSIDE 会把浮条刚显示就关掉，
    // 且窗口层级在不同 ROM 上表现不一致。这里直接在当前页面最上层叠一个定位浮条，
    // 取消交给外层「点空白 / 返回键」。
    var origin by remember { mutableStateOf<Offset?>(null) }
    // 容器宽度用于横向钳制：浮条不能被推到屏幕外
    var rootWidth by remember { mutableStateOf(0) }
    Box(
        Modifier
            .fillMaxSize()
            .zIndex(10f)
            // 这层是全屏的，必须自己处理「点空白收起」；无涟漪点击只用来关闭，
            // 子元素里的按钮会先消费点击，不会误触发
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { onDismiss() }
            .onGloballyPositioned {
                origin = it.positionInRoot()
                rootWidth = it.size.width
            },
        contentAlignment = Alignment.TopStart,
    ) {
        val o = origin ?: return@Box
        val d = LocalDensity.current
        val gapPx = with(d) { 52.dp.roundToPx() }
        val halfPx = with(d) { 46.dp.roundToPx() }
        val edgePx = with(d) { 10.dp.roundToPx() }
        // 横向也做双侧钳制：原来只 coerceAtLeast 左边，长按靠屏幕右侧的文字时
        // 浮条会算出超出右边界的位置，被裁掉一半或干脆跑到屏幕外（实测「浮条在边上」）。
        val toolbarPx = with(d) { 210.dp.roundToPx() }   // 浮条最大宽度（复制/选择文字/分享三项）
        val maxXf = (rootWidth.toFloat() - o.x - toolbarPx - edgePx).coerceAtLeast(edgePx.toFloat())
        val x = (anchorInRoot.x - o.x - halfPx).roundToInt().coerceIn(edgePx, maxXf.toInt())
        // 上方空间够就贴在触点上方，不够就翻到触点下方。
        // 原来只有 coerceAtLeast(edgePx) 一个钳制：长按屏幕顶部那条消息时，
        // 浮条会被硬压到贴状态栏，正好盖住被长按的那条内容。
        val aboveTop = anchorInRoot.y - o.y - gapPx
        val y = if (aboveTop >= edgePx) {
            aboveTop.roundToInt()
        } else {
            (anchorInRoot.y - o.y + with(d) { 24.dp.roundToPx() }).roundToInt()
        }
        Surface(
            modifier = Modifier
                .offset { IntOffset(x, y) }
                .onGloballyPositioned {
                    android.util.Log.d(
                        "JishuCopy",
                        "toolbar pos=" + it.positionInRoot() + " size=" + it.size +
                            " anchor=" + anchorInRoot + " origin=" + o,
                    )
                },
            color = Card,
            shape = RoundedCornerShape(12.dp),
            shadowElevation = 10.dp,
            tonalElevation = 0.dp,
        ) {
            Row(
                Modifier.height(42.dp).padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CopyAction("复制", onCopy)
                Box(Modifier.width(1.dp).height(18.dp).background(Line))
                CopyAction("全选", onSelectAll)
                if (onQuote != null) {
                    Box(Modifier.width(1.dp).height(18.dp).background(Line))
                    CopyAction("引用") {
                        // 读真实选区；读不到就别塞整条（引用整条没有意义，等于用户自己打字）
                        val sel = SelectionBridge.selectedText()
                        if (sel != null) onQuote(sel)
                    }
                }
            }
        }
    }
}

@Composable
private fun CopyAction(label: String, onClick: () -> Unit) {
    Text(
        label,
        color = AccentDeep,
        fontSize = 13.sp,
        fontWeight = FontWeight.Medium,
        modifier = Modifier
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 6.dp),
    )
}
