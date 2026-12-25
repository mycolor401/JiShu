package dev.jishu.agent.ui

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.material3.Surface
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.SpaceDashboard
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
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
    // 终端 tab 换成中枢（原总览）：任务中枢 + 通知闭环，底栏 4 个坑位只留给高频入口。
    // 终端本体没删，降级成子页 8（能力页 → 界面操作 → 终端）。
    Tab("中枢", Icons.Outlined.SpaceDashboard),
    Tab("能力", Icons.Outlined.Hub),
    Tab("设置", Icons.Outlined.Tune),
)

@Composable
fun JiShuApp(state: AppState) {
    // 系统状态栏/导航栏与当前主题底色同步。
    // XML 的 statusBarColor 只能写死一个值，而主题是可配的（换主色/换底色），
    // 不同步的话状态栏会停留在旧底色上，和页面之间出现一条色差缝。
    val bgArgb = Bg.toArgb()
    val hostActivity = LocalContext.current as? Activity
    androidx.compose.runtime.SideEffect {
        hostActivity?.window?.let { w ->
            @Suppress("DEPRECATION")
            w.statusBarColor = bgArgb
            @Suppress("DEPRECATION")
            w.navigationBarColor = bgArgb
        }
    }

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
            if (t == 9) {
                // 任务审查子页：从通知/中枢/能力页进入，返回键先回中枢
                tab = 9
                backStack = listOf(1)
            } else {
                navTo(t)
            }
            state.shell.tabRequest = -1
        }
    }

    // 根级返回优先级：选区工具条 → 子页/tab → 退出
    // 选区工具条是独立的 Popup 窗口，它自己不处理返回键，
    // 之前按返回会直接把 Activity 退到后台（用户感觉"按一下返回就找不着页面了"），
    // 所以这里先查 LocalTextToolbar.status，Shown 就只收起工具条，不往下走。
    val activity = LocalContext.current as? Activity
    val textToolbar = LocalTextToolbar.current
    // 「正在工作时返回」的确认弹窗。
    // 为什么必须拦：回合跑在 AppState 的 scope 里，Activity finish 之后 onDestroy 会
    // dispose 掉这个 scope，正在跑的构建/下载/工具调用全部当场消失，而且没有任何提示
    // ——用户只是划了一下返回，几分钟的活就没了（实测反馈「正在工作中返回一下就退了」）。
    var askExitWhileBusy by remember { mutableStateOf(false) }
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
            // 正在工作：不直接退，先问一句。放在最后一道口子上——
            // 上面那些「先收一层」的分支仍然优先生效，不会被弹窗抢走。
            state.turn.busy -> askExitWhileBusy = true
            else -> activity?.finish()
        }
    }

    if (askExitWhileBusy) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { askExitWhileBusy = false },
            containerColor = Card,
            shape = RoundedCornerShape(24.dp),
            title = {
                Text("机枢还在工作", color = TextMain, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            },
            text = {
                Column {
                    Text(
                        "现在退出会立刻中断这一轮，正在跑的构建、下载和工具调用都会作废。",
                        color = TextSub, fontSize = 13.sp, lineHeight = 19.sp,
                    )
                    Text(
                        "想让它继续跑，就留在对话页（也可以切到别的 App，顶部胶囊会显示进度）。",
                        color = TextDim, fontSize = 12.sp, lineHeight = 18.sp,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
            },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    askExitWhileBusy = false
                    state.stop()
                    activity?.finish()
                }) { Text("停止并退出", color = Danger, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { askExitWhileBusy = false }) {
                    Text("继续跑", color = AccentDeep, fontSize = 13.sp)
                }
            },
        )
    }

    Scaffold(
        containerColor = Bg,
        bottomBar = {
            // 键盘弹出时整条导航隐藏：让键盘直接贴在输入框下面。
            // 否则「输入框 → 导航栏 → 键盘」三层叠着，打字时视线要多跨一步，
            // 而且 adjustResize 下导航占的这 60dp 白占掉消息区。
            if (state.shell.keyboardOpen) return@Scaffold
            // 导航栏默认**不要背景板**：图标直接坐在页面灰底上（主流 IM 做法，
            // 避免「白底栏 + 白胶囊」两层白）。设置里开「底栏玻璃」才加半透明面板
            // （1428 定版伪玻璃）：Card 色按强度半透明 + 顶部 8dp 渐变，零 GPU 特效。
            val bottomTint = dev.jishu.agent.core.bottomBarAlpha(state.glassCfg.bottom, state.glassCfg.alpha)
            Column(Modifier.fillMaxWidth()) {
                if (bottomTint > 0f) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(8.dp)
                            .background(
                                androidx.compose.ui.graphics.Brush.verticalGradient(
                                    0f to Card.copy(alpha = 0f),
                                    1f to Card.copy(alpha = bottomTint),
                                )
                            )
                    )
                }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .then(
                            if (bottomTint > 0f) Modifier.background(Card.copy(alpha = bottomTint))
                            else Modifier
                        )
                        .navigationBarsPadding()
                        .padding(top = 6.dp, bottom = 8.dp),
                ) {
                    tabs.forEachIndexed { i, t ->
                        val selected = tab == i
                        val interaction = remember { MutableInteractionSource() }
                        // 中枢角标：审批 + 提问 + 待审查团队任务 + 失败（>0 显示数字，>9 显示 9+）
                        val badge = if (i == 1) state.hubBadgeCount() else 0
                        Column(
                            Modifier
                                .weight(1f)
                                .clickable(
                                    interactionSource = interaction,
                                    indication = null,
                                ) { navTo(i) }
                                .padding(vertical = 9.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            /*
                             * 只留图标、删掉下面的文字标签（用户要求）。
                             * contentDescription 必须保留：TalkBack 靠它念出「对话/中枢/能力/设置」，
                             * 删了文字不等于删无障碍。带角标时补念「N 项需要你」。
                             * 尺寸维持 22dp 不动（用户明确要求不要放大）。
                             */
                            Box {
                                Icon(
                                    t.icon,
                                    contentDescription = if (badge > 0) "${t.label}，$badge 项需要你" else t.label,
                                    tint = if (selected) AccentDeep else TextDim,
                                    modifier = Modifier.size(22.dp),
                                )
                                if (badge > 0) {
                                    Box(
                                        Modifier
                                            .align(Alignment.TopEnd)
                                            .offset(x = 9.dp, y = (-5).dp)
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(Danger)
                                            .padding(horizontal = 4.dp, vertical = 1.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            dev.jishu.agent.core.RunCenter.badgeText(badge),
                                            color = Color.White,
                                            fontSize = 9.sp,
                                            fontWeight = FontWeight.Bold,
                                            lineHeight = 10.sp,
                                        )
                                    }
                                }
                            }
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
            /*
             * tab 切换加淡入淡出。
             *
             * 之前是 when 直切，页面在下一帧就整个换掉——用户点底部图标时
             * 画面是「跳」过去的，没有"我正在切到另一页"的过渡感。
             *
             * 用 Crossfade 而不是 AnimatedContent：这里只需要透明度过渡，
             * AnimatedContent 会额外做 sizeTransform 和 contentTransform，
             * 对 fillMaxSize 的整页来说那些计算都是白开销。
             *
             * 时长 180ms：再长（250ms+）连续点 tab 会觉得钝，
             * 再短（120ms-）就看不出过渡了。曲线用标准减速，收尾稳。
             */
            Crossfade(
                targetState = tab,
                animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
                label = "tabSwitch",
            ) { current ->
                when (current) {
                    0 -> ChatScreen(state)
                    1 -> HubScreen(state)
                    2 -> ToolsScreen(state, onOpenTab = { navTo(it) })
                    4 -> ScriptsScreen(state, onBack = { navBack() })
                    5 -> CharactersScreen(state, onBack = { navBack() })
                    6 -> FilesScreen(state, onBack = { navBack() })
                    7 -> VirtualDisplayScreen(state, onBack = { navBack() })
                    8 -> TerminalScreen(state, onBack = { navBack() })
                    9 -> TaskReviewScreen(state, onBack = { navBack() })
                    else -> SettingsScreen(state)
                }
            }
        }
    }

    // 挂在根级：不管用户当前停在哪一页，审批请求都必须立刻可见，
    // 否则 Agent 会静默卡在 await() 上，看起来像「没反应」。
    ApprovalDialog(state)
    // 文档全屏阅读 + 批注浮层（P3）：挂根级，任何页都能打开
    state.shell.docRequest?.let { req ->
        DocReader(state, req) { state.shell.docRequest = null }
    }
    // ask_user 的提问卡片不在这里：它已经搬进对话页的流内（消息流下方、输入框上方），
    // 这样用户点选项时还能看见机枢刚才说了什么。见 ChatScreen 里的 AskCard。

    // 更新公告：升级/首次安装后进 App 弹一次，看过即记版本号，同版本不再弹。
    // 同样挂根级——挂在对话页会随切页丢掉，挂设置页则用户根本发现不了。
    UpdateAnnounceDialog(state)
}
