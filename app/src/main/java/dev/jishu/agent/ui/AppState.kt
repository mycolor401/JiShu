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
 * 持久化消息 → 界面消息。返回 null 表示这条不该显示。
 *
 * 空内容的助手消息要丢掉：工具轮次里经常出现 content 为空的 assistant 占位，
 * 渲染出来就是一个空白气泡。
 */
private fun ChatMessage.toUiMessage(): UiMessage? = when (role) {
    /*
     * 引擎注入的「看图」消息（截图 / 生图产物）不渲染成用户气泡。
     *
     * 这类消息是引擎为了把画面交给视觉模型而自动写进库里的一条 Role.USER：
     * 它没有用户真正说过的话，但重启后 reload → toUiMessage 会把库里每一行都重放，
     * 于是屏幕上冒出一个绿色气泡说「这是刚才截取的屏幕画面」——用户看着就像自己发的。
     * 现场反馈「退出再打开就自动出现一条不是我发的消息」正是这个。
     *
     * 直接丢弃：模型侧的那条消息仍在库里、仍会进上下文，只是不在界面上冒充用户发言。
     * 图本身由工具结果卡里的 MediaArtifact 展示，用户在正好需要的位置还能看到。
     */
    Role.USER -> if (dev.jishu.agent.core.isInjectedImageNote(content)) null
    else UiMessage(Role.USER, content, images = images, files = files, dbId = id, createdAt = createdAt)
    /*
     * 助手消息的取舍：**正文或思考任一非空就留下**。
     *
     * 旧条件是「正文为空就丢」，可调工具的中间轮几乎都是「只有思考 + tool_calls、
     * 正文为空」（库里 2997 条助手消息中 1539 条如此）。它们被整条丢弃后，
     * 重进会话就再也看不到那一轮的思考——用户看到的「有时候没有思考记录」就是它。
     * 两者都空的才算空占位（纯工具轮次），仍然丢掉，否则会渲染成空白行。
     */
    Role.ASSISTANT -> if (content.isBlank() && reasoning.isBlank()) null
    else UiMessage(
        Role.ASSISTANT, content, reasoning = reasoning, reasoningMs = reasoningMs,
        dbId = id, createdAt = createdAt, model = model,
        promptTokens = promptTokens, completionTokens = completionTokens,
        cachedTokens = cachedTokens, genMs = genMs,
    )
    Role.TOOL -> UiMessage(Role.TOOL, content, toolName = toolName, toolOk = toolOk, ms = ms, dbId = id, createdAt = createdAt)
    // 库里可能残留旧版本压缩写入的 SYSTEM 摘要行（v13 及以前是插进消息流的）。
    // 新版本摘要存在 sessions.compact_digest 上、不进消息流，但旧数据不能被当成
    // 「看不见的空白」吞掉——照常渲染成摘要卡片，用户至少知道这里曾经压过一次。
    Role.SYSTEM -> UiMessage(Role.SYSTEM, content)
    else -> null
}

/**
 * 一次会话加载的产物：全量原文（给界面）+ 压缩状态（给顶部摘要卡）。
 *
 * 为什么打成一个类：这两份数据必须来自同一次查库，
 * 否则「界面已刷新、摘要水位还是旧的」会让分界线画错位置。
 */
private data class Loaded(
    val ui: List<UiMessage>,
    val upto: Long,
    val digest: String,
    val archived: Int,
    /** 多版回答位置：userOrdinal → (当前第几版, 总版数)。单版的提问不在表里 */
    val variantPos: Map<Int, Pair<Int, Int>> = emptyMap(),
)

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
    init {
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
    fun applyThemeConfig(cfg: ThemeConfig) = theme.applyThemeConfig(cfg)
    val glassCfg: dev.jishu.agent.core.GlassCfg get() = theme.glassCfg
    fun applyGlass(cfg: dev.jishu.agent.core.GlassCfg) = theme.applyGlass(cfg)
    val customThemePreset: String get() = theme.customThemePreset
    fun saveCustomThemePreset() = theme.saveCustomThemePreset()

    /* ---------------- Linux 环境总览（模块二） ---------------- */

    /** Linux 环境领域（重构第 3 块 + 拆分第二轮第 5 步，见 EnvState.kt）：逻辑已搬走，此处只转发。 */
    val env = EnvState(ctx, prefs, scope, runtimeProvider = { runtime() })

    /* ---------------- 可选工具一键装（模块二） ---------------- */

    /** 每个工具的运行时状态，已迁到 EnvState；这里转发以保持既有读写写法。 */

    fun envToolStatus(id: String): String = env.envToolStatus(id)

    /** 环境域只读快照，供 UI 直接读取（不与 AppState 内部同名的私有转发冲突） */
    val envUi: EnvState get() = env

    fun checkEnvTool(tool: EnvToolItem) = env.checkEnvTool(tool)

    fun installEnvTool(tool: EnvToolItem) = env.installEnvTool(tool)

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

    fun setupBuildEnv() = env.setupBuildEnv()

    /* ---------------- apt 一键换源（Ubuntu/Debian/Kali） ---------------- */

    fun aptMirror(mirrorId: String) = env.aptMirror(mirrorId)

    /* ---------------- 角色卡（模块四） ---------------- */

    /** 角色领域（重构第 10 块，见 CharacterState.kt）。 */
    val chars = CharacterState(prefs, rebindSessionCharacter = { legacyId, expertId -> repo.rebindCharacter(legacyId, expertId) })
    fun importCharacters(json: String): Pair<Int, Int> = chars.importCharacters(json)
    fun exportCharacters(): String = chars.exportCharacters()
    fun activeCharacter(): CharacterCard? = chars.activeCharacter()

    /** 旧预设迁移已搬入 CharacterState（拆分第二轮第 3 步），此处只转发（冷启动 init 调用）。 */
    private fun migrateLegacyPresets() = chars.migrateLegacyPresets()

    /* ---------------- 我的人设（user chars.persona） ---------------- */


    /** 自动委派总开关：开启后主 Agent 可把子任务派发给"可委派"的专业角色(专家)执行 */

    fun importCardBytes(bytes: ByteArray): CharacterCard? = chars.importCardBytes(bytes)
    fun importCardJson(text: String): CharacterCard? = chars.importCardJson(text)
    fun exportCardPng(card: CharacterCard): ByteArray? = chars.exportCardPng(card)

    /* ---------------- 插件套件（模块三） ---------------- */

    /** 插件套件状态（重构第 6 块，见 PluginState.kt）。 */
    val plugin = PluginState(ctx, prefs, scope, runtimeProvider = { runtime() }, setupBuildEnv = { setupBuildEnv() }, installEnvToolSync = { installEnvToolSync(it) })

    fun installedSkillNames(): Set<String> = plugin.installedSkillNames()
    fun installBundle(bundle: PluginBundle) = plugin.installBundle(bundle)


    /**
     * 模型档案/用量领域（拆分第二轮第 6 步，见 ModelState.kt）：逻辑已搬走，此处只转发。
     * session/shell 声明在本段之后，跨域依赖走 lambda 延迟求值，声明顺序不变。
     */
    val modelState = ModelState(
        prefs, repo,
        sessionIdProvider = { session.sessionId },
        bumpConfigVersion = { shell.bumpConfigVersion() },
        refreshSessions = { refreshSessions() },
    )
    fun switchSessionModel(id: String, model: String = "") = modelState.switchSessionModel(id, model)
    fun switchGlobalModel(id: String) = modelState.switchGlobalModel(id)
    fun clearProfileBindings(profileId: String): Int = modelState.clearProfileBindings(profileId)
    var sessionModelId: String
        get() = modelState.sessionModelId
        private set(v) { modelState.sessionModelId = v }
    private fun refreshSessionModel() = modelState.refreshSessionModel()
    var sessionUsage: SessionUsage
        get() = modelState.sessionUsage
        private set(v) { modelState.sessionUsage = v }
    fun refreshSessionUsage() = modelState.refreshSessionUsage()
    fun sessionCost(): Double? = modelState.sessionCost()
    fun effectiveProfile(): ModelProfile = modelState.effectiveProfile()
    fun currentModelName(): String = modelState.currentModelName()
    fun setThinkingLevel(level: String) = modelState.setThinkingLevel(level)
    suspend fun fetchModels(baseUrl: String, apiKey: String): Result<List<String>> =
        modelState.fetchModels(baseUrl, apiKey)


    /** 审批无人应答时的等待上限（秒）。超时自动拒绝，任务不会永久卡住。 */
    private val APPROVAL_TIMEOUT_SEC = 300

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
            ScriptTool(),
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
    fun refreshTeamTasks() = team.refreshTeamTasks()
    suspend fun teamDispatch(goal: String, specs: List<TeamTaskSpec>): String =
        team.teamDispatch(goal, specs)
    fun dispatchTeamFromUi(goal: String, specs: List<TeamTaskSpec>) =
        team.dispatchTeamFromUi(goal, specs)
    fun mergeTeamTask(id: String) = team.mergeTeamTask(id)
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
    fun reworkTeamTask(id: String) = team.reworkTeamTask(id)
    fun stopTeamTask(id: String) = team.stopTeamTask(id)
    fun deleteTeamTask(id: String) = team.deleteTeamTask(id)

    /** 会话内容领域（重构第 9 块，见 SessionState.kt）。 */
    val session = SessionState()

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
    // 设置页/能力页/机枢环境卡的展开分区：提升到 AppState，切 tab 再回来
    // 不再重置成折叠(原来 remember 在页内，页 Composable 销毁即丢，切走再回全收了)
    /** 界面壳状态（重构第 8 块，见 UiShellState.kt）。 */
    val shell = UiShellState()
    /** 设置页 Linux 环境卡各分区展开态已归位 UiShellState（拆分第二轮第 5 步），此处只转发。 */
    var envOpenEnv: Boolean
        get() = shell.envOpenEnv
        set(v) { shell.envOpenEnv = v }
    var envOpenLinux: Boolean
        get() = shell.envOpenLinux
        set(v) { shell.envOpenLinux = v }
    var envOpenApt: Boolean
        get() = shell.envOpenApt
        set(v) { shell.envOpenApt = v }
    var envOpenBuild: Boolean
        get() = shell.envOpenBuild
        set(v) { shell.envOpenBuild = v }
    var envOpenPlugin: Boolean
        get() = shell.envOpenPlugin
        set(v) { shell.envOpenPlugin = v }
    var envOpenTool: Boolean
        get() = shell.envOpenTool
        set(v) { shell.envOpenTool = v }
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

    /**
     * 会话内容正在加载（冷启动 / 切会话）。
     *
     * 存在的唯一目的：加载完成前不要显示「空会话」引导。此时 session.messages 还是空的，
     * EmptyState 一旦露出来、紧接着消息又涌进来，就是一次明显的闪烁。
     */
    var loading by mutableStateOf(false)
        private set

    /** 会话加载任务：切会话时取消上一个，避免旧会话的消息晚一步写进新会话 */
    private var reloadJob: Job? = null

    /** 任务面板刷新任务：同上，切换会话时丢弃过期结果 */
    private var tasksJob: Job? = null

    /**
     * 会话列表缓存。
     *
     * 原先 ToolsScreen 在 Composable 里直接调 repo.listSessions()，每次重组都跑一遍 SQL。
     * 改成界面只读这份缓存，查库统一由 refreshSessions() 发起。
     */
    var sessionMetas by mutableStateOf<List<SessionMeta>>(emptyList())

    /** 当前会话绑定的角色名（空=默认人格）。供对话页顶部显示，切换/绑定/解绑时同步。 */
    var sessionCharacterName by mutableStateOf("")
        private set

    /** 会话列表刷新任务：同上，丢弃过期结果 */
    private var sessionsJob: Job? = null

    /** 审批与追问领域（重构第 7 块，见 ApprovalState.kt）。 */
    val approvalState = ApprovalState(scope)

    /* ---------------- 任务中枢 + 通知闭环（P1：AppState 只做接线，逻辑在 RunCenter / NotifyPolicy） ---------------- */

    /** 最近结束的会话回合（内存环形记录，上限 RunCenter.MAX_FINISHES，供中枢「最近完成」） */
    val recentFinishes = mutableStateListOf<dev.jishu.agent.core.FinishSnap>()

    /** 最近一条发过系统通知的提问 id：提问结束（回答/跳过/超时/中止）时据此撤通知 */
    private var lastAskNotifyId = 0L

    /* ---------------- P2：临时会话 / 朗读 / 文档批注 / 任务审查 ---------------- */

    /** 本进程创建过的临时会话 id。临时会话不进列表，用内存集合判断最直接。 */
    private val ephemeralIds: MutableSet<Long> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** 当前打开的会话是否临时会话（Header 副标题显示「临时 · 不保存」） */
    var currentEphemeral by mutableStateOf(false)
        private set

    private fun isEphemeralId(sid: Long): Boolean = sid > 0L && ephemeralIds.contains(sid)

    /** TTS 朗读领域（拆分第二轮第 2 步，见 TtsState.kt）：逻辑已搬走，此处只转发。 */
    val ttsState = TtsState(ctx) { shell.notice = it }
    var speakingText: String
        get() = ttsState.speakingText
        set(value) { ttsState.speakingText = value }
    fun toggleSpeak(text: String) = ttsState.toggleSpeak(text)
    fun stopSpeaking() = ttsState.stopSpeaking()

    /** 新建临时对话：不进历史、不写记忆、不建 git 分支，离开即删。 */
    fun newEphemeralSession() = createAndOpenSession(ephemeral = true)

    /**
     * 离开临时会话：取消它的回合、清待发队列、删库并提示。
     * 调用方必须在 session.open(新会话) 之前调用。
     */
    private fun leaveEphemeralIfNeeded(leaving: Long) {
        if (leaving <= 0L) return
        if (!ephemeralIds.contains(leaving) && !(leaving == session.sessionId && currentEphemeral)) return
        val jb = runningJobs[leaving]
        if (jb?.isActive == true) {
            // 运行中：只取消，保留 runningJobs 登记，交给 launchTurn 的 finally 收尾。
            // 这里若先 remove，finally 的 runningJobs[sid] === self 身份检查会失败，
            // 跳过 RunnerService.stop / CapsuleBus.end / clearReturnState，服务与胶囊一直挂着。
            jb.cancel()
        } else {
            runningJobs.remove(leaving)
            runCatching { turnBySession[leaving]?.finishRound() }
            if (runningJobs.isEmpty()) {
                RunnerService.stop(ctx)
                dev.jishu.agent.core.CapsuleBus.end()
            }
        }
        pendingBySession.remove(leaving)
        pendingUiBySession.remove(leaving)
        runCatching { prefs.forgetScrollPos(leaving) }
        runCatching { dev.jishu.agent.tools.FileStamps.clearSession(leaving) }
        recentFinishes.removeAll { it.sid == leaving }
        runCatching { repo.deleteSession(leaving) }
        ephemeralIds.remove(leaving)
        if (leaving == session.sessionId) currentEphemeral = false
        shell.notice = "临时对话已删除"
    }

    /** 打开文档全屏阅读浮层（正文 ≥800 字或含二级标题时由消息菜单触发）。 */
    fun openDocReader(text: String, messageIndex: Int = -1) {
        if (text.isBlank()) return
        val heading = text.lineSequence().map { it.trim() }.firstOrNull { it.startsWith("#") }
            ?.trimStart('#')?.trim()?.takeIf { it.isNotBlank() }
        val title = (heading ?: (titleOf(session.sessionId) + " · 回复")).take(40)
        shell.docRequest = dev.jishu.agent.core.DocRequest(
            title = title,
            markdown = text,
            sessionId = session.sessionId,
            messageIndex = messageIndex,
        )
    }

    /** DocReader「发给机枢」：把批注拼成【文档批注】草稿注入输入框，切回原会话的对话页。 */
    fun sendDocAnnotations(req: dev.jishu.agent.core.DocRequest, annotations: List<dev.jishu.agent.core.Annotation>) {
        if (annotations.isEmpty()) return
        val draft = dev.jishu.agent.core.AnnotationFormat.format(req.title, annotations)
        shell.docRequest = null
        stopSpeaking()
        var targetMissing = false
        if (req.sessionId > 0L && req.sessionId != session.sessionId) {
            val alive = isEphemeralId(req.sessionId) ||
                runCatching { repo.sessionExists(req.sessionId) }.getOrDefault(false)
            if (alive) {
                switchSession(req.sessionId)
            } else {
                targetMissing = true
            }
        }
        composer.chatInput = if (composer.chatInput.isBlank()) draft else composer.chatInput.trimEnd() + "\n\n" + draft
        shell.navIntent = NavIntent(Screen.Home)
        shell.notice = if (targetMissing) {
            "原会话已删除，已把 " + annotations.size + " 条批注填入当前输入框"
        } else {
            "已把 " + annotations.size + " 条批注填入输入框"
        }
    }

    /** 打开任务审查子页（tab 9）：通知、中枢卡片、能力页团队行都走这里。 */
    fun openTaskReview(taskId: String) {
        if (taskId.isBlank()) return
        refreshTeamTasks()
        shell.reviewTaskId = taskId
        shell.navIntent = NavIntent(Screen.Review(taskId))
    }

    /** 会话标题（列表缓存优先；空 / 找不到回落「未命名会话」）。 */
    fun titleOf(sid: Long): String {
        val id = if (sid > 0L) sid else session.sessionId
        if (id == session.sessionId && currentEphemeral) return "临时对话"
        val t = sessionMetas.firstOrNull { it.id == id }?.title
        return t?.takeIf { it.isNotBlank() } ?: "未命名会话"
    }

    private fun isPinnedSession(sid: Long): Boolean =
        sessionMetas.firstOrNull { it.id == sid }?.pinned == true

    /** 从中枢 / 通知打开某个会话：切会话并回到对话页 */
    fun openSessionFromHub(sid: Long) {
        if (sid > 0L && sid != session.sessionId) switchSession(sid)
        shell.navIntent = NavIntent(Screen.Home)
    }

    /**
     * 团队任务的落点：带 taskId 进任务审查子页（tab 9）；
     * 不带 taskId（如中枢「新建团队」）仍落到能力页的团队看板。
     */
    fun openTeamBoard(taskId: String = "") {
        if (taskId.isNotBlank()) {
            openTaskReview(taskId)
            return
        }
        shell.toolsExpanded = "team"
        refreshTeamTasks()
        shell.navIntent = NavIntent(Screen.Tools, "team")
    }

    /** 点击通知的深链入口：teamId → 任务审查子页；sessionId → 对应会话（不存在则只回对话页） */
    fun openFromNotification(sessionId: Long, teamId: String) {
        scope.launch(Dispatchers.Main) {
            if (teamId.isNotBlank()) {
                openTaskReview(teamId)
                return@launch
            }
            if (sessionId > 0L) {
                val exists = withContext(Dispatchers.IO) {
                    runCatching { repo.sessionExists(sessionId) }.getOrDefault(false)
                }
                if (exists) switchSession(sessionId)
            }
            shell.navIntent = NavIntent(Screen.Home)
        }
    }

    /** 组装中枢输入（审批快照 / 提问 / 团队任务 / 运行中回合 / 最近完成） */
    fun hubInput(): dev.jishu.agent.core.HubInput {
        val now = System.currentTimeMillis()
        val approvals = approvalState.pending(now).map { s ->
            dev.jishu.agent.core.ApprovalSnap(
                token = s.token,
                toolLabel = toolLabel(s.toolName),
                riskLabel = dev.jishu.agent.core.NotifyPolicy.riskLabel(s.risk),
                argsPreview = s.argsPreview,
                sessionId = s.sessionId,
                sessionTitle = titleOf(s.sessionId),
                remainSec = s.remainSec,
                canAlways = s.canAlways,
            )
        }
        val q = approvalState.ask
        val ask = q?.let {
            dev.jishu.agent.core.AskSnap(
                id = it.id,
                prompt = it.prompt,
                sessionId = it.sessionId,
                sessionTitle = titleOf(it.sessionId),
                remainSec = approvalState.askRemainSec,
            )
        }
        val teams = teamTasks.map { t ->
            dev.jishu.agent.core.TeamSnap(
                id = t.id,
                title = t.title,
                projectName = File(t.projectDir).name,
                status = t.status,
                result = t.result,
                createdAt = t.createdAt,
                updatedAt = t.updatedAt,
            )
        }
        val busy = busySessions().filterNot { isEphemeralId(it) }.mapNotNull { sid ->
            val t = turnBySession[sid] ?: return@mapNotNull null
            dev.jishu.agent.core.TurnSnap(
                sid = sid,
                title = titleOf(sid),
                iteration = t.progressIteration,
                maxIterations = t.progressMax,
                step = t.progressStep,
                stepTotal = t.progressStepTotal,
                stepLabel = t.progressStepLabel,
                runningTool = t.runningTool,
                startedAt = t.turnStartedAt,
                estTokens = t.estTokens,
                pinned = isPinnedSession(sid),
            )
        }
        return dev.jishu.agent.core.HubInput(
            approvals = approvals,
            ask = ask,
            teamTasks = teams,
            busyTurns = busy,
            finishes = recentFinishes.toList(),
        )
    }

    /** 中枢页取数：纯函数 RunCenter.build 的组合结果 */
    fun hubSnapshot(): dev.jishu.agent.core.HubSnapshot =
        dev.jishu.agent.core.RunCenter.build(hubInput(), System.currentTimeMillis())

    /** 会话抽屉「任务中枢」角标：审批 + 提问 + 待审查团队任务 + 失败待处理 */
    fun hubBadgeCount(): Int {
        var n = approvalState.pendingCount
        if (approvalState.ask != null) n += 1
        n += teamTasks.count {
            it.status == TeamTask.STATUS_REVIEWED || it.status == TeamTask.STATUS_FAILED
        }
        return n
    }

    private fun recordFinish(s: dev.jishu.agent.core.FinishSnap) {
        // 同一会话只保留最近一条完成记录：否则中枢「最近完成」会出现两个相同的 key（sid:N），
        // LazyColumn 抛 "Key was already used" 直接崩页。
        recentFinishes.removeAll { it.sid == s.sid }
        if (recentFinishes.size >= dev.jishu.agent.core.RunCenter.MAX_FINISHES) {
            recentFinishes.removeAt(0)
        }
        recentFinishes.add(s)
    }

    /** 团队任务进入 REVIEWED / FAILED 后的通知收口（仅后台且团队通知开关打开时发）。 */
    private fun notifyTeamStatus(taskId: String, status: String) {
        val t = teamRepo.get(taskId) ?: return
        if (!dev.jishu.agent.core.NotifyPolicy.shouldNotify(
                dev.jishu.agent.core.CapsuleBus.isForeground(), prefs.notifyTeam)) return
        val project = File(t.projectDir).name
        when (status) {
            TeamTask.STATUS_REVIEWED ->
                dev.jishu.agent.core.AgentNotifier.notifyTeamReview(ctx, t.id, t.title, project)
            TeamTask.STATUS_FAILED ->
                dev.jishu.agent.core.AgentNotifier.notifyTeamFailed(ctx, t.id, t.title, project, t.result)
        }
    }

    private fun cancelTeamNotify(taskId: String, status: String) {
        dev.jishu.agent.core.AgentNotifier.cancelTeam(ctx, taskId, status)
    }

    /* ---------------- 系统分享接收 ---------------- */

    /**
     * 别的 App「分享」到机枢的东西先落在这里，由对话页取走并填进输入框。
     *
     * 为什么不用全局草稿：用户分享过来往往只想补一句「总结这个」再发，
     * 所以东西只放到输入框里、绝不自动发送——自动发等于替用户做了决定。
     */

    /** 切页请求：-1 表示无请求。分享进来时要跳到对话页，那个状态在 JiShuApp 内部 */

    fun acceptShare(text: String, uris: List<android.net.Uri>) {
        if (text.isBlank() && uris.isEmpty()) return
        composer.acceptShare(text, uris)
        // 分享进来要跳到对话页：导航状态在 JiShuApp，这里发一个意图
        shell.navIntent = NavIntent(Screen.Home)
    }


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

    fun loadLastScriptLog() = script.loadLastScriptLog()
    fun refreshScripts() = script.refreshScripts()
    fun runScript(cfg: dev.jishu.agent.script.Script) = script.runScript(cfg)
    fun clearScriptLog() = script.clearScriptLog()
    fun stopScript() = script.stopScript()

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
     * 按会话保存正在跑的回合协程。
     *
     * 旧版只有一个 `job` 字段，切会话时为了「别让旧会话继续写新会话的界面」直接 cancel，
     * 结果用户点一下别的会话就把正在跑的长任务掐了。其实引擎里所有落库调用都带 session.sessionId，
     * 各会话的回合互不干扰 —— 真正需要隔离的只是「界面状态该给谁看」。
     * 所以协程留着继续跑，界面事件按 sid 过滤。
     */
    private val runningJobs = mutableStateMapOf<Long, Job>()

    /** 当前会话的回合协程 */
    private val job: Job? get() = runningJobs[session.sessionId]

    /**
     * 正在跑回合的会话 id 列表（总览页用）。
     * runningJobs 是 mutableStateMapOf，读 keys 会被 Compose 订阅，回合起止自动重组。
     */
    fun busySessions(): List<Long> = runningJobs.keys.toList()

    /* ---------------- 自动返航（回合结束时，被工具带离机枢就回对话页） ---------------- */

    /**
     * 本回合里机枢被工具带离过前台、且还没回来。
     *
     * 只在回合结束（或弹审批/提问）时用它决定要不要返航，中途一律不动：
     * 连续操作同一个 App（点开微信→找联系人→发消息）中途被拉回来，
     * 后续点击就全落在机枢自己界面上，那一轮白跑。
     */
    private val leftThisTurn = java.util.concurrent.ConcurrentHashMap<Long, Boolean>()

    /**
     * 这个工具调用会不会把界面带离机枢。
     *
     * 只认「机枢自己把别的 App / 页面拉到前台」的动作，而且必须在参数里看得见；
     * 用户自己切走、或跑一条根本不碰界面的长命令，都不算——
     * 否则用户正在别处看东西会被硬抢回来。
     */
    private fun leavesForeground(name: String, argsPreview: String): Boolean = when (name) {
        "app" -> argsPreview.contains("launch")
        "ui_action" -> listOf("open_app", "home", "recents", "notifications", "lock")
            .any { argsPreview.contains(it) }
        "sh", "sys_ctl" -> argsPreview.contains("am start") || argsPreview.contains("monkey ")
        // 脚本正文 previewOf 看不到（它只给 action=run），run 干的就是界面自动化，按会离开处理
        "script" -> argsPreview.contains("run")
        "ui_guide" -> true
        "vdisplay" -> argsPreview.contains("launch")
        else -> false
    }

    /** 上一次发起返航的时间戳：审批、提问、回合结束连着来时只回一次，别叠着抢前台。 */
    private var lastReturnAt = 0L

    /**
     * 回到对话页：机枢不在前台时把它拉回前台，并把 App 内的页面切回对话页。
     *
     * 机枢已经在前台就什么都不做：用户此刻正在看界面，不该被强行切页。
     */
    private fun returnToChat(reason: String) {
        if (!prefs.autoReturnToChat) return
        if (dev.jishu.agent.core.CapsuleBus.isForeground()) return
        val now = System.currentTimeMillis()
        if (now - lastReturnAt < 800) return
        lastReturnAt = now
        shell.navIntent = NavIntent(Screen.Home)
        dev.jishu.agent.core.EngineLog.log("return", "auto return to chat: $reason")
        scope.launch {
            // 先用 App 自己的 startActivity：有悬浮窗权限时后台启动是豁免的，不需要 root。
            runCatching {
                ctx.startActivity(
                    android.content.Intent(ctx, dev.jishu.agent.MainActivity::class.java)
                        .addFlags(
                            android.content.Intent.FLAG_ACTIVITY_NEW_TASK or
                                android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP
                        )
                )
            }
            delay(500)
            if (dev.jishu.agent.core.CapsuleBus.isForeground()) return@launch
            // 还拉不回来就走 root 的 am start：实测 App 自身 uid 会被后台启动限制拦掉，root 不会。
            val o = withContext(Dispatchers.IO) {
                runCatching {
                    runtime().shell("am start -n ${ctx.packageName}/.MainActivity", true, 10, null)
                }.getOrNull()
            }
            if (o == null || o.code != 0) {
                dev.jishu.agent.core.EngineLog.log(
                    "return",
                    "bring to front failed: " +
                        (o?.let { (it.stdout + it.stderr).trim().take(200) } ?: "shell 异常")
                )
            }
        }
    }

    /** 清掉某个会话的返航记账（回合开始 / 手动停止时调）。 */
    private fun clearReturnState(sid: Long) {
        leftThisTurn.remove(sid)
    }

    /**
     * 忙时排队队列，**按会话分开**。
     *
     * 背景：旧版 send() 在 busy 时直接 return，用户消息被静默丢弃——
     *  Agent 跑一个 5 分钟命令期间发的任何话都凭空消失，连提示都没有。
     * 现在 busy 时入队，当前回合跑完自动取下一条接着跑。
     *
     * 为什么必须按会话：旧版是一条全局队列，A 会话里插的话在切到 B 会话之后
     * 仍挂在 B 的气泡区最底下（用户实测的「切了会话还显示在运行会话的内容」），
     * 而且 A 回合结束时 finally 里那句 drainPending 会把队列抽进**当时正在看的**会话。
     * 每个会话各一条队列之后：谁的话回谁那儿、由谁自己的回合续跑。
     */
    private val pendingBySession =
        java.util.concurrent.ConcurrentHashMap<Long, java.util.concurrent.ConcurrentLinkedQueue<PendingMsg>>()

    private fun pendingQueue(sid: Long): java.util.concurrent.ConcurrentLinkedQueue<PendingMsg> =
        pendingBySession.getOrPut(sid) { java.util.concurrent.ConcurrentLinkedQueue() }

    /**
     * 待发队列的 UI 镜像（Compose 可观察），同样按会话存。
     *
     * 读的是**当前会话**那一份：切走时自动换成那份（通常为空），
     * 上一个会话的插话气泡不会跟着飘过来。
     */
    private val pendingUiBySession = mutableStateMapOf<Long, List<PendingMsg>>()
    val pendingUi: List<PendingMsg> get() = pendingUiBySession[session.sessionId] ?: emptyList()

    /** 把某个会话的待发队列镜像进 Compose 状态（改完队列必须调一次）。 */
    private fun syncPendingUi(sid: Long) {
        pendingUiBySession[sid] = pendingQueue(sid).toList()
    }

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

    /**
     * 入队一条待发消息（队列 + UI 镜像 + 按模式决定是否推引擎插话总线）。
     *
     * 只有 [SendMode.INTERJECT] 才推总线：那条通道的语义是「下一步生效」——
     * 引擎每一轮迭代边界 poll 一次，取到就当成正式用户消息写进历史。
     * [SendMode.QUEUE] 刻意不推：它要的是「这轮跑完再发」，
     * 推进总线就等于插进当前任务，语义就变成插话了。
     */
    private fun enqueuePending(m: PendingMsg) {
        val sid = session.sessionId
        pendingQueue(sid).add(m)
        syncPendingUi(sid)
        if (m.mode == dev.jishu.agent.core.SendMode.INTERJECT) {
            /*
             * 同时推进引擎的插话总线。
             *
             * 这一步是「下一步生效」真正生效的关键：AgentEngine.run() 是几十轮的大循环，
             * 只在 AppState 的 finally 里 drain 的话，任务不结束插话就一直不生效。
             * 引擎每进入新一轮会 poll 这个 bus，取到就作为一条正式用户消息写进历史。
             */
            dev.jishu.agent.core.PendingInjectBus.push(sid, m.text)
        }
    }

    /**
     * 引擎已把某条插话注入进任务（收到 AgentEvent.UserInjected）：
     * 把待发队列里那条转成正式用户消息，并从队列移除。
     *
     * 按文本匹配移除而不是按下标：引擎侧只带回了文本，
     * 而待发队列里可能同时有多条，按下标删会删错人。
     */
    private fun confirmInjected(text: String, sid: Long) {
        val q = pendingQueue(sid)
        val m = q.firstOrNull { it.text == text } ?: return
        q.remove(m)
        syncPendingUi(sid)
        // 半透明气泡撤掉，换成一条正常的用户气泡：用户能确认「这句话已经被看到」。
        // 写进当前消息流的前提是「这个会话正被看着」——否则那是串台。
        if (sid == session.sessionId) {
            session.messages.add(
                UiMessage(
                    Role.USER, m.text, images = m.images, files = m.files,
                    createdAt = System.currentTimeMillis(),
                )
            )
        }
        refreshSessions()
    }

    /**
     * 让某条排队中的插话「立即发送」：掐断当前回合，这条马上生效。
     *
     * 对应气泡下方那个「立即发送」按钮。语义与「继续排队」相反：
     * 走 [dev.jishu.agent.core.SendMode.INTERRUPT]，所以这一轮已跑的步骤会作废。
     */
    fun sendPendingNow(index: Int) {
        val m = pendingUi.getOrNull(index) ?: return
        removePending(index)
        shell.followBottom = true
        send(
            m.text,
            m.files + m.images.map { p ->
                dev.jishu.agent.core.Attachment(p, java.io.File(p).name, true, java.io.File(p).length())
            },
            mode = dev.jishu.agent.core.SendMode.INTERRUPT,
        )
    }

    /** 清空当前会话的待发队列（队列 + UI 镜像 + 引擎插话总线三处一起清）。 */
    private fun syncClearPending() {
        val sid = session.sessionId
        pendingQueue(sid).clear()
        syncPendingUi(sid)
        // 双轨同步：入队时往 PendingInjectBus 也推了一份，清空必须一起清。
        // 否则引擎下一轮边界还会 poll 到已清空的话，当成正式用户消息注入，
        // 表现就是「界面上清空了，模型却还能看见」。
        dev.jishu.agent.core.PendingInjectBus.clear(sid)
    }

    /** 删除当前会话队列里第 [index] 条待发消息（撤回 / 取回 / 立即发送都走这里）。 */
    fun removePending(index: Int) {
        val sid = session.sessionId
        val q = pendingQueue(sid)
        val removed = q.toList().getOrNull(index) ?: return
        q.remove(removed)
        syncPendingUi(sid)
        // 双轨同步：必须把它从引擎插话总线里一起摘掉。
        // 漏了这步时，用户撤回/取回后引擎下一轮仍会 poll 到这条并注入历史，
        // 模型就还能"看见"用户已经撤回了的话（用户实测的 bug）。
        // drainPending 里已有同样的 removeFirst，这里补上撤回/取回/立即发送三条路径。
        dev.jishu.agent.core.PendingInjectBus.removeFirst(sid, removed.text)
    }

    /** 把第 [index] 条待发消息取回输入框继续编辑（从队列移除）。 */
    fun recallPending(index: Int) {
        val m = pendingUi.getOrNull(index) ?: return
        removePending(index)
        composer.draftRequest = m.text
        shell.notice = "已取回待发消息，可继续编辑"
    }

    /** 清空当前会话的待发队列。 */
    fun clearPending() {
        if (pendingUi.isEmpty()) return
        syncClearPending()
        shell.notice = "已清空待发队列"
    }

    init {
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

    /** 用户回答了模型的提问 */
    fun answerAsk(text: String) {
        val q = approvalState.ask ?: return
        dev.jishu.agent.core.AgentNotifier.cancelAsk(ctx, q.id)
        lastAskNotifyId = 0L
        approvalState.applyAsk(null)
        AskBus.answer(text)
    }

    /** 用户跳过提问：让模型用默认假设继续 */
    fun skipAsk() {
        val q = approvalState.ask ?: return
        dev.jishu.agent.core.AgentNotifier.cancelAsk(ctx, q.id)
        lastAskNotifyId = 0L
        approvalState.applyAsk(null)
        AskBus.cancel()
    }

    /** 正在探测服务是否已连上：onResume 与进能力页的 LaunchedEffect 常同时触发，防重复起协程 */
    private var a11yProbing = false

    /**
     * 重查无障碍状态。
     *
     * 查到「未连接」不能就此下结论：从系统设置页返回、覆盖安装后，系统的已启用列表是立即更新的，
     * 但本进程的 onServiceConnected 要晚几十到几百毫秒。这个窗口里界面显示「待连接」，
     * 读起来就是「没开」——这是「有时候显示无障碍没开」的第二个成因（第一个见 A11yService.state）。
     * 所以连探三次、每次隔 300ms，任一次连上立刻翻状态。
     */
    fun refreshA11y() {
        val st = A11yService.state(ctx)
        shell.a11yEnabled = st != A11yService.State.OFF
        shell.a11yReady = st == A11yService.State.CONNECTED
        if (shell.a11yReady || a11yProbing) return
        a11yProbing = true
        scope.launch {
            try {
                repeat(3) {
                    kotlinx.coroutines.delay(300)
                    if (A11yService.ready(ctx)) {
                        shell.a11yReady = true
                        shell.a11yEnabled = true
                        return@launch
                    }
                }
                // 探测期间用户可能去设置页关掉了：以最终系统状态为准，不留过期的 true
                val fin = A11yService.state(ctx)
                shell.a11yEnabled = fin != A11yService.State.OFF
                shell.a11yReady = fin == A11yService.State.CONNECTED
            } finally {
                a11yProbing = false
            }
        }
    }

    /**
     * 启动自愈：覆盖安装后系统会摘掉无障碍服务，有 root 就静默补写回来。
     * 放后台线程，等 3 秒确认结果；失败不吵用户（能力页仍然可以看到未开启状态）。
     */
    /* ---- git / github 开关与仓库就绪（拆分第二轮第 7 步，见 GitState.kt）：逻辑已搬走，此处只转发 ---- */
    var gitEnabled: Boolean
        get() = git.gitEnabled
        private set(v) { git.gitEnabled = v }
    var githubEnabled: Boolean
        get() = git.githubEnabled
        private set(v) { git.githubEnabled = v }
    fun applyGitEnabled(on: Boolean) = git.applyGitEnabled(on)
    fun applyGithubEnabled(on: Boolean) = git.applyGithubEnabled(on)
    private fun ensureProjectInited() = git.ensureProjectInited()
    private fun ensureProjectGit(project: String): Boolean = git.ensureProjectGit(project)
    private fun worktreePathFor(project: String, branch: String): String = git.worktreePathFor(project, branch)
    private fun prepareBranchWorkspace(sessionId: Long) = git.prepareBranchWorkspace(sessionId)

    fun healA11yOnStart() {
        if (!prefs.autoHealA11y) return
        scope.launch {
            val msg = withContext(Dispatchers.IO) {
                runCatching { A11yBootstrap.healIfNeeded() }.getOrNull()
            }
            if (msg != null) {
                refreshA11y()
                shell.notice = msg
            }
        }
    }

    /** 当前模型能不能查余额（大多数厂商没有这个接口，那就干脆不显示） */
    // balanceSupported() / refreshBalance() 已随字段一起搬到 BalanceState.kt

    /** 让系统提示缓存失效：设置项（破甲开关、提示词条目）改完必须调用，否则要等重启才生效。 */
    fun invalidatePromptCache() = engine.invalidatePromptCache()

    /** 推理翻译领域（拆分第二轮第 2 步，见 ReasoningState.kt）：逻辑已搬走，此处只转发。 */
    val reasoning = ReasoningState(prefs, scope, profileProvider = { effectiveProfile() })
    val reasoningZh get() = reasoning.reasoningZh
    val reasoningTranslating get() = reasoning.reasoningTranslating
    fun reasoningZhOf(raw: String): String? = reasoning.reasoningZhOf(raw)
    fun isTranslating(raw: String): Boolean = reasoning.isTranslating(raw)
    fun translateReasoning(raw: String) = reasoning.translateReasoning(raw)

    fun runtime(): AndroidToolRuntime = AndroidToolRuntime(
        File(ctx.filesDir.absolutePath), File(ctx.cacheDir.absolutePath), session.sessionId, ctx, prefs, repo
    )

    /**
     * 把当前会话的消息加载进界面。
     *
     * 异步化的原因：loadMessages 是全表读 + 逐条构造 UiMessage，大会话上要几十毫秒。
     * 它原先跑在主线程，于是 init 里拖住冷启动首帧、switchSession 里卡住切会话。
     *
     * 两道防串台：先 cancel 上一个任务，写回前再校验一次 session.sessionId。
     * 只靠 cancel 不够——协程取消是协作式的，withContext(IO) 里的查库不会被中断，
     * 快速切换时旧查询仍会跑完，所以必须靠 session.sessionId 比对把过期结果丢掉。
     *
     * [afterLoad] 在消息写回之后、loading 置回 false 之前执行。需要「加载完再补一条消息」
     * 的调用方（重答）必须走这个回调：直接在外面同步 add 会被这里的 clear() 抹掉。
     */
    fun reload(afterLoad: (() -> Unit)? = null) {
        reloadJob?.cancel()
        val target = session.sessionId
        loading = true
        reloadJob = scope.launch {
            // 查库和 UiMessage 构造都放 IO：构造是纯计算但量大，没必要占主线程
            val loaded = withContext(Dispatchers.IO) {
                // 原文全量读出来给界面看（一条不删）；摘要与水位线另外读，只用来在顶部画分界卡
                val raw = repo.loadMessages(target)
                val (upto, dg) = repo.compactState(target)
                // 多版回答：按「提问消息主键」查备选版时间，再折算成界面用的提问序号
                val varTimes = repo.variantTimes(target)
                Loaded(
                    ui = raw.mapNotNull { it.toUiMessage() },
                    upto = upto,
                    digest = dg,
                    archived = if (upto <= 0) 0 else raw.count { it.id in 1..upto },
                    variantPos = dev.jishu.agent.core.AnswerVariants.positionsByOrdinal(raw, varTimes),
                )
            }
            withContext(Dispatchers.Main) {
                if (session.sessionId != target) return@withContext
                session.replaceMessages(loaded.ui)
                session.setCompact(loaded.upto, loaded.digest, loaded.archived)
                session.updateVariantPos(loaded.variantPos)
                loading = false
                afterLoad?.invoke()
            }
            // 会话切换是天然的停顿点：顺手把 WAL 归并回主库并截断。
            // 放 IO 协程尾部、不阻塞上面的界面刷新，失败也不过是 WAL 多留一会儿。
            runCatching { withContext(Dispatchers.IO) { repo.checkpointWal() } }
        }
        reloadTasks()
    }

    /** 只重读任务表：工具改了任务就调它，不必重读整段消息历史 */
    /**
     * 刷新任务面板。
     *
     * 同样异步：它有 6 个调用点，其中 handleEvent 里那个是每次 task_* 工具执行完就调一次，
     * 主线程同步查库会在工具密集的轮次里反复插入卡顿。
     * 与 reload() 一样靠 session.sessionId 比对丢弃过期结果。
     */
    fun reloadTasks() {
        tasksJob?.cancel()
        val target = session.sessionId
        tasksJob = scope.launch {
            val ts = withContext(Dispatchers.IO) { repo.listTasks(target) }
            withContext(Dispatchers.Main) {
                if (session.sessionId != target) return@withContext
                session.tasks.clear()
                session.tasks.addAll(ts)
            }
        }
    }

    /**
     * 取消任务：先掐断正在跑的 Agent 协程（busy 由 send 的 finally 复位），
     * 再把「进行中」的步骤标成失败并注明是用户取消 —— 否则用户会看到一步永远卡在 running。
     */
    fun cancelTask(taskId: Long) {
        val task = session.tasks.firstOrNull { it.id == taskId } ?: return
        job?.cancel()
        val now = System.currentTimeMillis()
        val updated = task.steps.map { s ->
            if (s.state == StepState.RUNNING) {
                s.copy(state = StepState.FAILED, finishedAt = now, detail = "用户手动取消")
            } else s
        }
        repo.updateTaskSteps(taskId, updated)
        reloadTasks()
        shell.notice = "已取消任务《${task.title}》"
    }

    /**
     * 重试任务的失败步骤：不是改个状态图标，而是给 Agent 发一条明确指令让它真去重做。
     * Agent 忙的时候发不出去（send 自己会挡），所以只在空闲时可用。
     */
    fun retryTask(taskId: Long) {
        val task = session.tasks.firstOrNull { it.id == taskId } ?: return
        val failed = task.steps.withIndex().filter { it.value.state == StepState.FAILED }
        if (failed.isEmpty()) { shell.notice = "这个任务没有失败的步骤"; return }
        if (turn.busy) { shell.notice = "Agent 正在忙，等它停下再重试"; return }
        val list = failed.joinToString("\n") { (i, s) -> "${i + 1}. ${s.title}" }
        send(
            "重试任务《${task.title}》（#${task.id}）里失败的步骤：\n$list\n" +
                "请重新执行这些步骤，每步做完或失败都用 task_update 更新状态，并写清结果或原因。"
        )
    }

    /** 一键清空历史任务：只清「全部步骤都有结论」的，未完成的待办不动 */
    fun clearFinishedTasks() {
        val target = session.sessionId
        scope.launch {
            val n = withContext(Dispatchers.IO) { repo.deleteFinishedTasks(target) }
            if (session.sessionId != target) return@launch
            reloadTasks()
            shell.notice = if (n == 0) "没有可清理的历史任务" else "已清理 $n 个已完成任务"
        }
    }

    /** 删除任务：DB 和内存一起清，UI 立刻少一张卡 */
    fun deleteTask(taskId: Long) {
        val task = session.tasks.firstOrNull { it.id == taskId }
        repo.deleteTask(taskId)
        reloadTasks()
        shell.notice = task?.let { "已删除任务《${it.title}》" } ?: "已删除任务"
    }

    /**
     * 手动添加「未来任务」：只有标题、没有任何步骤。
     *
     * 借鉴 CodeForge 的任务面板：用户能先把想做的事记下来，不必等 Agent 开工。
     * 因为 TaskItem.finished 要求 total > 0，空步骤的任务会一直待在「未来任务」Tab；
     * 等模型后续用 task_update 补上步骤，它自动流转到「当前任务」。
     */
    fun addFutureTask(title: String) {
        val t = title.trim()
        if (t.isBlank()) { shell.notice = "任务标题不能为空"; return }
        scope.launch {
            withContext(Dispatchers.IO) { repo.createTask(session.sessionId, t, emptyList()) }
            reloadTasks()
            shell.notice = "已添加未来任务《$t》"
        }
    }

    /**
     * 步骤级手动改状态：模型卡住时用户能自己把这步标完成/失败/重做。
     * 只动本地状态不动 Agent 协程 —— 改状态是用户在纠正记录，不该顺手再发起一轮请求。
     */
    fun setStepState(taskId: Long, index: Int, state: StepState) {
        val task = session.tasks.firstOrNull { it.id == taskId } ?: return
        val detail = when (state) {
            StepState.DONE -> "用户手动标记完成"
            StepState.FAILED -> "用户手动标记失败"
            else -> null
        }
        // applyStepUpdate 收 1-based 序号，顺手处理好 startedAt/finishedAt
        val updated = TaskLogic.applyStepUpdate(task.steps, index + 1, state, detail) ?: return
        repo.updateTaskSteps(taskId, updated)
        reloadTasks()
        shell.notice = "已把第 ${index + 1} 步标记为${state.label}"
    }

    fun newSession() = createAndOpenSession(ephemeral = false)

    /** 新建普通/临时会话的共用实现。临时会话不进历史、不建 git 分支、离开即删。 */
    private fun createAndOpenSession(ephemeral: Boolean) {
        // 离开临时会话时先删掉它（含未跑完的回合 / 待发队列）
        val leaving = session.sessionId
        if (leaving > 0L && isEphemeralId(leaving)) leaveEphemeralIfNeeded(leaving)
        stopSpeaking()
        val newId = runCatching {
            repo.createSession(if (ephemeral) "临时对话" else "新会话", ephemeral = ephemeral)
        }.getOrDefault(-1L)
        if (newId <= 0L) {
            shell.notice = "新建会话失败"
            return
        }
        if (ephemeral) ephemeralIds.add(newId)
        session.open(newId)
        currentEphemeral = ephemeral
        if (!ephemeral) prefs.lastSessionId = newId
        // 新会话是空的：没有可恢复的位置，清掉待恢复项并回到「跟随最新」的默认态
        shell.clearRestoreScroll()
        shell.followBottom = true
        shell.jumpToBottomSessionId = newId
        // 角色与模型档案一次读出：原来 sessionCharacter + refreshSessionModel 各查一趟库
        val binds = repo.sessionBindings(newId)
        engine.currentCharacterId = binds.characterId
        sessionModelId = binds.modelProfile
        // 新会话用量必为 0，但必须显式重置：否则会残留上一个会话的 token 数字
        sessionUsage = SessionUsage()
        syncSessionCharacterName()
        session.replaceMessages(emptyList())
        // 新会话确实是空的，该显示空会话引导。若沿用上一次的 loading=true，
        // 界面会停在「既没消息也不显示引导」的空白状态。
        loading = false
        reloadTasks()
        // 放行表按会话分桶（AgentEngine.allowedBySession）：新会话是一张空表，
        // 不必也不该清全局——并行会话里别人的放行不能被新建会话清掉。
        refreshSessions()
        if (ephemeral) {
            shell.notice = "已进入临时对话：不进历史、不写记忆，离开即删除"
        } else {
            // 异步从 main 切分支 + 复制完整工作副本并回写 branch/workdir，不卡新建对话交互
            scope.launch(Dispatchers.IO) { prepareBranchWorkspace(newId) }
        }
    }

    fun switchSession(id: Long) {
        /*
         * 点到的就是当前会话：直接返回。
         *
         * 旧实现不判等，照走「replaceMessages(空) → loading=true → 重新查库」，
         * 所以会话弹窗里连点两次同一会话，会白屏（骨架）一两秒再加载出来——
         * 用户实测的「点两次同一会话会白屏两秒」。
         * 内容没变，什么都不用做。
         */
        if (id == session.sessionId) return
        // 切走前先把当前会话的阅读位置落一次盘。
        // ChatScreen 里滚动停止会节流写入，但「边滑边点会话列表」时那 400ms 还没到点，
        // 靠这次兜底；贴底不记录、顺手清掉旧记录，语义与那边的保存逻辑一致。
        val leaving = session.sessionId
        if (leaving > 0L && chatList.layoutInfo.totalItemsCount > 0) {
            if (chatList.canScrollForward) {
                prefs.putScrollPos(leaving, chatList.firstVisibleItemIndex, chatList.firstVisibleItemScrollOffset)
            } else {
                prefs.forgetScrollPos(leaving)
            }
        }
        // P2 临时会话：离开即删（含消息/任务/用量），并提示
        if (isEphemeralId(leaving)) leaveEphemeralIfNeeded(leaving)
        stopSpeaking()
        // 切会话的落点由 Prefs 里的阅读位置决定：
        // 上次停在中间（看历史看到一半）就滚回原处，停在底部或没有记录就跳底看最新。
        // 两者互斥：requestRestoreScroll 会把 jumpToBottomSessionId 撤掉，
        // 否则跟随逻辑会立刻 scrollToBottom，把刚恢复的位置又拽回去。
        val memo = prefs.scrollPosOf(id)
        if (memo != null) {
            shell.requestRestoreScroll(id, memo.first, memo.second)
        } else {
            shell.clearRestoreScroll()
            // 跳完 ChatScreen 会把它清零，所以之后切 tab 回来不会再跳。
            shell.jumpToBottomSessionId = id
        }
        // 关键修复：切会话不再 cancel 正在跑的回合。
        // 引擎的落库都带 session.sessionId，各会话互不干扰；界面事件由 launchTurn 里
        // 「sid == session.sessionId」过滤，后台会话跑完切回来 reload 就能看到。
        session.open(id)
        currentEphemeral = isEphemeralId(id)
        // 临时会话不写入 lastSessionId：进程被杀后启动清理会删掉它，恢复时仍回到上一个普通会话
        if (!currentEphemeral) prefs.lastSessionId = id
        /*
         * 这里不再清任何在跑痕迹。
         *
         * turn 已经按会话分桶（见 turnBySession），切过去 `turn` 自动指向
         * 目标会话那一份：A 正在跑的话它自己的 busy / 轮次 / 耗时 / 正在跑的
         * 工具原封不动地留着，切回 A 立刻还在；B 空闲的话那份本来就是空的，
         * 自然也不会挂着 A 的工具卡。
         *
         * 旧版是全局一份、切会话就 clearTransient() 清掉，于是切回来
         * 「长命令丢了、副标题第几轮和时长也不显示」——用户实测的那个 bug。
         */
        // 角色独立对话：切会话时把该会话绑定的角色同步给引擎（系统提示按角色拼人设/世界书/剧情记忆）
        // 角色 + 模型档案一次查出，避免切会话连发两条 SELECT
        val binds = repo.sessionBindings(id)
        engine.currentCharacterId = binds.characterId
        sessionModelId = binds.modelProfile
        // 切会话必须立刻换成目标会话的用量：留着旧值会让副标题短暂显示别的会话的数字
        refreshSessionUsage()
        syncSessionCharacterName()
        // 会话级放行按会话分桶（见 AgentEngine.allowedBySession）：切会话**不再清**。
        // 旧版是全局一份、切走就清，并行时 A 点了「本会话允许」切到 B 就被抹掉；
        // 而分桶之后 A 的放行只对 A 生效，B 本来也拿不到，不需要清。
        // 先清空再异步加载。reload() 内部的清空发生在查库返回之后，
        // 不在这里补一刀，旧会话的消息会一直挂在屏幕上，等新会话加载完才被替换——看起来像内容串台。
        session.replaceMessages(emptyList())
        loading = true
        /*
         * 加载完成后：若这个会话还有排队的插话、而且它没在跑，就接着把那条发出去。
         *
         * 这条路径补的是 drainPending 留下的那个口子：用户在 A 排队了插话，
         * A 的回合结束时用户已经切到 B，drainPending 按 sid 校验后直接返回，
         * 那条就一直躺在 A 的队列里。切回 A 时在这里把它接上。
         */
        reload(afterLoad = {
            val cur = session.sessionId
            if (cur == id && runningJobs[cur]?.isActive != true && pendingQueue(cur).isNotEmpty()) {
                drainPending(cur)
            }
        })
        // 切会话会改动 updated_at，列表顺序随之变化，顺手刷新缓存
        refreshSessions()
        // 分支隔离：刷新当前对话的分支与未提交状态
        refreshGitStatus()
    }

    /**
     * 角色独立对话（像 Eta）：点某个角色，开/切到该角色的专属会话。
     * 该角色已有会话就切过去（历史接着聊），没有就新建一个绑好角色 id 的会话。
     */
    fun openCharacterSession(roleId: String) {
        val existing = repo.findSessionByCharacter(roleId)
        val sid = existing?.id
            ?: repo.createSession(
                "与 ${chars.characters.firstOrNull { it.id == roleId }?.name ?: "角色"} 的对话",
                characterId = roleId,
            )
        val leavingChar = session.sessionId
        if (isEphemeralId(leavingChar)) leaveEphemeralIfNeeded(leavingChar)
        stopSpeaking()
        session.open(sid)
        currentEphemeral = false
        prefs.lastSessionId = sid
        // turn 按会话分桶，切过去自动是目标会话那一份，无需清理（同 switchSession）
        engine.currentCharacterId = roleId
        syncSessionCharacterName()
        // 放行表按会话分桶，切会话/进角色会话都不清（同 switchSession）
        refreshSessionModel()
        session.replaceMessages(emptyList())
        loading = true
        reload()
        refreshSessions()
        refreshGitStatus()
        // 开始对话后切回对话页：否则界面还停在角色页(从能力→角色进来的)，
        // 用户点了"开始对话"却看不到对话输入框，以为没跳过去。
        shell.navIntent = NavIntent(Screen.Home)
    }

    /**
     * 会话列表缓存。
     *
     * 原先 ToolsScreen 在 Composable 里直接调 repo.listSessions()，每次重组都跑一遍 SQL。
     * 改成界面只读这份缓存，查库统一由 refreshSessions() 发起。
     */

    /** 刷新会话列表缓存。新建 / 删除会话后调用，保证界面看到的是最新数据。 */
    fun refreshSessions() {
        sessionsJob?.cancel()
        sessionsJob = scope.launch {
            val list = withContext(Dispatchers.IO) { repo.listSessions() }
            withContext(Dispatchers.Main) { sessionMetas = list }
        }
    }

    /** 供界面读取的会话列表。只读缓存，不再触发查库。 */
    fun sessions(): List<SessionMeta> = sessionMetas

    /**
     * 用模型给会话起名。
     *
     * 触发时机：一回合结束。此时库里已有「用户问 + 助手答 + 做过的事」，
     * 比发送那一刻只有一句提问的信息量大得多，模型才可能起出贴合内容的名字。
     *
     * 为什么不再用「第一句话截前 18 字」：那只是把提问原样搬过去，
     * 「帮我看下这个」「在吗」「这是什么错」这类开头会得到毫无信息量的标题。
     * 模型读完整轮之后才可能归纳出「修复构建脚本路径」这种真正的主题。
     *
     * 成本与失败策略：
     *  - 只在标题还是默认「新会话」时才发请求（先查一次库，不发就是零成本）；
     *  - 素材封顶 2400 字，输出上限 12 字，单次花费可以忽略；
     *  - 模型失败/超时/返回空时，退回旧的「第一句话」规则，绝不让会话停在「新会话」。
     */
    private fun autoTitleFromFirstUser(sid: Long) {
        if (sid <= 0L) return
        scope.launch(Dispatchers.IO) {
            // 先确认还挂着默认标题：已经起过名的会话不必再花一次模型调用
            val stillDefault = runCatching { repo.isDefaultTitle(sid) }.getOrDefault(false)
            if (!stillDefault) return@launch

            val msgs = runCatching { repo.loadMessages(sid) }.getOrDefault(emptyList())
            if (msgs.isEmpty()) return@launch

            // 模型素材：只要 USER/ASSISTANT，跳过注入的看图消息，见 buildTitleSource
            val source = dev.jishu.agent.core.buildTitleSource(msgs)

            // 用会话自己绑定的档案：这个会话用什么模型，起名就用什么模型，
            // 免得出现了「用便宜模型聊天却被贵模型起名」这种账单
            val bound = runCatching { repo.sessionModel(sid) }.getOrDefault("")
            val prof = dev.jishu.agent.core.resolveSessionProfile(
                boundId = bound,
                profiles = prefs.profiles,
                activeProfile = prefs.activeProfile,
            )

            var title: String? = null
            if (source.isNotBlank()) {
                title = runCatching {
                    dev.jishu.agent.llm.OpenAiClient(prefs)
                        .generateSessionTitle(source, prof)
                }.getOrNull()
            }

            // 兜底：模型不可用（未配 key / 断网 / 端点报错）时退回字符串规则，
            // 宁可要一个粗糙的标题，也不要所有会话都叫「新会话」
            if (title.isNullOrBlank()) {
                val first = msgs.firstOrNull { m ->
                    m.role == Role.USER &&
                        m.content.isNotBlank() &&
                        !dev.jishu.agent.core.isInjectedImageNote(m.content)
                } ?: return@launch
                title = deriveSessionTitle(first.content)
            }
            if (title.isBlank()) return@launch

            val changed = runCatching { repo.autoTitleIfDefault(sid, title) }.getOrDefault(false)
            if (changed) withContext(Dispatchers.Main) { refreshSessions() }
        }
    }

    /**
     * 记忆宫殿·自动沉淀：回合结束后从会话里提炼稳定事实入长期记忆。
     *
     * 触发闸门（全部满足才发请求，任何一道不过都是零成本返回）：
     *  1. 开关开着（默认关，自动写记忆必须显式开启）；
     *  2. 非角色会话——角色扮演的台词不是用户的事实，记了就是污染；
     *  3. 同会话冷却 10 分钟——长任务每轮都触发会把同一批事实反复发给模型；
     *  4. 距上次提炼至少新增 2 条真实用户消息——没有新信息就没有新事实。
     *
     * 成本与失败策略：素材封顶 4000 字、输出最多 3 行；模型失败/超时/解析不出
     * 合法行都静默放弃（EngineLog 留痕），绝不影响会话收尾。
     * 落库前过 core.filterCandidates：敏感词拦截 + 与现有记忆去重，
     * 同名不同内容允许覆盖（新事实覆盖旧事实，来源和时间戳随之更新）。
     */
    private fun autoExtractMemory(sid: Long) {
        if (sid <= 0L || !prefs.autoMemoryExtract) return
        // 临时会话不写长期记忆（双保险：引擎侧已过滤 memory 工具）
        if (isEphemeralId(sid)) return
        val now = System.currentTimeMillis()
        if (now - (lastMemoryExtractAt[sid] ?: 0L) < MEMORY_EXTRACT_COOLDOWN_MS) return
        scope.launch(Dispatchers.IO) {
            val bindings = runCatching { repo.sessionBindings(sid) }.getOrNull() ?: return@launch
            if (!bindings.exists || bindings.characterId.isNotBlank()) return@launch
            if (runCatching { repo.isEphemeral(sid) }.getOrDefault(false)) return@launch

            val msgs = runCatching { repo.loadMessages(sid) }.getOrDefault(emptyList())
            val lastId = lastMemoryExtractMsgId[sid] ?: 0L
            val freshUsers = msgs.count {
                it.id > lastId && it.role == Role.USER &&
                    it.content.isNotBlank() && !dev.jishu.agent.core.isInjectedImageNote(it.content)
            }
            if (freshUsers < 2) return@launch

            val source = dev.jishu.agent.core.buildExtractSource(msgs)
            if (source.isBlank()) return@launch

            // 先占冷却位再发请求：请求期间又结束一轮时不重复发
            lastMemoryExtractAt[sid] = now
            val existing = memory.all()
            val prof = dev.jishu.agent.core.resolveSessionProfile(
                boundId = bindings.modelProfile,
                profiles = prefs.profiles,
                activeProfile = prefs.activeProfile,
            )
            val raw = runCatching {
                dev.jishu.agent.llm.OpenAiClient(prefs)
                    .generateMemoryExtraction(source, existing.map { it.key }, prof)
            }.getOrNull() ?: return@launch

            val candidates = dev.jishu.agent.core.filterCandidates(
                dev.jishu.agent.core.parseMemoryExtraction(raw),
                existing,
            )
            // 无论有没有产出都推进水位线：这批消息已经提炼过，不该下轮再喂一遍
            lastMemoryExtractMsgId[sid] = msgs.maxOfOrNull { it.id } ?: lastId
            if (candidates.isEmpty()) return@launch
            // 自动沉淀只报写成的条数：写盘失败（磁盘满/权限）时不能告诉用户「已自动记住 N 条」
            val written = candidates.count { c ->
                memory.save(c.key, c.value, c.kind, source = "auto", sid = sid) != null
            }
            dev.jishu.agent.core.EngineLog.log(
                "memory",
                "自动沉淀 $written/${candidates.size} 条：${candidates.joinToString { it.key }}",
            )
            withContext(Dispatchers.Main) {
                memoryVersion += 1
                if (written > 0 && sid == session.sessionId) {
                    shell.notice = "已自动记住 $written 条事实（能力→技能与记忆 可查看/删除）"
                }
            }
        }
    }

    /**
     * 自动沉淀的会话级冷却与消息水位线（进程内存即可：重启后重提炼一轮的代价可忽略）。
     * 用 ConcurrentHashMap：多个会话的回合可能同时收尾，读写发生在不同 IO 线程上。
     */
    private val lastMemoryExtractAt = java.util.concurrent.ConcurrentHashMap<Long, Long>()
    private val lastMemoryExtractMsgId = java.util.concurrent.ConcurrentHashMap<Long, Long>()
    private val MEMORY_EXTRACT_COOLDOWN_MS = 10 * 60_000L

    /** 记忆变更信号：自动沉淀落库后递增，管理界面据此重读。 */
    var memoryVersion by mutableStateOf(0)
        private set

    /**
     * 管理界面改完记忆后调用，让其它读记忆的地方知道变了。
     *
     * 必须顺手清系统提示缓存：记忆是按会话固定的快照（保 Provider 前缀缓存），
     * 用户在记忆页改了/删了东西却不失效的话，下一轮模型看到的还是旧快照。
     */
    fun bumpMemoryVersion() {
        memoryVersion += 1
        engine.invalidatePromptCache()
    }

    /**
     * 一句话 → 会话标题。
     *
     * 规则按「去掉不承载信息的噪音」排：
     *  1. 取第一行（用户常在后面换行补充细节，第一行才是主旨）
     *  2. 去掉 markdown 包裹符与多余空白
     *  3. 中文按 18 字截断并补省略号——列表里一行大概放得下这么多
     *
     * 不做「智能摘要」：那要么调模型（慢且要钱），要么写一套词法规则（必然起偏）。
     * 用户第一句话本身就是他自己写的最准的标题。
     */
    private fun deriveSessionTitle(raw: String): String =
        dev.jishu.agent.core.sessionTitleFrom(raw)

    /** 同步当前会话的角色显示名（切会话/新建/绑定/解绑后调用）。 */
    private fun syncSessionCharacterName() {
        val id = engine.currentCharacterId
        sessionCharacterName = if (id.isBlank()) "" else chars.characters.firstOrNull { it.id == id }?.name ?: ""
    }

    /** 重命名会话：标题去空白；空标题返回 false 不动库。 */
    fun renameSession(id: Long, title: String): Boolean {
        val ok = repo.renameSession(id, title)
        if (ok) refreshSessions()
        return ok
    }

    /** 置顶 / 取消置顶会话（置顶的排最前，借 dsh-Go 的会话治理思路）。 */
    fun setSessionPinned(id: Long, pinned: Boolean) {
        repo.setSessionPinned(id, pinned)
        refreshSessions()
        shell.notice = if (pinned) "已置顶" else "已取消置顶"
    }

    /**
     * 归档 / 取消归档会话。
     *
     * 归档只改列表可见性（消息一条不动、dsh-Go 也一样）；取消归档在「已归档」筛选里点。
     * 正在跑的会话归档前先停下——否则界面看不到它跑，用户不知道还在烧 token。
     */
    fun setSessionArchived(id: Long, archived: Boolean) {
        // 判据用 runningJobs（按会话），不是 turn.busy（只代表当前正在看的那个会话）：
        // 旧写法只挡当前会话，后台还有一个会话在跑时照样能把它归档 ——
        // 归档了就看不见了，用户不知道它还在烧 token。
        if (archived && runningJobs[id]?.isActive == true) {
            shell.notice = "这个会话还在跑，先停止再归档"
            return
        }
        repo.setSessionArchived(id, archived)
        refreshSessions()
        shell.notice = if (archived) "已归档（在「已归档」里可找回）" else "已取消归档"
    }

    /** 会话内显式绑定角色：写入会话 + 同步引擎 + 刷新列表缓存。 */
    fun bindSessionCharacter(roleId: String) {
        repo.setSessionCharacter(session.sessionId, roleId)
        engine.currentCharacterId = roleId
        syncSessionCharacterName()
        refreshSessions()
    }

    /**
     * 给指定会话绑角色（非当前会话）：只写库 + 刷缓存，切过去时引擎才同步。
     *
     * 必须顺手 invalidatePromptCache()：引擎按 sessionId 缓存了「这个会话绑谁」
     * （AgentEngine.characterCache），不失效的话改了绑定下一次请求还按旧角色拼提示词。
     */
    fun bindSessionCharacterById(sessionId: Long, roleId: String) {
        repo.setSessionCharacter(sessionId, roleId)
        engine.invalidatePromptCache()
        refreshSessions()
    }

    /** 会话内解绑角色：回到默认人格（引擎空角色 = 不拼角色人设）。 */
    fun unbindSessionCharacter() {
        repo.setSessionCharacter(session.sessionId, "")
        engine.currentCharacterId = ""
        engine.invalidatePromptCache()
        syncSessionCharacterName()
        refreshSessions()
    }

    /** 删除会话；删的正好是当前会话就切到最近的一个，没有就新建 */
    /** 会话搜索：关键词为空时等价于全部会话 */
    fun searchSessions(q: String): List<dev.jishu.agent.store.SessionHit> =
        if (q.isBlank()) sessions().map { dev.jishu.agent.store.SessionHit(it, "") }
        else repo.searchSessions(q)

    /** 导出会话为 Markdown：先落私有目录，再尽量复制到 /sdcard/Download/JiShu 方便取走 */
    fun exportSession(id: Long) {
        scope.launch {
            val path = runCatching {
                withContext(Dispatchers.IO) {
                    val md = repo.exportMarkdown(id)
                    val name = "JiShu-" +
                            SimpleDateFormat("yyyyMMdd-HHmmss", Locale.getDefault()).format(Date()) + ".md"
                    val priv = File(ctx.filesDir, "exports").apply { mkdirs() }
                    val f = File(priv, name)
                    f.writeText(md)
                    val pubDir = File("/sdcard/Download/JiShu")
                    val pub = File(pubDir, name)
                    runCatching {
                        pubDir.mkdirs()
                        f.copyTo(pub, overwrite = true)
                    }.getOrNull()?.let { pub.absolutePath } ?: f.absolutePath
                }
            }.getOrElse {
                toast("导出失败：${it.message}")
                return@launch
            }
            // 1312 起 shell.notice 全项目无人渲染，导出结果改 Toast 让用户看得见。
            toast("已导出：$path")
        }
    }

    /**
     * 导出评测报告：读 engine.log 算全局指标，再叠加当前会话的数据，产出 Markdown
     * 落私有目录并尽量复制到 /sdcard/Download/JiShu 方便取走。
     *
     * 为什么放在设置页：这是「机枢跑得怎么样」唯一的量化出口。以前要回答
     * 「工具成功率多少、平均几轮、缓存命中多少」只能翻 engine.log 肉眼数，
     * 或者靠截图对比——没有可比数字，改动好坏全凭感觉。
     *
     * 两个数据源刻意分开列：日志是**跨会话的历史**（跑过的每一轮都在里面），
     * 会话数据是**当前这轮的现场**（含任务步骤，日志里没有）。混在一起会让人
     * 误以为「报表里的工具调用数 = 这个会话的调用数」。
     */
    fun exportEvalReport() {
        scope.launch {
            val path = runCatching {
                withContext(Dispatchers.IO) {
                    val logPath = dev.jishu.agent.core.EngineLog.path()
                    val logText = if (logPath.isNotBlank())
                        runCatching { File(logPath).readText() }.getOrDefault("") else ""
                    val events = dev.jishu.agent.core.parseEngineLog(logText)
                    val fromLog = dev.jishu.agent.core.evaluateLogEvents(events)

                    // 界面消息 → 领域消息，只为评测口径服务（图片/文件不参与指标，不复制）
                    val msgs = session.messages.map { m ->
                        dev.jishu.agent.core.ChatMessage(
                            role = m.role,
                            content = m.text,
                            reasoning = m.reasoning,
                            toolName = m.toolName,
                            toolOk = m.toolOk,
                            ms = m.ms,
                        )
                    }
                    val usage = dev.jishu.agent.core.Usage.snapshot(prefs)
                    val fromSession = dev.jishu.agent.core.evaluateSession(
                        msgs, session.tasks.toList(), usage,
                    )

                    val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.getDefault()).format(Date())
                    val ver = runCatching {
                        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName
                    }.getOrNull().orEmpty()

                    val md = buildString {
                        appendLine("# 机枢运行评测报告")
                        appendLine()
                        appendLine("- 生成时间：${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())}")
                        appendLine("- 版本：v$ver")
                        appendLine("- 日志：${if (logPath.isBlank()) "未初始化" else logPath}")
                        appendLine("- 日志行数：${logText.lineSequence().count()}，识别事件 ${events.size} 条")
                        appendLine()
                        appendLine("## 一、全局（来自 engine.log，跨会话累计）")
                        appendLine()
                        appendLine("```")
                        append(fromLog.format())
                        appendLine("```")
                        appendLine()
                        appendLine("## 二、当前会话（来自界面数据）")
                        appendLine()
                        appendLine("- 轮次（发起了工具调用的助手消息）：${fromSession.iterations}")
                        appendLine("- 工具调用：${fromSession.toolCalls} 次，成功 ${fromSession.toolSuccess} 次")
                        appendLine("- 缓存命中：${usage.cacheHitRate}%（-1 表示暂无输入 token）")
                        appendLine("- 任务：${fromSession.taskTotal} 个，完成 ${fromSession.taskFinished}，含失败 ${fromSession.taskFailed}")
                        appendLine()
                        // 最近的关键事件：报表里只给结论时看不出「哪一步断的」，
                        // 附上最后几条失败/退出/压缩，排查时不用再翻原始日志。
                        val tail = events.filter {
                            it.kind == dev.jishu.agent.core.EvalEvent.Kind.RUN_END ||
                                it.kind == dev.jishu.agent.core.EvalEvent.Kind.BREAK ||
                                it.kind == dev.jishu.agent.core.EvalEvent.Kind.STREAM_FAILURE ||
                                it.kind == dev.jishu.agent.core.EvalEvent.Kind.COMPACT ||
                                (it.kind == dev.jishu.agent.core.EvalEvent.Kind.TOOL_END && !it.ok)
                        }.takeLast(30)
                        if (tail.isNotEmpty()) {
                            appendLine("## 三、最近的关键事件（最后 ${tail.size} 条）")
                            appendLine()
                            appendLine("```")
                            tail.forEach { appendLine(it.raw) }
                            appendLine("```")
                        }
                    }

                    val name = "JiShu-eval-$stamp.md"
                    val priv = File(ctx.filesDir, "exports").apply { mkdirs() }
                    val f = File(priv, name)
                    f.writeText(md)
                    val pubDir = File("/sdcard/Download/JiShu")
                    runCatching {
                        pubDir.mkdirs()
                        f.copyTo(File(pubDir, name), overwrite = true)
                    }.getOrNull()?.absolutePath ?: f.absolutePath
                }
            }.getOrElse {
                toast("导出失败：${it.message}")
                return@launch
            }
            toast("评测报告已导出：$path")
        }
    }

    /**
     * 导出原始 engine.log：出问题让用户直接把文件发过来，比口述「刚才断了」准得多。
     * 与评测报告分开：报告是结论，原始日志是证据，排查时两样都要。
     */
    fun exportEngineLog() {
        scope.launch {
            val path = runCatching {
                withContext(Dispatchers.IO) {
                    val src = dev.jishu.agent.core.EngineLog.path()
                    if (src.isBlank() || !File(src).exists()) error("日志文件不存在（可能还没产生过运行记录）")
                    val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.getDefault()).format(Date())
                    val name = "JiShu-engine-$stamp.log"
                    val priv = File(ctx.filesDir, "exports").apply { mkdirs() }
                    val f = File(priv, name)
                    File(src).copyTo(f, overwrite = true)
                    val pubDir = File("/sdcard/Download/JiShu")
                    runCatching {
                        pubDir.mkdirs()
                        f.copyTo(File(pubDir, name), overwrite = true)
                    }.getOrNull()?.absolutePath ?: f.absolutePath
                }
            }.getOrElse {
                toast("导出失败：${it.message}")
                return@launch
            }
            toast("原始日志已导出：$path")
        }
    }

    /* ---- git 清理/状态/合并/回滚（拆分第二轮第 7 步，见 GitState.kt）：逻辑已搬走，此处只转发 ---- */
    private fun cleanupSessionGit(sessionId: Long) = git.cleanupSessionGit(sessionId)
    fun refreshGitStatus() = git.refreshGitStatus()
    fun gitLog(): List<Pair<String, String>> = git.gitLog()
    fun mergeCurrentToMain() = git.mergeCurrentToMain()
    fun rollbackTo(commit: String) = git.rollbackTo(commit)

    fun removeSession(id: Long) {
        if (turn.busy) { shell.notice = "运行中不能删除会话"; return }
        // 阅读位置跟着会话一起删，否则这份 JSON 里会堆一堆死 id
        prefs.forgetScrollPos(id)
        // 文件指纹按会话分键，会话删了不清就会永远留在表里（长年累月越攒越多）
        dev.jishu.agent.tools.FileStamps.clearSession(id)
        // 先清 git：分支对话删除时同步移除 worktree 副本和分支，避免孤儿目录/分支占空间
        cleanupSessionGit(id)
        repo.deleteSession(id)
        ephemeralIds.remove(id)
        refreshSessions()
        if (id == session.sessionId) {
            currentEphemeral = false
            // 删除后落到最近更新的那个会话。用 LIMIT 1 的轻量查询，
            // 不必像原来那样把全部会话连消息数查出来再取第一个。
            val next = repo.latestSessionId()
            if (next != null) switchSession(next) else newSession()
        }
    }

    fun clearAlwaysAllow() {
        prefs.clearAlwaysAllow()
        shell.notice = "已清除所有「总是允许」授权"
    }

    /**
     * 发送一条用户消息。
     *
     * 忙时（机枢正在工作中）有三种意图，行为必须分开（[SendMode]）：
     *  - **插话**（默认）：入队并推引擎插话总线，当前任务下一轮就把这句当正式用户消息读进去，
     *    不打断正在跑的步骤。适合「顺便看下 X」。
     *  - **排队**：只入队，当前回合完全跑完才作为新回合发出去。适合「等这个弄完再做 Y」。
     *  - **中断并发送**：掐断当前回合，这条立刻生效。适合「方向错了」。
     *
     * 旧实现只有「无脑中断」，导致补一句话就把跑了几分钟的构建/下载全废掉；
     * 中间版本只有插话，想「这轮结束后再做」也没法表达——所以补上第三态。
     */
    fun send(
        text: String,
        atts: List<Attachment> = emptyList(),
        mode: dev.jishu.agent.core.SendMode = dev.jishu.agent.core.SendMode.INTERJECT,
    ) {
        // 消息级指定角色：发 "@pp 你好" 或 "pp你好" 且匹配已建角色名(≥2字)时，当前会话切到该角色。
        // 任意会话里发"pp..."都能让 pp 上场，不必非从"开始对话"进专属会话；同时持久化到会话，重启不丢。
        val t = text.trimStart()
        val roleHit = chars.characters.firstOrNull { c ->
            c.name.length >= 2 && (t.startsWith("@${c.name}") || t.startsWith(c.name))
        }
        val switched = roleHit != null && roleHit.id != engine.currentCharacterId
        if (switched) {
            engine.currentCharacterId = roleHit!!.id
            repo.setSessionCharacter(session.sessionId, roleHit.id)
        }
        val images = atts.filter { it.isImage }.map { it.path } + atRefImages(text)
        val files = atts.filter { !it.isImage }
        val prompt = buildPrompt(text, atts) + atRefText(text)
        if (prompt.isBlank() && images.isEmpty()) return
        // 压缩会整段删了重写、撤回会按锚点向后删，两者执行期间发出的消息都会被连带清掉
        if (turn.compacting) { shell.notice = "正在压缩上下文，稍等一下再发"; return }
        if (shell.rollingBack) { shell.notice = "正在撤回上一条，稍等一下再发"; return }
        if (!prefs.isConfigured()) {
            shell.notice = "请先在「设置」里填写 API 地址、密钥和模型"
            return
        }
        // 按本会话实际生效的档案判断图片能力：会话绑了视觉模型、全局是纯文本时，
        // 读 prefs.activeProfile 会谎报「不支持图片」，让用户白白放弃附图
        if (images.isNotEmpty() && !effectiveProfile().vision) {
            shell.notice = "当前模型未标记为「支持图片」，图片可能被忽略；可在设置里为该模型打开图片开关"
        } else {
            shell.notice = ""
        }
        // 闲时三态等价：下面两个 if 都要求 turn.busy，闲时自然落到「直接发送」。
        // （原来这里还有个 immediate 布尔参数与新 mode 并存，两套接口说同一件事，
        //  已删——待发气泡的「立即发送」现在直接传 SendMode.INTERRUPT。）
        val effMode = mode
        if (turn.busy && effMode != dev.jishu.agent.core.SendMode.INTERRUPT) {
            /*
             * 机枢正在工作中，这条走「入队」：不掐断当前回合。
             *
             * 两种入队语义的区别只在「什么时候生效」：
             *  - 插话 → 同时推引擎插话总线，任务下一轮迭代就读到这句话
             *  - 排队 → 不推总线，等当前回合自然跑完，drainPending() 才当新回合发出去
             * 入队这一步不区分：话都先存进队列，绝不丢。
             */
            enqueuePending(
                PendingMsg(
                    text = text.ifBlank { if (files.isNotEmpty()) "（见附件）" else "（见附图）" },
                    images = images,
                    files = files,
                    mode = effMode,
                )
            )
            shell.notice = when (effMode) {
                dev.jishu.agent.core.SendMode.QUEUE -> "已排队：这一轮跑完就发"
                else -> "已插话：下一步生效"
            }
            return
        }
        if (turn.busy && effMode == dev.jishu.agent.core.SendMode.INTERRUPT) {
            // 用户明确要求立即发送：掐断当前回合，这条马上生效
            interruptForCorrection()
            shell.notice = if (turn.stepPaused) "已从暂停态中断，改发这条新消息" else "已中断当前任务，改发这条新消息"
        }
        // 角色切换提示放最后，避免被上面的 shell.notice 覆盖
        if (switched) {
            shell.notice = if (shell.notice.isBlank()) "已切换到角色：${roleHit!!.name}"
                     else "${shell.notice}；已切换到角色：${roleHit.name}"
        }
        session.messages.add(
            UiMessage(
                Role.USER,
                text.ifBlank { if (files.isNotEmpty()) "（见附件）" else "（见附图）" },
                images = images, files = files,
                // 时间戳当场就带上：不传的话刚发的气泡要等重进会话才有时间
                createdAt = System.currentTimeMillis(),
            )
        )
        // 消息数实时：用户消息一进列表就刷会话缓存（refreshSessions 内部会取消上一个未完成的查询，天然防抖）
        refreshSessions()
        turn.turnLimitHit = false
        turn.lastTruncated = false
        resetStream()
        launchTurn(engine.run(session.sessionId, prompt.ifBlank { "看这张图片，说明你看到了什么。" }, images, files = files))
    }

    // 流式缓冲的三个方法（appendStream / flushStream / resetStream）已迁到 TurnState，
    // 这里保留同名的私有转发，让下面 30 多处调用点不用改写法。
    private fun appendStream(text: String, reasoning: Boolean, t: TurnState = turn) =
        t.appendStream(text, reasoning)
    private fun flushStream(t: TurnState = turn) = t.flushStream()
    private fun resetStream(t: TurnState = turn) = t.resetStream()

    /**
     * 引擎事件统一处理：send 与 regenerate 共用，避免两条路径行为不一致。
     *
     * [turn] 是「这个回合所属会话」的 TurnState（形参名与类的 turn 属性同名，
     * 在函数体内遮蔽它），[sid] 是该回合的会话 id。两件事必须分开看：
     *  - **回内状态（t.*）永远更新**：哪怕用户已经切到别的会话去看，这个回合的
     *    轮次 / 正在跑的工具 / 流式文本也在长。不更新的话切回来就是「长命令丢了、
     *    副标题不显示第几轮和时长」。
     *  - **界面副作用（往 session.messages 加气泡、弹 notice、弹审批）只在
     *    「这个会话正被看着」时做**：否则就是把 A 的内容写进 B 的界面。
     */
    private fun handleEvent(ev: AgentEvent, turn: TurnState, sid: Long) {
        val visible = sid == session.sessionId
        when (ev) {
            is AgentEvent.AssistantDelta -> {
                appendStream(ev.text, false, turn)
                // 胶囊底栏的 token 计数靠这里推进：引擎的 usage 要整轮结束才回来，
                // 中途不给数就等于「实时进展」缺了一块。思考与正文都算产出。
                turn.addOutput(ev.text)
                dev.jishu.agent.core.CapsuleBus.setCounters(tokens = turn.estTokens)
            }
            is AgentEvent.ReasoningDelta -> {
                appendStream(ev.text, true, turn)
                turn.addOutput(ev.text)
                dev.jishu.agent.core.CapsuleBus.setCounters(tokens = turn.estTokens)
            }
            is AgentEvent.AssistantDone -> {
                // 判据必须是「正文或思考任一非空」，不能只看正文。
                // 调工具的中间轮返回的是 reasoning + tool_calls、content 为空串：
                // 只看 content 会把它整条丢掉，紧接着 resetStream() 又把流式区里
                // 刚显示着的思考清掉——于是思考块"消失"，下一轮重新想时又"出现新的"。
                // 库里本来存了这些思考，只是界面一直没显示。
                // 通知摘要 / 最近完成用：正文无论用户是否正看着这个会话都要记下
                if (ev.message.content.isNotBlank()) turn.noteReply(ev.message.content)
                if (visible && (ev.message.content.isNotBlank() || ev.message.reasoning.isNotBlank()))
                    session.messages.add(
                        UiMessage(
                            Role.ASSISTANT, ev.message.content,
                            reasoning = ev.message.reasoning,
                            reasoningMs = ev.message.reasoningMs,
                            // 时间戳与模型名：不传的话刚落库的这条要等重进会话才显示时间
                            // （reload 从库里读才有），当场看就是空白
                            createdAt = System.currentTimeMillis(),
                            model = ev.message.model,
                            dbId = ev.message.id,
                            promptTokens = ev.message.promptTokens,
                            completionTokens = ev.message.completionTokens,
                            cachedTokens = ev.message.cachedTokens,
                            genMs = ev.message.genMs,
                        )
                    )
                // 版本位置不在这里刷：AssistantDone 在一个任务里会发几十次
                // （主循环每一轮迭代发一条），版本条只需在整轮结束时对一次
                // —— 见 launchTurn 的 finally。
                //
                // 流式缓冲清的是**这个回合**那份；后台会话照清，切回来正好从下一条重新攒
                resetStream(turn)
            }
            /*
             * 引擎已经把一条插话注入进任务（发生在某一轮的开头，而不是任务结束时）。
             *
             * 这里把那条半透明的待发气泡转成正式用户消息并从待发队列移除：
             *  - 用户能立刻确认「我刚补的那句已经被看到了」，而不是一直挂在底部不知道生效没
             *  - 同时把它从队列删掉，否则回合结束时 drainPending 会把同一句话再发一遍
             */
            is AgentEvent.UserInjected -> {
                // 引擎已把这条插话写进 sid 的历史：把它从**该会话**的待发队列摘掉。
                // 只有正看着它时才补一条正式用户气泡（否则会写进别人的消息流）。
                confirmInjected(ev.text, sid)
            }
            is AgentEvent.Progress -> {
                turn.progressIteration = ev.iteration
                turn.progressMax = ev.maxIterations
                // 带 step 的 Progress 才写步级进度；循环头那次（stepTotal=0）必须**清空**步级字段。
                //
                // 原先这里是「stepTotal>0 才覆盖」，想着避免清空时闪一下，但那是错的：
                // 循环头 = 新一轮开始，不清就会把上一轮的残留数带进新轮。
                // 实测场景：第 1 轮跑 3 个工具（终值 3/4），第 2 轮模型直接回答、不调工具，
                // 副标题会显示「第 2 轮 · 步骤 3/4」——一个根本不属于这一轮的进度。
                turn.progressStep = ev.step
                turn.progressStepTotal = ev.stepTotal
                turn.progressStepLabel = ev.label
                // 悬浮胶囊同步轮次进度：用户切出去后靠这一条知道「第几轮/共几轮」
                val stepPart = if (ev.stepTotal > 0) " · 步骤 ${ev.step}/${ev.stepTotal}" else ""
                dev.jishu.agent.core.CapsuleBus.update(
                    title = "机枢工作中",
                    detail = (if (ev.maxIterations > 0) "第 ${ev.iteration}/${ev.maxIterations} 轮" else "") + stepPart,
                    progress = if (ev.maxIterations > 0)
                        (ev.iteration.toFloat() / ev.maxIterations).coerceIn(0f, 1f) else -1f,
                )
                // 循环头 = 新一轮开始：起一条「思考中」步骤。
                // 每一轮都会推一次 Progress，所以用 ensureStep——最近一条已经是
                // 同名的进行中就不重复堆行（否则卡片上会排出一整列「思考中」）。
                if (ev.stepTotal == 0) {
                    dev.jishu.agent.core.CapsuleBus.ensureStep(
                        "思考中",
                        if (ev.iteration > 1) "第 ${ev.iteration} 轮" else "",
                    )
                }
            }
            is AgentEvent.ToolStarted -> {
                // 起点只在批次第一个工具时打一次：并行批次里后面几个 ToolStarted 若跟着重置，
                // 耗时会从最后一个开始算，等于把前面几个的执行时间吞掉
                if (turn.runningToolCount == 0) turn.toolStartedAt = System.currentTimeMillis()
                turn.runningToolCount += 1
                turn.runningTool = ev.name
                turn.runningToolArgs = ev.argsPreview
                // 自动返航记账：机枢本来在前台、这个调用又会把别的 App/页面拉到前台 → 记一次「被带离」。
                // 只在机枢本来就在前台时记：用户自己切走了，不该被硬抢回来。
                if (dev.jishu.agent.core.CapsuleBus.isForeground() &&
                    leavesForeground(ev.name, ev.argsPreview)
                ) {
                    if (leftThisTurn[sid] != true) {
                        leftThisTurn[sid] = true
                        dev.jishu.agent.core.EngineLog.log(
                            "return", "left foreground by ${ev.name} ${ev.argsPreview.take(60)}"
                        )
                    }
                }
                dev.jishu.agent.core.CapsuleBus.update(
                    title = "机枢·${toolLabel(ev.name)}",
                    detail = ev.argsPreview.take(40),
                )
                // 步骤流：每个工具起一行。并行批次会连发 N 个 ToolStarted，
                // 各自回报时按名字收尾（见 finishStep 的匹配规则）。
                dev.jishu.agent.core.CapsuleBus.pushStep(
                    toolLabel(ev.name),
                    ev.argsPreview.take(24),
                )
            }
            is AgentEvent.ToolFinished -> {
                // 收到结果即视为整批结束（并行批次是全部跑完才逐个回报的）
                turn.runningToolCount = 0
                turn.runningTool = ""
        turn.runningToolArgs = ""
                // 任务工具一改完就刷新卡片，用户能在执行过程中看到步骤被逐条勾掉
                if (visible && (ev.result.name == "task" || ev.result.name.startsWith("task_"))) reloadTasks()
                val spent = if (turn.toolStartedAt > 0) System.currentTimeMillis() - turn.toolStartedAt else 0L
                // 步骤流收尾：按工具标签匹配（不是按 name——卡片上写的是「跑命令」这类标签）。
                // 明细留空，让 finishStep 用真实耗时填充，比把参数摘要再挂一遍有用。
                dev.jishu.agent.core.CapsuleBus.finishStep(
                    toolLabel(ev.result.name),
                    ok = ev.result.ok,
                )
                // 工具结果气泡只落到「正看着的会话」的消息流；后台会话的结果已在库里，
                // 切回来 reload 会带上（不落库会丢，落库但不进当前界面才不串台）。
                if (visible) {
                    session.messages.add(
                        UiMessage(
                            Role.TOOL, ev.result.output,
                            toolName = ev.result.name, toolOk = ev.result.ok, ms = spent,
                            toolArgs = turn.runningToolArgs,
                        )
                    )
                }
                turn.runningToolArgs = ""
                /*
                 * 这里刻意不做中途返航（只在回合结束兜底）：
                 * 连续操作同一个 App 时中途把界面拉回来，后面的点击就全落在机枢界面上，
                 * 那一轮白跑，而且用户也看不清它到底在别处做了什么。
                 */
            }
            // 审批一律要弹：它卡着引擎的 await()，不弹就是整轮挂死。
            // 弹窗本身是全局的一个（见 ApprovalState），跨会话并行时怎么排队属于后续改造。
            // 人是被工具带离在外时先回来，否则弹窗画在后台没人看得见、整轮就挂在这。
            // 用户自己切走的不抢：审批有超时，超时会自动拒绝并留一条提示。
            is AgentEvent.ApprovalNeeded -> {
                val fg = dev.jishu.agent.core.CapsuleBus.isForeground()
                // 通知优先且不在前台：只发通知，不把 App 硬拉回来（关掉 notifyFirst 恢复旧行为）
                if (!(prefs.notifyFirst && !fg) && leftThisTurn[sid] == true) {
                    returnToChat("approval needed")
                }
                showApproval(ev.request)
            }
            is AgentEvent.Notice -> {
                // 提示条是给人看的：只对「正看着的会话」弹。
                if (visible) shell.notice = ev.text
                // 轮次上限的「继续」入口要一直留着，不能跟着提示条一起消失
                if (ev.text.contains("已达最大轮次")) turn.turnLimitHit = true
                // 被长度上限截断同样给「继续」入口：提示条几秒就退了，入口不能跟着一起消失
                if (ev.text.contains("点「继续」")) turn.lastTruncated = true
            }
            is AgentEvent.StreamBroken -> {
                // 连接断开：对话区自动出带颜色「继续」小字（走 continueWriting → engine.resume，
                // 真接上干活，不往输入框塞字、不新增用户气泡）。shell.notice 无人渲染，故用 Toast。
                turn.streamBroken = true
                if (visible) toast("连接中断，已保留写出的内容；点对话里的「继续」接着写")
                dev.jishu.agent.core.EngineLog.log("turn", "stream broken: ${ev.reason}")
            }
            is AgentEvent.StepPaused -> {
                turn.runningTool = ""
                turn.runningToolArgs = ""
                turn.runningToolCount = 0
                turn.stepPaused = true
                if (visible) shell.notice = "单步模式：已暂停，点右上角「继续」进入下一轮"
            }
            is AgentEvent.Error -> {
                turn.lastFailed = true
                // 出错前已经收到的内容不能凭空消失：引擎已落盘，界面也要显示出来。
                // 判据带上思考：推理模型常常想完就断线，只有思考没有正文，
                // 只看 streamingText 会把那段思考一并丢掉。
                flushStream(turn)
                if (visible) {
                    if (turn.streamingText.isNotBlank() || turn.streamingReasoning.isNotBlank()) {
                        session.messages.add(UiMessage(Role.ASSISTANT, turn.streamingText, reasoning = turn.streamingReasoning))
                    }
                }
                resetStream(turn)
                if (visible) {
                    session.messages.add(UiMessage(Role.ASSISTANT, "⚠️ 出错了：${ev.message}"))
                    shell.notice = ""
                }
            }
            is AgentEvent.LoopEnd -> {}
        }
    }

    /**
     * 把附件折进用户提示词：
     * - 图片走多模态通道（不进文本），只在正文里留一句占位说明
     * - 文本类文件内联全文（超长自动截断并给出路径）
     * - 二进制只给路径，让模型自己用 read / sh 取
     */
    /** @路径引用：解析用户消息里的 @路径，返回要进多模态的图片路径。 */
    private fun atRefImages(text: String): List<String> {
        val out = mutableListOf<String>()
        Regex("@([^\\s@]+)").findAll(text).forEach { m ->
            val f = resolveAtPath(m.groupValues[1]) ?: return@forEach
            if (f.isFile && f.isImageFile()) out.add(f.absolutePath)
        }
        return out
    }

    /** @路径引用：文本读内容、二进制给路径说明，追加进 prompt。 */
    private fun atRefText(text: String): String {
        val matches = Regex("@([^\\s@]+)").findAll(text).toList()
        if (matches.isEmpty()) return ""
        val sb = StringBuilder("\n\n--- @ 引用文件 ---")
        matches.forEach { m ->
            val raw = m.groupValues[1]
            val f = resolveAtPath(raw)
            if (f == null) {
                sb.append("\n@").append(raw).append(" → 路径不存在")
                return@forEach
            }
            if (f.isDirectory) {
                sb.append("\n@").append(raw).append(" → 目录，含 ").append(f.list()?.size ?: 0).append(" 项")
                return@forEach
            }
            if (f.isImageFile()) {
                sb.append("\n@").append(raw).append(" → 图片已作为图像输入")
                return@forEach
            }
            if (Attachments.isTextName(f.name)) {
                val t = runCatching { f.readText() }.getOrNull()
                if (t == null) {
                    sb.append("\n@").append(raw).append(" → 读取失败")
                    return@forEach
                }
                if (t.length > 96_000) {
                    sb.append("\n@").append(raw).append(" → 文本过大（").append(t.length)
                        .append(" 字符），以下为前 96K，完整文件：").append(f.absolutePath).append("\n")
                        .append(t.take(96_000))
                } else {
                    sb.append("\n@").append(raw).append(" →\n").append(t)
                }
                return@forEach
            }
            sb.append("\n@").append(raw).append(" → 二进制文件 ").append(f.length())
                .append(" 字节，路径 ").append(f.absolutePath).append("（需要时用 read 或 sh 查看）")
        }
        return sb.toString()
    }

    /** 解析 @ 后的路径：绝对路径直接用；相对路径基于项目目录。 */
    private fun resolveAtPath(raw: String): File? {
        val f = if (raw.startsWith("/")) File(raw) else File(prefs.projectDir, raw)
        return f.takeIf { it.exists() }
    }

    private fun File.isImageFile(): Boolean =
        extension.lowercase() in setOf("jpg", "jpeg", "png", "webp", "heic", "heif", "bmp", "gif")

    private fun buildPrompt(text: String, atts: List<Attachment>): String {
        val sb = StringBuilder(text.trim())
        atts.forEach { a ->
            if (a.isImage) return@forEach
            sb.append("\n\n【附件：").append(a.name).append(" · ").append(a.sizeText()).append("】")
            val inline = Attachments.inlineText(a)
            if (inline != null) {
                sb.append("\n```\n").append(inline).append("\n```")
            } else {
                sb.append("\n（二进制或超长文件，已存至 ").append(a.path)
                    .append("；需要时用 read 或 sh 查看）")
            }
        }
        return sb.toString()
    }

    /** 刷新所有 MCP 服务器连通性与工具列表（工具会直接进 registry，模型下一轮就能看到）。 */
    fun refreshMcp() {
        // 先把卡片切成「连接中」，避免用户点完保存看到一片空白以为没生效
        mcpStatuses = prefs.mcpServers.map {
            McpStatus(
                it.id, it.name, false, 0,
                when {
                    !it.enabled -> "已停用"
                    it.url.isBlank() -> "未填地址"
                    else -> "连接中…"
                }
            )
        }
        scope.launch {
            mcpStatuses = try {
                mcp.refreshAll(registry)
            } catch (t: Throwable) {
                android.util.Log.e("JiShuMcp", "MCP 刷新失败", t)
                prefs.mcpServers.map {
                    McpStatus(it.id, it.name, false, 0, "刷新失败：${t.message ?: t.javaClass.simpleName}")
                }
            }
        }
    }

    fun stop() {
        // 是否真的掐掉了一个在跑的回合：没在跑时（例如刚结束、按钮还没消失）
        // 不该往消息流里插「已手动停止」，否则会出现一条莫名的灰字。
        val wasRunning = turn.busy || job?.isActive == true
        engine.continueStep(false)   // 若正卡在单步暂停，先放行再取消，否则协程要等 10 分钟
        val cur = session.sessionId
        val stopAt = System.currentTimeMillis()
        val stopStartedAt = turn.turnStartedAt
        job?.cancel()
        clearReturnState(cur)
        AskBus.abort()          // 正在等用户回答的 ask_user 也要放行，否则协程挂到超时
        runningJobs.remove(cur)
        turn.busy = false
        turn.runningTool = ""
        turn.runningToolArgs = ""
        turn.runningToolCount = 0
        turn.stepPaused = false
        turn.turnLimitHit = false
        clearApproval()
        // 用户明确喊停了，排队中的消息一并作废——否则续跑逻辑会把它们重新拉起来，
        // 出现「我明明按了停止，它却还在跑」的灵异现象。
        syncClearPending()
        // 在消息流里留一条痕迹：以前只有一条 shell.notice 飘两秒就没，用户过一会儿
        // 回看这一段对话，看不出「它为什么停在这里」，观感像自己卡住了。
        // 这条只在内存里，不落库（不需要污染上下文，也不占历史条数）。
        if (wasRunning) {
            flushStream()
            // 已经吐出来的半截正文先落成一条助手消息，再标记停止——
            // 否则用户只看到「已手动停止」，刚才那几段文字凭空消失。
            // 只有思考没有正文时同样保留（同 AssistantDone 的理由）。
            if (turn.streamingText.isNotBlank() || turn.streamingReasoning.isNotBlank()) {
                session.messages.add(UiMessage(Role.ASSISTANT, turn.streamingText, reasoning = turn.streamingReasoning))
            }
            resetStream()
            session.messages.add(UiMessage(Role.ASSISTANT, "已手动停止这一轮", note = "已手动停止"))
            // 手动停止也记入中枢「最近完成」（弱色标记「已停止」），但不发完成通知
            if (!isEphemeralId(cur)) runCatching {
                recordFinish(
                    dev.jishu.agent.core.FinishSnap(
                        sid = cur,
                        title = titleOf(cur),
                        ok = false,
                        stopped = true,
                        at = stopAt,
                        summary = "已手动停止",
                        pinned = isPinnedSession(cur),
                        durationMs = if (stopStartedAt > 0L) (stopAt - stopStartedAt).coerceAtLeast(0L) else 0L,
                    )
                )
            }
        }
        shell.notice = "已停止"
    }

    /**
     * 纠错中断：安全掐断当前回合，让随后的新消息能立刻发出去。
     *
     * 和 stop() 的区别：不把 job 置 null、不在这里复位状态。那些交给 launchTurn 里
     * 「job === self」的身份检查——旧协程被取消后发现 job 已指向新回合，就安静退出，
     * 不会把新回合刚启动的前台服务停掉，也不会把 busy 提前复位。
     *
     * 必须先放行两个可能卡住的等待点，否则 cancel 要等超时才生效：
     *  continueStep(false) —— 单步模式的 gate.await()
     *  AskBus.abort()      —— ask_user 的 await()
     */
    private fun interruptForCorrection() {
        engine.continueStep(false)
        AskBus.abort()
        job?.cancel()
    }

    /**
     * 统一的「启动一个回合」入口。
     *
     * 把原先散在 send / continueWriting / regenerate 三处重复的
     * busy=true + RunnerService.start + launch + finally 复位 收拢到一处。
     *
     * finally 里按「job === self」身份检查复位状态，避免被取消的旧协程误停新回合的服务。
     */
    private fun launchTurn(flow: kotlinx.coroutines.flow.Flow<AgentEvent>) {
        // 记住这一回合属于哪个会话：切会话后 handleEvent 不该再往当前界面写别人的内容
        val sid = session.sessionId
        // 临时会话标记在回合开始时抓一次：离开即删后 DB 行已不存在，收尾逻辑仍要知道它是临时会话
        val ephemeralTurn = isEphemeralId(sid)
        // 状态写在「这个会话自己的」TurnState 上，不是全局那一份。
        // 这样用户切去别的会话再切回来，busy / 轮次 / 起始时间 / 正在跑的工具都还在。
        val t = turnFor(sid)
        clearReturnState(sid)
        t.busy = true
        // 计时从「用户发出去」这一刻起：等待条上的「已用时」就是这个值
        t.turnStartedAt = System.currentTimeMillis()
        t.startClock()
        // 长任务保活：任务期间前台服务 + wakelock，切后台/锁屏不被打断
        RunnerService.start(ctx)
        // 悬浮胶囊：应用不在前台时把「机枢在干什么」显示在状态栏下方。
        // 起点就给一条「思考中」步骤：卡片一展开就该看得见「它在想」，
        // 而不是等到第一个工具才出现第一行（那段时间往往是最长的等待）。
        dev.jishu.agent.core.CapsuleBus.begin(
            "机枢工作中", "正在思考…",
            steps = listOf(
                dev.jishu.agent.core.CapsuleBus.Step(
                    name = "思考中",
                    state = dev.jishu.agent.core.CapsuleBus.Step.RUNNING,
                    startedAt = System.currentTimeMillis(),
                )
            ),
        )
        val newJob = scope.launch {
            // 抓住自己这个 Job：finally 里靠它判断「我是否还是当前会话的当前回合」。
            // 纠错场景下 send() 会 cancel 旧 job 再起新 job，旧协程的 finally 若照单全收，
            // 会把新回合刚 start 的前台服务停掉，还会把 busy 复位导致状态错乱。
            val self = coroutineContext[Job]
            try {
                dev.jishu.agent.core.EngineLog.log("turn", "collect start sid=$sid")
                /*
                 * 所有事件都交给 handleEvent，由它自己按「这个会话是否正被看着」分流：
                 *  - 回合内状态（轮次 / 工具 / 流式文本 / 截断标记）**总是**写进 t；
                 *  - 界面副作用（往消息流加气泡、notice、toast）只在 visible 时做。
                 *
                 * 旧写法是「不 visible 就整条丢掉」，于是后台会话的轮次与实际进度
                 * 全不更新，用户切回来看到的还是 0 —— 就是那个「切回去第几轮和时长都不显示」。
                 */
                flow.collect { ev -> handleEvent(ev, t, sid) }
            } catch (e: CancellationException) {
                // 协程被取消（用户点「停止」/ 切会话 / 纠错重发）是正常交棒，不当成错误，
                // 必须原样抛出让 finally 跑完，否则取消语义就断了。
                dev.jishu.agent.core.EngineLog.log("turn", "cancelled self==job=${self == job}")
                throw e
            } catch (e: Exception) {
                // 兜底：主循环里 registry.execute、client.stream 都已各自转成 Failure/ToolResult，
                // 但 repo 写库、compressAt 压缩、previewOf/writeDiffFor 读文件等仍可能抛。
                // 旧代码只有 finally 没有 catch，这类异常会静默冲出协程——用户看到的就是
                // 「跑了几步突然自己停了，还没有任何提示」。这里接住并落成一条错误消息，
                // 让「断开」变得可解释，已产出的内容也不会凭空消失。
                dev.jishu.agent.core.EngineLog.log("turn", "caught ${e.javaClass.simpleName}: ${e.message}")
                Log.e("AppState", "回合协程未捕获异常", e)
                t.lastFailed = true
                flushStream(t)
                if (sid == session.sessionId) {
                    if (t.streamingText.isNotBlank() || t.streamingReasoning.isNotBlank()) {
                        session.messages.add(UiMessage(Role.ASSISTANT, t.streamingText, reasoning = t.streamingReasoning))
                    }
                }
                resetStream(t)
                if (sid == session.sessionId) {
                    session.messages.add(
                        UiMessage(
                            Role.ASSISTANT,
                            "⚠️ 机枢意外停止：${e.javaClass.simpleName}" +
                                (e.message?.let { "：$it" } ?: "")
                        )
                    )
                    shell.notice = "机枢意外停止，已产出的内容已保留"
                }
            } finally {
                dev.jishu.agent.core.EngineLog.log("turn", "finally isCurrent=${runningJobs[sid] === self}")
                /*
                 * 身份检查按会话粒度：同一会话里被新回合顶替的旧协程，不该复位状态、
                 * 不该停前台服务；而「别的会话」的回合更不该碰当前会话的界面状态。
                 *
                 * 收尾分三档，别混在一起：
                 *  1) 本会话自己的回合内状态 —— 永远清（t.finishRound()），
                 *     不管用户现在看着哪个会话；不清的话 A 跑完后切回 A，
                 *     副标题还挂着「第 N 轮 · 正在跑 sh」。
                 *  2) 全局资源（前台服务、悬浮胶囊）—— 只有「全机已经没有任何回合在跑」
                 *     才收。旧写法是「当前会话结束就收」，两个会话同时跑时
                 *     A 先结束会把 B 还在用的胶囊和服务一起关掉。
                 *  3) 界面副作用（notice / 刷新用量）—— 只对当前会话做。
                 */
                if (runningJobs[sid] === self) {
                    // 收尾前抓一份快照：finishRound() 会清掉回合内的瞬时字段
                    val endedAt = System.currentTimeMillis()
                    val started = t.turnStartedAt
                    val dur = if (started > 0L) (endedAt - started).coerceAtLeast(0L) else 0L
                    val ok = !t.lastFailed
                    val replyFull = t.lastReply
                    val summary = dev.jishu.agent.core.NotifyPolicy.oneLine(replyFull, 80)
                    runningJobs.remove(sid)
                    t.finishRound()
                    // 临时会话不进中枢「最近完成」，也不发回合完成通知（点通知也找不到会话）
                    if (!ephemeralTurn) runCatching {
                        // 最近完成（内存环形记录，上限 20）
                        recordFinish(
                            dev.jishu.agent.core.FinishSnap(
                                sid = sid,
                                title = titleOf(sid),
                                ok = ok,
                                at = endedAt,
                                summary = summary.ifBlank { if (ok) "已完成" else "出错了" },
                                pinned = isPinnedSession(sid),
                                durationMs = dur,
                            )
                        )
                        // 后台回合结束通知：≥10s 才推（出错不受时长限制）；前台不推
                        if (dev.jishu.agent.core.NotifyPolicy.shouldNotifyTurnDone(
                                dev.jishu.agent.core.CapsuleBus.isForeground(),
                                prefs.notifyDone,
                                dur,
                                failed = !ok,
                            )
                        ) {
                            dev.jishu.agent.core.AgentNotifier.notifyTurnDone(
                                ctx = ctx,
                                sid = sid,
                                sessionTitle = titleOf(sid),
                                ok = ok,
                                summary = summary,
                                startedAt = started,
                            )
                        }
                    }
                    // 自动朗读：整轮正常结束且仍停留在这个会话时，把最终回复交给 TTS
                    if (!ephemeralTurn && ok && sid == session.sessionId && prefs.voiceAutoSpeak && replyFull.isNotBlank()) {
                        stopSpeaking()
                        val plain = replyFull.trim()
                        val startedSpeak = ttsState.speak(plain) {
                            if (speakingText == plain) speakingText = ""
                        }
                        if (startedSpeak) speakingText = plain
                    }
                    // 自动返航兜底：整轮结束时人还留在工具带去的那个 App 里，回对话页。
                    // 只对「正看着的会话」做：后台会话的回合结束不该把用户从当前页面抢走。
                    if (sid == session.sessionId && leftThisTurn[sid] == true) {
                        returnToChat("turn end")
                    }
                    clearReturnState(sid)
                    if (runningJobs.isEmpty()) {
                        RunnerService.stop(ctx)
                        dev.jishu.agent.core.CapsuleBus.end()
                    }
                    // 一轮对话结束余额会变，顺手刷新（refreshBalance 内部有 30 秒节流）
                    runCatching { balanceState.refreshBalance() }
                    // 本会话用量：引擎在流式过程中已经累加进库，这里重读一次让副标题跟上。
                    // 不放在 finally 之外，是因为中断/报错结束时也必须更新——那同样花了 token。
                    runCatching {
                        if (sid == session.sessionId) refreshSessionUsage()
                    }
                    /*
                     * 自动起名：只在标题还是默认「新会话」时才写，写完立刻刷列表。
                     *
                     * 为什么放在回合结束而不是发送时：发送那一刻助手还什么都没答，
                     * 光凭用户一句话起名常常起偏（「帮我看下这个」这种开头毫无信息量）；
                     * 等这一轮跑完，用户问了什么、助手做了什么都在库里，模型才归纳得出主题。
                     *
                     * 为什么交给模型而不是截取第一句话：截取只是把提问原样搬过去，
                     * 「在吗」「这是什么错」「帮我看下这个」这类开头会得到毫无信息量的标题。
                     * 模型读完整轮之后才可能给出「修复构建脚本路径」这种真正的主题。
                     *
                     * 成本控制：素材封顶 2400 字、输出上限 12 字，且只在标题仍是默认值时发请求；
                     * 模型失败/断网时自动退回字符串规则，绝不让会话停在「新会话」。
                     */
                    if (!ephemeralTurn) runCatching { autoTitleFromFirstUser(sid) }
                    // 记忆宫殿·自动沉淀：与起名同一时机（库里已有完整一轮）。
                    // 临时会话跳过：离开即删后 ephemeralIds 已清掉，单靠内部判断会漏。
                    if (!ephemeralTurn) runCatching { autoExtractMemory(sid) }
                    // 消息数实时：助手回复落库后再刷一次，会话列表的条数才是最终值
                    refreshSessions()
                    // 多版位置：整轮结束才对一次（重答会产生新答案，版本条要变成「2 / 2」）。
                    // 放在这里而不是 AssistantDone：那个事件在主循环里每轮迭代都发一次，
                    // 一个几十轮的任务会白跑几十遍查询。
                    if (sid == session.sessionId) refreshVariantPos()
                    /*
                     * 回合正常结束后接力处理**本会话**的插话队列。
                     *
                     * 队列现在按会话分开（见 pendingBySession），所以这里只抽 sid 自己那条；
                     * drainPending(sid) 内部还会再校验一次「sid 是否仍是当前会话」——
                     * 用户可能已经切走了，那时不能把 A 的插话发进 B。
                     *
                     * 只在「这个 job 仍是当前回合」时才续跑——被新回合顶替的旧协程
                     * 不该抢着把队列再抽干一次，否则会出现同一条消息跑两遍。
                     *
                     * 放 finally 的最后、且用独立的 launch 起：drainPending 内部会调 launchTurn
                     * 新建一个 job，直接在 finally 里同步调用会把 runningJobs 的登记顺序搅乱。
                     */
                    if (pendingQueue(sid).isNotEmpty()) {
                        scope.launch { drainPending(sid) }
                    }
                }
            }
        }
        runningJobs[sid] = newJob
    }

    /**
     * 取一条排队消息接着跑。
     *
     * 防御点：
     *  1) 队列空直接返回，不影响正常路径；
     *  2) 用 runCatching 包住，续跑本身出错不能把 finally 之后的调用栈炸掉；
     *  3) 消息补成用户气泡，让用户看到「我刚发的话确实被处理了」，而不是凭空消失。
     */
    private fun drainPending(sid: Long) {
        /*
         * 不在「这个会话正被看着」的时候直接不动它。
         *
         * 用户可能已经切走了——这时把 A 的插话发出去，等于把 A 的内容塞进 B 的界面
         * （就是用户报的那个串台）。插话待在该会话自己的队列里，等切回来再发：
         * switchSession 的 reload 回调里有这个触发点。
         *
         * 早先这里写的是「先 poll 再放回队首」，那要重建整条链、还得多推一次总线，
         * 只为了绕开「先判断还是后判断」——把判断提到前面就没有这些事了。
         */
        if (sid != session.sessionId) return
        val next = pendingQueue(sid).poll() ?: return
        syncPendingUi(sid)
        // 双轨防重：这条已经从待发队列取出、要作为新回合发送了，
        // 必须同时把它从引擎的插话总线里摘掉。否则下一次轮次边界引擎又 poll 到它，
        // 同一句话会被发送两遍（一次当新回合、一次当插话注入）。
        dev.jishu.agent.core.PendingInjectBus.removeFirst(sid, next.text)
        runCatching {
            session.messages.add(
                UiMessage(
                    Role.USER,
                    next.text.ifBlank { "（见附图）" },
                    images = next.images,
                    files = next.files,
                )
            )
            resetStream()
            shell.notice = ""
            launchTurn(engine.run(session.sessionId, next.text, next.images, files = next.files))
        }.onFailure {
            // 续跑失败要把状态露出来，不能让用户以为消息还在跑
            shell.notice = "排队的消息启动失败：${it.message ?: it.javaClass.simpleName}"
        }
    }

    /**
     * 接着写：不新增用户消息，直接让模型沿着已有上下文再写一轮。
     *
     * 和「重答」的区别是保留已产出的内容；和「发一条『继续』」的区别是不往历史里多塞
     * 一条用户气泡——那样会把原始提问挤远，也污染检索与压缩的锚点。
     */
    fun continueWriting() {
        if (turn.busy) { shell.notice = "正在运行，先停止再继续"; return }
        if (!prefs.isConfigured()) { shell.notice = "请先在「设置」里填写模型"; return }
        if (session.messages.isEmpty()) { shell.notice = "还没有可续写的内容"; return }
        turn.turnLimitHit = false
        turn.lastTruncated = false
        turn.streamBroken = false
        resetStream()
        launchTurn(engine.resume(session.sessionId))
    }

    /**
     * 重答：把最后一次提问之后的回复全部回滚，用同一条提问重跑一轮。
     * 不改用户原话，也不会插入第二条用户气泡。
     */
    fun regenerate() {
        if (turn.busy) { shell.notice = "正在运行，先停止再重答"; return }
        if (!prefs.isConfigured()) { shell.notice = "请先在「设置」里填写模型"; return }
        // 引擎注入的「看图」消息（截图 / 生图产物）也是 USER 角色，
        // 直接取最后一条会把那句说明当成提问重答。必须用合并后的判定，
        // 只看 isScreenSnapshot 会漏掉生图产物那条。
        val idx = session.messages.indexOfLast {
            it.role == Role.USER && !dev.jishu.agent.core.isInjectedImageNote(it.text)
        }
        if (idx < 0) { shell.notice = "还没有可重答的提问"; return }
        val text = session.messages[idx].text
        val imgs = session.messages[idx].images
        val sid = session.sessionId
        // 提问消息的 DB 主键：备选版按它归档。
        // 不用「第几条提问」序号——删中间一条或裁剪老消息后序号会整体顶偏，版本会挂到别的轮次。
        // 界面里刚发出去那条气泡 dbId=0（只有 reload 从库里读才带主键），
        // 所以取不到时按序号回查一次。
        val dbId = session.messages[idx].dbId
        val ordinal = dev.jishu.agent.core.userOrdinalBefore(session.messages.map { it.role }, idx)
        // 旧答案先存成备选版：重答之后「上一版」还能回头看（借鉴 dsh-Go 的多版回答）。
        //
        // 本轮范围的终止条件必须是「遇到真正的用户提问」——截图/生图注入的消息也是
        // USER 角色，用 takeWhile { role != USER } 会在那一句上提前截断，
        // 一轮里带过截图或生图产物的回答，旧版就直接丢了（版本条也不出现）。
        val tail = session.messages.drop(idx + 1)
        val turnEnd = tail.indexOfFirst {
            it.role == Role.USER && !dev.jishu.agent.core.isInjectedImageNote(it.text)
        }.let { if (it < 0) tail.size else it }
        val oldAns = tail.subList(0, turnEnd)
            .lastOrNull { it.role == Role.ASSISTANT && it.text.isNotBlank() }
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    val userMsgId = if (dbId > 0) dbId else repo.userMessageIdAt(sid, ordinal)
                    // 找不到提问行就取消重答：下面要用 appendUser=false 续跑，
                    // 库里没有这句提问的话模型看到的上下文是断的，答出来的东西会挂错轮次。
                    // 旧实现这里走 deleteFromLastUserInput（连提问一起删）却仍然 appendUser=false，
                    // 等于把提问删了又不补回去 —— 语义是反的。
                    if (userMsgId <= 0) return@runCatching false
                    if (oldAns != null) {
                        repo.addAnswerVariant(
                            sid, userMsgId, oldAns.text, oldAns.reasoning, oldAns.model, oldAns.createdAt
                        )
                    }
                    // 只删答案、保留提问：模型上下文正好停在这句提问上，
                    // 所以下面重跑要 appendUser=false（提问已在库里，再 append 会重复一条）
                    repo.deleteAfterUserMsg(sid, userMsgId)
                    true
                }.getOrDefault(false)
            }
            if (!ok) { shell.notice = "找不到这条提问，重答已取消"; return@launch }
            reload(afterLoad = {
                resetStream()
                launchTurn(
                    engine.run(
                        sid, text.ifBlank { "继续" }, imgs, appendUser = false
                    )
                )
            })
        }
    }

    /**
     * 切换某条提问的回答版本（上一版 / 下一版）。
     *
     * @param userOrdinal 第几条用户提问（0 起）
     * @param delta -1 上一版 / +1 下一版
     */
    fun switchAnswerVariant(userOrdinal: Int, delta: Int) {
        if (turn.busy) { shell.notice = "运行中不能切版本，先停止"; return }
        val sid = session.sessionId
        if (sid <= 0 || userOrdinal < 0 || delta == 0) return
        // 定位这一轮：提问消息的 DB 主键（备选表按它存）+ 该轮结论消息的下标
        val msgs = session.messages
        var ord = -1
        var ansIdx = -1
        var userMsgId = 0L
        for ((i, m) in msgs.withIndex()) {
            if (m.role == Role.USER && !dev.jishu.agent.core.isInjectedImageNote(m.text)) {
                ord++
                if (ord == userOrdinal) userMsgId = m.dbId
            }
            if (ord == userOrdinal && m.role == Role.ASSISTANT && m.text.isNotBlank()) ansIdx = i
        }
        val ans = msgs.getOrNull(ansIdx) ?: run { shell.notice = "找不到这一轮的答案"; return }
        if (userMsgId <= 0L) { shell.notice = "这一轮还没落库，稍后再试"; return }
        scope.launch {
            val target = withContext(Dispatchers.IO) {
                runCatching {
                    repo.switchVariant(
                        sid, userMsgId, ans.dbId,
                        ans.text, ans.reasoning, ans.model, ans.createdAt, delta,
                    )
                }.getOrNull()
            }
            if (target == null) { shell.notice = "已经到头了"; return@launch }
            // 只替换这一条，不整段 reload（省一次全量读库）
            val i = session.messages.indexOfFirst { it.key == ans.key }
            if (i >= 0) {
                session.messages[i] = ans.copy(
                    text = target.content, reasoning = target.reasoning,
                    model = target.model, createdAt = target.createdAt,
                )
            }
            refreshVariantPos()
            shell.notice = "已切换回答版本"
        }
    }

    /**
     * 重算当前会话的多版位置（切版本 / 删消息后调用）。
     *
     * 先在库里查一遍有没有备选版：没有就一条轻查询直接返回，不读整段历史。
     * 有的话才 loadMessages（约几十 KB）来折算序号——这种情况本身很罕见。
     */
    private fun refreshVariantPos() {
        val sid = session.sessionId
        if (sid <= 0) { session.updateVariantPos(emptyMap()); return }
        scope.launch {
            val map = withContext(Dispatchers.IO) {
                runCatching {
                    val varTimes = repo.variantTimes(sid)
                    if (varTimes.isEmpty()) return@runCatching emptyMap<Int, Pair<Int, Int>>()
                    val raw = repo.loadMessages(sid)
                    dev.jishu.agent.core.AnswerVariants.positionsByOrdinal(raw, varTimes)
                }.getOrDefault(emptyMap())
            }
            if (sid == session.sessionId) session.updateVariantPos(map)
        }
    }

    /**
     * 轻量提示：后台操作的结果要让用户看见。
     *
     * 以前压缩结果写进 shell.notice，但全项目没有任何地方渲染 notice（只赋值不展示），
     * 用户点了压缩完全看不到反馈，误以为没压。这里直接用 Toast 弹出来。
     * 调用点都在主线程（Compose 点击回调 / scope=Dispatchers.Main 的协程 IO 之后自动回主线程），
     * 无需再切线程。
     */
    private fun toast(msg: String) {
        android.widget.Toast.makeText(ctx, msg, android.widget.Toast.LENGTH_LONG).show()
    }

    /** 一键压缩当前会话上下文：把早期消息折成摘要，立刻省下 token */
    fun compressNow() {
        if (turn.busy) { toast("运行中不能压缩上下文，先停止或等这一轮结束"); return }
        if (turn.compacting) return
        turn.compacting = true
        toast("正在压缩上下文…")
        val target = session.sessionId
        scope.launch {
            // 读全量消息 + 拼摘要 + 删旧写新，几百条时在主线做会明显卡顿，统一挪到 IO
            val res = withContext(Dispatchers.IO) { runCatching { engine.compactNow(target) } }
            turn.compacting = false
            val removed = res.getOrNull()
            if (removed == null) {
                toast("压缩失败，原消息已保留")
                return@launch
            }
            if (removed == COMPACT_TOO_FEW) {
                toast("消息还不多，暂时不用压缩")
                return@launch
            }
            if (removed == COMPACT_NO_SAFE_CUT) {
                // 「消息不多」是另一回事：这里是真的压不动，不能说成没什么可压
                toast("这段历史找不到可安全切分的位置（需要一轮问答整体落在早期区间），本次未改动")
                return@launch
            }
            // 压缩期间用户可能已经切走会话，只有还在同一条会话上才刷新界面
            if (target == session.sessionId) reload()
            // 措辞刻意强调「原文还在」：压缩现在只影响模型看到多少，库里一条没删。
            // 旧版本这里写的是「原文折成摘要」，读起来像原文已经没了。
            toast(if (removed > 0) "已压缩：模型侧减少 $removed 条，原文仍完整保留，可在上方摘要卡查看"
            else "这次没有需要压缩的内容")
        }
    }

    /** 单步模式：继续下一轮 */
    fun continueStep() {
        turn.stepPaused = false
        engine.continueStep(true)
    }

    /** 收到审批请求：显示弹窗并开始倒计时；超时按拒绝处理，避免任务永久挂起。 */
    private fun showApproval(req: ApprovalRequest) {
        // 倒计时 Job 与字段一起交给 ApprovalState 管理；超时后的业务动作留在这里。
        approvalState.show(req, APPROVAL_TIMEOUT_SEC) { expired ->
            engine.resolveApproval(expired.token, ApprovalDecision.DENY)
            shell.notice = "审批超时，已自动拒绝「" + expired.toolName + "」"
            dev.jishu.agent.core.AgentNotifier.cancelApproval(ctx, expired.token)
        }
        // 后台通知：仅「通知优先」开启且确实不在前台时推（前台有根级弹窗，不重复打扰）
        val sid = if (req.sessionId > 0L) req.sessionId else session.sessionId
        // 临时会话不推通知：审批参数会留在通知栏，且点通知无法回到已删除的会话
        if (!isEphemeralId(sid) && prefs.notifyFirst && dev.jishu.agent.core.NotifyPolicy.shouldNotify(
                dev.jishu.agent.core.CapsuleBus.isForeground(), prefs.notifyNeedsYou)) {
            dev.jishu.agent.core.AgentNotifier.notifyApproval(
                ctx = ctx,
                token = req.token,
                toolLabel = toolLabel(req.toolName),
                risk = req.risk,
                argsPreview = req.argsPreview,
                sessionId = sid,
                sessionTitle = titleOf(sid),
                remainSec = APPROVAL_TIMEOUT_SEC,
            )
        }
    }

    /** 关闭弹窗并停掉倒计时（只清当前会话的；其它会话的审批别动）。 */
    private fun clearApproval() {
        val sid = session.sessionId
        approvalState.pending().forEach { s ->
            if (s.sessionId == sid || s.sessionId == 0L) {
                dev.jishu.agent.core.AgentNotifier.cancelApproval(ctx, s.token)
            }
        }
        approvalState.clearForSession(sid)
    }

    fun answerApproval(decision: ApprovalDecision, token: Long? = null) {
        val a = (if (token != null) approvalState.take(token) else approvalState.take()) ?: return
        dev.jishu.agent.core.AgentNotifier.cancelApproval(ctx, a.token)
        engine.resolveApproval(a.token, decision)
        if (decision == ApprovalDecision.ALLOW_ALWAYS) {
            val p = a.cmdPrefix?.takeIf { it.isNotBlank() }
            val exact = a.cmdExact?.takeIf { it.isNotBlank() }
            shell.notice = when {
                p != null -> "已永久允许命令「$p」（${a.risk}）；可在设置里清除"
                // 逐字授权：说清它只认这一条原文，改一个字就会重新问
                exact != null -> "已永久允许这条命令（逐字相同才自动通过，${a.risk}）；可在设置里清除"
                // 引擎侧不会给高危 shell 落工具级白名单（见 ApprovalPolicy.allowToolLevelGrant）
                !dev.jishu.agent.core.ApprovalPolicy.allowToolLevelGrant(a.toolName, a.risk) ->
                    "这条命令没有可授权的粒度，只放行这一次（${a.risk}）"
                else -> "已永久允许「${a.toolName}」（${a.risk}）；可在设置里清除"
            }
        }
    }

    /**
     * 从第 index 条消息处分叉出新会话（借鉴 Eta 的会话分支）。
     *
     * 与 [recallUser] 的区别：那个是「删掉这段重来」（原会话被破坏），
     * 这个是「另起一条路」（原会话完整保留）。用户想比较两种问法时只能靠后者。
     *
     * 分叉点语义：新会话包含「这条消息之前的一切 + 这条用户提问本身」，
     * 不带它的回答——所以切过去之后可以直接改问法重发。
     */
    fun forkFromMessage(index: Int) {
        if (turn.busy) { shell.notice = "运行中不能分叉，请先停止"; return }
        val msgs = session.messages
        val m = msgs.getOrNull(index) ?: return
        val sid = session.sessionId
        if (sid <= 0L) return
        // 分叉点按「第几条用户消息」定位：界面下标会随本地提示行/占位漂移，不能直接用
        val ordinal = if (m.role == Role.USER) {
            dev.jishu.agent.core.userOrdinalBefore(msgs.map { it.role }, index)
        } else {
            // 在助手消息上点分支：从它那一轮的用户提问处分叉
            dev.jishu.agent.core.userOrdinalBefore(msgs.map { it.role }, index) - 1
        }.coerceAtLeast(-1)
        scope.launch {
            val newId = withContext(Dispatchers.IO) {
                runCatching { repo.forkSession(sid, ordinal, includeAnchor = true) }.getOrDefault(-1L)
            }
            if (newId <= 0L) {
                shell.notice = "分叉失败：没找到分叉点"
                return@launch
            }
            refreshSessions()
            switchSession(newId)
            shell.notice = "已分叉为新会话（原会话完整保留）"
        }
    }

    /**
     * 重新编辑：撤回 index 这条用户消息及其之后的所有内容（没回复、出错、
     * 或只是想改措辞时都能用），文本送回输入框，改完直接重发。
     *
     * 与 [regenerate] 的差别（两个入口看着像同一件事，行为必须说清）：
     *  - **重答**：同一条提问换个回答，旧版存进备选表，可切回来（「‹ 1/2 ›」）。
     *  - **重新编辑**：改的是提问本身，整轮含提问一起删掉重发 —— **旧回答不保留**。
     *
     * 为什么不保留：改完措辞就是另一条提问了，把「另一个问题的答案」挂在它下面当备选版
     * 会误导（模型上下文也会对不上）。要留旧版请用「重答」。
     */
    fun recallUser(index: Int) {
        if (turn.busy) { shell.notice = "运行中不能重新编辑，请先停止"; return }
        val m = session.messages.getOrNull(index) ?: return
        if (m.role != Role.USER) return
        // 尾部逐条删除，直到这条之前为止
        while (session.messages.size > index) session.messages.removeAt(session.messages.size - 1)
        resetStream(); turn.runningTool = ""; turn.runningToolArgs = ""; turn.runningToolCount = 0; clearApproval()
        // 按「第几条用户消息」定位 DB 锚点：界面允许改任意一条历史提问，
        // 只删最后一条会在重发后留下重复的旧问答
        val ordinal = dev.jishu.agent.core.userOrdinalBefore(session.messages.map { it.role }, index)
        shell.rollingBack = true
        scope.launch {
            // 删除失败也必须解锁，否则发送会被永久挡住
            runCatching { withContext(Dispatchers.IO) { repo.deleteFromUserAt(session.sessionId, ordinal) } }
            shell.rollingBack = false
            composer.draftRequest = m.text
            // 文案点明「旧回答不保留」：这一轮连提问一起删掉了，想留旧版得用「重答」
            shell.notice = "已撤回，可改完重发（旧回答不保留；想留旧版请用「重答」）"
        }
    }

    /**
     * 删除单条消息（气泡下「删除」）：内存先移除让界面立即生效，再按主键删 DB 对应行。
     *
     * 定位用消息自带的 dbId 而不是界面下标：下标会随本地提示行、流式占位、出错行漂移，
     * 一旦库与界面的口径对不上，就会变成「删这条、删掉的是隔壁那条」。
     * dbId=0 的是从未落库的本地行（提示/占位），只从内存移除即可。
     */
    fun deleteMessage(index: Int) {
        if (turn.busy) { shell.notice = "正在运行，先停止再删除"; return }
        val m = session.messages.getOrNull(index) ?: return
        val id = m.dbId
        session.messages.removeAt(index)
        resetStream(); turn.runningTool = ""; turn.runningToolArgs = ""; turn.runningToolCount = 0; clearApproval()
        // 删的是提问或答案时，这一轮的「1/2 版本条」必须跟着消掉。
        // 只在库里删完（或本来就没落库）之后算一次就够——早先这里前后各算一次，
        // 前面那次库还没删、算是白算。
        if (id <= 0) { refreshVariantPos(); shell.notice = "已删除"; return }
        scope.launch {
            val r = runCatching { withContext(Dispatchers.IO) { repo.deleteMessageById(session.sessionId, id) } }
            shell.notice = if (r.isFailure) "删除失败：${r.exceptionOrNull()?.message ?: "未知错误"}" else "已删除"
            // 库里删完（连带清掉了该提问的备选版）才算，位置与库一致
            refreshVariantPos()
        }
    }

    fun rewind() {
        if (turn.busy) { shell.notice = "运行中不能回滚"; return }
        scope.launch {
            val report = withContext(Dispatchers.IO) { runtime().rewindLastBatch() }
            shell.notice = report.trim().ifBlank { "无可回滚改动" }
        }
    }

    fun testConnection(onResult: (String) -> Unit) {
        scope.launch {
            val r = withContext(Dispatchers.IO) { dev.jishu.agent.llm.OpenAiClient(prefs).testConnection() }
            onResult(r)
        }
    }

    fun dispose() {
        runCatching { stopSpeaking() }
        runCatching { ttsState.shutdown() }
        job?.cancel()
        scope.cancel()
    }

    /**
     * 工具名的中文短标签：悬浮胶囊和通知上要写「机枢·生图」这种人话，
     * 直接漏 `image_gen` 出来用户看不懂。
     */
    private fun toolLabel(name: String): String = when (name) {
        "sh", "bash" -> "跑命令"
        "read", "write", "edit", "ls", "glob", "grep", "read_multiple_files" -> "读写文件"
        "ui_dump", "ui_action", "ui_find", "screenshot", "ui_status" -> "操作界面"
        "web_fetch", "http_request", "web_search" -> "上网"
        "image_gen" -> "生图"
        "video_gen" -> "生视频"
        "build_apk" -> "编译"
        "delegate_task", "dispatch_team" -> "派专家"
        "task", "note" -> "记进度"
        else -> name.substringBefore('_').ifBlank { name }
    }

    // ---------- 技能种子 ----------

    private fun seedSkillsIfEmpty() {
        val dir = File(ctx.filesDir, "skills")
        dir.mkdirs()
        // 种子只播一次：用户把内置技能删干净后重启，不该又被塞回来
        val marker = File(ctx.filesDir, ".skills_seeded")
        if (marker.exists()) return
        if (dir.listFiles()?.isNotEmpty() == true) {
            marker.createNewFile()
            return
        }
        val seed = File(dir, "wechat-send")
        seed.mkdirs()
        File(seed, "SKILL.md").writeText(
            """# 微信发消息

## 用途
在微信里给指定联系人发送一条消息。

## 步骤
1. `sh` 执行 `am start -n com.tencent.mm/.ui.LauncherUI`（或 `ui_action` open_app com.tencent.mm）。
2. 等待 2 秒（`sh`: `sleep 2`），然后 `ui_dump` 看屏幕。
3. 点「通讯录」：`ui_action` click_text 通讯录。
4. 滚动查找联系人：`ui_dump`，若未出现则 `ui_action` swipe(x=540,y=1600,x2=540,y2=800) 后重试。
5. 点联系人 → 点「发消息」→ `ui_action` input(text="要发的内容")。
6. 点「发送」，再 `ui_dump` 确认消息气泡出现。

## 注意
- 发送属于不可撤销动作，执行前必须先向用户确认内容。
- 微信版本差异大，控件文本可能是「发消息」或「聊天」，找不到就 dump 后按实际文本点。
"""
        )
        val seed2 = File(dir, "device-diagnose")
        seed2.mkdirs()
        File(seed2, "SKILL.md").writeText(
            """# 手机体检

## 用途
快速诊断设备状态：内存、存储、电量、温度、当前前台应用。

## 步骤
按顺序用 `sh`（root=true）执行：
1. `cat /proc/meminfo | head -5`  —— 内存
2. `df -h /data /storage/emulated` —— 存储
3. `dumpsys battery | grep -E "level|temperature|status"` —— 电量与温度
4. `dumpsys activity activities | grep mResumedActivity` —— 前台应用
5. `top -b -n 1 -o %CPU | head -12` —— 最吃 CPU 的进程

## 输出
用表格总结，标出异常项（如可用内存 < 500MB、温度 > 45℃、存储 > 90%）。
"""
        )
        marker.createNewFile()
    }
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
