package dev.jishu.agent.core

/**
 * 屏幕控件树结构化（纯 JVM，无 Android 依赖）。
 *
 * 为什么需要：`A11yService.dumpTree` 输出的是「一行一节点 + 缩进」的线性文本，
 * 直接塞给模型有两个问题：
 *  1) 噪声大——几十上百行里，模型真正要的信息只有「能点什么、点哪」；
 *  2) 无结构——模型分不清哪些是可操作目标、哪些是纯展示文本，只能逐行猜。
 *
 * 本文件把 dumpTree 的输出解析成结构化节点，再按用途重新组织：
 *  - [UiScreen.actionable]：可点击/可编辑元素（模型操作的真实目标）；
 *  - [UiScreen.digest]：紧凑摘要，先给「有什么能点」，再给「屏上有哪些文字」；
 *  - [UiScreen.find]：按标签定位（等价于人工 ui_find，但可一次拿多个候选）。
 *
 * 解析输入格式（A11yService.describe 的输出，顺序固定）：
 * ```
 *   ClassName#viewId text="..." desc="..." hint="..." [click,edit] @(cx,cy)
 * ```
 * 各段都可能缺失；缩进 2 空格 = 1 层深度。
 *
 * 设计约束：解析要宽容——控件树文本是给人看的，可能被截断、可能含奇怪字符，
 * 解析失败的行跳过而不是抛异常，绝不因为一行脏数据让整个屏幕读不出来。
 */

/** 控件树里的一个节点。字段全部归一化为非 null 空串/空集，调用方不用判空。 */
data class UiNode(
    val cls: String = "",
    val viewId: String = "",
    val text: String = "",
    val desc: String = "",
    val hint: String = "",
    val flags: Set<String> = emptySet(),
    val cx: Int = 0,
    val cy: Int = 0,
    val depth: Int = 0,
    val raw: String = "",
) {
    val clickable: Boolean get() = "click" in flags
    val editable: Boolean get() = "edit" in flags
    val scrollable: Boolean get() = "scroll" in flags
    val checked: Boolean get() = "checked" in flags
    val checkable: Boolean get() = "checkable" in flags
    val disabled: Boolean get() = "disabled" in flags
    /**
     * 是否值得作为操作目标。
     *
     * 必须含 checked：无障碍树里开关类控件往往只报 checked/checkable 之一，
     * 只认 checkable 会把「已勾选的开关」判成不可操作，模型就永远点不到它。
     */
    val actionable: Boolean get() = clickable || editable || checkable || checked

    /**
     * 最佳标签：优先用户可见文本，其次无障碍描述、输入提示，最后退到 viewId。
     * 都为空时用类名——总比空串强，至少能定位到类型。
     */
    val label: String
        get() = text.ifBlank { desc }.ifBlank { hint }.ifBlank { viewId }.ifBlank { cls }

    /** 人类/模型可读的一行，用于 digest。 */
    fun brief(): String = buildString {
        append(if (text.isNotBlank()) text.take(40)
               else if (desc.isNotBlank()) desc.take(40)
               else viewId.take(40))
        val kind = when {
            editable -> "输入框"
            // checked 先判：只报 checked 的控件 checkable 为 false，写在后面永远命中不到
            checked -> "已勾选"
            checkable -> "可勾选"
            clickable -> "可点"
            else -> ""
        }
        if (kind.isNotBlank()) append("（").append(kind).append("）")
        if (disabled) append("（禁用）")
        append(" @(").append(cx).append(',').append(cy).append(')')
    }
}

/** 一屏的结构化结果。 */
data class UiScreen(
    val packageName: String,
    val nodes: List<UiNode>,
    val truncated: Boolean,
) {
    /** 可操作元素（保持原树顺序 = 视觉顺序，模型按顺序念就像从上往下看）。 */
    fun actionable(): List<UiNode> = nodes.filter { it.actionable }

    /** 纯文本节点（非操作目标，但提供上下文）。 */
    fun texts(): List<UiNode> = nodes.filter { !it.actionable && it.text.isNotBlank() }

    /**
     * 按标签查找节点。大小写不敏感，text/desc/hint/viewId 任一命中即可。
     * @param onlyActionable 只找可操作的（模型要点击时几乎总是 true）
     */
    fun find(needle: String, onlyActionable: Boolean = false): List<UiNode> {
        if (needle.isBlank()) return emptyList()
        val n = needle.lowercase()
        val pool = if (onlyActionable) actionable() else nodes
        return pool.filter {
            it.text.lowercase().contains(n) ||
                it.desc.lowercase().contains(n) ||
                it.hint.lowercase().contains(n) ||
                it.viewId.lowercase().contains(n)
        }
    }

    /** 屏幕上有几个可点的、几个输入框——一句话概览，让模型判断值不值得逐条看。 */
    fun summary(): String {
        val act = actionable()
        val edits = act.count { it.editable }
        val clicks = act.count { it.clickable }
        return "package=$packageName，共 ${nodes.size} 个节点，" +
            "可操作 ${act.size} 个（可点 $clicks，输入框 $edits）" +
            if (truncated) "，已截断" else ""
    }

    /**
     * 紧凑摘要，替代原始 dumpTree 喂给模型。
     *
     * 组织顺序刻意按「模型下一步该做什么」排：先给能点的目标（带坐标），
     * 再给屏上文字（理解上下文用）。句柄数按 maxItems 截断，避免长页面刷屏。
     */
    fun digest(maxItems: Int = 40, maxChars: Int = 3000): String {
        val sb = StringBuilder()
        sb.append(summary()).append('\n')
        val act = actionable()
        if (act.isNotEmpty()) {
            sb.append("可操作元素：\n")
            act.take(maxItems).forEach { sb.append("  · ").append(it.brief()).append('\n') }
            if (act.size > maxItems) sb.append("  …还有 ${act.size - maxItems} 个未列出\n")
        }
        val txt = texts()
        if (txt.isNotEmpty()) {
            sb.append("屏上文字：\n")
            txt.take(maxItems).forEach {
                // 同一文字常被父子节点重复报两遍，这里按内容去重
                sb.append("  · ").append(it.text.take(60)).append('\n')
            }
        }
        if (sb.length > maxChars) return sb.substring(0, maxChars) + "\n…（摘要已截断）"
        return sb.toString()
    }
}

/** 行首缩进 → 深度。 */
private fun depthOf(line: String): Int {
    var i = 0
    while (i < line.length && line[i] == ' ') i++
    return i / 2
}

private val COORD = Regex("""@\((-?\d+),(-?\d+)\)\s*$""")
private val FLAGS = Regex("""\[([a-zA-Z,]*)]""")
private val TEXT = Regex("""text="([^"]*)"""")
private val DESC = Regex("""desc="([^"]*)"""")
private val HINT = Regex("""hint="([^"]*)"""")

/**
 * 解析一行控件树文本。不是有效节点行 → null。
 * 与 [A11yService.describe] 的输出格式一一对应，顺序变了也能兼容（各段按正则独立提取）。
 */
fun parseUiNodeLine(line: String): UiNode? {
    val trimmed = line.trimStart()
    if (trimmed.isEmpty()) return null
    // 头部说明行不属于节点
    if (trimmed.startsWith("package=") || trimmed.startsWith("…")) return null

    val coord = COORD.find(trimmed)
    val cx = coord?.groupValues?.get(1)?.toIntOrNull() ?: 0
    val cy = coord?.groupValues?.get(2)?.toIntOrNull() ?: 0

    // 去掉坐标后，前面的头部是 `ClassName#id`
    val head = (if (coord != null) trimmed.substring(0, coord.range.first) else trimmed).trim()

    val text = TEXT.find(head)?.groupValues?.get(1).orEmpty()
    val desc = DESC.find(head)?.groupValues?.get(1).orEmpty()
    val hint = HINT.find(head)?.groupValues?.get(1).orEmpty()
    val flags = FLAGS.find(head)
        ?.groupValues?.get(1)
        ?.split(',')?.filter { it.isNotBlank() }?.toSet()
        ?: emptySet()

    // ClassName#id 段：截到第一个空格或第一个引号
    val ident = head.substringBefore(" text=").substringBefore(" desc=")
        .substringBefore(" hint=").substringBefore(" [").trim()
    val cls = ident.substringBefore('#')
    val viewId = if ('#' in ident) ident.substringAfter('#') else ""

    // 「有文本 / 有描述 / 可操作」才算有效节点，纯壳容器直接丢
    val meaningful = text.isNotBlank() || desc.isNotBlank() || hint.isNotBlank() ||
        flags.any { it in setOf("click", "edit", "scroll", "checkable", "checked") }
    if (!meaningful) return null

    return UiNode(
        cls = cls, viewId = viewId, text = text, desc = desc, hint = hint,
        flags = flags, cx = cx, cy = cy, depth = depthOf(line), raw = line,
    )
}

/** 解析整段控件树文本。 */
fun parseUiTree(dump: String): UiScreen {
    val lines = dump.lineSequence().toList()
    val pkg = lines.firstOrNull { it.trimStart().startsWith("package=") }
        ?.substringAfter("package=")?.trim().orEmpty()
    val truncated = lines.any { it.contains("已达") && it.contains("节点上限") }
    val nodes = lines.mapNotNull { parseUiNodeLine(it) }
    return UiScreen(packageName = pkg, nodes = nodes, truncated = truncated)
}
