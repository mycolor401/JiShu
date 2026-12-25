package dev.jishu.agent.core

/**
 * 极简 JSON 点路径取值（纯函数，可 JVM 单测）。
 *
 * 为什么不用 org.json：它在 JVM 单测里是抛 Stub 的占位实现，一调用就崩；
 * 而「自定义额度接口的字段路径」是用户手填的，解析对错必须能钉进单测。
 *
 * 支持：对象键 + 数组下标，如 data.totalBalance、balance_infos.0.total_balance。
 * 只取标量（字符串/数字/布尔）；取到对象/数组/缺失/路径非法一律 null，
 * 调用方据此报「路径取不到值」，不猜不兜底。
 */
fun jsonPathValue(raw: String, path: String): String? {
    var cur = raw.trim()
    val segs = path.split('.').map { it.trim() }.filter { it.isNotEmpty() }
    if (segs.isEmpty()) return null
    for (seg in segs) {
        cur = when {
            cur.startsWith("{") -> objectValue(cur, seg) ?: return null
            cur.startsWith("[") -> arrayValue(cur, seg.toIntOrNull() ?: return null) ?: return null
            else -> return null
        }.trim()
    }
    return scalarText(cur)
}

/** 在对象顶层找 key 对应的值原文（含引号/括号），找不到 null。 */
private fun objectValue(obj: String, key: String): String? {
    var i = skipWs(obj, 1)
    while (i < obj.length && obj[i] != '}') {
        if (obj[i] != '"') return null
        val (k, next) = readString(obj, i) ?: return null
        i = skipWs(obj, next)
        if (i >= obj.length || obj[i] != ':') return null
        i = skipWs(obj, i + 1)
        if (i >= obj.length) return null
        val end = valueEnd(obj, i)
        if (k == key) return obj.substring(i, end)
        i = skipWs(obj, end)
        if (i < obj.length && obj[i] == ',') i = skipWs(obj, i + 1) else return null
    }
    return null
}

/** 数组第 index 个元素的值原文。 */
private fun arrayValue(arr: String, index: Int): String? {
    if (index < 0) return null
    var i = skipWs(arr, 1)
    var n = 0
    while (i < arr.length && arr[i] != ']') {
        val end = valueEnd(arr, i)
        if (n == index) return arr.substring(i, end)
        n++
        i = skipWs(arr, end)
        if (i < arr.length && arr[i] == ',') i = skipWs(arr, i + 1) else return null
    }
    return null
}

/** 从 start 起的完整值（对象/数组/字符串/标量）的结束下标（不含）。 */
private fun valueEnd(s: String, start: Int): Int {
    var i = start
    when (s[i]) {
        '"' -> {
            i++
            while (i < s.length) {
                when (s[i]) {
                    '\\' -> i += 2
                    '"' -> return i + 1
                    else -> i++
                }
            }
            return s.length
        }
        '{', '[' -> {
            var depth = 0
            while (i < s.length) {
                val c = s[i]
                if (c == '"') {
                    // 跳过整段字符串：括号计数不能被字符串里的 { } 干扰
                    i++
                    while (i < s.length) {
                        when (s[i]) {
                            '\\' -> i += 2
                            '"' -> { i++; break }
                            else -> i++
                        }
                    }
                    continue
                }
                if (c == '{' || c == '[') depth++
                if (c == '}' || c == ']') {
                    depth--
                    if (depth == 0) return i + 1
                }
                i++
            }
            return s.length
        }
        else -> {
            while (i < s.length && s[i] !in ",}] \t\n\r") i++
            return i
        }
    }
}

/** 读一段 JSON 字符串（含转义），返回解码值与闭引号后的下标。 */
private fun readString(s: String, start: Int): Pair<String, Int>? {
    if (start >= s.length || s[start] != '"') return null
    val sb = StringBuilder()
    var i = start + 1
    while (i < s.length) {
        val c = s[i]
        if (c == '"') return sb.toString() to (i + 1)
        if (c == '\\') {
            i++
            if (i >= s.length) return null
            when (val e = s[i]) {
                '"', '\\', '/' -> sb.append(e)
                'n' -> sb.append('\n')
                't' -> sb.append('\t')
                'r' -> sb.append('\r')
                'b' -> sb.append('\b')
                'f' -> sb.append('\u000C')
                'u' -> {
                    if (i + 4 >= s.length) return null
                    val hex = s.substring(i + 1, i + 5)
                    sb.append(hex.toIntOrNull(16)?.toChar() ?: return null)
                    i += 4
                }
                else -> return null
            }
        } else sb.append(c)
        i++
    }
    return null
}

/** 终值必须是标量：字符串解码、数字/布尔原样；对象/数组/null 返回 null。 */
private fun scalarText(v: String): String? {
    val t = v.trim()
    return when {
        t.startsWith("\"") -> readString(t, 0)?.first
        t.startsWith("{") || t.startsWith("[") || t == "null" || t.isEmpty() -> null
        else -> t.takeWhile { it !in ",}] \t\n\r" }.takeIf { it.isNotEmpty() }
    }
}

private fun skipWs(s: String, from: Int): Int {
    var i = from
    while (i < s.length && s[i] in " \t\n\r") i++
    return i
}