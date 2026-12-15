package dev.jishu.agent

import dev.jishu.agent.core.*
import org.junit.Assert.*
import org.junit.Test

/**
 * Agent 评测核心单测。
 *
 * 钉住两件事：
 *  1) engine.log 解析——行格式各变体都能识别，无关行一律跳过且不抛异常；
 *  2) 指标口径——分母为 0 不产生 NaN，比率范围 0..1，压缩率/命中率算对。
 */
class AgentMetricsTest {

    private fun line(tag: String, msg: String) =
        "15:33:02.123 [$tag][DefaultDispatcher-worker-1] $msg"

    @Test
    fun parse_nonLogLine_returnsNull() {
        assertNull(parseEngineLogLine("随便一行文字"))
        assertNull(parseEngineLogLine("15:33:02.123 [tool] 少了线程段"))
    }

    @Test
    fun parse_toolEnd_fields() {
        val e = parseEngineLogLine(line("tool", "iter=3 end sh ok=true ms=120 outLen=45 (parallel)"))!!
        assertEquals(EvalEvent.Kind.TOOL_END, e.kind)
        assertEquals(3, e.iteration)
        assertEquals("sh", e.tool)
        assertTrue(e.ok)
        assertEquals(120L, e.ms)
        assertEquals(45, e.outLen)
    }

    @Test
    fun parse_toolEnd_failure() {
        val e = parseEngineLogLine(line("tool", "iter=1 end sh ok=false ms=9 outLen=0"))!!
        assertFalse(e.ok)
    }

    @Test
    fun parse_toolBlocked() {
        val e = parseEngineLogLine(line("tool", "iter=2 blocked sh (repeat-fail)"))!!
        assertEquals(EvalEvent.Kind.TOOL_BLOCKED, e.kind)
        assertEquals("sh", e.tool)
        assertEquals("repeat-fail", e.reason)
    }

    @Test
    fun parse_compact_arrow() {
        val e = parseEngineLogLine(line("run", "iter=7 history 12345->4567 force=false"))!!
        assertEquals(EvalEvent.Kind.COMPACT, e.kind)
        assertEquals(12345, e.historyBefore)
        assertEquals(4567, e.historyAfter)
    }

    @Test
    fun parse_usageAndBreak() {
        val u = parseEngineLogLine(line("stream", "iter=2 usage prompt=9000 cached=4500"))!!
        assertEquals(9000, u.promptTokens)
        assertEquals(4500, u.cachedTokens)
        val b = parseEngineLogLine(line("run", "break maxIterations iter=8"))!!
        assertEquals(EvalEvent.Kind.BREAK, b.kind)
        assertEquals("maxIterations", b.reason)
    }

    @Test
    fun evaluateLog_ratesAndRatios() {
        val lines = listOf(
            line("run", "start session=s1 appendUser=true textLen=12"),
            line("tool", "iter=1 end sh ok=true ms=10 outLen=20"),
            line("tool", "iter=1 end sh ok=false ms=5 outLen=0"),
            line("tool", "iter=2 blocked sh (repeat-fail)"),
            line("stream", "iter=1 usage prompt=1000 cached=250"),
            line("run", "iter=2 history 1000->200 force=false"),
            line("stream", "iter=2 FAILURE timeout"),
            line("run", "break failure iter=2"),
            line("run", "end session=s1 iterations=2"),
        )
        val r = evaluateEngineLog(lines.joinToString("\n"))
        assertEquals(1, r.runs)
        assertEquals(1, r.finishedRuns)
        assertEquals(2, r.iterations)
        assertEquals(2, r.toolCalls)
        assertEquals(1, r.toolSuccess)
        assertEquals(0.5, r.toolSuccessRate, 0.0001)
        assertEquals(1, r.toolBlocked)
        assertEquals(1, r.streamFailures)
        assertEquals(0.25, r.cacheHitRate, 0.0001)
        assertEquals(0.8, r.compactRate, 0.0001)
        assertEquals(1, r.breakReasons["failure"])
    }

    @Test
    fun evaluate_empty_noNaN() {
        val r = evaluateEngineLog("")
        assertEquals(0.0, r.toolSuccessRate, 0.0)
        assertEquals(0.0, r.cacheHitRate, 0.0)
        assertEquals(0.0, r.compactRate, 0.0)
        assertTrue(r.format().contains("Agent 评测报告"))
    }

    @Test
    fun evaluateSession_fromData() {
        val msgs = listOf(
            ChatMessage(Role.USER, "跑个命令"),
            ChatMessage(Role.ASSISTANT, "调用工具", toolCalls = listOf(ToolCall("c1", "sh", "{}"))),
            ChatMessage(Role.TOOL, "ok", toolCallId = "c1", toolName = "sh", toolOk = true),
            ChatMessage(Role.TOOL, "fail", toolCallId = "c2", toolName = "ls", toolOk = false),
        )
        val usage = UsageSnapshot(promptTokens = 500, cachedTokens = 100, toolCalls = 2, toolFails = 1)
        val r = evaluateSession(msgs, emptyList(), usage)
        assertEquals(1, r.iterations)
        assertEquals(2, r.toolCalls)
        assertEquals(1, r.toolSuccess)
        assertEquals(0.5, r.toolSuccessRate, 0.0001)
        assertEquals(0.2, r.cacheHitRate, 0.0001)
    }

    @Test
    fun evaluateSession_taskRates() {
        val done = TaskItem(1, "完成", listOf(TaskStep("a", StepState.DONE)), 0, 0)
        val failed = TaskItem(2, "失败", listOf(TaskStep("b", StepState.FAILED)), 0, 0)
        val running = TaskItem(3, "在跑", listOf(TaskStep("c", StepState.RUNNING)), 0, 0)
        val r = evaluateSession(emptyList(), listOf(done, failed, running), UsageSnapshot())
        assertEquals(3, r.taskTotal)
        assertEquals(1, r.taskFinished)
        assertEquals(1, r.taskFailed)
        assertEquals(1.0 / 3.0, r.taskFinishRate, 0.0001)
    }
}
