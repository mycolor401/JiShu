package dev.jishu.agent.core

/**
 * 会话任务的纯逻辑：步骤编解码、状态机、进度统计。
 *
 * 刻意不依赖 org.json —— JVM 单测里 org.json 是抛 Stub 的占位实现，一调用就崩。
 * 用「状态<TAB>标题」的纯文本行格式落库，既能在 JVM 直接测，也方便模型和人直接读。
 */
enum class StepState(val key: String, val label: String) {
    PENDING("pending", "待做"),
    RUNNING("running", "进行中"),
    DONE("done", "完成"),
    FAILED("failed", "失败");

    companion object {
        /** 宽松解析：模型可能写 doing / completed / 中文，统一收敛到四态 */
        fun of(raw: String?): StepState = when (raw?.trim()?.lowercase()) {
            "running", "doing", "in_progress", "start", "started", "进行中" -> RUNNING
            "done", "ok", "success", "completed", "complete", "finish", "完成" -> DONE
            "failed", "fail", "error", "失败" -> FAILED
            else -> PENDING
        }
    }
}

/**
 * 一步。startedAt/finishedAt 由 applyStepUpdate 自动记，detail 由 Agent 通过 task_update 写入
 * （这步做了什么、失败原因），UI 点开步骤时展示。
 */
data class TaskStep(
    val title: String,
    val state: StepState = StepState.PENDING,
    val startedAt: Long? = null,
    val finishedAt: Long? = null,
    val detail: String? = null,
) {
    /** 本步耗时；还在跑或没记到时间时为 null */
    val durationMs: Long?
        get() = if (startedAt != null && finishedAt != null) finishedAt - startedAt else null
}

data class TaskItem(
    val id: Long,
    val title: String,
    val steps: List<TaskStep>,
    val createdAt: Long,
    val updatedAt: Long,
) {
    val total: Int get() = steps.size
    val doneCount: Int get() = steps.count { it.state == StepState.DONE }
    val failedCount: Int get() = steps.count { it.state == StepState.FAILED }

    /** 0..1，按已完成步骤算；失败步骤不计入进度 */
    val progress: Float get() = if (total == 0) 0f else doneCount.toFloat() / total

    /** 每一步都已有结论（完成或失败），任务不再需要用户盯着 */
    val finished: Boolean
        get() = total > 0 && steps.all { it.state == StepState.DONE || it.state == StepState.FAILED }

    val progressText: String get() = "$doneCount/$total"

    /** 当前该做的那一步的序号（0-based，-1 表示没有）；用序号而不是凭标题反查，重复标题也不会错位 */
    val currentIndex: Int
        get() {
            val running = steps.indexOfFirst { it.state == StepState.RUNNING }
            return if (running >= 0) running else steps.indexOfFirst { it.state == StepState.PENDING }
        }

    /** 当前该做的那一步；全部有结论时为 null */
    val current: TaskStep?
        get() = if (currentIndex >= 0) steps[currentIndex] else null

    /** 卡片标题行的状态词 */
    val statusText: String
        get() = when {
            steps.isEmpty() -> "无步骤"
            failedCount > 0 && finished -> "有 $failedCount 步失败"
            finished -> "已完成"
            current?.state == StepState.RUNNING -> "进行中"
            else -> "待开始"
        }

    /** 任务首次开跑的时间；没有任何步骤记到时间时为 null */
    val startedAt: Long? get() = steps.firstNotNullOfOrNull { it.startedAt }

    /** 全部有结论时的最后完成时间；进行中为 null */
    val finishedAt: Long?
        get() = if (finished) steps.mapNotNull { it.finishedAt }.maxOrNull() else null

    /** 任务总耗时（首步开始 → 末步结束）；进行中或没记到时间为 null */
    val durationMs: Long?
        get() {
            val s = startedAt ?: return null
            val e = finishedAt ?: return null
            return e - s
        }

    /** 总耗时的人话版，如「3分12秒」；没有可算的耗时为 null */
    val durationText: String? get() = durationMs?.let { TaskLogic.formatDuration(it) }
}

object TaskLogic {
    private const val SEP = '\t'

    /**
     * 步骤列表 → 落库文本。格式：状态<TAB>标题<TAB>开始时间<TAB>结束时间<TAB>Base64(详情)
     * 标题里的换行和 TAB 必须压平，否则会多出一行假步骤或串列；
     * 详情是自由文本（含换行/TAB），Base64 编码后单行安全存放。
     */
    fun encodeSteps(steps: List<TaskStep>): String =
        steps.joinToString("\n") { s ->
            listOf(
                s.state.key,
                s.title.replace('\n', ' ').replace('\r', ' ').replace(SEP, ' ').trim(),
                s.startedAt?.toString() ?: "",
                s.finishedAt?.toString() ?: "",
                s.detail?.let { b64(it) } ?: "",
            ).joinToString(SEP.toString())
        }

    /**
     * 落库文本 → 步骤列表。
     * 兼容旧格式（只有「状态<TAB>标题」两列）：缺的列按 null 处理，不会丢步骤也不会崩。
     */
    fun decodeSteps(raw: String?): List<TaskStep> {
        if (raw.isNullOrBlank()) return emptyList()
        return raw.split('\n').mapNotNull { line ->
            val t = line.trim()
            if (t.isEmpty()) return@mapNotNull null
            val p = t.split(SEP)
            // 兼容最旧的格式：整行没有 TAB，就是标题（待做态）
            if (p.size == 1) return@mapNotNull TaskStep(p[0].trim())
            val title = p[1].trim()
            if (title.isEmpty()) return@mapNotNull null
            TaskStep(
                title = title,
                state = StepState.of(p[0]),
                startedAt = p.getOrNull(2)?.toLongOrNull(),
                finishedAt = p.getOrNull(3)?.toLongOrNull(),
                detail = p.getOrNull(4)?.takeIf { it.isNotEmpty() }?.let { unb64(it) },
            )
        }.filter { it.title.isNotEmpty() }
    }

    /**
     * 按 1-based 序号改某一步的状态，顺带自动记时间和详情。
     * 越界返回 null —— 让工具回一句明确的错误，而不是静默改错行。
     *
     * 时间规则：首次离开「待做」就记 startedAt，之后不再覆盖；
     * 只有终态（完成/失败）记 finishedAt，回退到进行中/待做时清掉，避免算出负耗时。
     */
    fun applyStepUpdate(
        steps: List<TaskStep>,
        index1Based: Int,
        state: StepState,
        detail: String? = null,
    ): List<TaskStep>? {
        if (index1Based < 1 || index1Based > steps.size) return null
        val now = System.currentTimeMillis()
        val terminal = state == StepState.DONE || state == StepState.FAILED
        return steps.mapIndexed { i, s ->
            if (i != index1Based - 1) s else s.copy(
                state = state,
                startedAt = s.startedAt ?: now,
                finishedAt = if (terminal) now else null,
                detail = detail?.takeIf { it.isNotBlank() } ?: s.detail,
            )
        }
    }

    /** 详情文本 → 单行安全串（UTF-8 Base64，无换行） */
    private fun b64(s: String): String =
        java.util.Base64.getEncoder().encodeToString(s.toByteArray(Charsets.UTF_8))

    /** Base64 串 → 原文；解析失败返回 null，绝不让坏数据炸掉整个任务 */
    private fun unb64(s: String): String? =
        runCatching { String(java.util.Base64.getDecoder().decode(s), Charsets.UTF_8) }.getOrNull()

    /** 毫秒 → 人话：45秒 / 3分12秒 / 1小时05分 */
    fun formatDuration(ms: Long): String = when {
        ms < 0 -> "-"
        ms < 60_000 -> "${ms / 1000}秒"
        ms < 3_600_000 -> "${ms / 60_000}分${(ms % 60_000) / 1000}秒"
        else -> "${ms / 3_600_000}小时${(ms % 3_600_000) / 60_000}分"
    }

    private val BULLET = Regex("""^\s*(?:\(?\d{1,2}[.、)]|[-*•—])\s*""")

    /**
     * 模型给的步骤大多是「1. 打开微信」这种带编号的多行文本。
     * 这里去掉编号/项目符号，交给上层用纯字符串输入，模型比写 JSON 数组更不容易出错。
     */
    fun parseStepList(raw: String): List<String> =
        raw.split('\n')
            .map { it.replace(BULLET, "").trim() }
            .filter { it.isNotEmpty() }
            .map { if (it.length > 80) it.take(80) + "…" else it }
            .take(12)

    /** 给模型看的进度摘要（工具返回、系统提示注入共用一套口径） */
    fun render(task: TaskItem): String = buildString {
        append("［任务 #").append(task.id).append("］").append(task.title)
        append("（").append(task.statusText).append(" · ").append(task.progressText).append("）")
        task.steps.forEachIndexed { i, s ->
            append('\n').append(if (s.state == StepState.DONE) "✔" else if (s.state == StepState.FAILED) "✘" else if (s.state == StepState.RUNNING) "▶" else "○")
            append(' ').append(i + 1).append(". ").append(s.title)
        }
    }
}
