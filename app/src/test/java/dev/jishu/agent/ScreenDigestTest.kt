package dev.jishu.agent

import dev.jishu.agent.core.parseUiTree
import dev.jishu.agent.core.parseUiNodeLine
import org.junit.Assert.*
import org.junit.Test

/** 屏幕控件树结构化单测：解析宽容度 + 摘要组织。 */
class ScreenDigestTest {

    /** 真实 dumpTree 输出样本（A11yService.describe 的格式）。 */
    private val dump = """
        package=dev.jishu.agent
          LinearLayout text="设置" @(720,180)
            TextView#settings_title text="设置" @(120,200)
            MaterialButton#btn_model text="模型" [click] @(360,400)
            EditText#input_search hint="搜索设置" [edit] @(720,560)
            Switch#sw_dark [checked] @(1300,700)
          TextView text="以上设置改完立即生效" @(720,2900)
    """.trimIndent()

    @Test
    fun parse_packageAndNodes() {
        val s = parseUiTree(dump)
        assertEquals("dev.jishu.agent", s.packageName)
        assertFalse(s.truncated)
        assertTrue(s.nodes.size >= 5)
    }

    @Test
    fun parse_nodeFields() {
        val n = parseUiNodeLine("""    MaterialButton#btn_model text="模型" [click] @(360,400)""")!!
        assertEquals("MaterialButton", n.cls)
        assertEquals("btn_model", n.viewId)
        assertEquals("模型", n.text)
        assertTrue(n.clickable)
        assertEquals(360, n.cx)
        assertEquals(400, n.cy)
        assertEquals(2, n.depth)
        assertTrue(n.actionable)
    }

    @Test
    fun parse_editableAndChecked() {
        val e = parseUiNodeLine("""  EditText#q hint="搜一下" [edit] @(10,20)""")!!
        assertTrue(e.editable)
        assertEquals("搜一下", e.hint)
        val c = parseUiNodeLine("""  Switch [checked] @(1,2)""")!!
        assertTrue(c.checked)
        assertTrue(c.actionable)
    }

    @Test
    fun parse_invalidLines_skipped() {
        assertNull(parseUiNodeLine("package=dev.jishu.agent"))
        assertNull(parseUiNodeLine("…（已达 150 节点上限）"))
        assertNull(parseUiNodeLine(""))
        // 纯壳容器（无文本、无操作标志）不算节点
        assertNull(parseUiNodeLine("  FrameLayout @(5,5)"))
    }

    @Test
    fun actionable_onlyRealTargets() {
        val s = parseUiTree(dump)
        val act = s.actionable()
        // click + edit + checked 三类，共 3 个
        assertEquals(3, act.size)
        assertTrue(act.any { it.viewId == "btn_model" })
        assertTrue(act.any { it.viewId == "input_search" })
        assertTrue(act.any { it.viewId == "sw_dark" })
        // 纯展示文本不在可操作列表里
        assertFalse(act.any { it.text == "以上设置改完立即生效" })
    }

    @Test
    fun find_byTextAndId() {
        val s = parseUiTree(dump)
        assertEquals(1, s.find("模型").size)
        assertEquals("btn_model", s.find("btn_model").first().viewId)
        // 大小写不敏感
        assertEquals(1, s.find("BTN_MODEL").size)
        // onlyActionable 过滤：这句只出现在不可点的纯文本节点上，应被排除
        // （不能用「设置」——输入框的 hint「搜索设置」也含它，且输入框本身可操作）
        assertTrue(s.find("立即生效", onlyActionable = true).isEmpty())
    }

    @Test
    fun digest_ordersActionsBeforeTexts() {
        val s = parseUiTree(dump)
        val d = s.digest()
        assertTrue(d.contains("可操作元素"))
        assertTrue(d.contains("屏上文字"))
        assertTrue(d.contains("@(360,400)"))
        // 可操作段在文字段之前
        assertTrue(d.indexOf("可操作元素") < d.indexOf("屏上文字"))
    }

    @Test
    fun digest_respectsMaxChars() {
        val s = parseUiTree(dump)
        val d = s.digest(maxChars = 80)
        assertTrue(d.length <= 100)
        assertTrue(d.contains("摘要已截断"))
    }

    @Test
    fun truncated_flagDetected() {
        val s = parseUiTree(dump + "\n…（已达 150 节点上限，可提高 max_nodes 或缩小范围）")
        assertTrue(s.truncated)
        assertTrue(s.summary().contains("已截断"))
    }

    @Test
    fun brief_labelFallback() {
        val s = parseUiTree(dump)
        val sw = s.nodes.first { it.viewId == "sw_dark" }
        // 无 text/desc/hint，label 退到 viewId
        assertEquals("sw_dark", sw.label)
        assertTrue(sw.brief().contains("已勾选"))
    }

    @Test
    fun emptyDump_noCrash() {
        val s = parseUiTree("")
        assertEquals(0, s.nodes.size)
        assertTrue(s.digest().contains("共 0 个节点"))
    }
}
