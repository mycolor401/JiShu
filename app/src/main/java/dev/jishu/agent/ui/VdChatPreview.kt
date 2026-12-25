package dev.jishu.agent.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.jishu.agent.gui.VirtualDisplayControl
import dev.jishu.agent.gui.VdLiveGate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/** 窗口宽度下限（dp）。再小就看不清内容了。 */
private const val MIN_W_DP = 48

/** 窗口宽度上限（dp）。约半屏宽，再大就把对话挡死了。 */
private const val MAX_W_DP = 200

/**
 * 超过这个宽度就升到高清档（[VdLiveGate.Consumer.THUMB_HD]）。
 *
 * 依据：小窗 64dp 在 640dpi 上是 256px，用 360 宽（scale=4）的帧绰绰有余；
 * 拉到 120dp 就是 480px，已经超过 360 会被放大糊掉，必须升到 720 宽（scale=2）。
 */
internal const val VdChatPreviewWidthHdDp = 120

/** 虚拟屏宽高比（1440x3168）。高度按它算，保证画面不变形、点击坐标换算始终对得上。 */
private const val VD_RATIO = 3168f / 1440f

/** 底部给输入区留出的高度（dp）：拖/拉过头会盖住输入框。 */
private const val BOTTOM_RESERVE_DP = 190

/**
 * 对话页的虚拟屏悬浮缩略图。
 *
 * 形态：一块可**自由拖动、可调宽**的悬浮小窗（高按虚拟屏比例自动算）。
 * 默认 64x140dp 贴左上角，用户拖到哪儿、拉多宽都记在 Prefs 里，下次进来保持。
 * 做成悬浮而不是插在消息流里，是因为通栏预览会把对话挤掉一大块（用户反馈「占用太大」）。
 *
 * 交互：
 *  - 拖窗体 → 移动位置（x/y 都可变；之前只能上下拖、左边固定 4dp）
 *  - 拖右下角 16dp 的小角标 → 改宽度（48~200dp，高度跟着按比例变）
 *  - 点一下 → 进虚拟屏页看大图并操作（缩略图本身不做坐标注入）
 *
 * 档位随宽度走（用户要求「清晰度别太差，开销大一点没关系」）：
 *  - 宽 < 120dp → THUMB 档（4fps @ scale=4，360x792）—— 小窗用不着高清，省着来
 *  - 宽 ≥ 120dp → THUMB_HD 档（6fps @ scale=2，720x1584）—— 拉大了就得看清楚
 * 切换在两档之间实时进行：宽度的变化会在下一轮轮询里触发 release + acquire。
 *
 * 取帧：走 VdLiveGate 闸门，与虚拟屏页共用一路 daemon 推帧。
 * 静止屏不再显示"取帧中"：daemon 侧已缓存最后一帧（见 VdDaemon.lastFrame），
 * 取不到新帧时回落该缓存，画面停在最后一帧而不是变空白。
 */
@Composable
fun VdChatPreview(state: AppState, onOpenFull: () -> Unit) {
    var info by remember { mutableStateOf<VirtualDisplayControl.Info?>(null) }
    var bmp by remember { mutableStateOf<Bitmap?>(null) }
    var liveSeq by remember { mutableStateOf(-1L) }
    // 延迟一代回收：Compose 提交到 RenderThread 绘制隔一帧，立即回收会撞 recycled bitmap
    val retired = remember { arrayOfNulls<Bitmap>(1) }
    val rt = remember { state.runtime() }
    val density = LocalDensity.current
    val cfg = LocalConfiguration.current
    val screenH = cfg.screenHeightDp
    val screenW = cfg.screenWidthDp

    var xDp by remember { mutableIntStateOf(state.prefs.vdPreviewX) }
    var yDp by remember { mutableIntStateOf(state.prefs.vdPreviewY) }
    var wDp by remember { mutableIntStateOf(state.prefs.vdPreviewW.coerceIn(MIN_W_DP, MAX_W_DP)) }
    val hDp = (wDp * VD_RATIO).toInt().coerceAtLeast(24)
    /*
     * 屏尺寸必须用 rememberUpdatedState 包一层。
     *
     * 下面两个 pointerInput(Unit) 的 lambda 只在首次组合时创建一次、永不重建，
     * 直接闭包外面的 screenW/screenH 会永远停在首次组合的值上 ——
     * 一旦转屏或分屏改了尺寸，拖动边界就按旧屏算，窗能被拖出屏幕。
     */
    val curScreenW = rememberUpdatedState(screenW)
    val curScreenH = rememberUpdatedState(screenH)

    fun setFrame(nb: Bitmap) {
        val old = bmp
        bmp = nb
        if (old != null && old !== nb) {
            retired[0]?.recycle()
            retired[0] = old
        }
    }

    LaunchedEffect(Unit) {
        var held: VdLiveGate.Consumer? = null
        try {
            while (isActive) {
                info = withContext(Dispatchers.IO) {
                    runCatching { VirtualDisplayControl.peekAny(rt) }.getOrNull()
                }
                if (info == null) {
                    // 屏没开/被关：放掉闸门引用，等它再开时重新 acquire
                    held?.let { VdLiveGate.release(rt, it); held = null }
                    if (bmp != null) { bmp = null; retired[0] = null }
                    delay(1500L)
                    continue
                }
                /*
                 * 档位跟着窗宽走：拉大了就升高清档，缩回去就退回省电档。
                 *
                 * 【换档时先 acquire 新档、再 release 旧档，别反过来】
                 * 反过来（先 release 再 acquire）在单线程 executor 里会先跑一次
                 * applyLocked —— 那时 active 是空的 → setLive(0) 把推帧关掉，
                 * 紧接着 acquire 才又打开。中间几十毫秒画面会黑一下，肉眼可见。
                 * 两个登记同时在表里时 applyLocked 取 maxOf/minOf，只会升档不会掉到 0。
                 */
                val want = if (wDp >= VdChatPreviewWidthHdDp) VdLiveGate.Consumer.THUMB_HD
                else VdLiveGate.Consumer.THUMB
                if (held != want) {
                    val old = held
                    val ok = withContext(Dispatchers.IO) {
                        runCatching { VdLiveGate.acquire(rt, want) }.getOrDefault(false)
                    }
                    if (old != null) VdLiveGate.release(rt, old)
                    held = if (ok) want else null
                    if (ok) {
                        liveSeq = -1L   // 换档要重新吃帧，序号从头计
                        // 首帧按档位取，不然刚打开/刚换档会先闪一帧别的清晰度
                        val sc = if (want == VdLiveGate.Consumer.THUMB_HD) 2 else 4
                        withContext(Dispatchers.IO) {
                            runCatching { VirtualDisplayControl.snapshotBitmap(rt, sc) }.getOrNull()
                        }?.let { setFrame(it) }
                    }
                }
                if (held != null) {
                    val r = withContext(Dispatchers.IO) {
                        runCatching { VirtualDisplayControl.liveFrame(rt, liveSeq) }.getOrNull()
                    }
                    if (r != null) {
                        liveSeq = r.first
                        setFrame(r.second)
                    }
                    // 静止屏没有新帧，liveFrame 靠 seq 相同直接返回 null，这里只是廉价文件读。
                    // 高清档是 6fps（167ms 一帧），轮询要比它快才不会漏帧。
                    delay(if (held == VdLiveGate.Consumer.THUMB_HD) 80L else 180L)
                } else {
                    // 闸门不可用（老 daemon 不认 live 命令）：退回命令轮询取帧
                    withContext(Dispatchers.IO) {
                        runCatching { VirtualDisplayControl.snapshotBitmap(rt, 4) }.getOrNull()
                    }?.let { setFrame(it) }
                    delay(1200L)
                }
            }
        } finally {
            held?.let { VdLiveGate.release(rt, it) }
        }
    }

    // 位置/尺寸都钳在屏内：改过宽度或换了方向后旧的 x/y 可能已经越界
    val maxX = (screenW - wDp).coerceAtLeast(0)
    val maxY = (screenH - BOTTOM_RESERVE_DP - hDp).coerceAtLeast(0)

    Box(
        Modifier
            .offset(x = xDp.coerceIn(0, maxX).dp, y = yDp.coerceIn(0, maxY).dp)
            .size(width = wDp.dp, height = hDp.dp)
            .clip(RoundedCornerShape(12.dp))
            // 半透明底：贴在文字上时不至于完全盖死下面那行
            .background(Color(0xE614161A))
            .border(1.dp, Line, RoundedCornerShape(12.dp))
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragEnd = {
                        state.prefs.vdPreviewX = xDp
                        state.prefs.vdPreviewY = yDp
                    },
                ) { change, d ->
                    change.consume()
                    /*
                     * 这里所有值都必须**现读**，不能直接闭包外面的局部 val。
                     *
                     * pointerInput(Unit) 的 lambda 只在首次组合时创建一次，
                     * 之后永远不重建。若在 lambda 里用了组合期算好的 hDp，
                     * 用户拉大窗之后拖动手柄改了 wDp，这里的 hDp 还是**旧值** ——
                     * y 的上界就按旧高度算，窗会被拖出屏幕底部。
                     * 所以 wDp 读 state（delegated read 每次取当前值），
                     * hDp 在 lambda 内现算。
                     */
                    val sw = curScreenW.value
                    val sh = curScreenH.value
                    val w = wDp
                    val h = (w * VD_RATIO).toInt().coerceAtLeast(24)
                    val mx = (sw - w).coerceAtLeast(0)
                    val my = (sh - BOTTOM_RESERVE_DP - h).coerceAtLeast(0)
                    // xDp/yDp 也先钳一次：改过宽度后旧坐标可能已越界，
                    // 从越界值起拖会「跳」一下（显示的是钳后的位置，状态是原值）。
                    xDp = (xDp.coerceIn(0, mx) + (d.x / density.density).toInt()).coerceIn(0, mx)
                    yDp = (yDp.coerceIn(0, my) + (d.y / density.density).toInt()).coerceIn(0, my)
                }
            }
            .clickable { onOpenFull() },
        contentAlignment = Alignment.Center,
    ) {
        val shown = bmp
        if (shown != null) {
            Image(
                shown.asImageBitmap(),
                contentDescription = "虚拟屏画面",
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Text(
                if (info == null) "未开启" else "无画面",
                color = Color(0xFF9AA1AA),
                fontSize = 11.sp,
            )
        }

        /*
         * 右下角的调大小手柄（16dp）。
         *
         * 只做「拖」不做「点」：在它上面点一下会走外层 clickable 打开大图 ——
         * 16dp 的小角标被误点概率很低，但要彻底避免的话得给它单独挂 clickable
         * 吃掉事件，那就得引入 interactionSource；为这么点事不值得。
         *
         * 手柄的 pointerInput 命中后先消费事件，外层 detectDragGestures 会因为
         * 事件已被消费而取消 —— 所以拖角标改宽度时窗体不会被同时拖走。
         */
        Box(
            Modifier
                .align(Alignment.BottomEnd)
                .size(16.dp)
                .pointerInput(Unit) {
                    detectDragGestures(
                        onDragEnd = { state.prefs.vdPreviewW = wDp },
                    ) { change, d ->
                        change.consume()
                        val nw = (wDp + d.x / density.density).toInt()
                            .coerceIn(MIN_W_DP, MAX_W_DP)
                        wDp = nw
                        // 拉宽时右边可能冲出屏外，x 跟着收回来。
                        // 屏宽必须用 curScreenW（rememberUpdatedState）现读，
                        // 不能闭包外面的 screenW —— 那个只在首次组合时固定。
                        xDp = xDp.coerceIn(0, (curScreenW.value - nw).coerceAtLeast(0))
                    }
                },
        ) {
            // 手柄的外观：两条斜线，暗示「可以往右下拖」
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .size(10.dp)
                    .background(Color(0x66FFFFFF), RoundedCornerShape(2.dp)),
            )
        }
    }
}
