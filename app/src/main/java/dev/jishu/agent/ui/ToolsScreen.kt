package dev.jishu.agent.ui

import android.content.Intent
import android.provider.OpenableColumns
import android.provider.Settings
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Face
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Insights
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.jishu.agent.core.Risk
import dev.jishu.agent.core.estimateTokens
import dev.jishu.agent.mcp.McpTool
import dev.jishu.agent.core.McpServerConfig
import dev.jishu.agent.store.TeamTask
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.IconButton
import androidx.compose.material3.TextButton
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.Close
import dev.jishu.agent.tools.TeamTaskSpec
import dev.jishu.agent.gui.A11yBootstrap
import dev.jishu.agent.gui.A11yService
import dev.jishu.agent.core.Usage
import dev.jishu.agent.tools.SkillImporter
import dev.jishu.agent.tools.Skills
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 能力页：只放「主功能」四张卡，细节都收进各自卡片的二级菜单。
 *
 * 之前这一页把无障碍按钮、检查点、技能、工具清单全平铺出来，一屏看下来没有主次。
 * 现在每张卡先讲清「这一块能干什么」，点了才展开具体动作，每个动作后面都跟一句说明。
 */
@Composable
fun ToolsScreen(app: AppState, onOpenTab: (Int) -> Unit = {}) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    var report by remember { mutableStateOf("") }
    var busyA11y by remember { mutableStateOf(false) }
    // MCP 服务器管理：能力页是唯一入口（添加/编辑/停用都在这张卡里，设置页不再留一份）
    var editMcp by remember { mutableStateOf<McpServerConfig?>(null) }
    // 多 Agent 团队弹窗状态提升到页面级：卡片展开内容滚出屏幕时 Dialog 不该被带走
    var teamMapPicker by remember { mutableStateOf<String?>(null) }
    var teamShowDispatch by remember { mutableStateOf(false) }
    var probe by remember { mutableStateOf("") }
    // 技能导入：SAF 选文件是异步的，落盘后要刷新计数；失败原因就地回显在技能卡里
    var importingSkill by remember { mutableStateOf(false) }
    var skillMsg by remember { mutableStateOf("") }
    var skillMsgErr by remember { mutableStateOf(false) }
    var viewSkillName by remember { mutableStateOf("") }
    var viewSkillOpen by remember { mutableStateOf(false) }
    var newSkillOpen by remember { mutableStateOf(false) }
    // 技能超过 6 个时默认只铺前 6 格，其余折成一行「另有 N 个」
    var showAllSkills by remember { mutableStateOf(false) }
    // 记忆宫殿管理弹窗（查看/编辑/删除/导出长期记忆）
    var memoryOpen by remember { mutableStateOf(false) }
    // 自动沉淀开关的界面态：直接写 prefs 不触发重组，本地 state 让开关立刻跟手
    var autoMemory by remember { mutableStateOf(app.prefs.autoMemoryExtract) }
    // 记忆条数徽标：进页面读一次 + memoryVersion 变化（自动沉淀落库）时重读
    var memoryCount by remember { mutableStateOf(0) }
    LaunchedEffect(app.memoryVersion) {
        memoryCount = withContext(Dispatchers.IO) { runCatching { app.memory.all().size }.getOrDefault(0) }
    }
    var usageTick by remember { mutableStateOf(0) }
    var skills by remember { mutableStateOf(Skills.list(app.runtime()).map { it.first to it.second }) }
    // 有 root 才把「一键开启」摆出来，没 root 就老老实实引导去系统设置页
    var rootOk by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        app.refreshA11y()
        skills = Skills.list(app.runtime()).map { it.first to it.second }
        rootOk = withContext(Dispatchers.IO) { A11yBootstrap.hasRootCached() }
    }

    val uiTools = app.registry.specs.filter { it.name.startsWith("ui_") }

    val reloadSkills = {
        skills = Skills.list(app.runtime()).map { it.first to it.second }
    }

    /**
     * 选 .md / .zip 技能包。
     * MIME 刻意用通配：部分 ROM 没注册 text/markdown，指定类型会把 .md 直接灰掉选不中；
     * 真正的类型判断放在 SkillImporter 里按魔数+扩展名做。
     */
    val skillPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            importingSkill = true
            skillMsg = ""
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val dn = runCatching {
                        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                            ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
                    }.getOrNull()
                    SkillImporter.import(ctx, uri, dn)
                }
            }
            importingSkill = false
            res.onSuccess {
                skillMsgErr = false
                skillMsg = if (it.overwrote) "已更新技能：${it.name}" else "已导入技能：${it.name}"
                reloadSkills()
            }.onFailure {
                skillMsgErr = true
                skillMsg = "导入失败：${it.message ?: it.javaClass.simpleName}"
            }
        }
    }

    if (memoryOpen) {
        MemoryManagerDialog(app = app, onClose = { memoryOpen = false })
    }

    if (viewSkillOpen) {
        val target = viewSkillName
        SkillViewDialog(
            name = target,
            onClose = { viewSkillOpen = false },
            onDelete = {
                scope.launch {
                    val ok = withContext(Dispatchers.IO) {
                        runCatching { SkillImporter.delete(app.ctx, target) }.getOrDefault(false)
                    }
                    skillMsgErr = !ok
                    skillMsg = if (ok) "已删除技能：$target" else "删除失败：$target"
                    reloadSkills()
                    viewSkillOpen = false
                }
            },
        )
    }

    if (newSkillOpen) {
        SkillNewDialog(
            onClose = { newSkillOpen = false },
            onSave = { n, body ->
                newSkillOpen = false
                scope.launch {
                    val res = withContext(Dispatchers.IO) {
                        runCatching { SkillImporter.create(app.ctx, n, body) }
                    }
                    res.onSuccess {
                        skillMsgErr = false
                        skillMsg = if (it.overwrote) "已更新技能：${it.name}" else "已创建技能：${it.name}"
                        reloadSkills()
                    }.onFailure {
                        skillMsgErr = true
                        skillMsg = "保存失败：${it.message ?: it.javaClass.simpleName}"
                    }
                }
            },
        )
    }

    // 伪玻璃叠层：内容占满整页、从半透明顶栏下面滚过；顶栏 zIndex 浮在上层。
    // 顶部留白 = 实测栏高 + 10dp 呼吸位（contentPadding 跟着内容滚，不留死区）。
    Box(Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        // 初值给 84dp 估高：首帧就按近似栏高留白，onSizeChanged 实测后校正，避免进页跳一下
        var headerPx by remember { mutableStateOf(with(density) { 84.dp.roundToPx() }) }
        JHeader(
            title = "能力",
            subtitle = "${app.registry.specs.size} 个工具 · ${skills.size} 个技能 · " +
                when {
                    app.shell.a11yReady -> "无障碍已就绪"
                    // 「已启用·未连接」对外行话：用户只关心能不能用、不能用的原因是什么
                    app.shell.a11yEnabled -> "无障碍服务待唤醒"
                    else -> "无障碍未开启"
                },
            subtitleColor = if (app.shell.a11yReady) TextDim else Warn,
            // 玻璃开关关 = tint 不透明，叠层布局退化成与旧版视觉一致
            barAlpha = dev.jishu.agent.core.headerBarAlpha(app.glassCfg.top, app.glassCfg.alpha),
            fadeBottom = app.glassCfg.top,
            modifier = Modifier
                .align(Alignment.TopStart)
                .zIndex(1f)
                .onSizeChanged { headerPx = it.height },
        )
        LazyColumn(
            Modifier.fillMaxSize(),
            state = app.toolsList,
            contentPadding = PaddingValues(
                start = 16.dp, end = 16.dp,
                top = with(density) { headerPx.toDp() } + 10.dp,
                bottom = 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {

        /* ===== 第一段：能做什么（可点的能力卡） ===== */
        /* ---------- 主功能 1：界面操作 ---------- */
        item {
            CapabilityCard(
                icon = Icons.Outlined.TouchApp,
                title = "界面操作",
                tint = CapTint.Action,
                desc = "像人一样看屏幕、点控件、打字。靠无障碍服务，所有 app 通用。",
                badge = {
                    when {
                        app.shell.a11yReady -> JChip("已就绪", AccentDeep, AccentSoft)
                        app.shell.a11yEnabled -> JChip("待唤醒", Warn, WarnSoft)
                        else -> JChip("未开启", Warn, WarnSoft)
                    }
                },
                expanded = app.shell.toolsExpanded == "ui",
                onToggle = { app.shell.toolsExpanded = if (app.shell.toolsExpanded == "ui") null else "ui" },
            ) {
                if (!app.shell.a11yReady) {
                    if (app.shell.a11yEnabled) {
                        // 走到这里 = 设置项还在、服务进程没起来（见 A11yService.state 的三源判定）。
                        // 两种可能：刚绑定还在连（等一下就好）、被系统回收了（要重新唤醒）。
                        // 有 root 时直接给唤醒，不让人去系统页找——设置项本来就勾着，去找什么也找不到。
                        JMonoHint(
                            "系统里本服务是开着的，但服务进程没连上。" +
                                if (rootOk) "多半是被系统回收了，点下面「唤醒服务」即可，不用去系统设置。"
                                else "刚开完/刚升级请等两三秒再点「重新检查状态」；仍不行就到系统设置里关掉再开一次。",
                            Warn,
                        )
                    }
                    // 有 root 就只给「一键开启」这一条路；没 root 才退回系统设置页。
                    // 两个开启入口并排摆着，用户反而要犹豫点哪个。
                    if (rootOk) {
                        MenuRow(
                            "唤醒服务",
                            if (busyA11y) "正在写入系统设置…"
                            else "重新下发启用设置让系统重连服务。已在列表里就只重写一遍；覆盖升级被踢掉的话会补回来，不动你已开的其它服务",
                            enabled = !busyA11y,
                        ) {
                            busyA11y = true
                            report = ""
                            scope.launch {
                                val msg = withContext(Dispatchers.IO) {
                                    runCatching { A11yBootstrap.enableViaRoot() }
                                        .getOrElse { "失败：${it.message ?: it.javaClass.simpleName}" }
                                }
                                delay(1200)
                                app.refreshA11y()
                                report = when {
                                    app.shell.a11yReady -> "服务已连上，可以操作界面了"
                                    // 设置项在、进程没起：refreshA11y 还在后台连探三次，这里别把话说死
                                    app.shell.a11yEnabled -> "设置已写入，服务正在连接（后台会再探测约 1 秒）… · $msg"
                                    else -> msg
                                }
                                busyA11y = false
                            }
                        }
                    } else {
                        MenuRow(
                            "打开系统无障碍设置",
                            "没检测到 root，只能手动开：找到「机枢」打开，系统绑定要几秒，回来点「重新检查状态」",
                        ) {
                            runCatching {
                                ctx.startActivity(
                                    Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }
                        }
                    }
                    MenuRow(
                        "重新检查状态",
                        "刚在系统页开完 / 系统刚绑定完，点这里重新检测一次",
                    ) {
                        app.refreshA11y()
                        report = when {
                            app.shell.a11yReady -> "服务连接正常"
                            app.shell.a11yEnabled -> "设置是开着的，服务还没连上；正在后台重探，稍等一下状态会自己变"
                            else -> "系统里没开：请在下方开启"
                        }
                    }
                } else {
                    MenuRow(
                        "读屏自检",
                        "dump 当前屏幕的控件树，验证真能看到别的 app 而不是只有自己",
                    ) {
                        Log.d("JiShuSelfTest", "读屏自检 点击触发")
                        val r = runCatching {
                            val svc = A11yService.instance
                            if (svc == null) "已绑定但实例为空，稍等 1 秒再试"
                            else svc.dumpTree(18).lines().take(20).joinToString("\n")
                        }
                        probe = r.getOrElse { e ->
                            "自检失败：" + (e.message ?: e.javaClass.simpleName)
                        }
                        Log.d("JiShuSelfTest", "probe=" + probe.take(80))
                    }
                    MenuRow(
                        "重新检查状态",
                        "切到后台再回来，或系统刚绑定完，点这里重新检测",
                    ) {
                        app.refreshA11y()
                        report = when {
                            app.shell.a11yReady -> "服务连接正常"
                            app.shell.a11yEnabled -> "设置是开着的，服务还没连上；正在后台重探，稍等一下状态会自己变"
                            else -> "系统里没开：请在下方开启"
                        }
                    }
                    MenuRow(
                        "关闭服务",
                        "去系统设置里关掉，机枢将只能跑命令和读写文件",
                    ) {
                        runCatching {
                            ctx.startActivity(
                                Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                    }
                }
                MenuRow(
                    "虚拟屏",
                    "开一块第二屏，把应用丢进去跑，主屏不受影响；能截图能按坐标点",
                ) { onOpenTab(7) }
                MenuRow(
                    "终端",
                    "手动敲 shell 命令的交互终端（原底栏页降级到这里）；日常直接跟机枢说就行",
                ) { onOpenTab(8) }
                MenuRow(
                    "共 ${uiTools.size} 个界面工具",
                    uiTools.take(6).joinToString(" / ") { it.name },
                )
                if (report.isNotBlank()) JMonoHint(report, if (report.startsWith("失败") || report.startsWith("已就绪") || report.startsWith("服务")) TextSub else TextDim)
                if (probe.isNotBlank()) JMonoHint(probe)
            }
        }

        /* ---------- 脚本库：从「界面操作」菜单里提出来独立成卡 ---------- */
        item {
            // 之前藏在「界面操作」展开菜单的最后一行，没人会翻到那儿。
            // 卡片右上角直接给脚本数，展开就能跑最近用过的脚本。
            val list = remember(app.script.scriptsVersion) { app.scripts.list() }
            CapabilityCard(
                icon = Icons.Outlined.PlayCircle,
                title = "脚本库",
                tint = CapTint.Action,
                desc = "把点击流程存成脚本，点一下就重放",
                badge = { JChip(if (list.isEmpty()) "暂无脚本" else "${list.size} 个脚本", TextSub, CardAlt) },
                expanded = app.shell.toolsExpanded == "script",
                onToggle = { app.shell.toolsExpanded = if (app.shell.toolsExpanded == "script") null else "script" },
            ) {
                if (list.isEmpty()) {
                    MenuRow("还没有脚本", "进脚本库手写一套，或让模型用 script_save 存下来") { onOpenTab(4) }
                } else {
                    val idle = app.script.runningScript == null
                    JTwoCol(list.sortedByDescending { it.lastRunAt }.take(6)) { sc ->
                        val running = app.script.runningScript == sc.name
                        val ok = sc.lastStatus.startsWith("ok")
                        JTile(
                            title = sc.name,
                            onCard = true,   // 在 CapabilityCard 的白卡内部，用 CardAlt 浅灰底
                            // 元信息只留一个数字，失败原因太长会顶掉整格的标题行
                            meta = when {
                                running -> "运行中…"
                                sc.runCount <= 0 -> "还没跑过"
                                else -> "跑 ${sc.runCount} 次"
                            },
                            value = when {
                                running -> "▶"
                                sc.runCount <= 0 -> null
                                ok -> "成功"
                                else -> "失败"
                            },
                            valueColor = if (ok || running) AccentDeep else Danger,
                            selected = running,
                            // 有脚本在跑时不给点：并发跑两套点击流程会互相抢屏幕
                            onClick = if (idle) ({ app.runScript(sc) }) else null,
                        )
                    }
                    MenuRow("打开脚本库", "管理 / 编辑 / 查看运行日志") { onOpenTab(4) }
                }
            }
        }

        /* ---------- 角色卡（模块四） ---------- */
        item {
            CapabilityCard(
                icon = Icons.Outlined.Face,
                title = "角色",
                tint = CapTint.Persona,
                desc = "角色卡：人设 / 世界书 / 剧情记忆，会话可绑定",
                badge = { JChip(if (app.chars.characters.isEmpty()) "暂无角色" else "${app.chars.characters.size} 个角色", TextSub, CardAlt) },
                expanded = app.shell.toolsExpanded == "character",
                onToggle = { app.shell.toolsExpanded = if (app.shell.toolsExpanded == "character") null else "character" },
            ) {
                if (app.chars.characters.isEmpty()) {
                    MenuRow("还没有角色", "新建一张角色卡，或从剪贴板导入 JSON") { onOpenTab(5) }
                } else {
                    JTwoCol(app.chars.characters.take(6)) { c ->
                        val active = app.chars.activeCharacterId == c.id
                        JTile(
                            title = c.avatar + " " + c.name,
                            onCard = true,   // 在 CapabilityCard 的白卡内部
                            meta = c.description.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty(),
                            value = if (active) "✓ 已绑定" else null,
                            valueColor = AccentDeep,
                            selected = active,
                            onClick = { app.chars.setActiveCharacter(if (active) "" else c.id) },
                        )
                    }
                    // 这里原来有两条都跳角色页（「另有 N 个角色」和「打开角色管理」），
                    // 点了结果一样，纯重复。合并成一条，多的数量并进副标题。
                    MenuRow(
                        "打开角色管理",
                        if (app.chars.characters.size > 6)
                            "另有 ${app.chars.characters.size - 6} 个 · 新建 / 编辑 / 导入导出"
                        else "新建 / 编辑 / 导入导出",
                    ) { onOpenTab(5) }
                }
            }
        }

        /* ---------- 主功能 5：多 Agent 团队 ---------- */
        item {
            val teamActive = app.teamTasks.count {
                it.status in setOf(TeamTask.STATUS_PENDING, TeamTask.STATUS_RUNNING, TeamTask.STATUS_REVIEWED)
            }
            CapabilityCard(
                icon = Icons.Filled.AccountTree,
                title = "多 Agent 团队与 Git",
                tint = CapTint.Dev,
                desc = "一个项目里派多个子 Agent 并行干活：各自在独立 git 分支上改代码，" +
                    "干完进待审查队列，你逐个看过再合并回主对话。git 分支隔离开关也在这里。",
                badge = {
                    JChip(
                        if (teamActive == 0) "空闲" else "$teamActive 个进行中",
                        if (teamActive == 0) TextSub else AccentDeep,
                        if (teamActive == 0) CardAlt else AccentSoft,
                    )
                },
                expanded = app.shell.toolsExpanded == "team",
                onToggle = { app.shell.toolsExpanded = if (app.shell.toolsExpanded == "team") null else "team" },
            ) {
                TeamSection(
                    app = app,
                    mapPicker = teamMapPicker,
                    onMapPicker = { teamMapPicker = it },
                    showDispatch = teamShowDispatch,
                    onShowDispatch = { teamShowDispatch = it },
                )
            }
        }

        /* ---------- 文件浏览器（参考 aimini 的文件页：双根目录树） ---------- */
        item {
            CapabilityCard(
                icon = Icons.Outlined.FolderOpen,
                title = "文件管理",
                tint = CapTint.Dev,
                desc = "图形化管理私有目录：工作区项目 + 容器 Rootfs 双根浏览，" +
                    "支持搜索、文本预览、APK 安装、重命名 / 删除、新建文件夹。",
                badge = { JChip("双根", TextSub, CardAlt) },
                expanded = false,
                onToggle = { onOpenTab(6) },
            ) {}
        }

        /* ---------- 主功能 3：改动回滚 ---------- */
        // 这张卡原来叫「文件与检查点」，图标是文件夹，说明写「读写手机上的文件」——
        // 三样全都指向「文件管理」，而上一层已经有一张「文件管理」卡了。
        // 它实际只干一件事：把本会话写过的文件恢复成改之前的样子。
        // 所以名字、图标、说明统一按「撤销」来写，别再跟浏览文件混在一起。
        item {
            CapabilityCard(
                icon = Icons.Outlined.Restore,
                title = "改动回滚",
                tint = CapTint.Sys,
                desc = "改错了能退回去。每次写文件前自动备份，一键恢复成本轮之前的样子。",
                badge = { JChip("本会话", TextSub, CardAlt) },
                expanded = app.shell.toolsExpanded == "fs",
                onToggle = { app.shell.toolsExpanded = if (app.shell.toolsExpanded == "fs") null else "fs" },
            ) {
                MenuRow(
                    "回滚最近一批改动",
                    "把本会话最近一次批量写入的文件恢复成改之前的样子：改过的还原，新建的删掉。" +
                        "检查点只留在本会话，换会话不通用；正在跑的时候不能回滚",
                ) {
                    app.rewind()
                    report = app.shell.notice
                }
            }
        }

        /* ---------- 主功能 4：技能与记忆 ---------- */
        item {
            CapabilityCard(
                icon = Icons.Outlined.AutoAwesome,
                title = "技能与记忆",
                tint = CapTint.Skill,
                desc = "把做法写成 SKILL.md 放进目录，我下次遇到同类任务就按你的写法来。",
                badge = { JChip("${skills.size} 个技能", TextSub, CardAlt) },
                expanded = app.shell.toolsExpanded == "skill",
                onToggle = { app.shell.toolsExpanded = if (app.shell.toolsExpanded == "skill") null else "skill" },
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(top = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    JButton(
                        text = if (importingSkill) "导入中…" else "导入技能",
                        modifier = Modifier.weight(1f),
                        kind = JBtn.Secondary,
                        small = true,
                        enabled = !importingSkill,
                    ) { skillPicker.launch(arrayOf("*/*")) }
                    JButton(
                        text = "新建技能",
                        modifier = Modifier.weight(1f),
                        kind = JBtn.Ghost,
                        small = true,
                    ) { newSkillOpen = true }
                }
                if (skillMsg.isNotBlank()) {
                    JMonoHint(
                        skillMsg,
                        color = if (skillMsgErr) Danger else AccentDeep,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
                JHint("支持 .md 单文件或含 SKILL.md 的 .zip，导入即生效。")
                if (skills.isEmpty()) {
                    MenuRow("暂无技能", "点上面的「导入技能」，或自己写一个")
                } else {
                    // 技能是同构集合（名字 + 一句说明，点了看全文）：两列方格，
                    // 一行放两个。原来每个技能占一整行且没有数量上限，技能一多
                    // 这张卡展开后能顶掉两屏。
                    JTwoCol(if (showAllSkills) skills else skills.take(6)) { (name, desc) ->
                        JTile(
                            title = name,
                            onCard = true,   // 在 CapabilityCard 的白卡内部
                            meta = desc.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty(),
                            onClick = { viewSkillName = name; viewSkillOpen = true },
                        )
                    }
                    if (!showAllSkills && skills.size > 6) {
                        MenuRow("另有 ${skills.size - 6} 个技能", "展开查看全部") { showAllSkills = true }
                    }
                }
                // 不可点、无状态的一句话，压成单行说明；原来带一整句原理说明占两行
                JInfoRow("note 跨会话记事")

                /* ---- 记忆宫殿：长期记忆的管理与自动沉淀 ---- */
                JGroupLabel("记忆宫殿")
                MenuRow(
                    "长期记忆（$memoryCount 条）",
                    "我记下的偏好、事实与项目约定。点开可搜索、编辑、删除、导出备份",
                ) { memoryOpen = true }
                JSwitchRow(
                    title = "自动沉淀",
                    subtitle = "回合结束后自动提炼稳定事实入库（角色会话不记，敏感内容不记）。" +
                        "每次提炼是一次小额模型调用，默认关闭",
                    checked = autoMemory,
                    onChange = {
                        autoMemory = it
                        app.prefs.autoMemoryExtract = it
                    },
                )
            }
        }

        /* ---------- MCP（常驻显示：空态也要能点「+ 添加」，否则无配置时入口自锁） ---------- */
        item {
            val mcpNames = app.registry.namesWithPrefix("mcp_")
            CapabilityCard(
                icon = Icons.Outlined.Cloud,
                title = "MCP 外部工具",
                desc = "远程工具服务。连上后工具全部随请求发给模型，不做事前勾选——" +
                    "模型看得见才能用得上，省 token 不该以藏着能力为代价。",
                badge = {
                    JChip(
                        "${mcpNames.size} 个工具",
                        if (mcpNames.isEmpty()) TextSub else AccentDeep,
                        if (mcpNames.isEmpty()) CardAlt else AccentSoft,
                    )
                },
                expanded = app.shell.toolsExpanded == "mcp" || app.shell.toolsExpanded?.startsWith("mcp:") == true,
                onToggle = {
                    val on = app.shell.toolsExpanded == "mcp" || app.shell.toolsExpanded?.startsWith("mcp:") == true
                    app.shell.toolsExpanded = if (on) null else "mcp"
                },
            ) {
                Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (mcpNames.isEmpty()) "还没拉到工具，先「+ 添加」一个服务器或点下面「重新连接全部」"
                        else "这 ${mcpNames.size} 个工具每轮都会随请求发送",
                        color = if (mcpNames.isEmpty()) TextDim else AccentDeep,
                        fontSize = 11.sp,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { editMcp = McpServerConfig() }) {
                        Text("+ 添加", color = AccentDeep, fontSize = 13.sp)
                    }
                }
                app.prefs.mcpServers.forEach { cfg ->
                    val st = app.mcpStatuses.firstOrNull { it.id == cfg.id }
                    val names = app.registry.namesWithPrefix(McpTool.prefixOf(cfg))
                    val open = app.shell.toolsExpanded == "mcp:" + cfg.id
                    MenuRow(
                        title = cfg.name.ifBlank { "未命名" },
                        desc = "${st?.message ?: "未连接"} · ${names.size} 个工具",
                        trailing = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                when {
                                    !cfg.enabled -> JChip("停用", TextSub, CardAlt)
                                    st?.ok == true -> JChip("正常", AccentDeep, AccentSoft)
                                    st == null -> JChip("待连", Warn, WarnSoft)
                                    else -> JChip("失败", Danger, DangerSoft)
                                }
                                TextButton(onClick = { editMcp = cfg }) {
                                    Text("编辑", color = TextSub, fontSize = 11.5.sp)
                                }
                                if (names.isNotEmpty()) {
                                    Icon(
                                        if (open) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                                        null,
                                        tint = TextDim,
                                        modifier = Modifier.padding(start = 4.dp).size(18.dp),
                                    )
                                }
                            }
                        },
                        onClick = { if (names.isNotEmpty()) app.shell.toolsExpanded = if (open) "mcp" else "mcp:" + cfg.id },
                    )
                    if (open && names.isNotEmpty()) {
                        JCard(pad = 12.dp, gap = 6.dp) {
                            names.forEach { full ->
                                val tip = app.registry.specs.firstOrNull { it.name == full }?.description
                                    ?.substringAfter("] ", "")
                                    ?.lineSequence()?.firstOrNull()?.take(60)
                                MenuRow(
                                    title = full.removePrefix(McpTool.prefixOf(cfg)),
                                    desc = tip ?: "",
                                )
                            }
                        }
                        Box(Modifier.size(6.dp))
                    }
                }
                MenuRow(title = "重新连接全部", desc = "改完配置或网络恢复后，点这里重新握手并拉工具列表") {
                    app.mcp.invalidate()
                    app.refreshMcp()
                }
                MenuRow(
                    title = "怎么填",
                    desc = "「编辑」里填服务地址和 token，可随时停用；停用的服务器不连接也不占上下文",
                )
            }
        }

        /* ---------- 用量账本（纯本地） ---------- */
        item {
            val snap = remember(app.shell.toolsExpanded, usageTick) { Usage.snapshot(app.prefs) }
            CapabilityCard(
                icon = Icons.Outlined.Insights,
                title = "用量",
                tint = CapTint.Stat,
                desc = "请求数、token、工具调用与失败率，只记在本机，不上传任何地方。",
                badge = {
                    JChip(
                        if (snap.isEmpty) "暂无数据" else "今日 ${snap.todayTokens} tokens",
                        TextSub, CardAlt,
                    )
                },
                expanded = app.shell.toolsExpanded == "usage",
                onToggle = { app.shell.toolsExpanded = if (app.shell.toolsExpanded == "usage") null else "usage" },
            ) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    JStat(snap.todayTokens.toString(), "今日 tokens", Modifier.weight(1f))
                    JStat(snap.todayRequests.toString(), "今日请求", Modifier.weight(1f))
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    JStat(snap.toolCalls.toString(), "工具调用", Modifier.weight(1f))
                    JStat("${snap.failRate}%", "失败率", Modifier.weight(1f))
                }
                MenuRow(
                    "累计 token",
                    "输入 ${snap.promptTokens} · 输出 ${snap.completionTokens} · 合计 ${snap.totalTokens}",
                )
                MenuRow(
                    "输入缓存命中",
                    if (snap.cacheHitRate < 0) "暂无数据（端点未返回缓存字段）"
                    else "累计 ${snap.cacheHitRate}% · 今日 ${snap.todayCacheHitRate}% · " +
                        "命中 ${snap.cachedTokens} / ${snap.promptTokens} tokens",
                )
                MenuRow(
                    "工具失败明细",
                    "累计失败 ${snap.toolFails} 次 · 今日调用 ${snap.todayTools} 次",
                )
                MenuRow(
                    "清空统计",
                    "只清本地账本，不影响会话和设置",
                    onClick = { Usage.reset(app.prefs); usageTick++ },
                    trailing = { JChip("重置", Danger, DangerSoft) },
                )
                JHint("token 取厂商返回的 usage；没 usage 的接口只记请求数。")
            }
        }

        /* ===== 第三段：工具清单（默认折叠） ===== */
        item(key = "grp-tools") {
            JGroupLabel("模型能调用的工具")
        }

        /* ---------- 完整工具清单（默认折叠） ---------- */
        item {
            val open = app.shell.toolsExpanded == "all"
            Surface(
                color = Card,
                shape = CardShape,
                border = BorderStroke(1.dp, Line),
                // clip 在 clickable 之前：Surface 自己的 clip 在 modifier 之后才生效，
                // 不补这条，点这张卡时涟漪会在 CardShape 圆角外露出四个方角（用户反馈）
                modifier = Modifier.fillMaxWidth().clip(CardShape).clickable {
                    app.shell.toolsExpanded = if (open) null else "all"
                },
            ) {
                Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("全部工具清单", color = TextMain, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            "模型能调用的每一个工具，含风险等级。没有隐藏能力",
                            color = TextDim, fontSize = 10.5.sp,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                    Icon(
                        if (open) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                        null, tint = TextDim, modifier = Modifier.size(18.dp),
                    )
                }
            }
        }

        if (app.shell.toolsExpanded == "all") {
            val grouped = app.registry.specs.groupBy { spec ->
                when {
                    spec.name.startsWith("ui_") -> "界面操作 · 无障碍"
                    spec.name == "sh" -> "系统命令"
                    spec.name in listOf("read", "write", "edit", "ls", "glob", "grep") -> "文件"
                    spec.name.startsWith("skill_") || spec.name == "note" -> "技能与记忆"
                    spec.name.startsWith("mcp_") -> "MCP"
                    else -> "其它"
                }
            }
            grouped.forEach { (group, specs) ->
                item {
                    JGroupLabel(group)
                    Box(Modifier.size(2.dp))
                    // 工具清单是同构集合（名字 + 风险级 + 一句说明），最长的组有 20 多个工具：
                    // 单列时每个工具两行、整页要翻好几屏。两列后高度减半，
                    // 说明压到一行（格子里 160dp 也只放得下一行）。
                    JTwoCol(specs, gap = 6.dp) { spec ->
                        JTile(
                            title = spec.name,
                            titleMono = true,
                            meta = spec.description.lineSequence().first().trim(),
                            value = when (spec.risk) {
                                Risk.LOW -> "只读"
                                Risk.MEDIUM -> "需确认"
                                Risk.HIGH -> "高危"
                            },
                            valueColor = when (spec.risk) {
                                Risk.LOW -> TextDim
                                Risk.MEDIUM -> Warn
                                Risk.HIGH -> Danger
                            },
                        )
                    }
                }
            }
        }
    }
}

    // MCP 服务器编辑弹窗：能力页唯一管理入口（设置页的同名 Section 已删）
    editMcp?.let { origin ->
        McpEditorDialog(
            initial = origin,
            isNew = app.prefs.mcpServers.none { it.id == origin.id },
            onDismiss = { editMcp = null },
            onSave = { edited ->
                app.prefs.upsertMcp(edited)
                app.mcp.invalidate(edited.id)
                app.refreshMcp()
                editMcp = null
            },
            onDelete = if (app.prefs.mcpServers.any { it.id == origin.id }) {
                {
                    app.prefs.deleteMcp(origin.id)
                    app.mcp.invalidate(origin.id)
                    app.refreshMcp()
                    editMcp = null
                }
            } else null,
        )
    }
}

/* ---------------- 主功能卡 ---------------- */

/** 能力卡片的分组色调：和设置页同一套语义，靠颜色先分出「这是哪一类能力」。 */
private object CapTint {
    @get:Composable val Action: Color get() = tintFor(0)    // 界面操作、脚本
    @get:Composable val Persona: Color get() = tintFor(1)   // 角色、人格
    @get:Composable val Dev: Color get() = tintFor(2)       // 团队、文件
    @get:Composable val Sys: Color get() = tintFor(3)       // 系统命令
    @get:Composable val Skill: Color get() = tintFor(4)     // 技能与记忆
    @get:Composable val Stat: Color get() = tintFor(0)      // 用量统计
}

@Composable
private fun CapabilityCard(
    icon: ImageVector,
    title: String,
    desc: String,
    badge: @Composable () -> Unit,
    expanded: Boolean,
    onToggle: () -> Unit,
    /** 图标分组色：6 张卡全绿时扫读只能靠读字，和设置页一样按用途分色 */
    tint: Color = Accent,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        color = Card,
        shape = CardShape,
        border = BorderStroke(1.dp, if (expanded) AccentLine else Line),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column {
            Row(
                // 与设置页 SettingSection 的 pad=10dp 对齐：两页分区卡内边距差 4dp，
                // 标题/图表位置一眼就能看出高低不齐（用户反馈「能力页卡大小和设置页有点不同」）。
                Modifier.fillMaxWidth().clickable { onToggle() }.padding(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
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
                    Text(title, color = TextMain, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                    // 描述限一行：原来 2-4 行灰字占了卡片六成高度，
                    // 六张卡就是二十来行，扫读时反而看不出这页有哪些功能。
                    // 完整说明移到展开区顶部（见下方 expanded 分支）。
                    Text(
                        desc,
                        color = TextDim, fontSize = 10.5.sp, lineHeight = 15.sp,
                        maxLines = if (expanded) Int.MAX_VALUE else 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
                Box(Modifier.width(6.dp))
                badge()
                Icon(
                    if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    null, tint = TextDim,
                    modifier = Modifier.padding(start = 4.dp).size(18.dp),
                )
            }

            if (expanded) {
                Box(Modifier.fillMaxWidth().height(1.dp).background(Line))
                Column(
                    // 与设置页 SettingSection 展开区同值（10/8）：两页分区卡除了内边距，
                    // 展开后的横向缩进与行间距也要一致，否则并排看还是「不一样大」。
                    Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    content = content,
                )
            }
        }
    }
}

/** 二级菜单项：标题 + 一句「点了会发生什么」，右侧要么箭头（可点），要么状态 chip。 */
@Composable
private fun MenuRow(
    title: String,
    desc: String,
    enabled: Boolean = true,
    trailing: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    // 统一到 Theme.kt 的标准行组件：可点走 JNavRow（自带箭头），
    // 纯说明走 JInfoRow（标题淡一档，不会看起来像按钮）
    if (onClick != null) {
        JNavRow(
            title = title,
            subtitle = desc,
            enabled = enabled,
            trailing = trailing,
            onClick = onClick,
        )
    } else {
        if (trailing != null) {
            Row(Modifier.fillMaxWidth().padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { JInfoRow(title, desc) }
                Box(Modifier.padding(start = 8.dp)) { trailing() }
            }
        } else {
            JInfoRow(title, desc)
        }
    }
}

@Composable
private fun RiskBadge(risk: Risk) {
    when (risk) {
        Risk.LOW -> JChip("只读", AccentDeep, AccentSoft)
        Risk.MEDIUM -> JChip("需确认", Warn, WarnSoft)
        Risk.HIGH -> JChip("高危", Danger, DangerSoft)
    }
}

/* ---------------- 技能查看 / 新建（本地导入闭环） ---------------- */

private const val SKILL_TEMPLATE = """# 技能名

## 用途
一句话说明这个技能解决什么问题。

## 步骤
1. 
2. 

## 注意
- 
"""

/**
 * 看全文 + 删除。
 * 用 SelectionContainer 包【文本本身】而不是整行：外面没有输入框抢焦点，这里可以正常长按选中。
 */
@Composable
private fun SkillViewDialog(name: String, onClose: () -> Unit, onDelete: () -> Unit) {
    val ctx = LocalContext.current
    var body by remember { mutableStateOf("") }
    var err by remember { mutableStateOf("") }
    var confirming by remember { mutableStateOf(false) }

    LaunchedEffect(name) {
        withContext(Dispatchers.IO) { runCatching { SkillImporter.read(ctx, name) } }
            .onSuccess { body = it }
            .onFailure { err = it.message ?: "读不到这个技能的内容" }
    }

    AlertDialog(
        onDismissRequest = onClose,
        containerColor = Card,
        shape = RoundedCornerShape(24.dp),
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    name,
                    color = TextMain,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                JChip("SKILL.md", TextSub, CardAlt)
            }
        },
        text = {
            Column(Modifier.fillMaxWidth()) {
                when {
                    err.isNotBlank() -> JHint(err)
                    body.isBlank() -> JHint("读取中…")
                    else -> SelectionContainer {
                        Text(
                            body,
                            color = TextMain,
                            fontSize = 13.sp,
                            lineHeight = 18.sp,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 420.dp)
                                .verticalScroll(rememberScrollState()),
                        )
                    }
                }
                if (confirming) {
                    Spacer(Modifier.height(10.dp))
                    JHint("删掉后这个技能不再出现在技能列表，模型也看不到它。不可撤销。")
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { if (confirming) onDelete() else confirming = true }) {
                Text(if (confirming) "确认删除" else "删除", color = Danger, fontSize = 13.sp)
            }
        },
        dismissButton = {
            TextButton(onClick = { if (confirming) confirming = false else onClose() }) {
                Text(if (confirming) "取消" else "关闭", color = TextSub, fontSize = 13.sp)
            }
        },
    )
}

@Composable
private fun SkillNewDialog(onClose: () -> Unit, onSave: (String, String) -> Unit) {
    var name by remember { mutableStateOf("") }
    var body by remember { mutableStateOf(SKILL_TEMPLATE) }
    val ready = name.isNotBlank() && body.isNotBlank()

    AlertDialog(
        onDismissRequest = onClose,
        containerColor = Card,
        shape = RoundedCornerShape(24.dp),
        title = { Text("新建技能", color = TextMain, fontSize = 15.sp, fontWeight = FontWeight.SemiBold) },
        text = {
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                JField("技能名", name, { name = it }, placeholder = "如：weekly-backup")
                Spacer(Modifier.height(10.dp))
                JField(
                    "SKILL.md 内容",
                    body,
                    { body = it },
                    singleLine = false,
                    maxLines = 14,
                    modifier = Modifier.heightIn(min = 180.dp),
                )
                JMonoHint(
                    "第一行写「# 技能名」。模型只看名字和首段描述，需要时才读全文",
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(name, body) }, enabled = ready) {
                Text("保存", color = if (ready) AccentDeep else TextDim, fontSize = 13.sp)
            }
        },
        dismissButton = {
            TextButton(onClick = onClose) { Text("取消", color = TextSub, fontSize = 13.sp) }
        },
    )
}

/* ---------------- 多 Agent 团队看板（CodeForge 移植） ---------------- */

/** 模型分档行：点开弹层选档案或子模型；「回退主对话模型」= 留空。 */
@Composable
private fun TeamModelRow(label: String, currentId: String, profiles: List<dev.jishu.agent.core.ModelProfile>, onClick: () -> Unit) {
    // currentId 是绑定串（`id` 或 `id|子模型名`），旧的纯 id 数据照常解析
    val (pid, sub) = dev.jishu.agent.core.decodeSessionBinding(currentId)
    val cur = profiles.firstOrNull { it.id == pid }
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, color = TextMain, fontSize = 13.sp)
            Text(
                when {
                    cur == null -> "未指定 · 回退主对话当前模型"
                    // 绑了子模型就把子模型名亮出来，否则同一档案下换了模型这里看不出变化
                    sub.isNotBlank() -> "${cur.name} · ${dev.jishu.agent.core.ModelName.short(sub, 26)}"
                    else -> "${cur.name}（${dev.jishu.agent.core.ModelName.short(cur.model, 26)}）"
                },
                color = if (cur != null) AccentDeep else TextDim,
                fontSize = 11.sp,
            )
        }
        Icon(Icons.Filled.ChevronRight, null, tint = TextDim, modifier = Modifier.size(18.dp))
    }
}

/** 配额步进器：- 数值 +，范围外点击无效。 */
@Composable
private fun TeamStepper(label: String, value: Int, range: IntRange, onChange: (Int) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = TextMain, fontSize = 13.sp, modifier = Modifier.weight(1f))
        JButton("-", small = true, kind = JBtn.Ghost, enabled = value > range.first) { onChange((value - 1).coerceIn(range)) }
        Text("$value", color = TextMain, fontSize = 13.5.sp, modifier = Modifier.padding(horizontal = 12.dp))
        JButton("+", small = true, kind = JBtn.Ghost, enabled = value < range.last) { onChange((value + 1).coerceIn(range)) }
    }
}

/** 任务状态徽章。 */
@Composable
private fun TeamStatusChip(status: String) {
    val (fg, bg) = when (status) {
        TeamTask.STATUS_RUNNING -> AccentDeep to AccentSoft
        TeamTask.STATUS_REVIEWED -> Warn to WarnSoft
        TeamTask.STATUS_FAILED -> Danger to DangerSoft
        TeamTask.STATUS_MERGED -> TextSub to CardAlt
        TeamTask.STATUS_STOPPED -> TextDim to CardAlt
        else -> TextSub to CardAlt // PENDING
    }
    val label = when (status) {
        TeamTask.STATUS_RUNNING -> "运行中"
        TeamTask.STATUS_REVIEWED -> "待审查"
        TeamTask.STATUS_FAILED -> "失败"
        TeamTask.STATUS_MERGED -> "已合并"
        TeamTask.STATUS_STOPPED -> "已停止"
        else -> "排队中"
    }
    JChip(label, fg, bg)
}

/** 单个任务行：标题/类型/分支/重试 + 结果摘要 + 审查操作。 */
@Composable
private fun TeamTaskRow(task: TeamTask, app: AppState, showDetail: (TeamTask) -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(task.title, color = TextMain, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            TeamStatusChip(task.status)
        }
        Text(
            "${task.type} · 分支 ${task.branch} · 回退 ${task.retries}/${app.prefs.teamMaxRetries}",
            color = TextDim, fontSize = 11.sp, modifier = Modifier.padding(top = 2.dp),
        )
        if (task.result.isNotBlank()) {
            Text(
                task.result.take(160) + if (task.result.length > 160) "…" else "",
                color = TextSub, fontSize = 11.sp, lineHeight = 15.sp,
                modifier = Modifier.padding(top = 3.dp),
            )
        }
        // 操作：待审查才能合并/打回；运行中/排队中能停；任何非终态可删
        Row(Modifier.padding(top = 5.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (task.branch.isNotBlank()) {
                JButton("详情", small = true, kind = JBtn.Ghost) { showDetail(task) }
            }
            if (task.status == TeamTask.STATUS_REVIEWED) {
                JButton("合并", small = true, kind = JBtn.Primary) { app.mergeTeamTask(task.id) }
                JButton("打回重做", small = true, kind = JBtn.Secondary) { app.reworkTeamTask(task.id) }
            }
            if (task.status == TeamTask.STATUS_RUNNING || task.status == TeamTask.STATUS_PENDING) {
                JButton("停止", small = true, kind = JBtn.Danger) { app.stopTeamTask(task.id) }
            }
            if (task.status != TeamTask.STATUS_RUNNING) {
                JButton("删除", small = true, kind = JBtn.Ghost) { app.deleteTeamTask(task.id) }
            }
        }
    }
}

/** 派遣表单弹层：goal + 若干任务行（标题/类型/指令），派遣后关窗。 */
@Composable
private fun TeamDispatchDialog(app: AppState, onClose: () -> Unit) {
    var goal by remember { mutableStateOf("") }
    val rows = remember { mutableStateListOf("", "", "") }
    var type by remember { mutableStateOf(TeamTask.TYPE_CODE) }
    // 专家角色（可选）：选了子 Agent 就以该人设干活，不选则是无人设的工程师
    var characterId by remember { mutableStateOf("") }
    val roles = remember { app.chars.characters.filter { it.delegatable && it.enabled } }
    AlertDialog(
        onDismissRequest = onClose,
        containerColor = Card,
        title = { Text("派遣子 Agent 团队", fontSize = 15.sp) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                JHint("每个子 Agent 在独立 git 分支 + worktree 工作，完成后进待审查队列由你逐个合并。")
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = goal, onValueChange = { goal = it }, singleLine = true,
                    label = { Text("总体目标") },
                    colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = AccentDeep, cursorColor = AccentDeep),
                )
                Spacer(Modifier.height(8.dp))
                rows.forEachIndexed { i, title ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = title, onValueChange = { rows[i] = it }, singleLine = true,
                            label = { Text("子任务 ${i + 1} 标题") },
                            modifier = Modifier.weight(1f),
                            colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = AccentDeep, cursorColor = AccentDeep),
                        )
                        if (rows.size > 1) {
                            IconButton(onClick = { rows.removeAt(i) }) {
                                Icon(Icons.Filled.Close, null, tint = TextDim, modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(TeamTask.TYPE_CODE, TeamTask.TYPE_TEST, TeamTask.TYPE_DOCS, TeamTask.TYPE_RESEARCH).forEach { t ->
                        val sel = type == t
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (sel) Accent else CardAlt,
                            modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { type = t },
                        ) {
                            Text(
                                t, color = if (sel) Color.White else TextSub, fontSize = 11.sp,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            )
                        }
                    }
                }
                if (roles.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Text("专家角色（可选）", color = TextSub, fontSize = 11.sp)
                    Spacer(Modifier.height(4.dp))
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        val chips = listOf("" to "无人设") + roles.map { it.id to "${it.avatar}${it.name}" }
                        chips.forEach { (cid, label) ->
                            val sel = characterId == cid
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = if (sel) Accent else CardAlt,
                                modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { characterId = cid },
                            ) {
                                Text(
                                    label, color = if (sel) Color.White else TextSub, fontSize = 11.sp,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                )
                            }
                        }
                    }
                }
                TextButton(onClick = { rows.add("") }) {
                    Text("+ 再加一个子任务", color = AccentDeep, fontSize = 13.sp)
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = goal.isNotBlank() && rows.any { it.isNotBlank() },
                onClick = {
                    val specs = rows.filter { it.isNotBlank() }.map {
                        TeamTaskSpec(title = it, instruction = it, type = type, characterId = characterId)
                    }
                    app.dispatchTeamFromUi(goal, specs)
                    onClose()
                },
            ) { Text("派遣", color = AccentDeep) }
        },
        dismissButton = {
            TextButton(onClick = onClose) { Text("取消", color = TextDim) }
        },
    )
}

/**
 * 多 Agent 团队看板内容：总览 + 模型分档映射 + 并行配额 + 任务看板（逐个审查合并）。
 * 弹窗状态由调用方（ToolsScreen）提升持有：卡片展开内容随滚动离开组合时 Dialog 不该被带走。
 */
@Composable
private fun TeamSection(
    app: AppState,
    mapPicker: String?,
    onMapPicker: (String?) -> Unit,
    showDispatch: Boolean,
    onShowDispatch: (Boolean) -> Unit,
) {
    val prefs = app.prefs
    val profiles = prefs.profiles
    // 子任务详情 / 冲突文件裁决弹层(状态放 Section 内：卡片滚出屏幕时 Dialog 不该被带走)
    var teamDetailTask by remember { mutableStateOf<TeamTask?>(null) }
    var teamConflictFile by remember { mutableStateOf<String?>(null) }

    // 进 Section 刷一次任务列表；项目/会话变了再刷
    LaunchedEffect(prefs.projectDir, app.session.sessionId) { app.refreshTeamTasks() }

    /* git 分支隔离 + GitHub 远程协作开关内嵌到本卡片顶部：和团队看板同页，
       不用再去设置页找。开启后下方看板立即可用。 */
    JCard {
        JCardTitle("Git 分支隔离")
        JSwitchRow(
            title = "启用 Git 分支隔离",
            subtitle = "开启后新建对话自动切独立分支+工作副本，与主项目隔离，可合并/回退/删除；关闭=纯普通对话，直接在项目目录改代码",
            checked = app.gitEnabled,
            onChange = { app.applyGitEnabled(it) },
            accent = Accent,
        )
        JHint("关掉后不建仓库/分支/工作副本，界面隐藏分支合并回退，只影响新建对话。")
    }
    if (!app.gitEnabled) {
        JCard {
            JHint("开启上面的「Git 分支隔离」开关后，子 Agent 就能在独立分支上并行干活了。")
        }
        return
    }
    JCard {
        JCardTitle("GitHub 远程协作")
        JSwitchRow(
            title = "启用 GitHub 远程协作",
            subtitle = "开启后 AI 可把当前对话分支推送到 GitHub、或基于它开 Pull Request（均需人工审批）",
            checked = app.githubEnabled,
            onChange = { app.applyGithubEnabled(it) },
            accent = Accent,
        )
        if (app.githubEnabled) {
            JDivider()
            var ghTokenInput by remember { mutableStateOf("") }
            JField(
                label = "访问令牌 (PAT)",
                value = ghTokenInput,
                onChange = { ghTokenInput = it; prefs.githubStore.setToken(it) },
                placeholder = if (prefs.githubStore.hasToken()) "已配置，输入新令牌可替换" else "ghp_... 或 github_pat_...",
                password = true,
            )
            JHint("令牌存在私有目录（600 权限），不进会话/日志/导出。推送与开 PR 每次都问你。")
        }
    }

    JCard {
        JCardTitle("团队总览") {
            TextButton(onClick = { app.refreshTeamTasks() }) { Text("刷新", color = AccentDeep, fontSize = 13.sp) }
        }
        val project = File(prefs.projectDir).name.ifBlank { "未设置" }
        val active = app.teamTasks.count { it.status in setOf(TeamTask.STATUS_PENDING, TeamTask.STATUS_RUNNING, TeamTask.STATUS_REVIEWED) }
        JHint(
            "项目「$project」· 并行 ${app.teamTasks.count { it.status == TeamTask.STATUS_RUNNING }}/${prefs.teamMaxParallel}" +
                " · 分支占用 $active/${prefs.teamMaxBranches} · 任务共 ${app.teamTasks.size} 个"
        )
    }

    JCard {
        JCardTitle("模型分档映射")
        JHint("CODE→强模型，TEST→中档，DOCS/RESEARCH→轻量；留空回退当前模型。")
        TeamModelRow("强模型 · 写代码/重构", prefs.teamModelStrong, profiles) { onMapPicker("strong") }
        TeamModelRow("中档模型 · 测试/调研", prefs.teamModelMedium, profiles) { onMapPicker("medium") }
        TeamModelRow("轻量模型 · 文档/翻译", prefs.teamModelLight, profiles) { onMapPicker("light") }
    }

    JCard {
        JCardTitle("并行配额")
        JHint("全局并行度是所有项目共享的总并发；每项目分支数超上限时，派遣前会自动无损清理已终结任务的残留分支。")
        TeamStepper("全局总并行度", prefs.teamMaxParallel, 1..15) { prefs.teamMaxParallel = it }
        TeamStepper("每项目最大分支数", prefs.teamMaxBranches, 2..20) { prefs.teamMaxBranches = it }
        TeamStepper("单任务最大回退次数", prefs.teamMaxRetries, 0..5) { prefs.teamMaxRetries = it }
    }

    JCard {
        JCardTitle("团队任务") {
            JButton("+ 新派遣", small = true, kind = JBtn.Primary) { onShowDispatch(true) }
        }
        if (app.teamTasks.isEmpty()) {
            JHint("还没有任务。点「+ 新派遣」，或直接在对话里让我派遣团队（我会调用 dispatch_team 工具）。")
        } else {
            app.teamTasks.forEach { t ->
                TeamTaskRow(t, app, showDetail = { teamDetailTask = it })
                if (t != app.teamTasks.last()) Box(Modifier.fillMaxWidth().height(1.dp).background(Line))
            }
        }
    }

    // 合并冲突辅助卡：有冲突才出现，列冲突文件 + 重新合并入口
    val conflict = app.teamConflict
    if (conflict != null && conflict.files.isNotEmpty()) {
        JCard {
            JCardTitle("⚠ 合并冲突") {
                JButton("重新合并", small = true, kind = JBtn.Primary) { app.mergeTeamTask(conflict.taskId) }
            }
            JHint("分支 ${conflict.branch} 有 ${conflict.files.size} 个文件冲突。点文件看三方差异，逐个人工裁决。")
            conflict.files.forEach { f ->
                Row(
                    Modifier.fillMaxWidth().clickable { teamConflictFile = f }.padding(vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("📄", fontSize = 15.sp)
                    Spacer(Modifier.width(8.dp))
                    Text(f, color = TextMain, fontSize = 13.sp, modifier = Modifier.weight(1f))
                    Icon(Icons.Filled.ChevronRight, null, tint = TextDim, modifier = Modifier.size(16.dp))
                }
            }
        }
    }

    // 模型分档选择弹层：列全部档案（可展开子模型）+「回退主对话模型」
    if (mapPicker != null) {
        val slot = mapPicker
        // 当前这一档存的值，用来标高亮（绑定串：id 或 id|子模型）
        val curVal = when (slot) {
            "strong" -> prefs.teamModelStrong
            "medium" -> prefs.teamModelMedium
            else -> prefs.teamModelLight
        }
        val (curPid, curSub) = dev.jishu.agent.core.decodeSessionBinding(curVal)
        // 写回某一档：binding 已经是绑定串，直接落
        val apply: (String) -> Unit = { v ->
            when (slot) {
                "strong" -> prefs.teamModelStrong = v
                "medium" -> prefs.teamModelMedium = v
                "light" -> prefs.teamModelLight = v
            }
            onMapPicker(null)
        }
        // 展开中的档案 id：一次只展开一个，避免十几个模型一次性铺满弹层
        var expandedId by remember(slot, curVal) { mutableStateOf(curPid) }
        AlertDialog(
            onDismissRequest = { onMapPicker(null) },
            containerColor = Card,
            title = { Text("选择模型", fontSize = 15.sp) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Row(
                        Modifier.fillMaxWidth().clickable { apply("") }.padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("↩️", fontSize = 17.sp)
                        Spacer(Modifier.width(10.dp))
                        Text("回退主对话当前模型", color = TextMain, fontSize = 13.sp)
                    }
                    profiles.forEach { prof ->
                        // 这个档案下能选的模型：默认模型永远在首位，清单其余项去重后跟上
                        val choices = (listOf(prof.model) + prof.models).filter { it.isNotBlank() }.distinct()
                        val hasSub = choices.size > 1
                        val expanded = hasSub && expandedId == prof.id
                        val profOn = curPid == prof.id
                        Column(Modifier.fillMaxWidth()) {
                            Row(
                                Modifier.fillMaxWidth().clickable {
                                    // 有子模型时点档案行 = 展开/收起，不直接选（直接选默认模型会让人误选）
                                    if (hasSub) expandedId = if (expanded) "" else prof.id
                                    else apply(prof.id)
                                }.padding(vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("🤖", fontSize = 17.sp)
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        // 同对话页模型选择器：名字拿剩余空间单行省略，
                                        // 「N 个模型」保持自然宽不换行。
                                        Text(
                                            prof.name,
                                            color = if (profOn) AccentDeep else TextMain,
                                            fontSize = 13.sp,
                                            fontWeight = if (profOn) FontWeight.SemiBold else FontWeight.Normal,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false),
                                        )
                                        if (hasSub) {
                                            Spacer(Modifier.width(5.dp))
                                            Text(
                                                "${choices.size} 个模型 " + (if (expanded) "▲" else "▼"),
                                                color = TextDim, fontSize = 11.sp,
                                                maxLines = 1,
                                                softWrap = false,
                                            )
                                        }
                                    }
                                    // 当前生效的模型名：绑了子模型就显示子模型，否则显示默认模型
                                    val shownRaw = if (profOn && curSub.isNotBlank()) curSub else prof.model
                                    Text(
                                        dev.jishu.agent.core.ModelName.short(shownRaw, 28),
                                        color = TextDim, fontSize = 11.sp,
                                    )
                                }
                                if (profOn) JChip("当前", Color.White, AccentDeep)
                            }
                            // 子模型列表：缩进一层。点一项存 `id|模型名`，
                            // 选默认模型时存纯 id（与旧数据同形）
                            if (expanded) {
                                choices.forEach { m ->
                                    // 高亮比对必须用原始模型名，不能拿显示简化后的串
                                    val subOn = profOn && (if (curSub.isNotBlank()) m == curSub else m == prof.model)
                                    Row(
                                        Modifier.fillMaxWidth()
                                            .padding(start = 32.dp)
                                            .clickable {
                                                apply(
                                                    dev.jishu.agent.core.encodeSessionBinding(
                                                        prof.id, if (m == prof.model) "" else m
                                                    )
                                                )
                                            }
                                            .padding(vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            dev.jishu.agent.core.ModelName.short(m, 30),
                                            color = if (subOn) AccentDeep else TextSub,
                                            fontSize = 13.sp,
                                            fontFamily = FontFamily.Monospace,
                                            modifier = Modifier.weight(1f),
                                        )
                                        if (m == prof.model) {
                                            Text(
                                                "默认", color = TextDim, fontSize = 11.sp,
                                                modifier = Modifier.padding(end = 6.dp),
                                            )
                                        }
                                        if (subOn) JChip("当前", Color.White, AccentDeep)
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { onMapPicker(null) }) { Text("取消", color = TextDim) }
            },
        )
    }

    if (showDispatch) {
        TeamDispatchDialog(app) { onShowDispatch(false) }
    }

    // 子任务详情：分支相对 main 的改动统计 + 提交记录(异步加载)
    teamDetailTask?.let { t ->
        TeamTaskDetailDialog(app, t) { teamDetailTask = null }
    }

    // 冲突文件三方 diff + 用我的/用它的
    val cf = teamConflictFile
    if (cf != null && conflict != null) {
        TeamConflictFileDialog(app, conflict.projectDir, cf) { teamConflictFile = null }
    }
}

/** 子任务详情弹层：git diff --stat main...branch + git log，IO 加载完再渲染。 */
@Composable
private fun TeamTaskDetailDialog(app: AppState, task: TeamTask, onClose: () -> Unit) {
    var text by remember { mutableStateOf("加载中…") }
    LaunchedEffect(task.id) { app.loadTaskDiff(task.projectDir, task.branch) { text = it } }
    AlertDialog(
        onDismissRequest = onClose,
        containerColor = Card,
        title = { Text("子任务改动：${task.title}", fontSize = 15.sp) },
        text = {
            Box(Modifier.heightIn(min = 120.dp, max = 420.dp).verticalScroll(rememberScrollState())) {
                Text(text, color = TextMain, fontSize = 11.sp, fontFamily = FontFamily.Monospace, lineHeight = 15.sp)
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("关闭", color = TextDim) } },
    )
}

/** 冲突文件三方 diff：base/ours/theirs 三段，底部"用我的/用它的"直接 checkout+add。 */
@Composable
private fun TeamConflictFileDialog(app: AppState, projectDir: String, file: String, onClose: () -> Unit) {
    var base by remember { mutableStateOf("加载中…") }
    var ours by remember { mutableStateOf("") }
    var theirs by remember { mutableStateOf("") }
    var tab by remember { mutableStateOf(0) }
    LaunchedEffect(file) {
        app.loadConflictStages(projectDir, file) { b, o, t -> base = b; ours = o; theirs = t }
    }
    val titles = listOf("基准 base", "我的 ours", "它的 theirs")
    val bodies = listOf(base, ours, theirs)
    AlertDialog(
        onDismissRequest = onClose,
        containerColor = Card,
        title = { Text("冲突：$file", fontSize = 15.sp) },
        text = {
            Column {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    titles.forEachIndexed { i, t ->
                        Box(Modifier.clickable { tab = i }) {
                            JChip(t, if (tab == i) AccentDeep else TextSub, if (tab == i) AccentSoft else CardAlt)
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                Box(Modifier.heightIn(min = 120.dp, max = 360.dp).verticalScroll(rememberScrollState())) {
                    Text(
                        bodies[tab].take(20000),
                        color = TextMain, fontSize = 11.sp, fontFamily = FontFamily.Monospace, lineHeight = 15.sp,
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    JButton("取消", small = true, kind = JBtn.Ghost, onClick = onClose)
                    JButton(
                        "用它的", small = true, kind = JBtn.Secondary,
                        modifier = Modifier.padding(start = 8.dp),
                        onClick = { app.resolveConflict(file, "theirs") { onClose() } },
                    )
                    JButton(
                        "用我的", small = true, kind = JBtn.Primary,
                        modifier = Modifier.padding(start = 8.dp),
                        onClick = { app.resolveConflict(file, "ours") { onClose() } },
                    )
                }
            }
        },
        confirmButton = {},
    )
}
