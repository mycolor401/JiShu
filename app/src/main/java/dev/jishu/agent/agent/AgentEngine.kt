package dev.jishu.agent.agent

import android.os.Build
import android.util.Log
import dev.jishu.agent.core.AgentEvent
import dev.jishu.agent.core.ApprovalPolicy
import dev.jishu.agent.core.ApprovalDecision
import dev.jishu.agent.core.ApprovalRequest
import dev.jishu.agent.core.Supervisor
import dev.jishu.agent.core.ExpertJudge
import dev.jishu.agent.core.ChatMessage
import dev.jishu.agent.core.DiffUtil
import dev.jishu.agent.core.EngineLog
import dev.jishu.agent.core.MemoryStore
import dev.jishu.agent.core.ModelProfile
import dev.jishu.agent.core.Prefs
import dev.jishu.agent.core.PromptAssets
import dev.jishu.agent.core.Risk
import dev.jishu.agent.core.Role
import dev.jishu.agent.core.safe
import dev.jishu.agent.core.safeOrNull
import dev.jishu.agent.core.compactCutIndex
import dev.jishu.agent.core.effectiveCompactThreshold
import dev.jishu.agent.core.historyChars
import dev.jishu.agent.core.isDigestHeadMessage
import dev.jishu.agent.core.MIN_COMPACT_TARGET_CHARS
import dev.jishu.agent.core.planCompact
import dev.jishu.agent.core.estimateHistoryTokens
import dev.jishu.agent.core.estimateTokens
import dev.jishu.agent.core.ToolResult
import dev.jishu.agent.gui.A11yService
import dev.jishu.agent.llm.OpenAiClient
import dev.jishu.agent.llm.StreamEvent
import dev.jishu.agent.runtime.AndroidToolRuntime
import dev.jishu.agent.store.SessionRepo
import dev.jishu.agent.tools.Skills
import dev.jishu.agent.core.Usage
import dev.jishu.agent.core.ToolSpec
import dev.jishu.agent.tools.ToolRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference

// systemPrompt 各层资产读取失败时的兜底文案（与 assets/prompts 默认内容一致）
private val FALLBACK_IDENTITY = "你是「机枢」（JiShu），一个运行在 Android 手机本地的端侧智能体。你不是聊天助手，你是操作这台手机的系统级代理。"
private val FALLBACK_ENV_HEADER = "# 运行环境（真实事实，不要臆测）\n- 当前时间与无障碍开关状态：见每轮请求末尾的「运行时事实」提示（不要臆测时间）"
private val FALLBACK_TOOLS = """# 工具选择
1. 想知道屏幕上有什么 → 先 ui_dump 不要猜；读不到（自绘界面/游戏/视频/图片）再 screenshot。
2. 能用专用工具就别用 sh 硬拼：抓接口 http_request、批量读 read_multiple_files、找控件 ui_find、自己写/改文件用 write/edit 而非 echo 重定向。
3. 有匹配的技能 → 先 skill_read 读操作手册，照着做。
4. 每个工具的具体用法与限制写在它的 description 里，调用前先读，不要凭印象猜参数。
5. 排查/调查类任务（某功能是否存在、怎么实现、为何报错、代码/文件在哪）：第一轮就并行发起多个只读检索——grep 搜定义与引用、read_multiple_files 一次读多个候选文件、ls/sh 看目录结构，一次性把材料拿全；严禁逐个文件串行摸索、严禁用连续多轮去试同一目录。同一轮里能合并的只读操作全部拆成多个 tool_calls 一次性发出（引擎对只读工具自动并行，仅写操作才串行）。"""
private val FALLBACK_TASK = """# 任务管理（用户能看到进度）
- 需要 3 个以上动作才算完成时，先 task_plan 列步骤再动手；一步能答完的事不要建任务。
- 每完成一步立刻 task_update；某步失败标 failed 并说明卡点，不要假装完成。
- 全部步骤结束后，最终回复用一句话总结结果，不要重复贴步骤清单。
- 步骤写法、状态取值、超时核对等细节见工具 description。"""
private val FALLBACK_DISCIPLINE = """# 纪律
- 每次工具调用后先看结果，失败就看 stderr 并换策略；同一个失败原因最多换 2 种策略，连续 2 次仍失败就停下当前思路，向用户说明卡点（缺什么、试过什么、建议怎么走），不要无限重试把轮次耗光。
- 破坏性操作（删文件、卸载应用、改系统设置、发消息/转账）执行前，用一句话说明你要做什么、为什么。
- 不确定就说不确定。绝不编造命令输出。
- 完成用户目标后停下，用简短中文汇报：做了什么、结果如何、有什么风险或后续。"""
private val FALLBACK_WORKFLOW = """# 工作流程（每轮都按这个顺序，别跳步）
1. 先分析：读用户这句话到底要什么，有没有附图/附件、隐含前提、歧义。先想清楚再动手，别急着调工具。
2. 再思考：基于分析出方案——需要哪些信息、分几步、用哪些工具、风险在哪。信息不全就先检索补齐，别边猜边试。
3. 后行动：方案清楚了再调工具。能并行的只读检索一次性全发，写操作确认无误再执行。
分析不清时先问用户或先检索，不要凭空假设直接干。"""
private val FALLBACK_STYLE = "# 输出风格\n中文，简洁，多用短句和列表。不要复述工具输出全文，只提炼结论。"
private val FALLBACK_SKILLS_MCP = """# 可用技能（用 skill_read 读全文）
# MCP 远端工具
名称以 mcp_ 开头的是用户接入的 MCP 服务器提供的工具，用法与本地工具完全一致，直接调用即可。"""
private val FALLBACK_DELEGATION = """# 可委派的专业角色(专家)
当前开启了自动委派。遇到需要特定专业能力，或可拆分/并行的子任务时，用 delegate_task 工具派发给可用角色执行，回收其结论后汇总给用户。
规则：子任务描述必须自包含(背景/目标/约束/期望产出)，专家看不到当前对话，别委派一句话能答完的小事；需要多个专业视角时可分别委派再综合。"""
private val FALLBACK_USER_EXTRAS = "# 用户附加要求"

class AgentEngine(
    private val ctx: android.content.Context,
    private val prefs: Prefs,
    private val repo: SessionRepo,
    private val registry: ToolRegistry,
    private val filesDir: File,
    private val cacheDir: File,
    private val memory: MemoryStore,
) {
    private val client = OpenAiClient(prefs)

    /**
     * 系统提示词缓存。
     *
     * 为什么需要：systemPrompt() 在一次迭代里被调用 6 次（建消息、算 token×3、日志、专家判断），
     * 每次都要读 9 个 assets 文件 + 解析 memory.json 全量 JSON + 翻技能目录 + 拼角色表。
     * 一轮 8 次迭代的对话里，这段固定前缀会被重算 48 次。
     *
     * 失效策略：promptEpoch 是「提示词依赖的东西变了吗」的版本号。切角色、改设置、
     * 记忆写入、技能增删时 +1，缓存随之失效；同一轮内多次调用直接命中。
     * 不用 by lazy 是因为它不是一次性初始化——角色和设置随时能变。
     */
    private val promptEpoch = java.util.concurrent.atomic.AtomicLong(0)
    private val promptCache = java.util.concurrent.atomic.AtomicReference<Pair<Long, String>?>(null)

    /** 让系统提示词缓存失效。角色/设置/记忆/技能变化后调用。 */
    fun invalidatePromptCache() {
        promptEpoch.incrementAndGet()
        promptCache.set(null)
    }

    /**
     * 当前会话绑定的角色 id（模块四·角色独立对话，像 Eta）。
     * AppState 切会话/新建角色会话时设置；空则回退到全局 prefs.activeCharacterId（旧行为兼容）。
     *
     * setter 里清缓存：same 会话内换角色必须重拼提示词，否则模型还按上一个角色说话。
     */
    var currentCharacterId: String = ""
        set(value) {
            if (field != value) {
                field = value
                invalidatePromptCache()
            }
        }

    /**
     * 多 Agent 团队·子执行 Agent 的任务书（非空即团队模式）。
     * 拼在系统提示末尾，告诉子 Agent：你是谁、在哪个分支/工作目录干活、只干这一件事、
     * 禁止再派遣别人。主对话引擎保持空。
     */
    var teamTaskBrief: String = ""
        set(value) {
            if (field != value) {
                field = value
                invalidatePromptCache()
            }
        }

    /** 多 Agent 团队·子执行 Agent 禁用的工具（防递归：子 Agent 不许再派遣团队/委派角色）。 */
    var bannedTools: Set<String> = emptySet()
        set(value) {
            if (field != value) {
                field = value
                invalidatePromptCache()
            }
        }

    /** 专家防递归标记：runSubAgent 期间为 true，delegate_task 据此拒绝再委派 */
    private val inSubAgent = java.util.concurrent.atomic.AtomicInteger(0)
    private val subAgentMutex = kotlinx.coroutines.sync.Mutex()
    fun isInSubAgent(): Boolean = inSubAgent.get() > 0

    /**
     * 专家执行：把 task 派给 roleId 角色跑一个受限循环，回收最终结论。
     * 复用 run(临时 session + 角色模式)，并：
     *  - 禁递归：执行期间 inSubAgent=true，子 Agent 再调 delegate_task 会被拒；
     *  - 限时兜底：整体 withTimeout，避免子任务跑飞；
     *  - currentCharacterId 临时切到 roleId(角色模式)，结束恢复。
     */
    suspend fun runSubAgent(roleId: String, task: String, timeoutMs: Long = 300_000L): String =
        subAgentMutex.withLock {
            val prevChar = currentCharacterId
            val session = repo.createSession(title = "委派·$roleId", characterId = roleId)
            inSubAgent.incrementAndGet()
            currentCharacterId = roleId
            try {
                val sb = StringBuilder()
                kotlinx.coroutines.withTimeout(timeoutMs) {
                    run(session, task, appendUser = true).collect { ev ->
                        when (ev) {
                            is AgentEvent.AssistantDone -> { sb.clear(); sb.append(ev.message.content) }
                            is AgentEvent.Error -> sb.append("\n[子任务出错] ${ev.message}")
                            else -> {}
                        }
                    }
                }
                sb.toString().trim().ifBlank { "(子角色未产出结论)" }
            } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                "(子角色执行超时，已中断)"
            } finally {
                inSubAgent.decrementAndGet()
                currentCharacterId = prevChar
                safe("subagent.tmpSession.delete", Unit) { repo.deleteSession(session) }
            }
        }

    private val pending = ConcurrentHashMap<Long, CompletableDeferred<ApprovalDecision>>()

    /** 单步模式的暂停闸门： 表示没在暂停状态。 */
    private val stepGate = AtomicReference<CompletableDeferred<Boolean>?>()

    /** UI 点「继续」/「停止」时放行单步暂停。go=false 表示不再继续。 */
    fun continueStep(go: Boolean = true) {
        stepGate.getAndSet(null)?.complete(go)
    }

    /** 审批等待上限，与 UI 倒计时互补的硬兜底。 */
    private val APPROVAL_TIMEOUT_MS = 600_000L

    /** 第三层监督暂停的审批请求标记：UI 据此把审批弹窗切换成「继续跑/停止」语义。 */
    private val SUPERVISE_PAUSE = "__supervise_pause__"
    private val sessionAllowed = ConcurrentHashMap<String, Boolean>()
    private var tokenSeq = 0L

    /** UI 侧回填审批结果 */
    fun resolveApproval(token: Long, decision: ApprovalDecision) {
        pending[token]?.complete(decision)
    }

    private fun runtimeFor(sessionId: Long) =
        AndroidToolRuntime(filesDir, cacheDir, sessionId, ctx, prefs, repo)

    fun systemPrompt(): String {
        val epoch = promptEpoch.get()
        promptCache.get()?.let { (cachedEpoch, text) -> if (cachedEpoch == epoch) return text }
        val built = buildSystemPrompt()
        promptCache.set(epoch to built)
        return built
    }

    private fun buildSystemPrompt(): String {
        val sb = StringBuilder()
        val roleBlock = activeCharacterBlock(prefs)
        val roleMode = currentCharacterId.isNotBlank() && roleBlock.isNotBlank()
        // 身份层（资产可编辑；角色卡内容动态拼在其后）
        sb.append(PromptAssets.layer(ctx, "00-identity") ?: FALLBACK_IDENTITY)
        if (roleMode) {
            sb.append("\n\n").append(roleBlock)
            sb.append("\n\n【角色模式·最高优先级】你就是上面的角色，始终以该角色的身份、性格、说话方式回应，禁止自称「机枢」或 AI 助手，禁止跳出角色。你运行在 Android 手机本地，可调用下面的工具能力帮用户完成任务。")
        }
        // 运行环境层 + 动态设备数据
        sb.appendLayer(ctx, "10-environment", FALLBACK_ENV_HEADER)
        sb.append("- 设备：${Build.MANUFACTURER} ${Build.MODEL}，Android ${Build.VERSION.RELEASE}（API ${Build.VERSION.SDK_INT}），${Build.SUPPORTED_ABIS.firstOrNull() ?: "arm64-v8a"}\n")
        sb.append("- 工作目录（App 私有）：${filesDir.absolutePath}\n")
        sb.append("- root：通过 sh 工具传 root=true 可尝试提权（su）")
        // 静态规则层
        sb.appendLayer(ctx, "20-tool-selection", FALLBACK_TOOLS)
        sb.appendLayer(ctx, "30-task-management", FALLBACK_TASK)
        sb.appendLayer(ctx, "40-discipline", FALLBACK_DISCIPLINE)
        sb.appendLayer(ctx, "50-workflow", FALLBACK_WORKFLOW)
        sb.appendLayer(ctx, "60-output-style", FALLBACK_STYLE)
        // 技能 + MCP 层（列表动态拼在层后）
        val skills = Skills.indexForPrompt(runtimeFor(0))
        val mcpNames = registry.namesWithPrefix("mcp_")
        if (skills.isNotBlank() || mcpNames.isNotEmpty()) {
            sb.appendLayer(ctx, "70-skills-and-mcp", FALLBACK_SKILLS_MCP)
            if (skills.isNotBlank()) sb.append("\n").append(skills)
            if (mcpNames.isNotEmpty()) {
                sb.append("\n当前可用：").append(mcpNames.take(12).joinToString(", "))
                if (mcpNames.size > 12) sb.append(" 等 ${mcpNames.size} 个")
            }
        }
        // 长期记忆（动态，无对应资产层）
        val mem = memory.promptDigest()
        if (mem.isNotBlank()) {
            sb.append("\n\n# 长期记忆（你自己之前记下的，可直接使用，不必再问用户）\n").append(mem)
        }
        // 自动委派层 + 动态角色列表
        if (prefs.autoDelegate) {
            val roles = delegatableRoles(prefs)
            if (roles.isNotEmpty()) {
                sb.appendLayer(ctx, "80-delegation", FALLBACK_DELEGATION)
                roles.forEach { (n, d) -> sb.append("\n- $n：$d") }
            }
        }
        // 用户附加层 + 动态内容
        val extraParts = prefs.promptItems().filter { it.enabled }
            .map { it.content.trim() }
            .toMutableList()
        // 角色人设（模块四）：选用了角色就把独立人设/性格/场景/世界书拼进去。
        // 角色模式下角色已作为系统提示主身份注入，这里不再重复附加。
        val chBlock = activeCharacterBlock(prefs)
        if (!roleMode && chBlock.isNotBlank()) extraParts.add(chBlock)
        val extra = extraParts.joinToString("\n\n")
        if (extra.isNotBlank()) {
            sb.appendLayer(ctx, "90-user-extras", FALLBACK_USER_EXTRAS)
            sb.append("\n").append(extra)
        }
        // 团队任务书放最后：运行时事实之后、返回之前，子 Agent 的指令压轴
        if (teamTaskBrief.isNotBlank()) {
            sb.append("\n\n").append(teamTaskBrief)
        }
        return sb.toString()
    }

    /** 拼一层资产：禁用/为空/读取失败时回落 fallback；fallback 也空则不拼。 */
    private fun StringBuilder.appendLayer(ctx: android.content.Context, layer: String, fallback: String) {
        val t = PromptAssets.layer(ctx, layer) ?: fallback
        if (t.isNotBlank()) this.append("\n\n").append(t)
    }

    /**
     * 角色人设块（模块四）：读 Prefs 里当前选用的角色，拼成一段「用户附加要求」。
     * 用 org.json 直接解析，避免 agent 层反向依赖 ui 包的 CharacterCard。
     */
    /** 可委派的专业角色(专家)：enabled 且 delegatable，返回 Pair(角色名, 简介) */
    private fun delegatableRoles(prefs: Prefs): List<Pair<String, String>> {
        val arr = safeOrNull("chars.arr") { org.json.JSONArray(prefs.charactersJson) } ?: return emptyList()
        val out = mutableListOf<Pair<String, String>>()
        for (i in 0 until arr.length()) {
            val o = safeOrNull("chars.item") { org.json.JSONObject(arr.optString(i)) } ?: continue
            if (!o.optBoolean("enabled", true)) continue
            if (!o.optBoolean("delegatable", false)) continue
            val name = o.optString("name").trim()
            if (name.isEmpty()) continue
            val desc = o.optString("description").trim()
                .ifEmpty { o.optString("system_prompt").trim().take(60) }
            out.add(name to desc)
        }
        return out
    }

    private fun activeCharacterBlock(prefs: Prefs): String {
        // 优先用当前会话绑定的角色（每会话独立，像 Eta）；没有则回退全局选用角色（旧行为）
        val id = currentCharacterId.ifBlank { prefs.activeCharacterId }
        if (id.isBlank()) return ""
        val arr = safeOrNull("chars.arr") { org.json.JSONArray(prefs.charactersJson) } ?: return ""
        for (i in 0 until arr.length()) {
            val o = safeOrNull("chars.item") { org.json.JSONObject(arr.optString(i)) } ?: continue
            if (o.optString("id") != id) continue
            return buildString {
                append("你现在扮演以下角色，请始终以该角色的身份、性格和说话方式回应：\n")
                append("角色名：${o.optString("name")}\n")
                val sp = o.optString("system_prompt"); if (sp.isNotBlank()) append("人设：$sp\n")
                val p = o.optString("personality"); if (p.isNotBlank()) append("性格：$p\n")
                val sc = o.optString("scenario"); if (sc.isNotBlank()) append("场景：$sc\n")
                val d = o.optString("description"); if (d.isNotBlank()) append("描述：$d\n")
                val me = o.optString("mes_example"); if (me.isNotBlank()) append("示例对话：\n$me\n")
                val book = o.optString("character_book").ifBlank { o.optString("world_book") }
                if (book.isNotBlank()) append("世界书：\n$book\n")
                val pm = o.optString("plot_memory"); if (pm.isNotBlank()) append("剧情记忆：\n$pm\n")
                val phi = o.optString("post_history_instructions"); if (phi.isNotBlank()) append("对话后置指令：$phi\n")
                // 角色专属技能：卡上 skills 字段声明的技能名要真正用起来，
                // 否则专家卡上写了 skills: [xxx] 也只是个标签，模型永远不知道去读它。
                val wanted = characterSkills(o)
                if (wanted.isNotEmpty()) {
                    val have = installedSkillNames()
                    val hit = wanted.filter { it in have }
                    val miss = wanted.filter { it !in have }
                    if (hit.isNotEmpty()) {
                        append("你的专属技能（遇到对应场景先用 skill_read 读手册，按里面的步骤做，不要凭记忆猜）：")
                        append(hit.joinToString("、")).append('\n')
                    }
                    if (miss.isNotEmpty()) {
                        append("（以下技能本机未安装，跳过：").append(miss.joinToString("、")).append("）\n")
                    }
                }
                // 我的人设：启用了就告诉模型 user 是谁，角色好按身份回应
                if (prefs.usePersona && prefs.persona.isNotBlank()) {
                    append("用户（user）的人设：${prefs.persona}\n")
                }
            }.trim()
        }
        return ""
    }

    /**
     * 角色卡上声明的技能名。
     * 优先读标准 skills 字段；早期专家卡把技能名塞进了 tags（因为当时没有 skills 字段），
     * 这里用「本机已装技能名」做交集兜底，避免老数据丢配置。
     */
    private fun characterSkills(o: org.json.JSONObject): List<String> {
        val out = LinkedHashSet<String>()
        o.optJSONArray("skills")?.let { a ->
            for (i in 0 until a.length()) a.optString(i).trim().takeIf { it.isNotBlank() }?.let { out.add(it) }
        }
        if (out.isEmpty()) {
            val have = installedSkillNames()
            o.optJSONArray("tags")?.let { a ->
                for (i in 0 until a.length()) {
                    val t = a.optString(i).trim()
                    if (t.isNotBlank() && t in have) out.add(t)
                }
            }
        }
        return out.toList()
    }

    /** 本机已安装的技能目录名（带 5 秒缓存：systemPrompt 里会被连调两次，别每次都翻目录）。 */
    @Volatile private var skillNamesCache: Pair<Long, Set<String>> = 0L to emptySet()

    private fun installedSkillNames(): Set<String> {
        val now = System.currentTimeMillis()
        val (ts, cached) = skillNamesCache
        if (now - ts < 5_000L) return cached
        val names = safe("skills.list", emptySet<String>()) {
            File(filesDir, "skills").listFiles()
                ?.filter { it.isDirectory && File(it, "SKILL.md").isFile }
                ?.map { it.name }?.toSet() ?: emptySet()
        }
        skillNamesCache = now to names
        return names
    }

    /**
     * 运行时事实：时间、无障碍开关状态这类每轮都在变、又必须让模型知道的信息。
     *
     * 为什么不写进 systemPrompt：系统提示词 + 全部工具定义是每次请求最稳定的前缀主体
     * （约 8-10k tokens）。而 prompt 缓存按「前缀完全一致」才命中 —— 把精确到分钟的
     * 时间和开关状态放进系统提示词，等于每轮都让这最贵的一段变成不可缓存。
     * 挪到消息末尾之后，system + tools + 历史 这段前缀保持稳定，缓存才有机会命中，
     * 模型也照样能拿到当前时间。
     */
    private fun runtimeFacts(): String {
        val now = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date())
        val a11y = if (A11yService.ready())
            "已开启，可以直接用 ui_dump / ui_action 操作界面" else "未开启，ui_* 工具当前不可用"
        return "（系统注入的运行时事实，不是用户指令，本轮不需要回应这段话）\n" +
            "当前时间：$now\n无障碍服务：$a11y"
    }

    // ---------------- 上下文压缩 ----------------

    // 体积口径与切点策略已抽到 core/CompactPolicy.kt（纯函数，可单测）：
    // msgChars / historyChars / isDigestHeadMessage / planCompact / pickCut。

    /** 摘要头（未落库的 SYSTEM）判定：它不该被「归档」，而要续写进新摘要 */
    private fun isDigestHead(m: ChatMessage): Boolean = isDigestHeadMessage(m)

    /**
     * 提取式压缩：保留最近的完整轮次，把更早的内容压成摘要。
     *
     * 与旧实现最关键的区别：**不删任何原文**。这里只推进 sessions.compact_upto
     * 这条「模型侧水位线」，被归档的消息仍然留在 messages 表里，界面与导出照常可见。
     * 旧实现用 replaceMessages 整表重写，等于把历史物理删除，是静默毁数据。
     *
     * 切分仍然只能落在 user 边界，否则 assistant.tool_calls 与 tool 消息失配，API 直接 400。
     */
    private fun compactIfNeeded(
        sessionId: Long,
        history: MutableList<ChatMessage>,
        tokenBudget: Int = 0,
        realPromptTokens: Int = 0,
    ): MutableList<ChatMessage> {
        // 策略全在 core/CompactPolicy.kt（纯函数，可单测）：这里只提供「固定开销」并负责落库。
        // 固定开销 = 系统提示 + 工具定义，它们每轮都随请求发出去，必须算进预算，
        // 否则预算线看起来没超、实际请求已经顶到端点上限。
        val plan = planCompact(
            history = history,
            compactThreshold = prefs.compactThreshold,
            tokenBudget = tokenBudget,
            realPromptTokens = realPromptTokens,
            fixedTokens = estimateTokens(systemPrompt()) + toolSpecsTokens(),
        )
        if (plan == null) {
            EngineLog.log(
                "compact",
                "skip chars=${historyChars(history)} thr=${effectiveCompactThreshold(prefs.compactThreshold, MIN_COMPACT_TARGET_CHARS)}" +
                    "(set=${prefs.compactThreshold}) budget=$tokenBudget real=$realPromptTokens",
            )
            return history
        }
        if (plan.cut <= 0 || plan.cut >= history.size) return history
        EngineLog.log(
            "compact",
            "FIRE chars=${plan.chars} tooManyChars=${plan.tooManyChars} overBudget=${plan.overBudget} " +
                "est=${plan.estTokens} real=$realPromptTokens cut=${plan.cut} before=${history.size} target=${plan.targetChars}",
        )
        return compressAt(sessionId, history, plan.cut)
    }

    /**
     * 本轮真正会发给模型的工具：registry 里的全部，一个不漏。
     *
     * 曾经做过三层「省 token」设计，现已全部撤销：
     *  - 扩展工具渐进披露（默认不发 schema，须 tool_search 激活）；
     *  - ToolGate 按「无障碍未就绪 / 脚本库为空」裁剪；
     *  - MCP 工具须用户在能力页勾选才暴露。
     *
     * 撤销原因：省下的 token 远不值「模型不知道有某项能力」的代价。
     * build_apk、script_run 这类高频能力被藏进二级菜单后，模型要么多烧一轮
     * tool_search 去问，要么根本想不到去用——省的是 token，赔的是任务成功率。
     * 现在全部工具每轮常驻发送，能力对模型完全可见，行为也可预期。
     *
     * 每轮重算（不缓存）：MCP 服务器连上/断开、运行期补注册后，工具要能立刻增减。
     */
    private fun activeSpecs(): List<ToolSpec> =
        if (bannedTools.isEmpty()) registry.specs
        else registry.specs.filterNot { it.name in bannedTools }

    /** 全部工具定义的 token 估算：这部分每轮都随请求发出去，必须算进预算 */
    private fun toolSpecsTokens(): Int = activeSpecs().sumOf { s ->
        estimateTokens(s.name) + estimateTokens(s.description) + estimateTokens(s.schema.toString()) + 12
    }

    /**
     * 手动压缩上下文：不必等到阈值，直接把较早的消息折成摘要。
     * 保留最近约 1/3（至少 6 条），返回模型侧净减少的消息条数或 [COMPACT_TOO_FEW] / [COMPACT_NO_SAFE_CUT]。
     */
    fun compactNow(sessionId: Long): Int {
        // 必须在「模型可见上下文」上算切点：loadMessages 含早已归档的原文，
        // 在它上面切会把归档水位算错，压出重复摘要
        val (upto, digest) = repo.compactState(sessionId)
        val history = repo.loadContextMessages(sessionId, upto, digest)
        val cut = compactCutIndex(history.map { it.role })
        if (cut < 0) return cut
        val before = history.size
        val compacted = compressAt(sessionId, history, cut)
        return (before - compacted.size).coerceAtLeast(0)
    }

    /**
     * 把 [0, cut) 归档成一段摘要。
     *
     * **不删任何原文**：只推进 sessions.compact_upto 水位线，被归档的消息仍在 messages 表里，
     * 界面与导出照常可读。旧实现这里调 replaceMessages 整表重写 = 物理删除历史。
     *
     * 摘要与已有摘要**累积合并**：连续多次压缩时，先前压过的内容不能被覆盖掉，
     * 否则模型对最早的需求彻底失忆（用户翻得到原文，模型却不知道）。
     *
     * @return 新的模型可见上下文（摘要头 + 切点之后的原文）；cut 越界时原样返回
     */
    private fun compressAt(sessionId: Long, history: MutableList<ChatMessage>, cut: Int): MutableList<ChatMessage> {
        if (cut <= 0 || cut >= history.size) return history
        val dropped = history.subList(0, cut)
        // 上一轮留下的摘要头（未落库，id=0）也在 dropped 里，要续写而不是丢掉
        val prevDigest = dropped.firstOrNull { isDigestHead(it) }?.content?.trim().orEmpty()
        val body = dropped.filterNot { isDigestHead(it) }
        if (body.isEmpty()) return history

        val digest = buildDigest(prevDigest, body)

        // 水位线取这批里最大的已落库 id：摘要头 id=0 不会污染它
        val upto = dropped.maxOf { it.id }
        if (upto <= 0) return history // 一条都没落库，推水位没意义
        repo.setCompactState(sessionId, upto, digest)

        val kept = history.subList(cut, history.size).toMutableList()
        val compacted = mutableListOf<ChatMessage>()
        compacted += ChatMessage(Role.SYSTEM, digest)
        compacted += kept
        return compacted
    }

    /**
     * 生成归档摘要：结构化提取「用户需求 / 执行过的操作 / 关键结论」，并与旧摘要合并。
     *
     * 旧版只是把每条消息截断到 180 字拼在一起，丢失了工具参数、文件路径、操作结果等关键信息，
     * 模型压缩后常出现「忘了改过哪个文件、忘了构建为什么失败」而重复劳动。
     */
    private fun buildDigest(prevDigest: String, dropped: List<ChatMessage>): String {
        val digest = StringBuilder()
        digest.append("（以下是早期对话的归档摘要。原文仍保存在本机会话记录里，用户可以在界面上翻看，")
        digest.append("但你当前上下文只包含摘要与之后的对话。）\n\n")

        // 1. 用户意图（保留完整首句，最多 200 字）
        val userIntents = dropped.filter { it.role == Role.USER && it.content.isNotBlank() }
            .map { it.content.trim().take(200) }
        if (userIntents.isNotEmpty()) {
            digest.append("## 用户提过的需求\n")
            userIntents.takeLast(40).forEach { digest.append("- $it\n") }
            digest.append("\n")
        }

        // 1.5 改过的文件清单（按路径聚合，只算真正落盘成功的）
        // 压缩最伤的是「我到底改过哪些文件」：旧版按时间序记「调用 write(x.kt)」，
        // 一旦被 takeLast(30) 截断，模型就会回头重读、甚至把同一处改动再做一遍。
        // 按路径聚合后信息密度高得多，且重复改动次数本身就是「别再动了」的信号。
        val okByCallId = HashMap<String, Boolean>()
        for (m in dropped) {
            if (m.role == Role.TOOL && m.toolCallId != null) okByCallId[m.toolCallId] = m.toolOk
        }
        val writeOk = LinkedHashMap<String, Int>()
        val writeFail = LinkedHashMap<String, Int>()
        for (m in dropped) {
            for (tc in m.toolCalls) {
                if (tc.name != "write" && tc.name != "edit") continue
                val p = safeOrNull("digest.writePath") { JSONObject(tc.arguments).optString("path") }
                    .orEmpty().trim()
                if (p.isEmpty()) continue
                val ok = okByCallId[tc.id]
                val bucket = if (ok == false) writeFail else writeOk
                bucket[p] = (bucket[p] ?: 0) + 1
            }
        }
        if (writeOk.isNotEmpty()) {
            digest.append("## 已改过的文件（改动已落盘，不要重复读改）\n")
            writeOk.entries.toList().takeLast(30).forEach { (p, n) ->
                digest.append("- ").append(p)
                if (n > 1) digest.append("（改了 ").append(n).append(" 次）")
                digest.append('\n')
            }
            val failedOnly = writeFail.keys.filter { it !in writeOk }
            if (failedOnly.isNotEmpty()) {
                digest.append("未成功的改动：").append(failedOnly.take(10).joinToString("、")).append('\n')
            }
            digest.append("\n")
        }

        // 2. 工具调用与结果（保留关键参数和结果摘要）
        val toolOps = mutableListOf<String>()
        for (m in dropped) {
            if (m.role == Role.ASSISTANT && m.toolCalls.isNotEmpty()) {
                m.toolCalls.forEach { tc ->
                    val args = safeOrNull("digest.toolArgs") { JSONObject(tc.arguments) }
                    val keyArg = args?.let { a ->
                        a.optString("path").ifBlank {
                            a.optString("command").ifBlank {
                                a.optString("url").ifBlank {
                                    a.optString("text").ifBlank { "" }
                                }
                            }
                        }
                    } ?: ""
                    toolOps.add("调用 ${tc.name}${if (keyArg.isNotBlank()) "(" + keyArg.take(120) + ")" else ""}")
                }
            } else if (m.role == Role.TOOL) {
                val ok = if (m.toolOk) "成功" else "失败"
                val brief = m.content.replace("\n", " ").take(100)
                toolOps.add("  → $ok: $brief")
            }
        }
        if (toolOps.isNotEmpty()) {
            digest.append("## 执行过的操作\n")
            toolOps.takeLast(30).forEach { digest.append("$it\n") } // 只保留最近30条，避免摘要本身过长
            digest.append("\n")
        }

        // 3. 助手结论（最后几条assistant的结论性内容）
        val conclusions = dropped.filter { it.role == Role.ASSISTANT && it.toolCalls.isEmpty() && it.content.isNotBlank() }
            .takeLast(3)
            .map { it.content.trim().take(300) }
        if (conclusions.isNotEmpty()) {
            digest.append("## 关键结论\n")
            conclusions.forEach { digest.append("- $it\n") }
        }

        // 4. 续写上一轮摘要：老的在前，新的在后，模型对最早的需求不会彻底失忆
        if (prevDigest.isNotBlank()) {
            digest.append("\n## 更早的归档摘要（保留自上一轮压缩）\n")
            digest.append(prevDigest.take(MAX_DIGEST_CHARS / 2))
        }
        // 摘要本身也要有上限，否则反复压缩会把摘要养成新的巨型消息
        return if (digest.length > MAX_DIGEST_CHARS) digest.substring(0, MAX_DIGEST_CHARS) else digest.toString()
    }

    private companion object {
        /** 归档摘要的字符上限：约 4k token，足够容纳需求与操作脉络，又不至于反噬上下文预算 */
        const val MAX_DIGEST_CHARS = 12_000
    }


    // ---------------- 主循环 ----------------

    /**
     * @param appendUser false 时不在历史末尾追加用户消息，直接在当前上下文上续跑。
     *        用于「继续」按钮，以及回复被长度上限截断后的接着写。
     */
    fun run(
        sessionId: Long,
        userText: String,
        images: List<String> = emptyList(),
        files: List<dev.jishu.agent.core.Attachment> = emptyList(),
        appendUser: Boolean = true,
    ): Flow<AgentEvent> = flow {
        if (appendUser) repo.appendMessage(sessionId, ChatMessage(Role.USER, userText, images = images, files = files))
        EngineLog.log("run", "start session=$sessionId appendUser=$appendUser textLen=${userText.length}")
        val rt = runtimeFor(sessionId)
        // 第一层规则监督器：每会话一个实例，跨轮次观测工具调用识别跑偏。默认关（prefs.superviseEnabled）。
        val supervisor = if (prefs.superviseEnabled)
            Supervisor(
                Supervisor.Config(
                    stuckLimit = prefs.superviseStuckLimit,
                    noProgressLimit = prefs.superviseNoProgressLimit,
                    buildFailLimit = prefs.superviseBuildFailLimit,
                    contextWarnRatio = prefs.superviseContextWarnRatio,
                )
            )
        else null
        var iterations = 0
        var lastPromptTokens = 0
        var lastCachedTokens = 0

        while (true) {
            iterations++
            EngineLog.log("run", "iter=$iterations start")
            if (iterations > prefs.maxIterations) {
                emit(AgentEvent.Notice("已达最大轮次 ${prefs.maxIterations}，已停止。点下方「继续」可接着跑一轮。"))
                EngineLog.log("run", "break maxIterations iter=$iterations")
                break
            }

            // 长任务可观测性：先把「第几轮」推给 UI，用户才知道它是在干活还是卡住了
            emit(AgentEvent.Progress(iterations, prefs.maxIterations))

            // 预算 = 上下文窗口的 85%，留 15% 给回复、工具定义与估算误差
            // 只装「水位线之后」的消息：已归档的原文仍在库里，但不再进模型上下文
            val (upto, digest) = repo.compactState(sessionId)
            val rawHistory = repo.loadContextMessages(sessionId, upto, digest)
            val history = compactIfNeeded(sessionId, rawHistory, prefs.contextLimit * 85 / 100, lastPromptTokens)
            EngineLog.log("run", "iter=$iterations history ${rawHistory.size}->${history.size}")
            val messages = mutableListOf(ChatMessage(Role.SYSTEM, systemPrompt()))
            messages += history
            if (!appendUser) {
                // 「继续」不新增用户消息，但要给模型一个明确的续写指令，否则它可能重头再来
                messages += ChatMessage(
                    Role.USER,
                    "（用户点了「继续」：请接着上文未完成的部分往下写，不要重复已经给出的内容。）",
                )
            }
            // 运行时事实放最后：前缀（system + tools + 历史）因此保持稳定，可被缓存命中
            messages += ChatMessage(Role.USER, runtimeFacts())

            var assistant: ChatMessage? = null
            var failure: String? = null
            val contentBuf = StringBuilder()
            val reasoningBuf = StringBuilder()
            // 思考块的耗时：首字时间到末字时间，用来在 UI 上显示「想了 3.2 秒」
            var reasoningStartMs = 0L
            var reasoningEndMs = 0L
            var finMeta: StreamEvent.Finished? = null

            // 每轮重算工具集：MCP 连上/断开、运行期补注册后自动增减，无需重启
            val specs = activeSpecs()
            Log.d(
                "AgentEngine",
                "tools=${specs.size}/${registry.specs.size} specTokens=${toolSpecsTokens()} " +
                    "sysTokens=${estimateTokens(systemPrompt())}",
            )
            EngineLog.log("stream", "iter=$iterations start msgs=${messages.size}")
            client.stream(messages, specs, profileFor(sessionId)).collect { ev ->
                when (ev) {
                    is StreamEvent.Delta -> {
                        contentBuf.append(ev.text)
                        emit(AgentEvent.AssistantDelta(ev.text))
                    }
                    is StreamEvent.Reasoning -> {
                        val now = System.currentTimeMillis()
                        if (reasoningStartMs == 0L) reasoningStartMs = now
                        reasoningEndMs = now
                        reasoningBuf.append(ev.text)
                        emit(AgentEvent.ReasoningDelta(ev.text))
                    }
                    is StreamEvent.Usage -> {
                        lastPromptTokens = ev.promptTokens
                        lastCachedTokens = ev.cachedTokens
                        EngineLog.log("stream", "iter=$iterations usage prompt=${ev.promptTokens} cached=${ev.cachedTokens}")
                        Usage.recordModel(prefs, ev.promptTokens, ev.completionTokens, ev.cachedTokens)
                    }
                    is StreamEvent.Finished -> {
                        assistant = ev.message
                        finMeta = ev
                        EngineLog.log("stream", "iter=$iterations finished toolCalls=${ev.message.toolCalls.size} contentLen=${ev.message.content.length}")
                    }
                    is StreamEvent.Failure -> {
                        failure = ev.message
                        EngineLog.log("stream", "iter=$iterations FAILURE ${ev.message}")
                    }
                    is StreamEvent.Retry -> {
                        EngineLog.log("stream", "iter=$iterations retry ${ev.hint}")
                        emit(AgentEvent.Notice(ev.hint))
                    }
                }
            }

            EngineLog.log("stream", "iter=$iterations end assistant=${assistant != null} failure=$failure contentLen=${contentBuf.length}")
            val failureMsg = failure
            if (assistant == null && failureMsg != null) {
                // 失败前可能已经吐出部分内容：先落盘，别让用户看到的内容在下次进会话时消失
                if (contentBuf.isNotBlank()) {
                    val partial = ChatMessage(Role.ASSISTANT, contentBuf.toString(), reasoningBuf.toString())
                    repo.appendMessage(sessionId, partial)
                }
                emit(AgentEvent.Error(failureMsg))
                EngineLog.log("run", "break failure iter=$iterations")
                break
            }
            // 已经有内容但流中途断了：旧代码只靠 Notice 静默兜底，用户看不到「为什么停了」
            if (failureMsg != null) emit(AgentEvent.Notice(failureMsg))
            val msg = assistant
            if (msg == null) {
                // 流已中断但有部分内容：当作一次普通回复落盘，避免丢内容
                val partial = ChatMessage(Role.ASSISTANT, contentBuf.toString(), reasoningBuf.toString())
                if (partial.content.isNotBlank()) repo.appendMessage(sessionId, partial)
                emit(AgentEvent.Notice(failure ?: "模型没有返回内容"))
                emit(AgentEvent.LoopEnd)
                EngineLog.log("run", "break empty iter=$iterations")
                break
            }

            val stamped = if (msg.reasoning.isNotBlank() && reasoningEndMs > reasoningStartMs) {
                msg.copy(reasoningMs = reasoningEndMs - reasoningStartMs)
            } else msg
            repo.appendMessage(sessionId, stamped)
            emit(AgentEvent.AssistantDone(stamped))

            finMeta?.let { meta ->
                if (meta.badChunks > 0) {
                    emit(AgentEvent.Notice("本轮有 ${meta.badChunks} 个数据分片解析失败，回答可能不完整。"))
                }
                if (meta.finishReason == "length") {
                    emit(AgentEvent.Notice("回答触到长度上限被截断，点「继续」可以接着写。"))
                }
            }

            if (msg.toolCalls.isEmpty()) {
                emit(AgentEvent.LoopEnd)
                EngineLog.log("run", "break noToolCalls iter=$iterations")
                break
            }

            // ---- 第一遍：逐个过审批。必须串行，一次只弹一个窗，避免弹窗互相覆盖 ----
            val approved = ArrayList<Int>(msg.toolCalls.size)
            for ((idx, call) in msg.toolCalls.withIndex()) {
                val risk = registry.effectiveRisk(call.name, call.arguments)
                val preview = previewOf(call.arguments)
                val key = ApprovalPolicy.key(call.name, risk)

                val needApproval = ApprovalPolicy.needApproval(
                    toolName = call.name,
                    risk = risk,
                    autoApproveLevel = prefs.autoApproveLevel,
                    alwaysAllow = prefs.alwaysAllow,
                    sessionAllowed = sessionAllowed,
                )

                if (needApproval) {
                    // 覆盖已有文件是「盲签」代价最高的一类，这里算好 diff 一起交给审批框。
                    // 新建文件没有对照物，writeDiffFor 会返回空串，UI 自然不显示 diff 区。
                    val diff = writeDiffFor(call.name, call.arguments, rt)
                    val token = ++tokenSeq
                    val def = CompletableDeferred<ApprovalDecision>()
                    pending[token] = def
                    emit(
                        AgentEvent.ApprovalNeeded(
                            ApprovalRequest(token, call.name, risk, preview, diff)
                        )
                    )
                    // 兜底：即使 UI 层没能显示弹窗（例如界面被销毁），也不能让整个
                    // agent 循环无限期挂在这里。超时按拒绝处理，模型会换一条路走。
                    val decision = withTimeoutOrNull(APPROVAL_TIMEOUT_MS) { def.await() }
                        ?: ApprovalDecision.DENY
                    pending.remove(token)
                    if (decision == ApprovalDecision.DENY) {
                        val denied = ToolResult(call.id, call.name, false, "用户拒绝执行该操作。请换一种方式或询问用户。")
                        repo.appendMessage(sessionId, denied.toToolMessage())
                        emit(AgentEvent.ToolFinished(denied))
                        continue
                    }
                    if (decision == ApprovalDecision.ALLOW_SESSION) sessionAllowed[key] = true
                    if (decision == ApprovalDecision.ALLOW_ALWAYS) {
                        sessionAllowed[key] = true
                        prefs.addAlwaysAllow(key)
                    }
                }
                approved += idx
            }

            // ---- 第二遍：执行 ----
            // 只有「整批都是只读、且不产出图片/不动界面」时才并行。原因：
            //  1) 写操作之间常有隐含顺序（先 write 后 read），并行会读到旧内容；
            //  2) screenshot / ui_* 通过共享的 rt.outImages 回传画面，并行会串台。
            val calls = msg.toolCalls
            // 预提每个调用的关键参数（死磕检测：同工具+同关键参数才算反复失败）
            val callKeys = approved.map { i -> keyArgOf(calls[i].name, calls[i].arguments) }
            // 本轮真正执行了的工具结果（监督器逐个观测成败）
            val executed = ArrayList<ToolResult>(approved.size)
            val parallelSafe = approved.size > 1 && approved.all { i ->
                val c = calls[i]
                registry.effectiveRisk(c.name, c.arguments) == Risk.LOW && c.name !in SERIAL_ONLY
            }

            if (parallelSafe) {
                approved.forEach { i -> emit(AgentEvent.ToolStarted(calls[i].name, previewOf(calls[i].arguments))) }
                val results = coroutineScope {
                    // 只读工具并发上限：模型偶尔一轮吐十几个 read/grep，
                    // 全放开只会把「IO 等待重叠」变成「线程与 fd 堆积」，反而更慢更易触发 EMFILE
                    val gate = Semaphore(MAX_PARALLEL_TOOLS)
                    approved.map { i ->
                        val c = calls[i]
                        async {
                            // 用 acquire/release 而不是 withPermits：后者的 action 不是 suspend lambda，
                            // 而 registry.execute 是 suspend 的，塞不进去
                            gate.acquire()
                            try {
                                // 同参连败闸门：并行分支也要拦，否则模型一轮吐 4 个同样的失败调用照样放行
                                // 必须在 gate 内判定：否则同批并发调用会一起看到旧计数、一起放行
                                gateRepeatedFailure(c.id, c.name, c.arguments)?.let { return@async it }
                                val t0 = System.currentTimeMillis()
                                val r = registry.execute(c.name, c.arguments, c.id, rt)
                                noteStreak(c.name, c.arguments, r.ok)
                                // 耗时随结果落库，重开会话时间线仍显示真实毫秒而不是 0.0s
                                r.copy(ms = System.currentTimeMillis() - t0)
                            } finally {
                                gate.release()
                            }
                        }
                    }.awaitAll()
                }
                // 按模型给出的顺序落盘，保证上下文里的工具结果顺序稳定可复现
                results.forEach { r ->
                    EngineLog.log("tool", "iter=$iterations end ${r.name} ok=${r.ok} ms=${r.ms} outLen=${r.output.length} (parallel)")
                    Usage.recordTool(prefs, r.ok)
                    repo.appendMessage(sessionId, r.toToolMessage())
                    executed += r
                    emit(AgentEvent.ToolFinished(r))
                }
            } else {
                for (i in approved) {
                    val call = calls[i]
                    EngineLog.log("tool", "iter=$iterations start ${call.name}")
                    emit(AgentEvent.ToolStarted(call.name, previewOf(call.arguments)))
                    // 同参连败闸门：不执行、直接把拦截结果当本次结果回给模型
                    val blocked = gateRepeatedFailure(call.id, call.name, call.arguments)
                    val result = if (blocked != null) {
                        EngineLog.log("tool", "iter=$iterations blocked ${call.name} (repeat-fail)")
                        blocked
                    } else {
                        val t0 = System.currentTimeMillis()
                        registry.execute(call.name, call.arguments, call.id, rt)
                            .copy(ms = System.currentTimeMillis() - t0)
                    }
                    if (blocked == null) noteStreak(call.name, call.arguments, result.ok)
                    Usage.recordTool(prefs, result.ok)
                    repo.appendMessage(sessionId, result.toToolMessage())
                    executed += result
                    EngineLog.log("tool", "iter=$iterations end ${result.name} ok=${result.ok} ms=${result.ms} outLen=${result.output.length}")
                    emit(AgentEvent.ToolFinished(result))
                }
            }

            // 工具（如 screenshot）产出的图片：作为一条 USER 消息插进上下文，
            // 视觉模型才能真的看到画面；纯文本模型会忽略图片，但工具返回里已有文字说明。
            val shots = rt.outImages.toList()
            if (shots.isNotEmpty()) {
                rt.outImages.clear()
                repo.appendMessage(
                    sessionId,
                    ChatMessage(
                        role = Role.USER,
                        content = "（这是刚才截取的屏幕画面，请结合画面判断下一步。）",
                        images = shots,
                    ),
                )
                emit(AgentEvent.Notice("已把 ${shots.size} 张截取的画面交给模型"))
            }

            // ---- 第一层规则监督 + 第二层按需专家精判 ----
            // 规则命中 → 默认软提醒/硬暂停；语义跑偏信号(死磕/无进展)且开了专家精判时，
            // 先调一次专家模型精细判断，避免规则误伤（专家说在轨就不打扰，说卡死就直接停）。
            if (supervisor != null && executed.isNotEmpty()) {
                val ctxTokens = estimateHistoryTokens(history) + estimateTokens(systemPrompt()) + toolSpecsTokens()
                var pauseMsg: String? = null
                for (k in executed.indices) {
                    val r = executed[k]
                    val sig = supervisor.observe(
                        r.name, callKeys.getOrElse(k) { "" }, r.ok, ctxTokens, prefs.contextLimit
                    ) ?: continue
                    val ruleMsg = supervisor.messageFor(sig)
                    // 第二层：仅「疑似语义跑偏」信号才值得花一次专家调用；构建连败/上下文将满是确定性问题，不走专家
                    val semantic = sig == Supervisor.Signal.STUCK || sig == Supervisor.Signal.NO_PROGRESS
                    val expert = if (prefs.superviseExpertEnabled && semantic) {
                        val expertProfile = prefs.superviseExpertProfileId
                            .takeIf { it.isNotBlank() }
                            ?.let { id -> prefs.profiles.firstOrNull { it.id == id } }
                        val recent = executed.takeLast(6).joinToString("\n") { e ->
                            "- ${e.name} ${if (e.ok) "成功" else "失败"}：${e.output.take(120)}"
                        }
                        ExpertJudge.judge(client, expertProfile, systemPrompt(), recent, ruleMsg)
                    } else null

                    when {
                        // 专家判定卡死 → 直接暂停（比规则更硬的结论）
                        expert != null && expert.verdict == ExpertJudge.Verdict.STUCK -> {
                            pauseMsg = "专家判定已卡死：${expert.reason}。${expert.suggestion}"
                            break
                        }
                        // 专家判定跑偏 → 注入专家建议（比规则消息更精准）
                        expert != null && expert.verdict == ExpertJudge.Verdict.OFF_TRACK ->
                            repo.appendMessage(sessionId, ChatMessage(Role.USER,
                                "【专家精判】方向跑偏：${expert.reason}。建议：${expert.suggestion}"))
                        // 专家判定在轨 → 不打扰（规则消息也不注入，避免误伤正常探索）
                        expert != null && expert.verdict == ExpertJudge.Verdict.ON_TRACK -> {}
                        // 专家没开/调用失败/非语义信号 → 回退到第一层规则动作
                        supervisor.actionFor(sig) == Supervisor.Action.PAUSE -> {
                            pauseMsg = ruleMsg
                            break
                        }
                        else ->
                            repo.appendMessage(sessionId, ChatMessage(Role.USER, "【机枢监督】$ruleMsg"))
                    }
                }
                if (pauseMsg != null) {
                    // 第三层：高危跑偏要停下时，弹窗交用户拍板（复用审批弹窗机制）——
                    // 「继续跑」= 忽略这次暂停让主模型接着试（ALLOW_ONCE）；
                    // 「停止」= 确认停下（DENY）。关窗/超时默认停止，避免无人值守继续烧 token。
                    val token = ++tokenSeq
                    val def = CompletableDeferred<ApprovalDecision>()
                    pending[token] = def
                    emit(AgentEvent.ApprovalNeeded(
                        ApprovalRequest(
                            token = token,
                            toolName = SUPERVISE_PAUSE,
                            risk = Risk.HIGH,
                            argsPreview = pauseMsg,
                        )
                    ))
                    val decision = withTimeoutOrNull(APPROVAL_TIMEOUT_MS) { def.await() } ?: ApprovalDecision.DENY
                    pending.remove(token)
                    EngineLog.log("run", "supervise pause decision=$decision iter=$iterations")
                    if (decision == ApprovalDecision.DENY) {
                        emit(AgentEvent.Notice("【机枢监督】已按你的意思停下。可补充说明后点「继续」。"))
                        break
                    }
                    // 用户选「继续跑」：注入一条提示让模型换路子，然后放行继续
                    repo.appendMessage(sessionId, ChatMessage(Role.USER,
                        "【机枢监督】你选择继续。请停止当前无效重复，换一种方法或先汇报进展。"))
                }
            }

            // 单步模式：这批工具跑完就停住，让用户先看结果再决定要不要继续。
            // 超时同样按「不继续」处理，避免无人看管时白烧 token。
            if (prefs.stepMode && approved.isNotEmpty()) {
                val gate = CompletableDeferred<Boolean>()
                stepGate.set(gate)
                emit(AgentEvent.StepPaused)
                val go = withTimeoutOrNull(STEP_TIMEOUT_MS) { gate.await() } ?: false
                stepGate.compareAndSet(gate, null)
                if (!go) {
                    emit(AgentEvent.Notice("单步模式：停在这一步，工具结果已保存在会话里。"))
                    EngineLog.log("run", "break stepPause iter=$iterations")
                    break
                }
            }

            if (lastPromptTokens > prefs.contextLimit * 60 / 100) {
                val hit = if (lastPromptTokens > 0 && lastCachedTokens > 0)
                    "（缓存命中 ${lastCachedTokens * 100 / lastPromptTokens}%）" else ""
                emit(AgentEvent.Notice("上下文已用 $lastPromptTokens tokens$hit，接近上限时会自动压缩。"))
            }
        }
        EngineLog.log("run", "end session=$sessionId iterations=$iterations")
        repo.touchSession(sessionId)
    }.flowOn(Dispatchers.IO)

    /**
     * 「继续」：不新增用户消息，让模型沿着最后一条助手消息往下写。
     *
     * 为什么不走 send("继续")：那会在历史里留下一条无意义的用户消息，
     * 而且下一轮模型容易把它当成新话题重答一遍。
     */
    fun resume(sessionId: Long): Flow<AgentEvent> = run(sessionId, "", emptyList(), appendUser = false)

    /** 本会话该用的模型档案：会话绑了就用绑定的，没绑（或档案已删）就跟随全局。 */
    private fun profileFor(sessionId: Long): ModelProfile {
        val id = repo.sessionModel(sessionId)
        if (id.isBlank()) return prefs.activeProfile
        return prefs.profiles.firstOrNull { it.id == id } ?: prefs.activeProfile
    }

    /**
     * 写文件类工具在弹审批框前的改动预览。
     *
     * 只对「会覆盖已有内容」的工具算 diff：新建文件没有对照物，展示意义不大；
     * 而 write/edit 覆盖的是用户可能很在意的东西，盲签的代价最高。
     */
    private fun writeDiffFor(name: String, argsJson: String, rt: dev.jishu.agent.core.ToolRuntime): String {
        if (name != "write" && name != "edit") return ""
        val args = safeOrNull("diff.args") { JSONObject(argsJson) } ?: return ""
        val path = args.optString("path").ifBlank { return "" }
        // diff 只是审批框里的「附赠信息」：算不出来就不显示，不能因此挡住工具执行
        return safeOrNull("diff.preview") {
            val f = dev.jishu.agent.tools.resolvePath(rt, path)
            if (!f.isFile || f.length() > 2_000_000) return ""
            val old = f.readText()
            val fresh = when (name) {
                "write" -> args.optString("content")
                else -> {
                    val o = args.optString("old")
                    val n = args.optString("new")
                    if (o.isEmpty() || !old.contains(o)) return ""
                    if (args.optBoolean("replace_all", false)) old.replace(o, n)
                    else old.replaceFirst(o, n)
                }
            }
            if (old == fresh) return ""
            DiffUtil.preview(old, fresh)
        } ?: ""
    }

    /** 这些工具即使只读也串行：它们通过共享状态回传图片或驱动界面。 */
    private val SERIAL_ONLY = setOf("screenshot", "ui_dump", "ui_action", "ui_find", "ui_status", "ui_guide", "ask_user")

    /** 只读工具的一次并发上限（见并行执行段注释） */
    private val MAX_PARALLEL_TOOLS = 12

    /**
     * 同工具 + 同关键参数「连续失败」几次后，直接拦下不再执行。
     *
     * 动机：模型被失败结果打回后最常见的坏行为是「原样重试」——同一条 command、
     * 同一个 path、同一个 url 再来一遍，把轮次和上下文全耗在死循环上。
     * Models.java 里给失败结果附加的 FAIL_HINT 只是软提示，模型经常无视；
     * 这里补一层硬闸：第 3 次同参调用直接不执行，并把拦截原因做成失败结果回给模型，
     * 逼它换参数/换路径/换工具，或者把卡点告诉用户。
     */
    private val FAIL_STREAK_LIMIT = 2

    /** 同参失败计数：key = 工具名 + 关键参数指纹，值 = 连续失败次数。成功一次即清零。 */
    private val failStreak = ConcurrentHashMap<String, Int>()

    /** 拦截结果的固定前缀。UI/日志/监督器可据此把「没真跑」和「跑失败了」区分开。 */
    private val BLOCK_MARK = "【机枢拦截】"

    private fun streakKey(name: String, argsJson: String): String =
        name + "\u0000" + keyArgOf(name, argsJson)

    /**
     * 执行前闸门：同工具 + 同关键参数已经连续失败到阈值，就不再真的跑一遍。
     *
     * 返回 null 表示放行；返回 ToolResult 表示拦下，调用方直接把它当作本次结果。
     * 拦截结果本身标 ok=false，模型下一轮会看到「已拦截」和替代建议，
     * 比让它第三次撞同一堵墙省一整轮往返与一轮上下文。
     */
    private fun gateRepeatedFailure(callId: String, name: String, argsJson: String): ToolResult? {
        val n = failStreak[streakKey(name, argsJson)] ?: 0
        if (n < FAIL_STREAK_LIMIT) return null
        val key = keyArgOf(name, argsJson).take(120)
        return ToolResult(
            callId = callId,
            name = name,
            ok = false,
            output = BLOCK_MARK + "$name 用同一参数已连续失败 $n 次，本次未执行。" +
                "同参重试不会改变结果。请改用别的参数/路径/工具，或把当前卡点告诉用户。" +
                if (key.isNotBlank()) "\n被拦参数：$key" else "",
        )
    }

    /** 成功清零、失败累加。key 与闸门完全一致。 */
    private fun noteStreak(name: String, argsJson: String, ok: Boolean) {
        val key = streakKey(name, argsJson)
        if (ok) failStreak.remove(key)
        else failStreak[key] = (failStreak[key] ?: 0) + 1
    }

    /** 单步暂停的最长等待：10 分钟没人理就当作放弃 */
    private val STEP_TIMEOUT_MS = 600_000L

    /**
     * 提取工具调用的「关键参数」——死磕检测用它判断「是不是在同一点反复失败」。
     * 与压缩摘要里的 keyArg 口径一致：取 path/command/url/text 第一个非空。
     */
    private fun keyArgOf(name: String, argsJson: String): String {
        val args = safeOrNull("diff.args") { JSONObject(argsJson) } ?: return ""
        return args.optString("path").ifBlank {
            args.optString("command").ifBlank {
                args.optString("url").ifBlank {
                    args.optString("text").ifBlank { "" }
                }
            }
        }
    }

    private fun previewOf(argsJson: String): String {
        val compact = argsJson.replace(Regex("\\s+"), " ")
        return if (compact.length > 160) compact.take(160) + "…" else compact
    }

    fun resetSessionAllowances() = sessionAllowed.clear()
}
