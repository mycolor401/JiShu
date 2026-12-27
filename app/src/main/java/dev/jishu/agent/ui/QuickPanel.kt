package dev.jishu.agent.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * 右侧面板的尺寸：与左侧会话抽屉（Material3 ModalDrawerSheet，312dp）对齐，
 * 宽度、圆角、投影、遮罩全部一致，两边的手感才像同一套东西。
 */
private val PanelWidth = 312.dp
private val PanelCorner = 16.dp

/**
 * 松手之后的落位参数：照抄 Material3 左侧抽屉（DrawerState）那一套，
 * 两边的"手感"才是同一个手感。
 * - 落位动画 TweenSpec(256ms)：左边开合都是 256ms
 * - 速度阈值 400dp/s：轻轻甩一下就够，不用非拖过半
 * - 位置阈值 0.5：拖过半算开，不过半算关
 */
private const val SettleMs = 256
private val FlingThreshold = 400.dp
private const val PositionalThreshold = 0.5f

/**
 * 面板进度的补间动画。
 *
 * 为什么单独抽出来：手势回调跑在 awaitEachGesture 里，那是 @RestrictsSuspension 作用域，
 * 里面除了作用域自己的方法以外不能调任何挂起函数（Animatable.snapTo / animateTo 都不行）。
 * 所以手势里只做「写状态」，松手后的补间交给外面的协程去做。
 */
internal suspend fun animatePanelProgress(
    progress: MutableFloatState,
    target: Float,
    durationMs: Int = SettleMs,
) {
    animate(
        initialValue = progress.floatValue,
        targetValue = target,
        animationSpec = tween(durationMs, easing = FastOutSlowInEasing),
    ) { value, _ -> progress.floatValue = value }
}

/**
 * 松手之后面板该去哪儿：先看甩的方向和速度，再看拖到了几成。
 * velocityX 是手指的横向速度（px/s，往左为负），逻辑与 Material3 的
 * anchoredDraggable 一致：速度够大就按方向走，速度不大才看位置。
 */
private fun settleTarget(progress: Float, velocityX: Float, flingPx: Float): Float =
    when {
        velocityX <= -flingPx -> 1f
        velocityX >= flingPx -> 0f
        progress >= PositionalThreshold -> 1f
        else -> 0f
    }

/** 横向拖动的记账：位移、是否越过 slop、末速度。 */
private class DragTracker {
    var dx = 0f
    var dy = 0f
    var passed = false
    /** 方向在越过 slop 的那一刻锁定：纵向滚动带点横向抖动不会被误判 */
    var horizontal = false
    var velocityX = 0f
    // 测速窗口的起点：取最近 100ms 的位移算平均速度
    private var winT = 0L
    private var winX = 0f

    fun begin(timeMillis: Long, x: Float) {
        winT = timeMillis
        winX = x
        velocityX = 0f
    }

    /** 记一帧位移。子控件消费掉的位移这里是 0，手势自然让路。 */
    fun feed(dxStep: Float, dyStep: Float, timeMillis: Long, x: Float, slop: Float) {
        dx += dxStep
        dy += dyStep
        // 末速度按 100ms 窗口算（和系统 VelocityTracker 一个思路）。
        // 不能只看相邻两帧：一次快甩往往只落在两三帧上，单帧差值会被摊薄成
        // "看起来很慢"，结果明明是甩一下却判不出速度，甩都甩不开。
        if (timeMillis - winT >= 100) {
            winT = timeMillis
            winX = x
        }
        if (timeMillis > winT) {
            velocityX = (x - winX) / (timeMillis - winT) * 1000f
        }
        if (!passed && (abs(dx) > slop || abs(dy) > slop)) {
            passed = true
            horizontal = abs(dx) > abs(dy)
        }
    }
}

/**
 * 往左拖 = 开「常用功能」面板，手感完全照着左侧抽屉来。
 *
 * 为什么自己写而不是用 ModalDrawerSheet：
 * Material3 只给了左侧抽屉，而左侧已经被会话系统占用了；
 * 右侧这块要的是「常用功能」而不是另一份会话列表，语义不同。
 *
 * 对齐的是 Material3 1.3.2 的 ModalNavigationDrawer：
 * 1. **全屏可拖**：Material3 把 anchoredDraggable 挂在整个内容上，手指落在屏幕
 *    任何位置横向拖都能把抽屉带出来；这边同样不挑起手点，不然左边"随手一滑"、
 *    右边"非得贴着边"就不是一套东西；
 * 2. **往左归面板，往右归抽屉**：往左拖时面板把位移吃掉，左抽屉不会跟着动；
 * 3. **甩一下就开**：速度阈值 400dp/s，和 Material3 的 DrawerVelocityThreshold 一样；
 * 4. **跟手**：拖动过程面板跟着手指走（progress 0→1），松手按 256ms 落位。
 *
 * 子控件优先：横向位移如果被子控件（横向滚动的快捷条等）消费了，这里收到的
 * 位移就是 0，手势自然让路——面板抢走别人的手势比抢走自己的更糟。
 */
@Composable
fun Modifier.panelSwipe(
    enabled: Boolean,
    /** 面板开合进度 0..1；手势直接写它，渲染读它 */
    progress: MutableFloatState,
    /** 补间动画用的协程域（手势作用域里不能调挂起函数，只能把活儿扔给它） */
    scope: CoroutineScope,
    /** 手指落在右缘时立刻报一声：系统的返回手势也在这一条边上触发，得靠它区分左右 */
    onEdgeDown: () -> Unit = {},
    onOpened: () -> Unit,
    onClosed: () -> Unit,
): Modifier {
    if (!enabled) return this
    val edgeDown by rememberUpdatedState(onEdgeDown)
    val opened by rememberUpdatedState(onOpened)
    val closed by rememberUpdatedState(onClosed)
    return this.pointerInput(enabled) {
        val panelPx = PanelWidth.toPx()
        val slop = viewConfiguration.touchSlop
        val flingPx = FlingThreshold.toPx()
        val edgeBandPx = 140.dp.toPx()
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            // 落指就报：系统的返回手势在手指只移动几像素时就会发出来，
            // 比面板的展开判定早得多，等判定再报就来不及了
            if (size.width - down.position.x <= edgeBandPx) edgeDown()
            val start = progress.floatValue
            val tracker = DragTracker().apply { begin(down.uptimeMillis, down.position.x) }
            var ours = false
            while (true) {
                val event = awaitPointerEvent()
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                tracker.feed(
                    change.positionChange().x,
                    change.positionChange().y,
                    change.uptimeMillis,
                    change.position.x,
                    slop,
                )
                if (tracker.passed && !ours && tracker.horizontal) {
                    // 只有"往左"是面板的事；往右留给左侧抽屉（全屏可拖的那个）
                    if (tracker.dx < 0f) ours = true
                }
                if (ours) {
                    progress.floatValue = (start - tracker.dx / panelPx).coerceIn(0f, 1f)
                    // 吃掉位移：左抽屉的 anchoredDraggable 挂在更外层，
                    // 不吃的话同一次滑动会把两边一起带出来
                    change.consume()
                }
                if (!change.pressed) break
            }
            if (ours) {
                val target = settleTarget(progress.floatValue, tracker.velocityX, flingPx)
                scope.launch { animatePanelProgress(progress, target, SettleMs) }
                if (target > 0.5f) opened() else closed()
            }
        }
    }
}

/**
 * 右侧「常用功能」面板：用户自己在管理中心挑好的一组功能。
 *
 * 左侧抽屉管「有哪些会话」，右侧这块管「现在最常用的几件事」，两件事不混在一张列表里。
 * 面板里不塞会话相关的入口——左侧已经有了，重复两份只会让人不知道该点哪个。
 *
 * 渲染全部由 progress（0..1）驱动：0 = 完全收在屏幕外，1 = 完全展开，
 * 中间值 = 手指拖到一半。遮罩的浓度和面板的位移都跟着它走。
 */
@Composable
fun QuickPanel(
    state: AppState,
    progress: MutableFloatState,
    scope: CoroutineScope,
    onClose: () -> Unit,
    /** 拖拽关掉时用：动画手势里已经接管，这里只报状态 */
    onClosed: () -> Unit = {},
    onInvoke: (FeatureAction) -> Unit,
) {
    val p = progress.floatValue
    if (p <= 0f) return
    // Prefs 不是 State：面板每次打开都是重新组合，这里读一次就是最新的
    val favs = state.prefs.favoriteFeatures
    val rows = favs.mapNotNull { f -> FeatureCatalog.byId(f.id)?.let { it to f } }
    val panelPx = with(LocalDensity.current) { PanelWidth.toPx() }

    Box(Modifier.fillMaxSize()) {
        // 遮罩：浓度跟着进度，点一下关闭（和左侧抽屉的手感一致）
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.32f * p))
                .clickable(onClick = onClose),
        )
        Surface(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .width(PanelWidth)
                .fillMaxHeight()
                // 跟手：progress 0 时整块在屏幕外，1 时贴住右边缘
                .graphicsLayer { translationX = (1f - p) * panelPx }
                // 面板上向右拖 = 关闭（与左侧抽屉拖出来对称）
                .pointerInput(Unit) {
                    val panelPx = PanelWidth.toPx()
                    val slop = viewConfiguration.touchSlop
                    val flingPx = FlingThreshold.toPx()
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val start = progress.floatValue
                        val tracker = DragTracker().apply { begin(down.uptimeMillis, down.position.x) }
                        var ours = false
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            tracker.feed(
                                change.positionChange().x,
                                change.positionChange().y,
                                change.uptimeMillis,
                                change.position.x,
                                slop,
                            )
                            if (tracker.passed && !ours && tracker.horizontal) {
                                // 面板上只有"往右"是关的动作
                                if (tracker.dx > 0f) ours = true
                            }
                            if (ours) {
                                progress.floatValue = (start - tracker.dx / panelPx).coerceIn(0f, 1f)
                                change.consume()
                            }
                            if (!change.pressed) break
                        }
                        if (ours) {
                            val target = settleTarget(progress.floatValue, tracker.velocityX, flingPx)
                            // 落位动画手势里已经接管了，这里只把"已关闭"这个状态报回去
                            scope.launch { animatePanelProgress(progress, target, SettleMs) }
                            if (target <= 0.5f) onClosed()
                        }
                    }
                },
            color = Card,
            shape = RoundedCornerShape(topStart = PanelCorner, bottomStart = PanelCorner),
            // 与左侧抽屉一致：sheet 带 1dp elevation，内侧有一道投影
            shadowElevation = 1.dp,
        ) {
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp),
            ) {
                Spacer(Modifier.height(14.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "常用功能",
                        color = TextMain,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f),
                    )
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = CardAlt,
                        modifier = Modifier
                            .size(30.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .clickable(onClick = onClose),
                    ) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Icon(Icons.Outlined.Close, "关闭常用功能", tint = TextSub, modifier = Modifier.size(16.dp))
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))

                if (rows.isEmpty()) {
                    JHint("还没有收藏功能。到管理中心把常用的挑进来，右滑就能看到。")
                    Spacer(Modifier.height(8.dp))
                    JButton("去挑几个", kind = JBtn.Secondary) {
                        onInvoke(FeatureAction.OpenSettings("fav"))
                    }
                } else {
                    rows.forEach { (entry, fav) ->
                        QuickRow(
                            icon = entry.icon,
                            title = fav.label.ifBlank { entry.title },
                            subtitle = entry.subtitle,
                        ) { onInvoke(entry.action) }
                    }
                }

                JDivider()
                QuickRow(
                    icon = Icons.Outlined.Tune,
                    title = "管理收藏夹",
                    subtitle = "挑哪些功能放在这里",
                ) { onInvoke(FeatureAction.OpenSettings("fav")) }
                Spacer(Modifier.height(20.dp))
            }
        }
    }
}

/** 面板里的一行入口：图标 + 标题 + 说明 + 右箭头。 */
@Composable
private fun QuickRow(
    icon: ImageVector,
    title: String,
    subtitle: String? = null,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = AccentSoft,
            modifier = Modifier.size(32.dp),
        ) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Icon(icon, null, tint = AccentDeep, modifier = Modifier.size(17.dp))
            }
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                title,
                color = TextMain,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle != null) {
                Text(
                    subtitle,
                    color = TextDim,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 1.dp),
                )
            }
        }
        Icon(Icons.Outlined.ChevronRight, null, tint = TextDim, modifier = Modifier.size(18.dp))
    }
}
