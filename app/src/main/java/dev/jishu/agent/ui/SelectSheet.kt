package dev.jishu.agent.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.zIndex

/**
 * 长按后弹出的「自由选择」面板。
 *
 * 正文改用 Compose 的 BasicTextField(readOnly = true)，替代原来的原生
 * ScrollView + TextView(通过 AndroidView 塞进来)：纯 Compose 组件严格待在 Column
 * 布局流里，不会像原生 View 那样滚动溢出、窜到标题行处——那就是之前反馈的
 * 「上滑文字和标题行重叠」的根因（原生 ScrollView 在 Compose 外层不裁剪 + 选择把手
 * 触发 TextView 自滚，改 heightIn/固定 height 都限不住）。readOnly 模式下它仍原生支持
 * 长按选择、拖动把手、系统复制菜单；底部「复制/全选/分享」通过 TextFieldValue.selection
 * 取当前选中段，没选中就退整段，再分别回调 onCopy / onShare。
 */
@Composable
fun TextSelectSheet(
    text: String,
    onDismiss: () -> Unit,
    onCopy: (String) -> Unit,
    onShare: (String) -> Unit,
) {
    // 去掉 markdown 强调符，展示更干净
    val body = remember(text) {
        text.replace("**", "")
            .replace("`", "")
            .replace("~~", "")
    }
    // TextFieldValue 同时持有正文和选区；readOnly 下用户只能改选区、改不了文字
    var field by remember(text) { mutableStateOf(TextFieldValue(body)) }

    // 取「当前选中段」：选区折叠（没选中）时退整段，供复制/分享用
    fun selected(): String {
        val sel = field.selection
        return if (sel.collapsed) body else body.substring(sel.min, sel.max)
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .padding(horizontal = 16.dp)
                .fillMaxWidth(),
            color = Card,
            shape = RoundedCornerShape(18.dp),
            shadowElevation = 14.dp,
        ) {
            Column(Modifier.padding(16.dp)) {
                // 标题行：不透明实心底色（跟底部按钮一致），并抬高层级盖在正文之上，
                // 双保险，避免任何残留绘制串到标题行
                Surface(
                    color = Card,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .zIndex(1f),
                ) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "选择文本",
                            color = TextMain,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("长按拖动可自由选择", color = TextDim, fontSize = 11.sp)
                        Spacer(Modifier.weight(1f))
                        Text(
                            "关闭",
                            color = TextSub,
                            fontSize = 13.sp,
                            modifier = Modifier
                                .clickable { onDismiss() }
                                .padding(horizontal = 6.dp, vertical = 4.dp),
                        )
                    }
                }

                Spacer(Modifier.height(8.dp))

                // 正文：BasicTextField(readOnly) 替代原生 TextView，限高 + 界内滚动；
                // 光标笔画设透明（选择把手仍保留，方便拖动选区）
                BasicTextField(
                    value = field,
                    onValueChange = { field = it },
                    readOnly = true,
                    textStyle = TextStyle(
                        color = TextMain,
                        fontSize = 14.sp,
                        lineHeight = 20.sp,
                    ),
                    cursorBrush = SolidColor(Color.Transparent),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp),
                )

                Spacer(Modifier.height(12.dp))

                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SheetBtn(
                        "复制",
                        primary = true,
                        onClick = { onCopy(selected()) },
                    )
                    SheetBtn(
                        "全选",
                        onClick = {
                            field = field.copy(selection = TextRange(0, body.length))
                        },
                    )
                    SheetBtn(
                        "分享",
                        onClick = { onShare(selected()) },
                    )
                }
            }
        }
    }
}

/**
 * 面板底部小按钮：primary 用深绿实心底 + 白字，否则用浅灰底 + 主文字。
 */
@Composable
private fun SheetBtn(
    text: String,
    primary: Boolean = false,
    onClick: () -> Unit,
) {
    Surface(
        color = if (primary) AccentDeep else CardAlt,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier
            .height(34.dp)
            .clickable { onClick() },
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 16.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text,
                color = if (primary) Color.White else TextMain,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}
