package dev.jishu.agent

import dev.jishu.agent.script.ActResult
import dev.jishu.agent.script.ScriptActions
import dev.jishu.agent.script.ScriptParseError
import dev.jishu.agent.script.ScriptParser
import dev.jishu.agent.script.ScriptRunner
import dev.jishu.agent.script.Stmt
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 脚本解释器单测。
 *
 * 解释器是不能靠「跑一遍看看」来验的东西：分支走错、循环多跑一次、
 * goto 跳错位置，在真机上只是表现为「点了不该点的东西」，很难回溯。
 * 所以这里用假的 ScriptActions 把界面能力换掉，只验语义。
 */
class ScriptInterpreterTest {

    /** 记录所有调用的假界面：findText 的返回由外部脚本控制 */
    private class FakeActions(
        private val texts: MutableSet<String> = mutableSetOf(),
        /** findText("more") 连续返回 true 的次数，用来控制循环退出 */
        private var moreTimes: Int = 0,
        private val clickable: Set<String> = emptySet(),
    ) : ScriptActions {
        val clicked = ArrayList<String>()
        val logs = ArrayList<String>()
        val inputs = ArrayList<String>()

        fun textNow(s: String): Boolean {
            if (s == "more") {
                if (moreTimes > 0) {
                    moreTimes--
                    return true
                }
                return false
            }
            return s in texts
        }

        override fun clickByText(t: String) = click(t)
        override fun clickById(id: String) = click(id)
        override fun clickByDesc(d: String) = click(d)
        override fun tap(x: Float, y: Float) = ActResult(true, "已点击 ($x,$y)").also {
            clicked.add("@$x,$y")
        }

        private fun click(t: String): ActResult {
            return if (clickable.isEmpty() || t in clickable) {
                clicked.add(t)
                ActResult(true, "已点击：$t")
            } else {
                ActResult(false, "未找到包含「$t」的控件")
            }
        }

        override fun longPress(x: Float, y: Float, ms: Long) = ActResult(true, "已长按")
        override fun inputText(t: String) = ActResult(true, "已输入").also { inputs.add(t) }
        override fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, ms: Long) = ActResult(true, "已滑动")
        override fun global(action: String) = ActResult(true, "已$action")
        override fun launchApp(pkg: String) = ActResult(true, "已启动 $pkg")
        override fun findText(t: String) = textNow(t)
        override fun findId(id: String) = textNow(id)
        override fun findDesc(d: String) = textNow(d)
        override fun currentPackage() = "com.test.app"
        override fun captureScreen(file: File) = false
    }

    private fun run(script: String, actions: FakeActions = FakeActions()): String =
        runBlocking {
            ScriptRunner(actions, File(System.getProperty("java.io.tmpdir") ?: "/tmp")).run(script)
        }

    // ---------------- 解析 ----------------

    @Test
    fun parse_simpleCall() {
        val s = ScriptParser.parse("""click_text("发送")""")
        assertEquals(1, s.size)
        assertTrue(s[0] is Stmt.Call)
        assertEquals("click_text", (s[0] as Stmt.Call).name)
    }

    @Test
    fun parse_ifElifElse() {
        val s = ScriptParser.parse(
            """
            if find_text("a"):
              log("1")
            elif find_text("b"):
              log("2")
            else:
              log("3")
            """.trimIndent(),
        )
        val iff = s[0] as Stmt.If
        assertEquals(3, iff.branches.size)
        assertEquals(null, iff.branches[2].cond)
    }

    @Test
    fun parse_tabIndentRejected() {
        try {
            ScriptParser.parse("if find_text(\"a\"):\n\tlog(\"x\")")
            throw AssertionError("应该报错")
        } catch (e: ScriptParseError) {
            assertTrue(e.message!!.contains("Tab"))
        }
    }

    @Test
    fun parse_unknownGotoLabelRejected() {
        try {
            ScriptParser.parse("goto nowhere")
            throw AssertionError("应该报错")
        } catch (e: ScriptParseError) {
            assertTrue(e.message!!.contains("找不到顶层标签"))
        }
    }

    @Test
    fun parse_missingColonRejected() {
        try {
            ScriptParser.parse("repeat 3\n  click_text(\"x\")")
            throw AssertionError("应该报错")
        } catch (e: ScriptParseError) {
            assertTrue(e.message!!.contains("repeat"))
        }
    }

    // ---------------- 执行 ----------------

    @Test
    fun run_ifBranchTakesMatchingPath() {
        val fake = FakeActions(texts = mutableSetOf("在线"))
        val out = run(
            """
            if find_text("在线"):
              click_text("打电话")
            else:
              click_text("留言")
            """.trimIndent(),
            fake,
        )
        assertTrue(out.startsWith("✓"))
        assertEquals(listOf("打电话"), fake.clicked)
    }

    @Test
    fun run_repeatRunsExactTimes() {
        val fake = FakeActions(clickable = setOf("下一条"))
        run(
            """
            repeat 3:
              click_text("下一条")
            """.trimIndent(),
            fake,
        )
        assertEquals(3, fake.clicked.size)
    }

    @Test
    fun run_breakLeavesLoop() {
        val fake = FakeActions(texts = mutableSetOf("目标"))
        run(
            """
            repeat 10:
              if find_text("目标"):
                break
              click_text("下一条")
            """.trimIndent(),
            fake,
        )
        assertEquals(0, fake.clicked.size)
    }

    @Test
    fun run_whileStopsWhenConditionFalse() {
        val fake = FakeActions(moreTimes = 3)
        run(
            """
            while find_text("more") max_iterations 20:
              click_text("x")
            """.trimIndent(),
            fake,
        )
        assertEquals(3, fake.clicked.size)
    }

    @Test
    fun run_gotoLoopsUntilConditionFalse() {
        val fake = FakeActions(moreTimes = 3)
        val out = run(
            """
            label loop
            if find_text("more"):
              click_text("x")
              goto loop
            log("跑完了")
            """.trimIndent(),
            fake,
        )
        assertTrue(out.startsWith("✓"))
        assertEquals(3, fake.clicked.size)
        assertTrue(out.contains("跑完了"))
    }

    @Test
    fun run_variableInterpolation() {
        val fake = FakeActions()
        run(
            """
            var who = "张三"
            click_text("${'$'}who")
            input_text("给 ${'$'}who 发消息")
            """.trimIndent(),
            fake,
        )
        assertEquals(listOf("张三"), fake.clicked)
        assertEquals(listOf("给 张三 发消息"), fake.inputs)
    }

    @Test
    fun run_undefinedVariableFails() {
        val out = run("""click_text("${'$'}nobody")""")
        assertTrue(out.startsWith("✗"))
        assertTrue(out.contains("未定义"))
    }

    @Test
    fun run_actionFailureAborts() {
        val out = run("""click_text("不存在")""", FakeActions(clickable = setOf("别的")))
        assertTrue(out.startsWith("✗"))
        assertTrue(out.contains("第 1 行"))
    }

    @Test
    fun run_unknownActionFails() {
        val out = run("""teleport("火星")""")
        assertTrue(out.startsWith("✗"))
        assertTrue(out.contains("未知动作"))
    }

    @Test
    fun run_assertFailureAborts() {
        val out = run("""assert_text("成功", 1)""")
        assertTrue(out.startsWith("✗"))
        assertTrue(out.contains("断言失败"))
    }

    @Test
    fun run_packageIsCondition() {
        val fake = FakeActions()
        val out = run(
            """
            if package_is("com.test.app"):
              log("在目标应用里")
            """.trimIndent(),
            fake,
        )
        assertTrue(out.contains("在目标应用里"))
    }
}
