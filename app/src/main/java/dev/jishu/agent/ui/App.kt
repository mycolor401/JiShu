package dev.jishu.agent.ui

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.platform.TextToolbarStatus
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

/**
 * 应用壳层（1418 之后的单主屏重构）：
 *
 * - 唯一一级页是 Home（对话）；没有底栏。
 * - 会话抽屉从左侧滑出（☰ 或左缘手势）：新对话 / 任务中枢 / 搜索与会话列表 / 管理全部会话 / 管理中心。
 * - 中枢、设置、能力与工具、子页 4..8、任务审查一律压栈打开；返回键逐级弹栈。
 * - 外部跳转（通知、分享、提问、团队任务）通过 UiShellState.navIntent 传入，由 AppNavigator 重建确定的返回栈。
 */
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

    val nav = remember { AppNavigator() }
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()

    // 外部意图：重建返回栈；section 非空时顺带展开对应分区（团队等）。
    LaunchedEffect(state.shell.navIntent) {
        val intent = state.shell.navIntent ?: return@LaunchedEffect
        state.shell.navIntent = null
        val sec = intent.section
        if (sec != null) {
            when (intent.screen) {
                Screen.Tools -> state.shell.toolsExpanded = sec
                Screen.Settings -> state.shell.settingsOpen = sec
                else -> {}
            }
        }
        nav.apply(intent)
    }

    // 回到主屏以外的页面时收起抽屉（从抽屉里点「任务中枢 / 管理中心」也会走到这里）。
    LaunchedEffect(nav.current) {
        if (nav.current != Screen.Home && drawerState.isOpen) drawerState.close()
    }

    // 根级返回优先级：抽屉/选区工具条 → 弹栈 → 设置分区收起 → 工作中退出确认 → 退出。
    val activity = LocalContext.current as? Activity
    val textToolbar = LocalTextToolbar.current
    // 「正在工作时返回」的确认弹窗。
    // 为什么必须拦：回合跑在 AppState 的 scope 里，Activity finish 之后 onDestroy 会
    // dispose 掉这个 scope，正在跑的构建/下载/工具调用全部当场消失，而且没有任何提示。
    var askExitWhileBusy by remember { mutableStateOf(false) }
    BackHandler(enabled = true) {
        when {
            drawerState.isOpen -> scope.launch { drawerState.close() }
            textToolbar.status == TextToolbarStatus.Shown -> textToolbar.hide()
            // 设置页的分区展开态先收起，再弹栈（「展开的一层」优先于「返回上一页」）。
            nav.current == Screen.Settings && (state.shell.settingsOpen.isNotEmpty() || state.envOpenEnv) -> {
                state.shell.settingsOpen = ""
                state.envOpenEnv = false
            }
            nav.canGoBack -> nav.back()
            // 正在工作：不直接退，先问一句。放在最后一道口子上。
            state.turn.busy -> askExitWhileBusy = true
            else -> activity?.finish()
        }
    }

    if (askExitWhileBusy) {
        AlertDialog(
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
                TextButton(onClick = {
                    askExitWhileBusy = false
                    state.stop()
                    activity?.finish()
                }) { Text("停止并退出", color = Danger, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
            },
            dismissButton = {
                TextButton(onClick = { askExitWhileBusy = false }) {
                    Text("继续跑", color = AccentDeep, fontSize = 13.sp)
                }
            },
        )
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        // 手势只在主屏且键盘收起时生效：设置/中枢页里左滑返回不应误拉出抽屉，输入时也一样。
        gesturesEnabled = nav.current == Screen.Home && !state.shell.keyboardOpen,
        drawerContent = {
            SessionDrawer(
                state = state,
                onClose = { scope.launch { drawerState.close() } },
                onOpenHub = { state.shell.navIntent = NavIntent(Screen.Hub) },
                onOpenSettings = { state.shell.navIntent = NavIntent(Screen.Settings) },
                onOpenManager = { state.shell.navIntent = NavIntent(Screen.Sessions) },
            )
        },
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Bg),
        ) {
            /* 页面切换淡入淡出（180ms）。屏幕标识是 Screen 对象：Sub/Review 各自是独立实例。 */
            Crossfade(
                targetState = nav.current,
                animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
                label = "screenSwitch",
            ) { current ->
                when (current) {
                    Screen.Home -> ChatScreen(state, onOpenDrawer = { scope.launch { drawerState.open() } })
                    Screen.Hub -> HubScreen(state, onBack = { nav.back() })
                    Screen.Settings -> SettingsScreen(state, onOpenTools = { nav.open(Screen.Tools) }, onBack = { nav.back() })
                    Screen.Sessions -> SessionManagerScreen(state, onBack = { nav.back() })
                    Screen.Tools -> ToolsScreen(state, onBack = { nav.back() }, onOpenTab = { id -> nav.open(Screen.Sub(id)) })
                    is Screen.Sub -> when (current.id) {
                        4 -> ScriptsScreen(state, onBack = { nav.back() })
                        5 -> CharactersScreen(state, onBack = { nav.back() })
                        6 -> FilesScreen(state, onBack = { nav.back() })
                        7 -> VirtualDisplayScreen(state, onBack = { nav.back() })
                        8 -> TerminalScreen(state, onBack = { nav.back() })
                        else -> ChatScreen(state, onOpenDrawer = { scope.launch { drawerState.open() } })
                    }
                    is Screen.Review -> TaskReviewScreen(state, onBack = { nav.back() })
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
    // ask_user 的提问卡片不在这里：它已经搬进对话页的流内（消息流下方、输入框上方）。
    // 更新公告：升级/首次安装后进 App 弹一次，看过即记版本号，同版本不再弹。
    UpdateAnnounceDialog(state)
}
