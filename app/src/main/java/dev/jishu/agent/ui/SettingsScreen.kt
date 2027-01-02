package dev.jishu.agent.ui


import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.activity.compose.BackHandler
import kotlinx.coroutines.launch
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Face
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material.icons.outlined.Article
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.Icon
import androidx.compose.foundation.border
import androidx.compose.material3.Surface
import dev.jishu.agent.core.PromptAssets
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.compose.ui.viewinterop.AndroidView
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


/**
 * 打开编辑三级页（批 2）：分区里的编辑入口先把 origin 写进 host.editX，
 * 再调这里压 Editor 页。走 CompositionLocal 是因为入口散在各 Section 深处，
 * 逐层传参要改一串 Section 签名；缺省空实现保证非二级页场景点按无副作用。
 */
internal val LocalOpenEditor =
    androidx.compose.runtime.staticCompositionLocalOf<(String, String) -> Unit> { { _, _ -> } }

/** 一级列表行元数据：图标/标题/摘要与各 Section 行头同口径，warn 显示「待处理」徽标。 */
private data class SettingsRowMeta(
    val id: String,
    val icon: ImageVector,
    val title: String,
    val summary: String,
    val tint: Color,
    val warn: Boolean = false,
    /** 状态徽标（工具类入口的状态/计数）；warn 行不用它，固定显示「待处理」。 */
    val badge: String? = null,
    val badgeKind: JChipKind = JChipKind.Neutral,
)

@Composable
private fun settingsRows(app: AppState, host: SettingsHostState): List<SettingsRowMeta> {
    val p = app.prefs
    val granted = host.perms.count { it.granted }
    val a11yOff = host.perms.any { it.key == "a11y" && !it.granted }
    // 工具类入口已并入一级（原「工具与能力」中间层取消）：徽标数据与原工具页同源
    val scriptCount = remember(app.script.scriptsVersion) { app.scripts.list().size }
    val teamActive = app.teamTasks.count {
        it.status in setOf(
            dev.jishu.agent.store.TeamTask.STATUS_PENDING,
            dev.jishu.agent.store.TeamTask.STATUS_RUNNING,
            dev.jishu.agent.store.TeamTask.STATUS_REVIEWED,
        )
    }
    val mcpToolCount = app.registry.namesWithPrefix("mcp_").size
    return listOf(
        SettingsRowMeta(
            "model", Icons.Outlined.Psychology, "模型",
            if (host.cfgCount == 0) "还没配置，点开添加" else "当前 ${p.activeProfile.name} · ${host.cfgCount} 个可用",
            JTint.Core, warn = host.cfgCount == 0,
        ),
        SettingsRowMeta("agent", Icons.Outlined.Terminal, "智能体与 Shell", "审批模式 · 执行步数 · 质量监督", JTint.Runtime),
        SettingsRowMeta("prompts", Icons.Outlined.Article, "提示词", "内置规则十层 + 我的追加", JTint.Persona),
        SettingsRowMeta(
            "quick", Icons.Outlined.Bolt, "快捷指令",
            "${host.quickList.size} 条 · 显示 ${host.quickList.count { it.enabled }} 条", JTint.Auto,
        ),
        SettingsRowMeta("theme", Icons.Outlined.Palette, "主题外观", "预设 · 配色 · 玻璃 · 字号", JTint.Persona),
        SettingsRowMeta("notify", Icons.Outlined.Notifications, "通知与中枢", "审批、完成与团队提醒", JTint.Auto),
        SettingsRowMeta("voice", Icons.Outlined.Mic, "语音", "语音输入 · 朗读 · 转写", JTint.Core),
        SettingsRowMeta(
            "auto", Icons.Outlined.Schedule, "自动化",
            "简报 · 场景规则 · ${host.schedList.size} 个定时任务 · ${host.allowList.size} 条永久授权", JTint.Core,
        ),
        SettingsRowMeta(
            "tool-ui", Icons.Outlined.TouchApp, "界面操作",
            "像人一样看屏幕、点控件、打字", JTint.Core,
            badge = when {
                app.shell.a11yReady -> "已就绪"
                app.shell.a11yEnabled -> "待唤醒"
                else -> "未开启"
            },
            badgeKind = if (app.shell.a11yReady) JChipKind.Ok else JChipKind.Warn,
        ),
        SettingsRowMeta(
            "tool-script", Icons.Outlined.PlayCircle, "脚本库",
            "把点击流程存成脚本，点一下重放", JTint.Auto,
            badge = if (scriptCount == 0) "暂无脚本" else "$scriptCount 个脚本",
        ),
        SettingsRowMeta(
            "tool-team", Icons.Filled.AccountTree, "多 Agent 团队与 Git",
            "子 Agent 并行干活，分支隔离审查合并", JTint.Runtime,
            badge = if (teamActive == 0) "空闲" else "$teamActive 个进行中",
            badgeKind = if (teamActive == 0) JChipKind.Neutral else JChipKind.Ok,
        ),
        SettingsRowMeta(
            "tool-mcp", Icons.Outlined.Cloud, "MCP 外部工具",
            "远程工具服务，连上随请求发送", JTint.Runtime,
            badge = "$mcpToolCount 个工具",
            badgeKind = if (mcpToolCount == 0) JChipKind.Neutral else JChipKind.Ok,
        ),
        SettingsRowMeta(
            "tool-all", Icons.Outlined.Extension, "全部工具清单",
            "模型能调用的每一个工具，含风险等级", JTint.Data,
            badge = "${app.registry.specs.size} 个",
        ),
        SettingsRowMeta(
            "tool-character", Icons.Outlined.Face, "角色",
            "角色卡：人设 / 世界书 / 剧情记忆", JTint.Persona,
            badge = if (app.chars.characters.isEmpty()) "暂无角色" else "${app.chars.characters.size} 个角色",
        ),
        SettingsRowMeta(
            "tool-skill", Icons.Outlined.AutoAwesome, "技能与记忆",
            "把做法写成 SKILL.md，下次照着来", JTint.Auto,
            badge = "${app.toolsHost.skills.size} 个技能",
        ),
        SettingsRowMeta(
            "tool-file", Icons.Outlined.FolderOpen, "文件管理",
            "分类看占用 · 图片/文档/安装包 · 目录树浏览", JTint.Runtime,
            badge = "分类",
        ),
        SettingsRowMeta(
            "tool-fs", Icons.Outlined.Restore, "改动回滚",
            "写文件前自动备份，一键恢复", JTint.Data,
            badge = "本会话",
        ),
        // env 的就绪状态在 BuildEnvSection 内部探测，一级行不重复探（文件系统调用太贵），
        // 摘要只写构成；进二级页看实时状态。
        SettingsRowMeta("env", Icons.Outlined.Build, "Linux 工具环境", "JDK · Gradle · Android SDK · PRoot", JTint.Data),
        SettingsRowMeta(
            "perm", Icons.Outlined.Security, "权限",
            if (a11yOff) "$granted/${host.perms.size} 项已开启 · 无障碍未开" else "$granted/${host.perms.size} 项已开启",
            JTint.Data, warn = a11yOff,
        ),
        SettingsRowMeta("backup", Icons.Outlined.Folder, "备份", "导出 / 导入会话与模型配置", JTint.Runtime),
        SettingsRowMeta(
            "media", Icons.Outlined.Image, "生图与生视频",
            run {
                val i = p.imageCfg
                val v = p.videoCfg
                "图 ${if (i.ready) i.model else "未配置"} · 视频 ${if (v.ready) v.model else "未配置"}"
            },
            JTint.Auto, warn = !p.imageCfg.ready && !p.videoCfg.ready,
        ),
        SettingsRowMeta("diag", Icons.Outlined.Description, "运行与诊断", "设备 · 垃圾清理 · 评测报告 · 原始日志", JTint.Data),
        SettingsRowMeta(
            "about", Icons.Outlined.Star, "关于",
            // 二级页副标题复用本摘要，卡片内已显示版本号，这里不再重复一遍
            "版本 · 在线更新 · 开源致谢",
            JTint.Persona,
        ),
    )
}

/**
 * 一级列表分组（ColorOS 设置式）：原管理中心 14 项 + 原「工具与能力」8 项
 * + 全部工具清单共 23 项，中间层取消后按用途收进六张卡，
 * 高频在上、低频（诊断/关于）沉底；组内顺序即使用频率。
 * id 必须与 settingsRows 一一对应，漏一个该行就从一级列表消失（搜索也搜不到）。
 */
private val settingsGroups: List<Pair<String, List<String>>> = listOf(
    "模型与智能体" to listOf("model", "agent", "prompts", "media"),
    "操作与自动化" to listOf("tool-ui", "tool-script", "quick", "auto"),
    "团队与工具" to listOf("tool-team", "tool-mcp", "tool-all", "env"),
    "内容与记忆" to listOf("tool-character", "tool-skill", "tool-file", "tool-fs"),
    "个性化" to listOf("theme", "voice", "notify"),
    "系统与数据" to listOf("perm", "backup", "diag", "about"),
)

/** 全量搜索索引：按分区 id 记录可搜词（子功能名 + 同义词），解决「知道功能名却不知道在哪个分类」 */
private val settingsSearchIndex = listOf(
    "model" to "模型 密钥 api key 思考 推理 视觉 图片 档案 提供方 连接 测试 切换模型 温度 上下文",
    "agent" to "智能体 shell 审批 严格 折中 单步 轮次 步数 压缩阈值 压缩 破甲 无限制 root su 默认 root 容器 proot 网络 局域网 超时 专家监督 监督",
    "prompts" to "提示词 系统提示 规则 人设 prompt 追加 分层 破甲",
    "quick" to "快捷指令 常用语 短语 指令 快捷",
    "theme" to "主题 外观 颜色 配色 暗色 深色 夜间 玻璃 模糊 高光 圆角 字号 字体 大小 行距 代码字号",
    "notify" to "通知 提醒 中枢 后台 审批 完成提醒 团队提醒 铃 震动 锁屏",
    "voice" to "语音 朗读 输入 转写 麦克风 asr 识别 离线 引擎 tts",
    "auto" to "自动化 定时任务 定时 计划 日程 schedule 闹钟 每日简报 简报 场景规则 规则 推送",
    "tool-ui" to "界面操作 无障碍 读屏 点控件 打字 虚拟屏 终端 工具与能力",
    "tool-script" to "脚本库 脚本 重放 点击流程 工具与能力",
    "tool-team" to "多 agent 团队 git 子 agent 派遣 分支 合并 工具与能力",
    "tool-mcp" to "mcp 外部工具 远程工具 服务 插件 工具与能力",
    "tool-all" to "全部工具清单 工具清单 风险等级 工具与能力",
    "tool-character" to "角色 角色卡 人设 世界书 剧情 工具与能力",
    "tool-skill" to "技能 记忆 skill 长期记忆 工具与能力",
    "tool-file" to "文件管理 文件 分类 存储占用 图片 视频 音频 压缩包 安装包 文档 清理 工作区 rootfs 浏览 工具与能力",
    "tool-fs" to "改动回滚 回滚 检查点 恢复 撤销 工具与能力",
    "env" to "linux 工具环境 构建 环境 jdk gradle sdk proot rootfs apt 换源 安装",
    "perm" to "权限 无障碍 悬浮胶囊 悬浮 胶囊 自动回到对话页 日历 定位 通知权限 存储 所有文件 电池优化 后台运行",
    "backup" to "备份 导出 导入 恢复 迁移 还原",
    "media" to "生图 生视频 图片 视频 图像 绘图 画图 image video",
    "diag" to "运行与诊断 诊断 评测 日志 排查 报告 调试 导出日志 设备 内存 电量 存储 垃圾清理 清理 缓存",
    "about" to "关于 版本 更新 作者 发布 公告 检查更新 更新日志",
)

/**
 * 权限快照刷新挂载点：一级列表与二级页各挂一份（同一时刻只有一个组合活着）。
 * host 化后 DisposableEffect 不能留在已销毁的页面组合里靠运气，
 * 否则从系统设置页回来权限状态不刷新。
 */
@Composable
private fun SettingsHostEffects(app: AppState) {
    val host = app.settingsHost
    val ctx = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_RESUME) host.perms = Perms.snapshot(ctx)
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }
}

/** 管理中心页面骨架：伪玻璃顶栏浮在滚动内容上（与能力页同款），一级/二级共用。 */
@Composable
private fun SettingsPageScaffold(
    app: AppState,
    title: String,
    subtitle: String,
    subtitleColor: Color = TextDim,
    scroll: androidx.compose.foundation.ScrollState,
    onBack: (() -> Unit)?,
    // 吸顶条（主题页小预览）：浮在顶栏正下方常驻，滚动内容从它下面过；
    // 高度实测后计入滚动区顶部留白，不遮首组内容。
    pinned: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Box(Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        var headerPx by remember { mutableStateOf(with(density) { 84.dp.roundToPx() }) }
        var pinnedPx by remember { mutableStateOf(with(density) { 71.dp.roundToPx() }) }
        JHeader(
            title = title,
            subtitle = subtitle,
            subtitleColor = subtitleColor,
            titleSize = 24.sp,
            titleWeight = FontWeight.Normal,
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
        if (pinned != null) {
            Box(
                Modifier
                    .align(Alignment.TopStart)
                    .fillMaxWidth()
                    .zIndex(1f)
                    .padding(top = with(density) { headerPx.toDp() }),
            ) {
                // 内层单独量高：量到的只是吸顶条本身，不含顶栏偏移
                Box(
                    Modifier.fillMaxWidth().background(Bg)
                        // 量高在 padding 之前：含底部 8dp 带，呼吸位口径一致；
                        // clickable 吞点按，免得盲点被不透明条盖住的控件
                        .onSizeChanged { pinnedPx = it.height }
                        .clickable(
                            interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                            indication = null,
                        ) {}
                        .padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                ) { pinned() }
            }
        }
        Column(
            // 顶部留白 = 实测栏高 + 吸顶条高 + 呼吸位，与能力页同一口径
            Modifier.fillMaxSize().verticalScroll(scroll).padding(
                PaddingValues(
                    start = 16.dp, end = 16.dp,
                    top = with(density) { (headerPx + if (pinned != null) pinnedPx else 0).toDp() } + 10.dp,
                    bottom = 24.dp,
                )
            ),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            content = content,
        )
    }
}

/** 管理中心一级列表：23 项分组卡，点进二级页（工具类直达其页面），搜索过滤行。 */
@Composable
fun SettingsScreen(
    app: AppState,
    /** 工具类入口（tool-* id）：由 App 映射到 ToolsSection / Sub 页。 */
    onOpenTool: (String) -> Unit = {},
    onOpenSection: (String) -> Unit = {},
    onBack: (() -> Unit)? = null,
) {
    val host = app.settingsHost
    val p = app.prefs
    SettingsHostEffects(app)
    // 工具徽标数据刷新（原工具页进页时做的事，现在一级就要显示）
    LaunchedEffect(Unit) {
        app.refreshA11y()
        app.toolsHost.reloadSkills(app)
    }
    val rows = settingsRows(app, host)
    val settingsQ = host.settingsQuery.trim().lowercase()
    val matchedIds = if (settingsQ.isEmpty()) emptyList()
        else settingsSearchIndex.filter { it.second.lowercase().contains(settingsQ) }.map { it.first }

    SettingsPageScaffold(
        app = app,
        title = "管理中心",
        subtitle = when {
            host.cfgCount == 0 -> "还没有可用模型，先在下方「模型」里添加"
            else -> "${host.cfgCount} 个模型可用 · ${host.mcpOn} 个 MCP · 当前 ${p.activeProfile.name}"
        },
        subtitleColor = if (host.cfgCount == 0) Warn else TextDim,
        scroll = app.settingsScroll,
        onBack = onBack,
    ) {
        JSearchField(
            value = host.settingsQuery,
            onChange = { v -> host.settingsQuery = v },
            placeholder = "搜索设置与工具：模型、权限、脚本…",
        )
        if (host.settingsQuery.isNotBlank()) {
            JHint(
                if (matchedIds.isEmpty()) "没有匹配「${host.settingsQuery.trim()}」的设置，试试「字号」「权限」「模型」「备份」"
                else "在全部设置中搜索「${host.settingsQuery.trim()}」，命中 ${matchedIds.size} 个分区。"
            )
        }
        val byId = rows.associateBy { it.id }
        settingsGroups.forEach { (groupTitle, ids) ->
            val groupRows = ids.mapNotNull { byId[it] }
                .filter { settingsQ.isEmpty() || matchedIds.contains(it.id) }
            if (groupRows.isNotEmpty()) {
                Spacer(Modifier.height(14.dp))
                JGroupCard(groupTitle) {
                    groupRows.forEachIndexed { i, row ->
                        JEntryRow(
                            icon = row.icon, title = row.title, summary = row.summary,
                            tint = row.tint, warn = row.warn,
                            badge = when {
                                row.warn -> ({ JStatusChip("待处理", JChipKind.Warn) })
                                row.badge != null -> ({ JStatusChip(row.badge, row.badgeKind) })
                                else -> null
                            },
                            showDivider = i < groupRows.lastIndex,
                        ) { if (row.id.startsWith("tool-")) onOpenTool(row.id) else onOpenSection(row.id) }
                    }
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
            JHint("以上设置改完立即生效并自动保存，无需点保存。")
        }
    }
}

/** 管理中心二级页：顶栏标题+摘要，页内渲染对应 Section（行头隐藏，只留内容）。 */
@Composable
fun SettingsSectionPage(
    app: AppState,
    sectionId: String,
    onOpenEditor: (String, String) -> Unit = { _, _ -> },
    onBack: (() -> Unit)? = null,
) {
    val host = app.settingsHost
    SettingsHostEffects(app)
    val meta = settingsRows(app, host).firstOrNull { it.id == sectionId }

    SettingsPageScaffold(
        app = app,
        title = meta?.title ?: "设置",
        subtitle = meta?.summary ?: "",
        scroll = host.sectionScroll(sectionId),
        // 模型厂商详情里顶栏返回先回厂商列表，与系统返回/页内返回一致
        onBack = if (sectionId == "model" && host.modelVendorKey != null) {
            { host.modelVendorKey = null }
        } else onBack,
        // 主题页预览吸顶常驻：原来一张大卡夹在预设与设置之间占位，
        // 滚到滑块处又看不见了；改紧凑条吸顶，改哪项都即时可见。
        pinned = if (sectionId == "theme") ({ ThemePreviewStrip(app) }) else null,
    ) {
        androidx.compose.runtime.CompositionLocalProvider(
            LocalOpenEditor provides onOpenEditor,
        ) {
            when (sectionId) {
                "model" -> ModelSettingsSection(app = app, profiles = host.profiles, activeIdState = host.activeIdState, editModelState = host.editModelState, testResultState = host.testResultState, thinkLvlState = host.thinkLvlState)
                "agent" -> AgentSettingsSection(app = app, profiles = host.profiles, persist = { host.persist() }, rootDefaultState = host.rootDefaultState, allowLocalNetState = host.allowLocalNetState, unrestrictedState = host.unrestrictedState, prootState = host.prootState, autoLevelState = host.autoLevelState, stepModeState = host.stepModeState, maxIterState = host.maxIterState, compactState = host.compactState, shellToState = host.shellToState, superviseOnState = host.superviseOnState, stuckLimitState = host.stuckLimitState, noProgLimitState = host.noProgLimitState, buildFailLimitState = host.buildFailLimitState, ctxWarnPctState = host.ctxWarnPctState, superviseExpertOnState = host.superviseExpertOnState, expertProfileIdState = host.expertProfileIdState)
                "prompts" -> PromptsSettingsSection(app = app, promptListState = host.promptListState, editPromptState = host.editPromptState)
                "quick" -> QuickSettingsSection(app = app, quickListState = host.quickListState, editQuickState = host.editQuickState)
                "theme" -> ThemeSection(app)
                "notify" -> NotifySettingsSection(app = app, notifyFirstState = host.notifyFirstState, notifyNeedsYouState = host.notifyNeedsYouState, notifyDoneState = host.notifyDoneState, notifyTeamState = host.notifyTeamState)
                "voice" -> VoiceSettingsSection(app = app, profiles = host.profiles, voiceAutoSpeakState = host.voiceAutoSpeakState, voiceAsrEngineState = host.voiceAsrEngineState, voiceAsrProfileIdState = host.voiceAsrProfileIdState, voiceAsrModelState = host.voiceAsrModelState, voiceLangState = host.voiceLangState)
                "auto" -> AutoSettingsSection(app = app, schedListState = host.schedListState, editSchedState = host.editSchedState, logSchedIdState = host.logSchedIdState, runningIdState = host.runningIdState, allowListState = host.allowListState, uiHandler = host.uiHandler)
                "env" -> BuildEnvSection(app = app)
                "perm" -> PermSettingsSection(app = app, a11yScope = host.scope, persist = { host.persist() }, permsState = host.permsState, rootOkState = host.rootOkState, busyKeyState = host.busyKeyState, permMsgState = host.permMsgState, autoHealState = host.autoHealState, capsuleOnState = host.capsuleOnState, autoReturnState = host.autoReturnState)
                "backup" -> BackupSettingsSection(
                    app = app, backupMsg = host.backupMsg,
                    onExport = { host.launchExport?.invoke() },
                    onImport = { host.launchImport?.invoke() },
                )
                "media" -> MediaSection(app)
                "diag" -> DiagSettingsSection(app = app)
                "about" -> AboutSettingsCard(verName = host.verName, verCode = host.verCode, showChangelogState = host.showChangelogState, prefs = app.prefs)
                else -> JCard { JHint("未知分区：$sectionId") }
            }
        }
    }
    // 编辑入口已改三级页（批 2）；只剩更新公告这类告知弹窗挂在二级页之上。
    SettingsChangelogDialog(app)
}

/** 更新公告弹窗（告知类，保留弹窗）：手动查看入口，状态在 host。 */
@Composable
private fun SettingsChangelogDialog(app: AppState) {
    val host = app.settingsHost
    val ctx = LocalContext.current
    // 本次构建的自动公告（构建期生成 assets/changelog.txt）。和根级自动弹窗读同一份，
    // 免得「自动弹的是这版，手动点开却是上一版」。
    val autoNote = rememberAutoNote()
    if (host.showChangelog) {
        // 和根级自动弹窗读同一份：优先构建期生成的本次公告，其次手写 releases
        val note = autoNote ?: Changelog.forVersion(host.verName) ?: Changelog.latest()
        ChangelogDialog(
            note = note,
            onDismiss = { host.showChangelog = false },
            onOpenRepo = { openUrl(ctx, AppMeta.RELEASES_URL) },
        )
    }
}

/**
 * 编辑页骨架（批 2 建、批 4 工具页五页共用）：顶栏 + 滚动表单 + 页底固定按钮栏。
 *
 * 与弹窗时代的差别：整页表单误触返回丢草稿的代价比弹窗大，
 * 所以 dirty 时顶栏返回 / 系统返回 / 取消都先弹「放弃修改」确认；
 * 不 dirty 时直接弹栈。按钮栏固定页底（长表单键盘顶起时保存键常驻），
 * 按钮在 RowScope 里用 weight 等宽（沿用三按钮等宽规则）。
 */
@Composable
internal fun EditorPageScaffold(
    app: AppState,
    title: String,
    subtitle: String = "",
    dirty: Boolean,
    onBack: () -> Unit,
    bottomBar: @Composable RowScope.(requestBack: () -> Unit) -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    var showDiscardConfirm by remember { mutableStateOf(false) }
    val requestBack: () -> Unit = { if (dirty) showDiscardConfirm = true else onBack() }
    // 系统返回同样先确认；本 BackHandler 在 App 根级之后组合，dirty 时优先命中，
    // 不 dirty 时不启用，落回根级弹栈（右缘/抽屉/键盘优先级不变）。
    BackHandler(enabled = dirty) { showDiscardConfirm = true }
    if (showDiscardConfirm) {
        JAlertDialog(
            onDismissRequest = { showDiscardConfirm = false },
            containerColor = Card,
            shape = CardShape,
            title = { Text("放弃修改？", color = TextMain, fontSize = 18.sp, fontWeight = FontWeight.Normal) },
            text = { Text("还没保存，返回后这次改动会丢掉。", color = TextSub, fontSize = 13.sp) },
            confirmButton = {
                JDialogTextButton(onClick = { showDiscardConfirm = false; onBack() }) {
                    Text("放弃", color = Danger, fontSize = 13.sp)
                }
            },
            dismissButton = {
                JDialogTextButton(onClick = { showDiscardConfirm = false }) {
                    Text("继续编辑", color = AccentDeep, fontSize = 13.sp)
                }
            },
        )
    }
    Box(Modifier.fillMaxSize().background(Bg)) {
        val density = LocalDensity.current
        var headerPx by remember { mutableStateOf(with(density) { 84.dp.roundToPx() }) }
        var barPx by remember { mutableStateOf(with(density) { 76.dp.roundToPx() }) }
        JHeader(
            title = title,
            subtitle = subtitle.ifBlank { null },
            titleSize = 24.sp,
            titleWeight = FontWeight.Normal,
            titleEllipsize = true,
            titleColor = TextMain,
            leading = { JIconButton(Icons.Outlined.ArrowBack, "返回") { requestBack() } },
            barAlpha = dev.jishu.agent.core.headerBarAlpha(app.glassCfg.top, app.glassCfg.alpha),
            fadeBottom = app.glassCfg.top,
            modifier = Modifier
                .align(Alignment.TopStart)
                .zIndex(1f)
                .onSizeChanged { headerPx = it.height },
        )
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(
                PaddingValues(
                    start = 16.dp, end = 16.dp,
                    top = with(density) { headerPx.toDp() } + 10.dp,
                    bottom = with(density) { barPx.toDp() } + 16.dp,
                )
            ),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            content = content,
        )
        Row(
            Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .background(Bg)
                .onSizeChanged { barPx = it.height }
                .padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            bottomBar(requestBack)
        }
    }
}

/**
 * 编辑页分发（批 2 管理中心六页 + 批 4 工具页五页）：
 * kind=model/quick/schedule/scheduleLog/rule/promptItem/promptLayer/mcp/skillView/skillNew/teamDispatch/memory。
 *
 * origin 优先取 host.editX（入口点按时写入，含新建的默认对象），
 * 找不到再按 targetId 查列表（进程重建/直达时兜底）；两者都没有按新建处理。
 * 保存/删除逻辑与弹窗时代 SettingsDialogs 逐项一致，只是收尾多一步弹栈。
 */
@Composable
fun EditorPage(app: AppState, kind: String, targetId: String, onBack: () -> Unit) {
    val host = app.settingsHost
    val p = app.prefs
    when (kind) {
        "model" -> {
            val origin = host.editModel?.takeIf { it.id == targetId }
                ?: host.profiles.firstOrNull { it.id == targetId }
                ?: ModelProfile(id = targetId.ifBlank { ModelProfile().id })
            ModelEditorPage(
                app = app,
                initial = origin,
                isNew = host.profiles.none { it.id == origin.id },
                onSave = { edited ->
                    p.upsertProfile(edited)
                    if (p.activeProfileId.isBlank()) p.selectProfile(edited.id)
                    host.reloadModels()
                    host.testResult = ""
                    host.editModel = null
                    onBack()
                },
                onDelete = if (host.profiles.any { it.id == origin.id }) {
                    {
                        p.deleteProfile(origin.id)
                        // 档案没了，指向它的会话绑定就是悬空 id：引擎会静默回落全局，
                        // 列表页却还显示一个不存在的模型名。这里一并清成「跟随全局」。
                        app.clearProfileBindings(origin.id)
                        host.reloadModels()
                        host.editModel = null
                        onBack()
                    }
                } else null,
                onFetchModels = { b, k -> app.fetchModels(b, k) },
                onBack = { host.editModel = null; onBack() },
            )
        }
        "quick" -> {
            val origin = host.editQuick?.takeIf { it.id == targetId }
                ?: host.quickList.firstOrNull { it.id == targetId }
                ?: QuickCommand(id = targetId.ifBlank { QuickCommand().id }, label = "", content = "")
            QuickEditorPage(
                app = app,
                initial = origin,
                isNew = host.quickList.none { it.id == origin.id },
                onSave = { edited ->
                    p.upsertQuickCommand(edited)
                    host.quickList = p.quickCommands
                    host.editQuick = null
                    onBack()
                },
                onDelete = if (host.quickList.any { it.id == origin.id }) {
                    {
                        p.deleteQuickCommand(origin.id)
                        host.quickList = p.quickCommands
                        host.editQuick = null
                        onBack()
                    }
                } else null,
                onBack = { host.editQuick = null; onBack() },
            )
        }
        "schedule" -> {
            val origin = host.editSched.takeIf { it.id == targetId && it.id != EMPTY_ID }
                ?: host.schedList.firstOrNull { it.id == targetId }
                ?: Schedule(id = targetId.ifBlank { Schedule().id })
            ScheduleEditorPage(
                app = app,
                initial = origin,
                isNew = host.schedList.none { it.id == origin.id },
                onSave = { edited ->
                    p.upsertSchedule(edited)
                    host.schedList = p.schedules
                    if (edited.enabled && edited.command.isNotBlank()) Scheduler.apply(app.ctx, edited)
                    else Scheduler.cancel(app.ctx, edited.id)
                    host.editSched = Schedule().copy(id = EMPTY_ID)
                    onBack()
                },
                onDelete = if (host.schedList.any { it.id == origin.id }) {
                    {
                        p.deleteSchedule(origin.id)
                        Scheduler.cancel(app.ctx, origin.id)
                        host.schedList = p.schedules
                        host.editSched = Schedule().copy(id = EMPTY_ID)
                        onBack()
                    }
                } else null,
                onBack = { host.editSched = Schedule().copy(id = EMPTY_ID); onBack() },
            )
        }
        "scheduleLog" -> {
            val target = host.schedList.firstOrNull { it.id == targetId }
            if (target != null) {
                ScheduleLogPage(
                    app = app,
                    s = target,
                    onCleared = { host.schedList = p.schedules },
                    onBack = { host.logSchedId = ""; onBack() },
                )
            } else {
                EditorPageScaffold(
                    app = app, title = "运行日志", dirty = false, onBack = onBack,
                    bottomBar = { JButton("关闭", modifier = Modifier.weight(1f), small = true) { onBack() } },
                ) { JHint("这个定时任务已经不在了。") }
            }
        }
        "rule" -> {
            val origin = host.editRule?.takeIf { it.id == targetId }
                ?: p.autoRules.firstOrNull { it.id == targetId }
                ?: dev.jishu.agent.core.AutoRule(id = targetId.ifBlank { dev.jishu.agent.core.AutoRule().id })
            RuleEditorPage(
                app = app,
                initial = origin,
                isNew = p.autoRules.none { it.id == origin.id },
                onSave = { edited ->
                    // 按 id 重读最新记录合并：编辑停留期间规则可能被触发更新 lastRun
                    // （冷却占位）或被开关改 enabled，整份旧快照覆盖会把它们回滚。
                    // 编辑页不改 enabled/root/lastRun，这三项以最新记录为准。
                    val latest = p.autoRules.firstOrNull { it.id == edited.id }
                    val merged = if (latest == null) edited else edited.copy(
                        enabled = latest.enabled, root = latest.root, lastRun = latest.lastRun,
                    )
                    p.upsertRule(merged)
                    dev.jishu.agent.runtime.RuleEngine.apply(app.ctx, merged)
                    // 不清 editRule：退出动画期间 origin 回落查 prefs 会让标题/删除按钮闪变；
                    // 入口点按必覆写，留旧快照无副作用
                    onBack()
                },
                onDelete = if (p.autoRules.any { it.id == origin.id }) {
                    {
                        p.deleteRule(origin.id)
                        dev.jishu.agent.runtime.RuleEngine.cancel(app.ctx, origin.id)
                        onBack()
                    }
                } else null,
                onBack = onBack,
            )
        }
        "promptItem" -> {
            val origin = host.editPrompt?.takeIf { it.id == targetId }
                ?: host.promptList.firstOrNull { it.id == targetId }
                ?: PromptItem(id = targetId.ifBlank { PromptItem().id }, name = "", content = "")
            PromptItemEditorPage(
                app = app,
                initial = origin,
                isNew = host.promptList.none { it.id == origin.id },
                onSave = { saved ->
                    val next = if (host.promptList.any { it.id == saved.id }) {
                        host.promptList.map { if (it.id == saved.id) saved else it }
                    } else host.promptList + saved
                    host.promptList = next
                    p.setPromptItems(next)
                    host.editPrompt = null
                    onBack()
                },
                onBack = { host.editPrompt = null; onBack() },
            )
        }
        "promptLayer" -> PromptLayerEditorPage(app = app, name = targetId, onBack = onBack)
        // 批 4：工具与能力五页。origin 口径同批 2（入口先写 host.editMcp 再压页，
        // 查不到按 targetId 查列表兜底，都没有按新建）。
        "mcp" -> {
            val toolsHost = app.toolsHost
            val origin = toolsHost.editMcp?.takeIf { it.id == targetId }
                ?: p.mcpServers.firstOrNull { it.id == targetId }
                ?: McpServerConfig(id = targetId.ifBlank { McpServerConfig().id })
            McpEditorPage(
                app = app,
                initial = origin,
                isNew = p.mcpServers.none { it.id == origin.id },
                onSave = { edited ->
                    p.upsertMcp(edited)
                    app.mcp.invalidate(edited.id)
                    app.refreshMcp()
                    toolsHost.editMcp = null
                    onBack()
                },
                onDelete = if (p.mcpServers.any { it.id == origin.id }) {
                    {
                        p.deleteMcp(origin.id)
                        app.mcp.invalidate(origin.id)
                        app.refreshMcp()
                        toolsHost.editMcp = null
                        onBack()
                    }
                } else null,
                onBack = { toolsHost.editMcp = null; onBack() },
            )
        }
        "skillView" -> SkillViewPage(app = app, name = targetId, onBack = onBack)
        "skillNew" -> SkillNewPage(app = app, onBack = onBack)
        "teamDispatch" -> TeamDispatchPage(app = app, onBack = onBack)
        "memory" -> MemoryManagerPage(app = app, onBack = onBack)
        else -> EditorPageScaffold(
            app = app, title = "编辑", dirty = false, onBack = onBack,
            bottomBar = { JButton("关闭", modifier = Modifier.weight(1f), small = true) { onBack() } },
        ) { JHint("未知编辑页：$kind") }
    }
}

/**
 * 设置分区「model」：厂商列表 → 厂商详情两层。
 * 点进模型先看各家厂商（已配置置顶），点厂商才进详细设置：
 * 该厂商的档案（切换/编辑/添加）、登录卡（ChatGPT/OpenRouter）、注册入口。
 * 思考等级是全局项，留在厂商列表页底部。
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun ModelSettingsSection(
    app: AppState,
    profiles: List<ModelProfile>,
    activeIdState: MutableState<String>,
    editModelState: MutableState<ModelProfile?>,
    testResultState: MutableState<String>,
    thinkLvlState: MutableState<String>,
) {
    val p = app.prefs
    var activeId by activeIdState
    var editModel by editModelState
    var testResult by testResultState
    var thinkLvl by thinkLvlState
    val openEditor = LocalOpenEditor.current
    // 当前打开的厂商 key：null=厂商列表；"chatgpt"/"custom"/预设 label=详情
    var vendorKey by app.settingsHost.modelVendorKeyState
    BackHandler(enabled = vendorKey != null) { vendorKey = null }
    // 列表/详情共用 sectionScroll：进详情先存列表偏移再回顶，
    // 返回恢复到打开的那家厂商位置，不再跳回列表顶部
    val modelScroll = app.settingsHost.sectionScroll("model")
    var prevVendorKey by remember { mutableStateOf(vendorKey) }
    LaunchedEffect(vendorKey) {
        val prev = prevVendorKey
        prevVendorKey = vendorKey
        when {
            prev == null && vendorKey != null -> modelScroll.scrollTo(0)
            prev != null && vendorKey == null ->
                modelScroll.scrollTo(app.settingsHost.modelListScroll)
        }
    }

    // 档案归属厂商：预设地址精确匹配；OpenRouter 登录档案可能是 /api 写法，单独认
    fun profileVendor(prof: ModelProfile): String =
        if (prof.isChatGpt) "chatgpt"
        else Endpoints.presetForProfile(prof.baseUrl)?.label ?: "custom"

    fun vendorProfiles(key: String): List<ModelProfile> =
        profiles.filter { profileVendor(it) == key }

    @Composable
    fun ProfileRows(list: List<ModelProfile>) {
        list.forEach { prof ->
            val selected = prof.id == activeId
            Column(Modifier.fillMaxWidth()) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(ChipShape)
                        .background(if (selected) AccentSoft else Color.Transparent)
                        .clickable {
                            p.selectProfile(prof.id)
                            activeId = prof.id
                            testResult = ""
                        }
                        .padding(horizontal = 4.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ProfileVendorIcon(prof.name, prof.baseUrl, prof.isChatGpt)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                prof.name,
                                color = TextMain,
                                fontSize = 16.sp,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            if (selected) {
                                Spacer(Modifier.width(6.dp))
                                JStatusChip("当前", JChipKind.Ok)
                            }
                            if (prof.vision) {
                                Spacer(Modifier.width(6.dp))
                                JStatusChip("图片", JChipKind.Neutral)
                            }
                            if (prof.isChatGpt) {
                                Spacer(Modifier.width(6.dp))
                                JStatusChip("ChatGPT 订阅", JChipKind.Neutral)
                            } else if (prof.apiKey.isBlank()) {
                                Spacer(Modifier.width(6.dp))
                                JStatusChip("缺密钥", JChipKind.Danger)
                            }
                        }
                        Text(
                            "${prof.model.ifBlank { "未填模型" }} · ${hostOf(prof.baseUrl)}",
                            color = TextDim,
                            fontSize = 12.5.sp,
                            lineHeight = 17.sp,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.padding(top = 3.dp),
                        )
                        val extra = prof.models.count { it.isNotBlank() && it != prof.model }
                        if (extra > 0) {
                            Text(
                                "另有 $extra 个模型可在对话页切换",
                                color = TextDim,
                                fontSize = 12.5.sp,
                                lineHeight = 17.sp,
                                modifier = Modifier.padding(top = 1.dp),
                            )
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    JButton("编辑", kind = JBtn.Ghost, small = true) {
                        editModel = prof; openEditor("model", prof.id)
                    }
                }
                JDivider(Modifier.padding(start = 4.dp))
            }
        }
    }

    // 主流厂商行（参考 AiCode 供应商列表）：每家一张独立圆角卡，
    // 左原版 logo，中名称 + 标签 pill，右状态 + 箭头；整卡可点进详情。
    @Composable
    fun VendorRow(
        key: String,
        label: String,
        summary: String,
        preset: Endpoints.VendorPreset?,
    ) {
        val mine = vendorProfiles(key)
        val hasCurrent = mine.any { it.id == activeId }
        JCard(pad = 14.dp, onClick = {
            // 点按当刻存列表偏移：等详情组合完再存，短内容已把偏移钳小
            app.settingsHost.modelListScroll = modelScroll.value
            vendorKey = key
        }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                when {
                    key == "chatgpt" -> ProfileVendorIcon("ChatGPT", "", true)
                    preset != null -> VendorIcon(preset)
                    else -> ProfileVendorIcon("自定义", "", false)
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        label, color = TextMain, fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold, lineHeight = 21.sp,
                    )
                    val tags = summary.split(" · ").filter { it.isNotBlank() }
                    if (tags.isNotEmpty()) {
                        androidx.compose.foundation.layout.FlowRow(
                            Modifier.fillMaxWidth().padding(top = 5.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            tags.forEach { tag -> JStatusChip(tag, JChipKind.Neutral) }
                        }
                    }
                }
                Spacer(Modifier.width(8.dp))
                if (hasCurrent) {
                    JStatusChip("当前", JChipKind.Ok)
                    Spacer(Modifier.width(4.dp))
                } else if (mine.isNotEmpty()) {
                    JStatusChip("已配置 ${mine.size}", JChipKind.Neutral)
                    Spacer(Modifier.width(4.dp))
                }
                JChevron()
            }
        }
    }


    // —— 可用模型多选 ——
    // 一家厂商常有几十上百个模型（OpenRouter 上百），全塞进对话切换列表没法用。
    // 拉回来的全量清单只当「货架」，用户开关挑几个启用，启用的写进档案 models
    // （对话页/团队页的可用列表读的就是它）；停用即移出。当前模型必选锁定，
    // 想停用先把当前模型切到别的。开关即时落盘，不用再点保存。
    val catalogByProfile = remember { mutableStateOf<Map<String, List<String>>>(emptyMap()) }
    val catalogErr = remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    val catalogBusy = remember { mutableStateOf<Set<String>>(emptySet()) }
    val catalogQuery = remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    val modelScope = rememberCoroutineScope()

    @Composable
    fun EnabledModelsCard(prof: ModelProfile) {
        val enabled = (listOf(prof.model) + prof.models).filter { it.isNotBlank() }.distinct()
        val catalog = catalogByProfile.value[prof.id]
        val busy = prof.id in catalogBusy.value
        val query = catalogQuery.value[prof.id] ?: ""
        fun toggle(id: String, on: Boolean) {
            // 按 id 重读最新档案再改：登录换 Key 等并发写期间，旧快照整份
            // copy 回去会把新 Key/地址回滚。启用集合也基于重读值算。
            val latest = p.profiles.firstOrNull { it.id == prof.id } ?: return
            if (id == latest.model) return // 当前模型必选
            val cur = (listOf(latest.model) + latest.models).filter { it.isNotBlank() }.distinct()
            val next = if (on) (cur + id).distinct() else cur - id
            // 当前模型为空（OpenRouter 新登录）时，启用的第一个自动当当前，
            // 否则用户挑完模型还是发不了对话。
            val newModel = if (latest.model.isBlank() && on) id else latest.model
            p.upsertProfile(latest.copy(model = newModel, models = next))
            app.settingsHost.reloadModels()
        }
        fun keepOnlyCurrent() {
            val latest = p.profiles.firstOrNull { it.id == prof.id } ?: return
            p.upsertProfile(latest.copy(models = listOf(latest.model).filter { it.isNotBlank() }))
            app.settingsHost.reloadModels()
        }
        JCard {
            JCardTitle("可用模型 · ${prof.name}") {
                JButton(
                    if (busy) "拉取中…" else if (catalog == null) "拉取模型清单" else "重新拉取",
                    kind = JBtn.Secondary, small = true, enabled = !busy,
                ) {
                    catalogBusy.value = catalogBusy.value + prof.id
                    catalogErr.value = catalogErr.value - prof.id
                    modelScope.launch {
                        val r = if (prof.isChatGpt) {
                            dev.jishu.agent.llm.OpenAiClient(p)
                                .fetchChatGptModels(prof.chatGptAccountId)
                                .map { list -> list.map { it.first } }
                        } else {
                            app.fetchModels(prof.baseUrl, prof.apiKey)
                        }
                        catalogBusy.value = catalogBusy.value - prof.id
                        r.onSuccess { list ->
                            if (list.isEmpty()) {
                                catalogErr.value = catalogErr.value +
                                    (prof.id to "端点没返回模型，检查地址或该 Key 的模型权限。")
                            } else {
                                // 已启用的排前面，找起来快；其余保持端点顺序
                                catalogByProfile.value = catalogByProfile.value +
                                    (prof.id to (enabled.filter { it in list } + list.filter { it !in enabled }))
                            }
                        }.onFailure {
                            catalogErr.value = catalogErr.value +
                                (prof.id to (it.message ?: "拉取失败"))
                        }
                    }
                }
            }
            JHint(
                "已启用 ${enabled.size} 个，进对话页的模型切换列表。" +
                    if (catalog == null) "点「拉取模型清单」从厂商端点拿全量模型，再开关挑选要用的几个。"
                    else "清单共 ${catalog.size} 个，打开开关的才会出现在可用列表里。"
            )
            if (enabled.size > 1) {
                // 旧版本整份清单写进 models 的存量档案，一键收敛到只留当前，
                // 不用逐个关上百个开关
                JButton("只留当前模型", kind = JBtn.Ghost, small = true) { keepOnlyCurrent() }
            }
            catalogErr.value[prof.id]?.let { JHint(it) }
            if (catalog != null) {
                if (catalog.size > 8) {
                    JField("搜索模型", query, { q ->
                        catalogQuery.value = catalogQuery.value + (prof.id to q)
                    }, "输入关键字过滤")
                }
                // 已启用但不在清单里的（厂商下线/改名/旧数据遗留）也亮出来可停用，
                // 否则计入已启用数和对话列表却无处关闭
                val orphans = enabled.filter { it !in catalog }
                val all = orphans + catalog
                val shown = if (query.isBlank()) all
                    else all.filter { it.contains(query.trim(), ignoreCase = true) }
                if (shown.isEmpty()) {
                    JHint("没有匹配「$query」的模型。")
                } else {
                    Column(
                        Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
                    ) {
                        shown.forEach { id ->
                            val on = id in enabled
                            Row(
                                Modifier.fillMaxWidth().clip(ChipShape)
                                    .clickable { toggle(id, !on) }
                                    .padding(horizontal = 4.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    id, color = TextMain, fontSize = 14.5.sp, lineHeight = 19.sp,
                                    fontFamily = FontFamily.Monospace,
                                    modifier = Modifier.weight(1f),
                                )
                                if (id == prof.model) {
                                    JStatusChip("当前", JChipKind.Ok)
                                    Spacer(Modifier.width(6.dp))
                                } else if (id !in catalog) {
                                    JStatusChip("不在清单", JChipKind.Neutral)
                                    Spacer(Modifier.width(6.dp))
                                }
                                JSwitch(checked = on, onCheckedChange = { toggle(id, it) })
                            }
                        }
                    }
                }
            } else if (enabled.isNotEmpty()) {
                // 没拉清单时先把已启用的亮出来，用户知道现在可用的是哪几个
                enabled.forEach { id ->
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            id, color = TextMain, fontSize = 14.5.sp, lineHeight = 19.sp,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.weight(1f),
                        )
                        if (id == prof.model) JStatusChip("当前", JChipKind.Ok)
                    }
                }
            }
        }
    }

    SettingsSectionContent {
        val key = vendorKey
        if (key == null) {
            // —— 厂商列表 ——
            val configuredPresets = Endpoints.PRESETS.filter { vendorProfiles(it.label).isNotEmpty() }
            val otherPresets = Endpoints.PRESETS.filter { vendorProfiles(it.label).isEmpty() }
            val hasChatGpt = vendorProfiles("chatgpt").isNotEmpty()
            val hasCustom = vendorProfiles("custom").isNotEmpty()
            if (hasChatGpt || configuredPresets.isNotEmpty() || hasCustom) {
                JGroupLabel("已配置")
                if (hasChatGpt) {
                    VendorRow("chatgpt", "ChatGPT 订阅", "Plus/Pro 套餐额度 · 官方登录", null)
                }
                configuredPresets.forEach { preset ->
                    VendorRow(
                        preset.label, preset.label,
                        preset.tags.joinToString(" · ").ifBlank { hostOf(preset.baseUrl) },
                        preset,
                    )
                }
                if (hasCustom) {
                    VendorRow("custom", "自定义端点", "中转 / 自建 / 未识别的地址", null)
                }
            }
            JGroupLabel("全部厂商")
            JHint("点一家厂商进去添加和设置；已配置的在上面。")
            if (!hasChatGpt) {
                VendorRow("chatgpt", "ChatGPT 订阅", "Plus/Pro 套餐额度 · 官方登录", null)
            }
            otherPresets.forEach { preset ->
                VendorRow(
                    preset.label, preset.label,
                    preset.tags.joinToString(" · ").ifBlank { hostOf(preset.baseUrl) },
                    preset,
                )
            }
            if (!hasCustom) {
                VendorRow("custom", "自定义端点", "中转 / 自建 / 手填任意地址", null)
            }
        } else {
            // —— 厂商详情 ——
            val preset = Endpoints.PRESETS.firstOrNull { it.label == key }
            val mine = vendorProfiles(key)
            Row(verticalAlignment = Alignment.CenterVertically) {
                JButton("‹ 全部厂商", kind = JBtn.Ghost, small = true) { vendorKey = null }
            }
            // ChatGPT/OpenRouter 的登录卡本身就是头卡（图标/标题/说明只出现一次），
            // 不再叠一张通用厂商头卡
            if (key != "chatgpt" && preset?.label != "OpenRouter") JCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (preset != null) VendorIcon(preset, 44.dp)
                    else ProfileVendorIcon("自定义", "", false, 44.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (key == "custom") "自定义端点" else preset?.label ?: key,
                            color = TextMain, fontSize = 18.sp, fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            if (key == "custom") "手填任意 OpenAI / Anthropic 兼容地址"
                            else preset?.tags?.joinToString(" · ") ?: "",
                            color = TextDim, fontSize = 12.5.sp, lineHeight = 17.sp,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                    if (preset != null && preset.signupUrl.isNotBlank()) {
                        JButton(preset.signupLabel, kind = JBtn.Secondary, small = true) {
                            openExternalUrl(app.ctx, preset.signupUrl)
                        }
                    }
                }
                if (preset != null && preset.note.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    JHint(preset.note)
                }
            }
            if (key == "chatgpt") {
                ChatGptCard(app) {
                    app.settingsHost.reloadModels()
                    activeId = p.activeProfileId
                }
            }
            if (preset?.label == "OpenRouter") {
                OpenRouterCard(app, preset) {
                    app.settingsHost.reloadModels()
                    activeId = p.activeProfileId
                }
            }
            JCard {
                JCardTitle("我的档案") {
                    if (key != "chatgpt") {
                        JButton("+ 添加", kind = JBtn.Secondary, small = true) {
                            val fresh = if (preset != null) {
                                ModelProfile(
                                    name = preset.label,
                                    baseUrl = preset.baseUrl,
                                    apiType = preset.apiType,
                                    model = preset.model,
                                )
                            } else {
                                ModelProfile(name = "", baseUrl = "", model = "")
                            }
                            editModel = fresh
                            openEditor("model", fresh.id)
                        }
                    }
                }
                if (mine.isEmpty()) {
                    JHint(
                        if (key == "chatgpt") "还没有订阅档案，先在上面登录。"
                        else "还没有档案，点右上角「+ 添加」填 Key 和模型。"
                    )
                } else {
                    JHint("点一行切换为当前，点「编辑」改参数。")
                    Spacer(Modifier.height(2.dp))
                    ProfileRows(mine)
                }
                if (mine.any { it.id == activeId }) {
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
                            fontSize = 12.5.sp,
                            lineHeight = 17.sp,
                            modifier = Modifier.padding(start = 10.dp).weight(1f),
                        )
                    }
                    JHint("测试会真的发一次最小请求，消耗几分钱 token。ChatGPT 订阅档案改拉模型清单验证，不耗套餐额度。")
                }
            }
            mine.forEach { prof -> EnabledModelsCard(prof) }
        }
        if (vendorKey == null) {
    JGroupLabel("思考等级")
    JCard {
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
                        shape = FieldShape,
                        color = if (on) AccentSoft else CardAlt,
                        border = BorderStroke(1.dp, Color.Transparent),
                        modifier = Modifier.weight(1f).clip(FieldShape).clickable {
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
                                    on -> TextMain
                                    beyond -> TextSub.copy(alpha = 0.45f)
                                    else -> TextSub
                                },
                                fontSize = 13.sp,
                                fontWeight = if (on) FontWeight.Medium else FontWeight.Normal,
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
}

/** 设置分区「agent」：从 SettingsScreen 主函数纯移动抽出，状态仍由父级 remember 持有并以 MutableState 传入。 */
@Composable
private fun AgentSettingsSection(
    app: AppState,
    profiles: List<ModelProfile>,
    persist: () -> Unit,
    rootDefaultState: MutableState<Boolean>,
    allowLocalNetState: MutableState<Boolean>,
    unrestrictedState: MutableState<Boolean>,
    prootState: MutableState<String>,
    autoLevelState: MutableState<Int>,
    stepModeState: MutableState<Boolean>,
    maxIterState: MutableState<String>,
    compactState: MutableState<String>,
    shellToState: MutableState<String>,
    superviseOnState: MutableState<Boolean>,
    stuckLimitState: MutableState<String>,
    noProgLimitState: MutableState<String>,
    buildFailLimitState: MutableState<String>,
    ctxWarnPctState: MutableState<String>,
    superviseExpertOnState: MutableState<Boolean>,
    expertProfileIdState: MutableState<String>,
) {
    val p = app.prefs
    var rootDefault by rootDefaultState
    var allowLocalNet by allowLocalNetState
    var unrestricted by unrestrictedState
    var proot by prootState
    var autoLevel by autoLevelState
    var stepMode by stepModeState
    var maxIter by maxIterState
    var compact by compactState
    var shellTo by shellToState
    var superviseOn by superviseOnState
    var stuckLimit by stuckLimitState
    var noProgLimit by noProgLimitState
    var buildFailLimit by buildFailLimitState
    var ctxWarnPct by ctxWarnPctState
    var superviseExpertOn by superviseExpertOnState
    var expertProfileId by expertProfileIdState
    SettingsSectionContent {
    JGroupLabel("审批与轮次")
    JCard {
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
        JHint(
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
        JHint(
            "最大工具轮次：单个任务最多跑多少轮工具，范围 1-$MAX_ITERATIONS_CAP、默认 24，" +
                "编译或大规模改文件可调高，轮次越多越费 token。"
        )
        JHint(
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
                JRawLabel("专家档案")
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


/** 设置分区「prompts」：从 SettingsScreen 主函数纯移动抽出，状态仍由父级 remember 持有并以 MutableState 传入。 */
@Composable
private fun PromptsSettingsSection(
    app: AppState,
    promptListState: MutableState<List<PromptItem>>,
    editPromptState: MutableState<PromptItem?>,
) {
    val p = app.prefs
    var promptList by promptListState
    var editPrompt by editPromptState
    val openEditor = LocalOpenEditor.current
    SettingsSectionContent {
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
            JHint("还没有提示词。点右下角「添加提示词」新建一条。")
        }
        promptList.forEachIndexed { i, item ->
            if (i > 0) JDivider()
            // 上下布局：文字整行全显，操作行在下方右对齐。
            // 旧横排里开关+编辑+删除占约 200dp，正文被挤成一字几行的窄柱（真机实证）。
            Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                Text(
                    item.name.ifBlank { "未命名" },
                    color = TextMain, fontSize = 16.sp, fontWeight = FontWeight.Normal,
                )
                ExpandableDesc(
                    item.content.ifBlank { "（空）" },
                    color = TextSub,
                    fontSize = 12.5.sp,
                    lineHeight = 17.sp,
                    maxLines = Int.MAX_VALUE,
                    modifier = Modifier.padding(top = 3.dp),
                )
                Row(
                    Modifier.fillMaxWidth().padding(top = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.End,
                ) {
                    JSwitch(
                        checked = item.enabled,
                        onCheckedChange = { on ->
                            savePrompts(promptList.map { if (it.id == item.id) it.copy(enabled = on) else it })
                        },
                    )
                    Spacer(Modifier.width(6.dp))
                    JButton("编辑", kind = JBtn.Ghost, small = true) {
                        editPrompt = item; openEditor("promptItem", item.id)
                    }
                    Spacer(Modifier.width(6.dp))
                    JButton("删除", kind = JBtn.Danger, small = true) {
                        savePrompts(promptList.filter { it.id != item.id })
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            JButton("添加提示词", kind = JBtn.Secondary, small = true) {
                val fresh = PromptItem(name = "", content = "")
                editPrompt = fresh
                openEditor("promptItem", fresh.id)
            }
        }
    }
    }
}

/** 设置分区「quick」：从 SettingsScreen 主函数纯移动抽出，状态仍由父级 remember 持有并以 MutableState 传入。 */
@Composable
private fun QuickSettingsSection(
    app: AppState,
    quickListState: MutableState<List<QuickCommand>>,
    editQuickState: MutableState<QuickCommand?>,
) {
    val p = app.prefs
    var quickList by quickListState
    var editQuick by editQuickState
    val openEditor = LocalOpenEditor.current
    SettingsSectionContent {
    JCard {
        JCardTitle("对话页常用指令（${quickList.size} 条）") {
            JButton("添加", kind = JBtn.Secondary, small = true) {
                val fresh = QuickCommand(label = "", content = "")
                editQuick = fresh
                openEditor("quick", fresh.id)
            }
        }
        if (quickList.isEmpty()) {
            JHint("还没有快捷指令。添加后会显示在对话页输入框上方，点一下即填入输入框。")
        } else {
            quickList.forEachIndexed { i, q ->
                if (i > 0) JDivider()
                JListRow(
                    title = q.label.ifBlank { "未命名" },
                    subtitle = q.content.replace("\n", " "),
                    onClick = { editQuick = q; openEditor("quick", q.id) },
                    trailing = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            // 每条一个显示开关：关掉只是从快捷条隐藏，指令本身保留。
                            // 关键：不要给它 size(42x26) 这类小于最小触控尺寸的强制值——
                            // 触控区会被撑回 48dp 并盖住左边的删除按钮（看起来就是两个控件叠着）。
                            // 保持默认 52x32 布局，只用 scale 做视觉缩小。
                            JSwitch(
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

/** 设置分区「notify」：从 SettingsScreen 主函数纯移动抽出，状态仍由父级 remember 持有并以 MutableState 传入。 */
@Composable
private fun NotifySettingsSection(
    app: AppState,
    notifyFirstState: MutableState<Boolean>,
    notifyNeedsYouState: MutableState<Boolean>,
    notifyDoneState: MutableState<Boolean>,
    notifyTeamState: MutableState<Boolean>,
) {
    val p = app.prefs
    val ctx = LocalContext.current
    var notifyFirst by notifyFirstState
    var notifyNeedsYou by notifyNeedsYouState
    var notifyDone by notifyDoneState
    var notifyTeam by notifyTeamState
    SettingsSectionContent {
        JCard {
            JCardTitle("通知优先")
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
            JCardTitle("提醒类别")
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
                JStatusChip(
                    if (on) "系统通知已开启" else "系统通知未开启",
                    if (on) JChipKind.Ok else JChipKind.Danger,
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

/** 设置分区「voice」：从 SettingsScreen 主函数纯移动抽出，状态仍由父级 remember 持有并以 MutableState 传入。 */
@Composable
private fun VoiceSettingsSection(
    app: AppState,
    profiles: List<ModelProfile>,
    voiceAutoSpeakState: MutableState<Boolean>,
    voiceAsrEngineState: MutableState<String>,
    voiceAsrProfileIdState: MutableState<String>,
    voiceAsrModelState: MutableState<String>,
    voiceLangState: MutableState<String>,
) {
    val p = app.prefs
    var voiceAutoSpeak by voiceAutoSpeakState
    var voiceAsrEngine by voiceAsrEngineState
    var voiceAsrProfileId by voiceAsrProfileIdState
    var voiceAsrModel by voiceAsrModelState
    var voiceLang by voiceLangState
    SettingsSectionContent {
        JCard {
            JCardTitle("朗读")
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
            JCardTitle("语音输入引擎")
            // 四个胶囊一排等宽时每格约 74dp，「离线识别」等四字标签被 COUI Chip 省略成「离线…」；
            // 改两列两行，每格约 150dp，标签全显。
            val engines = listOf("auto" to "自动", "offline" to "离线识别", "system" to "系统识别", "api" to "API 转写")
            engines.chunked(2).forEach { rowEngines ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    rowEngines.forEach { (code, label) ->
                        val on = voiceAsrEngine == code
                        JPill(label, on, {
                            voiceAsrEngine = code
                            p.voiceAsrEngine = code
                        }, Modifier.weight(1f))
                    }
                }
            }
            JHint("自动：优先内置离线识别（中文，无需联网）；系统识别不可用时也会自动回退到离线识别；API 转写需先配置下方档案。")
            JHint("离线识别使用随包内置的中文小模型（约 72MB），首次点击麦克风时解压到本机，之后完全离线、不上传音频。")
        }
        JCard {
            JCardTitle("API 转写（OpenAI 兼容 /audio/transcriptions）")
            JHint("转写档案：优先用下面指定的，未指定则用当前激活档案（需有 baseUrl 与 Key）。")
            Row(
                Modifier.fillMaxWidth().padding(top = 4.dp)
                    .clip(ChipShape)
                    .background(if (voiceAsrProfileId.isBlank()) AccentSoft else Color.Transparent)
                    .clickable { voiceAsrProfileId = ""; p.voiceAsrProfileId = "" }
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "跟随当前激活档案",
                    color = TextMain,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Normal,
                    modifier = Modifier.weight(1f),
                )
                if (voiceAsrProfileId.isBlank()) {
                    JStatusChip("当前", JChipKind.Ok)
                }
            }
            profiles.forEach { prof ->
                val on = voiceAsrProfileId == prof.id
                val hasKey = prof.baseUrl.isNotBlank() && prof.apiKey.isNotBlank()
                Row(
                    Modifier.fillMaxWidth().padding(top = 4.dp)
                        .clip(ChipShape)
                        .background(if (on) AccentSoft else Color.Transparent)
                        .clickable { voiceAsrProfileId = prof.id; p.voiceAsrProfileId = prof.id }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            prof.name + (if (prof.id == p.activeProfileId) " · 当前激活" else ""),
                            color = TextMain,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Normal,
                        )
                        Text(
                            if (hasKey) prof.baseUrl else "未配置 baseUrl 或 Key",
                            color = if (hasKey) TextDim else Warn,
                            fontSize = 12.5.sp,
                            lineHeight = 17.sp,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.padding(top = 3.dp),
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    if (on) JStatusChip("已选", JChipKind.Ok)
                    else if (!hasKey) JStatusChip("缺 Key", JChipKind.Warn)
                }
            }
            Spacer(Modifier.height(6.dp))
            JInput(
                value = voiceAsrModel,
                onChange = { voiceAsrModel = it; p.voiceAsrModel = it },
                singleLine = true,
                label = "转写模型名",
                placeholder = "whisper-1",
                modifier = Modifier.fillMaxWidth(),
            )
            JHint("不同服务商模型名可能不同（如 whisper-1 / FunAudioLLM/SenseVoiceSmall），留空按 whisper-1 发送。")
        }
        JCard {
            JCardTitle("识别语言")
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val langs = listOf("zh-CN" to "中文", "en-US" to "English", "ja-JP" to "日本語")
                langs.forEach { (code, label) ->
                    val on = voiceLang == code
                    JPill(label, on, {
                        voiceLang = code
                        p.voiceLanguage = code
                    }, Modifier.weight(1f))
                }
            }
            JHint("同时用于系统识别与 API 转写（API 侧会截成 zh / en / ja）；内置离线识别目前仅支持中文，其它语言请用系统识别或 API 转写。")
        }
        JCard {
            JCardTitle("隐私说明")
            Text(
                "离线识别在本机完成，不上传音频；API 转写录音只在本机 cacheDir/voice 短暂存在，转写结束（无论成败）立即删除；系统识别由系统语音引擎处理；API Key 只发往你选择的档案地址，不写入日志与通知。",
                color = TextDim, fontSize = 12.5.sp, lineHeight = 18.sp,
            )
        }
    }
}


/** 设置分区「auto」：从 SettingsScreen 主函数纯移动抽出，状态仍由父级 remember 持有并以 MutableState 传入。 */
@Composable
private fun AutoSettingsSection(
    app: AppState,
    schedListState: MutableState<List<Schedule>>,
    editSchedState: MutableState<Schedule>,
    logSchedIdState: MutableState<String>,
    runningIdState: MutableState<String>,
    allowListState: MutableState<Set<String>>,
    uiHandler: android.os.Handler,
) {
    val p = app.prefs
    val ctx = LocalContext.current
    var schedList by schedListState
    var editSched by editSchedState
    var logSchedId by logSchedIdState
    var runningId by runningIdState
    var allowList by allowListState
    val openEditor = LocalOpenEditor.current
    // 「立即运行」跑完自动打开日志页：仅当用户还停在本分区时才跳，
    // 已经切走再把人拽回来是弹窗时代没有的新打扰（旧版弹窗只挂在本页组合里）。
    val sectionAlive = remember { java.util.concurrent.atomic.AtomicBoolean(true) }
    DisposableEffect(Unit) { onDispose { sectionAlive.set(false) } }
    SettingsSectionContent {
    JCard {
        JCardTitle("定时任务") {
            JButton("添加", kind = JBtn.Secondary, small = true) {
                val fresh = Schedule()
                editSched = fresh
                openEditor("schedule", fresh.id)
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
                                if (sectionAlive.get()) openEditor("scheduleLog", s.id)
                            }
                        }.start()
                    },
                    onLog = { logSchedId = s.id; openEditor("scheduleLog", s.id) },
                    onToggle = { on ->
                        val u = s.copy(enabled = on)
                        p.upsertSchedule(u)
                        schedList = p.schedules
                        if (on) Scheduler.apply(app.ctx, u) else Scheduler.cancel(app.ctx, s.id)
                    },
                    onEdit = { editSched = s; openEditor("schedule", s.id) },
                )
                JDivider()
            }
        }
        JHint("定时跑 shell 命令，输出进日志并发通知。写 /sdcard 需开「用 root 执行」。")
    }
    // 原任务中枢「状态与自动化」二级页迁入：简报与场景规则和定时任务语义同属自动化
    BriefingCard(app)
    AutomationCard(app)
    JCard {
        JCardTitle("已授权")
        if (allowList.isEmpty()) {
            JHint("没有永久授权。审批弹窗里点「总是允许」的操作会记在这里。")
        } else {
            /*
             * 列表会长：默认只渲染前 20 条收着，但必须能展开全部逐条删——
             * 旧版 20 条之后只剩「清除全部」，想撤销某一条旧授权无从下手。
             */
            var showAllGrants by remember { mutableStateOf(false) }
            val sortedGrants = allowList.sorted()
            val shown = if (showAllGrants) sortedGrants else sortedGrants.take(20)
            val rest = allowList.size - shown.size
            JStatusChip("共 ${allowList.size} 条", JChipKind.Neutral)
            shown.forEach { k ->
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        dev.jishu.agent.core.ApprovalPolicy.describeKey(k),
                        color = TextMain,
                        fontSize = 16.sp,
                        lineHeight = 21.sp,
                        modifier = Modifier.weight(1f).padding(vertical = 2.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    JButton("删除", kind = JBtn.Danger, small = true) {
                        p.removeAlwaysAllow(k)
                        allowList = p.alwaysAllow
                    }
                }
            }
            if (rest > 0) {
                JButton("展开全部（还有 $rest 条）", kind = JBtn.Secondary, small = true) {
                    showAllGrants = true
                }
            } else if (showAllGrants && allowList.size > 20) {
                JButton("收起", kind = JBtn.Secondary, small = true) {
                    showAllGrants = false
                }
            }
            JDivider()
            JButton("清除全部永久授权", kind = JBtn.Danger, small = true) {
                app.clearAlwaysAllow(); allowList = p.alwaysAllow
            }
        }
        JHint("授权按范围记：命令前缀/类别改参数不再问；只有真破坏性命令按单条记（空白差异不算新命令）。单条记录最多存 40 条，超出会自动淘汰最早的。标「已失效」的旧版整工具授权可以删掉。")
    }
    }
}

/** 设置分区「perm」：从 SettingsScreen 主函数纯移动抽出，状态仍由父级 remember 持有并以 MutableState 传入。 */
@Composable
private fun PermSettingsSection(
    app: AppState,
    a11yScope: kotlinx.coroutines.CoroutineScope,
    persist: () -> Unit,
    permsState: MutableState<List<PermState>>,
    rootOkState: MutableState<Boolean>,
    busyKeyState: MutableState<String>,
    permMsgState: MutableState<String>,
    autoHealState: MutableState<Boolean>,
    capsuleOnState: MutableState<Boolean>,
    autoReturnState: MutableState<Boolean>,
) {
    val p = app.prefs
    val ctx = LocalContext.current
    var perms by permsState
    var rootOk by rootOkState
    var busyKey by busyKeyState
    var permMsg by permMsgState
    var autoHeal by autoHealState
    var capsuleOn by capsuleOnState
    var autoReturn by autoReturnState
    SettingsSectionContent {
        JCard {
            JCardTitle("应用权限") {
                // 一键全开：把还没开、且 root 能补的项一次性补齐，末了给一条汇总
                if (rootOk) {
                    JButton(
                        if (busyKey == "all") "开启中…" else "一键全开",
                        kind = JBtn.Secondary,
                        small = true,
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
                    )
                    Spacer(Modifier.width(6.dp))
                }
                // 刷新同时重探 root：用户可能刚从别的 root 管理器授权回来
                JButton("刷新", kind = JBtn.Ghost, small = true) {
                    perms = Perms.snapshot(ctx)
                    a11yScope.launch {
                        rootOk = withContext(Dispatchers.IO) { A11yBootstrap.hasRootCached() }
                    }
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
                // 无障碍连着时走 accessibility overlay，不需要悬浮窗权限，别误报
                subtitle = if (Perms.overlayOn(ctx) || dev.jishu.agent.gui.A11yService.instance != null)
                    "切到桌面或别的 App 时，顶部显示机枢正在做什么；点按切换圆点/胶囊/卡片，长按拖动，卡片里可回到机枢"
                else "需要先授予「悬浮窗」权限或开启无障碍（上面权限列表里可开）",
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

/** 设置分区「backup」：从 SettingsScreen 主函数纯移动抽出，状态仍由父级 remember 持有并以 MutableState 传入。 */
@Composable
private fun BackupSettingsSection(
    app: AppState,
    backupMsg: String,
    onExport: () -> Unit,
    onImport: () -> Unit,
) {
    SettingsSectionContent {
        JCard {
            JCardTitle("会话备份")
            JHint("导出全部会话与模型配置，可跨设备恢复；同名会话跳过不覆盖。")
            // 备份里的 apiKey 是明文（BackupManager 导出时 sealKey=false）：
            // 换来换机能直接恢复，代价是文件泄露即等于密钥公开，必须在按钮上方说清。
            Spacer(Modifier.height(6.dp))
            Text(
                "⚠ 备份文件里的模型 API Key 是明文：为了换机/重装能直接恢复，代价是文件一旦外泄密钥就等于公开。只存在自己的私有目录，别发群里、别传公开链接。",
                color = Warn, fontSize = 12.5.sp, lineHeight = 18.sp,
            )
            Spacer(Modifier.height(8.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                JButton("导出备份", modifier = Modifier.weight(1f), small = true, kind = JBtn.Secondary, onClick = {
                    onExport()
                })
                JButton("导入备份", modifier = Modifier.weight(1f), small = true, kind = JBtn.Secondary, onClick = {
                    onImport()
                })
            }
            if (backupMsg.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(backupMsg, fontSize = 12.5.sp, lineHeight = 18.sp, color = TextSub)
            }
        }
    }
}

/** 设置分区「diag」：从 SettingsScreen 主函数纯移动抽出，状态仍由父级 remember 持有并以 MutableState 传入。 */
@Composable
private fun DiagSettingsSection(
    app: AppState,
) {
    SettingsSectionContent {
        // 原任务中枢「状态与自动化」二级页迁入：设备状态与垃圾清理属运行诊断
        DeviceCard(app)
        JunkCleanCard(app)
        JCard {
            JCardTitle("评测报告")
            JHint("统计工具成功率、平均轮次、缓存命中率、上下文压缩率，并附当前会话的任务完成情况。")
            Spacer(Modifier.height(8.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                JButton("导出评测报告", modifier = Modifier.weight(1f), small = true, kind = JBtn.Secondary, onClick = {
                    app.exportEvalReport()
                })
                JButton("导出原始日志", modifier = Modifier.weight(1f), small = true, kind = JBtn.Ghost, onClick = {
                    app.exportEngineLog()
                })
            }
            JHint("文件落在 /sdcard/Download/JiShu/，可用文件管理器直接取走。")
        }
    }
}

/** 设置分区「about」：从 SettingsScreen 主函数纯移动抽出，状态仍由父级 remember 持有并以 MutableState 传入。 */
@Composable
private fun AboutSettingsCard(
    verName: String,
    verCode: Long,
    showChangelogState: MutableState<Boolean>,
    prefs: dev.jishu.agent.core.Prefs,
) {
    var showChangelog by showChangelogState
    var autoUpdate by remember { mutableStateOf(prefs.autoUpdateCheck) }
    val ctx = LocalContext.current
    // 真应用图标（adaptive-icon 不能走 painterResource，经 ImageView 载系统图标）
    val appIcon = remember(ctx) { ctx.packageManager.getApplicationIcon(ctx.packageName) }
    JCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            AndroidView(
                factory = { c ->
                    android.widget.ImageView(c).apply {
                        setImageDrawable(appIcon)
                        contentDescription = null
                        // AndroidView 不吃 Compose 的 Modifier.clip，圆角走 View 自身裁切
                        val radiusPx = 12f * c.resources.displayMetrics.density
                        outlineProvider = object : android.view.ViewOutlineProvider() {
                            override fun getOutline(view: android.view.View, outline: android.graphics.Outline) {
                                outline.setRoundRect(0, 0, view.width, view.height, radiusPx)
                            }
                        }
                        clipToOutline = true
                    }
                },
                modifier = Modifier.size(44.dp),
            )
            Column(Modifier.padding(start = 12.dp)) {
                Text("机枢 JiShu", color = TextMain, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    "端侧智能体 · v$verName" + if (verCode > 0) "($verCode)" else "",
                    color = TextDim, fontSize = 12.5.sp, lineHeight = 17.sp,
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
            onShowChangelog = { showChangelog = true },
        )
        // 系统动画缩放为 0 时全 App 动画瞬间完成，看着像「动画没了」，
        // 其实是无障碍「移除动画」/开发者选项/省电模式在系统侧关的，
        // App 不该绕过。只在确为 0 时提示，正常情况不占版面。
        fun readAnimatorScale(): Float = runCatching {
            android.provider.Settings.Global.getFloat(
                ctx.contentResolver,
                android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            )
        }.getOrDefault(1f)
        // 回前台重读：用户按提示去系统设置改完切回来，提示要能自己消失
        var animatorScale by remember { mutableStateOf(readAnimatorScale()) }
        val aboutLifecycleOwner = LocalLifecycleOwner.current
        DisposableEffect(aboutLifecycleOwner) {
            val obs = LifecycleEventObserver { _, e ->
                if (e == Lifecycle.Event.ON_RESUME) animatorScale = readAnimatorScale()
            }
            aboutLifecycleOwner.lifecycle.addObserver(obs)
            onDispose { aboutLifecycleOwner.lifecycle.removeObserver(obs) }
        }
        if (animatorScale == 0f) {
            JHint("系统动画已被关闭（动画时长缩放为 0），所以页面切换和弹窗没有过渡。可在系统设置里关掉无障碍「移除动画」、把开发者选项的动画缩放调回 1×，或退出省电模式。")
        }
        JDivider()
        JSwitchRow(
            title = "自动检查更新",
            subtitle = "启动或回到前台时静默检查，有新版才弹窗提醒；不常驻后台。关掉后仍可点上面的「在线更新」手动检查",
            checked = autoUpdate,
            onChange = { autoUpdate = it; prefs.autoUpdateCheck = it },
        )
    }
    Spacer(Modifier.height(12.dp))
    // 开源致谢：只列实际打包进 APK / 随包分发的组件，协议以各项目官方为准。
    JCard {
        JCardTitle("开源致谢")
        JHint("机枢站在这些开源项目之上，感谢原作者。点任意一行打开项目主页。")
        Spacer(Modifier.height(4.dp))
        CreditRow("COUI", "ColorOS 风格组件库（界面控件与设置行）", "Apache-2.0", "https://github.com/suqi8/coui")
        CreditRow("Lobe Icons", "模型厂商品牌图标", "MIT", "https://github.com/lobehub/lobe-icons")
        CreditRow("Jetpack Compose / Material 3", "声明式 UI 框架与图标", "Apache-2.0", "https://developer.android.com/jetpack/compose")
        CreditRow("Kotlin / Coroutines", "语言与协程运行时", "Apache-2.0", "https://kotlinlang.org")
        CreditRow("OkHttp", "模型 API 与在线更新的网络请求", "Apache-2.0", "https://square.github.io/okhttp/")
        CreditRow("Vosk", "离线中文语音识别", "Apache-2.0", "https://alphacephei.com/vosk/")
        CreditRow("PRoot", "无 root 的 Linux 容器（chroot 模拟）", "GPL-2.0", "https://proot-me.github.io/")
        CreditRow("BusyBox", "容器内的基础命令集", "GPL-2.0", "https://busybox.net/")
        CreditRow("Git", "随包分发的版本控制工具", "GPL-2.0", "https://git-scm.com/")
        CreditRow("Apache Commons Compress", "压缩包解压", "Apache-2.0", "https://commons.apache.org/proper/commons-compress/")
        CreditRow("XZ for Java", ".xz 解压", "Public Domain", "https://tukaani.org/xz/java.html")
        CreditRow("JNA", "Vosk 的原生桥接", "LGPL-2.1 / Apache-2.0", "https://github.com/java-native-access/jna")
        CreditRow("ML Kit 文字识别", "离线 OCR（Google 组件，非开源）", "Google ML Kit 条款", "https://developers.google.com/ml-kit")
    }
}

/** 开源致谢行：名称 + 用途整行全显，协议徽标在右，整行可点跳项目主页。 */
@Composable
private fun CreditRow(name: String, desc: String, license: String, url: String) {
    val ctx = LocalContext.current
    Row(
        Modifier
            .fillMaxWidth()
            .clip(ChipShape)
            .clickable { openUrl(ctx, url) }
            .padding(vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(name, color = TextMain, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            Text(desc, color = TextDim, fontSize = 12.5.sp, lineHeight = 17.sp)
        }
        Spacer(Modifier.width(8.dp))
        JStatusChip(license, JChipKind.Neutral)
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
    // 上下布局：命令文字整行，开关+运行/日志在下方（同提示词行口径，防窄柱）
    Column(
        Modifier.fillMaxWidth().clickable { onEdit() }.padding(vertical = 8.dp),
    ) {
        Column(Modifier.fillMaxWidth()) {
            Text(s.name, color = TextMain, fontSize = 16.sp, fontWeight = FontWeight.Normal)
            Text(
                "${s.human()}${if (s.root) " · root" else ""} · " +
                        s.command.ifBlank { "（未填命令）" },
                color = TextDim,
                fontSize = 12.5.sp,
                lineHeight = 17.sp,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier.padding(top = 3.dp),
            )
            if (s.lastRun > 0) {
                Spacer(Modifier.height(4.dp))
                JStatusChip("上次执行：${fmt.format(java.util.Date(s.lastRun))}", JChipKind.Neutral)
            }
            // 「下次什么时候跑」是这个页面最该回答的问题：只有「每天 08:00」时
            // 用户还得自己推今天还是明天，多算一次就不确定了
            if (s.enabled) {
                val next = remember(s.id, s.mode, s.time, s.everyMin, s.lastRun) {
                    runCatching { dev.jishu.agent.runtime.Scheduler.nextTriggerAt(s) }.getOrDefault(0L)
                }
                if (next > 0) {
                    Spacer(Modifier.height(4.dp))
                    JStatusChip("下次触发：${fmt.format(java.util.Date(next))}", JChipKind.Ok)
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.End,
        ) {
            JSwitch(checked = s.enabled, onCheckedChange = onToggle)
            Spacer(Modifier.width(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                JButton(
                    if (running) "运行中" else "运行",
                    kind = JBtn.Secondary, small = true, enabled = !running, onClick = onRun,
                )
                JButton("日志", kind = JBtn.Ghost, small = true, onClick = onLog)
            }
        }
    }
}

/** 定时任务日志：跑过什么、报了什么错，都在这里看到，不用去翻文件。 */
@Composable
private fun ScheduleLogPage(
    app: AppState,
    s: Schedule,
    onCleared: () -> Unit,
    onBack: () -> Unit,
) {
    var text by remember(s.id) { mutableStateOf(ScheduleRunner.readLog(app.ctx, s)) }
    EditorPageScaffold(
        app = app,
        title = "运行日志",
        subtitle = s.name,
        dirty = false,
        onBack = onBack,
        bottomBar = {
            JButton("清空", modifier = Modifier.weight(1f), kind = JBtn.Danger, small = true) {
                ScheduleRunner.clearLog(app.ctx, s); text = ""; onCleared()
            }
            JButton("关闭", modifier = Modifier.weight(1f), small = true) { onBack() }
        },
    ) {
        JCard {
            if (text.isBlank()) {
                JHint("还没有执行记录。点「运行」可以立刻跑一次。")
            } else {
                Text(
                    text,
                    color = TextSub,
                    fontSize = 12.5.sp,
                    lineHeight = 18.sp,
                    fontFamily = FontFamily.Monospace,
                )
            }
        }
    }
}

@Composable
private fun ModeChip(text: String, selected: Boolean, onClick: () -> Unit) {
    Surface(
        color = if (selected) AccentSoft else CardAlt,
        shape = ChipShape,
        border = BorderStroke(1.dp, Color.Transparent),
        modifier = Modifier.clip(ChipShape).clickable { onClick() },
    ) {
        Text(
            text,
            color = if (selected) TextMain else TextSub,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
        )
    }
}

@Composable
private fun ScheduleEditorPage(
    app: AppState,
    initial: Schedule,
    isNew: Boolean,
    onSave: (Schedule) -> Unit,
    onDelete: (() -> Unit)?,
    onBack: () -> Unit,
) {
    var name by remember { mutableStateOf(initial.name) }
    var mode by remember { mutableStateOf(initial.mode) }
    var time by remember { mutableStateOf(initial.time) }
    var every by remember { mutableStateOf(initial.everyMin.toString()) }
    var cmd by remember { mutableStateOf(initial.command) }
    var root by remember { mutableStateOf(initial.root) }
    var enabled by remember { mutableStateOf(initial.enabled) }

    val dirty = name != initial.name || mode != initial.mode || time != initial.time ||
        every != initial.everyMin.toString() || cmd != initial.command ||
        root != initial.root || enabled != initial.enabled
    EditorPageScaffold(
        app = app,
        title = if (isNew) "新建定时任务" else "编辑定时任务",
        subtitle = "自动化",
        dirty = dirty,
        onBack = onBack,
        bottomBar = { requestBack ->
            if (onDelete != null) {
                JButton("删除", modifier = Modifier.weight(1f), kind = JBtn.Danger, small = true) { onDelete() }
            }
            JButton("取消", modifier = Modifier.weight(1f), kind = JBtn.Ghost, small = true) { requestBack() }
            JButton(
                if (isNew) "创建" else "保存",
                modifier = Modifier.weight(1f),
                small = true,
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
    ) {
            JCard {
                JCardTitle("任务")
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
    }
}

/* ---------------- 模型编辑 ---------------- */

// FlowRow 在 compose-foundation 1.5.x（BOM 2023.10.01）仍是实验 API，不加这个注解编译不过
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun ModelEditorPage(
    app: AppState,
    initial: ModelProfile,
    isNew: Boolean,
    onSave: (ModelProfile) -> Unit,
    onDelete: (() -> Unit)?,
    onFetchModels: suspend (String, String) -> Result<List<String>>,
    onBack: () -> Unit,
) {
    // 新建时名称留空，靠 placeholder 提示；否则默认「新模型」会和用户输入拼在一起
    var name by remember { mutableStateOf(if (isNew && initial.name == "新模型") "" else initial.name) }
    var baseUrl by remember { mutableStateOf(initial.baseUrl) }
    var apiKey by remember { mutableStateOf(initial.apiKey) }
    var model by remember { mutableStateOf(initial.model) }
    var vision by remember { mutableStateOf(initial.vision) }
    // 协议：openai / anthropic / responses。字段早就在 ModelProfile 里，
    // 引擎也按它分流，但这个弹窗一直没暴露它——anthropic 与 responses 两条协议
    // 以前只能靠导入备份或改代码用上，界面上根本选不到。
    var apiType by remember { mutableStateOf(initial.apiType.ifBlank { "openai" }) }
    // 厂商预设展开开关。默认收起：新建时才需要，老档案编辑时展开只会占地方。
    var showPresets by remember { mutableStateOf(isNew && initial.baseUrl.isBlank()) }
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
    // 温度：null/留空 = 不发，吃端点默认。0 是合法值（最确定性），回显不能走 trimNum
    // （它把 <=0 当空），单独格式化。键盘同单价，不用 number=true 免得打不出小数点。
    var tempStr by remember {
        mutableStateOf(initial.temperature?.let { fmtTemp(it) } ?: "")
    }
    // 自定义额度接口（积分/套餐站）：URL+取值路径+单位，三要素齐全才生效
    var balUrl by remember { mutableStateOf(initial.balanceUrl) }
    var balPath by remember { mutableStateOf(initial.balancePath) }
    var balUnit by remember { mutableStateOf(initial.balanceUnit) }
    // 备用档案 id，空 = 不做故障转移。候选排除自己（切到自己等于没切）
    var fallbackId by remember { mutableStateOf(initial.fallbackProfileId) }
    val fallbackCandidates = remember { app.prefs.profiles.filter { it.id != initial.id } }
    val scope = rememberCoroutineScope()
    // 从端点拉回来的全量模型清单（货架）：点名设当前，开关挑启用，保存只写启用的。
    // 它同时是「持久化来源」，所以绝不能像原先那样点选后清空——那会导致保存时拿不到清单：
    // 实测 bug 就是 `clickable { model = id; models = emptyList() }` 把清单清了，
    // 保存处 `if (models.isNotEmpty()) models else initial.models` 于是回落到空，
    // 结果「点了获取可用模型、选了一个、保存 → models 仍是 []」，对话页永远只有一个可选。
    var fetched by remember { mutableStateOf<List<String>>(emptyList()) }
    // 已启用集合：拉回来的全量清单只是货架，用户开关挑几个启用，保存只写启用的。
    // 以前整份清单写进 models，OpenRouter 上百个模型全进对话切换列表，没法用。
    var enabledModels by remember {
        mutableStateOf((listOf(initial.model) + initial.models).filter { it.isNotBlank() }.distinct())
    }
    // 纯 UI 的展开/收起开关，与「是否持有清单」解耦
    var showList by remember { mutableStateOf(false) }
    // 可选池：拉过就用拉回来的，没拉过就用档案里已存的（重开编辑器也能直接挑，不用再拉一次）
    val pool = fetched.ifEmpty { initial.models }
    var fetching by remember { mutableStateOf(false) }
    var fetchErr by remember { mutableStateOf("") }

    val dirty = name != (if (isNew && initial.name == "新模型") "" else initial.name) || baseUrl != initial.baseUrl ||
        apiKey != initial.apiKey || model != initial.model || vision != initial.vision ||
        apiType != initial.apiType.ifBlank { "openai" } ||
        ctxWin != (if (initial.contextWindow > 0) initial.contextWindow.toString() else "") ||
        maxOut != (if (initial.maxOutput > 0) initial.maxOutput.toString() else "") ||
        priceIn != (if (initial.priceIn > 0) trimNum(initial.priceIn) else "") ||
        priceOut != (if (initial.priceOut > 0) trimNum(initial.priceOut) else "") ||
        tempStr != (initial.temperature?.let { fmtTemp(it) } ?: "") ||
        balUrl != initial.balanceUrl || balPath != initial.balancePath ||
        balUnit != initial.balanceUnit || fallbackId != initial.fallbackProfileId ||
        enabledModels.toSet() !=
            (listOf(initial.model) + initial.models).filter { it.isNotBlank() }.distinct().toSet()
    EditorPageScaffold(
        app = app,
        title = if (isNew) "添加模型" else "编辑模型",
        subtitle = "模型",
        dirty = dirty,
        onBack = onBack,
        bottomBar = { requestBack ->
            if (onDelete != null) {
                JButton("删除", modifier = Modifier.weight(1f), kind = JBtn.Danger, small = true) { onDelete() }
            }
            JButton("取消", modifier = Modifier.weight(1f), kind = JBtn.Ghost, small = true) { requestBack() }
            JButton("保存", modifier = Modifier.weight(1f), small = true) {
                onSave(
                    initial.copy(
                        name = name.trim().ifBlank { "未命名模型" },
                        // 订阅档案保存时强制官方端点（界面已隐藏这些字段，这里兜底防旧数据漂移）
                        baseUrl = if (initial.isChatGpt) {
                            dev.jishu.agent.core.ChatGptAuth.RESOURCE
                        } else baseUrl.trim(),
                        apiKey = if (initial.isChatGpt) "" else apiKey.trim(),
                        model = model.trim(),
                        vision = vision,
                        // 协议：以前这个弹窗没暴露它，anthropic / responses 只能靠导入备份用上
                        apiType = if (initial.isChatGpt) "responses" else apiType,
                        // 留空/填 0 = 自动推断；填了值就收敛到合法区间。
                        // 用 parseCount 而不是 toIntOrNull：用户照提示填 128k / 1M / 20万 都要认。
                        contextWindow = parseCount(ctxWin)?.takeIf { it > 0 }?.coerceIn(8_000, 2_000_000) ?: 0,
                        // 0 = 跟随端点默认；上限给到 2M 是为了兼容极端模型，实际以端点为准
                        maxOutput = parseCount(maxOut)?.takeIf { it > 0 }?.coerceIn(1, 2_000_000) ?: 0,
                        // 留空/非法 = 0 = 不估算成本。不做上限收敛：
                        // 天价模型（如某些推理模型）真实单价可能很高，拦下来会让成本算错。
                        priceIn = parsePrice(priceIn),
                        priceOut = parsePrice(priceOut),
                        // 留空/非法 = null = 不发温度；填了收敛到 0..2
                        temperature = dev.jishu.agent.core.sanitizeTemperature(
                            tempStr.trim().takeIf { it.isNotEmpty() }?.toDoubleOrNull(),
                        ),
                        balanceUrl = balUrl.trim(),
                        balancePath = balPath.trim(),
                        balanceUnit = balUnit.trim(),
                        fallbackProfileId = fallbackId,
                        // 只存用户启用的几个（当前模型必在内），全量清单不落盘。
                        models = (listOf(model.trim()) + enabledModels)
                            .filter { it.isNotBlank() }.distinct(),
                    )
                )
            }
        },
    ) {
            JCard {
                JCardTitle("基本")
                JField("名称", name, { name = it }, "DeepSeek 日常")
                Spacer(Modifier.height(10.dp))

                if (initial.isChatGpt) {
                    // 订阅档案没有地址/协议/密钥可填：端点恒为官方 api.openai.com，
                    // 鉴权用登录凭据。账号切换与登出在「我的模型」页的 ChatGPT 订阅卡里。
                    JHint(
                        "这是 ChatGPT 订阅档案：请求走官方接口并使用你的套餐额度，" +
                            "不需要填 API 地址和 API Key。切换账号、重新登录或登出，" +
                            "请回到模型页点「ChatGPT 订阅」厂商操作；这里只能改名称、模型和参数。"
                    )
                    Spacer(Modifier.height(10.dp))
                } else {
                // —— 厂商预设：点一下填好地址与协议，省得抄 URL ——
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "厂商预设",
                        color = TextSub, fontSize = 12.5.sp, fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f),
                    )
                    JButton(
                        if (showPresets) "收起" else "展开",
                        kind = JBtn.Ghost, small = true,
                    ) { showPresets = !showPresets }
                }
                if (showPresets) {
                    /*
                     * 预设列表：原版品牌 logo +
                     * 名称 + 属性标签 + 注册/开通入口。整行点选填地址，
                     * 入口是独立点击区（≥48dp），点它只开浏览器、不选中预设。
                     */
                    Column(
                        Modifier.fillMaxWidth().padding(top = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Endpoints.PRESETS.forEach { v ->
                            val picked = baseUrl.trim().trimEnd('/') == v.baseUrl
                            Surface(
                                shape = ChipShape,
                                color = if (picked) AccentSoft else CardAlt,
                                modifier = Modifier.fillMaxWidth().clip(ChipShape).clickable {
                                    baseUrl = v.baseUrl
                                    apiType = v.apiType
                                    // 只在用户还没填模型名时补推荐值：
                                    // 填了就不覆盖，用户可能是故意用别的模型
                                    if (model.isBlank() && v.model.isNotBlank()) model = v.model
                                    // 预设换了端点，旧端点的清单与启用集合都已失效
                                    fetched = emptyList()
                                    enabledModels = listOf(model).filter { it.isNotBlank() }
                                    fetchErr = ""
                                },
                            ) {
                                Row(
                                    Modifier.fillMaxWidth()
                                        .padding(start = 10.dp, end = 0.dp, top = 8.dp, bottom = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    VendorIcon(v)
                                    Spacer(Modifier.width(10.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            v.label,
                                            color = TextMain,
                                            fontSize = 15.sp,
                                            fontWeight = if (picked) {
                                                FontWeight.SemiBold
                                            } else {
                                                FontWeight.Normal
                                            },
                                            lineHeight = 20.sp,
                                        )
                                        if (v.tags.isNotEmpty()) {
                                            androidx.compose.foundation.layout.FlowRow(
                                                Modifier.fillMaxWidth().padding(top = 4.dp),
                                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                            ) {
                                                v.tags.forEach { tag ->
                                                    JStatusChip(tag, JChipKind.Neutral)
                                                }
                                            }
                                        }
                                    }
                                    if (v.signupUrl.isNotBlank()) {
                                        // 入口文案全显不省略；热区 heightIn(min=48dp) 钉死，字号缩放也不缩水
                                        Text(
                                            v.signupLabel,
                                            color = AccentDeep,
                                            fontSize = 12.5.sp,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            softWrap = false,
                                            modifier = Modifier
                                                .clip(scaledShape(8.dp))
                                                .clickable { openExternalUrl(app.ctx, v.signupUrl) }
                                                .heightIn(min = 48.dp)
                                                .padding(horizontal = 10.dp, vertical = 8.dp)
                                                .wrapContentHeight(Alignment.CenterVertically),
                                        )
                                    }
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    JHint("点一行填好地址与协议；右侧入口打开厂商官方注册/控制台页。模型名拿不准的留空，用下面的「获取可用模型」自己拉。")
                }
                // 选中预设的专属说明常显（不随预设区折叠）：订阅 Key 的条款边界、
                // Key 形态这类填错就鉴权失败/扣错费的信息，编辑已有档案时也要看得到。
                // 匹配容忍尾斜杠，免得地址多打一个 / 说明就消失。
                Endpoints.PRESETS.firstOrNull {
                    it.baseUrl == baseUrl.trim().trimEnd('/') && it.note.isNotBlank()
                }?.let {
                    Spacer(Modifier.height(4.dp))
                    JHint(it.note)
                }
                Spacer(Modifier.height(10.dp))

                JField("API 地址", baseUrl, { baseUrl = it }, "https://api.deepseek.com/v1")
                Spacer(Modifier.height(10.dp))

                // —— 协议：选错会 404/400，所以给出实际请求地址预览 ——
                Text("协议", color = TextSub, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(5.dp))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Endpoints.TYPES.forEach { t ->
                        val on = apiType == t
                        Surface(
                            shape = ChipShape,
                            color = if (on) AccentSoft else CardAlt,
                            border = BorderStroke(1.dp, Color.Transparent),
                            modifier = Modifier.fillMaxWidth().clip(ChipShape).clickable { apiType = t },
                        ) {
                            Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                                Text(
                                    Endpoints.typeLabel(t),
                                    color = TextMain,
                                    fontSize = 16.sp,
                                    fontWeight = if (on) FontWeight.Medium else FontWeight.Normal,
                                )
                                Text(
                                    Endpoints.typeHint(t),
                                    color = TextDim, fontSize = 12.5.sp, lineHeight = 17.sp,
                                    modifier = Modifier.padding(top = 3.dp),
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
                }
                JField("模型名", model, { model = it }, "deepseek-flash / gpt-4o / qwen-vl-max")
                Spacer(Modifier.height(8.dp))
                // 拿当前填的地址 + key 直接问端点要清单：能拉就点选，省得背模型名
                Row(verticalAlignment = Alignment.CenterVertically) {
                    JButton(
                        if (fetching) "获取中…" else "获取可用模型",
                        kind = JBtn.Secondary,
                        small = true,
                        enabled = !fetching && (initial.isChatGpt ||
                            (baseUrl.isNotBlank() && apiKey.isNotBlank())),
                    ) {
                        fetching = true
                        fetchErr = ""
                        scope.launch {
                            // 订阅档案用登录凭据拉官方模型清单（slug），不走地址+key
                            val r = if (initial.isChatGpt) {
                                dev.jishu.agent.llm.OpenAiClient(app.prefs)
                                    .fetchChatGptModels(initial.chatGptAccountId)
                                    .map { list -> list.map { it.first } }
                            } else {
                                onFetchModels(baseUrl.trim(), apiKey.trim())
                            }
                            fetching = false
                            r.onSuccess { list ->
                                // 全量清单只当货架展示，不整份落盘；启用的几个才写进 models
                                fetched = list
                                showList = list.isNotEmpty()
                                if (list.isEmpty()) fetchErr = "端点没返回模型，检查地址或该 key 的模型权限"
                            }.onFailure { fetchErr = it.message ?: "获取失败" }
                        }
                    }
                    if (pool.isNotEmpty()) {
                        Spacer(Modifier.width(8.dp))
                        JButton(
                            "已启用 ${enabledModels.size} 个" + (if (showList) " · 收起" else " · 展开挑选"),
                            kind = JBtn.Ghost, small = true,
                        ) { showList = !showList }
                    }
                }
                if (fetchErr.isNotBlank()) JHint(fetchErr)
                if (pool.isNotEmpty() && showList) {
                    JHint("点模型名设为当前；打开开关的几个会进对话页可用列表，其余不保存。")
                    Column(
                        Modifier
                            .heightIn(max = 260.dp)
                            .verticalScroll(rememberScrollState())
                            .padding(top = 6.dp),
                    ) {
                        pool.forEach { id ->
                            val on = id in enabledModels || id == model
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        model = id
                                        if (id !in enabledModels) enabledModels = enabledModels + id
                                    }
                                    .background(
                                        if (id == model) AccentSoft else Color.Transparent,
                                        ChipShape,
                                    )
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    id,
                                    color = TextMain,
                                    fontSize = 15.sp,
                                    lineHeight = 20.sp,
                                    fontFamily = FontFamily.Monospace,
                                    modifier = Modifier.weight(1f),
                                )
                                if (id == model) {
                                    Spacer(Modifier.width(8.dp))
                                    JStatusChip("当前", JChipKind.Ok)
                                    Spacer(Modifier.width(6.dp))
                                }
                                JSwitch(
                                    checked = on,
                                    onCheckedChange = { want ->
                                        if (id != model) {
                                            enabledModels =
                                                if (want) (enabledModels + id).distinct()
                                                else enabledModels - id
                                        }
                                    },
                                )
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
            }
            Spacer(Modifier.height(8.dp))
            JCard {
                JCardTitle("参数与单价")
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
                JField("温度", tempStr, { tempStr = it }, "留空 = 端点默认")
                JHint(
                    run {
                        val v = dev.jishu.agent.core.sanitizeTemperature(
                            tempStr.trim().takeIf { it.isNotEmpty() }?.toDoubleOrNull(),
                        )
                        when {
                            tempStr.isBlank() ->
                                "留空就不发温度字段，用端点自己的默认值。填 0 最稳定克制，越高越发散有创意，" +
                                    "范围 0 到 2。写代码、做工具调用建议低一点，闲聊创作可以高一点。"
                            v == null ->
                                "这个温度值看不懂，保存时会当作留空（不发温度）。请填 0 到 2 之间的小数，如 0.3、0.7、1。"
                            else ->
                                "当前生效：${fmtTemp(v)}。Anthropic 协议上限是 1，超过会自动夹到 1；" +
                                    "推理类模型可能不接受温度字段，被拒时会自动摘掉重试。" +
                                    "ChatGPT 订阅档案不支持温度，填了也不会发。"
                        }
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
            }
            Spacer(Modifier.height(8.dp))
            JCard {
                JCardTitle("备用档案（故障转移）")
                JHint(
                    "选一个备用档案后，这个档案连接失败、被限流（429）或服务端报错（5xx）" +
                        "且还没开始回复时，会自动切到备用档案重发一次，长任务不用人工切模型重来。" +
                        "已经开始回复后中途断线不会切换（避免内容重复），参数填错、Key 无效这类问题也不会切换。" +
                        "切换后这次请求的内容会发往备用档案的端点并按它的价格计费。" +
                        "只切一层：备用档案再失败就直接报错，不会继续往下找。"
                )
                Spacer(Modifier.height(6.dp))
                // 引用指向已删除档案时明说（候选为空时也要说，不然用户以为保险还在）
                if (fallbackId.isNotBlank() &&
                    fallbackCandidates.none { it.id == fallbackId }
                ) {
                    JHint("原来选的备用档案已经不存在了，故障转移现在不会生效，请重新选一个或选「不使用」。")
                    Spacer(Modifier.height(4.dp))
                }
                if (fallbackCandidates.isEmpty()) {
                    JHint("现在只有这一条档案，没有可作备用的。先添加另一条模型档案，再回来这里选。")
                } else {
                    androidx.compose.foundation.layout.FlowRow(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        // 「不使用」与各档案同形态胶囊，选中态一目了然
                        val dupNames = fallbackCandidates.groupingBy { it.name }
                            .eachCount().filterValues { it > 1 }.keys
                        val options = listOf("" to "不使用") +
                            fallbackCandidates.map {
                                // 同名档案带上模型名区分，免得选错备用
                                it.id to if (it.name in dupNames) {
                                    "${it.name}（${it.model.ifBlank { "未填模型" }}）"
                                } else it.name
                            }
                        options.forEach { (id, label) ->
                            val picked = fallbackId == id
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = if (picked) AccentSoft else CardAlt,
                                modifier = Modifier.clip(RoundedCornerShape(999.dp))
                                    .clickable { fallbackId = id },
                            ) {
                                Text(
                                    label,
                                    color = if (picked) TextMain else TextSub,
                                    fontSize = 13.sp,
                                    fontWeight = if (picked) FontWeight.Medium else FontWeight.Normal,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                )
                            }
                        }
                    }
                }
            }
            if (!initial.isChatGpt) {
            Spacer(Modifier.height(8.dp))
            JCard {
                JCardTitle("额度接口")
                // 自定义额度接口：积分/套餐站没有统一余额接口，但控制台网页都在调
                // 某个 GET 拿额度。抓包拿到那个 URL 填进来，右侧面板就能实时显示积分。
                JField("额度接口 URL（选填）", balUrl, { balUrl = it }, "https://…/api/user/self")
                Spacer(Modifier.height(8.dp))
                JField("取值路径", balPath, { balPath = it }, "如 data.quota 或 data.totalBalance")
                Spacer(Modifier.height(8.dp))
                JField("显示单位", balUnit, { balUnit = it }, "积分 / 元 / 次，留空只显数字")
                JHint("积分/套餐站填这三项后，右侧面板「账户余量」实时显示额度；Key 沿用上面的 API Key。不填则按内置厂商识别。")
                Spacer(Modifier.height(6.dp))
                JHint("任意 OpenAI 兼容端点（DeepSeek / 通义 / Kimi / GLM / Ollama），需支持 function calling。")
            }
            }
    }
}

/* ---------------- MCP 编辑 ---------------- */

/**
 * MCP 服务器编辑页（批 4，原 McpEditorDialog 整页化）：表单与保存口径不变，
 * 按钮改页底固定栏等宽，有改动返回先确认（EditorPageScaffold）。
 */
@Composable
private fun McpEditorPage(
    app: AppState,
    initial: McpServerConfig,
    isNew: Boolean,
    onSave: (McpServerConfig) -> Unit,
    onDelete: (() -> Unit)?,
    onBack: () -> Unit,
) {
    var name by remember { mutableStateOf(if (isNew && initial.name == "新模型") "" else initial.name) }
    var url by remember { mutableStateOf(initial.url) }
    var headers by remember { mutableStateOf(initial.headers) }
    var enabled by remember { mutableStateOf(initial.enabled) }

    val dirty = name != (if (isNew && initial.name == "新模型") "" else initial.name) || url != initial.url ||
        headers != initial.headers || enabled != initial.enabled
    EditorPageScaffold(
        app = app,
        title = if (isNew) "添加 MCP 服务器" else "编辑 MCP 服务器",
        subtitle = "MCP 外部工具",
        dirty = dirty,
        onBack = onBack,
        bottomBar = { requestBack ->
            if (onDelete != null) {
                JButton("删除", modifier = Modifier.weight(1f), kind = JBtn.Danger, small = true) { onDelete() }
            }
            JButton("取消", modifier = Modifier.weight(1f), kind = JBtn.Ghost, small = true) { requestBack() }
            JButton("保存并连接", modifier = Modifier.weight(1f), small = true) {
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
    ) {
        JCard {
            JCardTitle("服务器")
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
            JHint("保存后会立刻尝试握手并拉取工具列表，成败显示在上一页的服务行上。")
        }
    }
}

@Composable
private fun LevelRow(selected: Boolean, title: String, desc: String, onClick: () -> Unit) {
    Surface(
        color = if (selected) AccentSoft else CardAlt,
        shape = ChipShape,
        border = BorderStroke(1.dp, Color.Transparent),
        modifier = Modifier.fillMaxWidth().clip(ChipShape).clickable { onClick() },
    ) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Surface(
                shape = CircleShape,
                color = if (selected) TextMain else Color.White,
                border = BorderStroke(1.dp, if (selected) TextMain else Track),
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
                    color = TextMain,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Normal,
                )
                Text(
                    desc, color = TextDim, fontSize = 12.5.sp, lineHeight = 17.sp,
                    modifier = Modifier.padding(top = 3.dp),
                )
            }
        }
    }
}

private fun hostOf(url: String): String =
    url.trim().removePrefix("https://").removePrefix("http://").substringBefore('/').ifBlank { "未配置地址" }

/* ---------------- 快捷指令编辑弹窗 ---------------- */

@Composable
private fun QuickEditorPage(
    app: AppState,
    initial: QuickCommand,
    isNew: Boolean,
    onSave: (QuickCommand) -> Unit,
    onDelete: (() -> Unit)?,
    onBack: () -> Unit,
) {
    var label by remember { mutableStateOf(initial.label) }
    var content by remember { mutableStateOf(initial.content) }
    var enabled by remember { mutableStateOf(initial.enabled) }

    val dirty = label != initial.label || content != initial.content || enabled != initial.enabled
    EditorPageScaffold(
        app = app,
        title = if (isNew) "添加快捷指令" else "编辑快捷指令",
        subtitle = "快捷指令",
        dirty = dirty,
        onBack = onBack,
        bottomBar = { requestBack ->
            if (onDelete != null) {
                JButton("删除", modifier = Modifier.weight(1f), kind = JBtn.Danger, small = true) { onDelete() }
            }
            JButton("取消", modifier = Modifier.weight(1f), kind = JBtn.Ghost, small = true) { requestBack() }
            JButton("保存", modifier = Modifier.weight(1f), small = true) {
                onSave(
                    initial.copy(
                        label = label.trim().ifBlank { "未命名" },
                        content = content.trim(),
                        enabled = enabled,
                    )
                )
            }
        },
    ) {
            JCard {
                JCardTitle("快捷指令")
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
    }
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
        shape = ChipShape,
        color = if (selected) AccentSoft else CardAlt,
        border = BorderStroke(1.dp, Color.Transparent),
        modifier = modifier.clip(ChipShape).clickable { onClick() },
    ) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            if (selected) {
                Icon(Icons.Filled.Check, null, tint = TextMain, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(6.dp))
            }
            Text(
                title,
                color = if (selected) TextMain else TextSub,
                fontSize = 16.sp,
                fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
            )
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

/** 温度回显：0 → "0"（合法值不能变空），0.70 → "0.7"，1.0 → "1"。 */
private fun fmtTemp(v: Double): String =
    if (v % 1.0 == 0.0) v.toLong().toString() else v.toString()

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

/**
 * 二级页分区内容容器（批 4 收尾）：折叠时代的行头/展开逻辑已删，
 * 分区只在二级页里渲染，标题与摘要在顶栏，这里只排内容。
 */
@Composable
private fun SettingsSectionContent(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        content = content,
    )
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
                Text(
                    ps.title,
                    color = TextMain,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Normal,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Spacer(Modifier.width(6.dp))
                JStatusChip(
                    when {
                        ps.needsReconnect -> "未连接"
                        ps.granted -> ps.statusText
                        ps.required -> "必须开启"
                        else -> ps.statusText
                    },
                    when {
                        ps.needsReconnect -> JChipKind.Danger
                        ps.granted -> JChipKind.Ok
                        ps.required -> JChipKind.Danger
                        else -> JChipKind.Neutral
                    },
                )
            }
            Text(
                ps.desc,
                color = TextDim,
                fontSize = 12.5.sp,
                lineHeight = 17.sp,
                modifier = Modifier.padding(top = 3.dp, end = 8.dp),
            )
        }
        when {
            ps.granted -> {}
            // 无障碍且设备有 root：直接一键写系统设置，比让用户跑一趟系统页省事
            onRootEnable != null -> {
                Spacer(Modifier.width(8.dp))
                JButton(
                    if (busy) "开启中…" else "一键开启",
                    kind = JBtn.Secondary, small = true, enabled = !busy, onClick = onRootEnable,
                )
            }
            else -> {
                Spacer(Modifier.width(8.dp))
                JButton("去开启", kind = JBtn.Secondary, small = true, onClick = onOpen)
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
    // 原 BackHandler（先收起环境分区）已删：分区即二级页，返回弹栈（批 1）。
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
            EnvInstallState.reportBuildEnv("✅ 构建工具已就位：JDK21/Gradle 9.6.0/Android SDK(arm64 aapt2)，可编译 APK", true)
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
    // 注意 BuildEnvSection 只在 env 二级页组合里活着，但轮询每 400ms 一轮，
    // 重活仍要挪走，别在页可见期间烧主线程。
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

    SettingsSectionContent {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            // ① 主状态卡(图1/2：Debian 13 + 普通模式·PRoot + 状态 + 大按钮)
            JCard {
                JCardTitle(curEnv.name) {
                    JStatusChip(
                        when {
                            running -> "安装中"
                            buildToolsReady -> "已就绪"
                            ready == true -> "基础环境已就绪"
                            ready == false -> "未安装"
                            else -> "检测中"
                        },
                        when {
                            buildToolsReady || ready == true -> JChipKind.Ok
                            ready == false -> JChipKind.Warn
                            else -> JChipKind.Neutral
                        },
                    )
                }
                JHint("普通模式 · PRoot")
                if (running) {
                    Box(Modifier.fillMaxWidth().height(6.dp).clip(scaledShape(3.dp)).background(Line)) {
                        Box(Modifier.fillMaxWidth((pct / 100f).coerceIn(0.02f, 1f)).fillMaxHeight().background(Accent))
                    }
                    Text("下载 Linux 基础环境 · $pct%", color = TextSub, fontSize = 12.5.sp, lineHeight = 17.sp)
                } else {
                    Text(
                        when {
                            buildToolsReady -> "构建工具已就位，可编译 APK"
                            ready == true -> "基础环境已就绪，下一步安装基础工具"
                            ready == false -> "未安装，先下载 Linux 基础环境"
                            else -> "检测中…"
                        },
                        color = if (ready == true) AccentDeep else TextSub, fontSize = 12.5.sp, lineHeight = 18.sp,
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
                if (result != null) JHint((if (resultOk) "上次安装成功：" else "上次安装失败：") + result!!)
                // 基础工具(setupBuildEnv)就地进度：装 JDK/Gradle/SDK 约十几分钟，实时显示下载%/解压第 n/5 步
                if (ready == true && (app.env.buildEnvBusy || app.env.buildEnvStep.isNotBlank() || app.env.buildEnvMsg != null)) {
                    Spacer(Modifier.height(8.dp))
                    if (app.env.buildEnvBusy && app.env.buildEnvStep.isNotBlank()) {
                        Text(app.env.buildEnvStep, color = AccentDeep, fontSize = 12.5.sp, lineHeight = 18.sp)
                    }
                    if (app.env.buildEnvMsg != null) {
                        Spacer(Modifier.height(4.dp))
                        JHint(app.env.buildEnvMsg!!)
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
                    JStatusChip(
                        when {
                            buildMissing < 0 -> "构建组件 · 检测中…"
                            buildMissing == 0 -> "构建组件 · 就绪"
                            else -> "构建组件 · 缺 $buildMissing 项"
                        },
                        when {
                            buildMissing == 0 -> JChipKind.Ok
                            buildMissing > 0 -> JChipKind.Danger
                            else -> JChipKind.Neutral
                        },
                    )
                    Spacer(Modifier.weight(1f))
                    JButton(
                        if (manualOk) "取消手动标记" else "手动校正",
                        kind = JBtn.Ghost, small = true,
                    ) { manualOk = !manualOk; p.buildToolsManualOk = manualOk }
                }
            }
            // ② 环境配置：和「审批与轮次」「Shell」等分区统一 —— 分组小字标签 + 一张白卡 + 行间分隔线，
            //    不再用裸的大号 JCardTitle 直接压在灰底上（和别的分区完全两种写法）。
            JGroupLabel("预置档位（按需下载）")
            JCard {
                LINUX_ENVS.forEachIndexed { i, env ->
                    if (i > 0) JDivider()
                    Row(
                        Modifier.fillMaxWidth().clickable { selEnv = env.id; p.selectedEnvId = env.id }
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(env.name, color = TextMain, fontSize = 16.sp)
                                Spacer(Modifier.width(6.dp))
                                JStatusChip(env.tier, JChipKind.Neutral)
                                if (env.recommended) { Spacer(Modifier.width(6.dp)); JStatusChip("推荐", JChipKind.Ok) }
                            }
                            Text(env.desc, color = TextDim, fontSize = 12.5.sp, lineHeight = 17.sp, modifier = Modifier.padding(top = 3.dp))
                            Text("约 ${env.sizeMb} MB", color = TextDim, fontSize = 12.5.sp, modifier = Modifier.padding(top = 2.dp))
                        }
                        if (selEnv == env.id) JStatusChip("已选", JChipKind.Ok)
                    }
                }
            }
            JGroupLabel("运行方式")
            JCard {
                JHint("无 root 也能本地构建：普通模式用真 chroot（busybox unshare），失败自动回退 PRoot 模拟 root，apt 装包、编译 APK 都可。有 root 更强：shell 可走 su 拿到系统级权限（改系统文件、真挂载、访问其它 App 数据），容器本身能力不变。")
            }
            JGroupLabel("按需工具链")
            JCard {
                JHint("基础系统装好后按需一键装，不用全下。")
                ENV_SCENARIOS.forEachIndexed { i, tool ->
                    if (i > 0) JDivider()
                    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(tool.name, color = TextMain, fontSize = 16.sp)
                            Text(tool.desc, color = TextDim, fontSize = 12.5.sp, lineHeight = 17.sp, modifier = Modifier.padding(top = 3.dp))
                            val st = app.env.envToolStatus(tool.id)
                            if (st != "未检测") Text(st, color = TextSub, fontSize = 12.5.sp, modifier = Modifier.padding(top = 2.dp))
                        }
                        Spacer(Modifier.width(8.dp))
                        JButton("检测", kind = JBtn.Ghost, small = true) { app.env.checkEnvTool(tool) }
                        Spacer(Modifier.width(6.dp))
                        JButton("安装", kind = JBtn.Secondary, small = true) { app.env.installEnvTool(tool) }
                    }
                }
            }
        }
    }
}

/* ---------------- 主题外观（模块六·自由配色） ---------------- */

@Composable
private fun PromptLayersSection(app: AppState) {
    val ctx = app.ctx
    var layers by remember { mutableStateOf(PromptAssets.list(ctx)) }
    val openEditor = LocalOpenEditor.current

    // 十层规则与下方「长期生效的额外要求」同为列表行（标题 + 状态 + 开关）：
    // 原两列白卡网格与整页扁平列表格格不入（真机反馈）。点行编辑，开关独立消费点击。
    JCard {
        JCardTitle("内置规则十层")
        JHint("点一行编辑内容，开关控制这一层是否拼进系统提示。")
        layers.forEachIndexed { i, li ->
            if (i > 0) JDivider()
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable { openEditor("promptLayer", li.name) }
                    .padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        li.title,
                        color = TextMain, fontSize = 16.sp, fontWeight = FontWeight.Normal,
                    )
                    Row(
                        Modifier.padding(top = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        JStatusChip(
                            if (li.enabled) "已启用" else "已关闭",
                            if (li.enabled) JChipKind.Ok else JChipKind.Neutral,
                        )
                        if (li.modified) JStatusChip("已改", JChipKind.Warn)
                    }
                }
                JSwitch(
                    checked = li.enabled,
                    onCheckedChange = { on ->
                        PromptAssets.setEnabled(ctx, li.name, on)
                        layers = PromptAssets.list(ctx)
                    },
                )
            }
        }
    }

}

/** 提示词追加条目编辑三级页（原弹窗整页化，批 2）。 */
@Composable
private fun PromptItemEditorPage(
    app: AppState,
    initial: PromptItem,
    isNew: Boolean,
    onSave: (PromptItem) -> Unit,
    onBack: () -> Unit,
) {
    var pName by remember(initial.id) { mutableStateOf(initial.name) }
    var pContent by remember(initial.id) { mutableStateOf(initial.content) }
    val dirty = pName != initial.name || pContent != initial.content
    EditorPageScaffold(
        app = app,
        title = if (isNew) "新增提示词" else "编辑提示词",
        subtitle = "长期生效的额外要求",
        dirty = dirty,
        onBack = onBack,
        bottomBar = { requestBack ->
            JButton("取消", modifier = Modifier.weight(1f), kind = JBtn.Ghost, small = true) { requestBack() }
            JButton("保存", modifier = Modifier.weight(1f), small = true) {
                onSave(
                    initial.copy(
                        name = pName.trim().ifBlank { "未命名" },
                        content = pContent.trim(),
                    )
                )
            }
        },
    ) {
        JCard {
            JField("名称", pName, { pName = it }, placeholder = "例如：先结论后解释", singleLine = true)
            Spacer(Modifier.height(8.dp))
            JField(
                "内容", pContent, { pContent = it },
                placeholder = "例如：回答先给结论再解释…",
                singleLine = false, maxLines = 12,
            )
        }
    }
}

/** 内置规则十层单层编辑三级页（原弹窗整页化，批 2）。 */
@Composable
private fun PromptLayerEditorPage(app: AppState, name: String, onBack: () -> Unit) {
    val ctx = app.ctx
    val title = remember(name) {
        PromptAssets.list(ctx).firstOrNull { it.name == name }?.title ?: name
    }
    var initialText by remember(name) { mutableStateOf(PromptAssets.read(ctx, name) ?: "") }
    var editText by remember(name) { mutableStateOf(initialText) }
    EditorPageScaffold(
        app = app,
        title = title,
        subtitle = "内置规则十层",
        dirty = editText != initialText,
        onBack = onBack,
        bottomBar = { requestBack ->
            JButton("恢复默认", modifier = Modifier.weight(1f), kind = JBtn.Ghost, small = true) {
                PromptAssets.reset(ctx, name)
                initialText = PromptAssets.read(ctx, name) ?: ""
                editText = initialText
            }
            JButton("取消", modifier = Modifier.weight(1f), kind = JBtn.Ghost, small = true) { requestBack() }
            // 空内容保存会把这一层写空（显示异常时误点保存曾差点清掉原文），保持禁用
            JButton("保存", modifier = Modifier.weight(1f), small = true, enabled = editText.isNotBlank()) {
                PromptAssets.write(ctx, name, editText)
                onBack()
            }
        },
    ) {
        JCard {
            JInput(
                value = editText,
                onChange = { editText = it },
                modifier = Modifier.fillMaxWidth().height(420.dp),
                editor = true,
                textStyle = androidx.compose.ui.text.TextStyle(fontSize = 12.5.sp, lineHeight = 18.sp),
            )
        }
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
        cfg: dev.jishu.agent.core.MediaCfg,
        onCfg: (dev.jishu.agent.core.MediaCfg) -> Unit,
        defaults: Map<String, String>,
        video: Boolean,
    ) {
        JCard {
            // 生图/生视频胶囊切换进卡顶：一次只铺一块表单。右侧胶囊直接报
            // 另一块的配置状态，不切换也能看出「视频还没配」。卡内不再叠
            // JCardTitle——标题与选中胶囊同文，重复。
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                JPill("生图", which == 0, { which = 0 }, Modifier.weight(1f))
                JPill(
                    if (vid.ready) "生视频" else "生视频 · 未配置",
                    which == 1,
                    { which = 1 },
                    Modifier.weight(1f),
                )
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                providers.forEach { (id, label) ->
                    // 自定义端点只实现了 /images/generations，视频没有通用协议
                    if (video && id == "openai") return@forEach
                    val on = cfg.provider == id
                    Surface(
                        shape = ChipShape,
                        color = if (on) AccentSoft else CardAlt,
                        border = BorderStroke(1.dp, Color.Transparent),
                        modifier = Modifier.weight(1f).clip(ChipShape).clickable {
                            onCfg(cfg.copy(provider = id, model = defaults[id] ?: cfg.model))
                        },
                    ) {
                        Box(
                            Modifier.fillMaxWidth().padding(vertical = 8.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                label,
                                color = if (on) TextMain else TextSub,
                                fontSize = 13.sp,
                                fontWeight = if (on) FontWeight.Medium else FontWeight.Normal,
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

    if (which == 0) {
        Block(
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
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            JButton(
                if (testing) "测试中…" else "测生图",
                modifier = Modifier.weight(1f),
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
            JButton(
                if (testing) "…" else "测生视频",
                modifier = Modifier.weight(1f),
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
                fontSize = 12.5.sp,
                lineHeight = 18.sp,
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

/**
 * 主题页吸顶小预览：助手/用户气泡 + 主按钮 + 标签 + Aa 一行紧凑呈现，
 * 点「展开预览」多出对话正文与代码两块小样，字号/行距/代码字号
 * 都按当前设置实时显示（拖滑块时不用切回对话页看效果）。
 * 用户气泡与对话页同口径（AccentStrong 85% + 白字）。所有颜色/圆角读主题 token。
 */
@Composable
private fun ThemePreviewStrip(app: AppState) {
    val cfg = app.themeConfig
    var expanded by remember { mutableStateOf(false) }
    Surface(
        color = Card,
        shape = CardShape,
        border = BorderStroke(1.dp, Line),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // 纯预览不可操作：清语义，免得读屏把死按钮播报成可点
                Row(
                    Modifier.weight(1f).clearAndSetSemantics { },
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        Modifier.weight(1f).background(CardAlt, BubbleShape)
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    ) {
                        Text("助手消息", color = TextMain, fontSize = 13.sp, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        Text("次级说明", color = TextSub, fontSize = 12.5.sp, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    }
                    Box(
                        Modifier.background(AccentStrong.copy(alpha = 0.85f), BubbleShape)
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                    ) {
                        Text("用户气泡", color = Color.White, fontSize = 13.sp, maxLines = 1)
                    }
                    JButton("按钮", small = true, onClick = {})
                    // 大字号时先撤标签/Aa 给气泡让宽，免得试字号时预览先被裁
                    if (LocalDensity.current.fontScale <= 1.1f) {
                        JStatusChip("标签", JChipKind.Ok)
                        Text("Aa", color = TextMain, fontSize = 15.sp, maxLines = 1)
                    }
                }
                // 命中区至少 48dp 高（原 padding 撑出约 30dp，太难点），role=Button
                // 让读屏播报成按钮而不是普通文字；文案本身区分展开/收起。
                Box(
                    Modifier
                        .clip(ChipShape)
                        .clickable(role = androidx.compose.ui.semantics.Role.Button) {
                            expanded = !expanded
                        }
                        .heightIn(min = 48.dp)
                        .padding(horizontal = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        if (expanded) "收起预览" else "展开预览",
                        color = AccentDeep,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                    )
                }
            }
            if (expanded) {
                Spacer(Modifier.height(8.dp))
                Column(Modifier.fillMaxWidth().clearAndSetSemantics { }) {
                    Text("对话正文（对话字号 + 行距）", color = TextDim, fontSize = 11.sp)
                    Spacer(Modifier.height(4.dp))
                    // 与 MdText 同口径：正文 15sp、行高 22sp，再乘对话字号与行距缩放；
                    // 全局字号已经由 LocalDensity 作用在 sp 上，这里不用重复乘。
                    Text(
                        "对话正文预览，第一行看字号大小。\n第二行看行距，拖行距滑块时两行间距会跟着变。",
                        color = TextMain,
                        fontSize = (15f * cfg.chatFontScale).sp,
                        lineHeight = (22f * cfg.chatFontScale * cfg.lineHeightScale).sp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(CardAlt, BubbleShape)
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                    )
                    Spacer(Modifier.height(8.dp))
                    Text("代码（代码字号）", color = TextDim, fontSize = 11.sp)
                    Spacer(Modifier.height(4.dp))
                    // 与对话页代码块（MdText CodeBox）同口径：13sp 等宽、行高 18sp、
                    // TextMain 纯色无语法高亮。字号要乘 codeFontScale×chatFontScale：
                    // 真实代码块在 ChatFontScale 内，LocalDensity.fontScale 已带对话
                    // 字号，CodeBox 再乘代码字号，两项叠乘才是对话页的实际大小；
                    // 预览不在那层密度里，少乘一项就会比真实代码小一截。
                    Text(
                        "// 主题预览\nval theme = \"机枢\"\napplyTheme(theme)",
                        color = TextMain,
                        fontSize = (13f * cfg.codeFontScale * cfg.chatFontScale).sp,
                        lineHeight = (18f * cfg.codeFontScale * cfg.chatFontScale).sp,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(CardAlt, ChipShape)
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                    )
                }
            }
        }
    }
}

/** 主题页各组的就地反馈：成功绿字、失败红字，说明全文显示不省略。 */
@Composable
private fun ThemeFeedback(msg: String, isError: Boolean = false) {
    if (msg.isBlank()) return
    Text(
        msg,
        color = if (isError) Danger else AccentDeep,
        fontSize = 12.5.sp,
        lineHeight = 17.sp,
        modifier = Modifier.padding(top = 6.dp, bottom = 4.dp),
    )
}

@Composable
private fun ThemeSection(app: AppState) {
    val cfg = app.themeConfig
    val systemDark = androidx.compose.foundation.isSystemInDarkTheme()
    val dark = cfg.resolvedDark(systemDark)
    val accent = cfg.accentArgbFor(dark)
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current

    var saveName by remember { mutableStateOf("") }
    var pendingOverwrite by remember { mutableStateOf<String?>(null) }
    var pendingDelete by remember { mutableStateOf<NamedTheme?>(null) }
    var importInput by remember { mutableStateOf("") }
    var codeError by remember { mutableStateOf("") }

    // 各组成功反馈绑产生它时的（配置, 实际明暗）快照：之后配置或明暗一变
    // （拖滑块、点色板、套预设、系统切深色……）文案自动过期隐藏，不再挂着
    // 「已整组恢复默认 / 已应用某色 / 已复制当前主题码」误导。快照在赋值时
    // 现读 app.themeConfig，所以套用/导入这类先改配置再写反馈的也对得上。
    var saveMsg by remember { mutableStateOf("") }
    var saveMsgAt by remember { mutableStateOf<Pair<ThemeConfig, Boolean>?>(null) }
    var hexMsg by remember { mutableStateOf("") }
    var hexMsgAt by remember { mutableStateOf<Pair<ThemeConfig, Boolean>?>(null) }
    var layoutMsg by remember { mutableStateOf("") }
    var layoutMsgAt by remember { mutableStateOf<Pair<ThemeConfig, Boolean>?>(null) }
    var codeMsg by remember { mutableStateOf("") }
    var codeMsgAt by remember { mutableStateOf<Pair<ThemeConfig, Boolean>?>(null) }
    fun feedbackSnapshot(): Pair<ThemeConfig, Boolean> =
        app.themeConfig to app.themeConfig.resolvedDark(systemDark)
    fun setSaveMsg(msg: String) { saveMsg = msg; saveMsgAt = feedbackSnapshot() }
    fun setHexMsg(msg: String) { hexMsg = msg; hexMsgAt = feedbackSnapshot() }
    fun setLayoutMsg(msg: String) { layoutMsg = msg; layoutMsgAt = feedbackSnapshot() }
    fun setCodeMsg(msg: String) { codeMsg = msg; codeMsgAt = feedbackSnapshot() }
    val feedbackNow = cfg to dark

    // 分组白卡（与管理中心一级/子页统一口径）：每组各自成卡落在灰底上。
    // ① 预设主题放最前：多数人挑一套就走，一键动作不该埋在预览和滑块后面
    JFlatSection(title = "预设主题") {
        JHint("点一套立刻套用：明暗模式、主色、圆角、卡片高光和栏板玻璃一起换；字号、行距、代码字号这些阅读参数保留你的微调，另一明暗的主色也不动。顶部预览条点「展开预览」能看对话与代码效果。")
        val selectedPreset = themePresets.indexOfFirst { cfg.matchesPreset(it) }
        JSegmented(
            items = themePresets.map { it.name },
            selectedIndex = selectedPreset,
            onSelect = { app.applyPreset(themePresets[it]) },
            modifier = Modifier.padding(top = 8.dp),
        )
        val modified = app.presetModified()
        when {
            selectedPreset >= 0 -> {
                val p = themePresets[selectedPreset]
                ThemeFeedback("当前完整套用「${p.name}」：${p.desc}")
            }
            modified != null -> {
                Text(
                    "基于「${modified.name}」已修改",
                    color = Warn,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(top = 8.dp),
                )
                JHint("你微调过「${modified.name}」覆盖的项（模式、主色、圆角、卡片高光或栏板玻璃），所以现在不算完整套用该预设。重新点一次「${modified.name}」可恢复预设原样，你的字号行距微调仍会保留。")
            }
            else -> JHint("当前是自定义组合，没有完整套用任何一套预设。")
        }
        Spacer(Modifier.height(4.dp))
    }

    // ② 我的主题：多槽命名保存，覆盖要确认，删除要确认，每行可套用/复制码/删除
    JFlatSection(title = "我的主题") {
        JHint("把当前整套主题存成命名槽，可以多存几套来回换；每一行都能套用、复制主题码或删除。旧版存的那一套已经自动迁进来，不用重新存。")
        Spacer(Modifier.height(6.dp))
        JInput(
            label = "新主题名字（可不填，不填自动起名）",
            value = saveName,
            onChange = { saveName = it; setSaveMsg("") },
            placeholder = "比如：夜里看的",
            modifier = Modifier.fillMaxWidth(),
        )
        JButton(
            "保存当前主题", kind = JBtn.Secondary, small = true,
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            onClick = {
                val name = normalizeThemeName(saveName).ifBlank { nextAutoThemeName(app.savedThemes) }
                if (app.savedThemes.any { it.name == name }) {
                    pendingOverwrite = name
                } else if (app.saveTheme(name)) {
                    setSaveMsg("已保存「$name」，在下面列表里随时套用。")
                    saveName = ""
                }
            },
        )
        ThemeFeedback(if (saveMsgAt == feedbackNow) saveMsg else "")
        if (app.savedThemes.isEmpty()) {
            JHint("还没有存过主题。调好一套后，在上面起名保存。")
        } else {
            app.savedThemes.forEachIndexed { i, theme ->
                if (i > 0) JDivider()
                val savedCfg = theme.config(fallbackBarGlass = app.glassCfg)
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (savedCfg != null) {
                        // 明/暗两份主色各一个小圆点，一眼看出这套的配色
                        Box(
                            Modifier.size(14.dp).clip(CircleShape)
                                .background(Color(savedCfg.accentLightArgb))
                                .border(1.dp, Line, CircleShape)
                        )
                        Spacer(Modifier.width(4.dp))
                        Box(
                            Modifier.size(14.dp).clip(CircleShape)
                                .background(Color(savedCfg.accentDarkArgb))
                                .border(1.dp, Line, CircleShape)
                        )
                        Spacer(Modifier.width(10.dp))
                    }
                    Column(Modifier.weight(1f)) {
                        Text(theme.name, color = TextMain, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                        Text(
                            if (savedCfg == null) {
                                "这套存档已损坏，套用不了，可以删除后重新保存。"
                            } else {
                                "${savedCfg.mode.label} · 浅主色 ${hexOfArgb(savedCfg.accentLightArgb)} · " +
                                    "深主色 ${hexOfArgb(savedCfg.accentDarkArgb)} · " +
                                    "圆角 ${"%.2f".format(savedCfg.radiusScale)}× · " +
                                    if (theme.code.startsWith(THEME_CODE_PREFIX)) {
                                        "栏板玻璃 二级页${if (savedCfg.barGlassTop) "开" else "关"}、" +
                                            "对话页${if (savedCfg.barGlassChat) "开" else "关"}、" +
                                            "不透明度 ${(savedCfg.barGlassAlpha * 100).toInt()}%"
                                    } else {
                                        "旧版存档不含栏板玻璃，套用时保留当前栏板设置"
                                    }
                            },
                            color = TextDim,
                            fontSize = 12.5.sp,
                            lineHeight = 17.sp,
                        )
                    }
                }
                Row(
                    Modifier.fillMaxWidth().padding(bottom = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    JButton(
                        "套用", kind = JBtn.Secondary, small = true,
                        enabled = savedCfg != null,
                        onClick = {
                            setSaveMsg(if (app.applySavedTheme(theme)) {
                                if (theme.code.startsWith(THEME_CODE_PREFIX)) {
                                    "已套用「${theme.name}」，模式、双主色和栏板玻璃都已生效。"
                                } else {
                                    "已套用「${theme.name}」。这是旧版存档，不含栏板玻璃，已保留你当前的栏板设置。"
                                }
                            } else {
                                "「${theme.name}」存档已损坏，套用失败，当前主题没变。"
                            })
                        },
                    )
                    JButton(
                        "复制码", kind = JBtn.Ghost, small = true,
                        onClick = {
                            clipboard.setText(androidx.compose.ui.text.AnnotatedString(theme.code))
                            setSaveMsg("已复制「${theme.name}」的主题码，粘贴给别人就能导入同一套。")
                        },
                    )
                    JButton(
                        "删除", kind = JBtn.Danger, small = true,
                        onClick = { pendingDelete = theme },
                    )
                }
            }
        }
        Spacer(Modifier.height(4.dp))
    }

    // 覆盖确认：同名保存绝不静默覆盖
    pendingOverwrite?.let { name ->
        JAlertDialog(
            onDismissRequest = { pendingOverwrite = null },
            containerColor = Card,
            shape = CardShape,
            title = { Text("覆盖「$name」？", color = TextMain, fontSize = 18.sp, fontWeight = FontWeight.Normal) },
            text = {
                JHint("已经有一套叫「$name」的主题。保存会用当前配置覆盖它，原来那套找不回来。想两套都留，取消后换个名字再保存。")
            },
            confirmButton = {
                JDialogTextButton(onClick = {
                    if (app.saveTheme(name, overwrite = true)) {
                        setSaveMsg("已用当前配置覆盖「$name」。")
                        saveName = ""
                    }
                    pendingOverwrite = null
                }) { Text("覆盖保存", color = Danger) }
            },
            dismissButton = {
                JDialogTextButton(onClick = { pendingOverwrite = null }) { Text("取消", color = TextSub) }
            },
        )
    }
    pendingDelete?.let { theme ->
        JAlertDialog(
            onDismissRequest = { pendingDelete = null },
            containerColor = Card,
            shape = CardShape,
            title = { Text("删除「${theme.name}」？", color = TextMain, fontSize = 18.sp, fontWeight = FontWeight.Normal) },
            text = {
                JHint("删掉后这套存档找不回来。当前正在用的主题不受影响，只是以后不能再一键套用这一套。")
            },
            confirmButton = {
                JDialogTextButton(onClick = {
                    app.deleteTheme(theme.name)
                    setSaveMsg("已删除「${theme.name}」。")
                    pendingDelete = null
                }) { Text("删除", color = Danger) }
            },
            dismissButton = {
                JDialogTextButton(onClick = { pendingDelete = null }) { Text("取消", color = TextSub) }
            },
        )
    }

    // ③ 明暗与主色：一组决策（先定底再定色），收进同一段
    JFlatSection(title = "明暗与主色") {
        Text("明暗模式", color = TextMain, fontSize = 15.sp, fontWeight = FontWeight.Medium)
        JSegmented(
            items = listOf("浅色", "深色", "跟随系统"),
            selectedIndex = cfg.mode.ordinal,
            onSelect = { app.applyThemeConfig(cfg.copy(mode = ThemeMode.entries[it])) },
            modifier = Modifier.padding(top = 8.dp),
        )
        JHint(
            when (cfg.mode) {
                ThemeMode.SYSTEM ->
                    "跟随系统：系统开深色模式这里就深色，关了就浅色。现在系统是${if (systemDark) "深色" else "浅色"}，所以当前实际显示${if (dark) "深色" else "浅色"}。"
                ThemeMode.LIGHT -> "固定浅色，不随系统变化。想让它跟着系统走，选「跟随系统」。"
                ThemeMode.DARK -> "固定深色，不随系统变化。想让它跟着系统走，选「跟随系统」。"
            }
        )
        Spacer(Modifier.height(8.dp))
        JDivider()
        Text(
            "主色（${if (dark) "深色" else "浅色"}时）",
            color = TextMain, fontSize = 15.sp, fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(top = 10.dp),
        )
        JHint(
            "明暗各记一份主色：现在改的是${if (dark) "深色" else "浅色"}那份（当前 ${hexOfArgb(accent)}），" +
                "切到${if (dark) "浅色" else "深色"}还是它自己原来那份（${hexOfArgb(cfg.accentArgbFor(!dark))}），不会互相冲掉。"
        )
        val presets = listOf(
            0xFF00A870.toInt(), 0xFF3B82F6.toInt(), 0xFF8B5CF6.toInt(),
            0xFFF59E0B.toInt(), 0xFFEF4444.toInt(), 0xFF06B6D4.toInt(),
            0xFFEC4899.toInt(), 0xFF14B8A6.toInt(), 0xFF6366F1.toInt(),
            0xFF84CC16.toInt(), 0xFFF97316.toInt(), 0xFF94A3B8.toInt(),
        )
        // 色板整行均布：原来固定间距左贴、右侧空一大截；SpaceBetween 让
        // 首尾圆点与卡内边距对齐，圆点加大到 38dp 好点。
        Column(
            Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 4.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            presets.chunked(6).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    row.forEach { argb ->
                        val selected = argb == accent
                        // 视觉 38dp 圆点不变，命中区扩 48dp（布局仍占 38，行高/均布不动）
                        Box(Modifier.touchTarget48(38.dp, 38.dp), contentAlignment = Alignment.Center) {
                            Box(
                                Modifier
                                    .size(48.dp)
                                    .clearAndSetSemantics { }
                                    .clip(CircleShape)
                                    .clickable(
                                        interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                                        indication = null,
                                    ) { app.applyThemeConfig(cfg.withAccent(dark, argb)) }
                            )
                            Box(
                                Modifier
                                    .size(38.dp)
                                    .clip(CircleShape)
                                    .background(Color(argb))
                                    .border(if (selected) 2.5.dp else 1.dp, if (selected) TextMain else Line, CircleShape)
                                    .clickable { app.applyThemeConfig(cfg.withAccent(dark, argb)) }
                            )
                        }
                    }
                }
            }
        }
        // 输入框回填当前色：打开就看得见现在是什么色，改哪一位都心里有数；
        // 主色从别处变了（点色板/套预设）输入框跟着刷新。
        var hexInput by remember(accent) { mutableStateOf(hexOfArgb(accent)) }
        var hexError by remember(accent) { mutableStateOf("") }
        JInput(
            label = "自定义主色（#RRGGBB）",
            value = hexInput,
            onChange = { hexInput = it; hexError = ""; setHexMsg("") },
            placeholder = "#7C4DFF",
            isError = hexError.isNotEmpty(),
            modifier = Modifier.fillMaxWidth(),
        )
        ThemeFeedback(hexError, isError = true)
        Row(
            Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            JButton(
                "应用自定义色", kind = JBtn.Secondary, small = true,
                modifier = Modifier.weight(1f),
                onClick = {
                    val parsed = parseHexColorDetailed(hexInput)
                    if (parsed.argb != null) {
                        app.applyThemeConfig(cfg.withAccent(dark, parsed.argb))
                        setHexMsg("已应用 ${hexOfArgb(parsed.argb)} 到${if (dark) "深色" else "浅色"}主色。")
                    } else {
                        hexError = parsed.error ?: "这个颜色填得不对，格式是 #RRGGBB，比如 #7C4DFF。"
                        setHexMsg("")
                    }
                },
            )
            JButton(
                "填回当前色", kind = JBtn.Ghost, small = true,
                modifier = Modifier.weight(1f),
                onClick = {
                    hexInput = hexOfArgb(accent)
                    hexError = ""
                },
            )
        }
        ThemeFeedback(if (hexMsgAt == feedbackNow) hexMsg else "")
    }

    // ④ 栏板玻璃：二级页顶栏（一块）/对话页顶栏（单独）两个开关 + 共用强度（无底栏）。
    // 与下面的「卡片高光」是两回事：那个是卡片表面的高光层，这个是栏板的半透明。
    JFlatSection(title = "栏板玻璃") {
        val glass = app.glassCfg
        JHint("栏板玻璃属于主题配置：套预设、存我的主题、分享主题码都会带上它。")
        JSwitchRow(
            title = "顶栏玻璃（二级页）",
            subtitle = "半透明顶栏 + 底部渐变，内容从栏下滚过",
            checked = glass.top,
            onChange = { app.applyGlass(glass.copy(top = it)) },
        )
        JDivider()
        JSwitchRow(
            title = "对话页顶栏玻璃",
            subtitle = "消息从顶栏与任务卡下滚过；关闭即还原",
            checked = glass.chat,
            onChange = { app.applyGlass(glass.copy(chat = it)) },
        )
        JDivider()
        JRangeRow(
            title = "玻璃不透明度",
            value = glass.alpha,
            valueRange = 0.5f..1f,
            onChange = { app.applyGlass(glass.copy(alpha = it)) },
            valueText = "${(glass.alpha * 100).toInt()}%",
            defaultValue = 0.88f,
            onReset = { app.applyGlass(glass.copy(alpha = 0.88f)) },
        )
        JHint("越低越透（下限 50% 保证文字可读）；100% = 不透明。各顶栏共用这一档强度。它和下面「卡片高光」是两回事：这个管顶栏半透明，那个管卡片表面反光。")
        Spacer(Modifier.height(6.dp))
    }

    // ⑤ 文字与布局：缩放滑块一组；卡片高光属于表面质感，跟圆角放一起。
    // 每项偏离默认值时值旁出现「复位」，组头可整组恢复默认。
    val layoutModified = cfg.glassAlpha != 0.14f || cfg.radiusScale != 1f || cfg.fontScale != 1f ||
        cfg.chatFontScale != 1f || cfg.lineHeightScale != 1f || cfg.codeFontScale != 1f
    JFlatSection(
        title = "文字与布局",
        trailing = {
            if (layoutModified) {
                JTextButton(onClick = {
                    app.applyThemeConfig(
                        cfg.copy(
                            glassAlpha = 0.14f, radiusScale = 1f, fontScale = 1f,
                            chatFontScale = 1f, lineHeightScale = 1f, codeFontScale = 1f,
                        )
                    )
                    setLayoutMsg("已整组恢复默认：卡片高光 14%，圆角、字号、对话字号、行距、代码字号都是 1.00×。")
                }) {
                    Text("整组恢复默认", color = AccentDeep, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
                }
            }
        },
    ) {
        JHint("每项滑块偏离默认值时，数值旁会出现「复位」，点一下只恢复那一项；组标题右侧可整组恢复默认。")
        JRangeRow(
            title = "卡片高光",
            value = cfg.glassAlpha,
            valueRange = 0f..0.4f,
            onChange = { app.applyThemeConfig(cfg.copy(glassAlpha = it)) },
            valueText = "${(cfg.glassAlpha * 100).toInt()}%",
            defaultValue = 0.14f,
            onReset = { app.applyThemeConfig(cfg.copy(glassAlpha = 0.14f)) },
        )
        JDivider()
        JRangeRow(
            title = "圆角",
            value = cfg.radiusScale,
            valueRange = 0.5f..1.6f,
            onChange = { app.applyThemeConfig(cfg.copy(radiusScale = it)) },
            defaultValue = 1f,
            onReset = { app.applyThemeConfig(cfg.copy(radiusScale = 1f)) },
        )
        JDivider()
        JRangeRow(
            title = "字号",
            value = cfg.fontScale,
            valueRange = 0.85f..1.3f,
            onChange = { app.applyThemeConfig(cfg.copy(fontScale = it)) },
            defaultValue = 1f,
            onReset = { app.applyThemeConfig(cfg.copy(fontScale = 1f)) },
        )
        JDivider()
        JRangeRow(
            title = "对话字号",
            value = cfg.chatFontScale,
            valueRange = 0.8f..1.6f,
            onChange = { app.applyThemeConfig(cfg.copy(chatFontScale = it)) },
            valueText = "%.2f×".format(cfg.chatFontScale),
            defaultValue = 1f,
            onReset = { app.applyThemeConfig(cfg.copy(chatFontScale = 1f)) },
        )
        JDivider()
        JRangeRow(
            title = "行距",
            value = cfg.lineHeightScale,
            valueRange = 0.9f..1.5f,
            onChange = { app.applyThemeConfig(cfg.copy(lineHeightScale = it)) },
            defaultValue = 1f,
            onReset = { app.applyThemeConfig(cfg.copy(lineHeightScale = 1f)) },
        )
        JDivider()
        JRangeRow(
            title = "代码字号",
            value = cfg.codeFontScale,
            valueRange = 0.8f..1.5f,
            onChange = { app.applyThemeConfig(cfg.copy(codeFontScale = it)) },
            defaultValue = 1f,
            onReset = { app.applyThemeConfig(cfg.copy(codeFontScale = 1f)) },
        )
        ThemeFeedback(if (layoutMsgAt == feedbackNow) layoutMsg else "")
        Spacer(Modifier.height(6.dp))
    }

    // ⑥ 分享与导入：主题码复制/粘贴，导入先校验、失败说明原因且不动当前主题
    JFlatSection(title = "分享与导入") {
        JHint("主题码包含明暗模式、明暗两份主色、圆角、字号、行距、代码字号、卡片高光和栏板玻璃。复制发给别人，对方粘贴导入就能套用同一套。旧版主题码也能导入，只是没有栏板玻璃信息，会保留导入方当前的栏板设置。")
        JButton(
            "复制当前主题码", kind = JBtn.Secondary, small = true,
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            onClick = {
                clipboard.setText(androidx.compose.ui.text.AnnotatedString(app.currentThemeCode()))
                setCodeMsg("已复制当前主题码，粘贴到聊天或备忘录里就能分享。")
                codeError = ""
            },
        )
        Spacer(Modifier.height(8.dp))
        JInput(
            label = "导入主题码",
            value = importInput,
            onChange = { importInput = it; codeError = ""; setCodeMsg("") },
            placeholder = "粘贴 JiShuTheme:v2: 开头的整段码",
            singleLine = false,
            maxLines = 3,
            isError = codeError.isNotEmpty(),
            modifier = Modifier.fillMaxWidth(),
        )
        ThemeFeedback(codeError, isError = true)
        Row(
            Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            JButton(
                "从剪贴板粘贴", kind = JBtn.Ghost, small = true,
                modifier = Modifier.weight(1f),
                onClick = {
                    val text = clipboard.getText()?.text.orEmpty()
                    if (text.isBlank()) {
                        codeError = "剪贴板里没有文字。先复制一段主题码，再点粘贴。"
                        setCodeMsg("")
                    } else {
                        importInput = text
                        codeError = ""
                        setCodeMsg("已粘贴，确认无误后点「导入并套用」。")
                    }
                },
            )
            JButton(
                "导入并套用", kind = JBtn.Primary, small = true,
                modifier = Modifier.weight(1f),
                onClick = {
                    when (val result = app.importThemeCode(importInput)) {
                        is ThemeDecodeResult.Err -> {
                            codeError = result.reason
                            setCodeMsg("")
                        }
                        is ThemeDecodeResult.Ok -> {
                            codeError = ""
                            setCodeMsg(if (result.legacy) {
                                "已导入旧版主题码并套用。旧码不含栏板玻璃，已保留你当前的栏板设置；旧码的单主色已同时填入明暗两份，之后可以分别改。"
                            } else {
                                "已导入并套用这套主题，模式、明暗双主色和栏板玻璃都按主题码生效。"
                            })
                            importInput = ""
                        }
                    }
                },
            )
        }
        ThemeFeedback(if (codeMsgAt == feedbackNow) codeMsg else "")
        Spacer(Modifier.height(4.dp))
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
            .clip(ChipShape)
            .clickable { openUrl(ctx, url) }
            .padding(vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = TextMain, fontSize = 16.sp, modifier = Modifier.width(64.dp))
        Text(
            value,
            color = AccentDeep,
            fontSize = 12.5.sp,
            lineHeight = 17.sp,
            modifier = Modifier.weight(1f),
        )
        JChevron()
    }
}
