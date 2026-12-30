package dev.jishu.agent.core

/**
 * 多版回答的位置换算（纯逻辑，可 JVM 单测）。
 *
 * 口径（与 [dev.jishu.agent.store.SessionRepo.switchVariant] 一致）：
 * 备选表里存的是「不是当前版」的那些版本，当前版住在 messages 那张 assistant 行里。
 * 所以总版数 = 备选数 + 1，当前是第几版 = 备选里创建时间 <= 当前版创建时间的个数。
 *
 * 为什么按创建时间而不是 id 排序：切版本是「交换」——当前版被塞进备选表时拿的是新 id，
 * 按 id 排的话位置会来回跳，用户连点「下一版」会在两版之间反复横跳。
 */
object AnswerVariants {

    /**
     * @param otherCreatedAt 备选版的创建时间（不看顺序）
     * @param currentCreatedAt 当前版的创建时间
     * @return (当前是第几版 0 起, 总版数)
     */
    fun position(otherCreatedAt: List<Long>, currentCreatedAt: Long): Pair<Int, Int> {
        val pos = otherCreatedAt.count { it <= currentCreatedAt }
        return pos to (otherCreatedAt.size + 1)
    }

    /** 还能不能往这个方向切（-1 = 上一版，+1 = 下一版） */
    fun canStep(pos: Int, total: Int, delta: Int): Boolean {
        val target = pos + delta
        return target in 0 until total
    }

    /**
     * 算出「每条提问的第几版 / 共几版」，键是**界面口径的提问序号**（0 起）。
     *
     * 为什么要经过提问消息主键转一道：
     *  - 库里按主键存（[dev.jishu.agent.store.SessionRepo.variantTimes]），
     *    主键跨「删中间一条」「裁剪最老归档消息」都不变，版本不会挂错轮次；
     *  - 界面按序号查（groupMessages 给的 userOrdinal），因为界面消息列表里混着
     *    本地提示行，下标不可靠而序号与库里的口径一致。
     *
     * 只把「总版数 > 1」的放进去——单版不提，界面就不画切换箭头。
     *
     * @param msgs 会话全量消息（[dev.jishu.agent.store.SessionRepo.loadMessages]，带主键）
     * @param variantTimes 提问消息主键 → 该提问的备选版创建时间
     */
    fun positionsByOrdinal(
        msgs: List<ChatMessage>,
        variantTimes: Map<Long, List<Long>>,
    ): Map<Int, Pair<Int, Int>> {
        if (variantTimes.isEmpty()) return emptyMap()
        val out = HashMap<Int, Pair<Int, Int>>()
        var ordinal = -1
        var curUserMsgId = -1L
        var curAnswerAt = -1L

        fun flush() {
            if (curUserMsgId <= 0L || curAnswerAt <= 0L) return
            val others = variantTimes[curUserMsgId] ?: return
            if (others.isEmpty()) return
            out[ordinal] = position(others, curAnswerAt)
        }

        for (m in msgs) {
            if (m.role == Role.USER) {
                // 注入的看图消息（截图/生图说明）界面里被丢掉，序号不能数它
                if (isInjectedImageNote(m.content)) continue
                flush()
                ordinal++
                curUserMsgId = m.id
                curAnswerAt = -1L
                continue
            }
            // 这一轮的答案 = 最后一条有正文的助手消息（与界面 groupMessages 同口径）
            if (curUserMsgId > 0L && m.role == Role.ASSISTANT && m.content.isNotBlank()) {
                curAnswerAt = m.createdAt
            }
        }
        flush()
        return out
    }
}
