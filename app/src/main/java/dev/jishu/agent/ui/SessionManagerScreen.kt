package dev.jishu.agent.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 会话管理全屏二级页（取代旧的「会话」弹窗）：
 * 从会话抽屉「管理全部会话 · 置顶 · 归档」进入，返回回主屏。
 *
 * 功能与旧弹窗一一对应：搜索、全部/已归档筛选、点行切换会话、行尾 ⋮ 菜单
 * （重命名 / 置顶 / 归档 / 绑定角色 / 导出 / 删除）、右上「新对话」。
 * 顶栏按新方案不再显示大标题：← + 一行「N 个会话 · 已归档 M」状态摘要。
 */
@Composable
fun SessionManagerScreen(state: AppState, onBack: () -> Unit) {
    val p = state.prefs
    var q by remember { mutableStateOf("") }
    // 0 = 活跃会话（默认，不含已归档），1 = 已归档
    var filter by remember { mutableStateOf(0) }
    var renamingId by remember { mutableStateOf<Long?>(null) }
    var renameText by remember { mutableStateOf("") }
    var bindingId by remember { mutableStateOf<Long?>(null) }
    var deleteTarget by remember { mutableStateOf<Long?>(null) }

    val all = remember(q, state.sessionMetas) { state.searchSessions(q) }
    val list = remember(all, filter) {
        all.filter { if (filter == 1) it.meta.archived else !it.meta.archived }
    }
    val activeCount = remember(state.sessionMetas) { state.sessionMetas.count { !it.archived } }
    val archivedCount = remember(state.sessionMetas) { state.sessionMetas.count { it.archived } }
    val fmt = remember { SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()) }

    // 空串 = 该会话跟随全局，直接显示全局当前模型名，让「跟随」在列表里也是可见的
    val modelNameOf: (String) -> String = { raw ->
        val (pid, m) = dev.jishu.agent.core.decodeSessionBinding(raw)
        val prof = p.profiles.firstOrNull { it.id == pid } ?: p.activeProfile
        if (m.isNotBlank() && m != prof.model) "${prof.name} · $m" else prof.name
    }

    fun pick(id: Long) {
        if (id != state.session.sessionId) state.switchSession(id)
        onBack()
    }

    fun bindRole(id: Long, roleId: String) {
        // 只有当前会话能直接改引擎角色；给别的会话绑角色只写库，切过去时生效
        if (id == state.session.sessionId) {
            if (roleId.isBlank()) state.unbindSessionCharacter() else state.bindSessionCharacter(roleId)
        } else {
            state.bindSessionCharacterById(id, roleId)
        }
    }

    val summary = buildString {
        append(activeCount).append(" 个会话 · 已归档 ").append(archivedCount)
        if (q.isNotBlank()) append(" · 命中 ").append(all.size).append(" 个")
    }

    Box(Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        var headerPx by remember { mutableStateOf(with(density) { 56.dp.roundToPx() }) }
        JHeader(
            title = "会话管理",
            subtitle = summary,
            titleSize = 22.sp,
            titleWeight = FontWeight.Bold,
            titleEllipsize = true,
            titleColor = TextMain,
            leading = { JIconButton(Icons.Outlined.ArrowBack, "返回") { onBack() } },
            barAlpha = dev.jishu.agent.core.headerBarAlpha(state.glassCfg.top, state.glassCfg.alpha),
            fadeBottom = state.glassCfg.top,
            modifier = Modifier
                .align(Alignment.TopStart)
                .zIndex(1f)
                .onSizeChanged { headerPx = it.height },
            actions = {
                JButton("新对话", small = true, kind = JBtn.Secondary) {
                    state.newSession()
                    onBack()
                }
            },
        )
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp, end = 16.dp,
                top = with(density) { headerPx.toDp() } + 10.dp,
                bottom = 28.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "search") {
                JField("搜索会话", q, { q = it }, placeholder = "标题或聊天内容里的关键词", modifier = Modifier.fillMaxWidth())
            }
            item(key = "filter") {
                Row(
                    Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    listOf("全部" to 0, "已归档" to 1).forEach { (label, v) ->
                        val on = filter == v
                        JChip(
                            label,
                            fg = if (on) Color.White else TextSub,
                            bg = if (on) AccentDeep else CardAlt,
                        ) { filter = v }
                    }
                    Spacer(Modifier.weight(1f))
                    // 只报当前筛选下的条数，避免「明明有 30 个却只显示 2 个」的困惑
                    Text("${list.size} 个", color = TextDim, fontSize = 11.sp)
                }
            }
            if (list.isEmpty()) {
                item(key = "empty") {
                    Text(
                        if (q.isBlank()) (if (filter == 1) "没有已归档的会话" else "还没有会话")
                        else "没搜到包含「$q」的会话",
                        color = TextDim, fontSize = 13.sp,
                        modifier = Modifier.padding(vertical = 12.dp),
                    )
                }
            } else {
                items(list, key = { it.meta.id }) { hit ->
                    val s = hit.meta
                    val active = s.id == state.session.sessionId
                    var menuOpen by remember(s.id) { mutableStateOf(false) }
                    Surface(
                        color = if (active) AccentSoft else Card,
                        shape = RoundedCornerShape(22.dp),
                        border = BorderStroke(1.dp, if (active) AccentLine else Line),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(22.dp))
                            .clickable { pick(s.id) },
                    ) {
                        Row(
                            Modifier.padding(start = 15.dp, end = 4.dp, top = 12.dp, bottom = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    (if (s.pinned) "📌 " else "") + s.title.ifBlank { "未命名会话" },
                                    color = if (active) AccentDeep else TextMain,
                                    fontSize = 15.sp,
                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    "${fmt.format(Date(s.updatedAt))} · ${s.messageCount} 条 · ${modelNameOf(s.modelProfile)}",
                                    color = TextDim,
                                    fontSize = 12.sp,
                                    modifier = Modifier.padding(top = 2.dp),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (hit.snippet.isNotBlank()) {
                                    ExpandableDesc(hit.snippet, color = TextSub)
                                }
                            }
                            Box {
                                IconButton(
                                    onClick = { menuOpen = true },
                                    modifier = Modifier.size(32.dp),
                                ) {
                                    Icon(
                                        Icons.Filled.MoreVert,
                                        "更多操作",
                                        tint = TextSub,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                                DropdownMenu(
                                    expanded = menuOpen,
                                    onDismissRequest = { menuOpen = false },
                                    containerColor = Card,
                                    shape = CardShape,
                                ) {
                                    DropdownMenuItem(
                                        text = { Text("重命名", fontSize = 13.sp) },
                                        onClick = { menuOpen = false; renamingId = s.id; renameText = s.title },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(if (s.pinned) "取消置顶" else "置顶", fontSize = 13.sp) },
                                        onClick = { menuOpen = false; state.setSessionPinned(s.id, !s.pinned) },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(if (s.archived) "取消归档" else "归档", fontSize = 13.sp) },
                                        onClick = { menuOpen = false; state.setSessionArchived(s.id, !s.archived) },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("绑定角色", fontSize = 13.sp) },
                                        onClick = { menuOpen = false; bindingId = s.id },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("导出", fontSize = 13.sp) },
                                        onClick = { menuOpen = false; state.exportSession(s.id) },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("删除", fontSize = 13.sp, color = Danger) },
                                        onClick = { menuOpen = false; deleteTarget = s.id },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // 重命名弹层：预填当前标题，空标题不落库
    if (renamingId != null) {
        AlertDialog(
            onDismissRequest = { renamingId = null },
            containerColor = Card,
            shape = CardShape,
            title = { Text("重命名会话", fontSize = 15.sp) },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    singleLine = true,
                    label = { Text("会话标题") },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = AccentDeep,
                        cursorColor = AccentDeep,
                    ),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    state.renameSession(renamingId!!, renameText)
                    renamingId = null
                }) { Text("保存", color = AccentDeep) }
            },
            dismissButton = {
                TextButton(onClick = { renamingId = null }) { Text("取消", color = TextDim) }
            },
        )
    }
    // 删除二次确认：与对话页「删除当前会话」一致，不可逆且会清 git 分支与工作副本
    if (deleteTarget != null) {
        val target = state.sessionMetas.firstOrNull { it.id == deleteTarget }
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            containerColor = Card,
            shape = CardShape,
            title = { Text("删除会话？", color = Danger, fontSize = 15.sp, fontWeight = FontWeight.SemiBold) },
            text = {
                Text(
                    "会删除「${target?.title?.ifBlank { "未命名会话" } ?: "该会话"}」的全部消息，并清理它的 git 分支与工作副本，" +
                        "删除后无法恢复。",
                    color = TextSub,
                    fontSize = 13.sp,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val id = deleteTarget
                    deleteTarget = null
                    if (id != null) state.removeSession(id)
                }) { Text("删除", color = Danger, fontSize = 13.sp, fontWeight = FontWeight.Medium) }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text("取消", color = TextSub, fontSize = 13.sp) }
            },
        )
    }
    // 绑角色弹层：列全部角色 + 「默认人格」解绑项
    if (bindingId != null) {
        AlertDialog(
            onDismissRequest = { bindingId = null },
            containerColor = Card,
            shape = CardShape,
            title = { Text("会话绑定角色", fontSize = 15.sp) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        "绑定后本会话按该角色的人设/世界书/剧情记忆对话。选「默认人格」解绑。",
                        color = TextDim, fontSize = 13.sp,
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(
                        Modifier.fillMaxWidth().clickable {
                            bindRole(bindingId!!, "")
                            bindingId = null
                        }.padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("🎭", fontSize = 18.sp)
                        Spacer(Modifier.width(10.dp))
                        Text("默认人格", color = TextMain, fontSize = 13.5.sp)
                    }
                    state.chars.characters.filter { it.enabled }.forEach { c ->
                        Row(
                            Modifier.fillMaxWidth().clickable {
                                bindRole(bindingId!!, c.id)
                                bindingId = null
                            }.padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(c.avatar, fontSize = 18.sp)
                            Spacer(Modifier.width(10.dp))
                            Column {
                                Text(c.name, color = TextMain, fontSize = 13.5.sp)
                                if (c.description.isNotBlank()) {
                                    ExpandableDesc(c.description, maxLines = 1)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { bindingId = null }) { Text("取消", color = TextDim) }
            },
        )
    }
}
