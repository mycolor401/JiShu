package dev.jishu.agent.ui

import android.content.Context
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import dev.jishu.agent.core.MAX_ITERATIONS_CAP
import dev.jishu.agent.core.McpServerConfig
import dev.jishu.agent.core.ModelProfile
import dev.jishu.agent.core.Prefs
import dev.jishu.agent.core.PromptItem
import dev.jishu.agent.core.QuickCommand
import dev.jishu.agent.core.Schedule
import dev.jishu.agent.core.parseCount
import dev.jishu.agent.gui.A11yBootstrap
import dev.jishu.agent.store.BackupManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 管理中心 host 状态（设置改二级页批 1）。
 *
 * 为什么上提：App.kt 用 Crossfade 切页，切走即销毁组合。一级列表与二级页是两个
 * 组合，40 个 remember state 若留在页面里，进二级页再返回就全部重建——
 * 未落盘的输入中文本（maxIter/compact/shellTo 等，persist 才写）、perms 快照、
 * SAF 导入要同步的列表副本都会出事。host 由 AppState 持有、随 App 存活，
 * 页面只读 host；Section 组件签名不变，仍以 MutableState 形式下传（本批不收参数）。
 *
 * 初值口径与原 SettingsScreen 主函数逐项一致：全部从 Prefs 读，
 * 只有 perms（系统快照）与 rootOk（异步探测）例外。
 */
class SettingsHostState(
    private val ctx: Context,
    private val p: Prefs,
    /** AppState 的 Main scope：SAF 回调与 root 探测共用，不随页面销毁。 */
    val scope: CoroutineScope,
) {
    val verName: String =
        runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull().orEmpty()
    // versionCode（构建号）：和 versionName 一起显示成「v1.2.8(1395)」。
    // API 28+ 用 longVersionCode（versionCode 已废弃），26~27 回落旧字段。
    val verCode: Long = runCatching {
        val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) pi.longVersionCode
        else @Suppress("DEPRECATION") pi.versionCode.toLong()
    }.getOrDefault(0L)

    /** 手动查看更新公告的开关（自动弹窗在 App 根级，这里是用户主动点开的重看入口） */
    val showChangelogState = mutableStateOf(false)
    var showChangelog by showChangelogState

    // 模型
    val profilesState = mutableStateOf(p.profiles)
    var profiles by profilesState
    val activeIdState = mutableStateOf(p.activeProfileId)
    var activeId by activeIdState
    val editModelState = mutableStateOf<ModelProfile?>(null)
    var editModel by editModelState
    val testResultState = mutableStateOf("")
    var testResult by testResultState
    // 思考等级：四个档位直接落 prefs，下一轮请求即生效
    /** 模型页当前打开的厂商 key（null=厂商列表）：上提 host，编辑往返不丢层级 */
    val modelVendorKeyState = mutableStateOf<String?>(null)
    var modelVendorKey by modelVendorKeyState
    /** 进厂商详情前厂商列表的滚动偏移：详情与列表共用 sectionScroll，返回时恢复到打开的那家 */
    var modelListScroll = 0
    val thinkLvlState = mutableStateOf(p.thinkingLevel)
    var thinkLvl by thinkLvlState

    // MCP
    val mcpListState = mutableStateOf<List<McpServerConfig>>(p.mcpServers)
    var mcpList by mcpListState

    // 场景规则编辑 origin（入口点按时写入，EditorPage 按 id 取）
    val editRuleState = mutableStateOf<dev.jishu.agent.core.AutoRule?>(null)
    var editRule by editRuleState

    // 定时任务 / 授权
    val schedListState = mutableStateOf(p.schedules)
    var schedList by schedListState
    val editSchedState = mutableStateOf(Schedule().copy(id = ""))
    var editSched by editSchedState
    val logSchedIdState = mutableStateOf("")
    var logSchedId by logSchedIdState
    val runningIdState = mutableStateOf("")
    var runningId by runningIdState
    // 定时任务「立即运行」会阻塞，跑在后台线程，回来再用主线程 handler 更新界面
    val uiHandler = android.os.Handler(android.os.Looper.getMainLooper())
    val allowListState = mutableStateOf(p.alwaysAllow)
    var allowList by allowListState

    // 权限快照：每次回到前台重算（刷新挂载点见 SettingsHostEffects），
    // 才能反映用户刚从系统设置页改完的结果
    val permsState = mutableStateOf(Perms.snapshot(ctx))
    var perms by permsState
    // 无障碍「一键开启」：有 root 就直接写系统设置，没 root 才引导去系统页
    val rootOkState = mutableStateOf(false)
    var rootOk by rootOkState
    // 正在执行 root 一键授权的权限 key（"" 表示空闲）
    val busyKeyState = mutableStateOf("")
    var busyKey by busyKeyState
    val permMsgState = mutableStateOf("")
    var permMsg by permMsgState

    // 会话备份结果提示（SAF launcher 在 App 根级注册，回调写这里）
    val backupMsgState = mutableStateOf("")
    var backupMsg by backupMsgState

    // 智能体 / Shell
    // 系统提示词预设（多条，全部启用的拼接进系统提示）
    val promptListState = mutableStateOf(p.promptItems())
    var promptList by promptListState
    val editPromptState = mutableStateOf<PromptItem?>(null)
    var editPrompt by editPromptState
    val quickListState = mutableStateOf(p.quickCommands)
    var quickList by quickListState
    val editQuickState = mutableStateOf<QuickCommand?>(null)
    var editQuick by editQuickState
    val rootDefaultState = mutableStateOf(p.useRootByDefault)
    var rootDefault by rootDefaultState
    // 网络工具能否访问本机/局域网（默认关，见 UrlGuard）
    val allowLocalNetState = mutableStateOf(p.allowLocalNet)
    var allowLocalNet by allowLocalNetState
    // 破甲模式：独立开关，不放进「提示词」列表（那是用户可编辑的条目，
    // 混进去会出现「改坏了却以为还开着」的问题）
    val unrestrictedState = mutableStateOf(p.unrestrictedMode)
    var unrestricted by unrestrictedState
    val prootState = mutableStateOf(p.prootPrefix)
    var proot by prootState
    // 旧版本可能存着 2（已废档），归一化到两档
    val autoLevelState = mutableStateOf(if (p.autoApproveLevel >= 1) 1 else 0)
    var autoLevel by autoLevelState
    val stepModeState = mutableStateOf(p.stepMode)
    var stepMode by stepModeState
    val autoHealState = mutableStateOf(p.autoHealA11y)
    var autoHeal by autoHealState
    // 悬浮胶囊开关：默认读配置，改完立刻写回（CapsuleBus 内存态同步，不用重启）
    val capsuleOnState = mutableStateOf(p.capsuleEnabled)
    var capsuleOn by capsuleOnState
    // 自动返航开关：同样默认读配置、改完立刻写回（下一批工具就按新值判）
    val autoReturnState = mutableStateOf(p.autoReturnToChat)
    var autoReturn by autoReturnState
    // 通知与中枢：通知优先 + 三类提醒开关（改完立刻写回，下一事件就按新值判）
    val notifyFirstState = mutableStateOf(p.notifyFirst)
    var notifyFirst by notifyFirstState
    val notifyNeedsYouState = mutableStateOf(p.notifyNeedsYou)
    var notifyNeedsYou by notifyNeedsYouState
    val notifyDoneState = mutableStateOf(p.notifyDone)
    var notifyDone by notifyDoneState
    val notifyTeamState = mutableStateOf(p.notifyTeam)
    var notifyTeam by notifyTeamState
    // 语音：朗读 / 语音输入引擎与转写配置
    val voiceAutoSpeakState = mutableStateOf(p.voiceAutoSpeak)
    var voiceAutoSpeak by voiceAutoSpeakState
    val voiceAsrEngineState = mutableStateOf(p.voiceAsrEngine)
    var voiceAsrEngine by voiceAsrEngineState
    val voiceAsrProfileIdState = mutableStateOf(p.voiceAsrProfileId)
    var voiceAsrProfileId by voiceAsrProfileIdState
    val voiceAsrModelState = mutableStateOf(p.voiceAsrModel)
    var voiceAsrModel by voiceAsrModelState
    val voiceLangState = mutableStateOf(p.voiceLanguage)
    var voiceLang by voiceLangState
    val maxIterState = mutableStateOf(p.maxIterations.toString())
    var maxIter by maxIterState
    // 留空 = 自动（取窗口 85%）。自动态显示成具体数字会让人以为手填过，反而不敢清空
    val compactState = mutableStateOf(if (p.compactThresholdIsAuto) "" else p.compactThreshold.toString())
    var compact by compactState
    val shellToState = mutableStateOf(p.shellTimeout.toString())
    var shellTo by shellToState

    // 三层专家监督（默认关）：总开关 + 四个阈值
    val superviseOnState = mutableStateOf(p.superviseEnabled)
    var superviseOn by superviseOnState
    val stuckLimitState = mutableStateOf(p.superviseStuckLimit.toString())
    var stuckLimit by stuckLimitState
    val noProgLimitState = mutableStateOf(p.superviseNoProgressLimit.toString())
    var noProgLimit by noProgLimitState
    val buildFailLimitState = mutableStateOf(p.superviseBuildFailLimit.toString())
    var buildFailLimit by buildFailLimitState
    // 上下文预警用百分比整数输入（85=85%），内部转 Float，兼容数字键盘
    val ctxWarnPctState = mutableStateOf((p.superviseContextWarnRatio * 100).toInt().toString())
    var ctxWarnPct by ctxWarnPctState

    // 第二层专家精判：开关 + 专家档案选择（空 = 跟随当前模型）
    val superviseExpertOnState = mutableStateOf(p.superviseExpertEnabled)
    var superviseExpertOn by superviseExpertOnState
    val expertProfileIdState = mutableStateOf(p.superviseExpertProfileId)
    var expertProfileId by expertProfileIdState

    /** 管理中心搜索词：上提后从二级页返回时搜索结果还在。 */
    val settingsQueryState = mutableStateOf("")
    var settingsQuery by settingsQueryState

    /** 各二级页滚动位置：进页恢复、返回不回顶（同 AppState.settingsScroll 的口径）。 */
    private val sectionScrolls = HashMap<String, ScrollState>()
    fun sectionScroll(id: String): ScrollState = sectionScrolls.getOrPut(id) { ScrollState(0) }

    /**
     * SAF 启动口：launcher 只能在组合里注册（见 SettingsSafHost，挂 App 根级），
     * 注册后把启动动作写回这里，备份二级页点按时调用。
     * 一级/二级页组合销毁都不影响它——这正是不能把 launcher 留在页面里的原因。
     */
    var launchExport: (() -> Unit)? = null
    var launchImport: (() -> Unit)? = null

    val cfgCount: Int get() = profiles.count { it.baseUrl.isNotBlank() && it.apiKey.isNotBlank() }
    val mcpOn: Int get() = mcpList.count { it.enabled && it.url.isNotBlank() }

    init {
        scope.launch {
            rootOk = withContext(Dispatchers.IO) { A11yBootstrap.hasRootCached() }
        }
    }

    fun reloadModels() {
        profiles = p.profiles
        activeId = p.activeProfileId
    }

    /** 导入备份后把 Prefs 的新值同步回 host 列表副本（原 importLauncher 回调的同步段）。 */
    fun syncAfterImport() {
        reloadModels()
        schedList = p.schedules
        mcpList = p.mcpServers
        quickList = p.quickCommands
        promptList = p.promptItems()
        allowList = p.alwaysAllow
        thinkLvl = p.thinkingLevel
    }

    /** agent/perm 两分区共用的整表落盘：读全部 state 一次性写 Prefs，改即写、不引入页级保存。 */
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
}

/**
 * 备份 SAF launcher 的常驻挂载点：挂在 App 根级（与 ApprovalDialog 同级），
 * 不管用户停在一级列表还是备份二级页，导出/导入回调都活着且写回 host。
 */
@Composable
fun SettingsSafHost(app: AppState) {
    val host = app.settingsHost
    val ctx = app.ctx
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) host.scope.launch {
            try {
                val n = withContext(Dispatchers.IO) { BackupManager.export(ctx, app.repo, app.prefs, uri) }
                host.backupMsg = "已导出 $n 个会话"
                Toast.makeText(ctx, host.backupMsg, Toast.LENGTH_LONG).show()
            } catch (e: Exception) {
                host.backupMsg = "导出失败：${e.message}"
                Toast.makeText(ctx, host.backupMsg, Toast.LENGTH_LONG).show()
            }
        }
    }
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) host.scope.launch {
            try {
                val r = withContext(Dispatchers.IO) { BackupManager.import(ctx, app.repo, app.prefs, uri) }
                // BackupManager 写的是 Prefs，而界面列表是 host 的副本，
                // 不同步 = 界面还停在导入前的旧数据。逐项从 Prefs 重读一遍。
                host.syncAfterImport()
                host.backupMsg = "已导入 ${r.sessions} 个会话，跳过 ${r.skipped} 个（已存在），新增 ${r.profiles} 个模型"
                Toast.makeText(ctx, host.backupMsg, Toast.LENGTH_LONG).show()
            } catch (e: Exception) {
                host.backupMsg = "导入失败：${e.message}"
                Toast.makeText(ctx, host.backupMsg, Toast.LENGTH_LONG).show()
            }
        }
    }
    host.launchExport = {
        exportLauncher.launch("jishu-backup-" + System.currentTimeMillis() + ".json")
    }
    host.launchImport = {
        importLauncher.launch(arrayOf("application/json", "*/*"))
    }
}
