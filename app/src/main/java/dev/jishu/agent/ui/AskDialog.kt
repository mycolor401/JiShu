package dev.jishu.agent.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 模型提问弹窗（ask_user 工具）。
 *
 * 和审批弹窗一样必须挂在根级：工具在这头 suspend，用户在那头不答复就会一直挂着。
 * 区别是这里要的不是「行/不行」，而是一个具体答案 —— 选项按钮 + 自定义输入。
 */
@Composable
fun AskDialog(state: AppState) {
    val q = state.approvalState.ask ?: return

    AlertDialog(
        onDismissRequest = { state.skipAsk() },
        containerColor = Card,
        shape = RoundedCornerShape(24.dp),
        title = {
            Column {
                Text(
                    "机枢想确认一下",
                    color = TextMain,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                )
                Row(
                    Modifier.padding(top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    JChip("等待你的回答", AccentDeep, AccentSoft)
                    if (q.timeoutSec > 0) {
                        Text(
                            "  ${q.timeoutSec}s 后自动跳过",
                            color = TextDim,
                            fontSize = 11.sp,
                        )
                    }
                }
            }
        },
        text = {
            Column(
                Modifier
                    .heightIn(max = 380.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                Text(
                    q.prompt,
                    color = TextMain,
                    fontSize = 15.sp,
                    lineHeight = 20.sp,
                )

                if (q.options.isNotEmpty()) {
                    Column(
                        Modifier.padding(top = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        q.options.forEach { opt ->
                            Surface(
                                color = CardAlt,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    // clip 必须在 clickable 之前：涟漪画在矩形 bounds 上，
                                    // 不裁会在 12dp 圆角外露出四个方角
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable { state.answerAsk(opt) },
                            ) {
                                Text(
                                    opt,
                                    color = AccentDeep,
                                    fontSize = 15.sp,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
                                )
                            }
                        }
                    }
                }

                if (q.allowCustom) {
                    OutlinedTextField(
                        value = state.approvalState.askCustom,
                        onValueChange = { state.approvalState.askCustom = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 14.dp),
                        placeholder = {
                            Text(
                                if (q.options.isEmpty()) "输入你的回答" else "或者自己写一个答案",
                                color = TextDim,
                                fontSize = 13.sp,
                            )
                        },
                        textStyle = androidx.compose.ui.text.TextStyle(
                            color = TextMain,
                            fontSize = 15.sp,
                        ),
                        singleLine = false,
                        maxLines = 4,
                        shape = RoundedCornerShape(12.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = AccentDeep,
                            unfocusedBorderColor = Line,
                            cursorColor = AccentDeep,
                            focusedContainerColor = CardAlt,
                            unfocusedContainerColor = CardAlt,
                        ),
                    )
                }
            }
        },
        confirmButton = {
            if (q.allowCustom || q.options.isEmpty()) {
                JButton(
                    "回答",
                    onClick = {
                        val t = state.approvalState.askCustom.trim()
                        if (t.isNotEmpty()) state.answerAsk(t)
                    },
                )
            }
        },
        dismissButton = {
            TextButton(onClick = { state.skipAsk() }) {
                Text("跳过", color = TextSub, fontSize = 13.sp)
            }
        },
    )
}
