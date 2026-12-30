package dev.jishu.agent.core

import java.text.BreakIterator

/**
 * 逐字显现的纯逻辑（可 JVM 单测）。
 *
 * 借鉴 Eta：流式正文按「字素」逐字显现，速度 36 字素/秒起步、随积压量增长
 * （不设固定上限）——积压多的时候自动加速追平，不会越落越远。
 * 推进以「整块文本的字素数」为单位，emoji ZWJ / 肤色修饰 / 国旗 / 组合音标
 * 必须作为一个原子步整体出现，不能从中间断开。
 */
const val TYPEWRITER_BASE_CPS = 36.0

/**
 * 推进一步（按毫秒计时）。返回新的「已显现字素计数（浮点，便于累积帧内小数）」。

 * 速度随积压线性增长：积压 60 字素 → 2 倍速；300 字素 → 6 倍速。
 * 这样突发一大段内容时能很快追平，不会让显示永远落后于已收到的文本。
 */
fun revealNext(
    current: Double,
    total: Int,
    dtMs: Long,
    baseCps: Double = TYPEWRITER_BASE_CPS,
): Double {
    if (current >= total) return total.toDouble()
    if (dtMs <= 0) return current
    val backlog = (total - current).coerceAtLeast(0.0)
    val cps = baseCps * (1.0 + backlog / 60.0)
    return (current + cps * dtMs / 1000.0).coerceAtMost(total.toDouble())
}

/** 当前应该显示到第几个字素（向下取整）。 */
fun revealedGraphemes(current: Double): Int = current.toInt().coerceAtLeast(0)

/**
 * 逐字显现的最小唤醒间隔（毫秒）。
 *
 * 取 16ms ≈ 60Hz：再小就回到「每帧醒一次」的老路了（120Hz 屏上 125 次/秒），
 * 而字素出场速度在起步档只有 36/秒。起步档的间隔由 [msToNextGrapheme] 自己算出来
 * （约 28ms），只有积压很大、速度快到 4ms/字时才被这个下限夹住 —— 那时一次醒来
 * 会跨过 2~3 个字素，速度不变，唤醒次数不再随积压上涨。
 */
const val MIN_REVEAL_TICK_MS = 16L

/**
 * 从 [current] 推进到「下一个字素出现」还需要等多少毫秒；已经到齐返回 -1。
 *
 * 为什么要这个：原来推进靠 `withFrameNanos` 每帧醒一次（120Hz 屏上就是每秒
 * 120 次重组），而字素的实际出场速度只有 36 字素/秒起步——用 120fps 的驱动
 * 频率去做一件每秒只变 36 次的事，多出来的 84 次都是白跑：
 * 每次醒了都要重算 graphemePrefixEnd（BreakIterator 全量遍历 O(n)）、
 * 重新 substring、重建 AnnotatedString（remember 的 key 含文本，必然失效）。
 * 实测这四项加起来每帧 1~2ms，而 120Hz 的帧预算只有 8.33ms。
 *
 * 改成「算准下一个字何时出现，睡到那个时刻」：唤醒次数从固定 120/s 降到
 * 实际出字数（36/s 起步、积压大时按公式加速），且**速度曲线一字未改**
 * （还是 revealNext 那条 36×(1+积压/60)），逐字显现的观感与原来一样。
 *
 * 两点必须注意：
 *  1) 向上取整（ceil）：睡不满 need 毫秒的话 floor(current) 不会前进，
 *     下一次醒来算出的还是同一个目标 —— 就成了空转。
 *  2) 下限 [MIN_REVEAL_TICK_MS]：积压极大时（cps 200+ → 4ms 一个字）
 *     光按 need 睡会比 60Hz 还勤，反而不如按帧走。取 16ms 兜底，
 *     此时一次睡够会跨过 2~3 个字素，速度不变、唤醒不增。
 */
fun msToNextGrapheme(current: Double, total: Int): Long {
    if (current >= total) return -1
    // 下一个字素出现的「刻度」：把 current 从浮点推到下一个整数
    val target = kotlin.math.floor(current) + 1.0
    val backlog = (total - current).coerceAtLeast(0.0)
    val cps = TYPEWRITER_BASE_CPS * (1.0 + backlog / 60.0)
    val need = (target - current) / cps * 1000.0
    val ceilMs = kotlin.math.ceil(need).toLong()
    return maxOf(MIN_REVEAL_TICK_MS, ceilMs)
}

/** 文本的字素个数（emoji ZWJ、组合音标各算 1 个）。 */
fun graphemeCount(text: String): Int {
    if (text.isEmpty()) return 0
    val bi = BreakIterator.getCharacterInstance()
    bi.setText(text)
    var n = 0
    bi.first()
    while (bi.next() != BreakIterator.DONE) n++
    return n
}

/**
 * 前 [n] 个字素对应的字符下标（即显现到第 n 个字素时该显示到的字符串位置）。
 * n 超出总数返回 text.length；n <= 0 返回 0。
 */
fun graphemePrefixEnd(text: String, n: Int): Int {
    if (n <= 0) return 0
    if (text.isEmpty()) return 0
    val bi = BreakIterator.getCharacterInstance()
    bi.setText(text)
    var count = 0
    var pos = bi.first()
    while (count < n) {
        val next = bi.next()
        if (next == BreakIterator.DONE) return text.length
        pos = next
        count++
    }
    return pos
}

/**
 * 把行内样式区间裁到「已显现的前 [limit] 个字符」之内。
 * 不裁的话 AnnotatedString.addStyle 的区间会超出文本长度直接抛异常。
 */
fun clipSpans(spans: List<Markdown.MdSpan>, limit: Int): List<Markdown.MdSpan> {
    if (limit < 0) return spans
    return spans.mapNotNull { s ->
        if (s.start >= limit) null
        else s.copy(end = minOf(s.end, limit))
    }
}
