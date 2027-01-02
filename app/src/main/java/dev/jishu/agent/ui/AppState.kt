package dev.jishu.agent.ui

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.lazy.LazyListState
import dev.jishu.agent.agent.AgentEngine
import dev.jishu.agent.core.AgentEvent
import dev.jishu.agent.core.GitRepo
import dev.jishu.agent.core.Attachment
import dev.jishu.agent.core.Attachments
import dev.jishu.agent.core.ApprovalDecision
import dev.jishu.agent.core.ApprovalRequest
import dev.jishu.agent.core.CrashGuard
import dev.jishu.agent.core.AskBus
import dev.jishu.agent.core.ChatMessage
import dev.jishu.agent.core.ModelProfile
import dev.jishu.agent.core.Prefs
import dev.jishu.agent.core.resolveSessionProfile
import dev.jishu.agent.core.COMPACT_NO_SAFE_CUT
import dev.jishu.agent.core.COMPACT_TOO_FEW
import dev.jishu.agent.runtime.Scheduler
import dev.jishu.agent.core.Role
import dev.jishu.agent.core.Risk
import dev.jishu.agent.core.TaskItem
import dev.jishu.agent.core.TaskLogic
import dev.jishu.agent.core.StepState
import dev.jishu.agent.gui.A11yBootstrap
import dev.jishu.agent.gui.A11yService
import dev.jishu.agent.llm.BalanceClient
import dev.jishu.agent.mcp.McpManager
import dev.jishu.agent.mcp.McpStatus
import dev.jishu.agent.runtime.AndroidToolRuntime
import dev.jishu.agent.store.SessionMeta
import dev.jishu.agent.store.SessionRepo
import dev.jishu.agent.store.SessionUsage
import dev.jishu.agent.store.TeamRepo
import dev.jishu.agent.store.TeamTask
import dev.jishu.agent.tools.DispatchTeamTool
import dev.jishu.agent.tools.TeamTaskSpec
import dev.jishu.agent.tools.*
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import dev.jishu.agent.runtime.RunnerService
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 界面用的消息。
 *
 * @Immutable 是性能注解，不是装饰：images 是 List<String>，而 List 接口无法被 Compose
 * 编译器证明稳定，整个类因此被判为 unstable，MessageRow 每次重组都不能跳过——
 * 20 条可见消息会跟着一起重排。标了 Immutable 就是向编译器承诺「实例构造后不再改变」，
 * 这里确实是 data class + 全 val、从数据库读出后不再修改，承诺成立。
 */
@Immutable
data class UiMessage(
    val role: Role,
    val text: String,
    val toolName: String? = null,
    val toolOk: Boolean = true,
    val reasoning: String = "",
    /** 用户消息附带的图片本地路径，用于气泡里画缩略图 */
    val images: List<String> = emptyList(),
    /** 用户消息附带的文件（非图片），气泡里显示文件名/大小 */
    val files: List<Attachment> = emptyList(),
    /** 工具执行耗时（毫秒）；非工具消息为 0 */
    val ms: Long = 0,
    /** 工具调用参数摘要（ToolStarted.argsPreview）；非工具消息为空 */
    val toolArgs: String = "",
    /** 助手消息的思考耗时（毫秒）：思考块折叠时显示「想了 3.2 秒」 */
    val reasoningMs: Long = 0,
    /** 落库时间（毫秒）；0 = 未落库（流式中）或老数据。轻点气泡展开的那行时间用它 */
    val createdAt: Long = 0L,
    /** 助手回复是哪个模型写的（短名）；空串 = 非助手消息或老数据 */
    val model: String = "",
    /** 本条回复的真实用量（服务端 usage）；全 0 = 没记录，界面按字数估算并标 ≈ */
    val promptTokens: Int = 0,
    val completionTokens: Int = 0,
    val cachedTokens: Int = 0,
    /** 本条回复的生成耗时（毫秒）：首个增量到流结束，用来算 tok/s；0 = 未知 */
    val genMs: Long = 0L,
    /**
     * 本地系统提示行（不落库，只在当前进程内可见）。
     *
     * 用来把「这一轮被手动停止」这类边界事件在消息流里留一条痕迹：
     * 以前停止只飘一条 shell.notice，几秒后自己消失，翻回去看不出这里为什么断了，
     * 观感上就像「它自己卡住不说话了」。非空时按居中灰字渲染，不占气泡。
     */
    val note: String = "",
    /**
     * 列表稳定标识，仅用于 LazyColumn 的 key。
     *
     * 为什么不用下标做 key：聊天列表有两种真实会发生的「非追加」变更——撤回最后一条
     * ([deleteMessage]) 与重新生成 ([regenerate])，它们会移除/替换列表尾部元素。
     * 用下标当 key 时，被移除位置上原本挂着的是「展开中的工具卡」这类 local state，
     * Compose 会把这个 state 顺势交给接替该位置的新消息，表现为「删掉一条后，
     * 上一条的工具卡莫名展开了」。给每条消息一个自增 id 后，位置与身份解耦。
     *
     * 从数据库读出的历史消息在 [toUiMessage] 里现分配，流式新增的消息在创建处分配，
     * 同一次进程内不会重复（进程重启后整体重排也无所谓：key 只需要在一次组合内稳定）。
     */
    val key: Long = nextUiKey(),
    /**
     * 对应的数据库主键；0 表示这条没有落库（本地提示行、流式占位、临时摘要头）。
     *
     * 为什么单独带一份：删除 / 撤回这类操作原先靠「界面下标 → 在库里按同一口径重数到第 N 条」，
     * 口径要两边严格一致才不出错。可界面里混着不落库的本地行（note 提示、出错行、流式占位），
     * 一旦中间多一条，重数就整体错位，表现是「点删除，删掉的是相邻那条问答」。
     * 主键由 SQLite 只增不减地分配，跨轮次稳定，用它定位不需要任何口径约定。
     */
    val dbId: Long = 0,
)

/** UiMessage 的 key 发号器。只在主线程（组合/状态更新）取号，无需同步。 */
private var uiKeySeq = 0L
private fun nextUiKey(): Long = ++uiKeySeq

/** 插话（待发）气泡的 key 发号器：同样只在主线程取号。 */
private var pendingKeySeq = 0L

/**
 * 全局状态：手写 ViewModel（离线无 lifecycle-viewmodel-compose）。
 */
class AppState(val ctx: Context) {
    // 后台协程作用域。声明必须早于 init：冷启动懒加载(见下)要在 init 里 launch，
    // Kotlin 属性按声明顺序初始化，scope 放最前面才不会 NPE。
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    // prefs/repo 是轻量构造(SharedPreferences/Room 建连不查库)，保持同步——
    // 后面一堆 by mutableStateOf 的初始值要从 prefs 读，异步不了。
    val prefs = Prefs(ctx)
    val repo = SessionRepo(ctx)

    /**
     * 余额领域（重构第 4 层第 1 步，见 BalanceState.kt）。
     *
     * 为什么是显式转发而不是构造签名里的接口委托：Kotlin 的构造委托目标必须在
     * 构造参数处可解析，而它依赖的 prefs/scope 是类体属性，顺序上办不到。
     * 转发写法调用点完全一样（state.balance / state.refreshBalance()），
     * 且 State 对象本身可以在别处独立构造、单测。
     */
    // lambda 延迟求值：构造到这里时 modelState 还没构造（声明在下方模型段），
    // 传值会固化成「全局档案」；传 lambda 则每次查余额都现取本会话生效档案
    val balanceState = BalanceState(prefs, scope, profileProvider = { modelState.effectiveProfile() })


    // 冷启动懒加载：ProotEnv/EngineLog/角色 seed 全是重活(解压 busybox、翻 assets、
    // 写文件)，原先同步跑在构造里，首帧被拖住几百毫秒。全部挪 IO 协程：
    // 首帧只做轻量状态初始化，重活跟首帧抢时间，谁先谁后用得出来。
    // 注意 seed 改的是 prefs.charactersJson，而 chars.characters State 在类下方已用旧值
    // 初始化，所以 seed 完成后必须回主线程把 chars.characters 刷新一次。
    init { launchColdStart() }

    /** 冷启动重活装配（第 14 步自 init 抽出，调用时机与原 init 完全一致）。 */
    private fun launchColdStart() {
        scope.launch(Dispatchers.IO) {
            runCatching {
                dev.jishu.agent.core.ProotEnv.init(ctx)
                // 释放静态 busybox 到 App 私有目录(真 chroot 方案核心工具；失败则 wrap fallback proot)
                dev.jishu.agent.core.ProotEnv.ensureBusybox(ctx)
            }
            // 引擎持久化日志：关键节点写文件，断开/崩溃后可直接复盘（logcat 环形 buffer 会被冲掉）
            runCatching { dev.jishu.agent.core.EngineLog.init(ctx) }
            // 首次启动角色库为空时，灌入预置专业角色库(专家)，只灌一次
            runCatching {
                if (!prefs.presetSeeded) {
                    val existing = CharacterCard.listFromJson(prefs.charactersJson)
                    val haveIds = existing.map { it.id }.toSet()
                    val toAdd = ExpertPresets.loadAll(ctx)
                        .filter { it.id !in haveIds }
                    if (toAdd.isNotEmpty()) {
                        prefs.charactersJson = CharacterCard.listToJson(existing + toAdd)
                    }
                    prefs.presetSeeded = true
                } else {
                    // 老用户升级补齐：专家预设库是后加的，之前启动过（presetSeeded 已 true）的
                    // 安装不会走到上面的首灌分支，角色库里就没有那批专家。这里按 id 差集补灌，
                    // 只加 expert_ 前缀的预设，不碰用户自建角色、不重复加。
                    val existing = CharacterCard.listFromJson(prefs.charactersJson)
                    val haveIds = existing.map { it.id }.toSet()
                    val missing = ExpertPresets.loadAll(ctx).filter { it.id !in haveIds }
                    if (missing.isNotEmpty()) {
                        prefs.charactersJson = CharacterCard.listToJson(existing + missing)
                    }
                }
                // 内置写作角色卡（砚青 / 江照）：按 id 差集补齐，老用户升级也能拿到。
                // 与专家库分开一次 runCatching：写卡灌失败不该连累专家库与技能预设。
                runCatching {
                    val existing = CharacterCard.listFromJson(prefs.charactersJson)
                    val haveIds = existing.map { it.id }.toSet()
                    val missingW = WriterPresets.loadAll(ctx).filter { it.id !in haveIds }
                    if (missingW.isNotEmpty()) {
                        prefs.charactersJson = CharacterCard.listToJson(existing + missingW)
                    }
                }
                // 旧内置预设合并：早期 6 个硬编码预设与专家库正文重复，
                // 现在正文只留专家库一份，老条目在这里迁走（必须在专家入库之后跑）
                runCatching { migrateLegacyPresets() }
                // 技能预设库：每次启动都按名补齐（assets 有、设备缺的写入；已有的不覆盖）。
                // 不再挂在 presetSeeded 门闩后面 —— 那样后续版本新增的内置技能老用户永远拿不到。
                SkillPresets.seed(ctx)
                // seed 落盘后刷新内存态，否则角色页看到的是空库
                scope.launch(Dispatchers.Main) {
                    chars.replaceCharacters(CharacterCard.listFromJson(prefs.charactersJson))
                }
            }
            // 上次脚本运行日志：扫 scripts/ 逐个解析，属于纯磁盘活，放 IO 协程补加载
            runCatching { loadLastScriptLog() }

            // 配置能否真正落盘：启动时自检一次。
            //
            // 为什么必须查：SharedPreferences 写入失败是**静默**的（只在 logcat 打一行
            // `E SharedPreferencesImpl: Couldn't rename file ...`，apply() 返回 void）。
            // 实测踩过：jishu.xml 被外部进程改成 SELinux `unlabeled` 标签后，所有设置改完都丢，
            // 界面一切正常、重启就还原，持续十二小时没人发现——用户以为是机枢自己的 bug。
            // 这类故障必须显式告诉用户，否则「改了没生效」会被误判成功能坏了。
            //
            // 用 Toast 而不是 shell.notice：全项目没有任何地方渲染 notice（只赋值不展示），
            // 写进去等于石沉大海。Toast 与设置页备份提示的做法一致。
            runCatching {
                val bad = prefs.diagnoseWriteFailure()
                if (bad != null) {
                    dev.jishu.agent.core.EngineLog.log("config", "WRITE_FAIL $bad")
                    withContext(Dispatchers.Main) {
                        android.widget.Toast.makeText(
                            ctx,
                            "配置保存失败：$bad",
                            android.widget.Toast.LENGTH_LONG,
                        ).show()
                    }
                }
            }

            // 配置快照：把当前 jishu.xml 存一份按日期的副本（保留最近 7 份）。
            // 下次再遇到这类「配置被清空/标签损坏」的事故，至少有一份可回退的现场，
            // 而不是像这次只能翻到十天前外人留下的 .bak。
            runCatching { dev.jishu.agent.core.ConfigSnapshot.rotate(ctx) }
        }
    }

    /**
     * 配置变更信号（模型切换 / 思考等级）。
     * 这两项不进会话历史，但界面和下一轮请求要立刻生效，
     * 递增计数让 Compose 重组，比抽一整套 Flow 简单。
     */

    /** 主题/玻璃领域（拆分第二轮第 1 步，见 ThemeState.kt）：逻辑已搬走，此处只转发。 */
    val theme = ThemeState(prefs)
    val themeConfig: ThemeConfig get() = theme.themeConfig
    fun applyThemeConfig(cfg: ThemeConfig): Unit = theme.applyThemeConfig(cfg)
    val glassCfg: dev.jishu.agent.core.GlassCfg get() = theme.glassCfg
    fun applyGlass(cfg: dev.jishu.agent.core.GlassCfg): Unit = theme.applyGlass(cfg)
    val savedThemes: List<NamedTheme> get() = theme.savedThemes
    fun applyPreset(preset: ThemePreset): Unit = theme.applyPreset(preset)
    fun presetModified(): ThemePreset? = theme.presetModified()
    fun saveTheme(name: String, overwrite: Boolean = false): Boolean = theme.saveTheme(name, overwrite)
    fun deleteTheme(name: String): Unit = theme.deleteTheme(name)
    fun applySavedTheme(t: NamedTheme): Boolean = theme.applySavedTheme(t)
    fun currentThemeCode(): String = theme.currentThemeCode()
    fun importThemeCode(code: String): ThemeDecodeResult = theme.importThemeCode(code)

    /* ---------------- Linux 环境总览（模块二） ---------------- */

    /** Linux 环境领域（重构第 3 块 + 拆分第二轮第 5 步，见 EnvState.kt）：逻辑已搬走，此处只转发。 */
    val env = EnvState(ctx, prefs, scope, runtimeProvider = { runtime() })

    /* ---------------- 可选工具一键装（模块二） ---------------- */

    /** 每个工具的运行时状态，已迁到 EnvState；这里转发以保持既有读写写法。 */

    fun envToolStatus(id: String): String = env.envToolStatus(id)

    /** 环境域只读快照，供 UI 直接读取（不与 AppState 内部同名的私有转发冲突） */
    val envUi: EnvState get() = env

    fun checkEnvTool(tool: EnvToolItem): Unit = env.checkEnvTool(tool)

    fun installEnvTool(tool: EnvToolItem): Unit = env.installEnvTool(tool)

    /**
     * 同步装一个环境工具（实现已搬入 EnvState）：供插件套件装配用，
     * plugin 构造注入的 installEnvToolSync 回调指向这里。
     */
    private suspend fun installEnvToolSync(tool: EnvToolItem): Pair<Boolean, String> = env.installEnvToolSync(tool)

    /* ---------------- 在线搭建构建工具（全在线：apt JDK + 下 Gradle/SDK + 内置 arm64 工具覆盖） ---------------- */

    var buildEnvMsg: String?
        get() = env.buildEnvMsg
        set(v) { env.buildEnvMsg = v }

    /** 在线搭建构建工具的实时步骤，已迁到 EnvState。 */

    fun setupBuildEnv(): Unit = env.setupBuildEnv()

    /* ---------------- apt 一键换源（Ubuntu/Debian/Kali） ---------------- */

    fun aptMirror(mirrorId: String): Unit = env.aptMirror(mirrorId)

    /* ---------------- 角色卡（模块四） ---------------- */

    /** 角色领域（重构第 10 块，见 CharacterState.kt）。 */
    val chars = CharacterState(prefs, rebindSessionCharacter = { legacyId, expertId -> repo.rebindCharacter(legacyId, expertId) })
    fun importCharacters(json: String): Pair<Int, Int> = chars.importCharacters(json)
    fun exportCharacters(): String = chars.exportCharacters()
    fun activeCharacter(): CharacterCard? = chars.activeCharacter()

    /** 旧预设迁移已搬入 CharacterState（拆分第二轮第 3 步），此处只转发（冷启动 init 调用）。 */
    private fun migrateLegacyPresets(): Unit = chars.migrateLegacyPresets()

    /* ---------------- 我的人设（user chars.persona） ---------------- */


    /** 自动委派总开关：开启后主 Agent 可把子任务派发给"可委派"的专业角色(专家)执行 */

    fun importCardBytes(bytes: ByteArray): CharacterCard? = chars.importCardBytes(bytes)
    fun importCardJson(text: String): CharacterCard? = chars.importCardJson(text)
    fun exportCardPng(card: CharacterCard): ByteArray? = chars.exportCardPng(card)

    /* ---------------- 插件套件（模块三） ---------------- */

    /** 插件套件状态（重构第 6 块，见 PluginState.kt）。 */
    val plugin = PluginState(ctx, prefs, scope, runtimeProvider = { runtime() }, setupBuildEnv = { setupBuildEnv() }, installEnvToolSync = { installEnvToolSync(it) })

    fun installedSkillNames(): Set<String> = plugin.installedSkillNames()
    fun installBundle(bundle: PluginBundle): Unit = plugin.installBundle(bundle)


    /**
     * 模型档案/用量领域（拆分第二轮第 6 步，见 ModelState.kt）：逻辑已搬走，此处只转发。
     * session/shell 声明在本段之后，跨域依赖走 lambda 延迟求值，声明顺序不变。
     */
    val modelState = ModelState(
        prefs, scope, repo,
        sessionIdProvider = { session.sessionId },
        bumpConfigVersion = { shell.bumpConfigVersion() },
        refreshSessions = { refreshSessions() },
    )
    fun switchSessionModel(id: String, model: String = ""): Unit = modelState.switchSessionModel(id, model)
    fun switchGlobalModel(id: String): Unit = modelState.switchGlobalModel(id)
    fun clearProfileBindings(profileId: String): Int = modelState.clearProfileBindings(profileId)
    var sessionModelId: String
        get() = modelState.sessionModelId
        private set(v) { modelState.sessionModelId = v }
    private fun refreshSessionModel(): Unit = modelState.refreshSessionModel()
    var sessionUsage: SessionUsage
        get() = modelState.sessionUsage
        private set(v) { modelState.sessionUsage = v }
    fun refreshSessionUsage(): Unit = modelState.refreshSessionUsage()
    fun sessionCost(): Double? = modelState.sessionCost()
    fun effectiveProfile(): ModelProfile = modelState.effectiveProfile()
    fun currentModelName(): String = modelState.currentModelName()
    fun setThinkingLevel(level: String): Unit = modelState.setThinkingLevel(level)
    suspend fun fetchModels(baseUrl: String, apiKey: String): Result<List<String>> =
        modelState.fetchModels(baseUrl, apiKey)


    /** 跨会话长期记忆（与模型配置一起存在 files/memory.json） */
    val memory = dev.jishu.agent.core.MemoryStore(ctx.filesDir)

    // 提示词分层资产：首启释放 assets/prompts 到 filesDir/prompts（已存在不覆盖，保留用户修改）
    init { dev.jishu.agent.core.PromptAssets.init(ctx) }

    val gitRepo = GitRepo(ctx.applicationInfo.nativeLibraryDir)

    val registry = ToolRegistry(
        listOf(
            ShellTool(prefs),
            ReadTool(), WriteTool(), EditTool(), LsTool(), GlobTool(), GrepTool(), ProjectIndexTool(),
            DirectoryTreeTool(), ReadMultipleTool(), AskUserTool(),
            UiDumpTool(), UiActionTool(), ScreenshotTool(), BgTool(prefs),
            UiFindTool(), UiStatusTool(), UiGuideTool(), UiOcrTool(), VirtualDisplayTool(),
            ClipTool(ctx), MemoryTool(memory),
            NotifyListTool(ctx), NotifyClearTool(),
            WebFetchTool(), HttpRequestTool(), WebSearchTool(),
            CalendarTool(ctx), UsageStatsTool(ctx),
            // 脚本库：一套点击流程存下来，以后一条命令重跑
            ScriptTool(ctx),
            AppTool(ctx),
            SkillListTool(), SkillReadTool(), NoteTool(),
            // 会话任务：多步骤指令的执行进度，落 DB，压缩/重启都不丢
            TaskTool(repo),
            // 会话历史检索：压缩后原文仍可查回（摘要没有的细节在这里）
            HistoryTool(repo),
            // 自带构建管道：proot 二进制随 APK 打包，rootfs 在 /data/local/tmp
            EnvTool(ctx.applicationInfo.nativeLibraryDir),
            BuildTool(ctx.applicationInfo.nativeLibraryDir, repo, prefs.projectDir),
            // GitHub 远程辅：默认关，设置里开并配 token 才生效；push/pr 走人工审批
            GitTool(ctx.applicationInfo.nativeLibraryDir, prefs.githubStore, { prefs.githubEnabled }, repo),
            SysCtlTool(),
            // 生图 / 生视频：走独立的媒体模型配置（设置 → 生图与生视频）
            ImageGenTool(ctx, prefs), VideoGenTool(ctx, prefs),
        )
    )

    val engine = AgentEngine(
        ctx, prefs, repo, registry,
        File(ctx.filesDir.absolutePath),
        File(ctx.cacheDir.absolutePath),
        memory,
    )

    // 专家委派：engine 建成后注册 delegate_task，闭包访问 engine + 角色库，并做防递归
    init {
        val delegateTool = DelegateTaskTool().apply {
            runner = { roleId, task ->
                if (engine.isInSubAgent()) "错误：专家不能再委派(防止无限递归)，请自己完成或直接给出结论。"
                else engine.runSubAgent(roleId, task)
            }
            rolesProvider = { chars.characters.filter { it.enabled && it.delegatable }.map { it.id to it.name } }
        }
        registry.register(delegateTool)
        // 多 Agent 团队派遣：dispatcher 闭包访问 teamRepo/prefs/gitRepo，工具层零依赖
        val dispatchTool = DispatchTeamTool().apply {
            dispatcher = { goal, specs -> teamDispatch(goal, specs) }
        }
        registry.register(dispatchTool)
    }

    /**
     * 多 Agent 团队领域（拆分第二轮第 8 步，见 TeamState.kt）：逻辑已搬走，此处只转发。
     * 声明位置与拆分前团队段一致（engine 组装 init 之后，不改声明顺序）；
     * session/shell/git 持有层声明在本段之后，跨域依赖走 lambda 延迟求值。
     * DispatchTeamTool 的 dispatcher 闭包保持指向下面的 teamDispatch 转发：
     * 闭包调用时 team 早已构造完成，改指 team.teamDispatch 无收益、只多一处改动。
     */
    val team = TeamState(
        ctx, prefs, repo, registry, memory, gitRepo, scope,
        sessionIdProvider = { session.sessionId },
        runtimeProvider = { runtime() },
        onNotice = { shell.notice = it },
        ensureProjectGit = { git.ensureProjectGit(it) },
        worktreePathFor = { project, branch -> git.worktreePathFor(project, branch) },
        isGitBusy = { git.gitBusy },
        setGitBusy = { git.gitBusy = it },
        refreshGitStatus = { git.refreshGitStatus() },
        notifyTeamStatus = { taskId, status -> notifyTeamStatus(taskId, status) },
        cancelTeamNotify = { taskId, status -> cancelTeamNotify(taskId, status) },
    )
    val teamRepo: TeamRepo get() = team.teamRepo
    var teamTasks: List<TeamTask>
        get() = team.teamTasks
        private set(v) { team.teamTasks = v }
    var teamConflict: TeamState.TeamConflict?
        get() = team.teamConflict
        private set(v) { team.teamConflict = v }
    fun refreshTeamTasks(): Unit = team.refreshTeamTasks()
    suspend fun teamDispatch(goal: String, specs: List<TeamTaskSpec>): String =
        team.teamDispatch(goal, specs)
    fun dispatchTeamFromUi(goal: String, specs: List<TeamTaskSpec>) =
        team.dispatchTeamFromUi(goal, specs)
    fun mergeTeamTask(id: String): Unit = team.mergeTeamTask(id)
    fun loadTaskDiff(projectDir: String, branch: String, cb: (String) -> Unit) =
        team.loadTaskDiff(projectDir, branch, cb)
    fun loadTaskDiffText(projectDir: String, branch: String, cb: (String) -> Unit) =
        team.loadTaskDiffText(projectDir, branch, cb)
    fun loadTeamConflicts(taskId: String, projectDir: String, branch: String) =
        team.loadTeamConflicts(taskId, projectDir, branch)
    fun loadConflictStages(projectDir: String, file: String, cb: (String, String, String) -> Unit) =
        team.loadConflictStages(projectDir, file, cb)
    fun resolveConflict(file: String, side: String, done: () -> Unit) =
        team.resolveConflict(file, side, done)
    fun reworkTeamTask(id: String): Unit = team.reworkTeamTask(id)
    fun stopTeamTask(id: String): Unit = team.stopTeamTask(id)
    fun deleteTeamTask(id: String): Unit = team.deleteTeamTask(id)

    /** 会话内容领域（重构第 9 块，见 SessionState.kt；第 10 步起含 reload/任务逻辑）。 */
    val session = SessionState(
        ctx, prefs, repo, scope,
        shellProvider = { shell },
        jobProvider = { job },
        turnBusyProvider = { turn.busy },
        sendMessage = { send(it) },
    )

    /**
     * 当前会话的归档摘要（模型侧只看得到它 + 之后的消息，原文仍在 session.messages 里）。
     *
     * 为什么单独放一个字段而不塞进 session.messages：压缩改成「水位线归档」后，摘要不再落库成
     * 一条 SYSTEM 消息（那样会跟真实消息混在一起、还要参与排序和下标计算）。
     * 它只是 sessions 表上的一个字段，界面读出来画成顶部一张卡片即可。
     */

    /** 已归档的最后一条消息 id；0 表示这条会话从未压缩过。界面用它标出「摘要分界线」 */

    /** 已归档的消息条数（仅用于摘要卡上显示「前 N 条已归档」） */

    /** 当前会话的任务清单（按创建顺序）。模型用 task_plan 建、task_update 改，这里只负责显示 */
    /**
     * 「重新编辑」的一次性投递：把被撤回的用户消息送回输入框。
     * 输入框状态在 ChatScreen 内部，这里用一次性事件桥接，避免把草稿提升成全局状态。
     */
    /** 输入区领域（重构第 5 块，见 ComposerState.kt）：草稿、附件、分享。 */
    val composer = ComposerState()
    // 终端：TerminalState 与列表滚动 state 都提升到 AppState。
    // 之前在 TerminalScreen 里用 remember，切 tab 组合销毁就重建：历史清空、位置回顶；
    // 而 LaunchedEffect(lines.size) 在重新进入组合时必跑一次，把列表 animate 到底部 ——
    // 表现就是「终端页切来切去自己会动」。提升后历史与位置都随 AppState 存活。
    val terminal = TerminalState({ runtime() }, prefs.useRootByDefault)
    val terminalList = LazyListState()
    // 各页主滚动 state：提升到 AppState，切 tab / 页内返回(如角色详情返回列表)时
    // 页 Composable 销毁重建，用同一个 state 实例就能恢复滚动位置，不再回顶/跳一下
    // (原来 remember 在页内，销毁即丢)。只放"页面主滚动"；对话框/思考块/限高块内的
    // 子滚动是临时态，不提。对话页 listState 按需求不动(随停看历史不被拉)。
    val charsList = LazyListState()
    val settingsScroll = ScrollState(0)
    // 能力/脚本/对话页主滚动 state 同理提升(终端消息流有 auto-scroll，按需求不碰)。
    // 对话页 listState 用法全部是"读/操作同一实例"，换成 AppState 实例后逻辑一行不改，
    // 只是跨 tab 保持位置，正好修"回对话页跳一下"，不破坏随停不被拉。
    val toolsList = LazyListState()
    val scriptsList = LazyListState()
    val chatList = LazyListState()
    /** 界面壳状态（重构第 8 块，见 UiShellState.kt）。 */
    val shell = UiShellState(ctx, prefs, scope)
    /** 管理中心 host 状态（设置改二级页批 1，见 SettingsHost.kt）：随 App 存活，切页不丢。 */
    val settingsHost = SettingsHostState(ctx, prefs, scope)
    /** 工具与能力 host 状态（设置改二级页批 3，见 ToolsHost.kt）：随 App 存活，切页不丢。 */
    val toolsHost = ToolsHostState(prefs, scope)
    /**
     * 回合执行领域（重构第 2 步，见 TurnState.kt）。17 个字段整体迁出。
     *
     * **按会话各存一份**：从前是全局一份，切到 B 会话时还在跑的 A 的
     * runningTool / 轮次进度 / 起始时间要么被清掉（切回来就「长命令丢了、
     * 副标题不显示第几轮和时长」），要么原样挂在 B 的界面上（串台）。
     * 两种错法来自同一个根因——「一轮的状态属于哪个会话」这件事只有一个答案：
     * 它属于跑它的那个会话。所以这里用 sessionId 分桶，`turn` 永远指向
     * 当前会话那一份，切会话等于换一份看。
     */
    private val turnBySession = java.util.concurrent.ConcurrentHashMap<Long, TurnState>()

    /** 取某个会话的回合状态（没有就建一个空的） */
    fun turnFor(sid: Long): TurnState = turnBySession.getOrPut(sid) { TurnState(scope) }

    /** 当前会话的回合状态 */
    val turn: TurnState get() = turnFor(session.sessionId)

    /** 会话加载中标志已随 reload 搬入 SessionState（拆分第二轮第 10 步），此处只转发。 */
    var loading: Boolean
        get() = session.loading
        set(v) { session.updateLoading(v) }

    /** 会话管理领域（拆分第二轮第 11 步，见 SessionManager.kt）：逻辑已搬走，此处只转发。 */
    val sessionManager = SessionManager(
        ctx, prefs, repo, scope, session, shell, chars, engine, memory, chatList,
        stopSpeaking = { stopSpeaking() },
        setSessionModelId = { sessionModelId = it },
        setSessionUsage = { sessionUsage = it },
        refreshSessionModel = { refreshSessionModel() },
        refreshSessionUsage = { refreshSessionUsage() },
        prepareBranchWorkspace = { prepareBranchWorkspace(it) },
        refreshGitStatus = { refreshGitStatus() },
        cleanupSessionGit = { cleanupSessionGit(it) },
        turnBusyProvider = { turn.busy },
        toast = { toast(it) },
        runningJobProvider = { runningJobs[it] },
        removeRunningJob = { runningJobs.remove(it) },
        runningJobsEmpty = { runningJobs.isEmpty() },
        finishTurnRound = { turnBySession[it]?.finishRound() },
        clearPendingFor = { pendingBySession.remove(it); pendingUiBySession.remove(it) },
        removeRecentFinishes = { sid -> recentFinishes.removeAll { it.sid == sid } },
        pendingNotEmpty = { pendingQueue(it).isNotEmpty() },
        drainPending = { drainPending(it) },
    )
    val sessionMetas: List<SessionMeta> get() = sessionManager.sessionMetas
    val sessionCharacterName: String get() = sessionManager.sessionCharacterName
    private fun syncSessionCharacterName(): Unit = sessionManager.syncSessionCharacterName()
    private fun isPinnedSession(sid: Long): Boolean = hub.isPinnedSession(sid)

    /** 审批与追问领域（重构第 7 块，见 ApprovalState.kt）。 */
    val approvalState = ApprovalState(scope)

    /* ---------------- 任务中枢 + 通知闭环（P1：AppState 只做接线，逻辑在 RunCenter / NotifyPolicy） ---------------- */

    /** 导航/中枢/通知/分享领域（拆分第二轮第 9 步，见 HubState.kt）：逻辑已搬走，此处只转发。 */
    val hub = HubState(
        ctx, prefs, repo, scope, shell, composer, approvalState,
        sessionIdProvider = { session.sessionId },
        sessionMetasProvider = { sessionMetas },
        currentEphemeralProvider = { currentEphemeral },
        isEphemeralId = { isEphemeralId(it) },
        switchSession = { switchSession(it) },
        refreshTeamTasks = { refreshTeamTasks() },
        stopSpeaking = { stopSpeaking() },
        teamTasksProvider = { teamTasks },
        teamRepoProvider = { teamRepo },
        busySessions = { busySessions() },
        turnForSid = { turnBySession[it] },
        toolLabel = { toolLabel(it) },
    )
    val recentFinishes get() = hub.recentFinishes

    /** 提问通知 id 已随 answerAsk 搬入 ChatState（第 14 步），此处只转发（启动装配监听用）。 */
    private var lastAskNotifyId: Long
        get() = chat.lastAskNotifyId
        set(v) { chat.lastAskNotifyId = v }

    /* ---------------- P2：临时会话 / 朗读 / 文档批注 / 任务审查 ---------------- */

    /** 临时会话状态已随会话管理搬入 SessionManager（拆分第二轮第 11 步），此处只转发。 */
    val currentEphemeral: Boolean get() = sessionManager.currentEphemeral
    private fun isEphemeralId(sid: Long): Boolean = sessionManager.isEphemeralId(sid)

    /** TTS 朗读领域（拆分第二轮第 2 步，见 TtsState.kt）：逻辑已搬走，此处只转发。 */
    val ttsState = TtsState(ctx) { shell.notice = it }
    var speakingText: String
        get() = ttsState.speakingText
        set(value) { ttsState.speakingText = value }
    fun toggleSpeak(text: String): Unit = ttsState.toggleSpeak(text)
    fun stopSpeaking(): Unit = ttsState.stopSpeaking()

    fun newEphemeralSession(): Unit = sessionManager.newEphemeralSession()
    private fun leaveEphemeralIfNeeded(leaving: Long): Unit = sessionManager.leaveEphemeralIfNeeded(leaving)

    fun openDocReader(text: String, messageIndex: Int = -1): Unit = hub.openDocReader(text, messageIndex)
    fun sendDocAnnotations(req: dev.jishu.agent.core.DocRequest, annotations: List<dev.jishu.agent.core.Annotation>) =
        hub.sendDocAnnotations(req, annotations)
    fun openTaskReview(taskId: String): Unit = hub.openTaskReview(taskId)
    fun titleOf(sid: Long): String = hub.titleOf(sid)
    fun openSessionFromHub(sid: Long): Unit = hub.openSessionFromHub(sid)
    fun openTeamBoard(taskId: String = ""): Unit = hub.openTeamBoard(taskId)
    fun openFromNotification(sessionId: Long, teamId: String): Unit = hub.openFromNotification(sessionId, teamId)
    fun hubInput(): dev.jishu.agent.core.HubInput = hub.hubInput()
    fun hubSnapshot(): dev.jishu.agent.core.HubSnapshot = hub.hubSnapshot()
    fun hubBadgeCount(): Int = hub.hubBadgeCount()
    fun hubCounts(excludeSid: Long = 0L): Pair<Int, Int> = hub.hubCounts(excludeSid)
    private fun recordFinish(s: dev.jishu.agent.core.FinishSnap): Unit = hub.recordFinish(s)
    private fun notifyTeamStatus(taskId: String, status: String): Unit = hub.notifyTeamStatus(taskId, status)
    private fun cancelTeamNotify(taskId: String, status: String): Unit = hub.cancelTeamNotify(taskId, status)
    fun acceptShare(text: String, uris: List<android.net.Uri>): Unit = hub.acceptShare(text, uris)

    /* ---------------- 脚本库 ---------------- */

    /**
     * 脚本库：UI 和 script_* 工具读写同一份文件存储。
     * 用户在页面上改一条、模型那边立刻就能读到，不存在两份数据不一致的问题。
     */
    val scripts = dev.jishu.agent.script.ScriptStore(ctx.filesDir)

    /** 脚本库状态（重构第 6 块，见 PluginState.kt 的 ScriptState）。 */
    val script = ScriptState(ctx, scope, scripts)
    /**
     * 脚本逐步日志（实时追加），跑完替换成完整报告。
     *
     * 初始值留空，真正的历史日志由 [loadLastScriptLog] 在 IO 线程补上：
     * 原来这里直接调 restoreScriptLog()，而它是「列目录 + 逐个 readText + JSON 解析」
     * 全量扫一遍 scripts/，跑在 AppState 构造里就是主线程磁盘 IO，
     * 脚本攒到几十个时首帧会明显发顿。日志晚几十毫秒出现毫无影响。
     */

    fun loadLastScriptLog(): Unit = script.loadLastScriptLog()
    fun refreshScripts(): Unit = script.refreshScripts()
    fun runScript(cfg: dev.jishu.agent.script.Script): Unit = script.runScript(cfg)
    fun clearScriptLog(): Unit = script.clearScriptLog()
    fun stopScript(): Unit = script.stopScript()

    /** 审批倒计时（秒），已迁到 ApprovalState。 */
    /** 版本控制领域（重构第 4 块 + 拆分第二轮第 7 步，见 GitState.kt）：逻辑已搬走，此处只转发。 */
    val git = GitState(
        prefs, repo, scope, gitRepo,
        runtimeProvider = { runtime() },
        sessionIdProvider = { session.sessionId },
        onNotice = { shell.notice = it },
    )


    /**
     * 停止按钮的二次确认。
     *
     * 为什么要确认：停止是不可撤销的——协程一 cancel，正在跑的整轮（可能已经跑了几十次
     * 工具调用、读了十几个文件）就作废，只能从头再来。而停止按钮在顶栏和「正在跑」进度行
     * 各有一个，位置都贴着常用点击区，误触代价很高。实测日志里出现过「跑 17 轮后被停」
     * 却没有任何后续操作的情况，用户自己都没意识到点了停止。
     */

    /**
     * 正在撤回上一条提问：DB 删除是异步的，这期间发送会让新消息落在
     * 「id >= 锚点」区间里被一起删掉，所以必须挡住发送。
     */

    /**
     * 系统「设置 → 无障碍」里是否已勾选本服务。
     *
     * 与 [shell.a11yReady] 分开记：勾上了但服务进程还没连上（刚覆盖安装、进程被杀）
     * 时界面类工具其实调不通，这时不能对用户说「已就绪」。
     */

    /* ---------------- 账户余额 ---------------- */
    // 已抽到 BalanceState.kt（BalanceFields 接口委托）：字段读写路径不变，实现在那边。

    /** MCP 字段随 O 段迁入 GitState（见 GitState.kt 类头），此处转发；refreshMcp 仍在下方。 */
    val mcp: McpManager get() = git.mcp
    var mcpStatuses: List<McpStatus>
        get() = git.mcpStatuses
        private set(v) { git.mcpStatuses = v }

    /**
     * 待发队列/回合协程/自动返航领域（拆分第二轮第 12 步，见 PendingState.kt）：
     * 逻辑已搬走，此处只转发。声明位置与拆分前 P 段一致，不改声明顺序；
     * 上方 session/sessionManager 的 lambda 引用 runningJobs/pending* 时走下面 getter，
     * 求值发生在构造完成后。
     */
    val pending = PendingState(
        ctx, prefs, scope, session, shell, composer,
        runtimeProvider = { runtime() },
        refreshSessions = { refreshSessions() },
        sendMessage = { text, atts, mode -> send(text, atts, mode) },
    )
    private val runningJobs: MutableMap<Long, Job> get() = pending.runningJobs
    private val job: Job? get() = pending.job
    fun busySessions(): List<Long> = pending.busySessions()
    private val leftThisTurn: java.util.concurrent.ConcurrentHashMap<Long, Boolean>
        get() = pending.leftThisTurn
    private fun leavesForeground(name: String, argsPreview: String): Boolean =
        pending.leavesForeground(name, argsPreview)
    private fun returnToChat(reason: String): Unit = pending.returnToChat(reason)
    private fun clearReturnState(sid: Long): Unit = pending.clearReturnState(sid)
    private val pendingBySession:
        java.util.concurrent.ConcurrentHashMap<Long, java.util.concurrent.ConcurrentLinkedQueue<PendingMsg>>
        get() = pending.pendingBySession
    private fun pendingQueue(sid: Long): java.util.concurrent.ConcurrentLinkedQueue<PendingMsg> =
        pending.pendingQueue(sid)
    private val pendingUiBySession: MutableMap<Long, List<PendingMsg>>
        get() = pending.pendingUiBySession
    val pendingUi: List<PendingMsg> get() = pending.pendingUi
    private fun syncPendingUi(sid: Long): Unit = pending.syncPendingUi(sid)

    /**
     * 排队中的一条待发送消息（插话）。
     *
     * [key] 用于 LazyColumn 稳定标识：这条气泡会在队列里停留一段时间，
     * 期间可能前面还有别的插话被撤回，用下标做 key 会让状态串台。
     */
    data class PendingMsg(
        val text: String,
        val images: List<String> = emptyList(),
        val files: List<dev.jishu.agent.core.Attachment> = emptyList(),
        val key: Long = ++pendingKeySeq,
        /**
         * 这条当初用什么方式发的：INTERJECT = 推到引擎插话总线，「下一步生效」；
         * QUEUE = 只入队，等当前回合完全跑完才作为一个新回合发出去。
         * 界面据此显示不同提示（「下一步生效」/「本轮结束后发送」）。
         */
        val mode: dev.jishu.agent.core.SendMode = dev.jishu.agent.core.SendMode.INTERJECT,
    )

    private fun enqueuePending(m: PendingMsg): Unit = pending.enqueuePending(m)
    private fun confirmInjected(text: String, sid: Long): Unit = pending.confirmInjected(text, sid)
    fun sendPendingNow(index: Int): Unit = pending.sendPendingNow(index)
    private fun syncClearPending(): Unit = pending.syncClearPending()
    fun removePending(index: Int): Unit = pending.removePending(index)
    fun recallPending(index: Int): Unit = pending.recallPending(index)
    fun clearPending(): Unit = pending.clearPending()


    fun removeSession(id: Long): Unit = sessionManager.removeSession(id)

    /**
     * 聊天回合领域（拆分第二轮第 13 步，见 ChatState.kt）：逻辑已搬走，此处只转发。
     * 声明前移到启动 init 之前：启动装配里同步调用 refreshMcp() 转发到 chat，
     * 若 chat 声明在 init 之后，此刻 backing field 仍为 null 会 NPE；chat 的全部依赖
     * （pending/git/ttsState/approvalState 等）在此之前均已构造，前移不改变其它语义；ChatHost 匿名实现只转发既有成员，
     * 构造时不求值，回调发生时 AppState 已构造完成。
     */
    val chat = ChatState(
        ctx, prefs, repo, scope, engine, registry, chars, shell, session, composer,
        approvalState, balanceState, ttsState, pending, git,
        host = object : ChatHost {
            override val turn: TurnState get() = this@AppState.turn
            override fun turnFor(sid: Long): TurnState = this@AppState.turnFor(sid)
            override fun effectiveProfile(): ModelProfile = this@AppState.effectiveProfile()
            override fun refreshSessions(): Unit = this@AppState.refreshSessions()
            override fun autoTitleFromFirstUser(sid: Long): Unit =
                this@AppState.autoTitleFromFirstUser(sid)
            override fun autoExtractMemory(sid: Long): Unit =
                this@AppState.autoExtractMemory(sid)
            override fun recordFinish(s: dev.jishu.agent.core.FinishSnap): Unit =
                this@AppState.recordFinish(s)
            override fun titleOf(sid: Long): String = this@AppState.titleOf(sid)
            override fun refreshSessionUsage(): Unit = this@AppState.refreshSessionUsage()
            override fun isEphemeralId(sid: Long): Boolean = this@AppState.isEphemeralId(sid)
            override fun reload(afterLoad: (() -> Unit)?): Unit =
                this@AppState.reload(afterLoad)
            override fun runtime(): AndroidToolRuntime = this@AppState.runtime()
            override fun isPinnedSession(sid: Long): Boolean = this@AppState.isPinnedSession(sid)
            override fun switchSession(id: Long): Unit = this@AppState.switchSession(id)
        },
    )
    fun clearAlwaysAllow(): Unit = chat.clearAlwaysAllow()
    fun send(
        text: String,
        atts: List<Attachment> = emptyList(),
        mode: dev.jishu.agent.core.SendMode = dev.jishu.agent.core.SendMode.INTERJECT,
    ): Unit = chat.send(text, atts, mode)
    fun refreshMcp(): Unit = chat.refreshMcp()
    fun stop(): Unit = chat.stop()
    /** 全部在跑的工作数：会话回合 + 团队任务（退出判据/弹窗文案用）。 */
    fun busyWorkCount(): Int = busySessions().size + team.runningTeamCount()
    fun stopAll() {
        chat.stopAll()
        team.stopAllTeamTasks()
    }
    private fun drainPending(sid: Long): Unit = chat.drainPending(sid)
    fun continueWriting(): Unit = chat.continueWriting()
    fun regenerate(): Unit = chat.regenerate()
    fun switchAnswerVariant(userOrdinal: Int, delta: Int): Unit =
        chat.switchAnswerVariant(userOrdinal, delta)
    private fun toast(msg: String): Unit = chat.toast(msg)
    fun compressNow(): Unit = chat.compressNow()
    fun continueStep(): Unit = chat.continueStep()
    fun answerApproval(decision: ApprovalDecision, token: Long? = null): Unit =
        chat.answerApproval(decision, token)
    fun forkFromMessage(index: Int): Unit = chat.forkFromMessage(index)
    fun recallUser(index: Int): Unit = chat.recallUser(index)
    fun deleteMessage(index: Int): Unit = chat.deleteMessage(index)
    fun rewind(): Unit = chat.rewind()
    private fun toolLabel(name: String): String = chat.toolLabel(name)
    init { launchStartup() }

    /** 启动装配：会话恢复/AskBus 监听/闹钟补排/维护（第 14 步自 init 抽出，时机不变）。 */
    private fun launchStartup() {
        // 冷启动：主线程只做内存占位，所有查库统一进 IO。
        //
        // 原来这里在主线程连查 4 次库（latestSessionId / createSession / sessionCharacter /
        // sessionModel / listSessions），冷启动首帧被 SQLite 拖住，低端机上白屏几百毫秒。
        // 现在先置 loading=true 占位（避免「空消息 → EmptyState 闪一下又被顶掉」），
        // 查完再一次性回主线程写状态。
        loading = true
        scope.launch {
            val boot = withContext(Dispatchers.IO) {
                // 启动清理：上个进程残留的临时会话（含消息/任务/用量）先删掉，绝不恢复
                runCatching { repo.purgeEphemeral() }
                runCatching {
                    // 优先恢复「上次停留」的会话，而不是「最近更新」的那个：
                    // 切到旧会话后回桌面、进程被回收，重开时按 updated_at 会跳到别的会话。
                    val remembered = prefs.lastSessionId
                    val sid = (if (remembered > 0 && repo.sessionExists(remembered)) remembered else null)
                        ?: repo.latestSessionId()
                        ?: repo.createSession("第一个会话", branch = "main", workdir = prefs.projectDir)
                    // 角色 + 模型档案一次查出：原来这里分两条 SELECT，冷启动多一趟游标往返
                    val binds = repo.sessionBindings(sid)
                    Triple(sid, binds.characterId, binds.modelProfile)
                }.getOrNull()
            }
            withContext(Dispatchers.Main) {
                val b = boot
                if (b == null) {
                    // 查库失败不能把界面永远卡在 loading：空白比错误提示更让人困惑
                    loading = false
                    shell.notice = "会话加载失败，可尝试新建对话"
                    return@withContext
                }
                // 查库这几毫秒里用户可能已经点了「新建会话」或切了会话，
                // 这时绝不能拿旧的启动结果把他的选择盖掉。
                if (session.sessionId != 0L) return@withContext
                session.open(b.first)
                // 记住「真实停留」的会话：早先只读不写，lastSessionId 恒为 0，
                // 启动永远回退到 latestSessionId()，多会话时切到旧会话重开就被顶回最新那个。
                prefs.lastSessionId = b.first
                // 冷启动同样按阅读位置落点：上次停在中间就回到原处，否则跳底。
                val memo = prefs.scrollPosOf(b.first)
                if (memo != null) {
                    shell.requestRestoreScroll(b.first, memo.first, memo.second)
                } else {
                    shell.jumpToBottomSessionId = b.first
                }
                // 恢复会话也要把绑定的角色同步给引擎：否则从启动/重启恢复进来的会话
                // currentCharacterId 是空的，角色人设拼不进系统提示，机枢用默认身份回。
                engine.currentCharacterId = b.second
                sessionModelId = b.third
                // 冷启动恢复的会话也要带上它自己的用量，否则副标题会先显示 0 再跳变
                refreshSessionUsage()
                syncSessionCharacterName()
                loading = false
                reload()
                // 会话列表缓存也异步填：进「能力」页时已经是真实数量，不再先闪 0
                refreshSessions()
            }
        }
        refreshA11y()
        // 技能种子是文件 IO，首屏用不到它，放后台跑
        scope.launch(Dispatchers.IO) { seedSkillsIfEmpty() }
        scope.launch(Dispatchers.IO) { ensureProjectInited() }
        // 升级/清后台后系统可能丢掉闹钟，进应用时补排一次
        runCatching { Scheduler.rescheduleAll(ctx) }
        // 自动化规则与每日简报的闹钟同样补排（与定时任务同一套骨架，id 空间独立）
        runCatching { dev.jishu.agent.runtime.RuleEngine.rescheduleAll(ctx) }
        if (prefs.mcpServers.any { it.enabled && it.url.isNotBlank() }) refreshMcp()
        // 启动维护（IO 线程，不拖慢首屏）：
        // 1) 历史 null 污染一次性回写，之后所有读取路径都不必再靠运行时兜底；
        // 2) 上次是否异常退出，有崩溃日志就提示用户（并把路径给他，能让我直接读）。
        scope.launch(Dispatchers.IO) {
            val fixed = if (prefs.legacyScrubDone) 0 else runCatching {
                repo.scrubLegacyNulls()
            }.getOrDefault(0).also { prefs.legacyScrubDone = true }
            val crash = CrashGuard.lastCrash(ctx)
            withContext(Dispatchers.Main) {
                if (fixed > 0) shell.notice = "已修复 $fixed 条历史消息里的空值污染"
                if (crash != null && crash.name != prefs.lastCrashSeen) {
                    prefs.lastCrashSeen = crash.name
                    shell.notice = "上次启动异常退出，崩溃日志：${crash.absolutePath}（可以让我读它分析）"
                }
            }
        }

        /*
         * 工具线程喊话 → 主线程上屏；问题结束后自动收起。
         *
         * 提问卡片现在画在**对话页的流内**（紧挨输入框，见 AskCard），不再是一个
         * 全屏 Dialog。所以这里比审批多两件事必须做：
         *  1) 无条件切回对话页 —— 旧 Dialog 挂根级，用户在设置页也能看见；
         *     改流内之后，停在别的页就等于没弹，引擎会一直挂到超时。
         *     所以不再挑 leftThisTurn / autoReturnToChat，只要来了提问就切到 tab 0。
         *  2) 交给 approvalState.applyAsk 成对管理倒计时（它顺手清空草稿）。
         */
        // 子引擎（团队/委派）审批转发主队列，裁决回填发起引擎
        dev.jishu.agent.core.ApprovalBus.handler = { req, resolver ->
            scope.launch(Dispatchers.Main) { chat.showExternalApproval(req, resolver) }
        }
        dev.jishu.agent.core.ApprovalBus.cancelSessionHandler = { sid ->
            scope.launch(Dispatchers.Main) { chat.clearApprovalForSession(sid) }
        }
        AskBus.listener = { q ->
            scope.launch(Dispatchers.Main) {
                if (q != null) {
                    val askSid = if (q.sessionId > 0L) q.sessionId else session.sessionId
                    val askEphemeral = isEphemeralId(askSid)
                    val fg = dev.jishu.agent.core.CapsuleBus.isForeground()
                    // 通知优先且不在前台：不切页、不切会话、不返航，只发通知等用户点回来。
                    // 关掉 notifyFirst 则完全恢复旧行为（切对话页 + 必要时自动返航）。
                    // 临时会话不推通知（内容会留在通知栏，点进去也找不到已删会话），仍按旧路径回到卡片。
                    val notifyOnly = prefs.notifyFirst && !fg && !askEphemeral
                    if (!notifyOnly) {
                        shell.navIntent = NavIntent(Screen.Home)
                        // 提问在另一个会话里发起的：不切会话会看不到卡片（卡片按 sessionId 过滤）
                        if (q.sessionId > 0L && q.sessionId != session.sessionId) switchSession(q.sessionId)
                        // 机枢刚把别的 App 拉到前台（leftThisTurn）时仍要把整个 App 拉回来：
                        // 卡片画在对话页里，App 在后台的话用户根本看不见，引擎只会挂到超时。
                        // 这条是旧版就有、不能丢的行为——NavIntent(Home) 只在 App 内切页，不会拉起进程。
                        if (leftThisTurn[session.sessionId] == true) returnToChat("ask_user")
                    }
                    if (prefs.notifyFirst && !askEphemeral &&
                        dev.jishu.agent.core.NotifyPolicy.shouldNotify(fg, prefs.notifyNeedsYou)) {
                        // 旧提问的通知若还挂着先撤掉（可能因各种原因没走到 else 分支），避免两条通知并存
                        if (lastAskNotifyId > 0L && lastAskNotifyId != q.id) {
                            dev.jishu.agent.core.AgentNotifier.cancelAsk(ctx, lastAskNotifyId)
                        }
                        lastAskNotifyId = q.id
                        dev.jishu.agent.core.AgentNotifier.notifyAsk(
                            ctx = ctx,
                            id = q.id,
                            prompt = q.prompt,
                            sessionId = askSid,
                            sessionTitle = titleOf(askSid),
                            remainSec = AskBus.clampTimeoutSec(q.timeoutSec),
                        )
                    }
                } else {
                    // 提问结束（回答 / 跳过 / 超时 / 中止）：撤掉对应通知
                    if (lastAskNotifyId > 0L) {
                        dev.jishu.agent.core.AgentNotifier.cancelAsk(ctx, lastAskNotifyId)
                        lastAskNotifyId = 0L
                    }
                }
                approvalState.applyAsk(q)
            }
        }
    }

    fun answerAsk(text: String): Unit = chat.answerAsk(text)
    fun skipAsk(): Unit = chat.skipAsk()

    /** 正在探测服务是否已连上：onResume 与进能力页的 LaunchedEffect 常同时触发，防重复起协程 */
    fun refreshA11y(): Unit = shell.refreshA11y()

    /* ---- git / github 开关与仓库就绪（拆分第二轮第 7 步，见 GitState.kt）：逻辑已搬走，此处只转发 ---- */
    var gitEnabled: Boolean
        get() = git.gitEnabled
        private set(v) { git.gitEnabled = v }
    var githubEnabled: Boolean
        get() = git.githubEnabled
        private set(v) { git.githubEnabled = v }
    fun applyGitEnabled(on: Boolean): Unit = git.applyGitEnabled(on)
    fun applyGithubEnabled(on: Boolean): Unit = git.applyGithubEnabled(on)
    private fun ensureProjectInited(): Unit = git.ensureProjectInited()
    private fun ensureProjectGit(project: String): Boolean = git.ensureProjectGit(project)
    private fun worktreePathFor(project: String, branch: String): String = git.worktreePathFor(project, branch)
    private fun prepareBranchWorkspace(sessionId: Long): Unit = git.prepareBranchWorkspace(sessionId)

    /**
     * 启动自愈：覆盖安装后系统会摘掉无障碍服务，有 root 就静默补写回来。
     * 放后台线程，等 3 秒确认结果；失败不吵用户（能力页仍然可以看到未开启状态）。
     */
    fun healA11yOnStart(): Unit = shell.healA11yOnStart()

    /** 当前模型能不能查余额（大多数厂商没有这个接口，那就干脆不显示） */
    // balanceSupported() / refreshBalance() 已随字段一起搬到 BalanceState.kt

    /** 让系统提示缓存失效：设置项（破甲开关、提示词条目）改完必须调用，否则要等重启才生效。 */
    fun invalidatePromptCache(): Unit = engine.invalidatePromptCache()

    /** 推理翻译领域（拆分第二轮第 2 步，见 ReasoningState.kt）：逻辑已搬走，此处只转发。 */
    val reasoning = ReasoningState(prefs, scope, profileProvider = { effectiveProfile() })
    val reasoningZh get() = reasoning.reasoningZh
    val reasoningTranslating get() = reasoning.reasoningTranslating
    fun reasoningZhOf(raw: String): String? = reasoning.reasoningZhOf(raw)
    fun isTranslating(raw: String): Boolean = reasoning.isTranslating(raw)
    fun translateReasoning(raw: String): Unit = reasoning.translateReasoning(raw)

    fun runtime(): AndroidToolRuntime = session.runtime()
    fun reload(afterLoad: (() -> Unit)? = null) = session.reload(afterLoad)
    fun reloadTasks(): Unit = session.reloadTasks()
    fun cancelTask(taskId: Long): Unit = session.cancelTask(taskId)
    fun retryTask(taskId: Long): Unit = session.retryTask(taskId)
    fun clearFinishedTasks(): Unit = session.clearFinishedTasks()
    fun deleteTask(taskId: Long): Unit = session.deleteTask(taskId)
    fun addFutureTask(title: String): Unit = session.addFutureTask(title)
    fun setStepState(taskId: Long, index: Int, state: StepState): Unit = session.setStepState(taskId, index, state)

    fun newSession(): Unit = sessionManager.newSession()
    fun switchSession(id: Long): Unit = sessionManager.switchSession(id)
    fun openCharacterSession(roleId: String): Unit = sessionManager.openCharacterSession(roleId)
    fun refreshSessions(): Unit = sessionManager.refreshSessions()
    fun sessions(): List<SessionMeta> = sessionManager.sessions()
    private fun autoTitleFromFirstUser(sid: Long): Unit = sessionManager.autoTitleFromFirstUser(sid)
    private fun autoExtractMemory(sid: Long): Unit = sessionManager.autoExtractMemory(sid)
    val memoryVersion: Int get() = sessionManager.memoryVersion
    fun bumpMemoryVersion(): Unit = sessionManager.bumpMemoryVersion()
    fun renameSession(id: Long, title: String): Boolean = sessionManager.renameSession(id, title)
    fun setSessionPinned(id: Long, pinned: Boolean): Unit = sessionManager.setSessionPinned(id, pinned)
    fun setSessionArchived(id: Long, archived: Boolean): Unit = sessionManager.setSessionArchived(id, archived)
    fun bindSessionCharacter(roleId: String): Unit = sessionManager.bindSessionCharacter(roleId)
    fun bindSessionCharacterById(sessionId: Long, roleId: String): Unit = sessionManager.bindSessionCharacterById(sessionId, roleId)
    fun unbindSessionCharacter(): Unit = sessionManager.unbindSessionCharacter()
    fun searchSessions(q: String): List<dev.jishu.agent.store.SessionHit> = sessionManager.searchSessions(q)
    fun exportSession(id: Long): Unit = sessionManager.exportSession(id)
    fun exportEvalReport(): Unit = sessionManager.exportEvalReport()
    fun exportEngineLog(): Unit = sessionManager.exportEngineLog()
    /* ---- git 清理/状态/合并/回滚（拆分第二轮第 7 步，见 GitState.kt）：逻辑已搬走，此处只转发 ---- */
    private fun cleanupSessionGit(sessionId: Long): Unit = git.cleanupSessionGit(sessionId)
    fun refreshGitStatus(): Unit = git.refreshGitStatus()
    fun gitLog(): List<Pair<String, String>> = git.gitLog()
    fun mergeCurrentToMain(): Unit = git.mergeCurrentToMain()
    fun rollbackTo(commit: String): Unit = git.rollbackTo(commit)

    fun testConnection(onResult: (String) -> Unit): Unit =
        modelState.testConnection(onResult)


    fun dispose() {
        runCatching { stopSpeaking() }
        runCatching { ttsState.shutdown() }
        job?.cancel()
        scope.cancel()
    }
    private fun seedSkillsIfEmpty(): Unit = plugin.seedSkillsIfEmpty()
}

/* ---------------- 角色卡（模块四） ---------------- */

data class CharacterCard(
    val id: String,
    val name: String,
    val avatar: String = "🎭",
    val description: String = "",
    val personality: String = "",
    val scenario: String = "",
    val firstMes: String = "",
    val mesExample: String = "",
    val systemPrompt: String = "",
    val postHistoryInstructions: String = "",
    val alternateGreetings: List<String> = emptyList(),
    val creatorNotes: String = "",
    val creator: String = "",
    val characterVersion: String = "",
    val tags: List<String> = emptyList(),
    /**
     * 角色声明的专属技能（对应 skills/<name>/SKILL.md）。
     * 与 tags 分开存：tags 是给人看的标签，skills 是要真正注入人设块、
     * 提示模型「遇到这类活先 skill_read 读这份手册」的技能名。
     */
    val skills: List<String> = emptyList(),
    val worldBook: String = "",
    val characterBook: String = "",
    val plotMemory: String = "",
    val createdAt: Long = 0L,
    /** 是否启用：停用后不参与角色选用，也不可被委派 */
    val enabled: Boolean = true,
    /** 是否可被自动委派：开启后主 Agent 可把子任务派发给这个角色(专家) */
    val delegatable: Boolean = false,
) {
    /** 世界书统一出口：优先标准 character_book，回退旧 world_book */
    val book: String get() = characterBook.ifBlank { worldBook }

    fun toJson(): String = org.json.JSONObject().apply {
        put("id", id); put("name", name); put("avatar", avatar)
        put("description", description); put("personality", personality)
        put("scenario", scenario); put("first_mes", firstMes)
        put("mes_example", mesExample)
        put("system_prompt", systemPrompt)
        put("post_history_instructions", postHistoryInstructions)
        put("alternate_greetings", org.json.JSONArray(alternateGreetings))
        put("creator_notes", creatorNotes)
        put("creator", creator); put("character_version", characterVersion)
        put("tags", org.json.JSONArray(tags))
        put("skills", org.json.JSONArray(skills))
        put("character_book", book)
        put("world_book", worldBook)
        put("plot_memory", plotMemory)
        put("created_at", createdAt)
        put("enabled", enabled)
        put("delegatable", delegatable)
    }.toString()

    companion object {
        fun fromJson(s: String): CharacterCard? {
            val o = runCatching { org.json.JSONObject(s) }.getOrNull() ?: return null
            val name = o.optString("name").ifBlank { return null }
            val id = o.optString("id").ifBlank { java.util.UUID.randomUUID().toString() }
            val book = o.optString("character_book").ifBlank { o.optString("world_book") }
            return CharacterCard(
                id = id, name = name,
                avatar = o.optString("avatar").ifBlank { "🎭" },
                description = o.optString("description"),
                personality = o.optString("personality"),
                scenario = o.optString("scenario"),
                firstMes = o.optString("first_mes"),
                mesExample = o.optString("mes_example"),
                systemPrompt = o.optString("system_prompt"),
                postHistoryInstructions = o.optString("post_history_instructions"),
                alternateGreetings = o.optJSONArray("alternate_greetings")?.let { a ->
                    (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() }
                } ?: emptyList(),
                creatorNotes = o.optString("creator_notes"),
                creator = o.optString("creator"),
                characterVersion = o.optString("character_version"),
                tags = o.optJSONArray("tags")?.let { a ->
                    (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() }
                } ?: emptyList(),
                skills = o.optJSONArray("skills")?.let { a ->
                    (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() }
                } ?: emptyList(),
                worldBook = o.optString("world_book").ifBlank { book },
                characterBook = book,
                plotMemory = o.optString("plot_memory"),
                createdAt = o.optLong("created_at", 0L),
                enabled = o.optBoolean("enabled", true),
                delegatable = o.optBoolean("delegatable", false),
            )
        }

        fun listToJson(list: List<CharacterCard>): String =
            org.json.JSONArray(list.map { it.toJson() }).toString()

        fun listFromJson(json: String): List<CharacterCard> {
            val arr = runCatching { org.json.JSONArray(json) }.getOrNull() ?: return emptyList()
            return (0 until arr.length()).mapNotNull { fromJson(arr.optString(it)) }
        }
    }
}
