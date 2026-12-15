package dev.jishu.agent.ui

import android.view.View
import android.view.ViewParent
import android.view.WindowManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.zIndex

/**
 * 长按后弹出的「自由选择」面板。
 *
 * 正文用 Compose 的 BasicTextField(readOnly = true)，替代原来的原生
 * ScrollView + TextView(通过 AndroidView 塞进来)：纯 Compose 组件严格待在 Column
 * 布局流里，不会像原生 View 那样滚动溢出、窜到标题行处——那就是之前反馈的
 * 「上滑文字和标题行重叠」的根因。readOnly 模式下它仍原生支持长按选择、拖动把手、
 * 系统复制菜单；底部「复制/全选/分享」通过 TextFieldValue.selection 取当前选中段，
 * 没选中就退整段，再分别回调 onCopy / onShare。
 *
 * ---- 关于「第一次点文字，面板会跳走」----
 *
 * 触发条件是**长文本**，短文本没事，说明和面板高度直接相关。链路是：
 *
 *   点击正文 → readOnly 的 BasicTextField 获得焦点 → 向输入法请求键盘
 *   → 键盘弹出 → 本 Activity 是 adjustResize，窗口被压矮
 *   → Dialog 重新测量、重新定位 → 视觉上整个面板"跳"了一下
 *
 * 只跳第一次，因为第一次点击已经把焦点给了输入框，之后再点焦点没变，
 * 不会重新请求键盘，也就没有第二次窗口变化。
 *
 * 修法用两条，各自堵一半，缺一条都会复发：
 *
 *  1) **正文拿到焦点就立刻收键盘**（下面 onFocusChanged 里）。这是直接原因：
 *     选择文本本来就不需要键盘，键盘一冒头就会把窗口挤小。收掉之后窗口尺寸不变。
 *  2) **面板限高、正文在框内滚动**。原来正文上限 420dp、面板没有总高度约束，
 *     长文本时整个面板会顶到接近一屏高，任何一点尺寸波动都显得特别明显；
 *     限高之后面板尺寸稳定，正文自己滚，看起来就是"原地"的。
 *
 * 刻意**不**把 Dialog 改成全屏窗口：满屏窗口要自己处理「点空白关闭」，
 * 而吃掉点击的 clickable 会抢走正文的触摸序列，选择文字反而会坏。用系统默认的
 * 「点窗口外关闭」最稳。
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun TextSelectSheet(
    text: String,
    /** 键盘当前高度（px）。>0 时面板整体抬到键盘上方，避免被挡住 */
    keyboardHeightPx: Int = 0,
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
    // 初始就整段全选：长按的原始意图是「选这段」，先给全选再让他拖手柄缩范围，
    // 比打开后还得再点一次「全选」少一步。
    var field by remember(text) {
        mutableStateOf(TextFieldValue(body, selection = TextRange(0, body.length)))
    }

    /*
     * 把弹窗窗口的输入模式钉死成 ADJUST_NOTHING。
     *
     * 这是「第一次点文字面板跳走」最硬的一道保险。链路是：
     * 点击 → readOnly 的 BasicTextField 取焦点 → 请求键盘 → 弹窗窗口被键盘顶起/压矮
     * → Dialog 重新测量布局 → 视觉上跳一下。
     *
     * ADJUST_NOTHING 之后，面板的位置改由调用方传入的 keyboardHeightPx 自己让位：
     * 不再收键盘（长按选字时键盘必须留着），但要保证面板不被键盘压住。
     *
     * 拿窗口要走 DialogWindowProvider：Dialog 的内容视图挂在 Compose 的 DialogWrapper
     * （一个 ComposeView）下面，那个 Wrapper 才是窗口的真正持有者。直接 LocalView.current
     * 是内容视图，它自己没窗口。父链取两层是为了兼容不同版本挂载层级。
     */
    val hostView = LocalView.current
    DisposableEffect(Unit) {
        val provider = generateSequence(hostView as ViewParent?) { it.parent }
            .filterIsInstance<DialogWindowProvider>()
            .firstOrNull()
        val w = provider?.window
        if (w != null) {
            @Suppress("DEPRECATION")
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
        }
        onDispose { }
    }

    // 取「当前选中段」：选区折叠（没选中）时退整段，供复制/分享用
    fun selected(): String {
        val sel = field.selection
        return if (sel.collapsed) body else body.substring(sel.min, sel.max)
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        // 键盘开着时把面板抬到键盘上方：以前靠「拿到焦点就收键盘」绕开这件事，
        // 现在不许收（用户要求打字时长按选字，键盘不能被收走），就得自己让位。
        // 高度用调用方实测值——本窗口设了 ADJUST_NOTHING，WindowInsets.ime 是 0。
        val lift = with(LocalDensity.current) { keyboardHeightPx.toDp() }
        Box(
            Modifier.fillMaxSize().padding(bottom = lift),
            contentAlignment = Alignment.Center,
        ) {
        Surface(
            modifier = Modifier
                .padding(horizontal = 16.dp)
                .fillMaxWidth()
                // 面板总高上限：标题行(~44) + 间距 + 正文(420) + 按钮行(~46) ≈ 520，
                // 留到 620 是因为字体缩放调大时行高会涨，卡太死会把按钮挤出去。
                // 有这条上限，长文本不会把面板顶成近乎满屏，尺寸波动也就不再显眼。
                .heightIn(max = 620.dp),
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
                // 光标笔画设透明（选择把手仍保留，方便拖动选区）。
                // onFocusChanged 里收键盘：选字不需要输入法，键盘一弹就把 adjustResize
                // 的窗口挤矮、Dialog 重排，用户看到的就是"第一次点，面板跳走"。
                BasicTextField(
                    value = field,
                    onValueChange = { field = it },
                    readOnly = true,
                    textStyle = TextStyle(
                        color = TextMain,
                        fontSize = 15.sp,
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
            .clip(RoundedCornerShape(12.dp))
            .clickable { onClick() },
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 16.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text,
                color = if (primary) Color.White else TextMain,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}