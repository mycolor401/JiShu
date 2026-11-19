# -*- coding: utf-8 -*-
"""对话页：输入框上方快捷指令面板 + 页面底部余额条"""
import io

p = 'app/src/main/java/dev/jishu/agent/ui/ChatScreen.kt'
s = io.open(p, encoding='utf-8').read()
orig = s

# ---------- import ----------
if 'core.QuickCommand' not in s:
    s = s.replace('import dev.jishu.agent.core.Role',
                  'import dev.jishu.agent.core.QuickCommand\nimport dev.jishu.agent.core.Role', 1)

# ---------- 进入页面时查一次余额 ----------
anchor = '''    LaunchedEffect(itemCount, state.streamingText.length) {'''
assert anchor in s
s = s.replace(anchor,
'''    // 进对话页顺手查一次余额（内部有 30 秒节流，来回切页不会反复打接口）
    LaunchedEffect(Unit) { state.refreshBalance() }

''' + anchor, 1)

# ---------- Composer 上方插快捷指令面板，下方插余额条 ----------
old = '''        Composer(
            value = input,'''
new = '''        QuickBar(
            quicks = remember { state.prefs.quickCommands },
            onPick = { q ->
                // 只填入输入框，不直接发送；输入框已有内容就换行追加，避免把正在写的东西冲掉
                input = if (input.isBlank()) q.content else input.trimEnd() + "\\n" + q.content
            },
        )

        Composer(
            value = input,'''
assert old in s
s = s.replace(old, new, 1)

old2 = '''                    state.send(t, atts)
                    input = ""
                    atts = emptyList()
                }
            },
        )
    }
'''
new2 = '''                    state.send(t, atts)
                    input = ""
                    atts = emptyList()
                }
            },
        )

        BalanceBar(state)
    }
'''
assert old2 in s
s = s.replace(old2, new2, 1)

# ---------- 组件实现，追加在 AttachChip 之前 ----------
anchor3 = '''/** 待发附件的小方片：图片给缩略图，文件给类型标签。右上角的 × 单独可点。 */'''
assert anchor3 in s
comp = '''/** 输入框上方的快捷指令条：点一下把预设文本填进输入框，不发送。 */
@Composable
private fun QuickBar(quicks: List<QuickCommand>, onPick: (QuickCommand) -> Unit) {
    if (quicks.isEmpty()) return
    LazyRow(
        Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 9.dp, bottom = 1.dp),
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        items(quicks.size) { i ->
            val q = quicks[i]
            Surface(
                color = AccentSoft,
                shape = RoundedCornerShape(999.dp),
                modifier = Modifier.clickable { onPick(q) },
            ) {
                Text(
                    q.label.ifBlank { "未命名" },
                    color = AccentDeep,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                )
            }
        }
    }
}

/**
 * 页面最下方的余额条。只有 DeepSeek 这类提供公开余额接口的厂商才显示；
 * 其它厂商直接不占位置，也不编一个假数字出来。
 */
@Composable
private fun BalanceBar(state: AppState) {
    if (!state.balanceSupported()) return
    val b = state.balance
    val err = state.balanceError
    val label = when {
        b != null && b.available -> "账户余额 ${b.display()}"
        b != null -> "余额 ${b.display()}（不可用）"
        state.balanceLoading -> "正在查询余额…"
        err.isNotEmpty() -> "余额查询失败：$err"
        else -> "点右侧可查账户余额"
    }
    val tone = if (b == null && err.isNotEmpty()) Warn else TextDim
    Row(
        Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, top = 5.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = tone, fontSize = 10.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (b != null) {
            Text(
                "· " + agoText(state.balanceAt),
                color = TextDim,
                fontSize = 10.5.sp,
                modifier = Modifier.padding(start = 4.dp),
            )
        }
        Box(Modifier.weight(1f))
        Text(
            if (state.balanceLoading) "刷新中" else "刷新",
            color = if (state.balanceLoading) TextDim else AccentDeep,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.clickable(enabled = !state.balanceLoading) { state.refreshBalance(true) },
        )
    }
}

/** 把时间戳说成「刚刚 / 3 分钟前 / 2 小时前」 */
private fun agoText(at: Long): String {
    if (at <= 0L) return ""
    val d = System.currentTimeMillis() - at
    return when {
        d < 60_000L -> "刚刚"
        d < 3_600_000L -> "${d / 60_000L} 分钟前"
        else -> "${d / 3_600_000L} 小时前"
    }
}

''' + anchor3
s = s.replace(anchor3, comp, 1)

io.open(p, 'w', encoding='utf-8').write(s)
print('patched, delta:', len(s) - len(orig))
