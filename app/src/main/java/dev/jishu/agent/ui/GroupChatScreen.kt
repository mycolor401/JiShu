package dev.jishu.agent.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.widget.Toast
import androidx.compose.ui.window.Dialog

/** 群聊页（模块五）：无群显示群列表+建群，进了群显示多角色对话 + 发言调度 */
@Composable
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
fun GroupChatScreen(app: AppState, onBack: () -> Unit) {
    val g = app.chars.activeGroup()
    // 群聊消息页逐级返回：先回群列表，不直接冒泡到根级退回能力页
    // （之前一按返回就从群聊消息直接跳回能力页，跳过群列表）
    BackHandler(enabled = g != null) { app.chars.closeGroup() }
    var creating by remember { mutableStateOf(false) }
    var input by remember { mutableStateOf("") }
    // 长按角色消息弹出的"只问他"菜单：记下点了哪条消息的角色
    var askTarget by remember { mutableStateOf<GroupMsg?>(null) }
    var toastMsg by remember { mutableStateOf<String?>(null) }
    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedTextColor = TextMain, unfocusedTextColor = TextMain,
        focusedBorderColor = Accent, unfocusedBorderColor = Line,
        cursorColor = Accent,
    )

    Column(Modifier.fillMaxSize().background(Bg)) {
        // 顶栏：返回 + 标题 + 调度切换
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("‹ 返回", color = TextMain, fontSize = 14.sp, modifier = Modifier.clickable { if (g != null) app.chars.closeGroup() else onBack() }.padding(6.dp))
            Text(g?.name ?: "群聊", color = TextMain, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f).padding(start = 8.dp))
            if (g != null) {
                Text(
                    "导出",
                    color = TextSub,
                    fontSize = 12.sp,
                    modifier = Modifier
                        .clickable {
                            val path = app.exportGroupMarkdown()
                            toastMsg = if (path != null) "已导出：$path" else "导出失败"
                        }
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                )
            }
            if (g != null) {
                listOf("round" to "轮替x2", "mention" to "@点名", "summary" to "圆桌", "smart" to "智能").forEach { (m, label) ->
                    Text(
                        label,
                        color = if (g.mode == m) Accent else TextDim,
                        fontSize = 12.sp,
                        modifier = Modifier.clickable { app.chars.setGroupMode(m) }.padding(horizontal = 6.dp),
                    )
                }
            }
        }

        if (g == null) {
            // 群组列表
            if (app.chars.groups.isEmpty()) {
                Text("还没有群聊，用几个角色建一个群，让它们轮流/被点名发言。", color = TextDim, fontSize = 12.sp, modifier = Modifier.padding(16.dp))
            } else {
                LazyColumn(Modifier.weight(1f).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(app.chars.groups, key = { it.id }) { gr ->
                        val names = gr.characterIds.mapNotNull { cid -> app.chars.characters.firstOrNull { it.id == cid }?.name }
                        JCard(onClick = { app.chars.openGroup(gr.id) }) {
                            Text(gr.name, color = TextMain, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                            JHint("成员：" + names.joinToString("、"))
                            if (gr.scenario.isNotBlank()) JHint("设定：" + gr.scenario)
                            Text("删除", color = Danger, fontSize = 12.sp, modifier = Modifier.clickable { app.chars.deleteGroup(gr.id) }.padding(top = 2.dp))
                        }
                    }
                }
            }
            JButton("+ 新建群聊", kind = JBtn.Primary, modifier = Modifier.padding(16.dp), onClick = { creating = true })
        } else {
            // 群聊消息
            LazyColumn(Modifier.weight(1f).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(app.chars.groupMessages) { m ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .combinedClickable(
                                onClick = { },
                                onLongClick = { if (!m.isUser && m.characterId.isNotBlank()) askTarget = m },
                            ),
                        verticalAlignment = Alignment.Top,
                    ) {
                        if (!m.isUser) {
                            Text(m.avatar, fontSize = 22.sp)
                            Column(Modifier.weight(1f).padding(start = 8.dp)) {
                                Text(m.name, color = Accent, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                                Text(m.content, color = TextMain, fontSize = 14.sp)
                            }
                        } else {
                            Spacer(Modifier.weight(1f))
                            Column(horizontalAlignment = Alignment.End) {
                                Text("我", color = TextDim, fontSize = 11.sp)
                                Text(m.content, color = TextMain, fontSize = 14.sp)
                            }
                        }
                    }
                }
                if (app.chars.groupSpeaking) {
                    item { Text("思考中…", color = TextDim, fontSize = 12.sp) }
                }
                // 发言失败不再静默：显式兜一行红字，点一下消掉（不进历史，不污染下一轮 prompt）
                app.chars.groupError?.let { err ->
                    item {
                        Text(
                            "⚠ $err（点此关闭）",
                            color = Danger,
                            fontSize = 12.sp,
                            modifier = Modifier.fillMaxWidth().clickable { app.chars.clearGroupError() }.padding(vertical = 4.dp),
                        )
                    }
                }
            }
            // 输入框
            Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    placeholder = { Text(if (g.mode == "mention") "输入 @角色名 内容" else "说点什么…", color = TextDim) },
                    modifier = Modifier.weight(1f),
                    colors = fieldColors,
                )
                JButton("发送", small = true, kind = JBtn.Primary, modifier = Modifier.padding(start = 8.dp), enabled = !app.chars.groupSpeaking && input.isNotBlank(), onClick = { app.groupSpeak(input); input = "" })
            }
        }
    }

    if (creating) {
        GroupCreateDialog(app = app, onClose = { creating = false })
    }

    // 长按角色消息 → "只问他"：单点追问，不触发群聊连发
    askTarget?.let { target ->
        GroupAskDialog(app = app, target = target, onClose = { askTarget = null })
    }

    // 导出结果等一次性提示
    toastMsg?.let { msg ->
        LaunchedEffect(msg) {
            Toast.makeText(app.ctx, msg, Toast.LENGTH_LONG).show()
            toastMsg = null
        }
    }
}

/** 建群对话框：群名 + 角色多选（至少 2 个） */
@Composable
private fun GroupCreateDialog(app: AppState, onClose: () -> Unit) {
    var name by remember { mutableStateOf("") }
    var picked by remember { mutableStateOf(setOf<String>()) }
    var scenario by remember { mutableStateOf("") }
    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedTextColor = TextMain, unfocusedTextColor = TextMain,
        focusedBorderColor = Accent, unfocusedBorderColor = Line,
        cursorColor = Accent,
    )
    Dialog(onDismissRequest = onClose) {
        Column(
            Modifier.fillMaxWidth().background(Card, RoundedCornerShape(16.dp)).padding(16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("新建群聊", color = TextMain, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("群名称") }, singleLine = true, colors = fieldColors, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(
                value = scenario,
                onValueChange = { scenario = it },
                label = { Text("群设定 / 场景（可选）") },
                placeholder = { Text("如：深夜大排档，三个老朋友在撸串聊天", color = TextDim) },
                minLines = 2,
                colors = fieldColors,
                modifier = Modifier.fillMaxWidth(),
            )
            Text("选角色（至少 2 个）", color = TextSub, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            app.chars.characters.forEach { c ->
                val on = c.id in picked
                Row(Modifier.fillMaxWidth().clickable { picked = if (on) picked - c.id else picked + c.id }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (on) "☑" else "☐", color = if (on) Accent else TextDim, fontSize = 16.sp)
                    Text(c.avatar + " " + c.name, color = TextMain, fontSize = 14.sp, modifier = Modifier.padding(start = 8.dp))
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                JButton("取消", small = true, kind = JBtn.Ghost, onClick = onClose)
                JButton("建群", small = true, kind = JBtn.Primary, modifier = Modifier.padding(start = 8.dp), enabled = name.isNotBlank() && picked.size >= 2, onClick = { app.chars.createGroup(name.trim(), picked.toList(), scenario = scenario); onClose() })
            }
        }
    }
}

/** 长按角色消息的"只问他"对话框：单点追问，不触发群聊连发 */
@Composable
private fun GroupAskDialog(app: AppState, target: GroupMsg, onClose: () -> Unit) {
    var text by remember { mutableStateOf("") }
    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedTextColor = TextMain, unfocusedTextColor = TextMain,
        focusedBorderColor = Accent, unfocusedBorderColor = Line,
        cursorColor = Accent,
    )
    Dialog(onDismissRequest = onClose) {
        Column(
            Modifier.fillMaxWidth().background(Card, RoundedCornerShape(16.dp)).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("只问 ${target.name}", color = TextMain, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Text(
                target.content.take(60) + if (target.content.length > 60) "…" else "",
                color = TextDim, fontSize = 12.sp,
            )
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text("追问内容") },
                minLines = 2,
                colors = fieldColors,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                JButton("取消", small = true, kind = JBtn.Ghost, onClick = onClose)
                JButton(
                    "追问", small = true, kind = JBtn.Primary,
                    modifier = Modifier.padding(start = 8.dp),
                    enabled = text.isNotBlank(),
                    onClick = { app.groupAsk(target.characterId, text.trim()); onClose() },
                )
            }
        }
    }
}
