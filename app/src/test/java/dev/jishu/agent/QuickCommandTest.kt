package dev.jishu.agent

import dev.jishu.agent.core.QuickCommand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 快捷指令的单测，重点盯一个真实 bug：
 * 「设置页关掉某条指令的显示开关，结果列表里多出一条一模一样的」。
 *
 * 根因是 defaults() 里每条用默认参数 newId()（随机 UUID）。用户还没写过
 * quick_cmds_json 时，Prefs.quickCommands 每次读取都会重新跑一遍 defaults()，
 * 于是同一条指令每次拿到的 id 都不同 → upsert 按 id 永远匹配不到旧记录 → 追加。
 * 现在默认 id 由 stableId(label) 确定性生成，并且 upsert 额外按业务字段兜底。
 */
class QuickCommandTest {

    @Test
    fun `默认指令每次生成的 id 都相同`() {
        val a = QuickCommand.defaults()
        val b = QuickCommand.defaults()
        assertEquals(a.map { it.id }, b.map { it.id })
    }

    @Test
    fun `默认指令的 id 在列表内不重复`() {
        val ids = QuickCommand.defaults().map { it.id }
        assertEquals(ids.size, ids.toSet().size)
    }

    @Test
    fun `默认指令默认都是显示的`() {
        assertTrue(QuickCommand.defaults().all { it.enabled })
    }

    @Test
    fun `按 id 命中时原地替换且数量不变`() {
        val list = QuickCommand.defaults()
        val target = list.first()
        val out = QuickCommand.upsertInto(list, target.copy(enabled = false))

        assertEquals(list.size, out.size)
        assertEquals(false, out.first { it.id == target.id }.enabled)
    }

    @Test
    fun `关掉再打开不会产生重复项`() {
        var list = QuickCommand.defaults()
        val target = list.first()

        // 模拟用户连续点开关：关 → 开 → 关
        list = QuickCommand.upsertInto(list, target.copy(enabled = false))
        list = QuickCommand.upsertInto(list, target.copy(enabled = true))
        list = QuickCommand.upsertInto(list, target.copy(enabled = false))

        assertEquals(QuickCommand.defaults().size, list.size)
        assertEquals(false, list.first { it.id == target.id }.enabled)
    }

    /**
     * 关键回归：老版本已经把随机 id 写进设备了。
     * 此时拿一条同内容但不同 id 的记录去 upsert，必须命中老记录并原地替换，
     * 而不是再追加一条 —— 否则用户升级后第一次点开关仍旧会「复制」。
     */
    @Test
    fun `老数据随机 id 靠名称内容兜底命中不追加`() {
        val legacy = QuickCommand(
            id = "q_deadbeef", // 老版本随机生成的 id
            label = "看屏幕",
            content = "看看我当前屏幕上是什么，用一句话说明。",
            enabled = true,
        )
        val list = listOf(legacy, QuickCommand(id = "q_keep", label = "查电量", content = "查电量"))

        // 新版本用 stableId 生成的同一条指令，id 与老数据不同
        val incoming = legacy.copy(id = "q_a1b2c3d4", enabled = false)
        val out = QuickCommand.upsertInto(list, incoming)

        assertEquals(2, out.size)
        assertEquals(false, out.first { it.label == "看屏幕" }.enabled)
    }

    @Test
    fun `新增一条不相关内容时正常追加`() {
        val list = QuickCommand.defaults()
        val out = QuickCommand.upsertInto(list, QuickCommand(label = "自定义", content = "做点别的"))

        assertEquals(list.size + 1, out.size)
        assertEquals("自定义", out.last().label)
    }

    @Test
    fun `名称或内容不同的指令不会被误判为同一条`() {
        val list = listOf(QuickCommand(id = "q_1", label = "看屏幕", content = "A"))
        val out = QuickCommand.upsertInto(list, QuickCommand(id = "q_2", label = "看屏幕", content = "B"))

        assertEquals(2, out.size)
    }

    @Test
    fun deepResearchBuiltinExists() {
        val list = QuickCommand.defaults()
        val deep = list.firstOrNull { it.label == QuickCommand.DEEP_RESEARCH_LABEL }
        assertTrue(deep != null)
        assertEquals(QuickCommand.DEEP_RESEARCH_PROMPT, deep?.content)
        assertTrue(deep?.enabled == true)
        // id 必须稳定，避免每次读取都新增一条
        assertEquals(QuickCommand.deepResearch().id, deep?.id)
    }
}
