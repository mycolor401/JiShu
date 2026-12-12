package dev.jishu.agent.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.setValue
import dev.jishu.agent.core.TaskItem

/**
 * 会话内容领域（AppState 拆分第 9 块）：当前会话的消息、压缩水位线、任务清单。
 *
 * 这是拆分里最需要小心的一块——`messages` 被 30 处读写，`sessionId` 被 51 处引用。
 * 所以这里**只搬「会话内容本身」**，不含：
 * - 加载协程与防串台逻辑（留在 AppState，需要 repo + 会话切换顺序）
 * - 会话列表元数据（sessionMetas 及其刷新 Job，属于列表页而非当前会话）
 *
 * 字段都用 `private set` + 显式方法，避免外部随意整体替换列表把水位线搞乱。
 */
class SessionState {

    /** 当前会话 id；0 表示尚未打开任何会话 */
    var sessionId by mutableStateOf(0L)
        private set

    /**
     * 当前会话的界面消息列表。
     *
     * 用 mutableStateList 而不是普通 list：聊天页逐条 append，整体替换会让
     * LazyColumn 认为所有 item 都变了，滚动位置与动画全丢。
     */
    val messages = mutableStateListOf<UiMessage>()

    /**
     * 当前会话的归档摘要（模型侧只看得到它 + 之后的消息，原文仍在 messages 里）。
     *
     * 为什么不塞进 messages：压缩改成「水位线归档」后，摘要不再是落库的 SYSTEM 消息，
     * 它只是 sessions 表上的一个字段，界面读出来画成顶部一张卡片即可。
     */
    var compactDigest by mutableStateOf("")
        private set

    /** 已归档的最后一条消息 id；0 表示这条会话从未压缩过。界面用它标出摘要分界线 */
    var compactUpto by mutableStateOf(0L)
        private set

    /** 已归档的消息条数（仅用于摘要卡上显示「前 N 条已归档」） */
    var compactArchivedCount by mutableStateOf(0)
        private set

    /** 当前会话的任务清单（按创建顺序）。模型用 task_plan 建、task_update 改，这里只负责显示 */
    val tasks = mutableStateListOf<TaskItem>()

    /**
     * 切到另一个会话。
     *
     * 归档摘要三件套必须在这里清：摘要卡只看 compactDigest 是否为空（见 ChatMessageList），
     * 不清的话新建/切换会话会带着上一个会话的「前 N 条已归档摘要」串台——
     * 新会话明明是空的，欢迎区上方却挂着旧会话的摘要卡。加载会话时 reload() 会重新 setCompact，
     * 所以这里放心清零，不会丢真正属于该会话的摘要。
     */
    fun open(id: Long) {
        sessionId = id
        compactUpto = 0L
        compactDigest = ""
        compactArchivedCount = 0
    }

    /** 整体替换消息（加载完成、撤回重载时用） */
    fun replaceMessages(list: List<UiMessage>) {
        messages.clear()
        messages.addAll(list)
    }

    /** 设置压缩状态三件套 */
    fun setCompact(upto: Long, digest: String, archived: Int) {
        compactUpto = upto
        compactDigest = digest
        compactArchivedCount = archived
    }
}
