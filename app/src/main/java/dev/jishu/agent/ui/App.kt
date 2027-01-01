package dev.jishu.agent.ui

import android.app.Activity
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.window.BackEvent
import android.window.OnBackAnimationCallback
import android.window.OnBackInvokedDispatcher
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.TextToolbarStatus
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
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
    val context = LocalContext.current
    val nav = remember { AppNavigator() }
    // 右侧「常用功能」面板状态提前声明：下面的边缘手势认领要读 quickPanelOpen。
    // progress 0 = 收在屏幕外，1 = 完全展开；拖动过程中面板跟着手指走。
    val panelProgress = remember { mutableFloatStateOf(0f) }
    var quickPanelOpen by remember { mutableStateOf(false) }
    // 面板打开的时刻：区分「打开面板那一滑尾随的系统返回」与「之后真正的返回手势」。
    val rightPanelOpenedAt = remember { java.util.concurrent.atomic.AtomicLong(0) }
    androidx.compose.runtime.SideEffect {
        hostActivity?.window?.let { w ->
            @Suppress("DEPRECATION")
            w.statusBarColor = bgArgb
            @Suppress("DEPRECATION")
            w.navigationBarColor = bgArgb
        }
        // 主页上左右两条边都划出来：左边给会话抽屉，右边给常用功能面板，
        // 两边都是跟手拖动，谁也不比谁差；二级页上还给系统做返回手势。
        // 面板开着时右缘不再认领：还给系统返回手势，右滑即可收面板
        // （一直认领的话系统返回根本不发，面板只能靠拖，右缘滑了没反应）。
        val claimEdges = nav.current == Screen.Home && !state.shell.keyboardOpen
        hostActivity?.claimEdgeGestures(
            claimLeft = claimEdges,
            claimRight = claimEdges && !quickPanelOpen,
        )
    }

    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()

    /*
     * 键盘开合检测必须挂在 App 根部，不能挂在 ChatScreen 里。
     *
     * 原来监听在 ChatScreen：键盘开着时从抽屉进全屏会话管理（或中枢/设置），
     * 转场结束 ChatScreen 被销毁、监听随之注销；输入框没了系统自动收键盘，
     * 但没人再把 shell.keyboardOpen 翻回 false，它冻结在 true。根级
     * BackHandler 里「键盘开着先收键盘」排在弹栈前面，于是之后每一次系统
     * 返回手势都命中收键盘分支（键盘早没了，hide 是空操作、状态也不变），
     * 永远走不到 nav.back()——表现为会话管理页返回手势全部失效，只能点
     * 左上箭头出去（回 Home 后 ChatScreen 监听重挂才自愈）。
     *
     * 挂根部后任何页面上键盘收起都能翻状态；二级页搜索框弹键盘同理。
     * 本 Activity 用 adjustResize（窗口被缩小，不是 edge-to-edge），
     * WindowInsets.ime 恒为 0，只能比较窗口可见区域与根视图高度，见
     * 文件末尾 keyboardHiddenPx。高度也记下来：选择面板是独立 Dialog
     * 窗口，读不到 IME inset，只能用实测高度自己让位。
     */
    val rootView = LocalView.current
    fun syncKeyboardState(hiddenPx: Int) {
        val open = hiddenPx > 0
        if (open != state.shell.keyboardOpen) state.shell.keyboardOpen = open
        if (hiddenPx != state.shell.keyboardHeightPx) state.shell.keyboardHeightPx = hiddenPx
    }
    DisposableEffect(rootView) {
        val frame = Rect()
        val listener = android.view.ViewTreeObserver.OnGlobalLayoutListener {
            syncKeyboardState(rootView.keyboardHiddenPx(frame))
        }
        rootView.viewTreeObserver.addOnGlobalLayoutListener(listener)
        onDispose { rootView.viewTreeObserver.removeOnGlobalLayoutListener(listener) }
    }
    // 延迟切会话的句柄：140ms 内用户改主意点了别的入口，必须能取消，
    // 否则待执行的 switchSession 会把刚做的操作（新对话/进中枢）顶掉
    var pendingSwitch by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    /*
     * 右缘落指的时刻。
     *
     * 系统的返回手势和这个面板抢同一条边：手指在右边缘移动几像素，系统就发返回，
     * 比面板自己的 48dp 触发阈值早得多——不记这一笔，用户右滑会被当成「退出 App」。
     * 用时间戳而不是布尔量：布尔量在"只碰了一下没滑"之后会留成脏值，
     * 时间戳天然过期。
     */
    val rightEdgeDownAt = remember { java.util.concurrent.atomic.AtomicLong(0) }

    // 外部意图：重建返回栈；section 非空时顺带展开对应分区（团队等）。
    LaunchedEffect(state.shell.navIntent) {
        val intent = state.shell.navIntent ?: return@LaunchedEffect
        state.shell.navIntent = null
        // section 不写展开态：apply 直接拼栈（Settings→SettingsSection / Tools→ToolsSection）
        nav.apply(intent)
    }

    // 回到主屏以外的页面时收起抽屉（从抽屉里点「任务中枢 / 管理中心」也会走到这里）。
    LaunchedEffect(nav.current) {
        if (nav.current != Screen.Home && drawerState.isOpen) drawerState.close()
    }

    // 根级返回优先级：抽屉/选区工具条 → 弹栈 → 工作中退出确认 → 退出。
    val activity = LocalContext.current as? Activity
    val textToolbar = LocalTextToolbar.current
    // 「正在工作时返回」的确认弹窗。
    // 为什么必须拦：回合跑在 AppState 的 scope 里，Activity finish 之后 onDestroy 会
    // dispose 掉这个 scope，正在跑的构建/下载/工具调用全部当场消失，而且没有任何提示。
    var askExitWhileBusy by remember { mutableStateOf(false) }
    BackHandler(enabled = true) {
        // 800ms 窗口盖住"手指抬起后系统才把返回发出来"这一种时序
        val fromRightEdge = SystemClock.uptimeMillis() - rightEdgeDownAt.get() < 800
        // 键盘状态现测一次再判，不只信 shell.keyboardOpen：监听靠布局回调，
        // 个别时序（独立 Dialog 窗口收键盘、ROM 不派布局）可能漏掉一次翻转，
        // 状态若过期为 true，下面的收键盘分支会把每一次返回都吞掉、永远弹不了栈。
        // 现测顺带把状态同步回去，抽屉/面板手势的启用条件也跟着自愈。
        val keyboardOpenNow = rootView.keyboardHiddenPx(Rect()).also { syncKeyboardState(it) } > 0
        when {
            // 右侧常用功能面板开着时，返回先收面板（和左侧抽屉同一口径）。
            // 必须排在右缘开面板分支前面：原来开面板分支先命中、内层
            // if (!quickPanelOpen) 为假什么都不做，返回被吞，面板关不掉。
            // 唯一例外是打开面板那一滑尾随的系统返回（800ms 内）：那是同一次
            // 滑动的余波，忽略它，否则面板刚打开就被自己关掉。
            quickPanelOpen -> {
                val trailingOpenSwipe = fromRightEdge &&
                    SystemClock.uptimeMillis() - rightPanelOpenedAt.get() < 800
                if (!trailingOpenSwipe) {
                    quickPanelOpen = false
                    scope.launch { animatePanelProgress(panelProgress, 0f, 180) }
                }
            }
            fromRightEdge && nav.current == Screen.Home && !drawerState.isOpen -> {
                // 右滑回来的系统返回手势：当成开「常用功能」面板，而不是退出 App。
                // 连进度一起推上去：只翻标志位的话面板还是 0 进度，等于没开
                quickPanelOpen = true
                rightPanelOpenedAt.set(SystemClock.uptimeMillis())
                scope.launch { animatePanelProgress(panelProgress, 1f, 256) }
            }
            drawerState.isOpen -> scope.launch { drawerState.close() }
            // 键盘开着先把键盘收掉。手势返回被 App 接管之后，系统不再自动收键盘
            // （以前是系统管的），不自己收的话，在输入框里往里滑一下键盘纹丝不动。
            // 判据用上面现测的 keyboardOpenNow，不用可能过期的 shell 状态。
            keyboardOpenNow -> {
                val imm = context.getSystemService(InputMethodManager::class.java)
                imm?.hideSoftInputFromWindow(hostActivity?.window?.decorView?.windowToken, 0)
            }
            textToolbar.status == TextToolbarStatus.Shown -> textToolbar.hide()
            nav.canGoBack -> nav.back()
            // 正在工作：不直接退，先问一句。放在最后一道口子上。
            // 判据必须看全部会话：turn.busy 只代表当前正在看的那个，
            // A 在后台跑、切到 B 按返回时它为 false，旧写法直接 finish，
            // A 的回合被 onDestroy 的 scope.cancel 当场掐掉且毫无提示（真机反馈）。
            state.turn.busy || state.busyWorkCount() > 0 -> askExitWhileBusy = true
            else -> activity?.finish()
        }
    }

    if (askExitWhileBusy) {
        JAlertDialog(
            onDismissRequest = { askExitWhileBusy = false },
            containerColor = Card,
            shape = CardShape,
            title = {
                Text("机枢还在工作", color = TextMain, fontSize = 18.sp, fontWeight = FontWeight.Normal)
            },
            text = {
                Column {
                    val busyCount = state.busyWorkCount()
                    Text(
                        if (busyCount > 1) "有 $busyCount 个任务正在工作。现在退出会立刻中断它们，正在跑的构建、下载和工具调用都会作废。"
                        else "现在退出会立刻中断正在工作的任务，正在跑的构建、下载和工具调用都会作废。",
                        color = TextSub, fontSize = 13.sp, lineHeight = 19.sp,
                    )
                    Text(
                        "想让它继续跑，可以留在对话页，也可以退到桌面——任务不会中断，顶部胶囊会显示进度。",
                        color = TextDim, fontSize = 12.5.sp, lineHeight = 18.sp,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
            },
            confirmButton = {
                JDialogTextButton(onClick = {
                    askExitWhileBusy = false
                    // 停全部会话，不只是当前看的这个（后台会话同理会被 finish 掐掉）
                    state.stopAll()
                    activity?.finish()
                }) { Text("停止并退出", color = Danger, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
            },
            secondaryButton = {
                JDialogTextButton(onClick = {
                    askExitWhileBusy = false
                    // 最小化而不是 finish：Activity 退到后台，回合协程继续跑
                    activity?.moveTaskToBack(true)
                }) { Text("退到桌面", color = TextSub, fontSize = 13.sp) }
            },
            dismissButton = {
                JDialogTextButton(onClick = { askExitWhileBusy = false }) {
                    Text("继续跑", color = AccentDeep, fontSize = 13.sp)
                }
            },
        )
    }

    /*
     * 接管系统的返回手势（API 34+）。
     *
     * 为什么必须接管：右边缘是系统的返回手势区。手指落进去，系统就一边画自己的
     * 返回阴影动画，一边在手指只移动几像素时把返回发给 App——右滑开面板会变成
     * "先闪一下阴影，然后 App 被退出"。
     *
     * 接管之后：右边缘滑回来的返回手势改写成「开常用功能面板」；
     * 其余方向（左侧返回、导航栏返回键）原样交回 Compose 的返回链，
     * 那边的抽屉/面板/分区/页面栈/退出确认逻辑一个字都不用改。
     */
    DisposableEffect(hostActivity) {
        val act = hostActivity as? ComponentActivity
        if (act == null || Build.VERSION.SDK_INT < 34) return@DisposableEffect onDispose { }
        var swipeEdge = 0
        // OnBackAnimationCallback 是接口（javap 实证：public interface ... extends OnBackInvokedCallback），
        // 所以是 object : OnBackAnimationCallback { }，带括号会报 "This type does not have a constructor"
        val cb = object : OnBackAnimationCallback {
            override fun onBackStarted(backEvent: BackEvent) {
                swipeEdge = backEvent.swipeEdge
            }

            override fun onBackInvoked() {
                val fromRight = swipeEdge == BackEvent.EDGE_RIGHT
                val fromLeft = swipeEdge == BackEvent.EDGE_LEFT
                swipeEdge = 0
                if (fromRight && nav.current == Screen.Home && !drawerState.isOpen) {
                    // 右滑回来的返回手势 = 开常用功能面板（面板已经开着就保持开着）
                    // 同样要推进度，否则标志位变了但面板还是 0 进度，等于没开
                    if (!quickPanelOpen) {
                        quickPanelOpen = true
                        scope.launch { animatePanelProgress(panelProgress, 1f, 256) }
                    }
                } else if (fromLeft && nav.current == Screen.Home && !drawerState.isOpen) {
                    // 左缘滑回来 = 拉出左侧会话抽屉，而不是把 App 退到桌面。
                    // 左边本来就是抽屉的地盘，从边缘往里滑应该是打开抽屉。
                    scope.launch { drawerState.open() }
                } else {
                    // 其余情况交回 Compose 的返回链
                    try {
                        act.onBackPressedDispatcher.onBackPressed()
                    } catch (_: IllegalStateException) {
                        act.finish()
                    }
                }
            }

            override fun onBackCancelled() {
                swipeEdge = 0
            }
        }
        act.onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, cb)
        onDispose { act.onBackInvokedDispatcher.unregisterOnBackInvokedCallback(cb) }
    }

    /*
     * 收藏夹里点一下之后的动作：跳页或当场执行。
     * 面板先收再动导航，免得退出动画和页面切换动画叠在一起。
     */
    fun runFeatureAction(action: FeatureAction) {
        quickPanelOpen = false
        scope.launch { animatePanelProgress(panelProgress, 0f, 160) }
        when (action) {
            is FeatureAction.OpenSettings -> state.shell.navIntent = NavIntent(Screen.Settings, action.section)
            FeatureAction.OpenTools -> state.shell.navIntent = NavIntent(Screen.Tools)
            FeatureAction.OpenHub -> state.shell.navIntent = NavIntent(Screen.Hub)
            is FeatureAction.OpenSub -> state.shell.navIntent = NavIntent(Screen.Sub(action.id))
            is FeatureAction.Run -> when (action.kind) {
                FeatureRun.CompressContext -> state.compressNow()
                FeatureRun.NewChat -> state.newSession()
                FeatureRun.EphemeralChat -> state.newEphemeralSession()
            }
        }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        // 手势只在主屏且键盘收起时生效：设置/中枢页里左滑返回不应误拉出抽屉，输入时也一样。
        // 面板开着的时候把抽屉手势也关掉：否则在面板上往右拖，左抽屉会被一起带出来
        gesturesEnabled = nav.current == Screen.Home && !state.shell.keyboardOpen && !quickPanelOpen,
        drawerContent = {
            SessionDrawer(
                state = state,
                onClose = {
                    pendingSwitch?.cancel()
                    scope.launch { drawerState.close() }
                },
                onSwitchSession = { id ->
                    // 先让抽屉关闭动画跑起来，再切会话：同帧切会话要同步查库+
                    // 整页重组+消息重载，工作时流式更新还在抢主线程，
                    // 抽屉动画会被卡住一截（真机反馈「切会话有点小卡」）。
                    // 延迟 140ms 时抽屉已关大半，切换发生在遮罩后，不闪旧会话。
                    pendingSwitch?.cancel()
                    scope.launch { drawerState.close() }
                    pendingSwitch = scope.launch {
                        kotlinx.coroutines.delay(140)
                        state.switchSession(id)
                    }
                },
                onOpenHub = {
                    pendingSwitch?.cancel()
                    state.shell.navIntent = NavIntent(Screen.Hub)
                },
                onOpenSettings = {
                    pendingSwitch?.cancel()
                    state.shell.navIntent = NavIntent(Screen.Settings)
                },
                onOpenManager = {
                    pendingSwitch?.cancel()
                    state.shell.navIntent = NavIntent(Screen.Sessions)
                },
            )
        },
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Bg)
                // 右缘往左滑 → 打开常用功能面板。只在主屏、键盘收起、抽屉没开时生效，
                // 否则会和左侧抽屉手势、二级页的返回手势打架。
                .panelSwipe(
                    enabled = nav.current == Screen.Home && !state.shell.keyboardOpen &&
                        !drawerState.isOpen && !quickPanelOpen,
                    progress = panelProgress,
                    scope = scope,
                    onEdgeDown = { rightEdgeDownAt.set(SystemClock.uptimeMillis()) },
                    onOpened = {
                        quickPanelOpen = true
                        rightPanelOpenedAt.set(SystemClock.uptimeMillis())
                    },
                    onClosed = { quickPanelOpen = false },
                ),
        ) {
            /*
             * 页面切换：不透明滑入滑出（260ms），不用 Crossfade。
             *
             * Crossfade 是两页同时 alpha 混合：管理中心搜索框是白色胶囊带阴影，
             * 半透明阶段下层页面的行文字透上来、阴影又压暗四周，进二级页和
             * 返回时搜索框四周都黑一下（真机反馈）。改成 iOS 式推拉：新页
             * 全不透明从右滑入盖住旧页（旧页轻微视差左移），返回时旧页从
             * 右滑出露出下层——全程没有半透明叠加，黑晕消失。
             * 方向按导航动作判断（AppNavigator.direction）：open/深链=推入，back=返回。
             * 每页外层包不透明 Bg 底，页面自身透明区也不透出下层。
             */
            // 方向在 current 变化这一帧捕获：transitionSpec 里直接读 nav.direction
            // 会订阅它，下一次导航改方向时可能把正在跑的动画规格也换掉。
            val navDirection = remember(nav.current) { nav.direction }
            AnimatedContent(
                targetState = nav.current,
                transitionSpec = {
                    val spec = tween<androidx.compose.ui.unit.IntOffset>(
                        durationMillis = 300, easing = FastOutSlowInEasing,
                    )
                    if (navDirection >= 0) {
                        (slideInHorizontally(spec) { it } togetherWith
                            slideOutHorizontally(spec) { -it / 4 })
                            .apply { targetContentZIndex = 1f }
                    } else {
                        (slideInHorizontally(spec) { -it / 4 } togetherWith
                            slideOutHorizontally(spec) { it })
                            .apply { targetContentZIndex = -1f }
                    }
                },
                label = "screenSwitch",
            ) { current ->
              Box(Modifier.fillMaxSize().background(Bg)) {
                when (current) {
                    Screen.Home -> ChatScreen(
                        state,
                        onOpenDrawer = { scope.launch { drawerState.open() } },
                        onOpenMemory = { nav.open(Screen.Editor("memory", "")) },
                    )
                    Screen.Hub -> HubScreen(state, onBack = { nav.back() })
                    // 管理中心一级（含原工具与能力 8 项 + 全部工具清单，中间层已取消）
                    Screen.Settings, Screen.Tools -> SettingsScreen(
                        state,
                        onOpenTool = { id ->
                            when (id) {
                                "tool-script" -> nav.open(Screen.Sub(4))
                                "tool-character" -> nav.open(Screen.Sub(5))
                                "tool-file" -> nav.open(Screen.Sub(6))
                                else -> nav.open(Screen.ToolsSection(id.removePrefix("tool-")))
                            }
                        },
                        onOpenSection = { id -> nav.open(Screen.SettingsSection(id)) },
                        onBack = { nav.back() },
                    )
                    is Screen.SettingsSection -> SettingsSectionPage(
                        state,
                        sectionId = current.id,
                        onOpenEditor = { kind, id -> nav.open(Screen.Editor(kind, id)) },
                        onBack = { nav.back() },
                    )
                    // 工具三级页（批 3）：分区内容整页，mcp:<id> 为单服务工具清单四级页
                    is Screen.ToolsSection -> ToolsScreen(
                        state,
                        section = current.id,
                        onOpenSection = { id -> nav.open(Screen.ToolsSection(id)) },
                        onOpenEditor = { kind, id -> nav.open(Screen.Editor(kind, id)) },
                        onBack = { nav.back() },
                        onOpenTab = { id -> nav.open(Screen.Sub(id)) },
                    )
                    // 编辑页（批 2 管理中心六页 + 批 4 工具页五页，kind 分发见 EditorPage）
                    is Screen.Editor -> EditorPage(
                        state,
                        kind = current.kind,
                        targetId = current.targetId,
                        onBack = { nav.back() },
                    )
                    Screen.Sessions -> SessionManagerScreen(state, onBack = { nav.back() })
                    is Screen.Sub -> when (current.id) {
                        4 -> ScriptsScreen(state, onBack = { nav.back() })
                        5 -> CharactersScreen(state, onBack = { nav.back() })
                        6 -> FilesScreen(state, onBack = { nav.back() })
                        7 -> VirtualDisplayScreen(state, onBack = { nav.back() })
                        8 -> TerminalScreen(state, onBack = { nav.back() })
                        else -> ChatScreen(
                            state,
                            onOpenDrawer = { scope.launch { drawerState.open() } },
                            onOpenMemory = { nav.open(Screen.Editor("memory", "")) },
                        )
                    }
                    is Screen.Review -> TaskReviewScreen(state, onBack = { nav.back() })
                }
              }
            }

            /*
             * 右侧「常用功能」面板：右缘往左滑滑出。
             *
             * 为什么叠在抽屉之上而不是抽屉里：抽屉管「有哪些会话」，
             * 这块管「现在最常做的几件事」，两件事不该混在一张列表里。
             * 面板只挂在主屏：二级页右滑应该是返回，不是开面板。
             */
            QuickPanel(
                state = state,
                progress = panelProgress,
                scope = scope,
                onClose = {
                    quickPanelOpen = false
                    scope.launch { animatePanelProgress(panelProgress, 0f, 256) }
                },
                onClosed = { quickPanelOpen = false },
            )
        }
    }

    // 挂在根级：不管用户当前停在哪一页，审批请求都必须立刻可见，
    // 否则 Agent 会静默卡在 await() 上，看起来像「没反应」。
    // 备份 SAF launcher 常驻根级：进了备份二级页一级列表已销毁，launcher 不能挂页面里
    SettingsSafHost(state)
    // 技能导入 SAF launcher 同样常驻根级：技能三级页销毁时导入回调写 host 不丢
    ToolsSafHost(state)
    // 在线更新弹窗挂根级：自动检查在任何页面查到新版都能弹，不只「关于」页。
    // 声明在审批弹窗之前：后声明的弹窗在上层，审批有倒计时，
    // 不能被更新弹窗盖住看不见、超时自动拒绝。
    UpdateDialogHost(state)
    ApprovalDialog(state)
    // 文档全屏阅读 + 批注浮层（P3）：挂根级，任何页都能打开
    state.shell.docRequest?.let { req ->
        DocReader(state, req) { state.shell.docRequest = null }
    }
    // ask_user 的提问卡片不在这里：它已经搬进对话页的流内（消息流下方、输入框上方）。
    // 更新公告：升级/首次安装后进 App 弹一次，看过即记版本号，同版本不再弹。
    UpdateAnnounceDialog(state)
    /*
     * 自动检查更新：冷启动延迟几秒后静默查一次（开关/5 分钟节流在
     * UpdateCenter.autoCheck 里判，不满足条件连请求都不发，零常驻开销）。
     *
     * 为什么延迟：启动瞬间要抢的资源太多（会话恢复、模型连接、首帧渲染），
     * 更新检查不急这几秒。为什么等公告：升级后首次进 App 会先弹更新公告，
     * 这时再叠一个「发现新版本」就是双弹窗——等公告被看过（lastSeenCode
     * 追上当前构建号）再查；最多等约一分钟，用户一直不关公告就放弃本次，
     * 下次启动/回前台再查（时间戳还没记，不会被节流吞掉）。
     */
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(4_000)
        val code = state.settingsHost.verCode.toInt()
        var waitedMs = 0
        while (code > 0 && state.prefs.lastSeenCode < code && waitedMs < 60_000) {
            kotlinx.coroutines.delay(2_000)
            waitedMs += 2_000
        }
        if (code <= 0 || state.prefs.lastSeenCode >= code) {
            UpdateCenter.autoCheck(state.prefs, code)
        }
    }
    /*
     * 回前台也查：进程没被系统杀掉时冷启动的 LaunchedEffect 永远不会重跑，
     * App 在后台挂一整天、新版发了也不知道（用户「打开没弹更新」多半是这种）。
     * 节流在 autoCheck 里（5 分钟），切来切去不会连环请求；公告还没看过时
     * 不查，免得和更新公告叠双弹窗（口径同上面冷启动那段）。
     * 首次 ON_RESUME 跳过：那是冷启动本身，上面延迟 4 秒/等公告那套
     * 才是冷启动的正路，这里抢先查会把延迟设计架空还先占节流戳。
     */
    val lifecycleOwner = LocalLifecycleOwner.current
    var firstResume by remember { mutableStateOf(true) }
    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_RESUME && firstResume) {
                firstResume = false
            } else if (e == Lifecycle.Event.ON_RESUME) {
                val code = state.settingsHost.verCode.toInt()
                if (code <= 0 || state.prefs.lastSeenCode >= code) {
                    UpdateCenter.autoCheck(state.prefs, code)
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }
}

/**
 * 软键盘当前遮住的高度（px，0 = 没弹出）。
 *
 * adjustResize 下 WindowInsets.ime 恒为 0，只能拿根视图高度减窗口可见
 * 区域底部：差值超过根高 15% 判定键盘弹出（导航栏/手势条的差值远小于
 * 这个阈值），差值本身就是键盘高度。frame 由调用方传入复用，布局回调
 * 里不分配新 Rect。根高还没量出来（首帧）时返回 0，不误报键盘开着。
 */
private fun View.keyboardHiddenPx(frame: Rect): Int {
    getWindowVisibleDisplayFrame(frame)
    val rootH = rootView.height
    if (rootH <= 0) return 0
    val hidden = rootH - frame.bottom
    return if (hidden > rootH * 0.15f) hidden else 0
}

/**
 * 把屏幕左右两条边从系统返回手势里划出来，交给 App 自己用。
 *
 * 主页上：左边归会话抽屉、右边归常用功能面板——两边都跟手拖动，方向完全对称。
 * 二级页上：不划，系统返回手势照旧，从任意一条边往里滑都是返回。
 *
 * 不做这一步，手指落在系统手势区（左右各约 24dp）会被系统直接判成「返回」，
 * App 连 down 事件都收不到：右边缘的表现是"怎么滑都没反应"；
 * 左边缘更糟——想拉出会话抽屉，结果 App 被退到桌面。
 */
private fun Activity.claimEdgeGestures(
    claimLeft: Boolean,
    claimRight: Boolean,
    widthDp: Int = 26,
) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
    val dv = window.decorView
    val applyRect = {
        val w = dv.width
        val h = dv.height
        if (w > 0 && h > 0) {
            val px = (widthDp * dv.resources.displayMetrics.density).toInt()
            val rects = ArrayList<Rect>(2)
            if (claimLeft) rects.add(Rect(0, 0, px, h))
            if (claimRight) rects.add(Rect(w - px, 0, w, h))
            dv.systemGestureExclusionRects = rects
        }
    }
    applyRect()
    // 首帧 decorView 可能还没量出宽高，补一次
    dv.post { applyRect() }
}
