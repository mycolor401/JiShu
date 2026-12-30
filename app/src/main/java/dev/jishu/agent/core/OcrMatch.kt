package dev.jishu.agent.core

/**
 * OCR 行匹配的纯逻辑（可 JVM 单测）。
 *
 * 从 [dev.jishu.agent.tools.UiOcrTool] 里拆出来：识别本身要 Android + ML Kit，
 * 但「哪些行、怎么排序、find 该落在哪一行上」是纯函数 —— 这部分错了，模型拿到的
 * 坐标就是错的（点歪），所以必须能钉进单测。
 */
data class OcrLine(val text: String, val cx: Int, val cy: Int)

/**
 * 阅读顺序排序：先自上而下，同一水平带内自左而右。
 * cy 差 ≤ 6px 视为同一行（文字高度量级），否则同一行里左右两块会被拆成两行。
 */
fun sortOcrLines(lines: List<OcrLine>): List<OcrLine> =
    lines.sortedWith(compareBy({ it.cy / 6 }, { it.cx }))

/**
 * 找 find 对应的那一行。优先级：
 *  1. 完全相同（忽略大小写）—— 取最短的（更精确的那块）；
 *  2. 包含（忽略大小写）—— 同样取最短的；
 *  3. 都不中返回 null（调用方据此说「没找到」，不编坐标）。
 */
fun bestOcrMatch(lines: List<OcrLine>, find: String): OcrLine? {
    val needle = find.trim()
    if (needle.isEmpty()) return null
    val exact = lines.filter { it.text.trim().equals(needle, ignoreCase = true) }
    val partial = lines.filter { it.text.trim().contains(needle, ignoreCase = true) }
    // 返回的行顺带把首尾空白去掉：调用方直接拿去拼提示语，不该带出原始的缩进空格
    return (exact.ifEmpty { partial })
        .minByOrNull { it.text.trim().length }
        ?.let { it.copy(text = it.text.trim()) }
}