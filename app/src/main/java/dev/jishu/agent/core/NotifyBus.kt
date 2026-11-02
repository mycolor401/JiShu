package dev.jishu.agent.core

/**
 * 通知的进程内环形缓冲。
 *
 * 为什么不做持久化：通知本身是短生命周期的临时信息，用户让 AI「看看刚才谁发消息」
 * 都是当下的事；重启后旧通知再翻出来反而容易让模型误判。进程被杀就清空是合理取舍。
 */
object NotifyBus {

    data class N(
        val pkg: String,
        val app: String,
        val title: String,
        val text: String,
        val ts: Long,
        val ongoing: Boolean,
    )

    private const val CAP = 200
    private val buf = ArrayDeque<N>()

    @Synchronized
    fun add(n: N) {
        // 同一应用同一标题的连续更新（如音乐播放器进度）合并成最新一条，避免刷屏
        val last = buf.lastOrNull()
        if (last != null && last.pkg == n.pkg && last.title == n.title && n.ts - last.ts < 1500) {
            buf.removeLast()
        }
        buf.addLast(n)
        while (buf.size > CAP) buf.removeFirst()
    }

    @Synchronized
    fun recent(limit: Int): List<N> = buf.takeLast(limit.coerceIn(1, CAP)).toList()

    @Synchronized
    fun size(): Int = buf.size

    @Synchronized
    fun clear() = buf.clear()
}
