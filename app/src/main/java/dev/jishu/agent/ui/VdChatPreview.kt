package dev.jishu.agent.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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

/**
 * 对话页的虚拟屏悬浮缩略图。
 *
 * 形态：贴左边缘一块 64x140dp 的小窗（比例对齐本机 1440x3168），
 * 可上下拖动、位置持久化。做成悬浮而不是插在消息流里，是因为通栏预览
 * 会把对话挤掉一大块（用户反馈「占用太大」），而悬浮在边缘只挡一条窄边。
 *
 * 交互：点一下 = 进虚拟屏页看大图并操作。缩略图本身不做坐标注入——
 * 64dp 宽下折算点击位置误差太大，宁可让用户去大图上点。
 *
 * 取帧：走 VdLiveGate 引用计数闸门，与虚拟屏页共用一路 daemon 推帧。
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
    val screenH = LocalConfiguration.current.screenHeightDp
    var topDp by remember { mutableIntStateOf(state.prefs.vdPreviewY) }

    fun setFrame(nb: Bitmap) {
        val old = bmp
        bmp = nb
        if (old != null && old !== nb) {
            retired[0]?.recycle()
            retired[0] = old
        }
    }

    LaunchedEffect(Unit) {
        var held = false
        try {
            while (isActive) {
                info = withContext(Dispatchers.IO) {
                    runCatching { VirtualDisplayControl.peekAny(rt) }.getOrNull()
                }
                if (info == null) {
                    // 屏没开/被关：放掉闸门引用，等它再开时重新 acquire
                    if (held) { VdLiveGate.release(rt); held = false }
                    if (bmp != null) { bmp = null; retired[0] = null }
                    delay(1500L)
                    continue
                }
                if (!held) {
                    held = withContext(Dispatchers.IO) {
                        runCatching { VdLiveGate.acquire(rt) }.getOrDefault(false)
                    }
                    if (held) {
                        liveSeq = -1L   // 换屏后帧序号从头计，别沿用旧屏的
                        withContext(Dispatchers.IO) {
                            runCatching { VirtualDisplayControl.snapshotBitmap(rt, 4) }.getOrNull()
                        }?.let { setFrame(it) }
                    }
                }
                if (held) {
                    val r = withContext(Dispatchers.IO) {
                        runCatching { VirtualDisplayControl.liveFrame(rt, liveSeq) }.getOrNull()
                    }
                    if (r != null) {
                        liveSeq = r.first
                        setFrame(r.second)
                    }
                    // 静止屏没有新帧，liveFrame 靠 seq 相同直接返回 null，这里只是廉价文件读
                    delay(180L)
                } else {
                    // 闸门不可用（老 daemon 不认 live 命令）：退回命令轮询取帧
                    withContext(Dispatchers.IO) {
                        runCatching { VirtualDisplayControl.snapshotBitmap(rt, 4) }.getOrNull()
                    }?.let { setFrame(it) }
                    delay(1200L)
                }
            }
        } finally {
            if (held) VdLiveGate.release(rt)
        }
    }

    Box(
        Modifier
            .padding(start = 4.dp, top = topDp.dp)
            .width(64.dp)
            .height(140.dp)
            .clip(RoundedCornerShape(12.dp))
            // 半透明底：贴在文字上时不至于完全盖死下面那行
            .background(Color(0xE614161A))
            .border(1.dp, Line, RoundedCornerShape(12.dp))
            .pointerInput(screenH) {
                detectDragGestures(
                    onDragEnd = { state.prefs.vdPreviewY = topDp },
                ) { change, d ->
                    change.consume()
                    // 上界留 190dp：避开底部输入区，拖过头会盖住输入框
                    val max = (screenH - 190).coerceAtLeast(0)
                    topDp = (topDp + (d.y / density.density).toInt()).coerceIn(0, max)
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
                modifier = Modifier.height(140.dp).width(64.dp),
            )
        } else {
            Text(
                if (info == null) "未开启" else "无画面",
                color = Color(0xFF9AA1AA),
                fontSize = 11.sp,
            )
        }
    }
}
