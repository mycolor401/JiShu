package dev.jishu.agent.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.SpaceDashboard
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 左侧会话抽屉（单主屏重构）：取代原来的底部 tab 与顶栏下拉。
 *
 * 结构：新对话 → 任务中枢（带需要你/运行中计数）→ 搜索 + 会话/已归档切换 + 会话列表
 * （行尾 ⋮ 直接操作：重命名/置顶/归档/绑定角色/导出/删除，不用再进全屏管理页）→
 * 全屏会话管理 → 管理中心。
 * 所有写操作仍走 AppState 的既有方法，只把入口前移到侧栏。
 */
@Composable
fun SessionDrawer(
    state: AppState,
    onClose: () -> Unit,
    onOpenHub: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenManager: () -> Unit,
) {
    val snap = state.hubSnapshot()
    val badge = state.hubBadgeCount()
    var q by remember { mutableStateOf("") }
    // 0 = 活跃会话（默认），1 = 已归档
    var showArchived by remember { mutableStateOf(false) }
    var renamingId by remember { mutableStateOf<Long?>(null) }
    var renameText by remember { mutableStateOf("") }
    var bindingId by remember { mutableStateOf<Long?>(null) }
    var deleteTarget by remember { mutableStateOf<Long?>(null) }

    val activeCount = remember(state.sessionMetas) { state.sessionMetas.count { !it.archived } }
    val archivedCount = remember(state.sessionMetas) { state.sessionMetas.count { it.archived } }
    // 没有归档会话时强制回落到活跃列表，避免停留在空列表出不来
    val viewArchived = showArchived && archivedCount > 0
    // 用 sessionMetas 做 remember key：新建/删除/改标题/置顶/归档后缓存一更新，列表立刻重算。
    val all = remember(q, state.sessionMetas) { state.searchSessions(q) }
    val hits = remember(all, viewArchived) {
        all.filter { if (viewArchived) it.meta.archived else !it.meta.archived }
    }
    val fmt = remember { java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.getDefault()) }
    val listState = rememberLazyListState()
    // 置顶/取消置顶会改变排序；LazyColumn 默认按 key 锚定原首项，被置顶的会话会跑到视口上方看不见。
    // 等 sessionMetas 刷新后滚回顶部，保证操作结果立即可见。
    var scrollToTopAfterChange by remember { mutableStateOf(false) }
    // 注意：不要把 scrollToTopAfterChange 当 key——置顶后它会先于数据刷新触发，滚动过早仍会被列表锚定拉走。
    // 只监听 sessionMetas：刷新完成拿到新列表后再滚回顶部。
    LaunchedEffect(state.sessionMetas) {
        if (scrollToTopAfterChange) {
            listState.scrollToItem(0)
            scrollToTopAfterChange = false
        }
    }

    // 与全屏会话管理页同一套绑定逻辑：当前会话直接改引擎，其它会话只写库
    fun bindRole(id: Long, roleId: String) {
        if (id == state.session.sessionId) {
            if (roleId.isBlank()) state.unbindSessionCharacter() else state.bindSessionCharacter(roleId)
        } else {
            state.bindSessionCharacterById(id, roleId)
        }
    }

    Box {
        ModalDrawerSheet(
            // 圆角和右侧「常用功能」面板一致（16dp）：两边是同一套东西，角上不能一个圆一个方
            drawerShape = RoundedCornerShape(topEnd = 28.dp, bottomEnd = 28.dp),
            drawerContainerColor = Card,
            modifier = Modifier.width(312.dp),
        ) {
            Column(
                Modifier
                    .fillMaxSize()
                    .padding(horizontal = 14.dp),
            ) {
                Spacer(Modifier.height(14.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "机枢",
                        color = TextMain,
                        fontSize = 26.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.3.sp,
                        modifier = Modifier.weight(1f),
                    )
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = AccentSoft,
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .clickable { onClose(); state.newSession() },
                    ) {
                        Row(
                            Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Outlined.Edit, null, tint = AccentDeep, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("新对话", color = AccentDeep, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))

                // 任务中枢：按需全屏页，这里给常驻入口 + 计数（原底栏角标）。
                Surface(
                    color = if (badge > 0) AccentSoft else CardAlt,
                    shape = RoundedCornerShape(20.dp),
                    border = BorderStroke(1.dp, if (badge > 0) AccentLine else Color.Transparent),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .clickable { onOpenHub() },
                ) {
                    Row(
                        Modifier.padding(horizontal = 13.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (badge > 0) Accent else Card,
                            modifier = Modifier.size(38.dp),
                        ) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Icon(
                                    Icons.Outlined.SpaceDashboard,
                                    null,
                                    tint = if (badge > 0) Color.White else TextSub,
                                    modifier = Modifier.size(19.dp),
                                )
                            }
                        }
                        Spacer(Modifier.width(11.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                "任务中枢",
                                color = if (badge > 0) AccentDeep else TextMain,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                buildString {
                                    if (snap.needYouCount > 0) append("需要你 ").append(snap.needYouCount)
                                    if (snap.needYouCount > 0 && snap.runningCount > 0) append(" · ")
                                    if (snap.runningCount > 0) append("运行中 ").append(snap.runningCount)
                                    if (isEmpty()) append("一切安静")
                                },
                                color = if (snap.needYouCount > 0) AccentDeep else TextDim,
                                fontSize = 12.sp,
                                modifier = Modifier.padding(top = 1.dp),
                            )
                        }
                        Icon(
                            Icons.Filled.ChevronRight,
                            null,
                            tint = TextDim,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))

                JField("搜索会话", q, { q = it }, placeholder = "标题或聊天内容里的关键词")
                Spacer(Modifier.height(8.dp))

                // 会话 / 已归档 切换 + 行尾 ⋮ 操作提示
                Row(
                    Modifier.fillMaxWidth().padding(bottom = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    JChip(
                        "会话 " + activeCount,
                        fg = if (!viewArchived) Color.White else TextSub,
                        bg = if (!viewArchived) AccentDeep else CardAlt,
                    ) { showArchived = false }
                    if (archivedCount > 0) {
                        JChip(
                            "已归档 " + archivedCount,
                            fg = if (viewArchived) Color.White else TextSub,
                            bg = if (viewArchived) AccentDeep else CardAlt,
                        ) { showArchived = true }
                    }
                    Spacer(Modifier.weight(1f))
                    Text(
                        "点 ⋮ 可直接管理",
                        color = TextDim,
                        fontSize = 10.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                if (hits.isEmpty()) {
                    Text(
                        if (q.isBlank()) (if (viewArchived) "没有已归档的会话" else "还没有会话")
                        else "没搜到包含「$q」的会话",
                        color = TextDim,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(vertical = 12.dp),
                    )
                    Spacer(Modifier.weight(1f))
                } else {
                    LazyColumn(
                        Modifier.weight(1f),
                        state = listState,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        items(hits, key = { it.meta.id }) { hit ->
                            val s = hit.meta
                            val active = s.id == state.session.sessionId
                            var menuOpen by remember(s.id) { mutableStateOf(false) }
                            Surface(
                                color = if (active) AccentSoft else CardAlt.copy(alpha = 0.62f),
                                shape = RoundedCornerShape(18.dp),
                                border = BorderStroke(1.dp, if (active) AccentLine else Color.Transparent),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(18.dp)),
                            ) {
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(start = 13.dp, end = 0.dp, top = 4.dp, bottom = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(
                                        Modifier
                                            .weight(1f)
                                            .clip(RoundedCornerShape(8.dp))
                                            .clickable { onClose(); state.switchSession(s.id) }
                                            .padding(vertical = 6.dp),
                                    ) {
                                        Text(
                                            (if (s.pinned) "📌 " else "") + s.title.ifBlank { "未命名会话" },
                                            color = if (active) AccentDeep else TextMain,
                                            fontSize = 14.5.sp,
                                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            "${fmt.format(java.util.Date(s.updatedAt))} · ${s.messageCount} 条",
                                            color = TextDim,
                                            fontSize = 11.5.sp,
                                            modifier = Modifier.padding(top = 2.dp),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Box {
                                        IconButton(
                                            onClick = { menuOpen = true },
                                            modifier = Modifier.size(36.dp),
                                        ) {
                                            Icon(
                                                Icons.Filled.MoreVert,
                                                "会话操作",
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
                                                onClick = {
                                                    menuOpen = false
                                                    renamingId = s.id
                                                    renameText = s.title
                                                },
                                            )
                                            DropdownMenuItem(
                                                text = { Text(if (s.pinned) "取消置顶" else "置顶", fontSize = 13.sp) },
                                                onClick = {
                                                    menuOpen = false
                                                    scrollToTopAfterChange = true
                                                    state.setSessionPinned(s.id, !s.pinned)
                                                },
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

                HorizontalDivider(color = Line.copy(alpha = 0.6f))
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = CardAlt.copy(alpha = 0.62f),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .clickable { onOpenManager() }
                            .padding(horizontal = 12.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Outlined.Edit, null, tint = TextSub, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(10.dp))
                        Text("全屏会话管理", color = TextMain, fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                        Icon(Icons.Filled.ChevronRight, null, tint = TextDim, modifier = Modifier.size(19.dp))
                    }
                }
                Spacer(Modifier.height(6.dp))
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = CardAlt.copy(alpha = 0.62f),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .clickable { onOpenSettings() }
                            .padding(horizontal = 12.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Outlined.Tune, null, tint = TextSub, modifier = Modifier.size(19.dp))
                        Spacer(Modifier.width(10.dp))
                        Text(
                            "管理中心",
                            color = TextMain,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.weight(1f),
                        )
                        Icon(Icons.Filled.ChevronRight, null, tint = TextDim, modifier = Modifier.size(19.dp))
                    }
                }
                Spacer(Modifier.height(10.dp))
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

        // 删除二次确认：与全屏会话管理页一致，不可逆且会清 git 分支与工作副本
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

        // 绑定角色弹层：列全部角色 + 「默认人格」解绑项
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
}
