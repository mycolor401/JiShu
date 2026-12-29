package dev.jishu.agent.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 模型提问卡片（ask_user 工具）。
 *
 * **为什么从全屏 Dialog 改成对话页里的流内卡片**：
 * 旧版 AskDialog 是个 Dialog，盖住对话内容——用户点选项的时候看不到机枢刚才说了什么，
 * 而回答又恰恰依赖那段上下文（「选哪个方案」得先看方案写的是什么）。
 * 现在它固定在消息流下方、输入框上方（和快捷指令条同一个槽位），聊天内容全程可见。
 *
 * 三条硬约束（改这里之前先读）：
 *  1) **不能跟着键盘收起**。QuickBar 有 `if (!keyboardOpen)`，这张卡绝对不能加——
 *     用户点输入框想打字时选项全消失，那是灾难。所以由 ChatScreen 无条件渲染。
 *  2) **按会话过滤**。卡片画在对话流里，会话 A 的提问不能显示在会话 B 上，
 *     否则用户一点就把答案喂给了错的引擎（见 AskBus.Ask.sessionId）。
 *     未知 sessionId（0，老调用方）时不过滤，退化成「当前会话显示」。
 *  3) **倒计时读 askRemainSec**，不是 q.timeoutSec —— 后者是初始值，永远不动。
 */
@Composable
internal fun AskCard(
    state: AppState,
    modifier: Modifier = Modifier,
    /*
     * 整张卡的总高度上限，由 ChatScreen 按「外层可用高度 − 顶栏 − 输入区」算出来传进来。
     *
     * 不传（Unspecified）时等于没有上限——那条路会踩下面这个坑，调用方一定要传。
     *
     * 【为什么必须有总高度上限】
     * 对话页的列里，MessageList 是 weight(1f)（权重项最后测量），而 AskCard 与底部
     * 输入区都是**非权重项，按声明顺序测量**，且 Compose 给后测子项的最大高度 =
     * 父级剩余高度（RowColumn 的 fixedSpace 扣减法）——最后父约束会把子项 clamp 掉。
     * 键盘一弹（adjustResize 把窗口压矮），卡片先把高度吃满，轮到 Composer 时剩余
     * 高度只剩几十 dp，38dp 的按钮圈和里面的 Icon 就被压成扁条（用户实测截图）。
     * 有了上限，卡片自己在内部收缩滚动，输入区永远拿到完整高度。
     */
    maxHeight: Dp = Dp.Unspecified,
) {
    val q = state.approvalState.ask ?: return
    val sid = q.sessionId
    if (sid > 0L && sid != state.session.sessionId) return

    // 「其他…」展开态按提问 id 记忆：换了一问自动收起，不会残留上一题的草稿界面。
    // 没有选项时（纯开放提问）直接展开输入框 —— 那种场合让用户先点一下「其他…」
    // 才能打字是多余的一步。
    var customOpen by remember(q.id) { mutableStateOf(q.options.isEmpty() && q.allowCustom) }
    val remain = state.approvalState.askRemainSec
    // 第一个选项量出来的真实高度（见选项区的 heightIn）
    val density = LocalDensity.current
    var optHeight by remember(q.id) { mutableStateOf(0.dp) }

    // 用 isNaN 判 Unspecified：Dp.Unspecified 内部就是 NaN，别指望 == 比较
    val bounded = !maxHeight.value.isNaN()
    Surface(
        modifier = modifier
            .fillMaxWidth()
            // heightIn 写在 padding 之前：上限是「整张卡含 6+6=12dp 上下边距」的总高，
            // 卡的实际内容区 = 上限 − 12dp。调用方按这个口径算 maxHeight 即可。
            .then(if (bounded) Modifier.heightIn(max = maxHeight) else Modifier)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        color = Card,
        shape = RoundedCornerShape(16.dp),
        shadowElevation = 2.dp,
    ) {
        Column(
            Modifier
                .padding(11.dp)
                /*
                 * 有上限时整卡可滚：内容超出就滚动，绝不把高度转嫁给下面的输入区。
                 * 这里会出现「外层滚动 + prompt / 选项内层滚动」的嵌套，是刻意接受的：
                 * 只有窗口被键盘压到极矮（上限远小于内容）时外层才会真的滚动，
                 * 平时内层 64dp / 两个选项的口径先吃掉，手感与改动前一致。
                 */
                .then(if (bounded) Modifier.verticalScroll(rememberScrollState()) else Modifier)
        ) {
            // ---- 头：状态标签 + 倒计时 ----
            Row(verticalAlignment = Alignment.CenterVertically) {
                JChip("机枢想确认一下", TextSub, CardAlt)
                if (remain > 0) {
                    Text(
                        "  ${remain}s 后自动跳过",
                        color = TextDim,
                        fontSize = 11.sp,
                    )
                }
            }

            Spacer(Modifier.height(6.dp))

            /*
             * 限高的口径（用户实测反馈「卡片太高了」后收过一轮）：
             * 整张卡此前约占屏幕 47%，把消息区挤得只剩一条缝。
             * 现在 prompt 只给 3 行（64dp）、选项区 2 个两项（112dp），
             * 总高约 35% 屏；内容更长就自己滚动，不横向占屏。
             */
            // ---- 问题正文 ----
            // 限高 + 可滚：prompt 偶尔很长（带方案说明），不能把消息区挤没
            Text(
                q.prompt,
                color = TextMain,
                fontSize = 14.sp,
                lineHeight = 20.sp,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 64.dp)
                    .verticalScroll(rememberScrollState()),
            )

            // ---- 选项：每项两行（粗体标题 + 灰字说明），整块限高可滚 ----
            if (q.options.isNotEmpty()) {
                Spacer(Modifier.height(7.dp))
                /*
                 * 选项区高度 = **正好两个选项**（多的滑动看）。
                 *
                 * 不写死 dp：选项高度由字号和系统字体缩放决定，写死 112dp 时
                 * 「2 个 + 第 3 个露头」，再改字号就变成「2 个半」或「1 个半」——
                 * 每次都得重新量。这里量第一个选项的真实高度，乘 2 加间距就是上限，
                 * 字体调大调小都还是整齐的两个。
                 */
                Column(
                    Modifier
                        .fillMaxWidth()
                        .then(
                            if (optHeight > 0.dp) Modifier.heightIn(max = optHeight * 2 + 5.dp)
                            else Modifier.heightIn(max = 98.dp)
                        )
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    q.options.forEachIndexed { optIdx, raw ->
                        val (title, desc) = dev.jishu.agent.core.AskBus.splitOption(raw)
                        Surface(
                            color = CardAlt,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                // clip 在 clickable 之前：否则涟漪会露出圆角外的方角
                                .clip(RoundedCornerShape(10.dp))
                                // 量第一个选项的高度，用来算「正好两个」的上限
                                .then(
                                    if (optIdx == 0) Modifier.onGloballyPositioned { p ->
                                        val h = with(density) { p.size.height.toDp() }
                                        if (h != optHeight) optHeight = h
                                    } else Modifier
                                )
                                // 点选项即回答：回传标题（没有说明时就是整串原文）
                                .clickable { state.answerAsk(title) },
                        ) {
                            Column(Modifier.padding(horizontal = 11.dp, vertical = 7.dp)) {
                                Text(
                                    title,
                                    color = TextMain,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                                if (desc.isNotEmpty()) {
                                    Text(
                                        desc,
                                        color = TextSub,
                                        fontSize = 12.sp,
                                        lineHeight = 16.sp,
                                        modifier = Modifier.padding(top = 1.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // ---- 自定义回答：点「其他…」才展开，平时不占地方 ----
            if (q.allowCustom && customOpen) {
                Spacer(Modifier.height(9.dp))
                OutlinedTextField(
                    value = state.approvalState.askCustom,
                    onValueChange = { state.approvalState.askCustom = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = {
                        Text(
                            if (q.options.isEmpty()) "输入你的回答" else "或者自己写一个答案",
                            color = TextDim,
                            fontSize = 13.sp,
                        )
                    },
                    textStyle = androidx.compose.ui.text.TextStyle(
                        color = TextMain,
                        fontSize = 14.sp,
                    ),
                    singleLine = false,
                    maxLines = 3,
                    shape = RoundedCornerShape(11.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = TextMain.copy(alpha = 0.35f),
                        unfocusedBorderColor = Line,
                        cursorColor = Accent,
                        focusedContainerColor = CardAlt,
                        unfocusedContainerColor = CardAlt,
                    ),
                )
            }

            Spacer(Modifier.height(8.dp))

            // ---- 按钮行：统一 JButton（同形状同高），不用 TextButton 混搭 ----
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                JButton(
                    "跳过",
                    modifier = Modifier.weight(1f),
                    kind = JBtn.Ghost,
                    small = true,
                    onClick = { state.skipAsk() },
                )
                if (q.allowCustom && !customOpen) {
                    JButton(
                        "其他…",
                        modifier = Modifier.weight(1f),
                        kind = JBtn.Secondary,
                        small = true,
                        onClick = { customOpen = true },
                    )
                }
                if (q.allowCustom && customOpen) {
                    JButton(
                        "回答",
                        modifier = Modifier.weight(1f),
                        kind = JBtn.Primary,
                        small = true,
                        enabled = state.approvalState.askCustom.isNotBlank(),
                        onClick = {
                            val t = state.approvalState.askCustom.trim()
                            if (t.isNotEmpty()) state.answerAsk(t)
                        },
                    )
                }
            }
        }
    }
}
