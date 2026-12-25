package dev.jishu.agent.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.SpaceDashboard
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalDrawerSheet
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 左侧会话抽屉（单主屏重构）：取代原来的底部 tab 与顶栏下拉。
 *
 * 结构：新对话 → 任务中枢（带需要你/运行中计数）→ 搜索 + 会话列表（点一下切过去）→
 * 管理全部会话（打开完整 SessionDialog：置顶/重命名/归档/绑定角色/导出/删除）→ 管理中心。
 * 抽屉只做导航与快速切换，所有写操作仍走 AppState 的既有方法。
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
    // 用 sessionMetas 做 remember key：新建/删除/改标题后缓存一更新，列表立刻重算。
    val hits = remember(q, state.sessionMetas) {
        state.searchSessions(q).filter { !it.meta.archived }
    }
    val fmt = remember { java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.getDefault()) }

    ModalDrawerSheet(
        drawerShape = RoundedCornerShape(topEnd = 22.dp, bottomEnd = 22.dp),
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
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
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
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, if (badge > 0) AccentLine else Color.Transparent),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .clickable { onOpenHub() },
            ) {
                Row(
                    Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Outlined.SpaceDashboard,
                        null,
                        tint = if (badge > 0) AccentDeep else TextSub,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(9.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            "任务中枢",
                            color = if (badge > 0) AccentDeep else TextMain,
                            fontSize = 14.sp,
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
                            fontSize = 11.5.sp,
                        )
                    }
                    Text("›", color = TextDim, fontSize = 16.sp)
                }
            }
            Spacer(Modifier.height(12.dp))

            JField("搜索会话", q, { q = it }, placeholder = "标题或聊天内容里的关键词")
            Spacer(Modifier.height(8.dp))

            if (hits.isEmpty()) {
                Text(
                    if (q.isBlank()) "还没有会话" else "没搜到包含「$q」的会话",
                    color = TextDim,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(vertical = 12.dp),
                )
                Spacer(Modifier.weight(1f))
            } else {
                LazyColumn(
                    Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    items(hits, key = { it.meta.id }) { hit ->
                        val s = hit.meta
                        val active = s.id == state.session.sessionId
                        Surface(
                            color = if (active) AccentSoft else Color.Transparent,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { onClose(); state.switchSession(s.id) },
                        ) {
                            Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                                Text(
                                    (if (s.pinned) "📌 " else "") + s.title.ifBlank { "未命名会话" },
                                    color = if (active) AccentDeep else TextMain,
                                    fontSize = 13.5.sp,
                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    "${fmt.format(java.util.Date(s.updatedAt))} · ${s.messageCount} 条",
                                    color = TextDim,
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }

            HorizontalDivider(color = Line.copy(alpha = 0.6f))
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { onOpenManager() }
                    .padding(horizontal = 8.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Outlined.Edit, null, tint = TextSub, modifier = Modifier.size(17.dp))
                Spacer(Modifier.width(9.dp))
                Text("管理全部会话 · 置顶 · 归档", color = TextMain, fontSize = 13.sp, modifier = Modifier.weight(1f))
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { onOpenSettings() }
                    .padding(horizontal = 8.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Outlined.Tune, null, tint = TextSub, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(9.dp))
                Text(
                    "管理中心",
                    color = TextMain,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f),
                )
                Text("›", color = TextDim, fontSize = 16.sp)
            }
            Spacer(Modifier.height(10.dp))
        }
    }
}
