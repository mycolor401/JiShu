package dev.jishu.agent.core

/**
 * 数字输入解析（纯函数，无 Android 依赖，可直接 JVM 单测）。
 *
 * 为什么需要它：设置页所有数字框原来直接 `toIntOrNull()`，而用户在「上下文窗口」
 * 框里看到的提示是「当前生效：128k」，很自然会填 `128k` / `1M` / `20万`。
 * 这些串 `toIntOrNull()` 一律返回 null，代码再 `?: 0` 回落成「自动」——
 * 于是用户看到的现象是「我明明填了数字，一保存又变回自动」。
 *
 * 这个函数把「人能写出来的数量写法」都折成 Int：
 *  - 倍率后缀：k/K=千、m/M=百万、万=一万
 *  - 小数：1.5M = 1500000
 *  - 全角数字（中文输入法在数字键盘下仍可能给出 １２８）
 *  - 分隔符：空格、逗号、下划线（"128,000"、"128 000"）
 * 解析不出来返回 null，由调用方决定是回落默认值还是报错。
 */

/** 全角数字 '０'..'９' 折成半角；其余字符原样返回。 */
private fun halfWidthDigit(c: Char): Char =
    if (c in '\uFF10'..'\uFF19') ('0' + (c - '\uFF10')) else c

/**
 * 只保留「数量」里合法的字符，用于输入框实时过滤。
 *
 * 目的不是校验，而是让用户没法输入 `128kk`、`1M3` 这种一定会解析失败的串，
 * 避免「填了但存不住」再次发生。倍率后缀统一小写，万保留中文。
 */
fun sanitizeCountInput(raw: String): String = buildString {
    for (c0 in raw) {
        val c = halfWidthDigit(c0)
        when {
            c.isDigit() -> append(c)
            c == '.' -> append(c)
            c == 'k' || c == 'K' -> append('k')
            c == 'm' || c == 'M' -> append('m')
            c == '万' -> append('万')
            // 空格、逗号、下划线、千分位等一律丢掉，不当错误
            else -> Unit
        }
    }
}

/**
 * 解析「数量」字符串。
 *
 * @return 解析出的非负整数；无法解析或溢出返回 null（调用方据此决定回落策略）
 */
fun parseCount(raw: String): Int? {
    val s = sanitizeCountInput(raw)
    if (s.isEmpty()) return null

    // 后缀只认最后一个字符，且只认一个倍率；"128k" 合法，"128km" 解析失败
    val last = s.last()
    val hasSuffix = last == 'k' || last == 'm' || last == '万'
    val numPart = if (hasSuffix) s.dropLast(1) else s
    if (numPart.isEmpty()) return null
    // 倍率后面不该再有数字（sanitize 已把顺序打乱的情况挡掉一部分，这里再兜一层）
    if (numPart.any { !it.isDigit() && it != '.' }) return null
    if (numPart.count { it == '.' } > 1) return null

    val d = numPart.toDoubleOrNull() ?: return null
    val mul = when (last) {
        'k' -> 1_000.0
        'm' -> 1_000_000.0
        '万' -> 10_000.0
        else -> 1.0
    }
    val v = d * mul
    if (v < 0 || v > Int.MAX_VALUE.toDouble()) return null
    return v.toLong().toInt()
}
