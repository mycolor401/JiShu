# -*- coding: utf-8 -*-
"""设置页改造：系统提示词独立卡片 + 快捷指令管理 + 去掉冗余保存按钮"""
import io, sys

p = 'app/src/main/java/dev/jishu/agent/ui/SettingsScreen.kt'
s = io.open(p, encoding='utf-8').read()
orig = s

# ---------- 1. import ----------
if 'material.icons.outlined.Delete' not in s:
    s = s.replace(
        'import androidx.compose.material.icons.filled.Check\n',
        'import androidx.compose.material.icons.filled.Check\n'
        'import androidx.compose.material.icons.outlined.Delete\n', 1)

# ---------- 2. 智能体卡片里删掉「附加系统提示」 ----------
old_extra = '''                JHint("超过阈值会自动压缩早期对话，只保留摘要 + 最近消息。")
                JField(
                    "附加系统提示", extra, { extra = it },
                    placeholder = "例如：回答尽量简短，先给结论",
                    singleLine = false, maxLines = 3,
                )
            }'''
new_extra = '''                JHint("超过阈值会自动压缩早期对话，只保留摘要 + 最近消息。")
            }'''
assert old_extra in s, 'extra field not found'
s = s.replace(old_extra, new_extra, 1)

# ---------- 3. 容器前缀补即时保存 ----------
old_proot = '''                JField(
                    "容器前缀（可选）", proot, { proot = it },
                    placeholder = "proot-distro login ubuntu --",
                )'''
new_proot = '''                JField(
                    "容器前缀（可选）", proot, { proot = it; p.prootPrefix = it },
                    placeholder = "proot-distro login ubuntu --",
                )'''
assert old_proot in s, 'proot field not found'
s = s.replace(old_proot, new_proot, 1)

# ---------- 4. 在「智能体」分组前插入两个新分组 ----------
anchor = '''            /* ---------------- 智能体 ---------------- */'''
assert anchor in s

new_groups = '''            /* ---------------- 系统提示词 ---------------- */
            JGroupLabel("系统提示词")
            JCard {
                JCardTitle("长期生效的额外要求")
                JField(
                    "", extra, { extra = it; p.systemExtra = it },
                    placeholder = "例如：回答先给结论再解释；删文件前先列清单让我确认",
                    singleLine = false, maxLines = 6,
                )
                JHint("追加在内置系统提示之后，每轮对话都带上。内置部分（工具协议、运行环境）固定不动，避免把工具调用改坏。")
                if (extra.isNotBlank()) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        JButton("清空", kind = JBtn.Ghost, small = true) {
                            extra = ""
                            p.systemExtra = ""
                        }
                    }
                }
            }

            /* ---------------- 快捷指令 ---------------- */
            JGroupLabel("快捷指令")
            JCard {
                JCardTitle("对话页常用指令（${quickList.size} 条）") {
                    JButton("添加", kind = JBtn.Secondary, small = true) {
                        editQuick = QuickCommand(label = "", content = "")
                    }
                }
                if (quickList.isEmpty()) {
                    JHint("还没有快捷指令。添加后会显示在对话页输入框上方，点一下即填入输入框。")
                } else {
                    quickList.forEachIndexed { i, q ->
                        if (i > 0) JDivider()
                        JListRow(
                            title = q.label.ifBlank { "未命名" },
                            subtitle = q.content.replace("\\n", " ").take(64),
                            onClick = { editQuick = q },
                        ) {
                            JIconButton(
                                Icons.Outlined.Delete, "删除",
                                tint = Danger, bg = DangerSoft, border = Color.Transparent,
                            ) {
                                p.deleteQuickCommand(q.id)
                                quickList = p.quickCommands
                            }
                        }
                    }
                }
                JHint("点某一条可以修改；对话页里点一下只填入输入框，不会直接发送。")
            }

'''
s = s.replace(anchor, new_groups + anchor, 1)

# ---------- 5. 去掉底部保存按钮 ----------
old_btn = '''            JButton(
                "保存设置",
                modifier = Modifier.fillMaxWidth(),
                onClick = { persist(); app.notice = "设置已保存" },
            )'''
new_btn = '''            JHint("以上设置改完立即生效并自动保存，无需点保存。")'''
assert old_btn in s, 'save button not found'
s = s.replace(old_btn, new_btn, 1)

# ---------- 6. 插入 QuickEditor 弹窗渲染 ----------
anchor2 = '''    /* ---------------- 定时任务日志弹窗 ---------------- */'''
assert anchor2 in s
quick_render = '''    /* ---------------- 快捷指令编辑弹窗 ---------------- */
    editQuick?.let { origin ->
        QuickEditorDialog(
            initial = origin,
            isNew = quickList.none { it.id == origin.id },
            onDismiss = { editQuick = null },
            onSave = { edited ->
                p.upsertQuickCommand(edited)
                quickList = p.quickCommands
                editQuick = null
            },
            onDelete = if (quickList.any { it.id == origin.id }) {
                {
                    p.deleteQuickCommand(origin.id)
                    quickList = p.quickCommands
                    editQuick = null
                }
            } else null,
        )
    }

'''
s = s.replace(anchor2, quick_render + anchor2, 1)

# ---------- 7. 文件末尾追加弹窗组件 ----------
dialog = '''
/* ---------------- 快捷指令编辑弹窗 ---------------- */

@Composable
private fun QuickEditorDialog(
    initial: QuickCommand,
    isNew: Boolean,
    onDismiss: () -> Unit,
    onSave: (QuickCommand) -> Unit,
    onDelete: (() -> Unit)?,
) {
    var label by remember { mutableStateOf(initial.label) }
    var content by remember { mutableStateOf(initial.content) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Card,
        shape = RoundedCornerShape(24.dp),
        title = {
            Text(
                if (isNew) "添加快捷指令" else "编辑快捷指令",
                color = TextMain, fontSize = 17.sp, fontWeight = FontWeight.Bold,
            )
        },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                JField("按钮名称", label, { label = it }, "看屏幕")
                Spacer(Modifier.height(10.dp))
                JField(
                    "指令内容", content, { content = it },
                    placeholder = "看看我当前屏幕上是什么，用一句话说明。",
                    singleLine = false, maxLines = 6,
                )
                JHint("点一下按钮会把这段文字填进输入框，你可以改完再发送。名称留空会显示为「未命名」。")
            }
        },
        confirmButton = {
            JButton("保存", small = true) {
                onSave(
                    initial.copy(
                        label = label.trim().ifBlank { "未命名" },
                        content = content.trim(),
                    )
                )
            }
        },
        dismissButton = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (onDelete != null) {
                    TextButton(onClick = onDelete) { Text("删除", color = Danger, fontSize = 12.sp) }
                }
                TextButton(onClick = onDismiss) { Text("取消", color = TextSub, fontSize = 12.sp) }
            }
        },
    )
}
'''
s = s.rstrip() + '\n' + dialog

io.open(p, 'w', encoding='utf-8').write(s)
print('patched, delta bytes:', len(s) - len(orig))
