package dev.jishu.agent.core

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 模型名显示简化的边界测试。
 *
 * 这里的每条都对应一个真实踩过的坑：去前缀不能误伤 Ollama 的规格标签、
 * 中间截断不能吃掉版本号、显示串绝不能被拿去当模型 id 发请求。
 */
class ModelNameTest {

    @Test
    fun `去掉最后一个斜杠之前的厂商前缀`() {
        assertEquals("deepseek-v4.1-flash", ModelName.stripVendor("workbuddy/deepseek-v4.1-flash"))
        assertEquals("flash", ModelName.stripVendor("qwenwork/flash"))
        // 多级路由只去最后一段前面的全部，模型名本身保留完整
        assertEquals("minimax-m2.5", ModelName.stripVendor("a/b/minimax-m2.5"))
    }

    @Test
    fun `没有斜杠时原样返回`() {
        assertEquals("deepseek-chat", ModelName.stripVendor("deepseek-chat"))
        assertEquals("MiniMax-M3.1-Flash", ModelName.stripVendor("MiniMax-M3.1-Flash"))
    }

    @Test
    fun `冒号是规格标签 不能当前缀砍掉`() {
        // Ollama 的 llama3:8b 里冒号后面是规格，砍掉会把两个不同模型显示成同一个
        assertEquals("llama3:8b", ModelName.stripVendor("llama3:8b"))
        assertEquals("llama3:70b", ModelName.stripVendor("llama3:70b"))
    }

    @Test
    fun `不规范的斜杠写法不擅自改写`() {
        // `/foo` 与 `foo/` 本身就不规范，改写会让显示名和真实 id 对不上
        assertEquals("/foo", ModelName.stripVendor("/foo"))
        assertEquals("foo/", ModelName.stripVendor("foo/"))
    }

    @Test
    fun `两端空白要清掉`() {
        assertEquals("flash", ModelName.stripVendor("  qwenwork/flash  "))
    }

    @Test
    fun `超长时中间截断保留首尾`() {
        // 尾部省略会把版本号吃掉：deepseek-v4.1-flash 与 deepseek-v4.1-pro 截完一模一样
        val s = "deepseek-v4.1-flash"
        val out = ModelName.middleEllipsis(s, 10)
        assertEquals(10, out.length)
        assertEquals('d', out.first())
        assertEquals('h', out.last())
        assertEquals(true, out.contains(ModelName.ELLIPSIS))
    }

    @Test
    fun `不超长时原样返回`() {
        assertEquals("deepseek-chat", ModelName.middleEllipsis("deepseek-chat", 20))
        // 恰好等长也不算超长
        assertEquals("deepseek-chat", ModelName.middleEllipsis("deepseek-chat", 13))
    }

    @Test
    fun `截断结果长度恒不超过上限`() {
        for (max in 1..40) {
            val out = ModelName.middleEllipsis("deepseek-v4.1-flash-1017", max)
            assertEquals("max=$max 时长度超限", true, out.length <= max)
        }
    }

    @Test
    fun `上限为 0 或负数返回空串`() {
        assertEquals("", ModelName.middleEllipsis("deepseek-chat", 0))
        assertEquals("", ModelName.middleEllipsis("deepseek-chat", -3))
    }

    @Test
    fun `short 先去前缀再截断`() {
        // 去前缀后已经够短，就不该出现省略号
        assertEquals("flash", ModelName.short("qwenwork/flash", 16))
        // 去前缀后仍超长才截断
        val out = ModelName.short("workbuddy/deepseek-v4.1-flash-1017", 12)
        assertEquals(12, out.length)
        assertEquals(false, out.contains("/"))
    }

    @Test
    fun `short 默认上限 16`() {
        val out = ModelName.short("workbuddy/deepseek-v4.1-flash-1017")
        assertEquals(16, out.length)
    }
}
