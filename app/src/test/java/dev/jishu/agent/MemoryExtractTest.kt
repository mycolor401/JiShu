package dev.jishu.agent

import dev.jishu.agent.core.ChatMessage
import dev.jishu.agent.core.MemoryCandidate
import dev.jishu.agent.core.MemoryStore
import dev.jishu.agent.core.Role
import dev.jishu.agent.core.buildExtractSource
import dev.jishu.agent.core.filterCandidates
import dev.jishu.agent.core.isSensitiveMemory
import dev.jishu.agent.core.parseMemoryExtraction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 记忆宫殿·自动沉淀的纯逻辑单测：素材构造 / 输出解析 / 敏感拦截 / 去重过滤。
 * 发请求与落库不在此覆盖（那是 IO 编排，靠真机验证）。
 */
class MemoryExtractTest {

    /* ---------------- buildExtractSource ---------------- */

    @Test
    fun `素材只收 USER 与 ASSISTANT`() {
        val msgs = listOf(
            ChatMessage(Role.SYSTEM, "内置规则"),
            ChatMessage(Role.USER, "我喜欢晚上跑步"),
            ChatMessage(Role.TOOL, "exit=0 一大堆日志"),
            ChatMessage(Role.ASSISTANT, "好的，记住了"),
        )
        val s = buildExtractSource(msgs)
        assertTrue(s.contains("用户：我喜欢晚上跑步"))
        assertTrue(s.contains("助手：好的，记住了"))
        assertFalse(s.contains("内置规则"))
        assertFalse(s.contains("日志"))
    }

    @Test
    fun `素材跳过注入的看图消息`() {
        val msgs = listOf(
            ChatMessage(Role.USER, "这是截取的屏幕画面，请看图"),
            ChatMessage(Role.USER, "帮我记住项目路径是 /sdcard/projects/JiShu"),
        )
        val s = buildExtractSource(msgs)
        assertFalse(s.contains("截取的屏幕画面"))
        assertTrue(s.contains("项目路径"))
    }

    @Test
    fun `素材从尾部往前取且保持时间顺序`() {
        val msgs = (1..30).map { ChatMessage(Role.USER, "消息$it") }
        val s = buildExtractSource(msgs, perMsg = 10, maxTotal = 60)
        // 尾部优先：最后一条必须在，最早一条应被预算挤掉
        assertTrue(s.contains("消息30"))
        assertFalse(s.contains("消息1\n"))
        // 保留的仍是时间顺序（29 在 30 前面）
        assertTrue(s.indexOf("消息29") < s.indexOf("消息30"))
    }

    @Test
    fun `空消息与空白内容不进素材`() {
        val msgs = listOf(
            ChatMessage(Role.USER, "   "),
            ChatMessage(Role.ASSISTANT, ""),
        )
        assertEquals("", buildExtractSource(msgs))
    }

    /* ---------------- parseMemoryExtraction ---------------- */

    @Test
    fun `标准行格式解析`() {
        val raw = """
            [preference] 跑步时间 = 用户习惯晚上跑步
            [project] JiShu源码路径 = /sdcard/projects/JiShu
        """.trimIndent()
        val out = parseMemoryExtraction(raw)
        assertEquals(2, out.size)
        assertEquals(MemoryCandidate("跑步时间", "用户习惯晚上跑步", "preference"), out[0])
        assertEquals("project", out[1].kind)
    }

    @Test
    fun `容错_列表符_代码块_加粗_全角等号`() {
        val raw = """
            ```
            - **[fact] 设备型号 = OPPO PGEM10**
            * `other` 无关行没有等号
            - [fact] 常用目录＝/sdcard/projects
            ```
        """.trimIndent()
        val out = parseMemoryExtraction(raw)
        assertEquals(2, out.size)
        assertEquals("设备型号", out[0].key)
        assertEquals("/sdcard/projects", out[1].value)
    }

    @Test
    fun `缺类别时默认 fact`() {
        val out = parseMemoryExtraction("作息 = 用户通常凌晨两点后睡")
        assertEquals(1, out.size)
        assertEquals("fact", out[0].kind)
    }

    @Test
    fun `无与NONE输出为空`() {
        assertTrue(parseMemoryExtraction("无").isEmpty())
        assertTrue(parseMemoryExtraction("NONE").isEmpty())
        assertTrue(parseMemoryExtraction("").isEmpty())
        assertTrue(parseMemoryExtraction("好的，我来总结一下这段对话……").isEmpty())
    }

    @Test
    fun `最多三条且同key保留最后一条`() {
        // key 至少 2 字（与解析器/入库限制一致），单字 key 的行会被整行丢弃
        val raw = """
            [fact] 甲项 = 内容一内容一
            [fact] 乙项 = 内容二内容二
            [fact] 甲项 = 内容三内容三
            [fact] 丙项 = 内容四内容四
            [fact] 丁项 = 内容五内容五
        """.trimIndent()
        val out = parseMemoryExtraction(raw)
        assertEquals(3, out.size)
        assertEquals("内容三内容三", out.first { it.key == "甲项" }.value)
        // 丁超出上限被丢
        assertTrue(out.none { it.key == "丁项" })
    }

    @Test
    fun `超长行整行丢弃`() {
        val longKey = "长".repeat(61)
        val longValue = "字".repeat(601)
        assertTrue(parseMemoryExtraction("[fact] $longKey = 正常内容正常内容").isEmpty())
        assertTrue(parseMemoryExtraction("[fact] 正常名 = $longValue").isEmpty())
    }

    /* ---------------- isSensitiveMemory ---------------- */

    @Test
    fun `敏感词拦截`() {
        assertTrue(isSensitiveMemory("WiFi密码", "家里路由器密码是 abc123"))
        assertTrue(isSensitiveMemory("体检", "用户有抑郁症病史"))
        assertTrue(isSensitiveMemory("收入", "月薪 30000"))
        assertTrue(isSensitiveMemory("api_key", "sk-xxxx"))
        assertFalse(isSensitiveMemory("跑步时间", "用户习惯晚上跑步"))
        assertFalse(isSensitiveMemory("源码路径", "/sdcard/projects/JiShu"))
    }

    /* ---------------- filterCandidates ---------------- */

    private fun entry(key: String, value: String) =
        MemoryStore.Entry(key, value, "fact", 1000L)

    @Test
    fun `同名同内容去重_同名不同内容保留覆盖`() {
        val existing = listOf(entry("跑步时间", "用户习惯晚上跑步"))
        val candidates = listOf(
            MemoryCandidate("跑步时间", "用户习惯晚上跑步", "preference"), // 完全重复 → 丢
            MemoryCandidate("跑步时间", "用户改成早上跑步", "preference"), // 新事实 → 留（覆盖）
            MemoryCandidate("新事实", "用户养了一只猫", "fact"),            // 全新 → 留
        )
        val out = filterCandidates(candidates, existing)
        assertEquals(2, out.size)
        assertTrue(out.any { it.key == "跑步时间" && it.value == "用户改成早上跑步" })
        assertTrue(out.any { it.key == "新事实" })
    }

    @Test
    fun `敏感候选被过滤`() {
        val out = filterCandidates(
            listOf(
                MemoryCandidate("银行卡", "尾号 1234 的信用卡"),
                MemoryCandidate("称呼", "用户希望被叫老板"),
            ),
            emptyList(),
        )
        assertEquals(1, out.size)
        assertEquals("称呼", out[0].key)
    }
}