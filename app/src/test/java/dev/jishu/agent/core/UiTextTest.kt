package dev.jishu.agent.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * UiText.kt 里界面格式化函数的边界用例。
 *
 * 这些数字直接决定用户怎么判断「模型值不值得等」「内容有没有被截断」：
 * - 耗时进位错了，用户会误判模型快慢；
 * - 字数/截断提示丢了，用户会误以为模型只输出了这么点内容。
 * 之前这些逻辑是 ChatScreen 的 private 函数，没法测，抽到 core 后在这里守住。
 */
class UiTextTest {

    // ---------------- 工具耗时 ----------------

    @Test
    fun `工具耗时不足一秒用毫秒`() {
        assertEquals("0ms", formatToolMs(0))
        assertEquals("860ms", formatToolMs(860))
        assertEquals("999ms", formatToolMs(999))
    }

    @Test
    fun `工具耗时整秒也带一位小数`() {
        assertEquals("1.0s", formatToolMs(1000))
        assertEquals("1.5s", formatToolMs(1500))
        assertEquals("12.3s", formatToolMs(12_340))
    }

    @Test
    fun `工具耗时小数位用点号不随系统语言变`() {
        // 有的地区小数点是逗号，界面会显示成 1,5s —— 这是回归防线
        assertTrue(formatToolMs(1500).contains("."))
    }

    // ---------------- 思考耗时 ----------------

    @Test
    fun `思考耗时不足一秒带空格单位`() {
        assertEquals("0 ms", formatThoughtMs(0))
        assertEquals("860 ms", formatThoughtMs(860))
        assertEquals("999 ms", formatThoughtMs(999))
    }

    @Test
    fun `思考耗时超过一秒用秒`() {
        assertEquals("1.0 s", formatThoughtMs(1000))
        assertEquals("1.2 s", formatThoughtMs(1234))
        assertEquals("65.0 s", formatThoughtMs(65_000))
    }

    @Test
    fun `思考与工具耗时口径能区分开`() {
        // 两者刻意不同，防止把数字看错；这条断言就是防止以后被「统一」掉
        assertTrue(formatThoughtMs(1500) != formatToolMs(1500))
    }

    // ---------------- 字数 ----------------

    @Test
    fun `不足一千字按原数显示`() {
        assertEquals("0 字", formatCharCount(0))
        assertEquals("860 字", formatCharCount(860))
        assertEquals("999 字", formatCharCount(999))
    }

    @Test
    fun `超过一千字折成 k`() {
        assertEquals("1.0k 字", formatCharCount(1000))
        assertEquals("1.2k 字", formatCharCount(1234))
        assertEquals("9.9k 字", formatCharCount(9999))
        assertEquals("123.4k 字", formatCharCount(123_456))
    }

    @Test
    fun `字数不出现四舍五入进位成 10 k 的错乱`() {
        // 9999 若按四舍五入会变成 10.0k，但小数部分取自 (n%1000)/100，仍是 9 → 9.9k
        assertEquals("9.9k 字", formatCharCount(9999))
    }

    // ---------------- 内联裁剪 ----------------

    @Test
    fun `短文本原样返回`() {
        val s = "hello 世界"
        assertEquals(s, clipForRender(s))
    }

    @Test
    fun `恰好等于上限不裁剪`() {
        val s = "x".repeat(INLINE_TEXT_LIMIT)
        assertEquals(s, clipForRender(s))
    }

    @Test
    fun `超限截断并写明省略字数`() {
        val s = "x".repeat(INLINE_TEXT_LIMIT + 500)
        val out = clipForRender(s)
        assertTrue("应保留开头", out.startsWith("xxxx"))
        assertTrue("应提示省略 500 字，实际: ${out.takeLast(60)}", out.contains("已省略 500 字"))
        assertTrue("应写明总字数", out.contains("共 ${s.length} 字"))
    }

    @Test
    fun `截断后长度受控`() {
        val s = "y".repeat(200_000)
        val out = clipForRender(s)
        // 正文 + 一小段提示，避免超长文本把 Compose 的 Constraints 撑爆
        assertTrue("截断后仍应受控，实际 ${out.length}", out.length < INLINE_TEXT_LIMIT + 100)
    }

    @Test
    fun `自定义上限生效`() {
        val s = "a".repeat(100)
        val out = clipForRender(s, 10)
        assertTrue(out.startsWith("a".repeat(10)))
        assertTrue(out.contains("已省略 90 字"))
    }

    // ---------------- 会话标题自动生成 ----------------

    @Test
    fun `标题只取第一行`() {
        // 用户常在第二行补细节，标题要的是主旨
        val t = sessionTitleFrom("帮我看下这个构建\n具体是 gradle 报错")
        assertEquals("帮我看下这个构建", t)
    }

    @Test
    fun `标题剥掉 markdown 记号`() {
        assertEquals("看这个文件", sessionTitleFrom("**看这个文件**"))
        assertEquals("标题文字", sessionTitleFrom("# 标题文字"))
        assertEquals("引用内容", sessionTitleFrom("> 引用内容"))
        assertEquals("代码片段", sessionTitleFrom("`代码片段`"))
    }

    @Test
    fun `标题去掉首尾标点`() {
        // 以标点开头很怪，末尾的问号感叹号也一并去掉
        assertEquals("帮我删掉这个文件", sessionTitleFrom("，帮我删掉这个文件！"))
        assertEquals("为什么报错", sessionTitleFrom("为什么报错？？"))
    }

    @Test
    fun `标题超长截断并补省略号`() {
        val long = "这是一个非常非常长的请求描述需要在标题里被截断掉"
        val t = sessionTitleFrom(long)
        assertTrue("应补省略号，实际 $t", t.endsWith("…"))
        assertEquals(19, t.length)   // 18 字 + 省略号
    }

    @Test
    fun `标题短句原样返回`() {
        assertEquals("生图", sessionTitleFrom("生图"))
    }

    @Test
    fun `标题全空白时返回空串`() {
        // 空标题不能写库：会把「新会话」替换成空，列表里显示「未命名会话」
        assertEquals("", sessionTitleFrom("   "))
        assertEquals("", sessionTitleFrom("\n\n"))
        assertEquals("", sessionTitleFrom("，，。！"))
    }

    @Test
    fun `标题折叠多余空白`() {
        assertEquals("看 这里", sessionTitleFrom("看    这里"))
    }

    // ---------------- 选行：跳过寒暄 / 代码 / 列表符 ----------------

    @Test
    fun `标题跳过起手寒暄行`() {
        // 用户常写「在吗」再换行说正事；死取第一行会让这类会话全叫「在吗」
        assertEquals("帮我编译 JiShu", sessionTitleFrom("在吗\n帮我编译 JiShu"))
        assertEquals("看下这个报错", sessionTitleFrom("你好\n\n看下这个报错"))
        assertEquals("帮我改下配置", sessionTitleFrom("请问\n帮我改下配置"))
        assertEquals("帮个忙", sessionTitleFrom("Hello!\n帮个忙"))
    }

    @Test
    fun `寒暄带主题时剥掉前缀`() {
        // 「你好，」是可剥的寒暄前缀，剥掉后剩下的才是真正的话题
        assertEquals("帮我改下 build.gradle", sessionTitleFrom("你好，帮我改下 build.gradle"))
        assertEquals("看下这个报错", sessionTitleFrom("请问：看下这个报错"))
    }

    @Test
    fun `标题跳过代码围栏取正文`() {
        // 用户贴一段日志再问「这是什么错」，标题应是问题而不是日志首行
        val raw = "```\nFATAL EXCEPTION: main\njava.lang.NullPointerException\n```\n这是什么错"
        assertEquals("这是什么错", sessionTitleFrom(raw))
    }

    @Test
    fun `纯代码消息退回代码首行`() {
        // 整条消息只有代码：没有正文可选，拿代码首行总比空标题好
        assertEquals("val a = 1", sessionTitleFrom("```kotlin\nval a = 1\nval b = 2\n```"))
    }

    @Test
    fun `标题剥掉列表符`() {
        assertEquals("修复登录 bug", sessionTitleFrom("- 修复登录 bug"))
        assertEquals("第一项", sessionTitleFrom("1. 第一项"))
        assertEquals("第二项", sessionTitleFrom("2) 第二项"))
        assertEquals("星标项", sessionTitleFrom("+ 星标项"))
    }

    @Test
    fun `标题链接只留文字`() {
        assertEquals("看这个文档", sessionTitleFrom("[看这个文档](https://example.com/a/b)"))
        assertEquals("示意图", sessionTitleFrom("![示意图](https://example.com/x.png)"))
    }

    // ---------------- 软截断：不劈开英文词 ----------------

    @Test
    fun `标题在句读处断开`() {
        // 超过上限时优先在标点处断，不硬切
        val t = sessionTitleFrom("帮我改一下这个文件，再把测试跑一遍看看")
        assertTrue("应在逗号处断开，实际 $t", t.startsWith("帮我改一下这个文件"))
        assertFalse("不应带上逗号，实际 $t", t.contains("，"))
    }

    @Test
    fun `标题不劈开英文单词`() {
        // build.gradle 被劈成 build.gradl 会很难看
        val src = "please check the build.gradle file for errors"
        val t = sessionTitleFrom(src)
        assertFalse("不应把单词截断，实际 $t", t.endsWith("gradl…"))
        val body = t.removeSuffix("…")
        // 核心断言：切点必须落在词边界上（原文中切点前后不能同时是字母数字）
        val atWordBoundary = body.length == src.length ||
            !(src[body.length - 1].isLetterOrDigit() && src[body.length].isLetterOrDigit())
        assertTrue("切点应在词边界，实际 body=「$body」", atWordBoundary)
    }

    @Test
    fun `标题全角空格也算断点`() {
        // 全角空格在 limit 之内且位置够靠后时，应在这里断开而不是硬切
        val t = sessionTitleFrom("第一段内容说明写得比较长　第二段继续补充更多细节")
        assertFalse("应在全角空格处断，实际 $t", t.contains("　"))
        assertTrue("应保留前半段，实际 $t", t.startsWith("第一段内容说明写得比较长"))
    }

    // ---------------- 媒体产物路径解析 ----------------

    @Test
    fun `解析已生成图片路径`() {
        val out = "已生成图片：/sdcard/Pictures/JiShu/img_1.png\n体积：128KB"
        assertEquals("/sdcard/Pictures/JiShu/img_1.png", parseMediaArtifactPath(out))
    }

    @Test
    fun `解析已生成视频路径`() {
        val out = "已生成视频：/sdcard/Movies/JiShu/video_2.mp4\n体积：2048KB"
        assertEquals("/sdcard/Movies/JiShu/video_2.mp4", parseMediaArtifactPath(out))
    }

    @Test
    fun `非媒体工具输出返回 null`() {
        assertEquals(null, parseMediaArtifactPath("exit=0\n--- stdout ---\nhello"))
        assertEquals(null, parseMediaArtifactPath(""))
    }

    @Test
    fun `路径在文本中间也能认出来`() {
        val out = "开始\n已生成图片：/a/b.png\n完成"
        assertEquals("/a/b.png", parseMediaArtifactPath(out))
    }
}
