package dev.jishu.agent.core

/**
 * 记忆宫殿·自动沉淀：素材构造 + 模型输出解析 + 候选过滤。
 *
 * 与 SessionTitle 同一套拆分思路：有判断逻辑的部分全部做成纯函数（无 Android 依赖，
 * 可 JVM 单测），真正发请求的那一截在 OpenAiClient.generateMemoryExtraction，
 * 触发与落库在 AppState.autoExtractMemory。
 *
 * 提炼原则（保守优先）：
 *  - 只记稳定事实：偏好 / 习惯 / 人际关系 / 长期项目约定；
 *  - 不记临时任务进度、一次性情绪、健康医疗、财务数字、密码密钥证件号；
 *  - 规则层兜底：模型不听话输出了敏感内容，[isSensitiveMemory] 再拦一道。
 */

/** 一条待入库的候选记忆（还没经过与现有记忆的去重）。 */
data class MemoryCandidate(val key: String, val value: String, val kind: String = "fact")

/**
 * 把会话消息压成给模型看的提炼素材。
 *
 * 与 buildTitleSource 的两点不同：
 *  - **从尾部往前取**：标题要的是「这个会话在干嘛」（开头最准），
 *    提炼要的是「聊到最后确认下来的事实」（结论往往在后面）；
 *  - 预算更大（4000 字）：标题只需一句话主题，提炼需要看到事实的上下文。
 *
 * SYSTEM / TOOL 不进素材（内置规则与工具日志是纯噪音）；
 * 引擎注入的看图消息也不进（那不是用户说的话）。
 */
fun buildExtractSource(
    msgs: List<ChatMessage>,
    perMsg: Int = 500,
    maxTotal: Int = 4000,
): String {
    val picked = ArrayDeque<String>()
    var used = 0
    for (m in msgs.asReversed()) {
        val line = when (m.role) {
            Role.USER -> {
                val t = m.content.trim()
                if (t.isEmpty() || isInjectedImageNote(t)) continue
                "用户：" + clipForExtract(t, perMsg)
            }
            Role.ASSISTANT -> {
                val t = m.content.trim()
                if (t.isEmpty()) continue
                "助手：" + clipForExtract(t, perMsg)
            }
            else -> continue
        }
        // 预算在「加入前」判：尾部优先，超预算就停止收更老的消息。
        // 不能先收完再 take(maxTotal)——那会把最重要的尾部截掉半句。
        if (used + line.length + 1 > maxTotal && picked.isNotEmpty()) break
        picked.addFirst(line)
        used += line.length + 1
    }
    return picked.joinToString("\n")
}

private fun clipForExtract(s: String, cap: Int): String =
    if (s.length <= cap) s else s.take(cap).trimEnd() + "…"

/**
 * 提炼用的系统提示。
 *
 * 输出格式刻意用「[类别] 名字 = 内容」的行文本而不是 JSON：
 *  - 行格式解析不需要 org.json，纯函数可以直接 JVM 单测；
 *  - 模型输出 JSON 时爱包代码块 / 加注释，行格式坏一行只丢一行，不会整包报废。
 */
fun memoryExtractSystemPrompt(existingKeys: List<String>): String = buildString {
    append("你在从一段对话里提炼值得长期记住的用户事实。只记稳定的信息：\n")
    append("- preference：用户的偏好与习惯（口味、作息、常用做法、称呼）\n")
    append("- fact：稳定的客观事实（设备、环境、人际关系、常用账号名——不含任何密码/密钥）\n")
    append("- project：长期项目的关键约定（路径、命名、流程决定）\n")
    append("禁止记录：临时任务进度、一次性情绪、健康/医疗、财务数字、密码/密钥/证件号、任何猜测。\n")
    append("输出格式：每行一条「[类别] 记忆名 = 一句话内容」，最多 3 条。\n")
    append("更新已有事实时复用原记忆名（同名覆盖）。没有值得记的就只输出「无」。\n")
    append("不要解释、不要 markdown、不要代码块。\n")
    if (existingKeys.isNotEmpty()) {
        append("已有记忆名：")
        append(existingKeys.takeLast(40).joinToString("、"))
        append('\n')
    }
}

/**
 * 行格式：`- [kind] key = value`，前缀列表符 / 类别方括号都可缺省。
 * key 2~60 字、value 4~600 字直接在正则里封顶——超长的行说明模型没按约定输出，
 * 整行丢弃比截断入库安全（截断可能把「不要记 X」截成「X」）。
 */
private val EXTRACT_LINE = Regex(
    "^\\s*(?:[-*•]\\s*)?(?:\\[\\s*(preference|fact|project|other)\\s*]\\s*)?(.{2,60}?)\\s*[=＝]\\s*(.{4,600})\\s*$",
    RegexOption.IGNORE_CASE,
)

/**
 * 把模型输出解析成候选列表。
 *
 * 容错点：代码块围栏、加粗星号、反引号、「无 / NONE」、同 key 重复（保留最后一条）。
 * 解析不出任何合法行时返回空列表——调用方据此决定「这轮没什么可记」。
 */
fun parseMemoryExtraction(raw: String, maxItems: Int = 3): List<MemoryCandidate> {
    if (raw.isBlank()) return emptyList()
    val out = LinkedHashMap<String, MemoryCandidate>()
    for (line in raw.lines()) {
        var t = line.trim()
        if (t.isEmpty()) continue
        if (t == "无" || t.equals("NONE", ignoreCase = true)) continue
        if (t.startsWith("```")) continue
        // 模型爱加的装饰：**加粗**、`等宽`。只删装饰符本身，不动内容。
        t = t.replace("**", "").replace("`", "")
        val m = EXTRACT_LINE.matchEntire(t) ?: continue
        val kind = m.groupValues[1].ifBlank { "fact" }.lowercase()
        val key = m.groupValues[2].trim().trim('[', ']', '【', '】', '"', '\'', '“', '”')
        val value = m.groupValues[3].trim()
        if (key.length < 2 || value.length < 4) continue
        out[key] = MemoryCandidate(key, value, kind)
        if (out.size >= maxItems) break
    }
    return out.values.toList()
}

/**
 * 敏感内容拦截（规则层兜底，提示词已禁但模型可能不听话）。
 *
 * 宁可误杀不可漏放：这些词出现在记忆名或内容里就整条不记。
 * 用户真想记可以手动 memory save——那是显式意图，不经过这道闸。
 */
private val SENSITIVE_RE = Regex(
    "密码|password|passwd|token|api[ _-]?key|secret|credential|身份证|银行卡|信用卡|卡号|" +
        "余额|存款|工资|薪资|月薪|年薪|病历|诊断|处方|抑郁|焦虑症|艾滋|癌|肿瘤|怀孕|月经|例假",
    RegexOption.IGNORE_CASE,
)

fun isSensitiveMemory(key: String, value: String): Boolean =
    SENSITIVE_RE.containsMatchIn(key) || SENSITIVE_RE.containsMatchIn(value)

/**
 * 候选过滤：敏感的丢；与现有记忆「同名同内容」的丢（重复入库只会白改 mtime）；
 * 同名不同内容的保留——MemoryStore.save 同名覆盖，这正是「新事实覆盖旧事实」。
 */
fun filterCandidates(
    candidates: List<MemoryCandidate>,
    existing: List<MemoryStore.Entry>,
): List<MemoryCandidate> =
    candidates
        .filter { !isSensitiveMemory(it.key, it.value) }
        .filter { c -> existing.none { it.key == c.key && it.value == c.value } }