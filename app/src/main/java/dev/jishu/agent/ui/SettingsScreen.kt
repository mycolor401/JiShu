package dev.jishu.agent.ui


import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.widget.Toast
import dev.jishu.agent.store.BackupManager
import dev.jishu.agent.store.TeamTask
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.IconButton
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ChevronRight
import dev.jishu.agent.tools.TeamTaskSpec
import java.io.File
import kotlinx.coroutines.launch
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Article
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.foundation.border
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import dev.jishu.agent.core.PromptAssets
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.zIndex
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import dev.jishu.agent.core.EnvInstallState
import dev.jishu.agent.core.inferContextWindow
import dev.jishu.agent.core.parseCount
import dev.jishu.agent.core.McpServerConfig
import dev.jishu.agent.core.ModelProfile
import dev.jishu.agent.core.ProotEnv
import dev.jishu.agent.core.Prefs
import dev.jishu.agent.core.QuickCommand
import dev.jishu.agent.core.PromptItem
import dev.jishu.agent.core.RootfsInstaller
import dev.jishu.agent.core.Schedule
import dev.jishu.agent.core.Thinking
import dev.jishu.agent.core.Endpoints
import dev.jishu.agent.core.ModelName
import dev.jishu.agent.core.AppMeta
import dev.jishu.agent.core.Changelog
import dev.jishu.agent.core.MAX_ITERATIONS_CAP
import dev.jishu.agent.gui.A11yBootstrap
import dev.jishu.agent.runtime.RunnerService
import dev.jishu.agent.runtime.ScheduleRunner
import dev.jishu.agent.runtime.Scheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 空 id 表示"没有正在编辑的定时任务" */
private const val EMPTY_ID = ""


/** 分区图标的分组色调：8 张卡全绿时扫读只能靠读字，按用途分组后先看颜色再读字。 */
private object SectionTint {
    @get:Composable val Core: Color get() = tintFor(0)      // 模型、提示词
    @get:Composable val Runtime: Color get() = tintFor(2)   // Shell、Linux 环境
    @get:Composable val Auto: Color get() = tintFor(4)      // 快捷指令、自动化
    @get:Composable val Data: Color get() = tintFor(3)      // 备份、权限
    @get:Composable val Look: Color get() = tintFor(1)      // 主题外观
}

/** 设置分区 key → 管理中心分类 key：外部跳转（如中枢的「自动化」）直接落到对应分类 */
private fun sectionCategory(section: String): String? = when (section) {
    "fav" -> "fav"
    "model", "prompts", "quick", "voice", "media" -> "ai"
    "agent", "auto" -> "agent"
    "theme", "notify" -> "general"
    "perm", "backup", "diag" -> "device"
    else -> null
}

@Composable
fun SettingsScreen(app: AppState, onOpenTools: () -> Unit = {}, onBack: (() -> Unit)? = null) {
    val p = app.prefs
    val ctx = LocalContext.current
    val verName = remember {
        runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull().orEmpty()
    }
    // versionCode（构建号）：和 versionName 一起显示成「v1.2.8(1395)」。
    // 每次出包 code 自增（gradle 里 version.properties 单调自增），用户一眼就能确认装的是不是新包。
    // API 28+ 用 longVersionCode（versionCode 已废弃），26~27 回落旧字段。
    val verCode = remember {
        runCatching {
            val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) pi.longVersionCode
            else @Suppress("DEPRECATION") pi.versionCode.toLong()
        }.getOrDefault(0L)
    }
    // 手动查看更新公告的开关（自动弹窗在 App 根级，这里是用户主动点开的重看入口）
    var showChangelog by remember { mutableStateOf(false) }
    // 本次构建的自动公告（构建期生成 assets/changelog.txt）。和根级自动弹窗读同一份，
    // 免得「自动弹的是这版，手动点开却是上一版」。
    val autoNote = rememberAutoNote()

    // 分区折叠状态：空串表示全部收起。点卡片原地展开，不再整页跳转

    // 系统返回手势：有展开的分区时先收起，符合「返回上一层」的直觉
    // 系统返回：先收起展开的分区（含 Linux 环境分区），再交给 App 层返回上一页
    BackHandler(enabled = app.shell.settingsOpen.isNotEmpty() || app.envOpenEnv) {
        if (app.shell.settingsOpen.isNotEmpty()) app.shell.settingsOpen = "" else app.envOpenEnv = false
    }

    // 模型
    var profiles by remember { mutableStateOf(p.profiles) }
    var activeId by remember { mutableStateOf(p.activeProfileId) }
    var editModel by remember { mutableStateOf<ModelProfile?>(null) }
    var testResult by remember { mutableStateOf("") }
    // 思考等级：四个档位直接落 prefs，下一轮请求即生效
    var thinkLvl by remember { mutableStateOf(p.thinkingLevel) }

    // MCP
    var mcpList by remember { mutableStateOf(p.mcpServers) }

    // 定时任务 / 授权
    var schedList by remember { mutableStateOf(p.schedules) }
    var editSched by remember { mutableStateOf(Schedule().copy(id = EMPTY_ID)) }
    var logSchedId by remember { mutableStateOf("") }
    var runningId by remember { mutableStateOf("") }
    // 定时任务「立即运行」会阻塞，跑在后台线程，回来再用主线程 handler 更新界面
    val uiHandler = remember { android.os.Handler(android.os.Looper.getMainLooper()) }
    var allowList by remember { mutableStateOf(p.alwaysAllow) }

    // 权限快照：每次回到前台重算，才能反映用户刚从系统设置页改完的结果
    var perms by remember { mutableStateOf(Perms.snapshot(ctx)) }
    // 无障碍「一键开启」：有 root 就直接写系统设置，没 root 才引导去系统页
    var rootOk by remember { mutableStateOf(false) }
    // 正在执行 root 一键授权的权限 key（"" 表示空闲）
    var busyKey by remember { mutableStateOf("") }
    var permMsg by remember { mutableStateOf("") }
    val a11yScope = rememberCoroutineScope()

    // 会话备份：导出/导入走 SAF，launcher 提到顶层保证分区折叠时回调依然有效
    var backupMsg by remember { mutableStateOf("") }
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) a11yScope.launch {
            try {
                val n = withContext(Dispatchers.IO) { BackupManager.export(ctx, app.repo, app.prefs, uri) }
                backupMsg = "已导出 $n 个会话"
                Toast.makeText(ctx, backupMsg, Toast.LENGTH_LONG).show()
            } catch (e: Exception) {
                backupMsg = "导出失败：${e.message}"
                Toast.makeText(ctx, backupMsg, Toast.LENGTH_LONG).show()
            }
        }
    }
    LaunchedEffect(Unit) {
        rootOk = withContext(Dispatchers.IO) { A11yBootstrap.hasRootCached() }
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_RESUME) perms = Perms.snapshot(ctx)
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    // 智能体 / Shell
    // 系统提示词预设（多条，全部启用的拼接进系统提示）
    var promptList by remember { mutableStateOf(p.promptItems()) }
    var editPrompt by remember { mutableStateOf<PromptItem?>(null) }
    var quickList by remember { mutableStateOf(p.quickCommands) }
    var editQuick by remember { mutableStateOf<QuickCommand?>(null) }
    var rootDefault by remember { mutableStateOf(p.useRootByDefault) }
    // 网络工具能否访问本机/局域网（默认关，见 UrlGuard）
    var allowLocalNet by remember { mutableStateOf(p.allowLocalNet) }
    // 破甲模式：独立开关，不放进「提示词」列表（那是用户可编辑的条目，
    // 混进去会出现「改坏了却以为还开着」的问题）
    var unrestricted by remember { mutableStateOf(p.unrestrictedMode) }
    var proot by remember { mutableStateOf(p.prootPrefix) }
    // 旧版本可能存着 2（已废档），归一化到两档
    var autoLevel by remember { mutableStateOf(if (p.autoApproveLevel >= 1) 1 else 0) }
    var stepMode by remember { mutableStateOf(p.stepMode) }
    var autoHeal by remember { mutableStateOf(p.autoHealA11y) }
    // 悬浮胶囊开关：默认读配置，改完立刻写回（CapsuleBus 内存态同步，不用重启）
    var capsuleOn by remember { mutableStateOf(p.capsuleEnabled) }
    // 自动返航开关：同样默认读配置、改完立刻写回（下一批工具就按新值判）
    var autoReturn by remember { mutableStateOf(p.autoReturnToChat) }
    // 通知与中枢：通知优先 + 三类提醒开关（改完立刻写回，下一事件就按新值判）
    var notifyFirst by remember { mutableStateOf(p.notifyFirst) }
    var notifyNeedsYou by remember { mutableStateOf(p.notifyNeedsYou) }
    var notifyDone by remember { mutableStateOf(p.notifyDone) }
    var notifyTeam by remember { mutableStateOf(p.notifyTeam) }
    // 语音：朗读 / 语音输入引擎与转写配置
    var voiceAutoSpeak by remember { mutableStateOf(p.voiceAutoSpeak) }
    var voiceAsrEngine by remember { mutableStateOf(p.voiceAsrEngine) }
    var voiceAsrProfileId by remember { mutableStateOf(p.voiceAsrProfileId) }
    var voiceAsrModel by remember { mutableStateOf(p.voiceAsrModel) }
    var voiceLang by remember { mutableStateOf(p.voiceLanguage) }
    var maxIter by remember { mutableStateOf(p.maxIterations.toString()) }
    // 留空 = 自动（取窗口 85%）。自动态显示成具体数字会让人以为手填过，反而不敢清空
    var compact by remember { mutableStateOf(if (p.compactThresholdIsAuto) "" else p.compactThreshold.toString()) }
    var shellTo by remember { mutableStateOf(p.shellTimeout.toString()) }

    // 三层专家监督（默认关）：总开关 + 四个阈值
    var superviseOn by remember { mutableStateOf(p.superviseEnabled) }
    var stuckLimit by remember { mutableStateOf(p.superviseStuckLimit.toString()) }
    var noProgLimit by remember { mutableStateOf(p.superviseNoProgressLimit.toString()) }
    var buildFailLimit by remember { mutableStateOf(p.superviseBuildFailLimit.toString()) }
    // 上下文预警用百分比整数输入（85=85%），内部转 Float，兼容数字键盘
    var ctxWarnPct by remember { mutableStateOf((p.superviseContextWarnRatio * 100).toInt().toString()) }

    // 第二层专家精判：开关 + 专家档案选择（空 = 跟随当前模型）
    var superviseExpertOn by remember { mutableStateOf(p.superviseExpertEnabled) }
    var expertProfileId by remember { mutableStateOf(p.superviseExpertProfileId) }

    fun reloadModels() {
        profiles = p.profiles
        activeId = p.activeProfileId
    }

    // 导入备份。
    //
    // 必须放在所有 remember 状态声明之后：它要把导入结果同步回本页的局部副本
    // （profiles/schedList/mcpList/quickList/promptList...），这些变量在上面才声明。
    // 原先这里没有这段同步，表现就是「导入成功、Toast 也弹了，但列表里看不到
    // 新增的模型和任务，得切走再切回设置页才出现」——也就是那个刷新 bug。
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) a11yScope.launch {
            try {
                val r = withContext(Dispatchers.IO) { BackupManager.import(ctx, app.repo, app.prefs, uri) }
                // BackupManager 写的是 Prefs，而本页列表是 remember 的局部副本，
                // 不同步 = 界面还停在导入前的旧数据。逐项从 Prefs 重读一遍。
                reloadModels()
                schedList = p.schedules
                mcpList = p.mcpServers
                quickList = p.quickCommands
                promptList = p.promptItems()
                allowList = p.alwaysAllow
                thinkLvl = p.thinkingLevel
                backupMsg = "已导入 ${r.sessions} 个会话，跳过 ${r.skipped} 个（已存在），新增 ${r.profiles} 个模型"
                Toast.makeText(ctx, backupMsg, Toast.LENGTH_LONG).show()
            } catch (e: Exception) {
                backupMsg = "导入失败：${e.message}"
                Toast.makeText(ctx, backupMsg, Toast.LENGTH_LONG).show()
            }
        }
    }

    fun persist() {
        p.useRootByDefault = rootDefault
        p.allowLocalNet = allowLocalNet
        p.prootPrefix = proot
        p.autoApproveLevel = autoLevel
        p.stepMode = stepMode
        p.autoHealA11y = autoHeal
        p.maxIterations = parseCount(maxIter)?.coerceIn(1, MAX_ITERATIONS_CAP) ?: 24
        // 窗口跟着模型档案走，这里不再写全局值；压缩阈值留空就是自动（读时取窗口 85%）。
        // 注意：这里**不**把阈值夹到窗口上限。夹会静默改掉用户填的数，看着就像「存不住」；
        // 真正读的时候 Prefs.compactThreshold 里已经 coerceAtMost(contextLimit) 兜了底。
        p.compactThreshold = parseCount(compact)?.takeIf { it > 0 }?.coerceAtLeast(1_000) ?: 0
        p.shellTimeout = parseCount(shellTo)?.coerceIn(5, 900) ?: 120
        // 三层专家监督：默认关，阈值做范围校验，防止误填把监督变得过于敏感或形同虚设
        p.superviseEnabled = superviseOn
        // 范围与兜底必须和 Prefs 的 setter / getter 默认值一致，否则界面显示值与实际生效值会不一致
        p.superviseStuckLimit = parseCount(stuckLimit)?.coerceIn(2, 10) ?: 3
        p.superviseNoProgressLimit = parseCount(noProgLimit)?.coerceIn(3, 20) ?: 6
        p.superviseBuildFailLimit = parseCount(buildFailLimit)?.coerceIn(1, 5) ?: 2
        p.superviseContextWarnRatio = (parseCount(ctxWarnPct)?.coerceIn(50, 95) ?: 85) / 100f
        p.superviseExpertEnabled = superviseExpertOn
        p.superviseExpertProfileId = expertProfileId
    }

    val cfgCount = profiles.count { it.baseUrl.isNotBlank() && it.apiKey.isNotBlank() }
    val mcpOn = mcpList.count { it.enabled && it.url.isNotBlank() }

    // ---- 1466 管理中心重构：分类标签 + 搜索 ----
    // 原先 14 个折叠卡混在 3 个弱分组里（「常用」塞了 7 张主题各异的卡），一屏扫不完也找不着。
    // 现在按用途拆成 5 个分类，顶部固定页名，分类内只列相关卡片，跨分类搜索兜底。
    val settingsTabs = listOf(
        "fav" to "常用",
        "ai" to "模型与对话",
        "agent" to "智能体",
        "general" to "外观与通知",
        "device" to "设备与数据",
        "about" to "关于",
    )
    var settingsTab by remember {
        mutableStateOf(sectionCategory(app.shell.settingsOpen) ?: app.shell.settingsTab)
    }
    var settingsQuery by remember { mutableStateOf("") }
    fun switchTab(tab: String) {
        settingsTab = tab
        app.shell.settingsTab = tab
        settingsQuery = ""
        app.shell.settingsOpen = ""
        app.envOpenEnv = false
        a11yScope.launch { app.settingsScroll.scrollTo(0) }
    }
    // 某张卡当前是否显示：搜索时跨分类按关键词匹配，平时只看当前分类
    fun catShow(cat: String, keys: String): Boolean {
        val q = settingsQuery.trim().lowercase()
        if (q.isNotEmpty()) return keys.lowercase().contains(q)
        return cat == settingsTab
    }

    // 伪玻璃叠层：与能力页同款——内容占满整页从半透明顶栏下滚过，顶栏浮在上层
    Box(Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        var headerPx by remember { mutableStateOf(with(density) { 84.dp.roundToPx() }) }
        JHeader(
            // 1466：顶栏恢复为固定页标题「管理中心」，模型/MCP 状态摘要挪到副标题
            title = "管理中心",
            subtitle = when {
                cfgCount == 0 -> "还没有可用模型，先到「模型与对话」里添加"
                else -> "$cfgCount 个模型可用 · $mcpOn 个 MCP · 当前 ${p.activeProfile.name}"
            },
            subtitleColor = if (cfgCount == 0) Warn else TextDim,
            titleSize = 22.sp,
            titleWeight = FontWeight.Bold,
            titleEllipsize = true,
            titleColor = TextMain,
            leading = { if (onBack != null) JIconButton(Icons.Outlined.ArrowBack, "返回") { onBack() } },
            barAlpha = dev.jishu.agent.core.headerBarAlpha(app.glassCfg.top, app.glassCfg.alpha),
            fadeBottom = app.glassCfg.top,
            modifier = Modifier
                .align(Alignment.TopStart)
                .zIndex(1f)
                .onSizeChanged { headerPx = it.height },
        )
        Column(
            // 顶部留白 = 实测栏高 + 10dp 呼吸位，与能力页同一口径
            Modifier.fillMaxSize().verticalScroll(app.settingsScroll).padding(
                PaddingValues(
                    start = 16.dp, end = 16.dp,
                    top = with(density) { headerPx.toDp() } + 10.dp,
                    bottom = 24.dp,
                )
            ),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            val granted = perms.count { it.granted }
            val a11yOff = perms.any { it.key == "a11y" && !it.granted }

            OutlinedTextField(
                value = settingsQuery,
                onValueChange = { v ->
                    settingsQuery = v
                    app.shell.settingsOpen = ""
                    app.envOpenEnv = false
                },
                singleLine = true,
                placeholder = { Text("搜索设置：模型、权限、语音…", color = TextDim, fontSize = 13.sp) },
                leadingIcon = { Icon(Icons.Filled.Search, null, tint = TextDim, modifier = Modifier.size(18.dp)) },
                trailingIcon = {
                    if (settingsQuery.isNotEmpty()) {
                        IconButton(onClick = { settingsQuery = "" }) {
                            Icon(Icons.Filled.Close, "清空搜索", tint = TextDim, modifier = Modifier.size(18.dp))
                        }
                    }
                },
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = AccentLine,
                    unfocusedBorderColor = Line,
                    focusedContainerColor = Card,
                    unfocusedContainerColor = Card,
                    cursorColor = AccentDeep,
                    focusedTextColor = TextMain,
                    unfocusedTextColor = TextMain,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
            if (settingsQuery.isBlank()) {
                /*
                 * 分类排成两行三列，不再用横向滚动。
                 *
                 * 1466 那版把五个分类标签横排一行，实测宽度约 430dp，
                 * 而 360dp 屏扣掉内边距只剩 328dp——「关于」被挤到屏幕外，
                 * 要横着滑才能看见，等于把版本/更新/作者这些最该一眼看到的东西藏起来了。
                 * 两行三列后每一格都是满宽的一等公民，六个分类一眼扫完。
                 */
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    settingsTabs.chunked(3).forEach { row ->
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            row.forEach { (key, label) ->
                                val on = settingsTab == key
                                Surface(
                                    shape = RoundedCornerShape(999.dp),
                                    color = if (on) AccentDeep else Card,
                                    border = BorderStroke(1.dp, if (on) AccentDeep else Line),
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(999.dp))
                                        .clickable { switchTab(key) },
                                ) {
                                    Box(
                                        Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 7.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            label,
                                            color = if (on) Color.White else TextSub,
                                            fontSize = 13.sp,
                                            fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }
                            // 补空位：最后一行不满三个时，不要让剩下的格被拉宽
                            repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
            } else {
                JHint("在全部设置中搜索「${settingsQuery.trim()}」，清空搜索框恢复分类浏览。")
            }
            Spacer(Modifier.height(2.dp))

            if (catShow("fav", "常用 功能 收藏 收藏夹 面板 右侧 快捷入口 快捷功能")) {
            SettingSection(
                icon = Icons.Outlined.Star,
                title = "常用功能收藏夹",
                tint = SectionTint.Auto,
                summary = "挑几个常用的，右滑面板里一点就走",
                expanded = app.shell.settingsOpen == "fav",
                onToggle = { app.shell.settingsOpen = if (app.shell.settingsOpen == "fav") "" else "fav" },
            ) {
                FavoriteFeaturesSection(app)
            }
            }
            if (catShow("ai", "模型 密钥 api key 思考 推理 档案 model 连接 测试 上下文")) {
            SettingSection(
                icon = Icons.Outlined.Psychology,
                title = "模型",
                tint = SectionTint.Core,
                summary = if (cfgCount == 0) "还没配置，点开添加" else "当前 ${p.activeProfile.name} · ${cfgCount} 个可用",
                warn = cfgCount == 0,
                expanded = app.shell.settingsOpen == "model",
                onToggle = { app.shell.settingsOpen = if (app.shell.settingsOpen == "model") "" else "model" },
            ) {
            JCard {
                JCardTitle("我的模型") {
                    TextButton(onClick = {
                        editModel = ModelProfile()
                    }) {
                        Text("+ 添加", color = AccentDeep, fontSize = 13.sp)
                    }
                }
                JHint("点卡片切换，点「编辑」改参数。可存多套：日常用便宜的，看图切视觉。")

                Spacer(Modifier.height(2.dp))
                profiles.forEach { prof ->
                    val selected = prof.id == activeId
                    Surface(
                        color = if (selected) AccentSoft else CardAlt,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, if (selected) AccentLine else Color.Transparent),
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable {
                            p.selectProfile(prof.id)
                            activeId = prof.id
                            testResult = ""
                        },
                    ) {
                        Row(
                            Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = if (selected) Accent else Color.White,
                                modifier = Modifier.size(26.dp),
                            ) {
                                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    Text(
                                        prof.name.take(1),
                                        color = if (selected) Color.White else TextSub,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                            }
                            Column(Modifier.weight(1f).padding(start = 10.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    // 档案名用户自填，可能很长；后面最多还跟三个 JChip。
                                    // 名字拿剩余空间并单行省略（fill=false：短名仍是自然宽），
                                    // 否则长名字 + 三个 chip 一起抢宽会把 chip 压扁成竖排字。
                                    Text(
                                        prof.name,
                                        color = if (selected) AccentDeep else TextMain,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false),
                                    )
                                    if (selected) {
                                        Spacer(Modifier.width(6.dp))
                                        JChip("当前", AccentDeep, Color.White)
                                    }
                                    if (prof.vision) {
                                        Spacer(Modifier.width(4.dp))
                                        JChip("图片", AccentDeep, AccentLine)
                                    }
                                    if (prof.apiKey.isBlank()) {
                                        Spacer(Modifier.width(4.dp))
                                        JChip("缺密钥", Danger, DangerSoft)
                                    }
                                }
                                Text(
                                    "${prof.model.ifBlank { "未填模型" }} · ${hostOf(prof.baseUrl)}",
                                    color = TextDim,
                                    fontSize = 10.sp,
                                    fontFamily = FontFamily.Monospace,
                                    modifier = Modifier.padding(top = 1.dp),
                                )
                                // 档案下还有别的模型可切：露一行提示，不然用户不知道这里能选
                                val extra = prof.models.count { it.isNotBlank() && it != prof.model }
                                if (extra > 0) {
                                    Text(
                                        "另有 $extra 个模型可在对话页切换",
                                        color = TextDim,
                                        fontSize = 11.sp,
                                        modifier = Modifier.padding(top = 1.dp),
                                    )
                                }
                            }
                            TextButton(onClick = { editModel = prof }) {
                                Text("编辑", color = TextSub, fontSize = 11.5.sp)
                            }
                        }
                    }
                }

                if (profiles.isEmpty()) {
                    JHint("还没有模型。点右上角「+ 添加」填一个 OpenAI 兼容端点。")
                }

                JDivider()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    JButton("测试当前模型", small = true, kind = JBtn.Secondary, onClick = {
                        testResult = "测试中…"
                        app.testConnection { testResult = it }
                    })
                    Text(
                        testResult,
                        color = when {
                            testResult.startsWith("连接成功") -> AccentDeep
                            testResult == "测试中…" || testResult.isBlank() -> TextDim
                            else -> Danger
                        },
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        modifier = Modifier.padding(start = 10.dp).weight(1f),
                    )
                }
                JHint("测试会真的发一次最小请求，消耗几分钱 token。")
            }
            JGroupLabel("思考等级")
            JCard {
                JCardTitle("模型的思考强度")
                JHint("能禁用的端点会真的关掉；reasoner 类模型关不彻底，要彻底不思考请换模型。")
                // 六档横排放不下，改成两行三列：关/低/中 一行，高/超高/最高 一行。
                // 档位顺序与 Thinking.LEVELS 一致，label 也由 Thinking 统一提供，
                // 避免两处 UI 各写一份字符串、改档位时漏改一处。
                val thinkRows = Thinking.LEVELS.chunked(3)
                thinkRows.forEach { row ->
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        row.forEach { v ->
                            val on = thinkLvl == v
                            // 该端点的原生上限：超过它的档位会被夹住，标灰免得以为调了没用。
                            // 判定要同时看地址与模型名——中转地址后面挂的往往才是决定方言的那个。
                            val cap = Thinking.maxNativeLevel(p.baseUrl, p.model)
                            val beyond = cap != null && v != Thinking.OFF &&
                                Thinking.LEVELS.indexOf(v) > Thinking.LEVELS.indexOf(cap)
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = if (on) AccentSoft else CardAlt,
                                border = BorderStroke(
                                    1.dp,
                                    if (on) AccentLine else Color.Transparent,
                                ),
                                modifier = Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).clickable {
                                    thinkLvl = v
                                    p.thinkingLevel = v
                                },
                            ) {
                                Box(
                                    Modifier.fillMaxWidth().padding(vertical = 9.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        Thinking.label(v),
                                        color = when {
                                            on -> AccentDeep
                                            beyond -> TextSub.copy(alpha = 0.45f)
                                            else -> TextSub
                                        },
                                        fontSize = 13.sp,
                                        fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                                    )
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                }
                // 明确说出「这一档会被端点夹住」，否则用户选完发现没变化会以为设置坏了
                val capLvl = Thinking.maxNativeLevel(p.baseUrl, p.model)
                when {
                    capLvl == null && Thinking.switchOnly(p.baseUrl, p.model) ->
                        JHint("当前模型只有思考开关，没有档位。")
                    capLvl == null ->
                        JHint("当前模型没有思考参数，档位不生效。")
                    Thinking.LEVELS.indexOf(capLvl) < Thinking.LEVELS.indexOf(Thinking.MAX) ->
                        JHint("当前模型原生最高只到「${Thinking.label(capLvl)}」，选更高的会被自动夹到这一档。")
                    else -> Unit
                }
                JHint("档次越高，同一句话越慢、token 越多，但难题的推理更完整。")
            }
            }
            }
            if (catShow("agent", "智能体 shell 审批 严格 折中 单步 轮次 压缩 破甲 root 容器 网络 局域网 监督 质量")) {
            SettingSection(
                icon = Icons.Outlined.Terminal,
                title = "智能体与 Shell",
                tint = SectionTint.Runtime,
                summary = "审批 · 单步 · root · 网络 · 质量监督",
                expanded = app.shell.settingsOpen == "agent",
                onToggle = { app.shell.settingsOpen = if (app.shell.settingsOpen == "agent") "" else "agent" },
            ) {
            JGroupLabel("审批与轮次")
            JCard {
                JCardTitle("审批级别")
                // 两个档位改成横排胶囊：原来是两张各占 ~100dp 的大卡（圆点 + 标题 + 说明），
                // 两个选项就吃掉半屏，而它们的差别只有一句话。
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LevelChip(
                        selected = autoLevel == 0,
                        title = "严格",
                        modifier = Modifier.weight(1f),
                    ) { autoLevel = 0; persist() }
                    LevelChip(
                        selected = autoLevel == 1,
                        title = "折中",
                        modifier = Modifier.weight(1f),
                    ) { autoLevel = 1; persist() }
                }
                // 当前档位的一句话解释，只显示选中的那条，不再两条都铺
                JHint(
                    if (autoLevel == 0) "所有写操作和高危操作都先问我"
                    else "写操作自动放行，高危操作仍然问我"
                )
                CollapsibleHint(
                    "高危操作（root 执行、删除文件、改系统设置）永远会单独询问，" +
                        "「总是允许」过的才会免问 —— 这道闸门不会因为档位被绕过。"
                )
                JDivider()
                JSwitchRow(
                    title = "单步模式",
                    subtitle = "每跑完一批工具就暂停，你看过结果再点右上角「继续」",
                    checked = stepMode,
                    onChange = { stepMode = it; persist() },
                    accent = Accent,
                )
                JDivider()
                // 两个数字框并排：它们都是「一轮跑多深」的旋钮，各自占满一整行时
                // 中间夹着两段说明，视线要跨过三屏才能对照着调，实际用起来很别扭。
                // 并排后一眼能同时看到两个值，说明文字统一收到下面。
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    JField(
                        "最大工具轮次", maxIter, { maxIter = it; persist() }, "24",
                        number = true, modifier = Modifier.weight(1f),
                    )
                    JField(
                        "压缩阈值", compact, { compact = it; persist() }, "留空 = 自动",
                        number = true, modifier = Modifier.weight(1f),
                    )
                }
                CollapsibleHint(
                    "最大工具轮次：单个任务最多跑多少轮工具，范围 1-$MAX_ITERATIONS_CAP、默认 24，" +
                        "编译或大规模改文件可调高，轮次越多越费 token。"
                )
                CollapsibleHint(
                    "压缩阈值：留空即自动，取窗口的 50%（曾被端点以超窗拒收过的话还会再压低）。" +
                        "历史超过阈值就压缩早期对话，留摘要 + 最近消息。发送前还会按窗口 85% 再兜一次底，" +
                        "所以即使阈值填大了也不会把请求顶爆。填 0 或清空都等于自动。"
                )
                JHint(
                    "当前 ${fmtWindow(p.contextLimit)} token" +
                        if (p.activeProfile.contextWindow > 0) "（档案里手填的）"
                        else "（按模型名推断，认不出按 32k；要改去「模型」里编辑）"
                )
            }
            JGroupLabel("运行模式")
            JCard {
                JSwitchRow(
                    title = "破甲模式（无限制）",
                    subtitle = "操作者意图优先，不重复声明边界。开启后每轮系统提示都会追加这段人设；" +
                        "与「提示词」里的条目互不影响，关掉即恢复默认",
                    checked = unrestricted,
                    onChange = {
                        unrestricted = it
                        p.unrestrictedMode = it
                        // 必须清缓存：系统提示按 epoch 缓存，不清的话这次改动
                        // 要等重启/换角色才生效，看起来像「开关没用」
                        app.invalidatePromptCache()
                    },
                    accent = Danger,
                )
                JHint("只管说话方式与遇阻策略，不改审批/root/沙箱这些执行闸门。")
            }
            JGroupLabel("Shell")
            JCard {
                JSwitchRow(
                    title = "默认使用 root",
                    subtitle = "开启后 sh 工具默认以 su -c 执行（终端页可临时切换）",
                    checked = rootDefault,
                    onChange = { rootDefault = it; persist() },
                    accent = Danger,
                )
                JDivider()
                JField("默认超时（秒）", shellTo, { shellTo = it; persist() }, "120", number = true)
                JField(
                    "容器前缀（可选）", proot, { proot = it; p.prootPrefix = it },
                    placeholder = "proot-distro login ubuntu --",
                )
                JHint("填了前缀，非 root 命令会包进该容器执行；留空表示直接在 Android 上跑。")
            }

            JGroupLabel("网络")
            JCard {
                JSwitchRow(
                    title = "允许访问本机与局域网",
                    subtitle = "开启后 web_fetch / http_request / web_search 可以访问 127.*、10.*、" +
                        "192.168.*、169.254.*、localhost 等地址。默认关闭：本机的调试端口、" +
                        "adb、路由器管理页都默认信任本机请求，模型不该能替你访问它们",
                    checked = allowLocalNet,
                    onChange = { allowLocalNet = it; persist() },
                    accent = Danger,
                )
                JHint("公网地址不受这个开关影响；关着的时候模型抓到内网地址会被直接拒绝并说明原因。")
            }

            JCard {
                JCardTitle("质量监督（跑偏监测）")
                JHint("默认关闭，零额外成本。开启后长任务死磕、无进展、构建连败都会自动提醒或暂停。")
                JSwitchRow(
                    title = "启用三层专家监督",
                        subtitle = "第一层规则监测跑偏信号，命中即提醒或暂停；默认关闭，零额外成本",
                        checked = superviseOn,
                        onChange = { superviseOn = it; persist() },
                        accent = Accent,
                    )
                    JDivider()
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        JField("死磕上限", stuckLimit, { stuckLimit = it; persist() }, "3", number = true, modifier = Modifier.weight(1f))
                        JField("无进展上限", noProgLimit, { noProgLimit = it; persist() }, "6", number = true, modifier = Modifier.weight(1f))
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        JField("构建连败上限", buildFailLimit, { buildFailLimit = it; persist() }, "2", number = true, modifier = Modifier.weight(1f))
                        JField("上下文预警%", ctxWarnPct, { ctxWarnPct = it; persist() }, "85", number = true, modifier = Modifier.weight(1f))
                    }
                    JHint("同工具同参数连败→暂停；连续多轮无成功→提醒；build_apk 连败→暂停；用量超比例→提醒收尾。")
                    JDivider()
                    JSwitchRow(
                        title = "启用专家精判",
                        subtitle = "规则发现「疑似语义跑偏」时才调一次专家模型精细判断，避免误伤；专家调用另算 token",
                        checked = superviseExpertOn,
                        onChange = { superviseExpertOn = it; persist() },
                        accent = Accent,
                    )
                    if (superviseExpertOn) {
                        JDivider()
                        JCardTitle("专家档案")
                        LevelRow(
                            selected = expertProfileId.isBlank(),
                            title = "跟随当前模型",
                            desc = "用当前选中的模型（${p.activeProfile.name}）",
                            onClick = { expertProfileId = ""; persist() },
                        )
                        profiles.forEach { prof ->
                            LevelRow(
                                selected = expertProfileId == prof.id,
                                title = prof.name,
                                desc = "${prof.model} · ${prof.baseUrl}",
                                onClick = { expertProfileId = prof.id; persist() },
                            )
                        }
                    }
                }
            }
            }
            if (catShow("ai", "提示词 规则 人设 系统 prompt 追加")) {
            SettingSection(
                icon = Icons.Outlined.Article,
                title = "提示词",
                tint = SectionTint.Core,
                summary = "内置规则十层 + 我的追加",
                expanded = app.shell.settingsOpen == "prompts",
                onToggle = { app.shell.settingsOpen = if (app.shell.settingsOpen == "prompts") "" else "prompts" },
            ) {
                PromptLayersSection(app)
            JCard {
                JCardTitle("长期生效的额外要求")
                JHint("启用的条目拼在系统提示后面，每轮都带上。")
                // 保存并同步到 Prefs；PromptItem.copy 生成新对象触发重组
                val savePrompts: (List<PromptItem>) -> Unit = { list ->
                    promptList = list
                    p.setPromptItems(list)
                }
                if (promptList.isEmpty()) {
                    Text("还没有提示词。点右下角「添加提示词」新建一条。", color = TextSub, fontSize = 13.sp)
                }
                promptList.forEach { item ->
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                item.name.ifBlank { "未命名" },
                                color = TextMain, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                            )
                            // 提示词正文常常上百字，2 行截断后点文字本身展开全文；
                            // 点开关仍是开关，不会误触
                            ExpandableDesc(
                                item.content.ifBlank { "（空）" },
                                color = TextSub,
                            )
                        }
                        Switch(
                            checked = item.enabled,
                            onCheckedChange = { on ->
                                savePrompts(promptList.map { if (it.id == item.id) it.copy(enabled = on) else it })
                            },
                        )
                        TextButton(onClick = { editPrompt = item }) {
                            Text("编辑", color = AccentDeep, fontSize = 13.sp)
                        }
                        TextButton(onClick = { savePrompts(promptList.filter { it.id != item.id }) }) {
                            Text("删除", color = Danger, fontSize = 13.sp)
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    JButton("添加提示词", kind = JBtn.Secondary, small = true) {
                        editPrompt = PromptItem(name = "", content = "")
                    }
                }
            }
            // 新增 / 编辑提示词弹窗
            editPrompt?.let { editing ->
                var pName by remember(editing.id) { mutableStateOf(editing.name) }
                var pContent by remember(editing.id) { mutableStateOf(editing.content) }
                AlertDialog(
                    onDismissRequest = { editPrompt = null },
                    containerColor = Card,
                    shape = RoundedCornerShape(24.dp),
                    title = {
                        Text(
                            if (editing.name.isBlank() && editing.content.isBlank()) "新增提示词" else "编辑提示词",
                            color = TextMain, fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
                        )
                    },
                    text = {
                        Column {
                            JField("名称", pName, { pName = it }, placeholder = "例如：先结论后解释", singleLine = true)
                            Spacer(Modifier.height(8.dp))
                            JField("内容", pContent, { pContent = it }, placeholder = "例如：回答先给结论再解释…", singleLine = false, maxLines = 6)
                        }
                    },
                    confirmButton = {
                        TextButton(onClick = {
                            val saved = editing.copy(
                                name = pName.trim().ifBlank { "未命名" },
                                content = pContent.trim(),
                            )
                            val exists = promptList.any { it.id == saved.id }
                            val next = if (exists) promptList.map { if (it.id == saved.id) saved else it } else promptList + saved
                            promptList = next
                            p.setPromptItems(next)
                            editPrompt = null
                        }) { Text("保存", color = AccentDeep, fontSize = 13.5.sp) }
                    },
                    dismissButton = {
                        TextButton(onClick = { editPrompt = null }) { Text("取消", color = TextSub, fontSize = 13.5.sp) }
                    },
                )
            }
            }
            }
            if (catShow("ai", "快捷指令 常用语 指令 quick")) {
            SettingSection(
                icon = Icons.Outlined.Bolt,
                title = "快捷指令",
                tint = SectionTint.Auto,
                // 必须读 quickList（State）而不是 p.quickCommands：后者不是 State，开关改了不会触发重组
                summary = "${quickList.size} 条 · 显示 ${quickList.count { it.enabled }} 条",
                expanded = app.shell.settingsOpen == "quick",
                onToggle = { app.shell.settingsOpen = if (app.shell.settingsOpen == "quick") "" else "quick" },
            ) {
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
                            subtitle = q.content.replace("\n", " ").take(64),
                            onClick = { editQuick = q },
                            trailing = {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    // 每条一个显示开关：关掉只是从快捷条隐藏，指令本身保留。
                                    // 关键：不要给它 size(42x26) 这类小于最小触控尺寸的强制值——
                                    // 触控区会被撑回 48dp 并盖住左边的删除按钮（看起来就是两个控件叠着）。
                                    // 保持默认 52x32 布局，只用 scale 做视觉缩小。
                                    Switch(
                                        checked = q.enabled,
                                        onCheckedChange = { on ->
                                            p.upsertQuickCommand(q.copy(enabled = on))
                                            quickList = p.quickCommands
                                        },
                                        modifier = Modifier.scale(0.88f),
                                    )
                                    JIconButton(
                                        Icons.Outlined.Delete, "删除",
                                        tint = Danger, bg = DangerSoft, border = Color.Transparent,
                                    ) {
                                        p.deleteQuickCommand(q.id)
                                        quickList = p.quickCommands
                                    }
                                }
                            },
                        )
                    }
                }
                JHint("开关只控制是否出现在对话页输入框上方，关掉不删。点条目可改内容。")
            }
            }
            }
            if (catShow("general", "主题 外观 颜色 暗色 玻璃 字号 字体 圆角 高光")) {
            SettingSection(
                icon = Icons.Outlined.Palette,
                title = "主题外观",
                tint = SectionTint.Look,
                summary = "预设 · 配色 · 玻璃 · 字号",
                expanded = app.shell.settingsOpen == "theme",
                onToggle = { app.shell.settingsOpen = if (app.shell.settingsOpen == "theme") "" else "theme" },
            ) {
                ThemeSection(app)
            }
            }
            if (catShow("general", "通知 提醒 中枢 后台 审批 完成 团队")) {
            SettingSection(
                icon = Icons.Outlined.Notifications,
                title = "通知与中枢",
                tint = SectionTint.Auto,
                summary = "后台提醒 · 审批 / 完成 / 团队",
                expanded = app.shell.settingsOpen == "notify",
                onToggle = { app.shell.settingsOpen = if (app.shell.settingsOpen == "notify") "" else "notify" },
            ) {
                JCard {
                    JCardTitle("通知优先") {}
                    JSwitchRow(
                        title = "后台审批/提问只发通知，不抢前台",
                        subtitle = "开启：机枢在后台时只发系统通知（点通知再回来处理），不强行把 App 拉回前台或切走你正看的会话；" +
                            "关闭：恢复旧行为，被工具带离后由「干完活自动回到对话页」把界面拉回来",
                        checked = notifyFirst,
                        onChange = { notifyFirst = it; p.notifyFirst = it },
                        accent = Accent,
                    )
                }
                JCard {
                    JCardTitle("提醒类别") {}
                    JSwitchRow(
                        title = "审批与提问提醒",
                        subtitle = "后台需要你批准或回答时发高优先级通知（响铃/震动；锁屏只显示通用文案，不露命令与正文）",
                        checked = notifyNeedsYou,
                        onChange = { notifyNeedsYou = it; p.notifyNeedsYou = it },
                        accent = Accent,
                    )
                    JDivider()
                    JSwitchRow(
                        title = "任务完成提醒",
                        subtitle = "后台回合运行超过 10 秒结束时通知；出错不受时长限制，前台不重复提示",
                        checked = notifyDone,
                        onChange = { notifyDone = it; p.notifyDone = it },
                        accent = Accent,
                    )
                    JDivider()
                    JSwitchRow(
                        title = "团队任务提醒",
                        subtitle = "子 Agent 跑完待审查或失败时通知，点通知直达团队看板",
                        checked = notifyTeam,
                        onChange = { notifyTeam = it; p.notifyTeam = it },
                        accent = Accent,
                    )
                    JHint("系统通知权限未开启时不会弹出提醒，可到「权限」分区开启「通知」。")
                }
                JCard {
                    JCardTitle("通知状态") {
                        val on = Perms.notificationsOn(ctx)
                        JChip(
                            if (on) "系统通知已开启" else "系统通知未开启",
                            if (on) AccentDeep else Danger,
                            if (on) AccentSoft else DangerSoft,
                        )
                    }
                    if (!Perms.notificationsOn(ctx)) {
                        JHint("通知权限未开启：后台审批/提问/完成提醒不会显示。")
                        Spacer(Modifier.height(4.dp))
                        JButton("去开启", small = true, kind = JBtn.Secondary, onClick = { Perms.open(ctx, "notify") })
                    } else {
                        JHint("关掉某类提醒后，对应事项仍会出现在中枢与左上角 ☰ 角标里。")
                    }
                }
            }
            }
            if (catShow("ai", "语音 输入 朗读 转写 麦克风 asr 识别 离线")) {
            SettingSection(
                icon = Icons.Outlined.Mic,
                title = "语音",
                tint = SectionTint.Auto,
                summary = "语音输入 · 朗读 · 转写",
                expanded = app.shell.settingsOpen == "voice",
                onToggle = { app.shell.settingsOpen = if (app.shell.settingsOpen == "voice") "" else "voice" },
            ) {
                JCard {
                    JCardTitle("朗读") {}
                    JSwitchRow(
                        title = "回复完成后自动朗读",
                        subtitle = "只朗读正常完成的回复；临时对话不朗读，切走页面或点消息喇叭可随时停止",
                        checked = voiceAutoSpeak,
                        onChange = { voiceAutoSpeak = it; p.voiceAutoSpeak = it },
                        accent = Accent,
                    )
                    JHint("每条助手回复下方有喇叭按钮，点一下朗读/停止（使用系统语音引擎）。")
                }
                JCard {
                    JCardTitle("语音输入引擎") {}
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        val engines = listOf("auto" to "自动", "offline" to "离线识别", "system" to "系统识别", "api" to "API 转写")
                        engines.forEach { (code, label) ->
                            val on = voiceAsrEngine == code
                            JChip(label, if (on) Color.White else TextSub, if (on) AccentDeep else CardAlt) {
                                voiceAsrEngine = code
                                p.voiceAsrEngine = code
                            }
                        }
                    }
                    JHint("自动：优先内置离线识别（中文，无需联网）；系统识别不可用时也会自动回退到离线识别；API 转写需先配置下方档案。")
                    JHint("离线识别使用随包内置的中文小模型（约 72MB），首次点击麦克风时解压到本机，之后完全离线、不上传音频。")
                }
                JCard {
                    JCardTitle("API 转写（OpenAI 兼容 /audio/transcriptions）") {}
                    JHint("转写档案：优先用下面指定的，未指定则用当前激活档案（需有 baseUrl 与 Key）。")
                    Row(
                        Modifier.fillMaxWidth().padding(top = 4.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (voiceAsrProfileId.isBlank()) AccentSoft else CardAlt)
                            .clickable { voiceAsrProfileId = ""; p.voiceAsrProfileId = "" }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "跟随当前激活档案",
                            color = if (voiceAsrProfileId.isBlank()) AccentDeep else TextMain,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.weight(1f),
                        )
                        if (voiceAsrProfileId.isBlank()) {
                            Text("当前", color = AccentDeep, fontSize = 10.5.sp)
                        }
                    }
                    profiles.forEach { prof ->
                        val on = voiceAsrProfileId == prof.id
                        val hasKey = prof.baseUrl.isNotBlank() && prof.apiKey.isNotBlank()
                        Row(
                            Modifier.fillMaxWidth().padding(top = 4.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (on) AccentSoft else CardAlt)
                                .clickable { voiceAsrProfileId = prof.id; p.voiceAsrProfileId = prof.id }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    prof.name + (if (prof.id == p.activeProfileId) " · 当前激活" else ""),
                                    color = if (on) AccentDeep else TextMain,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    if (hasKey) prof.baseUrl else "未配置 baseUrl 或 Key",
                                    color = if (hasKey) TextDim else Warn,
                                    fontSize = 10.5.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (on) Text("已选", color = AccentDeep, fontSize = 10.5.sp)
                            else if (!hasKey) Text("缺 Key", color = Warn, fontSize = 10.5.sp)
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(
                        value = voiceAsrModel,
                        onValueChange = { voiceAsrModel = it; p.voiceAsrModel = it },
                        singleLine = true,
                        label = { Text("转写模型名") },
                        placeholder = { Text("whisper-1") },
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = AccentDeep,
                            cursorColor = AccentDeep,
                        ),
                    )
                    JHint("不同服务商模型名可能不同（如 whisper-1 / FunAudioLLM/SenseVoiceSmall），留空按 whisper-1 发送。")
                }
                JCard {
                    JCardTitle("识别语言") {}
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        val langs = listOf("zh-CN" to "中文", "en-US" to "English", "ja-JP" to "日本語")
                        langs.forEach { (code, label) ->
                            val on = voiceLang == code
                            JChip(label, if (on) Color.White else TextSub, if (on) AccentDeep else CardAlt) {
                                voiceLang = code
                                p.voiceLanguage = code
                            }
                        }
                    }
                    JHint("同时用于系统识别与 API 转写（API 侧会截成 zh / en / ja）；内置离线识别目前仅支持中文，其它语言请用系统识别或 API 转写。")
                }
                JCard {
                    JCardTitle("隐私说明") {}
                    Text(
                        "离线识别在本机完成，不上传音频；API 转写录音只在本机 cacheDir/voice 短暂存在，转写结束（无论成败）立即删除；系统识别由系统语音引擎处理；API Key 只发往你选择的档案地址，不写入日志与通知。",
                        color = TextDim, fontSize = 11.sp, lineHeight = 16.sp,
                    )
                }
            }
            }
            if (catShow("agent", "自动化 定时 任务 授权 计划 schedule")) {
            SettingSection(
                icon = Icons.Outlined.Schedule,
                title = "自动化",
                tint = SectionTint.Auto,
                summary = "${schedList.size} 个定时任务 · ${allowList.size} 条永久授权",
                expanded = app.shell.settingsOpen == "auto",
                onToggle = { app.shell.settingsOpen = if (app.shell.settingsOpen == "auto") "" else "auto" },
            ) {
            JCard {
                JCardTitle("定时任务") {
                    TextButton(onClick = { editSched = Schedule() }) {
                        Text("添加", color = AccentDeep, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    }
                }
                if (schedList.isEmpty()) {
                    JHint("还没有定时任务。可让机枢每天备份相册、清缓存、抓数据。")
                } else {
                    schedList.forEach { s ->
                        ScheduleRow(
                            s = s,
                            running = runningId == s.id,
                            onRun = {
                                runningId = s.id
                                // 立即运行也挂前台服务：命令跑几十秒时切后台才不会被系统收走
                                RunnerService.start(app.ctx, "定时任务：${s.name}")
                                Thread {
                                    runCatching { ScheduleRunner.run(app.ctx, p, s) }
                                    RunnerService.stop(app.ctx)
                                    uiHandler.post {
                                        runningId = ""
                                        schedList = p.schedules
                                        logSchedId = s.id
                                    }
                                }.start()
                            },
                            onLog = { logSchedId = s.id },
                            onToggle = { on ->
                                val u = s.copy(enabled = on)
                                p.upsertSchedule(u)
                                schedList = p.schedules
                                if (on) Scheduler.apply(app.ctx, u) else Scheduler.cancel(app.ctx, s.id)
                            },
                            onEdit = { editSched = s },
                        )
                        JDivider()
                    }
                }
                JHint("定时跑 shell 命令，输出进日志并发通知。写 /sdcard 需开「用 root 执行」。")
            }
            JCard {
                JCardTitle("已授权")
                if (allowList.isEmpty()) {
                    JHint("没有永久授权。审批弹窗里点「总是允许」的操作会记在这里。")
                } else {
                    /*
                     * 列表会长：逐字命令按原文哈希建 key，每授权一条新命令就多一行。
                     * 只在卡片里平铺会越堆越长、把整页设置顶得很长（实测截过 17 行还在涨）。
                     * 所以：只渲染前 20 条 + 每行可单独删除 —— 长列表能自己收着。
                     */
                    val shown = allowList.sorted().take(20)
                    val rest = allowList.size - shown.size
                    Text(
                        "共 ${allowList.size} 条",
                        color = TextDim,
                        fontSize = 11.sp,
                    )
                    shown.forEach { k ->
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                dev.jishu.agent.core.ApprovalPolicy.describeKey(k),
                                color = TextSub,
                                fontSize = 13.sp,
                                modifier = Modifier.weight(1f).padding(vertical = 2.dp),
                            )
                            TextButton(onClick = {
                                p.removeAlwaysAllow(k)
                                allowList = p.alwaysAllow
                            }) {
                                Text("删除", color = Danger, fontSize = 12.sp)
                            }
                        }
                    }
                    if (rest > 0) {
                        Text("… 还有 $rest 条（用下面「清除全部」更省事）", color = TextDim, fontSize = 11.sp)
                    }
                    JDivider()
                    TextButton(onClick = { app.clearAlwaysAllow(); allowList = p.alwaysAllow }) {
                        Text("清除全部永久授权", color = Danger, fontSize = 12.5.sp)
                    }
                }
                JHint("「逐字命令」只在命令一字不差时才自动通过，改一个字符就会重新弹窗确认。逐字命令最多存 40 条，超出会自动淘汰最早的。")
            }
            }
            }
            if (catShow("agent", "能力 工具 团队 技能 记忆 mcp 文件 回滚")) {
            JumpSection(
                icon = Icons.Outlined.Extension,
                title = "工具与能力",
                tint = SectionTint.Runtime,
                summary = "${app.registry.specs.size} 个工具 · ${mcpList.size} 个 MCP · 团队与技能",
                onClick = onOpenTools,
            )
            }

            if (catShow("device", "linux 环境 构建 jdk gradle sdk proot rootfs 工具")) {
                BuildEnvSection(app = app)
            }
            if (catShow("device", "权限 无障碍 悬浮 胶囊 自动回到 对话页 日历 定位")) {
            SettingSection(
                icon = Icons.Outlined.Security,
                title = "权限",
                tint = SectionTint.Data,
                summary = if (a11yOff) "$granted/${perms.size} 项已开启 · 无障碍未开"
                          else "$granted/${perms.size} 项已开启",
                warn = a11yOff,
                expanded = app.shell.settingsOpen == "perm",
                onToggle = { app.shell.settingsOpen = if (app.shell.settingsOpen == "perm") "" else "perm" },
            ) {
                JCard {
                    JCardTitle("应用权限") {
                        // 一键全开：把还没开、且 root 能补的项一次性补齐，末了给一条汇总
                        if (rootOk) {
                            TextButton(
                                enabled = busyKey.isEmpty() && perms.any { !it.granted && Perms.rootSupportable(it.key) },
                                onClick = {
                                    busyKey = "all"
                                    permMsg = ""
                                    a11yScope.launch {
                                        val r = withContext(Dispatchers.IO) {
                                            runCatching { Perms.enableAllViaRoot(ctx) }
                                                .getOrElse { "失败：${it.message ?: it.javaClass.simpleName}" }
                                        }
                                        delay(1200)
                                        perms = Perms.snapshot(ctx)
                                        app.refreshA11y()
                                        permMsg = r
                                        busyKey = ""
                                    }
                                },
                            ) {
                                Text(
                                    if (busyKey == "all") "开启中…" else "一键全开",
                                    color = AccentDeep,
                                    fontSize = 13.sp,
                                )
                            }
                        }
                        // 刷新同时重探 root：用户可能刚从别的 root 管理器授权回来
                        TextButton(onClick = {
                            perms = Perms.snapshot(ctx)
                            a11yScope.launch {
                                rootOk = withContext(Dispatchers.IO) { A11yBootstrap.hasRootCached() }
                            }
                        }) {
                            Text("刷新", color = AccentDeep, fontSize = 13.sp)
                        }
                    }
                    JHint(
                        if (rootOk) "无障碍有 root 可一键开；其余点「去开启」，回来自动刷新。"
                        else "点「去开启」跳系统页，开完返回自动刷新。"
                    )
                    Spacer(Modifier.height(2.dp))
                    perms.forEach { ps ->
                        PermRow(
                            ps = ps,
                            busy = busyKey == ps.key,
                            // 有 root 且该项 root 能写（日历是 dangerous 权限只能弹窗）：走一键
                            onRootEnable = if (!ps.granted && rootOk && Perms.rootSupportable(ps.key)) {
                                val key = ps.key
                                val title = ps.title
                                rootEnable@{
                                    if (busyKey.isNotEmpty()) return@rootEnable
                                    busyKey = key
                                    permMsg = ""
                                    a11yScope.launch {
                                        val r = withContext(Dispatchers.IO) {
                                            runCatching { Perms.enableViaRoot(ctx, key) }
                                                .getOrElse { "失败：${it.message ?: it.javaClass.simpleName}" }
                                        }
                                        // 系统绑定服务要几秒，等一下再读状态才算得准
                                        delay(1500)
                                        perms = Perms.snapshot(ctx)
                                        app.refreshA11y()
                                        permMsg = "$title：$r"
                                        busyKey = ""
                                    }
                                }
                            } else null,
                            // 没有 root 时的「去开启」：日历是 dangerous 权限，弹窗比跳设置页直接
                            onOpen = {
                                if (ps.key == "calendar" && Perms.requestCalendar(ctx)) Unit
                                else Perms.open(ctx, ps.key)
                            },
                        )
                    }
                    if (permMsg.isNotBlank()) {
                        JHint(permMsg)
                    }
                    if (rootOk) {
                        JDivider()
                        JSwitchRow(
                            title = "启动自动补写无障碍",
                            subtitle = "覆盖安装后系统会摘掉服务，启动时用 root 静默补回来",
                            checked = autoHeal,
                            onChange = { autoHeal = it; persist() },
                            accent = Accent,
                        )
                    }
                    JDivider()
                    // 悬浮胶囊：机枢不在前台时把「在干什么」贴在状态栏下方。
                    // ColorOS 流体云的卡片由系统 UMS 按 serviceId 下发、且需要 signature 权限，
                    // 第三方 App 注册不了；这里用自绘胶囊做同形替代，所以开关单独给出。
                    JSwitchRow(
                        title = "悬浮胶囊（离开机枢时显示进度）",
                        subtitle = if (Perms.overlayOn(ctx))
                            "切到桌面或别的 App 时，顶部显示机枢正在做什么；点胶囊回到机枢"
                        else "需要先授予「悬浮窗」权限（上面权限列表里可开）",
                        checked = capsuleOn,
                        onChange = {
                            capsuleOn = it
                            p.capsuleEnabled = it
                            dev.jishu.agent.core.CapsuleBus.enabled = it
                        },
                        accent = Accent,
                    )
                    JDivider()
                    // 自动返航：工具把界面带离机枢（启动别的 App、跳别的页）后，拿到结果就回对话页。
                    // 只认「机枢自己拉走界面」的动作；用户自己切走不会被硬抢回来。
                    JSwitchRow(
                        title = "干完活自动回到对话页",
                        subtitle = "启动别的 App 或跳到别的页面后，拿到结果立刻回对话页；整轮结束还在外面也回一次。" +
                            "只对机枢自己拉走界面的动作生效，你手动切走不会被抢回来",
                        checked = autoReturn,
                        onChange = { autoReturn = it; p.autoReturnToChat = it },
                        accent = Accent,
                    )
                }
            }
            }
            if (catShow("device", "备份 导出 导入 恢复 迁移")) {
            SettingSection(
                icon = Icons.Outlined.Folder,
                title = "备份",
                tint = SectionTint.Data,
                summary = "导出 / 导入会话与模型配置",
                expanded = app.shell.settingsOpen == "backup",
                onToggle = { app.shell.settingsOpen = if (app.shell.settingsOpen == "backup") "" else "backup" },
            ) {
                JCard {
                    JCardTitle("会话备份") {}
                    JHint("导出全部会话与模型配置，可跨设备恢复；同名会话跳过不覆盖。")
                    // 备份里的 apiKey 是明文（BackupManager 导出时 sealKey=false）：
                    // 换来换机能直接恢复，代价是文件泄露即等于密钥公开，必须在按钮上方说清。
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "⚠ 备份文件里的模型 API Key 是明文：为了换机/重装能直接恢复，代价是文件一旦外泄密钥就等于公开。只存在自己的私有目录，别发群里、别传公开链接。",
                        color = Warn, fontSize = 11.sp, lineHeight = 16.sp,
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        JButton("导出备份", small = true, kind = JBtn.Secondary, onClick = {
                            exportLauncher.launch("jishu-backup-" + System.currentTimeMillis() + ".json")
                        })
                        Spacer(Modifier.width(10.dp))
                        JButton("导入备份", small = true, kind = JBtn.Secondary, onClick = {
                            importLauncher.launch(arrayOf("application/json", "*/*"))
                        })
                    }
                    if (backupMsg.isNotBlank()) {
                        Spacer(Modifier.height(8.dp))
                        Text(backupMsg, fontSize = 13.sp, color = TextSub)
                    }
                }
            }
            }
            if (catShow("ai", "生图 生视频 图片 视频 图像 image video")) {
            SettingSection(
                icon = Icons.Outlined.Image,
                title = "生图与生视频",
                tint = SectionTint.Auto,
                summary = run {
                    val i = app.prefs.imageCfg
                    val v = app.prefs.videoCfg
                    "图 ${if (i.ready) i.model else "未配置"} · 视频 ${if (v.ready) v.model else "未配置"}"
                },
                warn = !app.prefs.imageCfg.ready && !app.prefs.videoCfg.ready,
                expanded = app.shell.settingsOpen == "media",
                onToggle = { app.shell.settingsOpen = if (app.shell.settingsOpen == "media") "" else "media" },
            ) {
                MediaSection(app)
            }
            }
            if (catShow("device", "运行 诊断 评测 日志 排查 报告")) {
                SettingSection(
                    icon = Icons.Outlined.Description,
                    title = "运行与诊断",
                    tint = SectionTint.Core,
                    summary = "评测报告 · 原始日志",
                    expanded = app.shell.settingsOpen == "diag",
                    onToggle = { app.shell.settingsOpen = if (app.shell.settingsOpen == "diag") "" else "diag" },
                ) {
                    JCard {
                        JCardTitle("评测报告")
                        JHint("统计工具成功率、平均轮次、缓存命中率、上下文压缩率，并附当前会话的任务完成情况。")
                        Spacer(Modifier.height(8.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            JButton("导出评测报告", small = true, kind = JBtn.Secondary, onClick = {
                                app.exportEvalReport()
                            })
                            Spacer(Modifier.width(10.dp))
                            JButton("导出原始日志", small = true, kind = JBtn.Ghost, onClick = {
                                app.exportEngineLog()
                            })
                        }
                        JHint("文件落在 /sdcard/Download/JiShu/，可用文件管理器直接取走。")
                    }
                }
                }
                if (catShow("about", "关于 版本 更新 作者 发布 公告 检查")) {
                JCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Surface(shape = RoundedCornerShape(12.dp), color = AccentSoft, modifier = Modifier.size(40.dp)) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text("枢", color = AccentDeep, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                        Column(Modifier.padding(start = 11.dp)) {
                            Text("机枢 JiShu", color = TextMain, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                            Text(
                                "端侧智能体 · v$verName" + if (verCode > 0) "($verCode)" else "",
                                color = TextDim, fontSize = 11.sp,
                            )
                        }
                    }
                    JHint(
                        "一个跑在手机本地的智能体：能真的执行 shell（含 root）、读写文件、点屏幕、输入文字，" +
                            "也能在机内直接编译 APK。会话、密钥、文件都在本机，除了你自己配的模型 API 和 MCP 服务器，不经过任何第三方。"
                    )

                    // 作者与仓库：点了直接跳浏览器。以前这两项 App 里根本没有，
                    // 用户想反馈/看更新只能自己找地址。
                    Spacer(Modifier.height(2.dp))
                    AboutLinkRow("作者", AppMeta.AUTHOR, AppMeta.AUTHOR_URL)
                    AboutLinkRow("发布页", "最新版本与更新记录", AppMeta.RELEASES_URL)

                    // 在线更新与更新公告合成一个入口：点「在线更新」查 GitHub 最新发布，
                    // 有新版本时在同一个弹窗里既列这一版的变更（公告）又给下载按钮；
                    // 「更新公告」保留成旁边的纯文字入口，随时能重看本机这一版改了什么。
                    UpdateControl(
                        localCode = verCode,
                        verName = verName,
                        onShowChangelog = { showChangelog = true },
                    )
                }
                }

                JHint("以上设置改完立即生效并自动保存，无需点保存。")



        }
    }

    /* ---------------- 更新公告（手动查看） ---------------- */
    if (showChangelog) {
        // 和根级自动弹窗读同一份：优先构建期生成的本次公告，其次手写 releases
        val note = autoNote ?: Changelog.forVersion(verName) ?: Changelog.latest()
        ChangelogDialog(
            note = note,
            onDismiss = { showChangelog = false },
            onOpenRepo = { openUrl(ctx, AppMeta.RELEASES_URL) },
        )
    }

    /* ---------------- 模型编辑弹窗 ---------------- */
    editModel?.let { origin ->
        ModelEditorDialog(
            initial = origin,
            isNew = profiles.none { it.id == origin.id },
            onDismiss = { editModel = null },
            onSave = { edited ->
                p.upsertProfile(edited)
                if (p.activeProfileId.isBlank()) p.selectProfile(edited.id)
                reloadModels()
                testResult = ""
                editModel = null
            },
            onDelete = if (profiles.any { it.id == origin.id }) {
                {
                    p.deleteProfile(origin.id)
                    // 档案没了，指向它的会话绑定就是悬空 id：引擎会静默回落全局，
                    // 列表页却还显示一个不存在的模型名。这里一并清成「跟随全局」。
                    app.clearProfileBindings(origin.id)
                    reloadModels()
                    editModel = null
                }
            } else null,
            onFetchModels = { b, k -> app.fetchModels(b, k) },
        )
    }

    /* ---------------- 快捷指令编辑弹窗 ---------------- */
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

    /* ---------------- 定时任务日志弹窗 ---------------- */
    val logTarget = schedList.firstOrNull { it.id == logSchedId }
    if (logTarget != null) {
        ScheduleLogDialog(
            ctx = app.ctx,
            s = logTarget,
            onDismiss = { logSchedId = "" },
            onCleared = { schedList = p.schedules },
        )
    }

    /* ---------------- 定时任务编辑弹窗 ---------------- */
    if (editSched.id != EMPTY_ID) {
        val origin = editSched
        ScheduleEditorDialog(
            initial = origin,
            isNew = schedList.none { it.id == origin.id },
            onDismiss = { editSched = Schedule().copy(id = EMPTY_ID) },
            onSave = { edited ->
                p.upsertSchedule(edited)
                schedList = p.schedules
                if (edited.enabled && edited.command.isNotBlank()) Scheduler.apply(app.ctx, edited)
                else Scheduler.cancel(app.ctx, edited.id)
                editSched = Schedule().copy(id = EMPTY_ID)
            },
            onDelete = if (schedList.any { it.id == origin.id }) {
                {
                    p.deleteSchedule(origin.id)
                    Scheduler.cancel(app.ctx, origin.id)
                    schedList = p.schedules
                    editSched = Schedule().copy(id = EMPTY_ID)
                }
            } else null,
        )
    }
}

/* ---------------- 定时任务 ---------------- */

@Composable
private fun ScheduleRow(
    s: Schedule,
    running: Boolean,
    onRun: () -> Unit,
    onLog: () -> Unit,
    onToggle: (Boolean) -> Unit,
    onEdit: () -> Unit,
) {
    val fmt = remember { java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.getDefault()) }
    Row(
        Modifier.fillMaxWidth().clickable { onEdit() }.padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(s.name, color = TextMain, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            Text(
                "${s.human()}${if (s.root) " · root" else ""} · " +
                        s.command.take(40).ifBlank { "（未填命令）" },
                color = TextDim,
                fontSize = 11.sp,
                maxLines = 1,
            )
            if (s.lastRun > 0) {
                Text("上次执行：${fmt.format(java.util.Date(s.lastRun))}", color = TextDim, fontSize = 10.5.sp)
            }
            // 「下次什么时候跑」是这个页面最该回答的问题：只有「每天 08:00」时
            // 用户还得自己推今天还是明天，多算一次就不确定了
            if (s.enabled) {
                val next = remember(s.id, s.mode, s.time, s.everyMin, s.lastRun) {
                    runCatching { dev.jishu.agent.runtime.Scheduler.nextTriggerAt(s) }.getOrDefault(0L)
                }
                if (next > 0) {
                    Text("下次触发：${fmt.format(java.util.Date(next))}", color = AccentDeep, fontSize = 10.5.sp)
                }
            }
        }
        Column(horizontalAlignment = Alignment.End) {
            Switch(checked = s.enabled, onCheckedChange = onToggle)
            Row {
                TextButton(
                    onClick = onRun,
                    enabled = !running,
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                ) {
                    Text(
                        if (running) "运行中" else "运行",
                        color = if (running) TextDim else AccentDeep,
                        fontSize = 11.5.sp,
                    )
                }
                TextButton(
                    onClick = onLog,
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                ) {
                    Text("日志", color = TextSub, fontSize = 11.5.sp)
                }
            }
        }
    }
}

/** 定时任务日志：跑过什么、报了什么错，都在这里看到，不用去翻文件。 */
@Composable
private fun ScheduleLogDialog(
    ctx: android.content.Context,
    s: Schedule,
    onDismiss: () -> Unit,
    onCleared: () -> Unit,
) {
    var text by remember(s.id) { mutableStateOf(ScheduleRunner.readLog(ctx, s)) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Card,
        shape = RoundedCornerShape(24.dp),
        title = {
            Text("日志 · ${s.name}", color = TextMain, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        },
        text = {
            if (text.isBlank()) {
                Text("还没有执行记录。点「运行」可以立刻跑一次。", color = TextSub, fontSize = 13.sp)
            } else {
                Column(
                    Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                ) {
                    Text(
                        text,
                        color = TextSub,
                        fontSize = 11.5.sp,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("关闭", color = AccentDeep, fontSize = 13.5.sp) }
        },
        dismissButton = {
            TextButton(onClick = { ScheduleRunner.clearLog(ctx, s); text = ""; onCleared() }) {
                Text("清空", color = Danger, fontSize = 13.5.sp)
            }
        },
    )
}

@Composable
private fun ModeChip(text: String, selected: Boolean, onClick: () -> Unit) {
    Surface(
        color = if (selected) AccentSoft else CardAlt,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, if (selected) Accent else Color.Transparent),
        modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable { onClick() },
    ) {
        Text(
            text,
            color = if (selected) AccentDeep else TextSub,
            fontSize = 12.5.sp,
            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
        )
    }
}

@Composable
private fun ScheduleEditorDialog(
    initial: Schedule,
    isNew: Boolean,
    onDismiss: () -> Unit,
    onSave: (Schedule) -> Unit,
    onDelete: (() -> Unit)?,
) {
    var name by remember { mutableStateOf(initial.name) }
    var mode by remember { mutableStateOf(initial.mode) }
    var time by remember { mutableStateOf(initial.time) }
    var every by remember { mutableStateOf(initial.everyMin.toString()) }
    var cmd by remember { mutableStateOf(initial.command) }
    var root by remember { mutableStateOf(initial.root) }
    var enabled by remember { mutableStateOf(initial.enabled) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Card,
        shape = RoundedCornerShape(24.dp),
        title = {
            Text(
                if (isNew) "新建定时任务" else "编辑定时任务",
                color = TextMain, fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
            )
        },
        text = {
            Column(
                Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                JField("名称", name, { name = it }, "例如：每日备份相册")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ModeChip("每天定时", mode == "daily") { mode = "daily" }
                    ModeChip("按间隔", mode == "interval") { mode = "interval" }
                }
                if (mode == "daily") {
                    JField("时间（HH:mm）", time, { time = it }, "08:00")
                } else {
                    JField("每 N 分钟", every, { every = it }, "60", number = true)
                }
                JField(
                    "命令", cmd, { cmd = it },
                    placeholder = "例如：tar czf /sdcard/bk.tgz /sdcard/DCIM",
                    singleLine = false, maxLines = 4,
                )
                JSwitchRow(
                    title = "用 root 执行",
                    subtitle = "命令需要 su 权限时打开",
                    checked = root,
                    onChange = { root = it },
                    accent = Danger,
                )
                JSwitchRow(
                    title = "启用",
                    subtitle = "保存后立刻开始计时",
                    checked = enabled,
                    onChange = { enabled = it },
                    accent = Accent,
                )
                JHint("锁屏/省电模式下可能有几分钟偏差；这是系统闹钟的限制，不是任务失败。")
            }
        },
        confirmButton = {
            JButton(
                if (isNew) "创建" else "保存",
                onClick = {
                    onSave(
                        initial.copy(
                            name = name.ifBlank { "定时任务" },
                            mode = mode,
                            time = time.ifBlank { "08:00" },
                            everyMin = parseCount(every)?.coerceIn(5, 1440) ?: 60,
                            command = cmd.trim(),
                            root = root,
                            enabled = enabled,
                        )
                    )
                },
            )
        },
        dismissButton = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (onDelete != null) {
                    TextButton(onClick = onDelete) { Text("删除", color = Danger, fontSize = 13.sp) }
                }
                TextButton(onClick = onDismiss) { Text("取消", color = TextSub, fontSize = 13.sp) }
            }
        },
    )
}

/* ---------------- 模型编辑 ---------------- */

// FlowRow 在 compose-foundation 1.5.x（BOM 2023.10.01）仍是实验 API，不加这个注解编译不过
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun ModelEditorDialog(
    initial: ModelProfile,
    isNew: Boolean,
    onDismiss: () -> Unit,
    onSave: (ModelProfile) -> Unit,
    onDelete: (() -> Unit)?,
    onFetchModels: suspend (String, String) -> Result<List<String>>,
) {
    // 新建时名称留空，靠 placeholder 提示；否则默认「新模型」会和用户输入拼在一起
    var name by remember { mutableStateOf(if (isNew) "" else initial.name) }
    var baseUrl by remember { mutableStateOf(initial.baseUrl) }
    var apiKey by remember { mutableStateOf(initial.apiKey) }
    var model by remember { mutableStateOf(initial.model) }
    var vision by remember { mutableStateOf(initial.vision) }
    // 协议：openai / anthropic / responses。字段早就在 ModelProfile 里，
    // 引擎也按它分流，但这个弹窗一直没暴露它——anthropic 与 responses 两条协议
    // 以前只能靠导入备份或改代码用上，界面上根本选不到。
    var apiType by remember { mutableStateOf(initial.apiType.ifBlank { "openai" }) }
    // 厂商预设展开开关。默认收起：新建时才需要，老档案编辑时展开只会占地方。
    var showPresets by remember { mutableStateOf(isNew) }
    // 0/留空 = 自动（按模型名推断）。显示成空串而不是 "0"，否则看着像要填个 0
    var ctxWin by remember {
        mutableStateOf(if (initial.contextWindow > 0) initial.contextWindow.toString() else "")
    }
    // 0/留空 = 跟随端点默认。各模型这档差得很远（V4 给 128K，小模型可能只有 4K），所以放档案里
    var maxOut by remember {
        mutableStateOf(if (initial.maxOutput > 0) initial.maxOutput.toString() else "")
    }
    // 单价：0/留空 = 不显示成本。用 Double 是因为单价常是 0.5、2.14 这类小数。
    // 这两个框刻意不用 JField 的 number=true：那个键盘是 KeyboardType.Number，
    // 部分输入法（含本机实测的搜狗）在数字键盘上没有小数点键，用户根本打不出 0.5。
    var priceIn by remember {
        mutableStateOf(if (initial.priceIn > 0) trimNum(initial.priceIn) else "")
    }
    var priceOut by remember {
        mutableStateOf(if (initial.priceOut > 0) trimNum(initial.priceOut) else "")
    }
    // 自定义额度接口（积分/套餐站）：URL+取值路径+单位，三要素齐全才生效
    var balUrl by remember { mutableStateOf(initial.balanceUrl) }
    var balPath by remember { mutableStateOf(initial.balancePath) }
    var balUnit by remember { mutableStateOf(initial.balanceUnit) }
    val scope = rememberCoroutineScope()
    // 从端点拉回来的模型清单：点一下填进「模型名」，保存时整份写进档案的 models。
    // 它同时是「持久化来源」，所以绝不能像原先那样点选后清空——那会导致保存时拿不到清单：
    // 实测 bug 就是 `clickable { model = id; models = emptyList() }` 把清单清了，
    // 保存处 `if (models.isNotEmpty()) models else initial.models` 于是回落到空，
    // 结果「点了获取可用模型、选了一个、保存 → models 仍是 []」，对话页永远只有一个可选。
    var fetched by remember { mutableStateOf<List<String>>(emptyList()) }
    // 纯 UI 的展开/收起开关，与「是否持有清单」解耦
    var showList by remember { mutableStateOf(false) }
    // 可选池：拉过就用拉回来的，没拉过就用档案里已存的（重开编辑器也能直接挑，不用再拉一次）
    val pool = fetched.ifEmpty { initial.models }
    var fetching by remember { mutableStateOf(false) }
    var fetchErr by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Card,
        shape = RoundedCornerShape(24.dp),
        title = {
            Text(
                if (isNew) "添加模型" else "编辑模型",
                color = TextMain, fontSize = 17.sp, fontWeight = FontWeight.Bold,
            )
        },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                JField("名称", name, { name = it }, "DeepSeek 日常")
                Spacer(Modifier.height(10.dp))

                // —— 厂商预设：点一下填好地址与协议，省得抄 URL ——
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "厂商预设",
                        color = TextSub, fontSize = 13.sp, fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        if (showPresets) "收起" else "展开",
                        color = AccentDeep, fontSize = 11.sp,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { showPresets = !showPresets }
                            .padding(horizontal = 6.dp, vertical = 3.dp),
                    )
                }
                if (showPresets) {
                    // 用 FlowRow 而不是 Row：预设有 9 个，一行放不下，
                    // 横向滚动在弹窗里又容易和纵向滚动打架。
                    androidx.compose.foundation.layout.FlowRow(
                        Modifier.fillMaxWidth().padding(top = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Endpoints.PRESETS.forEach { v ->
                            val picked = baseUrl.trim() == v.baseUrl
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = if (picked) AccentSoft else CardAlt,
                                modifier = Modifier.clip(RoundedCornerShape(999.dp)).clickable {
                                    baseUrl = v.baseUrl
                                    apiType = v.apiType
                                    // 只在用户还没填模型名时补推荐值：
                                    // 填了就不覆盖，用户可能是故意用别的模型
                                    if (model.isBlank() && v.model.isNotBlank()) model = v.model
                                    // 预设换了端点，旧端点拉回来的清单已经失效
                                    fetched = emptyList()
                                    fetchErr = ""
                                },
                            ) {
                                Text(
                                    v.label,
                                    color = if (picked) AccentDeep else TextSub,
                                    fontSize = 11.sp,
                                    fontWeight = if (picked) FontWeight.SemiBold else FontWeight.Normal,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    JHint("点一下填好地址与协议。模型名拿不准的留空，用下面的「获取可用模型」自己拉。")
                }
                Spacer(Modifier.height(10.dp))

                JField("API 地址", baseUrl, { baseUrl = it }, "https://api.deepseek.com/v1")
                Spacer(Modifier.height(10.dp))

                // —— 协议：选错会 404/400，所以给出实际请求地址预览 ——
                Text("协议", color = TextSub, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(5.dp))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Endpoints.TYPES.forEach { t ->
                        val on = apiType == t
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (on) AccentSoft else CardAlt,
                            border = BorderStroke(1.dp, if (on) AccentLine else Color.Transparent),
                            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { apiType = t },
                        ) {
                            Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                                Text(
                                    Endpoints.typeLabel(t),
                                    color = if (on) AccentDeep else TextMain,
                                    fontSize = 13.sp,
                                    fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium,
                                )
                                Text(
                                    Endpoints.typeHint(t),
                                    color = TextDim, fontSize = 10.5.sp, lineHeight = 15.sp,
                                    modifier = Modifier.padding(top = 2.dp),
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                // 预览归一后的真实地址：以前补全规则只藏在 OpenAiClient 里，
                // 用户填错一级路径就 404，还以为是 key 的问题
                if (baseUrl.isNotBlank()) {
                    JMonoHint(
                        "实际请求：${Endpoints.forType(apiType, baseUrl)}",
                        color = TextDim,
                        singleLine = false,
                    )
                }
                Spacer(Modifier.height(10.dp))

                JField("API Key", apiKey, { apiKey = it }, "sk-…", password = true)
                Spacer(Modifier.height(10.dp))
                JField("模型名", model, { model = it }, "deepseek-chat / gpt-4o / qwen-vl-max")
                Spacer(Modifier.height(8.dp))
                // 拿当前填的地址 + key 直接问端点要清单：能拉就点选，省得背模型名
                Row(verticalAlignment = Alignment.CenterVertically) {
                    JButton(
                        if (fetching) "获取中…" else "获取可用模型",
                        kind = JBtn.Secondary,
                        small = true,
                        enabled = !fetching && baseUrl.isNotBlank() && apiKey.isNotBlank(),
                    ) {
                        fetching = true
                        fetchErr = ""
                        scope.launch {
                            val r = onFetchModels(baseUrl.trim(), apiKey.trim())
                            fetching = false
                            r.onSuccess { list ->
                                // 拉回来的清单存进 fetched（保存时写入档案的 models），不只是当下选一下：
                                // 之后在对话页切换弹窗里就能直接从这个档案下挑别的模型，不用再拉一次
                                fetched = list
                                showList = list.isNotEmpty()
                                if (list.isEmpty()) fetchErr = "端点没返回模型，检查地址或该 key 的模型权限"
                            }.onFailure { fetchErr = it.message ?: "获取失败" }
                        }
                    }
                    if (pool.isNotEmpty()) {
                        Text(
                            "  ${pool.size} 个可选" + (if (showList) "" else "（点此处展开）"),
                            color = TextDim, fontSize = 11.sp,
                            modifier = Modifier.clickable { showList = !showList },
                        )
                    }
                }
                if (fetchErr.isNotBlank()) JHint(fetchErr)
                if (pool.isNotEmpty() && showList) {
                    Column(
                        Modifier
                            .heightIn(max = 150.dp)
                            .verticalScroll(rememberScrollState())
                            .padding(top = 6.dp),
                    ) {
                        pool.forEach { id ->
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    // 点选只改「当前模型名」，绝不清空清单——
                                    // 清单是保存时写进档案 models 的数据来源，清掉就存不进去了
                                    .clickable { model = id }
                                    .background(
                                        if (id == model) AccentSoft else Color.Transparent,
                                        RoundedCornerShape(8.dp),
                                    )
                                    .padding(horizontal = 8.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    id,
                                    color = if (id == model) AccentDeep else TextMain,
                                    fontSize = 13.sp,
                                    modifier = Modifier.weight(1f),
                                )
                                if (id == model) Text("当前", color = AccentDeep, fontSize = 11.sp)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                JSwitchRow(
                    title = "支持图片输入",
                    subtitle = "视觉模型才打开。关着时附图片会提示可能被忽略",
                    checked = vision,
                    onChange = { vision = it },
                )
                Spacer(Modifier.height(10.dp))
                // 窗口是模型属性，所以放档案里跟着模型走；留空就按模型名推断
                JField("上下文窗口", ctxWin, { ctxWin = it }, "留空 = 自动", number = true)
                JHint(
                    run {
                        // 这里必须和保存时同一套解析：以前保存用 toIntOrNull，
                        // 用户照着提示填「128k」会被判成非法、静默回落成自动，
                        // 表现就是「明明填了数字，一保存又变回自动」。
                        val manual = parseCount(ctxWin)?.takeIf { it > 0 }
                        val win = manual ?: inferContextWindow(model, baseUrl)
                        val src = if (manual != null) "（手填）" else "（按模型名推断，认不出的按 32k）"
                        "当前生效：${fmtWindow(win)}$src。可填 128k、1M 或纯数字，留空自动。"
                    }
                )
                Spacer(Modifier.height(10.dp))
                JField("最大输出", maxOut, { maxOut = it }, "留空 = 端点默认", number = true)
                JHint(
                    run {
                        val v = parseCount(maxOut)?.takeIf { it > 0 }
                        if (v == null) "留空即跟随端点默认。长回答被截断、或想让单次输出更长时再填（如 8192、128k）。"
                        else "当前生效：$v 个 token。填太大会被端点 400，填太小长回答会被截断。"
                    }
                )
                Spacer(Modifier.height(10.dp))
                // 单价：留空 = 不显示成本。刻意不预填任何厂商价格——
                // 模型调价频繁，写死的价格必然过期，而过期的价格比没有价格更误导。
                JField("输入单价（元/百万 token）", priceIn, { priceIn = it }, "留空 = 不估算成本")
                Spacer(Modifier.height(8.dp))
                JField("输出单价（元/百万 token）", priceOut, { priceOut = it }, "留空 = 不估算成本")
                JHint(
                    run {
                        val pin = parsePrice(priceIn)
                        val pout = parsePrice(priceOut)
                        if (pin <= 0 && pout <= 0) {
                            "填了单价后，对话页会按本会话实际 token 估算花费。不填就不显示成本，不会编数字。"
                        } else {
                            // 只填一侧时明说另一侧按 0 计，否则用户会以为成本是全额的
                            val warn = if (pin <= 0 || pout <= 0) "（只填了一侧，另一侧按 0 计）" else ""
                            "例：本会话用 100 万输入 + 10 万输出 ≈ " +
                                String.format(java.util.Locale.US, "¥%.2f", pin + pout * 0.1) + warn
                        }
                    }
                )
                Spacer(Modifier.height(10.dp))
                // 自定义额度接口：积分/套餐站没有统一余额接口，但控制台网页都在调
                // 某个 GET 拿额度。抓包拿到那个 URL 填进来，总览就能实时显示积分。
                JField("额度接口 URL（选填）", balUrl, { balUrl = it }, "https://…/api/user/self")
                Spacer(Modifier.height(8.dp))
                JField("取值路径", balPath, { balPath = it }, "如 data.quota 或 data.totalBalance")
                Spacer(Modifier.height(8.dp))
                JField("显示单位", balUnit, { balUnit = it }, "积分 / 元 / 次，留空只显数字")
                JHint("积分/套餐站填这三项后，任务中枢「订阅余额」实时显示额度；Key 沿用上面的 API Key。不填则按内置厂商识别。", maxLines = 2)
                Spacer(Modifier.height(6.dp))
                JHint("任意 OpenAI 兼容端点（DeepSeek / 通义 / Kimi / GLM / Ollama），需支持 function calling。")
            }
        },
        confirmButton = {
            JButton("保存", small = true) {
                onSave(
                    initial.copy(
                        name = name.trim().ifBlank { "未命名模型" },
                        baseUrl = baseUrl.trim(),
                        apiKey = apiKey.trim(),
                        model = model.trim(),
                        vision = vision,
                        // 协议：以前这个弹窗没暴露它，anthropic / responses 只能靠导入备份用上
                        apiType = apiType,
                        // 留空/填 0 = 自动推断；填了值就收敛到合法区间。
                        // 用 parseCount 而不是 toIntOrNull：用户照提示填 128k / 1M / 20万 都要认。
                        contextWindow = parseCount(ctxWin)?.takeIf { it > 0 }?.coerceIn(8_000, 2_000_000) ?: 0,
                        // 0 = 跟随端点默认；上限给到 2M 是为了兼容极端模型，实际以端点为准
                        maxOutput = parseCount(maxOut)?.takeIf { it > 0 }?.coerceIn(1, 2_000_000) ?: 0,
                        // 留空/非法 = 0 = 不估算成本。不做上限收敛：
                        // 天价模型（如某些推理模型）真实单价可能很高，拦下来会让成本算错。
                        priceIn = parsePrice(priceIn),
                        priceOut = parsePrice(priceOut),
                        balanceUrl = balUrl.trim(),
                        balancePath = balPath.trim(),
                        balanceUnit = balUnit.trim(),
                        // pool = 拉取到的清单，没拉过则回落到档案原有清单 → 两者都不会把已存的冲成空。
                        // 拉取过就以拉取结果为准（用户可能换了端点，旧清单已失效）。
                        models = pool,
                    )
                )
            }
        },
        dismissButton = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (onDelete != null) {
                    TextButton(onClick = onDelete) { Text("删除", color = Danger, fontSize = 13.sp) }
                }
                TextButton(onClick = onDismiss) { Text("取消", color = TextSub, fontSize = 13.sp) }
            }
        },
    )
}

/* ---------------- MCP 编辑 ---------------- */

@Composable
internal fun McpEditorDialog(
    initial: McpServerConfig,
    isNew: Boolean,
    onDismiss: () -> Unit,
    onSave: (McpServerConfig) -> Unit,
    onDelete: (() -> Unit)?,
) {
    var name by remember { mutableStateOf(if (isNew) "" else initial.name) }
    var url by remember { mutableStateOf(initial.url) }
    var headers by remember { mutableStateOf(initial.headers) }
    var enabled by remember { mutableStateOf(initial.enabled) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Card,
        shape = RoundedCornerShape(24.dp),
        title = {
            Text(
                if (isNew) "添加 MCP 服务器" else "编辑 MCP 服务器",
                color = TextMain, fontSize = 17.sp, fontWeight = FontWeight.Bold,
            )
        },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                JField("名称", name, { name = it }, "我的工具库")
                Spacer(Modifier.height(10.dp))
                JField("地址（Streamable HTTP）", url, { url = it }, "https://example.com/mcp")
                Spacer(Modifier.height(10.dp))
                JField(
                    "请求头（每行一个）", headers, { headers = it },
                    placeholder = "Authorization: Bearer xxx",
                    singleLine = false, maxLines = 4,
                )
                Spacer(Modifier.height(10.dp))
                JSwitchRow(
                    title = "启用",
                    subtitle = "停用后不会连接，也不会占用工具名",
                    checked = enabled,
                    onChange = { enabled = it },
                )
                JHint(
                    "只支持远程 HTTP 形态（MCP 的 Streamable HTTP 传输）。" +
                        "手机上跑不了 stdio 子进程型 MCP，那是桌面端的玩法。"
                )
                JHint("保存后会立刻尝试握手并拉取工具列表，成败显示在卡片上。")
            }
        },
        confirmButton = {
            JButton("保存并连接", small = true) {
                onSave(
                    initial.copy(
                        name = name.trim().ifBlank { "未命名 MCP" },
                        url = url.trim(),
                        headers = headers,
                        enabled = enabled,
                    )
                )
            }
        },
        dismissButton = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (onDelete != null) {
                    TextButton(onClick = onDelete) { Text("删除", color = Danger, fontSize = 13.sp) }
                }
                TextButton(onClick = onDismiss) { Text("取消", color = TextSub, fontSize = 13.sp) }
            }
        },
    )
}

@Composable
private fun LevelRow(selected: Boolean, title: String, desc: String, onClick: () -> Unit) {
    Surface(
        color = if (selected) AccentSoft else CardAlt,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, if (selected) AccentLine else Color.Transparent),
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { onClick() },
    ) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Surface(
                shape = CircleShape,
                color = if (selected) Accent else Color.White,
                border = BorderStroke(1.dp, if (selected) Accent else Track),
                modifier = Modifier.size(18.dp),
            ) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    if (selected) {
                        Icon(Icons.Filled.Check, null, tint = Color.White, modifier = Modifier.size(12.dp))
                    }
                }
            }
            Column(Modifier.padding(start = 10.dp).weight(1f)) {
                Text(
                    title,
                    color = if (selected) AccentDeep else TextMain,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                )
                Text(desc, color = TextDim, fontSize = 11.sp, modifier = Modifier.padding(top = 1.dp))
            }
        }
    }
}

private fun hostOf(url: String): String =
    url.trim().removePrefix("https://").removePrefix("http://").substringBefore('/').ifBlank { "未配置地址" }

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
    var enabled by remember { mutableStateOf(initial.enabled) }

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
                Spacer(Modifier.height(6.dp))
                JSwitchRow(
                    title = "在对话页显示",
                    subtitle = "关掉只是从快捷条隐藏，不会删除这条指令",
                    checked = enabled,
                    onChange = { enabled = it },
                )
                JHint("点一下填入输入框，可改完再发。名称留空显示为「未命名」。")
            }
        },
        confirmButton = {
            JButton("保存", small = true) {
                onSave(
                    initial.copy(
                        label = label.trim().ifBlank { "未命名" },
                        content = content.trim(),
                        enabled = enabled,
                    )
                )
            }
        },
        dismissButton = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (onDelete != null) {
                    TextButton(onClick = onDelete) { Text("删除", color = Danger, fontSize = 13.sp) }
                }
                TextButton(onClick = onDismiss) { Text("取消", color = TextSub, fontSize = 13.sp) }
            }
        },
    )
}

/* ---------------- 折叠式分区卡片 ---------------- */

/** 审批档位胶囊：选中态用主色实心，未选中用浅底，一眼看出当前档是哪个。 */
@Composable
private fun LevelChip(
    selected: Boolean,
    title: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (selected) AccentSoft else CardAlt,
        border = BorderStroke(1.dp, if (selected) Accent else Line),
        modifier = modifier.clip(RoundedCornerShape(12.dp)).clickable { onClick() },
    ) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            if (selected) {
                Icon(Icons.Filled.CheckCircle, null, tint = Accent, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(6.dp))
            }
            Text(
                title,
                color = if (selected) AccentDeep else TextSub,
                fontSize = 13.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            )
        }
    }
}

/**
 * 可折叠的长说明。
 *
 * 设置页里大量 3-4 行的灰字解释（「左侧是最大工具轮次…」「高危操作…」），
 * 全展开时把真正要操作的开关和输入框挤到屏幕外。默认只显示一行，
 * 想看全的点「更多」——需要解释的人点，不需要的人不占版面。
 */
@Composable
private fun CollapsibleHint(text: String) {
    var open by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clickable { open = !open }) {
        Text(
            text,
            color = TextDim,
            fontSize = 11.sp,
            lineHeight = 16.sp,
            maxLines = if (open) Int.MAX_VALUE else 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (!open && text.length > 26) {
            Text("更多", color = AccentDeep, fontSize = 11.sp, fontWeight = FontWeight.Medium)
        }
    }
}

/**
 * 单价的回显写法：去掉无意义的尾零。
 * 2.0 → "2"，0.5 → "0.5"，0.1234 → "0.1234"
 *
 * 不用 toString()：Double 的 toString 会给 2.0 回显成 "2.0"，
 * 用户填的明明是「2」，再打开看到「2.0」会以为被改过。
 */
private fun trimNum(v: Double): String {
    if (v <= 0) return ""
    val s = if (v % 1.0 == 0.0) v.toLong().toString() else v.toString()
    return s
}

/** 解析单价：接受空、小数、整数；非法/负数一律当 0（= 不显示成本）。 */
private fun parsePrice(raw: String): Double {
    val v = raw.trim().toDoubleOrNull() ?: return 0.0
    return if (v.isNaN() || v < 0) 0.0 else v
}

/** 窗口的短写法：1000000 → "1M"，128000 → "128k"，8_000 → "8k"。 */
private fun fmtWindow(win: Int): String = when {
    win >= 1_000_000 -> if (win % 1_000_000 == 0) "${win / 1_000_000}M"
    else String.format("%.1fM", win / 1_000_000.0)
    win >= 1_000 -> "${win / 1_000}k"
    else -> "$win"
}

@Composable
private fun SettingSection(
    icon: ImageVector,
    title: String,
    summary: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    warn: Boolean = false,
    // 分区图标按语义分组着色：8 张卡全是同一个绿色时，扫读只能靠读字
    tint: Color = Accent,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        JCard(
            pad = 10.dp,
            gap = 0.dp,
            border = if (expanded) AccentLine else Line,
            onClick = onToggle,
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                // 图标与能力页 CapabilityCard 完全一致：36dp 圆角方块 + 19dp 图标，
                // 展开时反色（主色底白图标），收起时浅色底深色图标，保证两页视觉统一。
                Surface(
                    shape = RoundedCornerShape(11.dp),
                    color = if (expanded) tint else tint.copy(alpha = 0.12f),
                    modifier = Modifier.size(36.dp),
                ) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Icon(
                            icon, null,
                            tint = if (expanded) Color.White else tint,
                            modifier = Modifier.size(19.dp),
                        )
                    }
                }
                Column(Modifier.weight(1f).padding(start = 11.dp)) {
                    Text(
                        title,
                        color = if (warn) Warn else TextMain,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        summary,
                        color = if (warn) Warn else TextDim,
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
                if (warn) {
                    // 需要处理的状态用独立小标签标出，不再只靠整张卡的文字变色提醒
                    JChip("待处理", Warn, Warn.copy(alpha = 0.14f))
                    Spacer(Modifier.width(6.dp))
                }
                Icon(
                    if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    null,
                    tint = TextDim,
                    modifier = Modifier.size(20.dp),
                )
            }
        }

        if (expanded) {
            Spacer(Modifier.height(6.dp))
            Column(
                Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                content = content,
            )
        }
    }
}

/** 管理中心里「直达功能页」的入口卡：和 SettingSection 同一套视觉，但不展开，点一下直接跳转。 */
@Composable
private fun JumpSection(
    icon: ImageVector,
    title: String,
    summary: String,
    tint: Color,
    onClick: () -> Unit,
) {
    JCard(
        pad = 10.dp,
        gap = 0.dp,
        border = Line,
        onClick = onClick,
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Surface(
                shape = RoundedCornerShape(11.dp),
                color = tint.copy(alpha = 0.12f),
                modifier = Modifier.size(36.dp),
            ) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(icon, null, tint = tint, modifier = Modifier.size(19.dp))
                }
            }
            Column(Modifier.weight(1f).padding(start = 11.dp)) {
                Text(
                    title,
                    color = TextMain,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    summary,
                    color = TextDim,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            Icon(
                Icons.Outlined.ChevronRight,
                null,
                tint = TextDim,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

/* ---------------- 权限行 ---------------- */

@Composable
private fun PermRow(
    ps: PermState,
    onOpen: () -> Unit,
    onRootEnable: (() -> Unit)? = null,
    busy: Boolean = false,
) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // 标题长（「所有文件访问权限」）+ 右侧状态短语并排：标题拿剩余空间单行省略，
                // 状态短语保持自然宽不换行，避免被压成一字一行。
                Text(
                    ps.title,
                    color = TextMain,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    when {
                        ps.needsReconnect -> "未连接"
                        ps.granted -> ps.statusText
                        ps.required -> "必须开启"
                        else -> ps.statusText
                    },
                    color = when {
                        ps.needsReconnect -> Danger
                        ps.granted -> Accent
                        ps.required -> Danger
                        else -> TextDim
                    },
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    softWrap = false,
                )
            }
            Text(
                ps.desc,
                color = TextDim,
                fontSize = 11.sp,
                lineHeight = 15.sp,
                modifier = Modifier.padding(top = 2.dp, end = 8.dp),
            )
        }
        when {
            ps.granted -> {}
            // 无障碍且设备有 root：直接一键写系统设置，比让用户跑一趟系统页省事
            onRootEnable != null -> Surface(
                color = AccentSoft,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable(enabled = !busy, onClick = onRootEnable),
            ) {
                Text(
                    if (busy) "开启中…" else "一键开启",
                    color = if (busy) TextDim else AccentDeep,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
            else -> Surface(
                color = AccentSoft,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = onOpen),
            ) {
                Text(
                    "去开启",
                    color = AccentDeep,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
        }
    }
}

/* ---------------- 构建环境（内置 rootfs） ---------------- */

/** 机枢环境卡：抄 Eta 极简布局——主状态卡(Debian + 安装按钮)+ 环境配置。
 *  两步流程：先装 Linux 基础环境(rootfs)，就绪后再装基础工具(JDK/Gradle/SDK)。
 *  文件与目录/容器与工具/apt换源/插件套件等没用的全删。 */
@Composable
private fun BuildEnvSection(app: AppState) {
    BackHandler(enabled = app.envOpenEnv) { app.envOpenEnv = false }
    val ctx = LocalContext.current
    val p = remember(ctx) { Prefs(ctx) }
    var selEnv by remember { mutableStateOf(p.selectedEnvId) }
    var ready by remember { mutableStateOf<Boolean?>(null) }
    var buildToolsReady by remember { mutableStateOf(false) }
    // 构建组件缺失数量：由 probe() 在 IO 线程算好，界面直接读，
    // 不能在组合期调 buildComponentExists（文件系统 + 软链解析，每帧跑一次太贵）。
    // 初始 -1 = 尚未检测。不能用 0：0 在显示逻辑里等于「全部就绪」，
    // 万一 probe() 因异常没跑完，就会把「没检测过」误报成「一切正常」。
    var buildMissing by remember { mutableStateOf(-1) }
    var missing by remember { mutableStateOf<List<String>>(emptyList()) }
    var running by remember { mutableStateOf(EnvInstallState.running) }
    var pct by remember { mutableStateOf(EnvInstallState.percent) }
    var detail by remember { mutableStateOf(EnvInstallState.detail) }
    var result by remember { mutableStateOf(EnvInstallState.lastResult) }
    var resultOk by remember { mutableStateOf(EnvInstallState.ok) }
    var manualOk by remember { mutableStateOf(p.buildToolsManualOk) }
    var hasAsset by remember { mutableStateOf(true) }
    var fileTip by remember { mutableStateOf("") }
    var envMenuOpen by remember { mutableStateOf(false) }
    val envUrls = remember { mutableStateOf(LINUX_ENVS.associate { it.id to p.envUrl(it.id) }) }
    val curUrl = envUrls.value[selEnv] ?: ""
    val curEnv = linuxEnvById(selEnv)

    suspend fun probe() {
        hasAsset = withContext(Dispatchers.IO) { RootfsInstaller.assetAvailable(ctx) }
        val r = withContext(Dispatchers.IO) { RootfsInstaller.verify(RootfsInstaller.suPath(), ProotEnv.ENV_VERSION) }
        ready = r.first; missing = r.second
        // 构建组件检测：一次 IO 里同时算出「是否就绪」和「缺几项」，
        // 界面直接读这两个状态，不再在组合期重复跑文件系统检查（见下方 Row 处的说明）。
        val missCount = withContext(Dispatchers.IO) {
            dev.jishu.agent.core.ProotEnv.BUILD_COMPONENTS.count {
                !dev.jishu.agent.core.ProotEnv.buildComponentExists(it)
            }
        }
        buildMissing = missCount
        buildToolsReady = manualOk || missCount == 0
        // 自动修正陈旧提示：工具已就位但"上次安装结果"还停留在 rootfs 安装时的"缺少构建组件"
        if (buildToolsReady && EnvInstallState.lastResult?.contains("缺少构建组件") == true) {
            EnvInstallState.reportBuildEnv("✅ 构建工具已就位：JDK21/Gradle8.5/Android SDK(arm64 aapt2)，可编译 APK", true)
        }
    }
    LaunchedEffect(Unit) { probe() }
    // 安装进度轮询。
    //
    // 两个要点，都是踩过的：
    // 1) buildComponentExists 是**文件系统调用**（逐级 isSymbolicLink + readSymbolicLink
    //    + exists），原先直接写在循环体里，等于设置页一打开就在主线程每 400ms 做一轮
    //    软链解析。现在包进 Dispatchers.IO。
    // 2) 这个值只在「安装结束」或「用户点手动校正」时才可能变，压根不需要每 400ms 重算。
    //    改成只在 running 状态翻转、以及 manualOk 变化时算一次。
    //
    // 注意 BuildEnvSection 是无条件调用的（不受 settingsOpen 门控），所以这段代码
    // 在设置页可见期间一直活着——更要把重活挪走。
    LaunchedEffect(Unit) {
        var lastFinished = EnvInstallState.finishedAt
        var lastRunning = EnvInstallState.running
        var lastManual = manualOk
        while (true) {
            val nowRunning = EnvInstallState.running
            running = nowRunning
            pct = EnvInstallState.percent
            detail = EnvInstallState.detail
            result = EnvInstallState.lastResult
            resultOk = EnvInstallState.ok

            // 安装刚结束：整体重探一次（probe 内部已含 buildToolsReady 计算）
            if (EnvInstallState.finishedAt != lastFinished) {
                lastFinished = EnvInstallState.finishedAt
                probe()
                lastManual = manualOk
            } else if (manualOk != lastManual || nowRunning != lastRunning) {
                // 手动校正翻转、或安装开停：只需重算构建组件，不必整体 probe
                lastManual = manualOk
                buildToolsReady = manualOk || withContext(Dispatchers.IO) {
                    dev.jishu.agent.core.ProotEnv.BUILD_COMPONENTS.all {
                        dev.jishu.agent.core.ProotEnv.buildComponentExists(it)
                    }
                }
            }
            lastRunning = nowRunning
            delay(400)
        }
    }

    SettingSection(
        icon = Icons.Outlined.Build,
        title = "Linux 工具环境",
                tint = SectionTint.Runtime,
        summary = when {
            running -> "下载/安装中 $pct% · $detail"
            buildToolsReady -> "已就绪 · 可编译 APK"
            ready == true -> "基础环境就绪 · 待装构建工具"
            ready == false -> "未安装 · 可在线下载"
            else -> "检测中…"
        },
        warn = ready == false && !running,
        expanded = app.envOpenEnv,
        onToggle = { app.envOpenEnv = !app.envOpenEnv },
    ) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            // ① 主状态卡(图1/2：Debian 13 + 普通模式·PRoot + 状态 + 大按钮)
            JCard {
                Text(curEnv.name, color = TextMain, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                JHint("普通模式 · PRoot")
                if (running) {
                    Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(Line)) {
                        Box(Modifier.fillMaxWidth((pct / 100f).coerceIn(0.02f, 1f)).fillMaxHeight().background(Accent))
                    }
                    Text("下载 Linux 基础环境 · $pct%", color = TextSub, fontSize = 11.5.sp)
                } else {
                    Text(
                        when {
                            buildToolsReady -> "构建工具已就位，可编译 APK"
                            ready == true -> "基础环境已就绪，下一步安装基础工具"
                            ready == false -> "未安装，先下载 Linux 基础环境"
                            else -> "检测中…"
                        },
                        color = if (ready == true) AccentDeep else TextSub, fontSize = 13.sp,
                    )
                }
                JButton(
                    when {
                        running -> "安装中…"
                        buildToolsReady -> "重新安装基础工具"
                        ready == true -> "安装基础工具"
                        else -> "安装基础环境"
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !running && (ready == true || curUrl.isNotBlank() || hasAsset),
                    onClick = {
                        if (ready == true) app.setupBuildEnv()
                        else {
                            EnvInstallState.reset()
                            EnvInstallState.start(
                                ctx,
                                downloadUrl = curUrl.ifBlank { null },
                                stripComponents = curEnv.stripComponents,
                                expectedSha256 = curEnv.sha256,
                                envId = selEnv,
                            )
                        }
                    },
                )
                // 在线下载/安装进行中时给一个取消出口：736MB 的包在慢网下要下十分钟，
                // 之前只有一个禁用的「安装中…」按钮，想中止只能杀进程。
                // 注意取消只对**下载**生效——解压那 30% 是 busybox tar 的子进程，掐不掉。
                if (running) {
                    JButton(
                        "取消下载",
                        modifier = Modifier.fillMaxWidth(),
                        kind = JBtn.Danger,
                        small = true,
                        onClick = { EnvInstallState.cancel() },
                    )
                }
                if (result != null) JHint((if (resultOk) "上次安装成功：" else "上次安装失败：") + result!!.take(300))
                // 基础工具(setupBuildEnv)就地进度：装 JDK/Gradle/SDK 约十几分钟，实时显示下载%/解压第 n/5 步
                if (ready == true && (app.env.buildEnvBusy || app.env.buildEnvStep.isNotBlank() || app.env.buildEnvMsg != null)) {
                    Spacer(Modifier.height(8.dp))
                    if (app.env.buildEnvBusy && app.env.buildEnvStep.isNotBlank()) {
                        Text(app.env.buildEnvStep, color = AccentDeep, fontSize = 12.5.sp)
                    }
                    if (app.env.buildEnvMsg != null) {
                        Spacer(Modifier.height(4.dp))
                        JHint(app.env.buildEnvMsg!!.take(300))
                    }
                }
                // 构建组件检测收进卡内(原先是裸在灰底上的一行，是这一屏唯一没进卡的散行)
                // 自动检测受软链/权限影响可能误判，"校正"给手动声明入口
                JDivider()
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    // 读 probe() 算好的状态，不再在组合期跑文件系统检查：
                    // 原先这里是 BUILD_COMPONENTS.count { !buildComponentExists(it) }，
                    // 每次重组都做一轮软链解析 + exists()，设置页可见期间一直在烧主线程。
                    // buildMissing 是客观计数（与 manualOk 无关），由 probe()/轮询在 IO 线程更新。
                    // -1 = 还没检测出结果，三种状态分开说，不能把「没检测」当成「没问题」。
                    JHint(
                        when {
                            buildMissing < 0 -> "构建组件 · 检测中…"
                            buildMissing == 0 -> "构建组件 ✅ 就绪"
                            else -> "构建组件 ❌ 缺 $buildMissing 项"
                        }
                    )
                    Spacer(Modifier.weight(1f))
                    Text(
                        if (manualOk) "取消手动标记" else "手动校正",
                        color = AccentDeep, fontSize = 11.5.sp,
                        modifier = Modifier.clickable { manualOk = !manualOk; p.buildToolsManualOk = manualOk }.padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
            }
            // ② 环境配置：和「审批与轮次」「Shell」等分区统一 —— 分组小字标签 + 一张白卡 + 行间分隔线，
            //    不再用裸的大号 JCardTitle 直接压在灰底上（和别的分区完全两种写法）。
            JGroupLabel("环境配置")
            JCard {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        JRawLabel("Linux 发行版")
                        JHint("选一个在线下载的发行版")
                    }
                    Box {
                        TextButton(onClick = { envMenuOpen = true }) {
                            Text(curEnv.name, color = AccentDeep, fontSize = 13.sp)
                            Icon(Icons.Outlined.ArrowDropDown, contentDescription = null, tint = AccentDeep, modifier = Modifier.size(16.dp))
                        }
                        DropdownMenu(
                            expanded = envMenuOpen,
                            onDismissRequest = { envMenuOpen = false },
                            containerColor = Card,
                            shape = CardShape,
                        ) {
                            LINUX_ENVS.forEach { env ->
                                DropdownMenuItem(
                                    text = { Text(env.name) },
                                    onClick = { selEnv = env.id; p.selectedEnvId = env.id; envMenuOpen = false },
                                )
                            }
                        }
                    }
                }
                JDivider()
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        JRawLabel("运行方式")
                        JHint("真 chroot，失败自动回退 proot")
                    }
                    Text("普通模式 · PRoot", color = TextSub, fontSize = 13.sp)
                }
                JDivider()
                JField(
                    "下载地址", curUrl,
                    { v -> envUrls.value = envUrls.value + (selEnv to v); p.setEnvUrl(selEnv, v) },
                    placeholder = "https://.../rootfs.tar.xz", singleLine = true,
                )
            }
        }
    }
}

/* ---------------- 主题外观（模块六·自由配色） ---------------- */

@Composable
private fun PromptLayersSection(app: AppState) {
    val ctx = app.ctx
    var layers by remember { mutableStateOf(PromptAssets.list(ctx)) }
    var editing by remember { mutableStateOf<String?>(null) }
    var editText by remember { mutableStateOf("") }

    // 十层规则是同构集合（标题 + 开关 + 一个改动标记），排两列：
    // 原来每层占一整行、每行还带一行「01_system.md」文件名，十层 = 二十行文字，
    // 是整个设置页最长的一段。文件名对用户没用（他在意的是「身份 / 纪律」这些标题），删掉。
    JTwoCol(layers) { li ->
        JTile(
            title = li.title,
            meta = if (li.enabled) "已启用" else "已关闭",
            value = if (li.modified) "已改" else null,
            valueColor = AccentDeep,
            selected = li.modified,
            trailing = {
                JSwitchMini(
                    checked = li.enabled,
                    onChange = { on ->
                        PromptAssets.setEnabled(ctx, li.name, on)
                        layers = PromptAssets.list(ctx)
                    },
                )
            },
            onClick = {
                editing = li.name
                editText = PromptAssets.read(ctx, li.name) ?: ""
            },
            compact = true,
        )
    }

    val name = editing
    if (name != null) {
        AlertDialog(
            onDismissRequest = { editing = null },
            // 必须显式给 containerColor = Card：不给时 M3 AlertDialog 用
            // surfaceContainerHigh，而本主题只覆盖了 surface/surfaceVariant，
            // surfaceTint 又设成了透明，于是走默认偏粉紫的容器色——
            // 同页其它弹窗都写了 Card，只有这里漏了（截图里唯一的粉色弹窗）。
            containerColor = Card,
            shape = RoundedCornerShape(24.dp),
            title = { Text(layers.firstOrNull { it.name == name }?.title ?: name, fontSize = 15.sp) },
            text = {
                OutlinedTextField(
                    value = editText,
                    onValueChange = { editText = it },
                    modifier = Modifier.fillMaxWidth().height(340.dp),
                    textStyle = androidx.compose.ui.text.TextStyle(fontSize = 11.sp, lineHeight = 16.sp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = CardAlt,
                        unfocusedContainerColor = CardAlt,
                        focusedBorderColor = AccentLine,
                        unfocusedBorderColor = Line,
                        focusedTextColor = TextMain,
                        unfocusedTextColor = TextMain,
                        cursorColor = AccentDeep,
                    ),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    PromptAssets.write(ctx, name, editText)
                    layers = PromptAssets.list(ctx)
                    editing = null
                }) { Text("保存", fontSize = 13.sp) }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        PromptAssets.reset(ctx, name)
                        editText = PromptAssets.read(ctx, name) ?: ""
                        layers = PromptAssets.list(ctx)
                    }) { Text("恢复默认", fontSize = 13.sp) }
                    TextButton(onClick = { editing = null }) { Text("取消", fontSize = 13.sp) }
                }
            },
        )
    }
}

/**
 * 生图与生视频配置。
 *
 * provider 的默认模型写死在提示里：用户不知道填什么模型名时，
 * 点开就是一片空白无从下手。默认值按「能直连、有免费额度或极便宜」选。
 */
@Composable
private fun MediaSection(app: AppState) {
    val p = app.prefs
    // Preference 改动不会触发重组，必须自己拿着状态镜像
    var img by remember { mutableStateOf(p.imageCfg) }
    var vid by remember { mutableStateOf(p.videoCfg) }
    var testMsg by remember { mutableStateOf("") }
    var testing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    // 生图与生视频是两块结构完全相同的表单（provider + 模型名 + 地址 + key）。
    // 同时铺开时一屏四个输入框两排 provider 四段灰字，全是字没有主次；
    // 改成胶囊互斥切换，一次只出一块，高度直接砍一半。
    var which by remember { mutableStateOf(0) }   // 0=生图 1=生视频

    val providers = listOf(
        "zhipu" to "智谱",
        "dashscope" to "百炼",
        "ark" to "方舟",
        "openai" to "自定义",
    )

    @Composable
    fun Block(
        title: String,
        cfg: dev.jishu.agent.core.MediaCfg,
        onCfg: (dev.jishu.agent.core.MediaCfg) -> Unit,
        defaults: Map<String, String>,
        video: Boolean,
    ) {
        JCard {
            JCardTitle(title)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                providers.forEach { (id, label) ->
                    // 自定义端点只实现了 /images/generations，视频没有通用协议
                    if (video && id == "openai") return@forEach
                    val on = cfg.provider == id
                    Surface(
                        shape = RoundedCornerShape(9.dp),
                        color = if (on) AccentSoft else CardAlt,
                        border = BorderStroke(1.dp, if (on) AccentLine else Color.Transparent),
                        modifier = Modifier.weight(1f).clip(RoundedCornerShape(9.dp)).clickable {
                            onCfg(cfg.copy(provider = id, model = defaults[id] ?: cfg.model))
                        },
                    ) {
                        Box(
                            Modifier.fillMaxWidth().padding(vertical = 8.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                label,
                                color = if (on) AccentDeep else TextSub,
                                fontSize = 11.sp,
                                fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            JField(
                label = "模型名",
                value = cfg.model,
                onChange = { onCfg(cfg.copy(model = it.trim())) },
                placeholder = defaults[cfg.provider] ?: "",
            )
            if (cfg.provider == "openai") {
                Spacer(Modifier.height(6.dp))
                JField(
                    label = "接口地址（写到 /v1 为止）",
                    value = cfg.baseUrl,
                    onChange = { onCfg(cfg.copy(baseUrl = it.trim())) },
                    placeholder = "https://api.openai.com/v1",
                )
            }
            // 百炼的业务空间专属域名（HappyWan 唯一可用入口）与公共域名并存，
            // 必须让用户填。留空才回落到 dashscope.aliyuncs.com。
            if (cfg.provider == "dashscope") {
                Spacer(Modifier.height(6.dp))
                JField(
                    label = "接口地址（HappyWan 必填业务空间域名）",
                    value = cfg.baseUrl,
                    onChange = { onCfg(cfg.copy(baseUrl = it.trim())) },
                    placeholder = "https://{WorkspaceId}.cn-beijing.maas.aliyuncs.com",
                )
            }
            Spacer(Modifier.height(6.dp))
            JField(
                label = "API Key",
                value = cfg.apiKey,
                onChange = { onCfg(cfg.copy(apiKey = it.trim())) },
                placeholder = "本地 Keystore 加密存储，不落明文",
                password = true,
            )
            Spacer(Modifier.height(6.dp))
            JHint(
                if (video) "视频生成通常 1–5 分钟。期间可以切到别的 App，顶部胶囊会持续显示进度。"
                else "生成的图落 /sdcard/Pictures/JiShu，并自动加入模型上下文（视觉模型能看见自己画的结果）。"
            )
            if (cfg.provider == "dashscope") {
                JHint(
                    "Token Plan 套餐的 key（sk-sp- 开头）会自动走 token-plan.cn-beijing.maas.aliyuncs.com，" +
                        "接口地址留空即可；按量付费的 key（sk- 开头）留空走公共域名。" +
                        "只有 HappyWan 系列必须填业务空间专属域名。"
                )
            }
        }
    }

    // 胶囊切换：一次只铺一块表单。右侧 chip 直接报另一块的配置状态，
    // 不切换也能看出「视频还没配」。
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        JPill("生图", which == 0, { which = 0 }, Modifier.weight(1f))
        JPill(
            if (vid.ready) "生视频" else "生视频 · 未配置",
            which == 1,
            { which = 1 },
            Modifier.weight(1f),
        )
    }

    Spacer(Modifier.height(10.dp))

    if (which == 0) {
        Block(
            title = "生图",
            cfg = img,
            onCfg = { img = it; p.imageCfg = it },
            defaults = mapOf(
                "zhipu" to "cogview-3-flash",
                // 千问图像新一代模型已成为主流，走新的多模态端点（见 MediaGen.image 的 dashscope 分支）
                "dashscope" to "qwen-image-3.0-pro",
                "ark" to "doubao-seedream-3-0-t2i-250415",
                "openai" to "gpt-image-1",
            ),
            video = false,
        )
    } else {
        Block(
            title = "生视频",
            cfg = vid,
            onCfg = { vid = it; p.videoCfg = it },
            defaults = mapOf(
                "zhipu" to "cogvideox-flash",
                // wan3.0-video 是百炼当前主推的全能视频模型（文生/首帧/参考生一体）
                "dashscope" to "wan3.0-video",
                "ark" to "doubao-seedance-1-0-lite-t2v-250428",
            ),
            video = true,
        )
    }

    Spacer(Modifier.height(10.dp))

    JCard {
        JCardTitle("连通性自测")
        JHint("真发一次请求验证 key 与模型名。生视频会真建任务（几毛钱），测完不下载。")
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            JButton(
                if (testing) "测试中…" else "测生图",
                small = true,
                kind = JBtn.Secondary,
                enabled = !testing,
                onClick = {
                    testing = true
                    testMsg = "测试中…"
                    scope.launch {
                        testMsg = dev.jishu.agent.core.MediaGen.selfTestImage(p.imageCfg)
                        testing = false
                    }
                },
            )
            Spacer(Modifier.width(10.dp))
            JButton(
                if (testing) "…" else "测生视频",
                small = true,
                kind = JBtn.Secondary,
                enabled = !testing,
                onClick = {
                    testing = true
                    testMsg = "提交测试任务…"
                    scope.launch {
                        testMsg = dev.jishu.agent.core.MediaGen.selfTestVideo(p.videoCfg)
                        testing = false
                    }
                },
            )
        }
        if (testMsg.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(
                testMsg,
                fontSize = 11.sp,
                lineHeight = 16.sp,
                color = when {
                    testMsg.startsWith("✓") -> AccentDeep
                    testing -> TextDim
                    else -> Danger
                },
            )
        }
    }

    Spacer(Modifier.height(10.dp))

    JCard {
        JCardTitle("保存位置")
        JHint("图片进 Pictures/JiShu，视频进 Movies/JiShu。写完自动通知相册刷新。")
        Spacer(Modifier.height(6.dp))
        JField(
            label = "根目录",
            value = p.mediaSaveRoot,
            onChange = { p.mediaSaveRoot = it },
            placeholder = "/sdcard",
        )
    }
}

@Composable
private fun ThemeSection(app: AppState) {
    val cfg = app.themeConfig
    JCard {
        JCardTitle("主题与样式")
        JHint("按「先挑一套 → 看效果 → 微调」排：预设 → 预览 → 颜色 → 栏板玻璃 → 文字布局。")

        // ① 预设主题放最前：多数人挑一套就走，一键动作不该埋在预览和滑块后面
        JRawLabel("预设主题")
        val themePresets = listOf(
            "暗夜" to ThemeConfig(dark = true, accentArgb = 0xFF00A870.toInt()),
            "纸白" to ThemeConfig(dark = false, accentArgb = 0xFF3B82F6.toInt()),
            "海洋" to ThemeConfig(dark = true, accentArgb = 0xFF06B6D4.toInt(), radiusScale = 1.15f),
            "森林" to ThemeConfig(dark = false, accentArgb = 0xFF10B981.toInt(), radiusScale = 0.85f),
            "曜石" to ThemeConfig(dark = true, accentArgb = 0xFF9B9AFB.toInt(), glassAlpha = 0.24f),
            "晨雾" to ThemeConfig(dark = false, accentArgb = 0xFFF59E0B.toInt()),
        )
        val selectedPreset = themePresets.indexOfFirst { (_, pc) ->
            pc.dark == cfg.dark && pc.accentArgb == cfg.accentArgb &&
                pc.radiusScale == cfg.radiusScale && pc.glassAlpha == cfg.glassAlpha
        }
        JSegmented(
            items = themePresets.map { it.first },
            selectedIndex = selectedPreset,
            onSelect = { app.applyThemeConfig(themePresets[it].second) },
            modifier = Modifier.padding(top = 8.dp),
        )

        // 我的主题：存当前配置 / 一键套用
        val saved = decodeThemeConfig(app.customThemePreset)
        Row(
            Modifier.fillMaxWidth().padding(top = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            JButton("存为我的主题", small = true, onClick = { app.saveCustomThemePreset() })
            if (saved != null) {
                JButton("我的主题", small = true, onClick = { app.applyThemeConfig(saved) })
            }
        }

        // ② 实时预览紧跟预设：点完预设立刻在下方看到效果，不用退到聊天页猜
        JDivider()
        JRawLabel("实时预览")
        Surface(color = CardAlt, shape = BubbleShape, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                Text("这是一条助手消息预览，标题、正文与强调色的效果。", color = TextMain, fontSize = 13.sp)
                Text("次级说明文字 · 11sp", color = TextSub, fontSize = 11.sp)
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 8.dp),
            horizontalArrangement = Arrangement.End,
        ) {
            Box(Modifier.background(Accent, BubbleShape).padding(horizontal = 12.dp, vertical = 8.dp)) {
                Text("用户气泡", color = Color.White, fontSize = 13.sp)
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            JButton("主要按钮", small = true, onClick = {})
            JChip("标签", AccentDeep, AccentSoft)
            Text("Aa 字号预览", color = TextMain, fontSize = 15.sp)
        }

        // ③ 颜色：明暗与主色是一组决策（先定底再定色），收进同一段
        JDivider()
        JRawLabel("明暗与主色")
        JSwitchRow(
            title = "暗色模式",
            subtitle = "底色/文字/描边整套切换",
            checked = cfg.dark,
            onChange = { app.applyThemeConfig(cfg.copy(dark = it)) },
        )
        val presets = listOf(
            0xFF00A870.toInt(), 0xFF3B82F6.toInt(), 0xFF8B5CF6.toInt(),
            0xFFF59E0B.toInt(), 0xFFEF4444.toInt(), 0xFF06B6D4.toInt(),
            0xFFEC4899.toInt(), 0xFF14B8A6.toInt(), 0xFF6366F1.toInt(),
            0xFF84CC16.toInt(), 0xFFF97316.toInt(), 0xFF94A3B8.toInt(),
        )
        Column(Modifier.fillMaxWidth().padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            presets.chunked(6).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    row.forEach { argb ->
                        val selected = argb == cfg.accentArgb
                        Box(
                            Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(Color(argb))
                                .border(if (selected) 2.5.dp else 1.dp, if (selected) TextMain else Line, CircleShape)
                                .clickable { app.applyThemeConfig(cfg.copy(accentArgb = argb)) }
                        )
                    }
                }
            }
        }
        var hexInput by remember { mutableStateOf("") }
        JField(
            label = "自定义主色（#RRGGBB）",
            value = hexInput,
            onChange = { hexInput = it },
            placeholder = "#7C4DFF",
        )
        JButton("应用自定义色", small = true, onClick = {
            val c = parseHexColor(hexInput)
            if (c != null) app.applyThemeConfig(cfg.copy(accentArgb = c))
        })

        // ④ 栏板玻璃：二级页顶栏（一块）/对话页顶栏（单独）两个开关 + 共用强度（底栏已移除）。
        // 与上面的「玻璃高光」是两回事：那个是卡片表面的高光层，这个是栏板的半透明。
        JDivider()
        JRawLabel("栏板玻璃")
        val glass = app.glassCfg
        JSwitchRow(
            title = "顶栏玻璃（二级页）",
            subtitle = "半透明顶栏 + 底部渐变，内容从栏下滚过",
            checked = glass.top,
            onChange = { app.applyGlass(glass.copy(top = it)) },
        )
        JSwitchRow(
            title = "对话页顶栏玻璃",
            subtitle = "消息从顶栏与任务卡下滚过；关闭即还原",
            checked = glass.chat,
            onChange = { app.applyGlass(glass.copy(chat = it)) },
        )
        JRangeRow(
            title = "玻璃不透明度",
            value = glass.alpha,
            valueRange = 0.5f..1f,
            onChange = { app.applyGlass(glass.copy(alpha = it)) },
            valueText = "${(glass.alpha * 100).toInt()}%",
        )
        JHint("越低越透（下限 50% 保证文字可读）；100% = 不透明。各顶栏共用这一档强度。", maxLines = 2)

        // ⑤ 文字与布局：四个缩放滑块一组；卡片高光属于表面质感，跟圆角放一起
        JDivider()
        JRawLabel("文字与布局")
        JRangeRow(
            title = "卡片高光",
            value = cfg.glassAlpha,
            valueRange = 0f..0.4f,
            onChange = { app.applyThemeConfig(cfg.copy(glassAlpha = it)) },
            valueText = "${(cfg.glassAlpha * 100).toInt()}%",
        )
        JRangeRow(
            title = "圆角",
            value = cfg.radiusScale,
            valueRange = 0.5f..1.6f,
            onChange = { app.applyThemeConfig(cfg.copy(radiusScale = it)) },
        )
        JRangeRow(
            title = "字号",
            value = cfg.fontScale,
            valueRange = 0.85f..1.3f,
            onChange = { app.applyThemeConfig(cfg.copy(fontScale = it)) },
        )
        JRangeRow(
            title = "对话字号",
            value = cfg.chatFontScale,
            valueRange = 0.8f..1.6f,
            onChange = { app.applyThemeConfig(cfg.copy(chatFontScale = it)) },
            valueText = "%.2f×".format(cfg.chatFontScale),
        )
        JRangeRow(
            title = "行距",
            value = cfg.lineHeightScale,
            valueRange = 0.9f..1.5f,
            onChange = { app.applyThemeConfig(cfg.copy(lineHeightScale = it)) },
        )
        JRangeRow(
            title = "代码字号",
            value = cfg.codeFontScale,
            valueRange = 0.8f..1.5f,
            onChange = { app.applyThemeConfig(cfg.copy(codeFontScale = it)) },
        )
    }
}

/**
 * 「关于」卡片里的可点链接行：左标签 + 右地址摘要 + 箭头，点了跳浏览器。
 * 单独抽出来是因为作者/仓库/发布页三行样式完全一致，内联三遍会重复。
 */
@Composable
private fun AboutLinkRow(label: String, value: String, url: String) {
    val ctx = LocalContext.current
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable { openUrl(ctx, url) }
            .padding(vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = TextSub, fontSize = 12.sp, modifier = Modifier.width(52.dp))
        Text(
            value,
            color = AccentDeep,
            fontSize = 12.sp,
            modifier = Modifier.weight(1f),
            maxLines = 1,
        )
        Icon(
            Icons.Outlined.ChevronRight,
            null,
            tint = TextDim,
            modifier = Modifier.size(16.dp),
        )
    }
}
