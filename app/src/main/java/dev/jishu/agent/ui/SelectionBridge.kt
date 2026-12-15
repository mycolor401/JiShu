package dev.jishu.agent.ui

import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.ui.text.AnnotatedString

private const val TAG = "SelBridge"

/**
 * 从 SelectionContainer 手里读出「用户实际选中的那段文字」。
 *
 * Compose 1.8.3 的选区状态在 SelectionRegistrar 的 subselections 里，且与焦点无关；
 * 我们禁焦点保键盘，所以不能靠 SelectionManager 的 onCopyRequested 回调（它要 hasFocus），
 * 只能直接读这份状态。反射全部 runCatching，失败退回整条复制，绝不崩。
 *
 * 关键教训（1386 的 bug）：subselections 是 androidx.collection.LongObjectMap——
 * 开放寻址表，keys 数组里的元素**不**紧凑排在 [0, _size)，按 keys[i] 遍历会读错/读空。
 * 正确做法：遍历 registrar 的 selectables 列表拿 id，再用公开的 get(id) 精确取值。
 */
object SelectionBridge {

    @Volatile
    private var registrar: Any? = null

    fun attach(r: Any?) {
        registrar = r
        Log.d(TAG, "attach: ${r?.javaClass?.simpleName ?: "NULL"}")
    }

    fun detach(ifSame: Any?) {
        if (registrar === ifSame) registrar = null
    }

    fun selectedText(): String? {
        val r = registrar
        if (r == null) {
            Log.d(TAG, "selectedText: registrar NULL")
            return null
        }
        val s = runCatching { Probe.readSelected(r) }.getOrNull()
        Log.d(TAG, "selectedText: [$s]")
        return s?.takeIf { it.isNotBlank() }
    }

    fun selectAll(): Boolean {
        val r = registrar
        if (r == null) {
            Log.d(TAG, "selectAll: registrar NULL")
            return false
        }
        val ok = runCatching { Probe.selectAll(r) }.getOrDefault(false)
        Log.d(TAG, "selectAll: $ok")
        return ok
    }

    @Composable
    fun rememberRegistrar(): Any? {
        val local = Probe.localSelectionRegistrar
        if (local == null) {
            Log.d(TAG, "rememberRegistrar: local NULL")
            return null
        }
        @Suppress("UNCHECKED_CAST")
        return (local as ProvidableCompositionLocal<Any?>).current
    }
}

private object Probe {

    /** LocalSelectionRegistrar：getter 在 bytecode 里是 public static，Kotlin 侧被标 internal。 */
    val localSelectionRegistrar: Any? by lazy {
        runCatching {
            Class.forName("androidx.compose.foundation.text.selection.SelectionRegistrarKt")
                .getMethod("getLocalSelectionRegistrar").invoke(null)
        }.getOrNull()
    }

    /** 按前缀找方法：Compose 内部方法常带 $foundation_release 等后缀。 */
    private fun method(target: Any, name: String): java.lang.reflect.Method? =
        target.javaClass.methods.firstOrNull { m ->
            m.name == name || m.name.startsWith(name + "$") || m.name.startsWith(name + "-")
        }

    /** 遍历 selectables（公开列表）拿对象列表。 */
    private fun allSelectables(r: Any): List<Any> {
        val list = method(r, "getSelectables")
            ?.let { runCatching { it.invoke(r) }.getOrNull() } as? List<*>
            ?: return emptyList()
        return list.filterNotNull()
    }

    /** 遍历 selectables（公开列表）拿全部 selectableId，顺序即文档顺序。 */
    private fun allSelectableIds(r: Any): List<Long> =
        allSelectables(r).mapNotNull { s ->
            runCatching { s.javaClass.getMethod("getSelectableId").invoke(s) as Long }.getOrNull()
        }

    /** LongObjectMap.get(long)：公开方法，精确取值，绕开内部结构。 */
    private fun getFrom(map: Any?, id: Long): Any? {
        map ?: return null
        return runCatching {
            map.javaClass.getMethod("get", java.lang.Long.TYPE).invoke(map, id)
        }.getOrNull()
    }

    fun readSelected(r: Any): String? {
        val subs = method(r, "getSubselections")
            ?.let { runCatching { it.invoke(r) }.getOrNull() }
            ?: return null
        val selMap = method(r, "getSelectableMap")
            ?.let { runCatching { it.invoke(r) }.getOrNull() }
        val ids = allSelectableIds(r)
        Log.d(TAG, "readSelected: selectables=${ids.size}")

        val sb = StringBuilder()
        for (id in ids) {
            val selection = getFrom(subs, id) ?: continue
            val selectable = getFrom(selMap, id) ?: continue
            val text = textOf(selectable) ?: continue
            val range = activeRange(selection) ?: continue
            val from = range.first.coerceIn(0, text.length)
            val to = range.second.coerceIn(0, text.length)
            if (from >= to) continue
            if (sb.isNotEmpty()) sb.append('\n')
            sb.append(text.substring(from, to))
        }
        return sb.toString().ifEmpty { null }
    }

    fun selectAll(r: Any): Boolean {
        val sels = allSelectables(r)
        if (sels.isEmpty()) return false
        // selectAllInSelectable() 每次调用都会 new 一张 subselections 表并整体替换，
        // 所以绝不能逐段调 notifySelectionUpdateSelectAll（那样只剩最后一段亮，
        // 就是「全选不稳定」的根因）。改为一次性构造含全部段落的全选表，整体写入一次。
        val table = mutableMapOf<Long, Any>()
        var built = 0
        for (s in sels) {
            val id = runCatching { s.javaClass.getMethod("getSelectableId").invoke(s) as Long }.getOrNull()
                ?: continue
            val full = runCatching { s.javaClass.getMethod("getSelectAllSelection").invoke(s) }.getOrNull()
                ?: continue
            table[id] = full
            built++
        }
        if (built == 0) return false
        val map = newLongObjectMap()
        if (map == null || !putAll(map, table)) return false
        setField(r, "subselections", map)
        Log.d(TAG, "selectAll: built $built selectables, wrote once")
        return true
    }

    /** androidx.collection.mutableLongObjectMapOf()：public static，返回 MutableLongObjectMap。 */
    private fun newLongObjectMap(): Any? = runCatching {
        Class.forName("androidx.collection.LongObjectMapKt")
            .getMethod("mutableLongObjectMapOf")
            .invoke(null)
    }.getOrNull()

    /** 反射调用 MutableLongObjectMap.set(long, V) 逐项写入。 */
    private fun putAll(map: Any, entries: Map<Long, Any>): Boolean = runCatching {
        val set = map.javaClass.getMethod("set", java.lang.Long.TYPE, java.lang.Object::class.java)
        for ((id, value) in entries) set.invoke(map, id, value)
        true
    }.getOrDefault(false)

    /** 反射给 registrar 的 subselections 字段赋值（Kotlin 属性 → 私有字段 + setter）。 */
    private fun setField(target: Any, name: String, value: Any) {
        val field = runCatching { target.javaClass.getDeclaredField(name) }.getOrNull()
        if (field != null) {
            field.isAccessible = true
            field.set(target, value)
            return
        }
        // 兜底：找 setSubselections 方法
        method(target, "setSubselections")?.let { runCatching { it.invoke(target, value) } }
    }

    /** Selection → 本段内的 [start,end)；跨段返回 null（由别的 id 条目覆盖各段）。 */
    private fun activeRange(sel: Any): Pair<Int, Int>? {
        val s = anchor(sel, "getStart") ?: return null
        val e = anchor(sel, "getEnd") ?: return null
        if (s.second != e.second) return null
        return minOf(s.first, e.first) to maxOf(s.first, e.first)
    }

    private fun anchor(sel: Any, getter: String): Pair<Int, Long>? {
        val a = runCatching { sel.javaClass.getMethod(getter).invoke(sel) }.getOrNull() ?: return null
        val off = runCatching { a.javaClass.getMethod("getOffset").invoke(a) as Int }.getOrNull() ?: return null
        val id = runCatching { a.javaClass.getMethod("getSelectableId").invoke(a) as Long }.getOrNull() ?: return null
        return off to id
    }

    private fun textOf(selectable: Any): String? =
        when (val t = runCatching { selectable.javaClass.getMethod("getText").invoke(selectable) }.getOrNull()) {
            is AnnotatedString -> t.text
            is String -> t
            else -> null
        }
}
