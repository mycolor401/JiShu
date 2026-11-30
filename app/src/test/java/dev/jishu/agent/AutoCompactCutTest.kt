package dev.jishu.agent

import dev.jishu.agent.core.Role
import dev.jishu.agent.core.autoCompactCut
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 自动压缩兜底切点单测。
 *
 * 为什么值得单独测：这是「历史太长却压不动」的修复点。
 * 旧实现在找不到 USER 切点时静默返回原历史，调用方以为压过了，
 * 于是每轮重算、每轮压不动，历史一路涨到端点报 400 —— 整段会话不可用。
 * autoCompactCut 必须给出一个总能成立的切点，且不能拆散 tool_calls 配对。
 */
class AutoCompactCutTest {

    @Test
    fun `历史太短时不该压`() {
        assertEquals(-1, autoCompactCut(emptyList()))
        assertEquals(-1, autoCompactCut(List(6) { Role.USER }))
    }

    @Test
    fun `尾部全是 assistant 时也能给出切点`() {
        // 复现原 bug 的形态：首条 SYSTEM 摘要，之后全是 assistant/tool，没有 USER
        val roles = List(20) { if (it == 0) Role.SYSTEM else Role.ASSISTANT }
        val cut = autoCompactCut(roles)
        assertTrue("必须给出可用切点，实际 $cut", cut >= 1)
        assertTrue("切点不能越界", cut < roles.size)
    }

    @Test
    fun `退化时保留约 6 条`() {
        val roles = List(30) { Role.ASSISTANT }
        val cut = autoCompactCut(roles)
        assertTrue("保留条数应接近 6，实际 ${roles.size - cut}", roles.size - cut in 5..7)
    }

    @Test
    fun `有 USER 时优先切在 USER 上`() {
        // 20 条，第 12 条是 USER：退化点 14，向前扫应命中 12
        val roles = MutableList(20) { Role.ASSISTANT }
        roles[12] = Role.USER
        val cut = autoCompactCut(roles)
        assertEquals(Role.USER, roles[cut])
    }

    @Test
    fun `不会切在 assistant 与它的 tool 消息之间`() {
        // 构造 ASSISTANT 紧跟 TOOL 的组合，验证配对校验会往前挪
        val roles = buildList {
            repeat(4) { add(Role.USER); add(Role.ASSISTANT); add(Role.TOOL) }
            repeat(4) { add(Role.ASSISTANT); add(Role.TOOL) }
        } // 20 条，尾部 8 条是 assistant/tool
        val cut = autoCompactCut(roles)
        assertTrue("切点应有效", cut in 1 until roles.size)
        val splitsPair = roles[cut - 1] == Role.ASSISTANT && roles[cut] == Role.TOOL
        assertTrue("切点不能拆散 assistant→tool 配对，cut=$cut", !splitsPair)
    }

    @Test
    fun `切点之后不会以 TOOL 开头`() {
        val roles = buildList {
            repeat(3) { add(Role.USER); add(Role.ASSISTANT); add(Role.TOOL) }
            repeat(5) { add(Role.ASSISTANT); add(Role.TOOL) }
        } // 24 条
        val cut = autoCompactCut(roles)
        assertTrue("切点应有效", cut in 1 until roles.size)
        assertTrue("保留区首条不能是 TOOL", roles[cut] != Role.TOOL)
    }

    @Test
    fun `长会话反复调用结果稳定`() {
        // 同一输入必须给同一输出：压缩跑在每轮请求前，结果抖动会让历史时压时不压
        val roles = List(50) { if (it % 7 == 0) Role.USER else Role.ASSISTANT }
        val first = autoCompactCut(roles)
        repeat(5) { assertEquals(first, autoCompactCut(roles)) }
    }

    @Test
    fun `一次压缩不会把切点拉回会话开头`() {
        // 复现「一次几乎清空」的形态：121 条里只有 index 0 是 USER，之后全是 assistant。
        // 旧实现从退化点一路往前扫 USER，直接落到 index 1，
        // 等于把 120 条干活记录一次折成摘要（实测日志 cut=120 before=121），
        // 模型下一轮对整个任务彻底失忆。现在扫描下限定在 size/3。
        val roles = List(121) { if (it == 0) Role.USER else Role.ASSISTANT }
        val cut = autoCompactCut(roles)
        assertTrue("切点应有效，实际 $cut", cut in 1 until roles.size)
        assertTrue("切点不该退到会话前 1-3，实际 $cut", cut >= roles.size / 3)
    }

    @Test
    fun `尾部只有少量 USER 时不会被拉回会话开头`() {
        // 只有开头和中间各一条 USER：切点必须在后半段，不能一路退到 index 1
        val roles = MutableList(90) { Role.ASSISTANT }
        roles[0] = Role.USER
        roles[3] = Role.USER
        val cut = autoCompactCut(roles)
        assertTrue("切点不该退到会话开头，实际 $cut", cut >= 30)
    }
}
