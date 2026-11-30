package dev.jishu.agent.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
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
 * 长按复制容器。
 *
 * 这里刻意不用 Compose 的 SelectionContainer：只要输入框持有焦点（键盘展开），
 * 它的 SelectionManager 就会把列表上的长按/拖动事件吃掉，表现为
 * "有键盘时长按消息选不中、也弹不出复制条"，而且用户气泡和助手气泡表现还不一致。
 *
 * 换成自己检测长按后，键盘开不开、消息是谁发的，行为完全一样：
 * 长按 → 整条消息进入选中态（描边） → 弹出「复制 / 分享」浮条 → 点空白处取消。
 */
@Composable
fun CopyLongPressBox(
    keyword: Any?,
    selected: Boolean,
    borderColor: Color,
    shape: Shape,
    onLongPress: (IntOffset, Rect) -> Unit,
    onBounds: ((Rect) -> Unit)? = null,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    // 长按触发震动：500ms 阈值内如果没有触觉确认，用户不确定到底按住没有
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    // 组件在窗口里的位置：长按回调给的是组件内局部坐标，加上它就得到窗口坐标
    val winPos = remember { mutableStateOf(Offset.Zero) }
    val bounds = remember { mutableStateOf(Rect.Zero) }
    val cb by rememberUpdatedState(onLongPress)
    val boundsCb by rememberUpdatedState(onBounds)
    Box(
        modifier
            .onGloballyPositioned {
                winPos.value = it.positionInRoot()
                bounds.value = it.boundsInRoot()
                // 选区层会跟着这段 bounds 走：键盘收起/列表重排后位置依然对得上
                boundsCb?.invoke(bounds.value)
            }
            .then(
                if (selected) {
                    Modifier.border(1.5.dp, borderColor, shape)
                } else {
                    Modifier
                },
            )
            // 长按检测：用 detectTapGestures 而不是自绘 awaitPointerEvent，
            // 它会自己处理「按下后移动超过阈值 = 滚动」的取消逻辑，
            // 所以消息列表照常能滑，只有按住不动才判定成长按。
            .pointerInput(keyword) {
                detectTapGestures(
                    onLongPress = { pos ->
                        haptic.performHapticFeedback(
                            androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress
                        )
                        val inWindow = IntOffset(
                            (winPos.value.x + pos.x).roundToInt(),
                            (winPos.value.y + pos.y).roundToInt(),
                        )
                        cb(inWindow, bounds.value)
                    },
                )
            },
    ) {
        content()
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
    onShare: () -> Unit,
    onDismiss: () -> Unit,
    onSelect: (() -> Unit)? = null,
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
                // 「选择文字」进原生 TextView 面板：要选中间某一句而不是整段时用
                CopyAction("选择文字", onSelect ?: onCopy)
                Box(Modifier.width(1.dp).height(18.dp).background(Line))
                CopyAction("分享", onShare)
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
