package dev.jishu.agent.ui

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.platform.TextToolbarStatus
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private data class Tab(val label: String, val icon: ImageVector)

private val tabs = listOf(
    Tab("对话", Icons.Outlined.ChatBubbleOutline),
    Tab("终端", Icons.Outlined.Terminal),
    Tab("能力", Icons.Outlined.Hub),
    Tab("设置", Icons.Outlined.Tune),
)

@Composable
fun JiShuApp(state: AppState) {
    var tab by remember { mutableStateOf(0) }
    // 页面返回栈：进子页(>=4) push 当前页，返回 pop，实现逐级返回
    // (角色→能力→对话)，不再硬编码跳某页。主 tab(0-3)是根，切换即清栈。
    var backStack by remember { mutableStateOf(listOf<Int>()) }

    // 导航：主 tab(0-3) 直接切并清栈；子页(>=4) push 当前页进栈
    fun navTo(t: Int) {
        if (t <= 3) {
            tab = t
            backStack = emptyList()
        } else {
            backStack = backStack + tab
            tab = t
        }
    }

    // 逐级返回：栈非空 pop 回父页；空则由 BackHandler 决定回对话/退出
    fun navBack() {
        if (backStack.isNotEmpty()) {
            tab = backStack.last()
            backStack = backStack.dropLast(1)
        }
    }

    // 外部请求切页（如系统分享进来要落到对话页）
    LaunchedEffect(state.shell.tabRequest) {
        val t = state.shell.tabRequest
        if (t >= 0) {
            navTo(t)
            state.shell.tabRequest = -1
        }
    }

    // 根级返回优先级：选区工具条 → 子页/tab → 退出
    // 选区工具条是独立的 Popup 窗口，它自己不处理返回键，
    // 之前按返回会直接把 Activity 退到后台（用户感觉"按一下返回就找不着页面了"），
    // 所以这里先查 LocalTextToolbar.status，Shown 就只收起工具条，不往下走。
    val activity = LocalContext.current as? Activity
    val textToolbar = LocalTextToolbar.current
    BackHandler(enabled = true) {
        when {
            textToolbar.status == TextToolbarStatus.Shown -> textToolbar.hide()
            backStack.isNotEmpty() -> navBack()
            // 逐级返回第三级：能力页/设置页的卡片、Section 展开态先收起，
            // 再退回对话页，最后才退出——展开态是"新铺开的一层"，返回键该一级级退
            tab == 2 && state.shell.toolsExpanded != null -> state.shell.toolsExpanded = null
            // settingsOpen 是非空 String(空串=收起)，必须判 isNotEmpty：
            // 之前写 != null 恒为 true，返回键被这个分支永远吃掉，设置页再也退不回去
            tab == 3 && state.shell.settingsOpen.isNotEmpty() -> state.shell.settingsOpen = ""
            tab != 0 -> navTo(0)
            else -> activity?.finish()
        }
    }

    Scaffold(
        containerColor = Bg,
        bottomBar = {
            Column(Modifier.fillMaxWidth().background(Card)) {
                Box(Modifier.fillMaxWidth().height(1.dp).background(Line))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(top = 6.dp, bottom = 8.dp),
                ) {
                    tabs.forEachIndexed { i, t ->
                        val selected = tab == i
                        val interaction = remember { MutableInteractionSource() }
                        Column(
                            Modifier
                                .weight(1f)
                                .clickable(
                                    interactionSource = interaction,
                                    indication = null,
                                ) { navTo(i) }
                                .padding(vertical = 2.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Box(
                                Modifier
                                    .background(
                                        if (selected) AccentSoft else Color.Transparent,
                                        RoundedCornerShape(12.dp),
                                    )
                                    .padding(horizontal = 16.dp, vertical = 4.dp),
                            ) {
                                Icon(
                                    t.icon,
                                    contentDescription = t.label,
                                    tint = if (selected) Accent else TextDim,
                                    modifier = Modifier.size(21.dp),
                                )
                            }
                            Text(
                                t.label,
                                color = if (selected) Accent else TextDim,
                                fontSize = 10.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                modifier = Modifier.padding(top = 3.dp),
                            )
                        }
                    }
                }
            }
        },
    ) { pad ->
        Box(
            Modifier
                .fillMaxSize()
                .padding(pad)
                .background(Bg),
        ) {
            when (tab) {
                0 -> ChatScreen(state)
                1 -> TerminalScreen(state)
                2 -> ToolsScreen(state, onOpenTab = { navTo(it) })
                4 -> ScriptsScreen(state, onBack = { navBack() })
                5 -> CharactersScreen(state, onBack = { navBack() })
                7 -> GroupChatScreen(state, onBack = { navBack() })
                6 -> FilesScreen(state, onBack = { navBack() })
                else -> SettingsScreen(state)
            }
        }
    }

    // 挂在根级：不管用户当前停在哪一页，审批请求都必须立刻可见，
    // 否则 Agent 会静默卡在 await() 上，看起来像「没反应」。
    ApprovalDialog(state)
    AskDialog(state)
}
