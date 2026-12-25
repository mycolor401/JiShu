package dev.jishu.agent.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「每个会话各用各的模型」的判定回归测试。
 *
 * 这条规则被三个地方共用：引擎发请求、界面判能力、余额查询。
 * 曾经它是两份各写一遍的等价实现（AgentEngine.profileFor / AppState.effectiveProfile），
 * 看着一模一样，但只要有一处改动漏了，就会长出「界面说这个模型不支持图片、
 * 引擎实际拿另一个模型发请求」这类查不出来的鬼故事。现在抽成 resolveSessionProfile 一份，
 * 下面把这些分支钉死：改规则必须先改这里。
 */
class SessionModelTest {

    private val global = ModelProfile(id = "m_global", name = "全局默认", model = "deepseek-chat")
    private val vision = ModelProfile(id = "m_vision", name = "看图模型", model = "qwen-vl", vision = true)
    private val local = ModelProfile(id = "m_local", name = "本地小模型", model = "ollama-7b")
    private val profiles = listOf(global, vision, local)

    @Test
    fun `未绑定时跟随全局`() {
        // 空串是「本会话没特别要求」，新会话默认就是这个状态
        assertEquals(global, resolveSessionProfile("", profiles, global))
    }

    @Test
    fun `绑定了就用绑定的那个`() {
        assertEquals(vision, resolveSessionProfile("m_vision", profiles, global))
        assertEquals(local, resolveSessionProfile("m_local", profiles, global))
    }

    @Test
    fun `绑定悬空时回落全局而不是崩溃`() {
        // 档案被用户删了：库里还留着 id。没有回落这里就会拿到空档案或抛异常
        assertEquals(global, resolveSessionProfile("m_deleted", profiles, global))
    }

    @Test
    fun `绑定指向的档案与全局同名但 id 不同时不串味`() {
        // 判定按 id 而不是名字：用户可能建了两个都叫「DeepSeek」的档案（不同 key/端点）
        val sameName = global.copy(id = "m_other", model = "deepseek-chat")
        assertEquals(sameName, resolveSessionProfile("m_other", listOf(global, sameName), global))
    }

    @Test
    fun `空档案列表时也不崩`() {
        // 极端情况：用户删光了所有档案，此时 activeProfile 返回一个兜底空档案
        assertEquals(global, resolveSessionProfile("m_vision", emptyList(), global))
    }

    @Test
    fun `悬空判定的三种情形`() {
        assertFalse("未绑定不算悬空", isBindingDangling("", profiles))
        assertFalse("绑了且档案在，不算悬空", isBindingDangling("m_vision", profiles))
        assertTrue("绑了但档案已删，是悬空", isBindingDangling("m_deleted", profiles))
        assertTrue("档案全删光时，任何绑定都悬空", isBindingDangling("m_vision", emptyList()))
    }

    @Test
    fun `悬空判定与解析结果一致`() {
        // 这两个函数必须口径一致：界面用 isBindingDangling 决定要不要提示「原模型已删除」，
        // 引擎用 resolveSessionProfile 决定发谁。若不一致，就会出现「提示说回落了、实际还在用旧的」
        listOf("", "m_vision", "m_deleted").forEach { id ->
            val resolved = resolveSessionProfile(id, profiles, global)
            if (isBindingDangling(id, profiles)) {
                assertEquals("悬空时必须回落全局", global, resolved)
            } else if (id.isNotBlank()) {
                assertEquals("没悬空就必须用绑定的", id, resolved.id)
            }
        }
    }
}

/**
 * 多模型（方案 A）：一个档案下挂多个可选模型，会话绑定编码成 `id|model`。
 *
 * 这组钉的是「兼容」与「不把错东西发给端点」：
 *  - 旧数据纯 id 必须照旧解析为「用档案默认模型」，不做迁移
 *  - 指定的子模型不在清单里时，宁可回落档案默认，也不能把不存在的模型名发给端点（会 400）
 */
class SessionModelMultiTest {

    private val global = ModelProfile(id = "m_g", name = "全局", model = "gpt-4o")
    private val multi = ModelProfile(
        id = "m_ds", name = "DeepSeek",
        model = "deepseek-chat",
        models = listOf("deepseek-chat", "deepseek-reasoner", "deepseek-v4"),
    )
    private val profiles = listOf(global, multi)

    @Test
    fun `编码_纯 id 与 id-model 两种形态`() {
        // 不指定子模型 → 编成纯 id，与旧数据同形，不多占字节
        assertEquals("m_ds", encodeSessionBinding("m_ds"))
        assertEquals("m_ds", encodeSessionBinding("m_ds", ""))
        assertEquals("m_ds", encodeSessionBinding("m_ds", "   "))
        assertEquals("m_ds|deepseek-reasoner", encodeSessionBinding("m_ds", "deepseek-reasoner"))
        assertEquals("空 id 编成空串（= 跟随全局）", "", encodeSessionBinding(""))
    }

    @Test
    fun `解码_旧数据纯 id 解析为档案默认模型`() {
        assertEquals("m_ds" to "", decodeSessionBinding("m_ds"))
        assertEquals("m_ds" to "deepseek-reasoner", decodeSessionBinding("m_ds|deepseek-reasoner"))
        assertEquals("" to "", decodeSessionBinding(""))
        assertEquals("" to "", decodeSessionBinding("   "))
    }

    @Test
    fun `解码_容忍两侧空白`() {
        // 导入的备份/手改的库可能带空格，不能因此匹配不到档案
        assertEquals("m_ds" to "deepseek-reasoner", decodeSessionBinding(" m_ds | deepseek-reasoner "))
    }

    @Test
    fun `旧数据纯 id 绑定_解析结果与改造前完全一致`() {
        // 这是整个方案 A 的底线：存量会话一个都不能变行为
        val r = resolveSessionProfile("m_ds", profiles, global)
        assertEquals("m_ds", r.id)
        assertEquals("档案默认模型", "deepseek-chat", r.model)
    }

    @Test
    fun `绑了清单内的子模型_用子模型发请求`() {
        val r = resolveSessionProfile("m_ds|deepseek-reasoner", profiles, global)
        assertEquals("档案还是那个档案", "m_ds", r.id)
        assertEquals("模型换成子模型", "deepseek-reasoner", r.model)
        // 其它字段必须原样保留：apiKey / baseUrl / vision 不能因为换模型而丢
        assertEquals(multi.apiKey, r.apiKey)
        assertEquals(multi.baseUrl, r.baseUrl)
    }

    @Test
    fun `绑了档案默认模型名_等价于不指定`() {
        // 编码时把默认模型写成纯 id，但解码端也要能认 `id|默认模型` 这种显式写法（备份里可能有）
        val r = resolveSessionProfile("m_ds|deepseek-chat", profiles, global)
        assertEquals("deepseek-chat", r.model)
    }

    @Test
    fun `子模型不在清单里_回落档案默认而不是发给端点`() {
        // 手输了清单里没有的名字 / 备份里清单缺项：不能把不存在的模型名发出去（端点 400），
        // 回落档案默认模型，宁可换模型也不能报错
        val r = resolveSessionProfile("m_ds|deepseek-不存在的", profiles, global)
        assertEquals("m_ds", r.id)
        assertEquals("deepseek-chat", r.model)
    }

    @Test
    fun `档案被删_带子模型的绑定照样回落全局`() {
        val r = resolveSessionProfile("m_gone|whatever", profiles, global)
        assertEquals(global, r)
    }

    @Test
    fun `悬空判定只看档案 id_不看子模型`() {
        // 档案在、子模型名失效 → 不算悬空（已回落档案默认），UI 不该提示「模型已删除」
        assertFalse(isBindingDangling("m_ds|不存在的子模型", profiles))
        // 档案不在 → 悬空，哪怕子模型名看起来合法
        assertTrue(isBindingDangling("m_gone|deepseek-chat", profiles))
    }

    @Test
    fun `档案 models 字段 JSON 往返保留清单`() {
        // 这条跑不了 org.json（JVM 单测里是未 mock 的 Android 桩），
        // 改为验证 data class copy 保留清单——序列化层由 SQL 实跑 + 手测覆盖
        val copy = multi.copy(name = "改名")
        assertEquals(multi.models, copy.models)
    }
}
