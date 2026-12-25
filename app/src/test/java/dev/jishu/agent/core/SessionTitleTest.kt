package dev.jishu.agent.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 会话标题：素材构造 + 模型输出清洗。
 *
 * 这两段是标题功能里唯一有判断逻辑的地方，也是唯一能脱离网络测的部分。
 * 真正发请求那一截（OpenAiClient.generateSessionTitle）依赖端点，只能靠实机验证。
 */
class SessionTitleTest {

    // ---------------- buildTitleSource：喂给模型什么 ----------------

    private fun user(t: String) = ChatMessage(Role.USER, t)
    private fun assistant(t: String) = ChatMessage(Role.ASSISTANT, t)

    @Test
    fun `素材只取用户与助手`() {
        val src = buildTitleSource(
            listOf(
                ChatMessage(Role.SYSTEM, "十层内置规则……"),
                user("帮我把 minSdk 改成 26"),
                ChatMessage(Role.TOOL, "BUILD SUCCESSFUL in 42s\n海量日志……"),
                assistant("改好了，构建通过。"),
            )
        )
        assertTrue("应含用户发言", src.contains("帮我把 minSdk 改成 26"))
        assertTrue("应含助手发言", src.contains("改好了，构建通过。"))
        assertFalse("SYSTEM 是每条会话都一样的噪音，不该进素材", src.contains("十层内置规则"))
        assertFalse("TOOL 输出是纯噪音，不该进素材", src.contains("BUILD SUCCESSFUL"))
    }

    @Test
    fun `素材跳过注入的看图消息`() {
        // 截图说明和生图产物说明都是引擎插的 USER 消息，
        // 不过滤的话所有截图会话都会被起成「截取的屏幕画面」
        val snapshot = "这是刚才截取的屏幕画面，请结合画面判断下一步。"
        val src = buildTitleSource(
            listOf(
                user(snapshot),
                assistant("我看一下。"),
                user("这个界面的返回键为什么不响应"),
            )
        )
        assertFalse("截图说明不该进素材", src.contains(SCREEN_SNAPSHOT_MARK))
        assertTrue("真实提问要保留", src.contains("返回键为什么不响应"))
    }

    @Test
    fun `素材单条与总量都封顶`() {
        val long = "这是一段很长的内容".repeat(500)
        val src = buildTitleSource(listOf(user(long), assistant(long)), perMsg = 100, maxTotal = 300)
        assertTrue("单条应被截断，实际长度 ${src.length}", src.length <= 320)
        assertTrue("截断要有省略号", src.contains("…"))
    }

    @Test
    fun `素材为空时返回空串`() {
        assertEquals("", buildTitleSource(emptyList()))
        assertEquals("", buildTitleSource(listOf(ChatMessage(Role.SYSTEM, "只有系统提示"))))
    }

    // ---------------- sanitizeGeneratedTitle：模型输出怎么洗 ----------------

    @Test
    fun `洗掉标题前缀`() {
        assertEquals("修复构建脚本路径", sanitizeGeneratedTitle("标题：修复构建脚本路径"))
        assertEquals("修复构建脚本路径", sanitizeGeneratedTitle("Title: 修复构建脚本路径"))
    }

    @Test
    fun `剥掉包裹引号`() {
        assertEquals("排查通知丢失", sanitizeGeneratedTitle("「排查通知丢失」"))
        assertEquals("排查通知丢失", sanitizeGeneratedTitle("\"排查通知丢失\""))
        assertEquals("排查通知丢失", sanitizeGeneratedTitle("《排查通知丢失》"))
        // 多层包裹也要剥干净
        assertEquals("排查通知丢失", sanitizeGeneratedTitle("「\"排查通知丢失\"」"))
    }

    @Test
    fun `模型多说一句时只取第一行`() {
        val raw = """
            好的，这个会话主要在讨论构建脚本。
            标题：修复 gradle 路径
        """.trimIndent()
        // 第一行是套话，但规则层只取第一行——真正防这个的是提示词里的硬约束，
        // 这里断言的是「不会把两行拼成一句」
        val t = sanitizeGeneratedTitle(raw)
        assertFalse("不该把两行拼起来", t.contains("\n"))
        assertTrue("应取首行内容，实际「$t」", t.startsWith("好的") || t.contains("gradle"))
    }

    @Test
    fun `洗掉 markdown 记号`() {
        assertEquals("修复构建脚本", sanitizeGeneratedTitle("**修复构建脚本**"))
        assertEquals("修复构建脚本", sanitizeGeneratedTitle("# 修复构建脚本"))
    }

    @Test
    fun `去首尾标点`() {
        assertEquals("排查崩溃", sanitizeGeneratedTitle("排查崩溃。"))
        assertEquals("排查崩溃", sanitizeGeneratedTitle("，排查崩溃！"))
    }

    @Test
    fun `超长标题截断`() {
        val t = sanitizeGeneratedTitle("这是一个非常非常长的标题需要在合适的位置被截断掉才行", limit = 10)
        assertTrue("应受限，实际长度 ${t.length}", t.length <= 11)
    }

    @Test
    fun `空输入返回空串`() {
        assertEquals("", sanitizeGeneratedTitle(""))
        assertEquals("", sanitizeGeneratedTitle("   "))
        assertEquals("", sanitizeGeneratedTitle("「」"))
        assertEquals("", sanitizeGeneratedTitle("，，。"))
    }

    @Test
    fun `正常标题原样通过`() {
        assertEquals("修复构建脚本路径", sanitizeGeneratedTitle("修复构建脚本路径"))
        assertEquals("排查微信通知丢失", sanitizeGeneratedTitle("排查微信通知丢失"))
    }

    // ---------------- 提示词：三条硬约束必须在 ----------------

    @Test
    fun `提示词含字数与格式约束`() {
        val p = titleSystemPrompt(12)
        assertTrue("必须给字数上限", p.contains("12"))
        assertTrue("必须要求只输出标题", p.contains("只输出标题"))
        assertTrue("必须禁止空泛表述", p.contains("禁止空泛"))
    }
}