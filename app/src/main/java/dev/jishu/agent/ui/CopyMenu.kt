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
import kotlinx.coroutines.launch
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

/** 一个文本块的根坐标与排版结果：判断长按是否真的落在文字上。 */
internal class TextHitTarget {
    var rootPos: Offset = Offset.Zero
    var layout: androidx.compose.ui.text.TextLayoutResult? = null

    fun contains(root: Offset, slop: Float): Boolean {
        val l = layout ?: return false
        if (l.layoutInput.text.text.isEmpty()) return false
        val x = root.x - rootPos.x
        val y = root.y - rootPos.y
        if (x < -slop || y < -slop || x > l.size.width + slop || y > l.size.height + slop) {
            return false
        }
        val clampedY = y.coerceIn(0f, (l.size.height - 1).coerceAtLeast(0).toFloat())
        val line = l.getLineForVerticalPosition(clampedY)
        val top = l.getLineTop(line)
        val bottom = l.getLineBottom(line)
        val left = l.getLineLeft(line)
        val right = l.getLineRight(line)
        return y >= top - slop && y <= bottom + slop &&
            x >= left - slop && x <= right + slop
    }
}

/** 一个 CopyLongPressBox 里所有文本块的命中表。 */
internal class TextHitRegistry {
    private val targets = ArrayList<TextHitTarget>()
    fun add(t: TextHitTarget) { targets.add(t) }
    fun remove(t: TextHitTarget) { targets.remove(t) }
    fun hit(root: Offset, slop: Float): Boolean = targets.any { it.contains(root, slop) }
}

val LocalTextHitRegistry = compositionLocalOf<TextHitRegistry?> { null }

/** 文本块登记进所在气泡的命中表；配合 Modifier.textHitTarget + Text.onTextLayout 使用。 */
@Composable
internal fun rememberTextHitTarget(): TextHitTarget? {
    val reg = LocalTextHitRegistry.current ?: return null
    val target = remember { TextHitTarget() }
    DisposableEffect(reg, target) {
        reg.add(target)
        onDispose { reg.remove(target) }
    }
    return target
}

/** 把文本块的根坐标写进 target（不在长按气泡里的 MdText 是空操作）。 */
internal fun Modifier.textHitTarget(t: TextHitTarget?): Modifier =
    if (t == null) this else this.onGloballyPositioned { t.rootPos = it.positionInRoot() }

/**
 * 可选中的消息容器（长按 → 原地字符级选中 → 系统自带工具条）。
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

    // 清选区用的重建计数：+1 → key 变 → 整棵 SelectionContainer 重建 → 选区与高亮归零。
    // 只在「长按落在文字之外的空白」时用：系统选区手势在这种位置也会就近选一个词并弹
    // 系统工具条（用户报的「稍微长按空白就冒复制条」就是它），这里把它清掉。
    var resetTick by remember { mutableStateOf(0) }
    // 组件在根布局里的位置：判定长按落点是否压在本条文字上要用根坐标
    val winPos = remember { mutableStateOf(Offset.Zero) }
    // 本气泡内所有文本块的布局登记处（由文本块用 rememberTextHitTarget 登记）
    val hits = remember { TextHitRegistry() }
    // 键盘开着才禁焦点（保键盘）；键盘没开就没东西可收，让它拿焦点换回原生拖动手柄
    val kbOpen = LocalKeyboardOpen.current
    // 系统自带的文字工具条（复制 / 全选 / 朗读 / 搜索…）：长按落空时把它收掉
    val toolbar = LocalTextToolbar.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()

    CompositionLocalProvider(
        LocalTextSelectionColors provides colors,
        // 文本块登记自己的 Layout + 行范围，供长按落点判定「是不是按在字上」
        LocalTextHitRegistry provides hits,
    ) {
        key(resetTick) {
            SelectionContainer(
                modifier = modifier
                    .onGloballyPositioned {
                        winPos.value = it.positionInRoot()
                    }
                    // 拦住焦点引发的滚动：不然拿焦点（键盘没开时）会让列表跳一下
                    .bringIntoViewResponder(SwallowBringIntoView)
                    // 键盘开着时不许抢焦点（抢了键盘就收）；键盘没开时让它拿焦点，
                    // 才画得出原生拖动手柄；系统工具条与选区状态不依赖焦点
                    .focusProperties { canFocus = !kbOpen }
                    // 只做一件事：长按超时后看落点是不是真的在文字上。
                    //  - 在字上：什么都不做，交给 SelectionContainer 原生选区 + 系统工具条；
                    //  - 在空白：系统手势也会「就近选一个词」并弹工具条，这里把它清掉。
                    // pass = Initial 且不消费事件，不影响下游选词手势。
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
                            // 超时 = 手指没抬也没划走 → 长按成立
                            if (held == null) {
                                val p = winPos.value
                                val rootPoint = Offset(
                                    p.x + down.position.x,
                                    p.y + down.position.y,
                                )
                                // 落点离任何一行文字的左右边界超过 6dp 就算落在空白
                                if (!hits.hit(rootPoint, 6.dp.toPx())) {
                                    // 等系统选区 / 工具条起来再清，避免清早了它后脚又弹出来
                                    scope.launch {
                                        kotlinx.coroutines.delay(40)
                                        resetTick++
                                        toolbar.hide()
                                        kotlinx.coroutines.delay(120)
                                        toolbar.hide()
                                    }
                                }
                            }
                        }
                    },
            ) {
                content()
            }
        }
    }
}
