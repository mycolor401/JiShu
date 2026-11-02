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
) {
    fun toApiJson(): JSONObject = JSONObject().apply {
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
        content = capToolOutput(output).let { if (ok) it else it + FAIL_HINT },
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
 * 8000 字符约 5000 token，对单个工具结果足够；确实需要全文时，
 * 模型可以自己用 sh 重定向到文件再 read，不会丢信息。
 */
private const val TOOL_RESULT_MAX_CHARS = 8000

/** 工具失败(ok=false)时统一附加的换路硬引导，见 ToolResult.toToolMessage */
private const val FAIL_HINT =
    "\n\n（此路不通：换参数 / 换目录 / 换工具，别重复刚才同样的操作；" +
        "连续失败就先总结现状——缺什么、试过什么、建议怎么走——问用户，别死磕无限重试。）"

fun capToolOutput(text: String): String {
    if (text.length <= TOOL_RESULT_MAX_CHARS) return text
    val head = TOOL_RESULT_MAX_CHARS * 2 / 3
    val tail = TOOL_RESULT_MAX_CHARS - head
    val dropped = text.length - TOOL_RESULT_MAX_CHARS
    return buildString {
        append(text, 0, head)
        append("\n…（中间省略 ")
        append(dropped)
        append(" 字。需要全文就用 sh 重定向到文件，再 read 指定行范围）\n")
        append(text.substring(text.length - tail))
    }
}

/** Agent 向外抛的事件流，UI 只消费这个。 */
sealed class AgentEvent {
    data class AssistantDelta(val text: String) : AgentEvent()
    data class ReasoningDelta(val text: String) : AgentEvent()
    data class AssistantDone(val message: ChatMessage) : AgentEvent()
    data class ToolStarted(val name: String, val argsPreview: String) : AgentEvent()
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
    ) : AgentEvent()
    /** 单步模式下：一批工具执行完，等用户点「继续」再请求下一轮模型 */
    data object StepPaused : AgentEvent()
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
)

enum class ApprovalDecision { ALLOW_ONCE, ALLOW_SESSION, ALLOW_ALWAYS, DENY }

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
 * 单条工具结果进入模型上下文的字符上限。
 *
 * 为什么要截断：一次 `ui_dump` 整屏节点、`dumpsys`、`ls -lR` 的输出动辄上万字符，
 * 而这些内容一旦进入历史，之后每一轮请求都要跟着重发一遍 —— 一次大输出会长期抬高
 * 之后所有请求的 input 成本，还会挤占上下文导致提前压缩。
 *
 * 落库的原文不截断（用户回看卡片要看全），只在「发送给模型」这一层收口。
 */
const val TOOL_OUTPUT_SOFT_LIMIT = 6000

/**
 * 超长文本按「头 6 : 尾 4」保留，中段省略并注明省略量与总长度。
 * 保留尾部很重要：报错信息、命令汇总、计数结果几乎都在末尾，
 * 只保留头部会让模型看到一堆中间过程却拿不到结论。
 */
fun trimToolOutput(text: String, limit: Int = TOOL_OUTPUT_SOFT_LIMIT): String {
    if (limit <= 0 || text.length <= limit) return text
    val head = (limit * 6) / 10
    val tail = limit - head
    val omitted = text.length - head - tail
    val notice = "\n…（中间省略 $omitted 字符，原文共 ${text.length} 字符；需要细节请用 read 或把查询范围缩小）…\n"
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

/** 估算一段历史（只看真正会发出去的字段，reasoning 不上行） */
fun estimateHistoryTokens(msgs: List<ChatMessage>): Int {
    var n = 0
    for (m in msgs) {
        n += estimateTokens(m.content) + 4
        for (tc in m.toolCalls) n += estimateTokens(tc.name) + estimateTokens(tc.arguments) + 8
    }
    return n
}
