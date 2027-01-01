package dev.jishu.agent.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import dev.jishu.agent.core.ModelProfile
import dev.jishu.agent.core.ModelUsage
import dev.jishu.agent.core.Usage
import dev.jishu.agent.core.formatTokens
import dev.jishu.agent.core.usageHostOf
import dev.jishu.agent.llm.BalanceClient
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/**
 * 右侧面板的尺寸：与左侧会话抽屉（Material3 ModalDrawerSheet，312dp）对齐，
 * 宽度、圆角、投影、遮罩全部一致，两边的手感才像同一套东西。
 */
private val PanelWidth = 312.dp
private val PanelCorner = 28.dp

/**
 * 松手之后的落位参数：照抄 Material3 左侧抽屉（DrawerState）那一套，
 * 两边的"手感"才是同一个手感。
 * - 落位动画 TweenSpec(256ms)：左边开合都是 256ms
 * - 速度阈值 400dp/s：轻轻甩一下就够，不用非拖过半
 * - 位置阈值 0.5：拖过半算开，不过半算关
 */
private const val SettleMs = 256
private val FlingThreshold = 280.dp
private const val PositionalThreshold = 0.36f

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
        if (!passed) {
            val ax = abs(dx)
            val ay = abs(dy)
            // 斜着拖也尽量让右面板接住：横向到阈值且没被纵向明显压过就算横向
            if (ax > slop && ax >= ay * 0.8f) {
                passed = true
                horizontal = true
            } else if (ay > slop && ay > ax) {
                passed = true
                horizontal = false
            }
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
 * 右侧「消耗洞察」面板：右缘往左滑滑出。
 *
 * 左侧抽屉管「有哪些会话」，右侧这块管「花了多少、还能用多久」：
 *  - 今日消耗总览（tokens / 请求数 / 估算成本）
 *  - 近 7 天柱状趋势（本地账本按天归档）
 *  - 按供应商、按模型的横向消耗条（同一个 host+model 桶）
 *  - 每个账户的实时余量（支持余额接口 / 自定义额度接口的厂商）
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
    onClosed: () -> Unit = {},
) {
    val p = progress.floatValue
    if (p <= 0f) return
    val prefs = state.prefs
    val profiles = prefs.profiles
    val panelPx = with(LocalDensity.current) { PanelWidth.toPx() }

    var tick by remember { mutableStateOf(0) }
    var snap by remember { mutableStateOf(Usage.snapshot(prefs)) }
    var models by remember { mutableStateOf(Usage.modelSnapshot(prefs)) }
    var daily by remember { mutableStateOf(Usage.dailyTotals(prefs, 7)) }
    var vendors by remember { mutableStateOf(groupVendorBalances(profiles)) }
    var loading by remember { mutableStateOf(false) }
    // 清空统计的确认弹窗（原工具页用量分区删后，Usage.reset 唯一入口迁到这里）
    var confirmReset by remember { mutableStateOf(false) }
    var refreshedAt by remember { mutableStateOf(System.currentTimeMillis()) }
    // 打开面板时图表从 0 长出，避免一掀开就是静态堆叠
    val enter = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        enter.animateTo(1f, tween(700, easing = FastOutSlowInEasing))
    }

    LaunchedEffect(tick) {
        loading = true
        snap = Usage.snapshot(prefs)
        models = Usage.modelSnapshot(prefs)
        daily = Usage.dailyTotals(prefs, 7)
        val base = groupVendorBalances(profiles)
        vendors = coroutineScope {
            base.map { v ->
                async {
                    val res: Result<BalanceClient.Balance> = when {
                        v.custom -> BalanceClient.fetchCustom(v.balanceUrl, v.apiKey, v.balancePath, v.balanceUnit)
                        !BalanceClient.supports(v.baseUrl) -> Result.failure(IllegalStateException("未配置额度接口"))
                        v.apiKey.isBlank() -> Result.failure(IllegalStateException("未填 Key"))
                        else -> BalanceClient.fetch(v.baseUrl, v.apiKey)
                    }
                    v.copy(result = res)
                }
            }.awaitAll()
        }
        refreshedAt = System.currentTimeMillis()
        loading = false
    }

    // 按 host 聚合供应商消耗；label 用对应档案名（没有就用主机名）
    val vendorUsage = remember(models, profiles) {
        models.groupBy { it.host }.map { (host, list) ->
            val label = vendorLabel(profiles, host)
            val prompt = list.sumOf { it.promptTokens }
            val completion = list.sumOf { it.completionTokens }
            val pricing = profiles.firstOrNull { usageHostOf(it.baseUrl) == host && it.hasPricing }
            VendorUsage(
                host = host,
                label = label,
                total = prompt + completion,
                today = list.sumOf { it.todayTokens },
                requests = list.sumOf { it.requests },
                prompt = prompt,
                cached = list.sumOf { it.cachedTokens },
                cost = pricing?.estimateCost(prompt, completion),
            )
        }.sortedByDescending { it.total }
    }
    val todayCost = vendorUsage.mapNotNull { it.cost }.takeIf { it.isNotEmpty() }?.sum()
    val dateText = remember(refreshedAt) {
        SimpleDateFormat("M月d日 HH:mm", Locale.getDefault()).format(Date(refreshedAt))
    }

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
                    .padding(horizontal = 16.dp),
            ) {
                Spacer(Modifier.height(16.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "消耗洞察",
                            color = TextMain,
                            fontSize = 24.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        Text(
                            "$dateText · 本地账本",
                            color = TextDim,
                            fontSize = 11.sp,
                            modifier = Modifier.padding(top = 3.dp),
                        )
                    }
                    JIconButton(Icons.Outlined.Refresh, "刷新消耗数据", bg = ControlFaint) { tick++ }
                    Spacer(Modifier.width(6.dp))
                    JIconButton(Icons.Outlined.Close, "关闭消耗洞察", bg = ControlFaint) { onClose() }
                }

                Spacer(Modifier.height(16.dp))

                /* ---- 今日消耗总览：浅灰 hero 卡，大数字是全屏第一层级 ---- */
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(CardShape)
                        .background(CardAlt)
                        .padding(horizontal = 16.dp, vertical = 15.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "今日消耗",
                            color = TextSub,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.weight(1f),
                        )
                        val todayT = daily.lastOrNull()?.second ?: 0L
                        val yestT = daily.dropLast(1).lastOrNull()?.second ?: 0L
                        if (yestT > 0L) {
                            val pct = (((todayT - yestT) * 100) / yestT).toInt()
                            // 涨跌胶囊：软底 + 深字，和大数字同行会挤，挂在标签行右端
                            val fg = when {
                                pct > 0 -> AccentDeep
                                pct < 0 -> Warn
                                else -> TextSub
                            }
                            val bg = when {
                                pct > 0 -> AccentSoft
                                pct < 0 -> WarnSoft
                                else -> Line.copy(alpha = 0.55f)
                            }
                            val arrow = when {
                                pct > 0 -> "↑"
                                pct < 0 -> "↓"
                                else -> ""
                            }
                            Box(
                                Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(bg)
                                    .padding(horizontal = 8.dp, vertical = 3.dp),
                            ) {
                                Text(
                                    "较昨日 " + arrow + abs(pct) + "%",
                                    color = fg,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                    Row(verticalAlignment = Alignment.Bottom, modifier = Modifier.padding(top = 4.dp)) {
                        Text(
                            formatTokens(snap.todayTokens),
                            color = TextMain,
                            fontSize = 40.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = (-0.5).sp,
                            lineHeight = 44.sp,
                            maxLines = 1,
                        )
                        Text(
                            "tokens",
                            color = TextDim,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(start = 5.dp, bottom = 7.dp),
                        )
                    }
                    Text(
                        buildString {
                            append("今日 ${snap.todayRequests} 次请求")
                            if (todayCost != null) append(" · 估算 ¥").append(String.format(Locale.US, "%.2f", todayCost))
                            if (snap.toolFails > 0) append(" · 工具失败率 " + failRateText(snap.toolFails, snap.toolCalls))
                        },
                        color = TextSub,
                        fontSize = 12.5.sp,
                        lineHeight = 17.sp,
                        modifier = Modifier.padding(top = 5.dp),
                    )
                    UsageMixBar(snap.todayPrompt, snap.todayCached, snap.todayCompletion, enter.value)
                    // 本会话 + 累计总用量：顶栏 token 数字与三点菜单入口 1486 已移除，
                    // 「这一轮/这个会话花了多少」和「一共花了多少」得有地方看（用户 20270101）。
                    Row(
                        Modifier.fillMaxWidth().padding(top = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // 会话一多，「本会话」三个字认不出是哪一个：前缀后面挂当前会话标题（过长省略）
                        val curTitle = remember(state.sessionMetas, state.session.sessionId) {
                            state.sessionMetas.firstOrNull { it.id == state.session.sessionId }
                                ?.title?.takeIf { it.isNotBlank() } ?: "新对话"
                        }
                        Column(Modifier.weight(1f)) {
                            Text(
                                "本会话 · $curTitle",
                                color = TextSub,
                                fontSize = 11.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                formatTokens(state.sessionUsage.totalTokens),
                                color = TextMain,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                modifier = Modifier.padding(top = 1.dp),
                            )
                        }
                        Column(Modifier.weight(1f)) {
                            Text("累计总用量", color = TextSub, fontSize = 11.5.sp)
                            Text(
                                formatTokens(snap.totalTokens),
                                color = TextMain,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                modifier = Modifier.padding(top = 1.dp),
                            )
                        }
                    }
                }

                /* ---- 近 7 天趋势 ---- */
                PanelSection(title = "近 7 天") {
                    TrendAreaChart(daily, enter.value)
                }

                /* ---- 按供应商 ---- */
                PanelSection(title = "按供应商") {
                    if (vendorUsage.isEmpty()) {
                        JHint("还没有调用记录。发一条消息后，这里会按供应商和模型画出消耗图。")
                    } else {
                        val totalAll = vendorUsage.sumOf { it.total }.coerceAtLeast(1L)
                        val palette = listOf(Accent, AccentDeep, tintFor(2), tintFor(4), tintFor(1), TextDim.copy(alpha = 0.55f))
                        val slices = buildList {
                            vendorUsage.take(5).forEachIndexed { i, v ->
                                add(DonutSlice(v.label, v.total, palette[i % palette.size]))
                            }
                            val rest = vendorUsage.drop(5).sumOf { it.total }
                            if (rest > 0L) add(DonutSlice("其他", rest, palette[5 % palette.size]))
                        }
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            // 中心放全局账本的累计（snap.totalTokens）：totalAll 只是模型桶之和，
                            // 没带 model 名的记录只进全局不进桶，两个数会对不上。
                            DonutChart(slices, formatTokens(snap.totalTokens), "累计 tokens", enter.value)
                            Spacer(Modifier.width(16.dp))
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                                slices.forEach { sl ->
                                    val pct = sl.value * 100 / totalAll
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Box(Modifier.size(8.dp).clip(RoundedCornerShape(999.dp)).background(sl.color))
                                        Spacer(Modifier.width(8.dp))
                                        Text(
                                            sl.label,
                                            color = TextSub,
                                            fontSize = 12.5.sp,
                                            // 必须单行省略：名字稍长就被挤成两行（qianwenaiap / i）
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                        // 百分比定宽右对齐成列，9% / 100% 右缘齐平
                                        Text(
                                            if (pct == 0L && sl.value > 0L) "<1%" else "$pct%",
                                            color = TextMain,
                                            fontSize = 12.5.sp,
                                            fontWeight = FontWeight.Medium,
                                            textAlign = TextAlign.End,
                                            maxLines = 1,
                                            modifier = Modifier.width(42.dp),
                                        )
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(18.dp))
                        val maxV = vendorUsage.maxOf { it.total }.coerceAtLeast(1L)
                        vendorUsage.take(5).forEachIndexed { vi, v ->
                            if (vi > 0) Spacer(Modifier.height(16.dp))
                            val cache = if (v.prompt > 0L) (v.cached * 100 / v.prompt).toInt() else -1
                            val barColor = slices.firstOrNull { it.label == v.label }?.color ?: Accent
                            UsageRankRow(
                                label = v.label,
                                value = formatTokens(v.total) + " tokens",
                                fraction = v.total.toFloat() / maxV.toFloat(),
                                barColor = barColor,
                                barHeight = 6.dp,
                                labelSize = 15.sp,
                                valueSize = 15.sp,
                                valueColor = TextMain,
                                meta = buildString {
                                    append("" + v.requests + " 次请求")
                                    if (v.today > 0L) append(" · 今日 " + formatTokens(v.today))
                                    if (cache >= 0) append(" · 缓存 " + cache + "%")
                                    if (v.cost != null) append(" · ≈¥").append(String.format(Locale.US, "%.2f", v.cost))
                                },
                                progress = enter.value,
                            )
                        }
                    }
                }

                /* ---- 按模型 ---- */
                PanelSection(title = "按模型") {
                    if (models.isEmpty()) {
                        JHint("暂无模型消耗数据")
                    } else {
                        val top = models.take(8)
                        val maxM = top.maxOf { it.totalTokens }.coerceAtLeast(1L)
                        top.forEachIndexed { mi, m ->
                            if (mi > 0) Spacer(Modifier.height(14.dp))
                            val hostLabel = vendorLabel(profiles, m.host)
                            val cache = if (m.promptTokens > 0L) (m.cachedTokens * 100 / m.promptTokens).toInt() else -1
                            val pricing = profiles.firstOrNull { usageHostOf(it.baseUrl) == m.host && it.hasPricing }
                            val cost = pricing?.estimateCost(m.promptTokens, m.completionTokens)
                            // 同一个模型 id 在不同供应商各有一桶（截图里两条一模一样的
                            // deepseek-v4.1-flash-1214 分不清谁是谁）：标题前置供应商名。
                            val modelName = dev.jishu.agent.core.ModelName.stripVendor(m.model).ifBlank { "未知模型" }
                            UsageRankRow(
                                label = "$hostLabel · $modelName",
                                value = formatTokens(m.totalTokens) + " tokens",
                                fraction = m.totalTokens.toFloat() / maxM.toFloat(),
                                barColor = TextMain.copy(alpha = 0.55f),
                                barHeight = 5.dp,
                                labelSize = 13.sp,
                                valueSize = 12.5.sp,
                                valueColor = TextSub,
                                meta = buildString {
                                    append("${m.requests} 次")
                                    if (m.todayTokens > 0L) append(" · 今日 ${formatTokens(m.todayTokens)}")
                                    if (cache >= 0) append(" · 缓存 $cache%")
                                    if (cost != null) append(" · ≈¥").append(String.format(Locale.US, "%.2f", cost))
                                },
                                progress = enter.value,
                            )
                        }
                        if (models.size > top.size) {
                            Box(Modifier.padding(top = 12.dp)) {
                                JHint("另有 ${models.size - top.size} 个模型未显示")
                            }
                        }
                    }
                }

                /* ---- 账户余量 ---- */
                PanelSection(title = "账户余量", trailing = {
                    JButton(
                        if (loading) "查询中…" else "刷新",
                        kind = JBtn.Ghost, small = true, enabled = !loading,
                    ) { tick++ }
                }) {
                    if (vendors.isEmpty()) {
                        JHint("还没有配置模型档案")
                    } else {
                        vendors.forEachIndexed { vi, v ->
                            if (vi > 0) PanelHairline()
                            val res = v.result
                            val sub = when {
                                res == null -> "待查询"
                                res.isSuccess -> {
                                    val b = res.getOrThrow()
                                    buildString {
                                        if (b.granted.isNotBlank() && b.granted != "0.00" && b.granted != "0") {
                                            append("赠送 ").append(b.granted)
                                        }
                                        if (b.toppedUp.isNotBlank() && b.toppedUp != "0.00" && b.toppedUp != "0") {
                                            if (isNotEmpty()) append(" · ")
                                            append("充值 ").append(b.toppedUp)
                                        }
                                        if (!b.available) {
                                            if (isNotEmpty()) append(" · ")
                                            append("不可用")
                                        }
                                        if (isEmpty()) append("可用")
                                    }
                                }
                                else -> res.exceptionOrNull()?.message ?: "查询失败"
                            }
                            Row(
                                Modifier.fillMaxWidth().padding(top = if (vi == 0) 0.dp else 10.dp, bottom = if (vi == vendors.lastIndex) 0.dp else 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        v.label,
                                        color = TextMain,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Text(
                                        sub,
                                        color = if (res?.isFailure == true) Warn else TextDim,
                                        fontSize = 11.sp,
                                        modifier = Modifier.padding(top = 3.dp),
                                    )
                                }
                                val ok = res?.isSuccess == true
                                val okBal = if (ok) res.getOrThrow() else null
                                val low = okBal != null && (okBal.total.toDoubleOrNull() ?: 9999.0) < 10.0
                                Text(
                                    when {
                                        res == null -> "…"
                                        okBal != null -> okBal.display()
                                        else -> "—"
                                    },
                                    color = when {
                                        okBal != null && okBal.available -> if (low) Warn else TextMain
                                        okBal != null -> Danger
                                        else -> TextDim
                                    },
                                    fontSize = 18.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    modifier = Modifier.padding(start = 12.dp),
                                )
                            }
                        }
                    }
                }

                /* ---- 账本明细（原工具页「用量」分区独有项，统计主场统一到右侧） ---- */
                PanelSection(title = "账本明细") {
                    // 浅灰圆角分组卡：和 hero 同一套表面，明细数据比标签更醒目
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(CardShape)
                            .background(CardAlt)
                            .padding(horizontal = 14.dp),
                    ) {
                        LedgerRow(
                            "工具调用",
                            "累计 ${formatTokens(snap.toolCalls)} 次 · 今日 ${formatTokens(snap.todayTools)} 次" +
                                if (snap.toolFails > 0) {
                                    "\n失败 ${formatTokens(snap.toolFails)} 次（${failRateText(snap.toolFails, snap.toolCalls)}）"
                                } else "",
                        )
                        PanelHairline()
                        LedgerRow(
                            "累计输入 · 输出",
                            buildString {
                                append("累计 ${formatTokens(snap.totalTokens)} · 输入 ${formatTokens(snap.promptTokens)} · 输出 ${formatTokens(snap.completionTokens)}")
                                if (snap.cacheHitRate < 0) {
                                    append("\n端点未返回缓存字段")
                                } else {
                                    append("\n缓存命中 累计 ${snap.cacheHitRate}%")
                                    if (snap.todayCacheHitRate >= 0) append(" · 今日 ${snap.todayCacheHitRate}%")
                                }
                            },
                        )
                        PanelHairline()
                        JNavRow(
                            title = "清空统计",
                            subtitle = "只清本地账本，不影响会话和设置",
                            trailing = { JStatusChip("重置", JChipKind.Danger) },
                            onClick = { confirmReset = true },
                        )
                    }
                }

                Text(
                    "数据只保存在本机，按厂商 / 模型分桶；token 取厂商返回的 usage，没 usage 的接口只记请求数；积分类厂商以 token 账本作消耗代理量",
                    color = TextDim,
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    modifier = Modifier.padding(top = 20.dp),
                )
                Spacer(Modifier.height(24.dp))
            }
        }
    }

    if (confirmReset) {
        JAlertDialog(
            onDismissRequest = { confirmReset = false },
            title = {
                Text("清空统计？", color = TextMain, fontSize = 18.sp, fontWeight = FontWeight.Normal)
            },
            text = {
                Text(
                    "只清本地用量账本（今日/累计 token、工具调用与失败记录），不影响会话和设置。清了找不回来。",
                    color = TextSub,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                )
            },
            dismissButton = {
                JDialogTextButton(onClick = { confirmReset = false }) {
                    Text("取消", color = TextSub)
                }
            },
            confirmButton = {
                JDialogTextButton(onClick = {
                    Usage.reset(prefs)
                    confirmReset = false
                    // 只刷本地账本三件套，不走 tick++ 免得连带重查各厂商余额（网络）
                    snap = Usage.snapshot(prefs)
                    models = Usage.modelSnapshot(prefs)
                    daily = Usage.dailyTotals(prefs, 7)
                }) {
                    Text("清空", color = Danger)
                }
            },
        )
    }
}

/* ---------------- 面板用的轻量数据模型 ---------------- */

private data class VendorUsage(
    val host: String,
    val label: String,
    val total: Long,
    val today: Long,
    val requests: Long,
    val prompt: Long,
    val cached: Long,
    val cost: Double? = null,
)

private data class VendorBalanceRow(
    val label: String,
    val baseUrl: String,
    val apiKey: String,
    val profileNames: List<String>,
    val balanceUrl: String = "",
    val balancePath: String = "",
    val balanceUnit: String = "",
    val result: Result<BalanceClient.Balance>? = null,
) {
    val custom: Boolean get() = balanceUrl.isNotBlank() && balancePath.isNotBlank()
}

/**
 * 供应商显示名：优先配置档案名。账本按 host 分桶，档案改过 baseUrl 后
 * 旧桶的 host 对不上任何档案（真机满屏 token-plan.maas.… 域名串就是这么来的）：
 * 先精确匹配，再按可注册域（末两段）模糊匹配同域档案，最后才缩写域名。
 */
private fun vendorLabel(profiles: List<ModelProfile>, host: String): String {
    if (host.isBlank()) return "未知来源"
    profiles.firstOrNull { usageHostOf(it.baseUrl) == host }?.name
        ?.takeIf { it.isNotBlank() }?.let { return it }
    val domain = host.split('.').takeLast(2).joinToString(".")
    profiles.firstOrNull { usageHostOf(it.baseUrl).split('.').takeLast(2).joinToString(".") == domain }
        ?.name?.takeIf { it.isNotBlank() }?.let { return it }
    return shortHost(host)
}

/** 域名缩写：剥掉 api/maas/token-plan 等路由前缀段和顶级域，只留主体段。 */
private fun shortHost(host: String): String {
    val drop = setOf("api", "maas", "maas-api", "token-plan", "www", "gateway", "openapi", "openai")
    var labels = host.split('.').filter { it.isNotBlank() }
    while (labels.size > 2 && labels.first() in drop) labels = labels.drop(1)
    if (labels.size > 1) labels = labels.dropLast(1) // 顶级域不提供信息
    val joined = labels.joinToString(".")
    return if (joined.length <= 18) joined else labels.last()
}

/** 失败率一位小数：整数口径下 322/35.5k 会舍成 0%，和绝对数并排看像自相矛盾。 */
private fun failRateText(fails: Long, calls: Long): String =
    if (calls <= 0L) "0%" else String.format(Locale.US, "%.1f%%", fails * 100.0 / calls)

/** 同 baseUrl + 同 key = 同一个钱包，只查一次；自定义额度接口取组内第一个配齐的档案。 */
private fun groupVendorBalances(profiles: List<ModelProfile>): List<VendorBalanceRow> =
    profiles.filter { it.baseUrl.isNotBlank() }
        .groupBy { it.baseUrl.trim().trimEnd('/') + "|" + it.apiKey }
        .map { (_, group) ->
            val c = group.firstOrNull { it.balanceUrl.isNotBlank() && it.balancePath.isNotBlank() }
            VendorBalanceRow(
                label = group.first().name.ifBlank { hostOr(group.first().baseUrl) },
                baseUrl = group.first().baseUrl,
                apiKey = group.first().apiKey,
                profileNames = group.map { it.name },
                balanceUrl = c?.balanceUrl.orEmpty(),
                balancePath = c?.balancePath.orEmpty(),
                balanceUnit = c?.balanceUnit.orEmpty(),
            )
        }

private fun hostOr(url: String): String =
    url.trim().removePrefix("https://").removePrefix("http://").substringBefore('/').ifBlank { "未配置" }

/* ---------------- 图形化小组件 ---------------- */

/**
 * 面板分区：统一留白节奏——分区上方 24dp、标题到内容 12dp，不再用分割线切分
 * （ColorOS 靠留白和标题字重分组；JFlatSection 的标题/内容/分割线间距和面板
 * hero 卡节奏对不上，所以面板内自备一份，不动设置页共用的那份）。
 */
@Composable
private fun PanelSection(
    title: String,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(top = 24.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                title,
                color = TextMain,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            trailing?.invoke()
        }
        Spacer(Modifier.height(12.dp))
        Column(Modifier.fillMaxWidth(), content = content)
    }
}

/** 行间发丝线：比 JDivider 淡一档，落在浅灰卡/白底上都只是暗示分组。 */
@Composable
private fun PanelHairline() {
    Box(Modifier.fillMaxWidth().height(1.dp).background(Line.copy(alpha = 0.55f)))
}

/** 账本明细行：小标签在上、数据在下且更醒目（旧 JInfoRow 是标题大、数据小而灰，层级反了）。 */
@Composable
private fun LedgerRow(label: String, value: String) {
    Column(Modifier.fillMaxWidth().padding(vertical = 11.dp)) {
        Text(label, color = TextDim, fontSize = 11.sp, fontWeight = FontWeight.Medium)
        Text(
            value,
            color = TextMain,
            fontSize = 13.sp,
            lineHeight = 19.sp,
            modifier = Modifier.padding(top = 3.dp),
        )
    }
}

/**
 * 供应商/模型排行行（共用一份保证节奏一致）：名称+数值一行、圆头进度条、副行。
 * 旧实现两处各写一份，模型条轨道 4dp / 填充 5dp 还对不齐。
 */
@Composable
private fun UsageRankRow(
    label: String,
    value: String,
    fraction: Float,
    barColor: Color,
    barHeight: Dp,
    labelSize: TextUnit,
    valueSize: TextUnit,
    valueColor: Color,
    meta: String,
    progress: Float,
) {
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                label,
                color = TextMain,
                fontSize = labelSize,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                value,
                color = valueColor,
                fontSize = valueSize,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                modifier = Modifier.padding(start = 8.dp),
            )
        }
        Spacer(Modifier.height(6.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .height(barHeight)
                .background(Line.copy(alpha = 0.55f), RoundedCornerShape(999.dp)),
        ) {
            Box(
                Modifier
                    // 最小 2% 保证小占比也留一个圆头；入场时随 progress 长出
                    .fillMaxWidth(fraction.coerceIn(0.02f, 1f) * progress.coerceIn(0f, 1f))
                    .height(barHeight)
                    .background(barColor, RoundedCornerShape(999.dp)),
            )
        }
        Text(
            meta,
            color = TextDim,
            fontSize = 11.sp,
            lineHeight = 16.sp,
            modifier = Modifier.padding(top = 5.dp),
        )
    }
}

private data class DonutSlice(val label: String, val value: Long, val color: Color)

/** 近 7 天消耗面积折线：平滑曲线 + 柔和渐变填充 + 弱网格 + 均线 + 峰值/今日标注。 */
@Composable
private fun TrendAreaChart(daily: List<Pair<String, Long>>, progress: Float) {
    val maxDay = daily.maxOfOrNull { it.second } ?: 0L
    val total7 = daily.sumOf { it.second }
    val avg = if (daily.isNotEmpty()) total7 / daily.size else 0L
    // 峰值点只做一圈光晕 + 日期加深，不挂浮动数值（峰值数已在标题行右端）
    val peakIdx = if (maxDay > 0L) daily.indices.maxByOrNull { daily[it].second } ?: -1 else -1
    val accent = Accent
    val grid = Line
    val dim = TextDim
    val ring = Card
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("7 天合计 ", color = TextSub, fontSize = 12.5.sp)
            Text(
                formatTokens(total7),
                color = TextMain,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.weight(1f))
            if (maxDay > 0L) {
                Text(
                    "日均 " + formatTokens(avg) + " · 峰值 " + formatTokens(maxDay),
                    color = dim,
                    fontSize = 11.sp,
                    maxLines = 1,
                )
            }
        }
        Canvas(Modifier.fillMaxWidth().height(116.dp)) {
            val w = size.width
            val h = size.height
            val top = 18.dp.toPx()
            val bottom = 8.dp.toPx()
            // 左右内缩半个日期标签宽：首尾点落在标签中心正上方，不贴边
            val inset = 16.dp.toPx()
            val plotH = h - top - bottom
            // 网格只留三条极淡横线（基线略深），不抢折线
            for (i in 0..2) {
                val y = top + plotH * i / 2f
                drawLine(
                    grid.copy(alpha = if (i == 2) 0.75f else 0.45f),
                    Offset(inset, y),
                    Offset(w - inset, y),
                    strokeWidth = 0.8.dp.toPx(),
                )
            }
            if (daily.isEmpty()) return@Canvas
            val n = daily.size
            val maxV = if (maxDay <= 0L) 1L else maxDay
            fun px(i: Int): Float = if (n <= 1) w / 2f else inset + (w - inset * 2f) * i / (n - 1).toFloat()
            fun py(v: Long): Float = top + plotH - (v.toFloat() / maxV.toFloat()) * plotH
            val pts = daily.mapIndexed { i, pair -> Offset(px(i), py(pair.second)) }
            // 均线：虚线横贯图表，一眼看出今天是高于还是低于日均
            if (maxDay > 0L && avg > 0L) {
                val ay = py(avg)
                drawLine(
                    dim.copy(alpha = 0.45f),
                    Offset(inset, ay),
                    Offset(w - inset, ay),
                    strokeWidth = 1.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx()), 0f),
                )
            }
            val line = Path()
            val fill = Path()
            line.moveTo(pts.first().x, pts.first().y)
            fill.moveTo(pts.first().x, h - bottom)
            fill.lineTo(pts.first().x, pts.first().y)
            for (i in 1 until pts.size) {
                val p0 = pts[i - 1]
                val p1 = pts[i]
                val midX = (p0.x + p1.x) / 2f
                line.cubicTo(midX, p0.y, midX, p1.y, p1.x, p1.y)
                fill.cubicTo(midX, p0.y, midX, p1.y, p1.x, p1.y)
            }
            fill.lineTo(pts.last().x, h - bottom)
            fill.close()
            // 三段渐变：顶部一层薄色，向下化到全透明，避免整块实色压住网格
            drawPath(
                fill,
                Brush.verticalGradient(
                    0f to accent.copy(alpha = 0.20f * progress),
                    0.55f to accent.copy(alpha = 0.07f * progress),
                    1f to accent.copy(alpha = 0f),
                    startY = top,
                    endY = h - bottom,
                ),
            )
            drawPath(line, accent, style = Stroke(width = 2.2.dp.toPx(), cap = StrokeCap.Round))
            pts.forEachIndexed { i, pt ->
                when {
                    i == pts.lastIndex -> {
                        drawCircle(accent.copy(alpha = 0.16f * progress), radius = 9.dp.toPx() * progress, center = pt)
                        drawCircle(accent, radius = 4.8.dp.toPx(), center = pt)
                        // 点心用面板底色而非纯白，深色下不扎眼
                        drawCircle(ring, radius = 2.dp.toPx(), center = pt)
                    }
                    i == peakIdx -> {
                        drawCircle(accent.copy(alpha = 0.14f * progress), radius = 7.5.dp.toPx() * progress, center = pt)
                        drawCircle(accent, radius = 3.6.dp.toPx(), center = pt)
                        drawCircle(ring, radius = 1.6.dp.toPx(), center = pt)
                    }
                    else -> {
                        drawCircle(ring, radius = 3.4.dp.toPx(), center = pt)
                        drawCircle(accent, radius = 2.2.dp.toPx(), center = pt)
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            daily.forEachIndexed { i, pair ->
                val last = i == daily.lastIndex
                Text(
                    if (last) "今天" else pair.first.takeLast(5).replace("-", "/"),
                    color = when {
                        last -> TextMain
                        i == peakIdx -> AccentDeep
                        else -> dim
                    },
                    fontSize = 11.sp,
                    fontWeight = if (last || i == peakIdx) FontWeight.Medium else FontWeight.Normal,
                )
            }
        }
    }
}

/** 今日消耗结构条：缓存命中 / 新增输入 / 输出 三段比例，分段胶囊 + 2dp 间隔。 */
@Composable
private fun UsageMixBar(prompt: Long, cached: Long, completion: Long, progress: Float = 1f) {
    if (prompt + completion <= 0L) return
    val total = (prompt + completion).coerceAtLeast(1L)
    val hit = cached.coerceIn(0L, prompt)
    val cachedP = (hit.toFloat() / total).coerceIn(0f, 1f)
    val uncachedP = ((prompt - hit).toFloat() / total).coerceIn(0f, 1f)
    val outP = (completion.toFloat() / total).coerceIn(0f, 1f)
    fun pct(v: Float): String = (v * 100f + 0.5f).toInt().toString() + "%"
    val cachedColor = Accent
    val inputColor = Accent.copy(alpha = 0.38f)
    val outputColor = TextMain.copy(alpha = 0.45f)
    Column(Modifier.fillMaxWidth().padding(top = 14.dp)) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(10.dp)
                .graphicsLayer { alpha = 0.35f + 0.65f * progress.coerceIn(0f, 1f) },
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            // 每段独立胶囊圆角：小占比段也是圆头，不再是方角切块
            if (cachedP > 0f) Box(Modifier.weight(cachedP).fillMaxHeight().clip(RoundedCornerShape(999.dp)).background(cachedColor))
            if (uncachedP > 0f) Box(Modifier.weight(uncachedP).fillMaxHeight().clip(RoundedCornerShape(999.dp)).background(inputColor))
            if (outP > 0f) Box(Modifier.weight(outP).fillMaxHeight().clip(RoundedCornerShape(999.dp)).background(outputColor))
        }
        // 图例三列与条同宽对齐：左贴左缘、中居中、右贴右缘
        Row(Modifier.fillMaxWidth().padding(top = 7.dp)) {
            Box(Modifier.weight(1f)) { MixLegend("缓存", pct(cachedP), cachedColor) }
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { MixLegend("输入", pct(uncachedP), inputColor) }
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) { MixLegend("输出", pct(outP), outputColor) }
        }
    }
}

@Composable
private fun MixLegend(name: String, pct: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(7.dp).clip(RoundedCornerShape(999.dp)).background(color))
        Spacer(Modifier.width(5.dp))
        Text(name, color = TextDim, fontSize = 11.sp, maxLines = 1)
        Spacer(Modifier.width(4.dp))
        Text(pct, color = TextSub, fontSize = 11.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

/** 环形占比图：中心放总量，弧段按占比切分，入场时从 12 点方向依次张开。 */
@Composable
private fun DonutChart(slices: List<DonutSlice>, centerTop: String, centerBottom: String, progress: Float = 1f) {
    val track = Line.copy(alpha = 0.5f)
    Box(Modifier.size(128.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val stroke = 17.dp.toPx()
            val r = (size.minDimension - stroke) / 2f
            val c = Offset(size.width / 2f, size.height / 2f)
            val arcSize = Size(r * 2f, r * 2f)
            val topLeft = Offset(c.x - r, c.y - r)
            drawArc(track, 0f, 360f, false, topLeft, arcSize, style = Stroke(stroke))
            val total = slices.sumOf { it.value }.coerceAtLeast(1L)
            var start = -90f
            val gap = if (slices.size > 1) 2.5f else 0f
            val visible = 360f * progress.coerceIn(0f, 1f)
            slices.forEach { sl ->
                val sweep = (sl.value.toFloat() / total) * 360f
                val arcStart = start + gap / 2f
                val arcEnd = start + sweep - gap / 2f
                val revealEnd = (-90f + visible).coerceAtMost(arcEnd)
                if (arcEnd > arcStart && revealEnd > arcStart) {
                    drawArc(
                        sl.color,
                        arcStart,
                        (revealEnd - arcStart).coerceAtLeast(0f),
                        false,
                        topLeft,
                        arcSize,
                        style = Stroke(stroke, cap = StrokeCap.Butt),
                    )
                }
                start += sweep
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(centerTop, color = TextMain, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.3).sp, maxLines = 1)
            Text(centerBottom, color = TextDim, fontSize = 11.sp, modifier = Modifier.padding(top = 2.dp))
        }
    }
}
