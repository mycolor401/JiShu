package dev.jishu.agent

import dev.jishu.agent.core.ProcSegment
import dev.jishu.agent.core.planProcess
import dev.jishu.agent.core.processSummaryTitle
import dev.jishu.agent.core.stepRanges
import dev.jishu.agent.core.Role
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 过程区折叠排布的单测。
 *
 * 为什么值得测：排布错的表现是「正文被吞进折叠卡」或「步被漏掉 / 重复渲染」，
 * 两者在界面上都不容易一眼分辨，而用户明确要求「带正文的步一律不收」。
 *
 * 方法名一律 ASCII：中文方法名生成的 .class 路径含不可映射字符，构建机会报
 * InvalidPathException 直接编不过。
 */
class ProcessPlanTest {

    /** 造 steps 区间：每步固定 2 条（助手 + 工具） */
    private fun evenSteps(n: Int): List<IntRange> =
        (0 until n).map { (it * 2) until (it * 2 + 2) }

    @Test
    fun emptyInputProducesNothing() {
        assertTrue(planProcess(emptyList(), emptyList()).isEmpty())
    }

    /** 全是无正文步、共 5 步：折前 4 步，最后 1 步平铺。 */
    @Test
    fun allPlainStepsFoldAllButLast() {
        val steps = evenSteps(5)
        val segs = planProcess(steps, List(5) { false })
        assertEquals(2, segs.size)
        val folded = segs[0] as ProcSegment.Folded
        assertEquals(0, folded.start)
        assertEquals(8, folded.end)          // 前 4 步 = 下标 0..7
        assertEquals(4, folded.steps)
        val flat = segs[1] as ProcSegment.Flat
        assertEquals(8, flat.start)
        assertEquals(10, flat.end)
    }

    /** 带正文的步永不折叠：5 步里第 3 步有正文 → 前 2 步不够门槛，全平铺。 */
    @Test
    fun textStepNeverFolded() {
        val steps = evenSteps(5)
        val hasText = listOf(false, false, true, false, false)
        val segs = planProcess(steps, hasText)
        // 前 2 步不够 3 步门槛 → 平铺；第 3 步带正文 → 平铺；后 2 步不够 → 平铺
        assertTrue(segs.all { it is ProcSegment.Flat })
        assertEquals(5, segs.size)
    }

    /** 两段无正文步被一个带正文的步隔开，各自独立成卡。 */
    @Test
    fun foldsAreSplitByTextSteps() {
        // 步：0,1,2 无正文 / 3 有正文 / 4,5,6 无正文
        val steps = evenSteps(7)
        val hasText = listOf(false, false, false, true, false, false, false)
        val segs = planProcess(steps, hasText)
        // 段1: 折 2 步 + 平铺 1 步；步3 平铺；段2: 折 2 步 + 平铺 1 步
        assertEquals(5, segs.size)
        assertTrue(segs[0] is ProcSegment.Folded)
        assertEquals(2, (segs[0] as ProcSegment.Folded).steps)
        assertTrue(segs[1] is ProcSegment.Flat)
        assertTrue(segs[2] is ProcSegment.Flat)   // 带正文那步
        assertTrue(segs[3] is ProcSegment.Folded)
        assertTrue(segs[4] is ProcSegment.Flat)
    }

    /** 不变量：所有段首尾相接、覆盖全部下标、无重叠。 */
    @Test
    fun segmentsCoverAllIndicesInOrder() {
        val steps = evenSteps(9)
        val hasText = listOf(false, false, false, false, true, false, false, false, false)
        val segs = planProcess(steps, hasText)
        var cursor = 0
        segs.forEach { seg ->
            val (s, e) = when (seg) {
                is ProcSegment.Folded -> seg.start to seg.end
                is ProcSegment.Flat -> seg.start to seg.end
            }
            assertEquals(cursor, s)
            assertTrue(e > s)
            cursor = e
        }
        assertEquals(18, cursor)
    }

    /** 两步不够折叠门槛（卡片标题行本身 ~40dp，为省两行套卡不值）。 */
    @Test
    fun twoStepsDoNotFold() {
        val steps = evenSteps(2)
        val segs = planProcess(steps, listOf(false, false))
        assertTrue(segs.all { it is ProcSegment.Flat })
        assertEquals(2, segs.size)
    }

    /** 步数与 hasText 长度不一致要抛（调用点写错不能静默算错）。 */
    @Test(expected = IllegalArgumentException::class)
    fun mismatchedSizesThrow() {
        planProcess(evenSteps(3), listOf(false))
    }

    // ---------------- 聚合条文案 ----------------

    @Test
    fun summaryShowsStepsAndSpent() {
        // 9.3s：<10s 保留一位小数（formatSpentMs 的口径）
        val t = processSummaryTitle(steps = 4, thinkCount = 4, toolCount = 8, failCount = 0, spentMs = 9_300)
        assertEquals("过程 · 4 步 · 9.3s · 工具 8", t)
    }

    /** 思考数与步数相同就不重复写（一步一次思考是常态，「4 步 · 思考 4」是废字）。 */
    @Test
    fun summaryOmitsThinkCountWhenEqualToSteps() {
        val t = processSummaryTitle(steps = 3, thinkCount = 3, toolCount = 2, failCount = 0, spentMs = 900)
        assertTrue(!t.contains("思考"))
        assertEquals("过程 · 3 步 · 0.9s · 工具 2", t)
    }

    /** 不同才写：某步思考了两次（或某步没思考）时有信息量。 */
    @Test
    fun summaryShowsThinkCountWhenDifferent() {
        val t = processSummaryTitle(steps = 4, thinkCount = 5, toolCount = 3, failCount = 0, spentMs = 1000)
        assertTrue(t.contains("思考 5"))
        assertTrue(t.contains("过程 · 4 步 · 1.0s"))
    }

    @Test
    fun summaryShowsFailCountOnlyWhenPositive() {
        val ok = processSummaryTitle(steps = 2, thinkCount = 2, toolCount = 2, failCount = 0, spentMs = 500)
        assertTrue(!ok.contains("失败"))
        val bad = processSummaryTitle(steps = 2, thinkCount = 2, toolCount = 2, failCount = 1, spentMs = 500)
        assertTrue(bad.endsWith("1 失败"))
    }

    /** 耗时排在数量前面——它是用户最想看的数字，放最后会被省略号切掉。 */
    @Test
    fun spentComesBeforeCounts() {
        // ≥10s 只显示整数秒（formatSpentMs 的口径）
        val t = processSummaryTitle(steps = 27, thinkCount = 27, toolCount = 53, failCount = 0, spentMs = 46_200)
        val iSpent = t.indexOf("46s")
        val iTools = t.indexOf("工具")
        assertTrue(iSpent in 1 until iTools)
    }

    /** 没耗时（0ms）就不写那一段，不留「· 」空槽。 */
    @Test
    fun zeroSpentIsOmitted() {
        val t = processSummaryTitle(steps = 3, thinkCount = 3, toolCount = 0, failCount = 0, spentMs = 0)
        assertEquals("过程 · 3 步", t)
    }

    /** 运行中文案用「工作中」而不是「过程」。 */
    @Test
    fun runningTitleUsesWorkingLabel() {
        val t = processSummaryTitle(steps = 3, thinkCount = 2, toolCount = 1, failCount = 0, spentMs = 500, running = true)
        assertTrue(t.startsWith("工作中"))
    }

    /**
     * 真实形态回归：模型中间说了两段话（带正文的步），其余全是纯思考 + 工具。
     * 要求：那两段正文所在的步不进任何折叠卡。
     */
    @Test
    fun userReportedShapeKeepsTextStepsOutOfCards() {
        // 8 步：step2 与 step5 带正文
        val steps = evenSteps(8)
        val hasText = listOf(false, false, true, false, false, true, false, false)
        val segs = planProcess(steps, hasText)
        val foldedRanges = segs.filterIsInstance<ProcSegment.Folded>().map { it.start until it.end }
        // 带正文的步下标 4..5 与 10..11 不能被任何折叠卡覆盖
        (4 until 6).forEach { idx ->
            assertTrue(foldedRanges.none { idx in it })
        }
        (10 until 12).forEach { idx ->
            assertTrue(foldedRanges.none { idx in it })
        }
    }

    /** stepRanges + planProcess 串起来用：角色序列直接跑通，不依赖测试造数据。 */
    @Test
    fun worksWithStepRanges() {
        val roles = List(6) { listOf(Role.ASSISTANT, Role.TOOL) }.flatten()
        val steps = stepRanges(roles)
        val segs = planProcess(steps, List(6) { false })
        assertEquals(2, segs.size)
        assertEquals(5, (segs[0] as ProcSegment.Folded).steps)
    }
}
