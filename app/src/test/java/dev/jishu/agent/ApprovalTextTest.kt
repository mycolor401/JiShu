package dev.jishu.agent

import dev.jishu.agent.core.ApprovalText
import dev.jishu.agent.core.ApprovalTiming
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 审批全文截断 / 结构化摘要 / 超时口径的纯逻辑单测。 */
class ApprovalTextTest {

    @Test
    fun capFull_marksTruncationWithTotal() {
        val (shown, total) = ApprovalText.capFull("x".repeat(100), limit = 10)
        assertEquals(10, shown.length)
        assertEquals(100, total)
        val (all, allTotal) = ApprovalText.capFull("abc", limit = 10)
        assertEquals("abc", all)
        assertEquals(3, allTotal)
        assertEquals(32_768, ApprovalText.FULL_LIMIT)
    }

    @Test
    fun fullText_commandRawFirst_restFieldsKept() {
        val fields = linkedMapOf(
            "command" to "cd /x && python3 a.py\n--flag value",
            "root" to "true",
            "workdir" to "/sdcard/proj",
        )
        val full = ApprovalText.fullText(fields, "{}")
        // 命令原文（含换行）完整保留，后半截看得见
        assertTrue(full.startsWith("cd /x && python3 a.py\n--flag value"))
        assertTrue(full.contains("root：true"))
        assertTrue(full.contains("workdir：/sdcard/proj"))
    }

    @Test
    fun fullText_noPrimary_allFieldsListed_emptyFallsBackToRaw() {
        val full = ApprovalText.fullText(
            linkedMapOf("action" to "open_app", "package" to "com.example.app"), "{}",
        )
        assertTrue(full.contains("action：open_app"))
        assertTrue(full.contains("package：com.example.app"))
        assertEquals("not json", ApprovalText.fullText(emptyMap(), "  not json  "))
    }

    @Test
    fun facts_actionTargetRootWorkdirSession() {
        val facts = ApprovalText.facts(
            toolName = "sh",
            fields = mapOf("command" to "ls", "workdir" to "/sdcard/proj"),
            root = true,
            sessionTitle = "修穿云",
        )
        assertTrue(facts.any { it.label == "权限" && it.value.contains("root") })
        assertTrue(facts.any { it.label == "工作目录" && it.value == "/sdcard/proj" })
        assertTrue(facts.any { it.label == "来源会话" && it.value == "修穿云" })

        val ui = ApprovalText.facts(
            toolName = "ui_action",
            fields = mapOf("action" to "open_app", "package" to "com.tencent.mm"),
            root = null,
            sessionTitle = "",
            execNote = "无障碍服务（跨应用操作界面）",
        )
        assertTrue(ui.any { it.label == "动作" && it.value.contains("打开 App") })
        assertTrue(ui.any { it.label == "目标 App" && it.value == "com.tencent.mm" })
        // 拿不到会话名就不编造该行
        assertFalse(ui.any { it.label == "来源会话" })

        val git = ApprovalText.facts(
            toolName = "git_remote",
            fields = mapOf("action" to "push", "repo" to "me/repo", "branch" to "dev"),
            root = null,
            sessionTitle = "s",
        )
        assertTrue(git.any { it.label == "目标仓库" && it.value.contains("me/repo") })
    }

    @Test
    fun timing_onlyHeadInBackgroundTicks() {
        assertTrue(ApprovalTiming.shouldTick(isHead = true, foreground = false))
        assertFalse(ApprovalTiming.shouldTick(isHead = true, foreground = true))
        assertFalse(ApprovalTiming.shouldTick(isHead = false, foreground = false))
        assertFalse(ApprovalTiming.shouldTick(isHead = false, foreground = true))
        assertEquals(300, ApprovalTiming.TIMEOUT_SEC)
    }
}
