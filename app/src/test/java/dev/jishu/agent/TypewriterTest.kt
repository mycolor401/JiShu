package dev.jishu.agent

import dev.jishu.agent.core.MIN_REVEAL_TICK_MS
import dev.jishu.agent.core.TYPEWRITER_BASE_CPS
import dev.jishu.agent.core.graphemeCount
import dev.jishu.agent.core.graphemePrefixEnd
import dev.jishu.agent.core.msToNextGrapheme
import dev.jishu.agent.core.revealNext
import dev.jishu.agent.core.revealedGraphemes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 逐字显现的纯逻辑单测：速度曲线 + 字素原子性。 */
class TypewriterTest {

    @Test
    fun `起步速度是每秒36字素`() {
        // 积压 0（current == total）时不推进
        assertEquals(10.0, revealNext(10.0, 10, 16), 0.001)
        // 积压 1（total-current=1）：速度 = 36 × (1 + 1/60) = 36.6 字素/秒
        // 用 10ms 的短帧测，避免被「不超过总数」的夹断吃掉增量
        val next = revealNext(59.0, 60, 10)
        assertEquals(59.0 + 36.6 * 0.01, next, 0.001)
        assertTrue(next > 59.0 && next < 60.0)
    }

    @Test
    fun `积压越大推进越快_不设上限`() {
        // 积压 60 → 速度 36×(1+60/60)=72/秒；用 100ms 帧 → 推进 7.2
        val slow = revealNext(0.0, 60, 100)
        assertEquals(7.2, slow, 0.001)
        // 积压 300 → 速度 36×(1+300/60)=216/秒 → 100ms 帧推进 21.6
        val fast = revealNext(0.0, 300, 100)
        assertEquals(21.6, fast, 0.001)
        // 积压越大越快：同样的帧，后者推进量是前者的 3 倍
        assertTrue(fast > slow * 2)
    }

    @Test
    fun `推进不越过总数`() {
        val next = revealNext(59.0, 60, 5000)
        assertEquals(60.0, next, 0.001)
    }

    @Test
    fun `dт为0或负数不推进`() {
        assertEquals(5.0, revealNext(5.0, 100, 0), 0.001)
        assertEquals(5.0, revealNext(5.0, 100, -16), 0.001)
    }

    @Test
    fun `已经显现完不再变`() {
        assertEquals(100.0, revealNext(100.0, 100, 16), 0.001)
    }

    @Test
    fun `字素计数_中文与emoji`() {
        assertEquals(0, graphemeCount(""))
        assertEquals(4, graphemeCount("你好世界"))
        assertEquals(1, graphemeCount("😀"))
        // 组合音标：e + U+0301 是 1 个字素
        assertEquals(1, graphemeCount("e\u0301"))
        // 国旗：两个区域指示符 = 1 个字素（若 JVM 的 BreakIterator 按扩展字形簇切）
        assertEquals(1, graphemeCount("\uD83C\uDDE8\uD83C\uDDF3"))
    }

    @Test
    fun `字素前缀_中文按字符切`() {
        val t = "你好世界"
        assertEquals(0, graphemePrefixEnd(t, 0))
        assertEquals(1, graphemePrefixEnd(t, 1))
        assertEquals(3, graphemePrefixEnd(t, 3))
        assertEquals(4, graphemePrefixEnd(t, 4))
    }

    @Test
    fun `字素前缀_emoji不会被劈成半个代理对`() {
        val t = "a😀b"
        // 第 1 个字素是 'a'（1 char），第 2 个是 😀（2 char，代理对）
        assertEquals(1, graphemePrefixEnd(t, 1))
        assertEquals(3, graphemePrefixEnd(t, 2))
        assertEquals(4, graphemePrefixEnd(t, 3))
        // 超出总数按全文返回
        assertEquals(4, graphemePrefixEnd(t, 99))
    }

    @Test
    fun `字素前缀_负数与零`() {
        assertEquals(0, graphemePrefixEnd("abc", -3))
        assertEquals(0, graphemePrefixEnd("abc", 0))
        assertEquals(0, graphemePrefixEnd("", 5))
    }

    @Test
    fun `整数显现计数向下取整`() {
        assertEquals(3, revealedGraphemes(3.9))
        assertEquals(0, revealedGraphemes(0.1))
        assertEquals(0, revealedGraphemes(-1.0))
    }

    // ---------------- 唤醒节奏（msToNextGrapheme） ----------------
    //
    // 这一组钉住「按需唤醒」的两个不变量：不会白醒（睡够才推进）、
    // 也不会比帧率还勤（下限 16ms）。改坏了要么流式又变成每帧重组，
    // 要么显现卡住不动。

    @Test
    fun `已追平时返回负一`() {
        assertEquals(-1L, msToNextGrapheme(10.0, 10))
        assertEquals(-1L, msToNextGrapheme(100.0, 100))
    }

    @Test
    fun `起步档按36字素每秒算_约28ms一个字`() {
        // 无积压：cps = 36 → 一个字需 1000/36 ≈ 27.8ms → ceil 28ms
        assertEquals(28L, msToNextGrapheme(0.0, 1))
        // 从半个字开始，只需半个字的时长 ≈ 13.9ms，但被下限 16ms 夹住
        assertEquals(16L, msToNextGrapheme(0.5, 1))
    }

    @Test
    fun `睡够这段时间后floor必然前进一位`() {
        // 这是「不白醒」的核心：delay(ms) 醒来后 revealNext 必须让 floor 前进，
        // 否则下一次算出的还是同一个目标 → 空转
        val total = 60
        for (cur in listOf(0.0, 0.2, 0.5, 0.9, 12.34)) {
            val ms = msToNextGrapheme(cur, total)
            assertTrue("ms 应 > 0（cur=$cur）", ms > 0)
            val next = revealNext(cur, total, ms)
            assertTrue("醒来后 floor 应前进（cur=$cur ms=$ms next=$next）",
                next.toInt() > cur.toInt())
        }
    }

    @Test
    fun `积压大时被下限16ms夹住_不会比60Hz还勤`() {
        // 积压 300 → cps = 36×(1+300/60) = 216 → 4.6ms/字，低于下限
        val ms = msToNextGrapheme(0.0, 300)
        assertEquals(MIN_REVEAL_TICK_MS, ms)
        // 但速度不受影响：16ms 内该走 216×0.016 = 3.456 个字素
        val next = revealNext(0.0, 300, ms)
        assertTrue("一次醒来应跨过 3 个字素以上，实得 $next", next >= 3.0)
    }

    @Test
    fun `唤醒间隔随积压单调不增`() {
        // 积压越多越快 → 等得越短（到下限为止）
        var prev = Long.MAX_VALUE
        for (total in listOf(1, 30, 60, 120, 240, 480)) {
            val ms = msToNextGrapheme(0.0, total)
            assertTrue("total=$total 的间隔 $ms 不应大于 total 更小时的 ${prev}", ms <= prev)
            prev = ms
        }
        assertEquals(MIN_REVEAL_TICK_MS, prev)
    }
}
