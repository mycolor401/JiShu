package dev.jishu.agent.script

/**
 * 脚本 DSL：一套刻意做小的类 Python 语法，专门用来描述「点哪里、等多久、什么时候分支」。
 *
 * 为什么不直接用 Python/shell：
 *  - 手机上没有现成的脚本运行时（proot 里的 Python 又够不到无障碍服务）；
 *  - 模型写脚本时最容易翻车的是引号和缩进，所以语法要窄、报错要指到行；
 *  - 用户看得懂，改一行就能用。
 *
 * 语法范围：
 *   var name = "值"            # 变量（$name 引用，支持 "第 $i 条" 插值）
 *   launch("com.tencent.mm")   # 动作
 *   wait(2000)
 *   if find_text("在线"):      # 条件：find_text / find_id / find_desc / package_is
 *     click_text("在线")
 *   elif ...:
 *   else:
 *   repeat 3:                  # 固定次数
 *     swipe(500,800,500,300)
 *   while find_text("更多") max_iterations 20:
 *     click_text("更多")
 *   label loop                 # 顶层标签 + goto 跳转会重来
 *   goto loop
 *   break
 *   wait_for(text="首页", timeout=15000)
 *   assert_text("成功", timeout=5000)
 */

sealed class Stmt {
    abstract val line: Int

    data class Call(val name: String, val args: List<String>, override val line: Int) : Stmt()
    data class Assign(val varName: String, val expr: String, override val line: Int) : Stmt()
    data class If(val branches: List<Branch>, override val line: Int) : Stmt()
    data class Repeat(val timesExpr: String, val body: List<Stmt>, override val line: Int) : Stmt()
    data class WhileStmt(
        val cond: String,
        val maxIterations: Int,
        val body: List<Stmt>,
        override val line: Int,
    ) : Stmt()

    data class LabelStmt(val name: String, override val line: Int) : Stmt()
    data class GotoStmt(val name: String, override val line: Int) : Stmt()
    data class LogStmt(val text: String, override val line: Int) : Stmt()
    data class BreakStmt(override val line: Int) : Stmt()
}

data class Branch(val cond: String?, val body: List<Stmt>)

class ScriptError(message: String) : Exception(message)

/** 解析期错误：带上行号，方便模型自己改对 */
class ScriptParseError(val line: Int, msg: String) : Exception("第 $line 行：$msg")

object ScriptParser {

    private data class Line(val indent: Int, val text: String, val no: Int)

    fun parse(body: String): List<Stmt> {
        val lines = ArrayList<Line>()
        body.replace("\r\n", "\n").replace('\r', '\n').split('\n').forEachIndexed { i, raw ->
            val no = i + 1
            if (raw.isBlank()) return@forEachIndexed
            val trimmedEnd = raw.trimEnd()
            val stripped = trimmedEnd.trimStart()
            if (stripped.startsWith("#")) return@forEachIndexed
            if (trimmedEnd.contains('\t')) {
                throw ScriptParseError(no, "缩进只能用空格（这一行有 Tab）")
            }
            val indent = trimmedEnd.length - stripped.length
            lines.add(Line(indent, stripped, no))
        }
        if (lines.isEmpty()) throw ScriptParseError(1, "脚本是空的")
        val (stmts, next) = parseBlock(lines, 0, lines[0].indent)
        if (next < lines.size) {
            throw ScriptParseError(lines[next].no, "缩进不一致：这一行的缩进对不上任何上层语句")
        }
        validateLabels(stmts)
        return stmts
    }

    private fun parseBlock(lines: List<Line>, start: Int, indent: Int): Pair<List<Stmt>, Int> {
        val out = ArrayList<Stmt>()
        var i = start
        while (i < lines.size) {
            val ln = lines[i]
            if (ln.indent < indent) break
            if (ln.indent > indent) {
                throw ScriptParseError(ln.no, "缩进比上一条语句更深，但上一条不是需要子块的语句")
            }
            val t = ln.text
            when {
                t.startsWith("if ") || t == "if" -> {
                    val (stmt, ni) = parseIf(lines, i, indent)
                    out.add(stmt)
                    i = ni
                }
                t.startsWith("repeat ") -> {
                    val times = t.removePrefix("repeat ").removeSuffix(":").trim()
                    if (!t.endsWith(":")) throw ScriptParseError(ln.no, "repeat 后面要加冒号，例如 repeat 3:")
                    val (bodyStmts, ni) = parseChild(lines, i + 1, indent, ln.no, "repeat")
                    out.add(Stmt.Repeat(times, bodyStmts, ln.no))
                    i = ni
                }
                t.startsWith("while ") -> {
                    if (!t.endsWith(":")) throw ScriptParseError(ln.no, "while 后面要加冒号，例如 while find_text(\"更多\"):")
                    var head = t.removePrefix("while ").removeSuffix(":").trim()
                    var maxIter = 20
                    val mIdx = head.indexOf(" max_iterations ")
                    if (mIdx >= 0) {
                        val numStr = head.substring(mIdx + " max_iterations ".length).trim()
                        maxIter = numStr.toIntOrNull()
                            ?: throw ScriptParseError(ln.no, "max_iterations 后面要写整数")
                        head = head.substring(0, mIdx).trim()
                    }
                    val (bodyStmts, ni) = parseChild(lines, i + 1, indent, ln.no, "while")
                    out.add(Stmt.WhileStmt(head, maxIter.coerceIn(1, 500), bodyStmts, ln.no))
                    i = ni
                }
                t.startsWith("label ") -> {
                    out.add(Stmt.LabelStmt(t.removePrefix("label ").trim(), ln.no))
                    i++
                }
                t.startsWith("goto ") -> {
                    out.add(Stmt.GotoStmt(t.removePrefix("goto ").trim(), ln.no))
                    i++
                }
                t == "break" -> {
                    out.add(Stmt.BreakStmt(ln.no))
                    i++
                }
                t.startsWith("log(") -> {
                    out.add(Stmt.LogStmt(extractArgs(t, ln.no).firstOrNull() ?: "", ln.no))
                    i++
                }
                t.startsWith("var ") -> {
                    val rest = t.removePrefix("var ").trim()
                    val eq = rest.indexOf('=')
                    if (eq <= 0) throw ScriptParseError(ln.no, "变量赋值要写成 var 名字 = 值")
                    val name = rest.substring(0, eq).trim()
                    if (!name.matches(Regex("[A-Za-z_][A-Za-z0-9_]*"))) {
                        throw ScriptParseError(ln.no, "变量名只能包含字母/数字/下划线，且不能以数字开头")
                    }
                    out.add(Stmt.Assign(name, rest.substring(eq + 1).trim(), ln.no))
                    i++
                }
                else -> {
                    if (!t.contains('(') || !t.endsWith(")")) {
                        throw ScriptParseError(ln.no, "看不懂这一行：$t")
                    }
                    val fname = t.substringBefore('(').trim()
                    if (!fname.matches(Regex("[A-Za-z_][A-Za-z0-9_]*"))) {
                        throw ScriptParseError(ln.no, "函数名不合法：$fname")
                    }
                    out.add(Stmt.Call(fname, extractArgs(t, ln.no), ln.no))
                    i++
                }
            }
        }
        return out to i
    }

    private fun parseChild(
        lines: List<Line>,
        next: Int,
        indent: Int,
        lineNo: Int,
        what: String,
    ): Pair<List<Stmt>, Int> {
        if (next >= lines.size || lines[next].indent <= indent) {
            throw ScriptParseError(lineNo, "$what 需要缩进的子语句")
        }
        return parseBlock(lines, next, lines[next].indent)
    }

    private fun parseIf(lines: List<Line>, start: Int, indent: Int): Pair<Stmt, Int> {
        val branches = ArrayList<Branch>()
        var i = start
        val first = lines[i]
        val cond0 = first.text.removePrefix("if").removeSuffix(":").trim()
        if (!first.text.endsWith(":")) throw ScriptParseError(first.no, "if 后面要加冒号")
        if (cond0.isBlank()) throw ScriptParseError(first.no, "if 后面要写条件")
        val (b0, ni0) = parseChild(lines, i + 1, indent, first.no, "if")
        branches.add(Branch(cond0, b0))
        i = ni0
        while (i < lines.size && lines[i].indent == indent) {
            val t = lines[i].text
            when {
                t.startsWith("elif ") -> {
                    val c = t.removePrefix("elif").removeSuffix(":").trim()
                    if (!t.endsWith(":")) throw ScriptParseError(lines[i].no, "elif 后面要加冒号")
                    val (b, ni) = parseChild(lines, i + 1, indent, lines[i].no, "elif")
                    branches.add(Branch(c, b))
                    i = ni
                }
                t == "else:" || t.startsWith("else") && t.removePrefix("else").trim() == ":" -> {
                    val (b, ni) = parseChild(lines, i + 1, indent, lines[i].no, "else")
                    branches.add(Branch(null, b))
                    i = ni
                    break
                }
                else -> break
            }
        }
        return Stmt.If(branches, first.no) to i
    }

    /** 顶层 goto 只能跳顶层 label：跨块跳会让缩进语义彻底混乱 */
    private fun validateLabels(stmts: List<Stmt>) {
        val labels = HashSet<String>()
        stmts.forEach { if (it is Stmt.LabelStmt) labels.add(it.name) }
        fun scan(list: List<Stmt>) {
            list.forEach { s ->
                when (s) {
                    is Stmt.GotoStmt -> if (s.name !in labels) {
                        throw ScriptParseError(s.line, "goto 找不到顶层标签「${s.name}」")
                    }
                    is Stmt.If -> s.branches.forEach { scan(it.body) }
                    is Stmt.Repeat -> scan(s.body)
                    is Stmt.WhileStmt -> scan(s.body)
                    else -> {}
                }
            }
        }
        scan(stmts)
        stmts.forEachIndexed { idx, s -> if (s is Stmt.LabelStmt) {
            stmts.drop(idx + 1).forEach { r -> if (r is Stmt.LabelStmt && r.name == s.name) {
                throw ScriptParseError(r.line, "标签「${r.name}」重复定义")
            } }
        } }
    }

    /** 拆参数：逗号分隔，但要跳过引号内的逗号 */
    fun extractArgs(lineText: String, lineNo: Int): List<String> {
        val open = lineText.indexOf('(')
        if (open < 0 || !lineText.endsWith(")")) throw ScriptParseError(lineNo, "函数调用要写成 名字(参数)")
        val inner = lineText.substring(open + 1, lineText.length - 1).trim()
        if (inner.isEmpty()) return emptyList()
        val out = ArrayList<String>()
        val sb = StringBuilder()
        var quote: Char? = null
        for (c in inner) {
            when {
                quote != null -> {
                    sb.append(c)
                    if (c == quote) quote = null
                }
                c == '"' || c == '\'' -> { quote = c; sb.append(c) }
                c == ',' -> { out.add(sb.toString().trim()); sb.setLength(0) }
                else -> sb.append(c)
            }
        }
        if (quote != null) throw ScriptParseError(lineNo, "字符串没有闭合的引号")
        val last = sb.toString().trim()
        if (last.isNotEmpty()) out.add(last)
        return out
    }
}
