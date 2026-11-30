package dev.jishu.agent.script

import dev.jishu.agent.core.Safe
import dev.jishu.agent.core.safe
import dev.jishu.agent.gui.A11yService
import kotlinx.coroutines.delay
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 一个动作的结果。ok=false 时脚本默认中断，避免后续步骤在错误界面上继续乱点。 */
data class ActResult(val ok: Boolean, val msg: String)

/**
 * 脚本能用的所有界面能力。
 *
 * 抽成接口是为了单测：跑脚本解释器不需要真机无障碍服务，
 * 用假实现就能验证「if 分支走对了没、循环次数对不对、goto 会不会跳回」。
 */
interface ScriptActions {
    fun clickByText(t: String): ActResult
    fun clickById(id: String): ActResult
    fun clickByDesc(d: String): ActResult
    fun tap(x: Float, y: Float): ActResult
    fun longPress(x: Float, y: Float, ms: Long): ActResult
    fun inputText(t: String): ActResult
    fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, ms: Long): ActResult
    fun global(action: String): ActResult
    fun launchApp(pkg: String): ActResult
    fun findText(t: String): Boolean
    fun findId(id: String): Boolean
    fun findDesc(d: String): Boolean
    fun currentPackage(): String
    fun captureScreen(file: File): Boolean
}

/** 真机实现：包一层 A11yService，按文案前缀判定成败 */
class A11yScriptActions(private val svc: A11yService?) : ScriptActions {

    private fun wrap(block: (A11yService) -> String): ActResult {
        val s = svc ?: return ActResult(false, "无障碍服务未开启")
        // 不能用 runCatching：它会把协程取消当成普通失败吞掉，脚本在取消后还会继续往下跑
        val msg = try {
            block(s)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            Safe.warn("script.action", e)
            "动作异常：${e.message}"
        }
        return ActResult(msg.startsWith("已"), msg)
    }

    override fun clickByText(t: String) = wrap { it.clickByText(t) }
    override fun clickById(id: String) = wrap { it.clickById(id) }
    override fun clickByDesc(d: String) = wrap { it.clickByDesc(d) }
    override fun tap(x: Float, y: Float) = wrap { it.tap(x, y) }
    override fun longPress(x: Float, y: Float, ms: Long) = wrap { it.longPress(x, y, ms) }
    override fun inputText(t: String) = wrap { it.inputText(t) }
    override fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, ms: Long) =
        wrap { it.swipe(x1, y1, x2, y2, ms) }
    override fun global(action: String) = wrap { it.global(action) }
    override fun launchApp(pkg: String) = wrap { it.launchApp(pkg) }

    override fun findText(t: String): Boolean =
        safe("script.findText", false) { svc?.findNodes(t, "", "", 1)?.isNotEmpty() == true }

    override fun findId(id: String): Boolean =
        safe("script.findId", false) { svc?.findNodes("", id, "", 1)?.isNotEmpty() == true }

    override fun findDesc(d: String): Boolean =
        safe("script.findDesc", false) { svc?.findNodes("", "", d, 1)?.isNotEmpty() == true }

    override fun currentPackage(): String = svc?.currentPkg() ?: ""
    override fun captureScreen(file: File): Boolean =
        safe("script.captureScreen", false) { svc?.captureScreen(file) == true }
}

private class GotoSignal(val name: String) : Exception()
private class BreakSignal : Exception()

/**
 * 脚本解释器。
 *
 * 设计取舍：
 *  - 动作失败默认中断（除非用 if find_* 做守卫）。半路失败还继续点，只会把事情搞得更乱；
 *  - 顶层 label + goto 支持「处理完一条再来一条」这种无限流，配合 max_steps 防死循环；
 *  - 所有等待都可被打断（取消任务时协程取消，不会挂着转圈）。
 */
class ScriptRunner(
    private val actions: ScriptActions,
    private val shotDir: File,
    private val onLog: (String) -> Unit = {},
) {
    private val vars = HashMap<String, String>()
    private val sb = StringBuilder()
    private var steps = 0
    private var startedAt = 0L

    /** 条件分支整块未命中的次数：用来把「全部步骤完成」和「其实什么都没做」区分开 */
    private var skippedBlocks = 0

    private val maxSteps = 3000

    suspend fun run(body: String): String {
        val stmts = try {
            ScriptParser.parse(body)
        } catch (e: ScriptParseError) {
            return "✗ 语法错误 ${e.message}"
        }
        vars.clear()
        sb.setLength(0)
        steps = 0
        skippedBlocks = 0
        startedAt = System.currentTimeMillis()

        val err = try {
            execTopLevel(stmts)
            null
        } catch (e: ScriptError) {
            e.message
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            "执行异常：${e.javaClass.simpleName}: ${e.message}"
        }

        val cost = System.currentTimeMillis() - startedAt
        val head = if (err == null) {
            if (skippedBlocks > 0)
                "✓ 脚本执行完成（$steps 步，其中 $skippedBlocks 处条件未命中被跳过，${cost}ms）"
            else
                "✓ 脚本执行完成（$steps 步，${cost}ms）"
        } else {
            "✗ 脚本中断：$err（已执行 $steps 步，${cost}ms）"
        }
        return buildString {
            appendLine(head)
            if (sb.isNotEmpty()) {
                appendLine("---- 执行日志 ----")
                append(sb.toString().trimEnd())
            }
        }.trimEnd()
    }

    private suspend fun execTopLevel(stmts: List<Stmt>) {
        val labels = HashMap<String, Int>()
        stmts.forEachIndexed { i, s -> if (s is Stmt.LabelStmt) labels[s.name] = i }
        var pc = 0
        while (pc < stmts.size) {
            if (++steps > maxSteps) {
                throw ScriptError("执行步数超过 $maxSteps，疑似死循环（检查 goto / repeat / while）")
            }
            try {
                exec(stmts[pc])
                pc++
            } catch (g: GotoSignal) {
                val target = labels[g.name] ?: throw ScriptError("goto 找不到标签「${g.name}」")
                note("↩ 跳到 label ${g.name}")
                pc = target
            }
        }
    }

    private suspend fun exec(s: Stmt) {
        when (s) {
            is Stmt.LabelStmt -> { /* 标记点，无动作 */ }
            is Stmt.GotoStmt -> throw GotoSignal(s.name)
            is Stmt.BreakStmt -> throw BreakSignal()
            is Stmt.LogStmt -> note("· " + interp(unquote(s.text)))
            is Stmt.Assign -> {
                val v = eval(s.expr)
                vars[s.varName] = v
                note("· ${s.varName} = \"$v\"")
            }
            is Stmt.If -> {
                for (b in s.branches) {
                    val hit = b.cond == null || evalCond(b.cond)
                    if (hit) {
                        execBlock(b.body)
                        return
                    }
                }
                // 所有分支都不命中：以前是静默 return，日志里什么都看不到，
                // 用户会以为「脚本跑完了、事情做完了」，其实一步都没执行。
                skippedBlocks++
                note("⊘ 第 ${s.line} 行：条件未命中，跳过整个 if 块")
            }
            is Stmt.Repeat -> {
                val n = num(s.timesExpr).toInt().coerceIn(0, 1000)
                note("↻ repeat $n")
                try {
                    repeat(n) { execBlock(s.body) }
                } catch (_: BreakSignal) {
                    note("↩ break")
                }
            }
            is Stmt.WhileStmt -> {
                var iter = 0
                try {
                    while (iter < s.maxIterations) {
                        if (!evalCond(s.cond)) break
                        iter++
                        execBlock(s.body)
                    }
                } catch (_: BreakSignal) {
                    note("↩ break")
                }
                if (iter >= s.maxIterations) note("⚠ while 达到上限 ${s.maxIterations} 次，已停止")
            }
            is Stmt.Call -> call(s)
        }
    }

    private suspend fun execBlock(list: List<Stmt>) {
        for (x in list) {
            if (++steps > maxSteps) throw ScriptError("执行步数超过 $maxSteps，疑似死循环")
            exec(x)
        }
    }

    // ---------------- 动作分发 ----------------

    private suspend fun call(s: Stmt.Call) {
        val name = s.name
        val pos = ArrayList<String>()
        val named = HashMap<String, String>()
        s.args.forEach { a ->
            val eq = indexOfTopLevelEq(a)
            if (eq > 0) named[a.substring(0, eq).trim()] = a.substring(eq + 1).trim()
            else pos.add(a)
        }
        fun arg(i: Int, def: String? = null): String {
            val raw = pos.getOrNull(i) ?: def ?: throw ScriptError("第 ${s.line} 行：$name 缺少第 ${i + 1} 个参数")
            return eval(raw)
        }
        fun namedArg(key: String): String? = named[key]?.let { eval(it) }

        when (name) {
            "launch" -> act(s, actions.launchApp(arg(0)))
            "wait" -> {
                val ms = num(arg(0)).toLong().coerceIn(0, 60_000)
                note("⏳ 等待 ${ms}ms")
                delay(ms)
            }
            "click_text" -> act(s, actions.clickByText(arg(0)))
            "click_id" -> act(s, actions.clickById(arg(0)))
            "click_desc" -> act(s, actions.clickByDesc(arg(0)))
            "click_xy" -> act(s, actions.tap(num(arg(0)), num(arg(1))))
            "long_press" -> act(
                s,
                actions.longPress(num(arg(0)), num(arg(1)), num(arg(2, "800")).toLong()),
            )
            "input_text" -> act(s, actions.inputText(arg(0)))
            "swipe" -> act(
                s,
                actions.swipe(num(arg(0)), num(arg(1)), num(arg(2)), num(arg(3)), num(arg(4, "300")).toLong()),
            )
            "back" -> act(s, actions.global("back"))
            "home" -> act(s, actions.global("home"))
            "recents" -> act(s, actions.global("recents"))
            "notifications" -> act(s, actions.global("notifications"))
            "screenshot" -> {
                shotDir.mkdirs()
                val stamp = SimpleDateFormat("MMdd-HHmmss", Locale.US).format(Date())
                val f = File(shotDir, "script-$stamp.png")
                val ok = actions.captureScreen(f)
                note((if (ok) "📷 截图已保存 " else "⚠ 截图失败 ") + f.name)
            }
            "log" -> note("· " + arg(0))
            "wait_for" -> waitFor(s, named) { eval(it) }
            "assert_text" -> {
                val text = arg(0)
                val timeout = num(arg(1, "5000")).toLong().coerceIn(0, 60_000)
                if (!poll(timeout) { actions.findText(text) }) {
                    throw ScriptError("断言失败：界面上没有「$text」（等了 ${timeout}ms）")
                }
                note("✓ 断言通过：找到「$text」")
            }
            else -> throw ScriptError("第 ${s.line} 行：未知动作 $name")
        }
    }

    private suspend fun waitFor(s: Stmt.Call, named: Map<String, String>, eval: (String) -> String) {
        val text = named["text"]?.let(eval)
        val id = named["id"]?.let(eval)
        val desc = named["desc"]?.let(eval)
        if (text == null && id == null && desc == null) {
            throw ScriptError("第 ${s.line} 行：wait_for 至少要给 text / id / desc 之一")
        }
        val timeout = named["timeout"]?.let { num(eval(it)) }?.toLong() ?: 10_000L
        val ok = poll(timeout.coerceIn(0, 120_000)) {
            (text == null || actions.findText(text)) &&
                (id == null || actions.findId(id)) &&
                (desc == null || actions.findDesc(desc))
        }
        if (!ok) {
            throw ScriptError("等待超时：${listOfNotNull(text?.let { "text=$it" }, id?.let { "id=$it" }, desc?.let { "desc=$it" }).joinToString()} 在 ${timeout}ms 内未出现")
        }
        note("✓ 等到了目标界面")
    }

    private suspend fun poll(timeoutMs: Long, intervalMs: Long = 500, cond: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            if (cond()) return true
            if (System.currentTimeMillis() >= deadline) return false
            delay(intervalMs)
        }
    }

    private fun act(s: Stmt.Call, r: ActResult) {
        val line = "${s.name}(${s.args.joinToString()})"
        if (!r.ok) {
            note("✗ $line → ${r.msg}")
            throw ScriptError("第 ${s.line} 行 $line 失败：${r.msg}")
        }
        note("✓ $line → ${r.msg}")
    }

    private fun note(text: String) {
        sb.appendLine(text)
        onLog(text)
    }

    // ---------------- 表达式 ----------------

    private fun eval(raw: String): String {
        val t = raw.trim()
        if (t.isEmpty()) return ""
        // 带引号 → 字符串字面量（支持 $var 插值）
        if ((t.startsWith("\"") && t.endsWith("\"") && t.length >= 2) ||
            (t.startsWith("'") && t.endsWith("'") && t.length >= 2)
        ) {
            return interp(t.substring(1, t.length - 1))
        }
        // 纯变量引用
        if (t.startsWith("$")) return interp(t)
        // 数字或裸词：原样返回（裸词当字符串用，方便 click_text(确定) 这种写法）
        return interp(t)
    }

    private fun unquote(t: String): String {
        val s = t.trim()
        return if (s.length >= 2 && ((s.startsWith("\"") && s.endsWith("\"")) || (s.startsWith("'") && s.endsWith("'")))) {
            s.substring(1, s.length - 1)
        } else s
    }

    private fun interp(s: String): String {
        val re = Regex("\\$\\{([A-Za-z_][A-Za-z0-9_]*)\\}|\\$([A-Za-z_][A-Za-z0-9_]*)")
        return re.replace(s) { m ->
            val key = m.groupValues[1].ifEmpty { m.groupValues[2] }
            vars[key] ?: throw ScriptError("变量 \$$key 未定义")
        }
    }

    private fun num(expr: String): Float {
        val v = eval(expr)
        return v.toFloatOrNull() ?: throw ScriptError("需要数字，得到「$v」")
    }

    private fun evalCond(expr: String): Boolean {
        val t = expr.trim()
        // or 优先级最低
        splitTop(t, " or ").let { if (it.size > 1) return it.any { p -> evalCond(p) } }
        splitTop(t, " and ").let { if (it.size > 1) return it.all { p -> evalCond(p) } }
        if (t.startsWith("not ")) return !evalCond(t.removePrefix("not "))
        if (t == "true") return true
        if (t == "false") return false

        val m = Regex("^([A-Za-z_][A-Za-z0-9_]*)\\((.*)\\)$").find(t)
            ?: throw ScriptError("看不懂的条件：$t")
        val fn = m.groupValues[1]
        val args = ScriptParser.extractArgs("$fn(${m.groupValues[2]})", 0)
        fun a0(): String = eval(args.firstOrNull() ?: throw ScriptError("$fn 需要一个参数"))
        return when (fn) {
            "find_text" -> actions.findText(a0())
            "find_id" -> actions.findId(a0())
            "find_desc" -> actions.findDesc(a0())
            "package_is" -> actions.currentPackage().equals(a0(), ignoreCase = true)
            else -> throw ScriptError("未知条件函数：$fn（可用 find_text / find_id / find_desc / package_is）")
        }
    }

    /** 只在不在括号/引号内时按分隔符切分 */
    private fun splitTop(s: String, sep: String): List<String> {
        val out = ArrayList<String>()
        var depth = 0
        var quote: Char? = null
        var last = 0
        var i = 0
        while (i <= s.length - sep.length) {
            val c = s[i]
            when {
                quote != null -> if (c == quote) quote = null
                c == '"' || c == '\'' -> quote = c
                c == '(' -> depth++
                c == ')' -> depth--
                depth == 0 && s.startsWith(sep, i) -> {
                    out.add(s.substring(last, i).trim())
                    i += sep.length
                    last = i
                    continue
                }
            }
            i++
        }
        if (out.isEmpty()) return listOf(s)
        out.add(s.substring(last).trim())
        return out
    }

    private fun indexOfTopLevelEq(s: String): Int {
        var quote: Char? = null
        var depth = 0
        s.forEachIndexed { i, c ->
            when {
                quote != null -> if (c == quote) quote = null
                c == '"' || c == '\'' -> quote = c
                c == '(' -> depth++
                c == ')' -> depth--
                c == '=' && depth == 0 -> return i
            }
        }
        return -1
    }
}
