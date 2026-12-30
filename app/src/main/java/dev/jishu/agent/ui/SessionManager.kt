package dev.jishu.agent.ui

import android.content.Context
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.jishu.agent.agent.AgentEngine
import dev.jishu.agent.core.MemoryStore
import dev.jishu.agent.core.Prefs
import dev.jishu.agent.core.Role
import dev.jishu.agent.runtime.RunnerService
import dev.jishu.agent.store.SessionMeta
import dev.jishu.agent.store.SessionRepo
import dev.jishu.agent.store.SessionUsage
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 会话管理领域（AppState 拆分第二轮第 11 步）。
 *
 * 命名破例说明：不叫 SessionState——那个已是「当前会话内容」字段层（消息/水位/任务），
 * 本类是「会话的生老病死」逻辑层（新建/切换/临时会话/列表缓存/自动标题/记忆沉淀/
 * 绑定角色/导出/删除），两者分开才不会再长成一个上帝对象。
 *
 * 逻辑原样自 AppState 搬入；跨域依赖（回合表、待发队列、模型档案、Git、Toast 等）
 * 以构造注入 lambda 延迟求值桥接，AppState 留同名转发，调用点零改动。
 * 构造位置在原 sessionMetas 声明处，字段初值均为平凡值，不改变初始化语义。
 */
class SessionManager(
    private val ctx: Context,
    private val prefs: Prefs,
    private val repo: SessionRepo,
    private val scope: CoroutineScope,
    private val session: SessionState,
    private val shell: UiShellState,
    private val chars: CharacterState,
    private val engine: AgentEngine,
    private val memory: MemoryStore,
    private val chatList: LazyListState,
    private val stopSpeaking: () -> Unit,
    private val setSessionModelId: (String) -> Unit,
    private val setSessionUsage: (SessionUsage) -> Unit,
    private val refreshSessionModel: () -> Unit,
    private val refreshSessionUsage: () -> Unit,
    private val prepareBranchWorkspace: (Long) -> Unit,
    private val refreshGitStatus: () -> Unit,
    private val cleanupSessionGit: (Long) -> Unit,
    private val turnBusyProvider: () -> Boolean,
    private val toast: (String) -> Unit,
    private val runningJobProvider: (Long) -> Job?,
    private val removeRunningJob: (Long) -> Unit,
    private val runningJobsEmpty: () -> Boolean,
    private val finishTurnRound: (Long) -> Unit,
    private val clearPendingFor: (Long) -> Unit,
    private val removeRecentFinishes: (Long) -> Unit,
    private val pendingNotEmpty: (Long) -> Boolean,
    private val drainPending: (Long) -> Unit,
) {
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

    /** 本进程创建过的临时会话 id。临时会话不进列表，用内存集合判断最直接。 */
    private val ephemeralIds: MutableSet<Long> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** 当前打开的会话是否临时会话（Header 副标题显示「临时 · 不保存」） */
    var currentEphemeral by mutableStateOf(false)
        private set

    fun isEphemeralId(sid: Long): Boolean = sid > 0L && ephemeralIds.contains(sid)

    /** 新建临时对话：不进历史、不写记忆、不建 git 分支，离开即删。 */
    fun newEphemeralSession(): Unit = createAndOpenSession(ephemeral = true)

    /**
     * 离开临时会话：取消它的回合、清待发队列、删库并提示。
     * 调用方必须在 session.open(新会话) 之前调用。
     */
    fun leaveEphemeralIfNeeded(leaving: Long) {
        if (leaving <= 0L) return
        if (!ephemeralIds.contains(leaving) && !(leaving == session.sessionId && currentEphemeral)) return
        val jb = runningJobProvider(leaving)
        if (jb?.isActive == true) {
            // 运行中：只取消，保留 runningJobs 登记，交给 launchTurn 的 finally 收尾。
            // 这里若先 remove，finally 的 runningJobs[sid] === self 身份检查会失败，
            // 跳过 RunnerService.stop / CapsuleBus.end / clearReturnState，服务与胶囊一直挂着。
            jb.cancel()
        } else {
            removeRunningJob(leaving)
            runCatching { finishTurnRound(leaving) }
            if (runningJobsEmpty()) {
                RunnerService.stop(ctx)
                dev.jishu.agent.core.CapsuleBus.end()
            }
        }
        clearPendingFor(leaving)
        runCatching { prefs.forgetScrollPos(leaving) }
        runCatching { dev.jishu.agent.tools.FileStamps.clearSession(leaving) }
        removeRecentFinishes(leaving)
        runCatching { repo.deleteSession(leaving) }
        ephemeralIds.remove(leaving)
        if (leaving == session.sessionId) currentEphemeral = false
        shell.notice = "临时对话已删除"
    }

    fun newSession(): Unit = createAndOpenSession(ephemeral = false)

    /** 新建普通/临时会话的共用实现。临时会话不进历史、不建 git 分支、离开即删。 */
    fun createAndOpenSession(ephemeral: Boolean) {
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
        setSessionModelId(binds.modelProfile)
        // 新会话用量必为 0，但必须显式重置：否则会残留上一个会话的 token 数字
        setSessionUsage(SessionUsage())
        syncSessionCharacterName()
        session.replaceMessages(emptyList())
        // 新会话确实是空的，该显示空会话引导。若沿用上一次的 loading=true，
        // 界面会停在「既没消息也不显示引导」的空白状态。
        session.updateLoading(false)
        session.reloadTasks()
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
        setSessionModelId(binds.modelProfile)
        // 切会话必须立刻换成目标会话的用量：留着旧值会让副标题短暂显示别的会话的数字
        refreshSessionUsage()
        syncSessionCharacterName()
        // 会话级放行按会话分桶（见 AgentEngine.allowedBySession）：切会话**不再清**。
        // 旧版是全局一份、切走就清，并行时 A 点了「本会话允许」切到 B 就被抹掉；
        // 而分桶之后 A 的放行只对 A 生效，B 本来也拿不到，不需要清。
        // 先清空再异步加载。reload() 内部的清空发生在查库返回之后，
        // 不在这里补一刀，旧会话的消息会一直挂在屏幕上，等新会话加载完才被替换——看起来像内容串台。
        session.replaceMessages(emptyList())
        session.updateLoading(true)
        /*
         * 加载完成后：若这个会话还有排队的插话、而且它没在跑，就接着把那条发出去。
         *
         * 这条路径补的是 drainPending 留下的那个口子：用户在 A 排队了插话，
         * A 的回合结束时用户已经切到 B，drainPending 按 sid 校验后直接返回，
         * 那条就一直躺在 A 的队列里。切回 A 时在这里把它接上。
         */
        session.reload(afterLoad = {
            val cur = session.sessionId
            if (cur == id && runningJobProvider(cur)?.isActive != true && pendingNotEmpty(cur)) {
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
        session.updateLoading(true)
        session.reload()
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
    fun autoTitleFromFirstUser(sid: Long) {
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
    fun autoExtractMemory(sid: Long) {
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
    fun syncSessionCharacterName() {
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
        if (archived && runningJobProvider(id)?.isActive == true) {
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

    fun removeSession(id: Long) {
        if (turnBusyProvider()) { shell.notice = "运行中不能删除会话"; return }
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
}
