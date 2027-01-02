package dev.jishu.agent

import dev.jishu.agent.core.Risk
import dev.jishu.agent.mcp.McpTool
import dev.jishu.agent.tools.HttpRequestTool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 操作者放宽口径回归：MCP 只读回 MEDIUM、http POST 回 MEDIUM、shell input 回 MEDIUM、script 只在 input_text 判高 */
class Review2027LoosenTest {

    @Test
    fun mcpReadOnlyNames_areMediumWritersStayHigh() {
        for (n in listOf(
            "list_issues", "get_file_contents", "search_code", "issue_read",
            "pull_request_read", "list_branches", "get_commit", "ui_get", "search_repositories",
        )) {
            assertTrue("应判只读: $n", McpTool.isReadOnlyName(n))
        }
        for (n in listOf(
            "create_pull_request", "add_issue_comment", "update_pull_request",
            "delete_file", "merge_pull_request", "push_files", "fork_repository",
            "create_branch", "create_or_update_file", "update_pull_request_branch",
        )) {
            assertFalse("应判写操作: $n", McpTool.isReadOnlyName(n))
        }
    }

    @Test
    fun httpRequest_postIsMedium_putPatchDeleteHigh() {
        assertEquals(Risk.LOW, HttpRequestTool.riskForMethod("GET"))
        assertEquals(Risk.MEDIUM, HttpRequestTool.riskForMethod("POST"))
        assertEquals(Risk.HIGH, HttpRequestTool.riskForMethod("PUT"))
        assertEquals(Risk.HIGH, HttpRequestTool.riskForMethod("PATCH"))
        assertEquals(Risk.HIGH, HttpRequestTool.riskForMethod("DELETE"))
    }
}
