package dev.jishu.agent.core

import org.json.JSONArray
import org.json.JSONObject

/** 工具风险等级 —— 借鉴 TaiXu 的分级审批，但取消审批的粒度更贴合"真手机"。 */
enum class Risk { LOW, MEDIUM, HIGH }

enum class Role { SYSTEM, USER, ASSISTANT, TOOL }

data class ToolCall(
    val id: String,
    val name: String,
    val arguments: String,
)

data class ChatMessage(
    val role: Role,
    val content: String = "",
    val reasoning: String = "",
    val toolCalls: List<ToolCall> = emptyList(),
    val toolCallId: String? = null,
    val toolName: String? = null,
    /** 附带的图片本地路径；非空时 content 会序列化成 OpenAI 多模态数组 */
    val images: List<String> = emptyList(),
    /** 附带的非图片文件（持久化，重开会话后气泡里仍能看到文件名/大小） */
    val files: List<Attachment> = emptyList(),
    /** 仅 TOOL 消息有意义：这条工具结果是否成功（持久化，重开会话后卡片状态才不会错标） */
    val toolOk: Boolean = true,
    /** 仅 TOOL 消息有意义：执行耗时毫秒；持久化后重开会话仍能显示真实耗时 */
    val ms: Long = 0,
    /**
     * 仅 ASSISTANT 消息有意义：思考阶段耗时毫秒（首字到末字）。
     *
     * 为什么不复用 [ms]：`ms` 在 TOOL 消息上是「工具执行时长」，在 ASSISTANT 上是
     * 「整轮生成时长（含正文）」。思考块要单独显示「想了多久」，两个口径混在一个字段里
     * 会让时间线卡片在重开会话后显示互相矛盾的数字。所以单独开一列。
     */
    val reasoningMs: Long = 0,
    /**
     * 这条助手回复是哪个模型写的（短名，如 deepseek-chat）。
     * 空串 = 老数据 / 非助手消息。时间戳行里显示它，方便回头核对「当时用的是哪个模型」。
     */
    val model: String = "",
    /**
     * 本条助手回复的真实用量（服务端流式末尾回传的 usage）。
     *
     * promptTokens = 这次请求带上去的整段上下文；completionTokens = 本次生成（含思考/工具参数）；
     * cachedTokens = 其中命中前缀缓存的部分。全 0 表示端点没回传，界面按字数估算并标 ≈。
     * 这些只是本地统计，不进 [toApiJson]：发给模型只会浪费 token。
     */
    val promptTokens: Int = 0,
    val completionTokens: Int = 0,
    val cachedTokens: Int = 0,
    /** 本条回复的生成耗时（毫秒）：首个增量到流结束，用来算 tok/s；0 = 未知（老数据） */
    val genMs: Long = 0L,
    /** 落库时间（毫秒）。0 = 还没落库（流式中的临时对象）或老数据没有这列 */
    val createdAt: Long = 0L,
    /**
     * messages 表主键。0 表示这条消息没有落库（运行时注入的摘要头、临时拼的续写指令）。
     *
     * 为什么需要：上下文压缩改成「按水位线归档」之后，需要一个跨轮次稳定、且不受
     * 头部裁剪影响的锚点。条数下标不行——[dev.jishu.agent.store.SessionRepo] 会在会话
     * 超过 600 条时删掉最老的几条，下标整体前移，水位线就会指向错的消息。
     * 自增主键只增不减，删头部也不影响它标识「哪些消息已归档」。
     *
     * 不参与 [toApiJson]：id 是本地存储概念，发给模型只会浪费 token。
     */
    val id: Long = 0,
) {
    /**
     * @param echoReasoning 是否回传 reasoning_content。只对带 tool_calls 的助手消息生效：
     * DeepSeek 思考模式要求工具回合把上一轮的 reasoning_content 原样带回，
     * 不带的话模型看不到自己刚才的推理链，每轮工具返回后都要从头重新分析用户原话
     * （实测表现就是思考块反复复述同一段解读）。无工具调用的普通回复不回传——
     * 官方口径是忽略，且白烧 input token。个别端点不认这个字段会 400，
     * 调用方摘除重试并记住档案后传 false（见 OpenAiClient / Prefs）。
     */
    fun toApiJson(echoReasoning: Boolean = true): JSONObject = JSONObject().apply {
        put("role", role.name.lowercase())
        when (role) {
            Role.TOOL -> {
                put("content", content)
                put("tool_call_id", toolCallId ?: "")
            }
            Role.ASSISTANT -> {
                if (toolCalls.isEmpty()) {
                    put("content", content)
                } else {
                    if (echoReasoning && reasoning.isNotBlank()) put("reasoning_content", reasoning)
                    if (content.isNotBlank()) put("content", content) else put("content", JSONObject.NULL)
                    put("tool_calls", JSONArray().apply {
                        toolCalls.forEach { tc ->
                            put(JSONObject().apply {
                                put("id", tc.id)
                                put("type", "function")
                                put("function", JSONObject().apply {
                                    put("name", tc.name)
                                    put("arguments", tc.arguments.ifBlank { "{}" })
                                })
                            })
                        }
                    })
                }
            }
            else -> {
                // 有图片就转成多模态数组；一张都编不出来时退回纯文本，避免空 content 被端点拒绝
                if (images.isEmpty()) {
                    put("content", content)
                } else {
                    val parts = JSONArray()
                    if (content.isNotBlank()) {
                        parts.put(JSONObject().apply {
                            put("type", "text")
                            put("text", content)
                        })
                    }
                    var ok = 0
                    images.forEach { p ->
                        val url = Images.toDataUrl(p) ?: return@forEach
                        ok++
                        parts.put(JSONObject().apply {
                            put("type", "image_url")
                            put("image_url", JSONObject().apply { put("url", url) })
                        })
                    }
                    if (ok == 0) {
                        put("content", content.ifBlank { "[图片读取失败]" })
                    } else {
                        put("content", parts)
                    }
                }
            }
        }
    }
}

data class ToolSpec(
    val name: String,
    val description: String,
    val schema: JSONObject,
    val risk: Risk,
) {
    fun toApiJson(): JSONObject = JSONObject().apply {
        put("type", "function")
        put("function", JSONObject().apply {
            put("name", name)
            put("description", description)
            put("parameters", schema)
        })
    }
}

data class ToolResult(
    val callId: String,
    val name: String,
    val ok: Boolean,
    val output: String,
    val spilledTo: String? = null,
    /** 本次执行耗时（毫秒），用于时间线卡片展示与落库 */
    val ms: Long = 0,
) {
    fun toToolMessage(): ChatMessage = ChatMessage(
        role = Role.TOOL,
        // 进历史前统一截断：agent 循环每轮都把全部历史重发一遍，
        // 一条 logcat / cat 大文件级别的输出会让后续每一轮都多背几万 token，
        // 既拖慢首字延迟又烧钱，而模型基本不会回头翻中间那部分。
        // 失败时再附加「换路」硬引导：静态 prompt 说过模型未必听，干脆在每一次
        // 失败结果后面当场附一句，逼它换参数/换目录/换工具，别重复同样操作。
        content = capToolOutput(output).ifBlank { "（无输出）" }.let { if (ok) it else it + FAIL_HINT },
        toolCallId = callId,
        toolName = name,
        toolOk = ok,
        ms = ms,
    )
}

/**
 * 工具结果进历史前的统一截断。
 *
 * 为什么保留头尾而不是只留开头：命令输出的结论分布很固定——
 * 开头是摘要/表头，结尾是报错、退出状态、统计行，中间才是可省略的明细。
 * 砍中间对模型判断「这一步成没成」影响最小。
 *
 * 阈值与发送层共用 TOOL_OUTPUT_SOFT_LIMIT（见下方 trimToolOutput），
 * 不再单独维护一套常量 —— 两套阈值不一致会让同一段文本被反复裁剪。
 */
fun capToolOutput(text: String): String = trimToolOutput(text)

/** 工具失败(ok=false)时统一附加的换路硬引导，见 ToolResult.toToolMessage */
private const val FAIL_HINT =
    "\n\n（此路不通：换参数 / 换目录 / 换工具，别重复刚才同样的操作；" +
        "连续失败就先总结现状——缺什么、试过什么、建议怎么走——问用户，别死磕无限重试。）"

/** Agent 向外抛的事件流，UI 只消费这个。 */
sealed class AgentEvent {
    data class AssistantDelta(val text: String) : AgentEvent()
    data class ReasoningDelta(val text: String) : AgentEvent()
    data class AssistantDone(val message: ChatMessage) : AgentEvent()
    /**
     * 工具开始执行。
     *
     * [argsPreview] 是给界面看的参数摘要（会丢字段、只留一个键）；
     * [argsJson] 是原始参数，给「这个调用会不会把界面带离机枢」这类判断用——
     * 只看摘要会把 `{"action":"launch","package":"com.x"}` 压成包名，action 就没了。
     */
    data class ToolStarted(
        val name: String,
        val argsPreview: String,
        val argsJson: String = "",
    ) : AgentEvent()
    data class ToolFinished(val result: ToolResult) : AgentEvent()
    data class ApprovalNeeded(val request: ApprovalRequest) : AgentEvent()
    data class Notice(val text: String) : AgentEvent()
    data class Error(val message: String, val cause: String? = null) : AgentEvent()
    /**
     * 长任务进度：每进入主循环的一轮就报一次，UI 用它显示「第 N/M 轮 · 正在做什么」。
     *
     * 为什么不复用 Notice：Notice 是给人看的一句话提示（会被追加进消息流/瞬间消失），
     * 而进度需要被 UI 当作「可覆盖的当前状态」而不是历史条目，两者生命周期不同。
     */
    data class Progress(
        val iteration: Int,
        val maxIterations: Int,
        val label: String = "",
        /**
         * 本轮内已完成的步数（模型回复 + 每个工具执行各算一步）。
         *
         * 为什么需要：原先进度只在循环头报一次，一轮里跑 5 个工具 UI 都显示「第 3 轮」不动，
         * 用户看到的就是「重复好几步才推进」——实际引擎在干活，只是没把步级进度告诉界面。
         * UI 用 step / stepTotal 画「第 3 轮 · 步骤 2/5」，让每一小步都有反馈。
         */
        val step: Int = 0,
        /** 本轮预计总步数（工具批次数）；0 = 未知（流式产出中） */
        val stepTotal: Int = 0,
    ) : AgentEvent()
    /**
     * 用户的「插话」已被引擎接收，并作为一条正式用户消息注入当前任务。
     *
     * UI 收到这条后要做两件事：
     *  1. 把消息流里那条半透明的待发气泡转成正常的用户气泡（或直接移除待发项）；
     *  2. 从待发队列里删掉对应条目，避免回合结束时 drainPending 又发一遍。
     *
     * 为什么要有这个事件：插话原来只在 AppState 的 finally 里 drain，
     * 而 run() 是个几十轮的大循环，任务不结束就永远不会 drain ——
     * 用户看到的就是「下一步生效」根本没生效。现在引擎在每轮边界主动取并注入，
     * 必须回报一声，否则 UI 不知道那条气泡该撤了。
     */
    data class UserInjected(
        val text: String,
        val images: List<String> = emptyList(),
    ) : AgentEvent()
    /** 单步模式下：一批工具执行完，等用户点「继续」再请求下一轮模型 */
    data object StepPaused : AgentEvent()
    /**
     * 流式连接在完成前断开（网络断 / 服务端提前关流 / 首字节看门狗掐断假活）。
     * 用专用事件而不是靠 Notice 文本猜「点「继续」」四个字：文本一改入口就失效，
     * 事件能直接驱动 UI 在对话区显示带颜色的「继续」小字。断线前已产出的内容引擎已落盘。
     */
    data class StreamBroken(val reason: String) : AgentEvent()
    data object LoopEnd : AgentEvent()
}

data class ApprovalRequest(
    val token: Long,
    val toolName: String,
    val risk: Risk,
    val argsPreview: String,
    /**
     * 写文件类工具的改动预览（unified diff 风格，已按行裁剪）。
     *
     * 空串表示「这次改动没有可展示的对照」（新建文件、二进制、目标不存在等）。
     * 放在审批请求里而不是让 UI 自己算：只有引擎在审批那一刻才知道真实的目标路径与旧内容，
     * UI 层再读一次文件既可能读到已经被改过的内容，也会把 IO 带到主线程。
     */
    val diff: String = "",
    /**
     * 这条审批属于哪个会话。
     *
     * 用途：用户按「停止」只该撤回**当前会话**的待审批；不带这个字段的话
     * AppState 只能 clear() 清掉整条队列，把并行会话正在等的审批一起抹掉，
     * 那边引擎将永远卡在 await() 上（看着就是任务突然不动了）。
     * 默认 0 表示「来源未标注」，clear 时不按会话过滤。
     */
    val sessionId: Long = 0L,
    /**
     * 本次调用的命令前缀（仅 sh 工具、且命令是单条不含元字符时非空）。
     * UI 用它把「总是允许」显示成「总是允许「npm install」」，
     * 并决定授权记在命令前缀白名单上（比整个 sh 窄一档）。
     */
    val cmdPrefix: String? = null,
    /**
     * 取不到命令前缀时的**整条命令原文**（复合命令 / 危险命令）。
     *
     * 非空表示这次授权粒度是「这一条命令，逐字相同才命中」——
     * UI 据此把按钮显示成「总是允许这条命令」，而不是不给授权入口。
     * 为空且 [cmdPrefix] 也为空时，说明只能逐次确认（高危 shell 的工具级授权已禁用）。
     */
    val cmdExact: String? = null,
    /**
     * 完整参数文本（命令/正文原文 + 其余参数逐行），审批弹窗与中枢卡共用。
     *
     * [argsPreview] 只有 150 字符，长命令后半截看不见就要批——全文就是补这个。
     * 只活在审批 UI 内存里：不落日志、不进通知正文。超 32k 字符截断，
     * [fullArgsTotal] 记原始总长，UI 必须把截断标注出来。
     */
    val fullArgs: String = "",
    /** [fullArgs] 截断前的总字符数；大于 fullArgs.length 表示发生截断。 */
    val fullArgsTotal: Int = 0,
    /** 结构化摘要（动作/目标/权限/工作目录/来源会话），解析不到的行不出现。 */
    val facts: List<ApprovalFact> = emptyList(),
    /**
     * 点「总是允许 / 本会话」时实际记的授权范围说明；null = 没有可记的粒度，
     * 只能逐次确认。弹窗与中枢卡按钮旁必须把这个范围标出来，
     * 不能只写「总是允许」让用户猜放开了什么。
     */
    val grantLabel: String? = null,
)

/**
 * 审批裁决。[TIMEOUT] 与 [DENY] 严格区分：超时是「用户没处理」，
 * 不是「用户明确拒绝」——回给模型的文案不同，模型不该误判用户态度。
 */
enum class ApprovalDecision { ALLOW_ONCE, ALLOW_SESSION, ALLOW_ALWAYS, DENY, TIMEOUT }

/** 工具执行上下文：把 Android 侧能力注入给工具，保持工具实现本身尽量纯粹。 */
interface ToolRuntime {
    val filesDir: java.io.File
    val cacheDir: java.io.File
    val sessionId: Long

    /** 应用级 Context（只读用途：查无障碍状态、跳系统设置页、发通知等）。 */
    val appCtx: android.content.Context

    /**
     * 工具想「给模型看一眼」的图片（截图等）。
     * 引擎在一批工具执行完后把这些图作为一条 USER 消息插进上下文，视觉模型才能真正看到；
     * 纯文本模型会忽略图片，因此工具返回里也要写清文字信息。
     */
    val outImages: MutableList<String>

    fun shell(command: String, useRoot: Boolean, timeoutSec: Int, workdir: String?): ShellOutcome
    fun saveCheckpoint(path: String)
}

data class ShellOutcome(
    val code: Int,
    val stdout: String,
    val stderr: String,
    val timedOut: Boolean,
)

/**
 * 发请求前的历史清洗。
 *
 * OpenAI 兼容端点有一条硬约束：带 `tool_calls` 的 assistant 消息后面，必须紧跟覆盖
 * 全部 `tool_call_id` 的 tool 消息。进程被杀、用户中断、流式解析失败时，很容易只落下
 * assistant 而丢掉 tool 结果 —— 这条残缺记录不会只影响当次，它会被持久化进会话，
 * 之后每次请求都返回 400（`insufficient tool messages following tool_calls message`），
 * 整段会话直接报废。
 *
 * 处理方式：
 *  - 残缺的 tool_calls 整体剥掉，assistant 的文本内容保留；
 *  - 因此变成孤立的 tool 消息一并丢弃（单独发 role=tool 同样非法）。
 */
fun sanitizeHistory(msgs: List<ChatMessage>): List<ChatMessage> {
    val out = ArrayList<ChatMessage>(msgs.size)
    var i = 0
    while (i < msgs.size) {
        val m = msgs[i]
        when {
            m.role == Role.ASSISTANT && m.toolCalls.isNotEmpty() -> {
                val ids = m.toolCalls.map { it.id }.toSet()
                var j = i + 1
                val answered = HashSet<String?>()
                while (j < msgs.size && msgs[j].role == Role.TOOL) {
                    answered.add(msgs[j].toolCallId)
                    j++
                }
                if (answered.containsAll(ids)) {
                    out.add(m)
                    // 工具结果进上下文前统一做发送层截断（落库的原文保持完整，随时能回看）
                    for (k in i + 1 until j) {
                        val t = msgs[k]
                        out.add(if (t.role == Role.TOOL) t.copy(content = trimToolOutput(t.content)) else t)
                    }
                } else if (m.content.isNotBlank()) {
                    out.add(m.copy(toolCalls = emptyList()))
                }
                // 残缺：紧跟其后的 tool 消息随残缺 tool_calls 一起丢弃
                i = j
            }
            m.role == Role.TOOL -> {
                val prev = out.lastOrNull()
                val paired = prev != null && prev.role == Role.ASSISTANT &&
                    prev.toolCalls.any { it.id == m.toolCallId }
                if (paired) out.add(m.copy(content = trimToolOutput(m.content)))
                i++
            }
            else -> {
                out.add(m)
                i++
            }
        }
    }
    return out
}

/**
 * 严格模式清洗：只保留纯文本对话，把所有工具调用痕迹全部剥掉。
 *
 * 为什么还需要在 [sanitizeHistory] 之后再补一层：上面那层只修「孤立」的 tool_calls /
 * tool 消息，但各兼容端点对工具序列的额外约束并不统一（重复 call_id、并行调用与结果的
 * 顺序不符、把 tool 结果紧跟到 user 消息之后……），照样可能整段 400。而这类的要命之处
 * 在于：残缺记录会被持久化进会话，之后每次请求都撞同一个 400，整段会话直接报废。
 *
 * 所以这是最后一根救命稻草 —— 宁可让模型暂时看不到工具结果，也不能让会话打不开：
 *  - assistant 的 toolCalls 全部丢弃，文本保留；文本为空时补一句占位说明，避免空 content；
 *  - 所有 role=TOOL 的消息丢弃；
 *  - 调用方需自行向模型说明「工具结果被省略」，否则模型会以为工具没跑过而反复重试。
 */
fun sanitizeHistoryStrict(msgs: List<ChatMessage>): List<ChatMessage> {
    val out = ArrayList<ChatMessage>(msgs.size)
    for (m in sanitizeHistory(msgs)) {
        when (m.role) {
            Role.TOOL -> Unit
            Role.ASSISTANT ->
                if (m.toolCalls.isEmpty()) out.add(m)
                else out.add(m.copy(content = m.content.ifBlank { "（此步曾调用工具，结果已被省略）" }, toolCalls = emptyList()))
            else -> out.add(m)
        }
    }
    return out
}

/**
 * 降级重试专用历史：在 [sanitizeHistoryStrict] 的基础上，**明确告诉模型工具结果被剥离了**。
 *
 * 为什么必须补这一句：降级是静默的——请求体里的 TOOL 消息和 tool_calls 被整体剥掉，
 * 但模型看不到「被剥离」这件事。它只看到自己上一条说「我先把相关代码读全」，
 * 后面一个字的结果都没有，于是判断「没读成」，再说一遍同样的话、再调一次同样的工具。
 * 实测表现就是同一句「问题定位到一个点：drainPending 在回合结束时没有被调用」反复出现，
 * 越跑越久、越跑越贵，而任务原地不动。
 *
 * 说明直接并入已有的 SYSTEM 消息：不新增条目、不改变角色序列。
 * 不用「插一条 USER 提示」的写法——降级时历史里紧随 SYSTEM 后往往就是用户提问，
 * 再插一条 USER 会形成连续 USER，部分网关正因此拒收，那这次补救就白做了。
 */
fun degradedHistory(msgs: List<ChatMessage>): List<ChatMessage> {
    val out = sanitizeHistoryStrict(msgs).toMutableList()
    if (msgs.none { it.role == Role.TOOL }) return out // 本来就没工具结果，不必插话
    val strippedCalls = msgs.sumOf { if (it.role == Role.ASSISTANT) it.toolCalls.size else 0 }
    val strippedResults = msgs.count { it.role == Role.TOOL }
    val notice = "\n\n【系统提示·不是用户指令】上一批 $strippedCalls 次工具调用与 $strippedResults 条工具结果" +
        "因接口限制没能发送，已被临时省略。**不要因此重做已经做过的调查**：" +
        "你先前回复里已经写下的路径、行号、结论都仍然有效，只是对应的原始输出这次没带上。" +
        "请直接基于已有结论往下推进；只有在确实缺关键信息时才重新调工具，且要换工具或换参数，" +
        "别原样重复上一次调用。"
    // 合并进已有的 SYSTEM，而不是新增一条 USER 消息：
    // 降级本身就是「请求已被拒收」的补救，此刻绝不能改变角色序列。若插一条 USER，
    // 紧随其后的可能就是原历史的 USER 提问，形成连续 USER —— 部分网关正是因此拒收，
    // 那这次降级就白做了，还多烧一次请求。追加进 SYSTEM 不动条数、不动序列，零风险。
    val sysIdx = out.indexOfFirst { it.role == Role.SYSTEM }
    if (sysIdx < 0) {
        // 没有 SYSTEM（理论上不会发生，引擎每轮都放一条）时退化为在最前面插一条
        return (mutableListOf(ChatMessage(Role.SYSTEM, notice.trim())) + out).toMutableList()
    }
    out[sysIdx] = out[sysIdx].copy(content = out[sysIdx].content + notice)
    return out
}

/**
 * 单条工具结果进入模型上下文的字符上限。
 *
 * 为什么要截断：一次 `ui_dump` 整屏节点、`dumpsys`、`ls -lR` 的输出动辄上万字符，
 * 而这些内容一旦进入历史，之后每一轮请求都要跟着重发一遍 —— 一次大输出会长期抬高
 * 之后所有请求的 input 成本，还会挤占上下文导致提前压缩。
 *
 * 落库的原文不截断（用户回看卡片要看全），只在「发送给模型」这一层收口。
 */
const val TOOL_OUTPUT_SOFT_LIMIT = 8000

/**
 * 截断提示的固定前缀。
 *
 * 截断会经过多层（运行时采集 → 工具落盘 → 发送前清洗），各层阈值若不一致，
 * 同一段文本会被反复裁剪、叠加多条省略提示，既浪费 token 又让模型误判「内容不全」。
 * 现在所有层共用一个阈值，并用这个标记做幂等判断：已经截过的文本不再截第二次。
 */
const val TRUNC_NOTICE_MARK = "…（已截断"

/**
 * 超长文本按「头 6 : 尾 4」保留，中段省略并注明省略量与总长度。
 * 保留尾部很重要：报错信息、命令汇总、计数结果几乎都在末尾，
 * 只保留头部会让模型看到一堆中间过程却拿不到结论。
 *
 * 幂等：文本里已带 TRUNC_NOTICE_MARK 说明上游截过，直接原样返回。
 */
fun trimToolOutput(text: String, limit: Int = TOOL_OUTPUT_SOFT_LIMIT): String {
    if (limit <= 0 || text.length <= limit || text.contains(TRUNC_NOTICE_MARK)) return text
    val head = (limit * 6) / 10
    val tail = limit - head
    val omitted = text.length - head - tail
    val notice = "\n$TRUNC_NOTICE_MARK，中段省略 $omitted 字符，原文共 ${text.length} 字符；" +
        "需要细节请用 read 或把查询范围缩小）…\n"
    return text.substring(0, head) + notice + text.substring(text.length - tail)
}

/**
 * 粗估 token 数（无分词器可用时的保守估算）。
 *
 * 中文约 1.5 字符/token，英文与代码约 3-4 字符/token。
 * 之前统一用 `length / 2`：对英文偏保守（好），但对中文是**低估**——
 * 一段 3000 字的对话实际约 2000 token，旧算法只算 1500，
 * 预算判断偏晚，容易被端点用 400 顶回来，和「宁可高估」的初衷相反。
 * 现在按字符类别分开算：CJK 记 2/3 token，其余记 1/3 token，只向上取整。
 */
fun estimateTokens(text: String): Int {
    if (text.isEmpty()) return 0
    var wide = 0
    for (ch in text) {
        // 0x2E80 之后基本是中日韩文字、全角标点、emoji 区，按宽字符计
        if (ch.code >= 0x2E80) wide++
    }
    val narrow = text.length - wide
    return ((wide * 2 + narrow) / 3).coerceAtLeast(1)
}

/** 估算一段历史（只看真正会发出去的字段；reasoning 只在带 tool_calls 时回传，见 toApiJson） */
fun estimateHistoryTokens(msgs: List<ChatMessage>): Int {
    var n = 0
    for (m in msgs) {
        n += estimateTokens(m.content) + 4
        if (m.role == Role.ASSISTANT && m.toolCalls.isNotEmpty()) n += estimateTokens(m.reasoning)
        for (tc in m.toolCalls) n += estimateTokens(tc.name) + estimateTokens(tc.arguments) + 8
    }
    return n
}
