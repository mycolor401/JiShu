package dev.jishu.agent.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 对话页顶部状态条（P2）：别的会话在运行 / 等审批，或团队任务有需要你处理的事项时出现。
 * 当前会话自己的审批由根级弹窗呈现，不在这里重复计数；空闲时整条不渲染。
 */
@Composable
fun HubStrip(state: AppState) {
    val snap = state.hubSnapshot()
    val cur = state.session.sessionId
    val needYou = snap.needsYou.count { it.sessionId == 0L || it.sessionId != cur }
    val running = snap.running.count { it.sessionId == 0L || it.sessionId != cur }
    if (needYou <= 0 && running <= 0) return
    val text = buildString {
        if (needYou > 0) append("● 需要你 ").append(needYou)
        if (running > 0) {
            if (isNotEmpty()) append(" · ")
            append("运行中 ").append(running)
        }
        append("  ›")
    }
    Surface(
        color = AccentSoft,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, AccentLine),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable { state.shell.navIntent = NavIntent(Screen.Hub) },
    ) {
        Text(
            text,
            color = AccentDeep,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
        )
    }
}
