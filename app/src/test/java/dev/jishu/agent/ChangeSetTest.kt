package dev.jishu.agent

import dev.jishu.agent.core.Role
import dev.jishu.agent.core.ChatMessage
import dev.jishu.agent.core.ToolResult
import dev.jishu.agent.core.COMPACT_NO_SAFE_CUT
import dev.jishu.agent.core.COMPACT_TOO_FEW
import dev.jishu.agent.core.compactCutIndex
import dev.jishu.agent.core.formatSpentMs
import dev.jishu.agent.core.isInjectedImageNote
import dev.jishu.agent.core.isMediaArtifactNote
import dev.jishu.agent.core.isScreenSnapshot
import dev.jishu.agent.core.toolRunRanges
import dev.jishu.agent.core.userOrdinalBefore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.5.1 变更集的单测：工具时间线卡分组、耗时文案、重答/重新编辑的锚点口径、
 * 工具耗时落库链路。全部针对这次改动新加的代码，不涉及历史模块。
 */
class ChangeSetTest {

    // ---------------- 工具执行分组 ----------------

    @Test
    fun `连续工具结果合成一组`() {
        val roles = listOf(Role.USER, Role.ASSISTANT, Role.TOOL, Role.TOOL, Role.TOOL, Role.ASSISTANT)
        val r = toolRunRanges(roles)
        assertEquals(1, r.size)
        assertEquals(2, r[0].first)
        assertEquals(4, r[0].last)
    }

    @Test
    fun `被助手消息隔开的两轮工具不合并`() {
        val roles = listOf(
            Role.USER, Role.ASSISTANT, Role.TOOL, Role.TOOL,
            Role.ASSISTANT, Role.TOOL, Role.TOOL, Role.TOOL,
        )
        val r = toolRunRanges(roles)
        assertEquals(2, r.size)
        assertEquals(2..3, r[0])
        assertEquals(5..7, r[1])
    }

    @Test
    fun `工具在末尾也能收进一组`() {
        val roles = listOf(Role.USER, Role.TOOL)
        assertEquals(listOf(1..1), toolRunRanges(roles))
    }

    @Test
    fun `没有工具消息时分组为空`() {
        assertTrue(toolRunRanges(listOf(Role.USER, Role.ASSISTANT)).isEmpty())
        assertTrue(toolRunRanges(emptyList()).isEmpty())
    }

    @Test
    fun `单条工具也成一组`() {
        val r = toolRunRanges(listOf(Role.ASSISTANT, Role.TOOL, Role.ASSISTANT))
        assertEquals(1, r.size)
        assertEquals(1, r[0].first)
        assertEquals(1, r[0].last)
    }

    // ---------------- 耗时文案 ----------------

    @Test
    fun `耗时不足十秒保留一位小数`() {
        assertEquals("0.0s", formatSpentMs(0))
        assertEquals("0.4s", formatSpentMs(400))
        assertEquals("1.5s", formatSpentMs(1500))
        assertEquals("9.9s", formatSpentMs(9900))
    }

    @Test
    fun `耗时超过十秒只显示整数秒`() {
        assertEquals("10s", formatSpentMs(10_000))
        assertEquals("15s", formatSpentMs(15_500))
        assertEquals("120s", formatSpentMs(120_000))
    }

    // ---------------- 截图快照识别 ----------------

    @Test
    fun `截图说明能被识别为快照`() {
        assertTrue(isScreenSnapshot("（这是刚才截取的屏幕画面，请结合画面判断下一步。）"))
        assertTrue(isScreenSnapshot("截取的屏幕画面"))
    }

    @Test
    fun `真实提问不会被误判为快照`() {
        assertFalse(isScreenSnapshot("帮我看看屏幕上显示什么"))
        assertFalse(isScreenSnapshot(""))
    }

    // ---------------- 引擎注入的看图消息 ----------------

    @Test
    fun `生图产物说明能被识别`() {
        assertTrue(isMediaArtifactNote("（这是刚才生成的图片，请结合画面判断下一步。）"))
        assertTrue(isInjectedImageNote("（这是刚才生成的图片，请结合画面判断下一步。）"))
    }

    /**
     * 这条守的是现场事故：生成图后引擎把产物路径塞进 outImages，包成一条 Role.USER
     * 写进会话；重启后重放，屏幕上就冒出一个绿色气泡配着那张图，用户以为自己发过。
     * 界面靠 isInjectedImageNote 过滤掉它，判定漏掉任何一种注入文案都会复发。
     */
    @Test
    fun `两类注入消息都算注入`() {
        assertTrue(isInjectedImageNote("（这是刚才截取的屏幕画面，请结合画面判断下一步。）"))
        assertTrue(isInjectedImageNote("（这是刚才生成的图片，请结合画面判断下一步。）"))
    }

    @Test
    fun `用户真实提问不算注入`() {
        assertFalse(isInjectedImageNote("测一下生图，生长真实风的小猫"))
        assertFalse(isInjectedImageNote("这个不是我发的，我退出机枢再打开就自动这样"))
        assertFalse(isInjectedImageNote(""))
        assertFalse(isMediaArtifactNote("帮我生成一张小猫的图"))
    }

    // ---------------- 重新编辑的锚点口径 ----------------

    @Test
    fun `序号等于前面有多少条用户消息`() {
        val roles = listOf(Role.USER, Role.ASSISTANT, Role.TOOL, Role.USER, Role.ASSISTANT)
        // 下标 0 是第 1 条用户消息
        assertEquals(0, userOrdinalBefore(roles, 0))
        // 下标 3 是第 2 条用户消息，前面只有 1 条
        assertEquals(1, userOrdinalBefore(roles, 3))
    }

    @Test
    fun `越界或首条不产生负序号`() {
        val roles = listOf(Role.USER, Role.ASSISTANT)
        assertEquals(0, userOrdinalBefore(roles, -5))
        assertEquals(0, userOrdinalBefore(emptyList(), 0))
    }

    @Test
    fun `快照也算一条用户消息从而与数据库口径一致`() {
        // 界面把快照渲染成 USER 气泡，DB 侧按 UPPER(role)='USER' 计数，
        // 两边都把它计入，序号才不会错位
        val roles = listOf(Role.USER, Role.ASSISTANT, Role.USER, Role.USER)
        assertEquals(2, userOrdinalBefore(roles, 3))
    }

    // ---------------- 工具耗时落库链路 ----------------

    @Test
    fun `工具结果把耗时带进消息`() {
        val r = ToolResult(callId = "c1", name = "sh", ok = true, output = "ok", ms = 1234)
        val m = r.toToolMessage()
        assertEquals(Role.TOOL, m.role)
        assertEquals(1234L, m.ms)
        assertTrue(m.toolOk)
    }

    @Test
    fun `非工具消息默认耗时为0`() {
        val m = ChatMessage(Role.ASSISTANT, "hi")
        assertEquals(0L, m.ms)
        // 注：耗时是否混进 API JSON 不在单测里断言——JVM 单测跑的是 Android 的 org.json 占位实现，
        // 一调用就抛 Stub。这一点由静态审查保证：toApiJson() 里没有写 ms 字段。
    }

    // ---------------- 手动压缩的切点 ----------------

    @Test
    fun `消息太少时不做压缩`() {
        val roles = List(8) { if (it % 2 == 0) Role.USER else Role.ASSISTANT }
        assertEquals(COMPACT_TOO_FEW, compactCutIndex(roles))
    }

    @Test
    fun `切点对齐到 user 保证工具配对完整`() {
        // 12 条：偶数位是 USER，规则切点是 12-6=6，正好落在 USER 上
        val roles = List(12) { if (it % 2 == 0) Role.USER else Role.ASSISTANT }
        assertEquals(6, compactCutIndex(roles))
    }

    @Test
    fun `规则切点落在工具消息上时向后找 user`() {
        // 10 条：切点 4 是 TOOL，向后第一个 USER 在 6
        val roles = mutableListOf(Role.USER, Role.ASSISTANT, Role.TOOL, Role.TOOL)
        roles += Role.TOOL
        roles += listOf(Role.USER, Role.ASSISTANT, Role.TOOL, Role.ASSISTANT, Role.ASSISTANT)
        assertEquals(5, compactCutIndex(roles))
    }

    @Test
    fun `尾部没有 user 时不硬切`() {
        // 一轮问答撑满 10 条：只有开头一个 USER，规则切点之后全是助手与工具消息
        val roles = mutableListOf(Role.USER)
        roles += List(9) { if (it % 2 == 0) Role.ASSISTANT else Role.TOOL }
        assertEquals(COMPACT_NO_SAFE_CUT, compactCutIndex(roles))
    }
}
