package dev.jishu.agent.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 工具输出成败判定与工具消息兜底单测。 */
class ToolOutcomeTest {

    @Test
    fun shell_exitZeroIsOk() {
        assertTrue(shellOutputOk("exit=0\n--- stdout ---\nhello\n"))
    }

    @Test
    fun shell_nonZeroIsFailure() {
        assertFalse(shellOutputOk("exit=1\n--- stderr ---\nboom\n"))
        assertFalse(shellOutputOk("exit=127 [root]\n"))
    }

    @Test
    fun shell_timeoutIsFailureEvenIfCodeZero() {
        assertFalse(shellOutputOk("exit=124（超时 30s，进程已终止） [root]\n"))
        assertFalse(shellOutputOk("exit=0（超时 30s，进程已终止）\n"))
    }

    @Test
    fun shell_unexpectedFormatDefaultsOk() {
        assertTrue(shellOutputOk("普通文本"))
        assertTrue(shellOutputOk(""))
    }

    @Test
    fun build_onlyOkMarkerCountsAsSuccess() {
        assertTrue(buildOutputOk("结论：构建成功。\n日志\n===BUILD_OK===\n"))
        assertFalse(buildOutputOk("结论：构建未成功，不要假设产物已更新。\n===BUILD_FAIL=== gradle 退出码 1"))
        assertFalse(buildOutputOk(""))
    }

    @Test
    fun sysctl_failOrMismatchIsFailure() {
        assertTrue(sysCtlOutputOk("$ settings put a b\nexit=0\n✅ 已确认生效：读回值包含期望的「1」。"))
        assertFalse(sysCtlOutputOk("$ settings put a b\nexit=1\n\n⚠️ 命令执行失败（exit=1），未做读回核验。请检查命令写法或权限。"))
        assertFalse(sysCtlOutputOk("$ settings put a b\nexit=0\n\n⚠️ 已执行但读回值不含期望的「1」（读回：0）。"))
    }

    @Test
    fun toolMessage_blankOutputFallback() {
        val m = ToolResult("c1", "read", ok = true, output = "").toToolMessage()
        assertEquals("（无输出）", m.content)
    }

    @Test
    fun toolMessage_failureAppendsHint() {
        val m = ToolResult("c1", "sh", ok = false, output = "错误：x").toToolMessage()
        assertTrue(m.content.startsWith("错误：x"))
        assertTrue(m.content.contains("此路不通"))
    }
}
