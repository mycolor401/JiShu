package dev.jishu.agent.ui

import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.text.Selection
import android.text.Spannable
import android.util.TypedValue
import android.view.ActionMode
import android.widget.TextView
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlin.math.roundToInt

/**
 * 就地选择层。
 *
 * 长按消息后，在原气泡位置覆盖一块原生可选中 TextView：
 *  - 文本立刻全选并显示系统选择手柄，可拖动调整选区；
 *  - 上方浮出一个小工具条（复制 / 全选 / 分享），就地操作，不弹面板。
 * 点击气泡外空白处关闭。
 */
@Composable
fun InPlaceSelect(
    rect: Rect,
    text: String,
    user: Boolean,
    onDismiss: () -> Unit,
    onCopied: (String) -> Unit,
) {
    if (rect.width <= 0f || rect.height <= 0f) return
    val d = LocalDensity.current
    val screenW = with(d) { LocalConfiguration.current.screenWidthDp.dp.toPx() }
    // 复制场景要的是干净正文：去掉 Markdown 的强调/代码反引号，避免复制出 ** 这种符号
    val body = remember(text) {
        text.replace("**", "").replace("`", "").replace("~~", "")
    }
    val bgColor = if (user) 0xFF00A870.toInt() else 0xFFFFFFFF.toInt()
    val fgColor = if (user) 0xFFFFFFFF.toInt() else 0xFF16181D.toInt()
    val highlight = if (user) 0x66FFFFFF.toInt() else 0x330096FF
    val padH = with(d) { 15.dp.toPx() }.roundToInt()
    val padV = with(d) { (if (user) 11.dp else 13.dp).toPx() }.roundToInt()

    val tvHolder = remember { arrayOfNulls<TextView>(1) }

    Box(
        Modifier
            .fillMaxSize()
            .pointerInput(Unit) { detectTapGestures { onDismiss() } },
    ) {
        AndroidView(
            modifier = Modifier
                .offset { IntOffset(rect.left.roundToInt(), rect.top.roundToInt()) }
                .width(with(d) { rect.width.toDp() }),
            factory = { ctx ->
                val tv = TextView(ctx)
                tv.setTextIsSelectable(true)
                tv.isFocusable = true
                tv.isFocusableInTouchMode = true
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                tv.setTextColor(fgColor)
                tv.setLineSpacing(0f, 1.45f)
                tv.setHighlightColor(highlight)
                tv.setPadding(padH, padV, padH, padV)
                val r = 20 * ctx.resources.displayMetrics.density
                tv.background = GradientDrawable().apply {
                    cornerRadius = r
                    setColor(bgColor)
                }
                tv.text = body
                // 工具条用 Compose 自绘，这里屏蔽系统 ActionMode，避免两个工具条打架
                tv.customSelectionActionModeCallback = object : ActionMode.Callback {
                    override fun onCreateActionMode(mode: ActionMode?, menu: android.view.Menu?): Boolean = false
                    override fun onPrepareActionMode(mode: ActionMode?, menu: android.view.Menu?): Boolean = false
                    override fun onActionItemClicked(mode: ActionMode?, item: android.view.MenuItem?): Boolean = false
                    override fun onDestroyActionMode(mode: ActionMode?) {}
                }
                tvHolder[0] = tv
                tv.post {
                    tv.requestFocus()
                    (tv.text as? Spannable)?.let { Selection.setSelection(it, 0, it.length) }
                }
                tv
            },
        )

        // 就地工具条：贴着气泡上沿；上方放不下就放到气泡下方
        val tbH = with(d) { 42.dp.toPx() }
        val tbW = with(d) { 186.dp.toPx() }
        val gap = with(d) { 10.dp.toPx() }
        val ty = if (rect.top - tbH - gap > 0f) rect.top - tbH - gap else rect.bottom + gap
        val tx = rect.left.coerceIn(with(d) { 8.dp.toPx() }, (screenW - tbW - with(d) { 8.dp.toPx() }).coerceAtLeast(0f))

        Row(
            Modifier
                .offset { IntOffset(tx.roundToInt(), ty.roundToInt()) }
                .background(Color(0xFF2A2E35), RoundedCornerShape(12.dp))
                .padding(horizontal = 4.dp, vertical = 4.dp),
        ) {
            ToolItem("复制") {
                val tv = tvHolder[0]
                if (tv != null) {
                    val s = tv.selectionStart
                    val e = tv.selectionEnd
                    if (s in 0..e && e > s) onCopied(tv.text.subSequence(s, e).toString())
                }
                onDismiss()
            }
            ToolItem("全选") {
                tvHolder[0]?.let { tv ->
                    (tv.text as? Spannable)?.let { Selection.setSelection(it, 0, it.length) }
                }
            }
            ToolItem("分享") {
                val tv = tvHolder[0]
                if (tv != null) {
                    val s = tv.selectionStart
                    val e = tv.selectionEnd
                    val share = if (s in 0..e && e > s) tv.text.subSequence(s, e).toString() else body
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, share)
                    }
                    runCatching {
                        tv.context.startActivity(
                            Intent.createChooser(send, "分享到").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    }
                }
                onDismiss()
            }
        }
    }
}

@Composable
private fun ToolItem(label: String, onClick: () -> Unit) {
    Text(
        label,
        color = Color.White,
        fontSize = 13.sp,
        modifier = Modifier
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    )
}
