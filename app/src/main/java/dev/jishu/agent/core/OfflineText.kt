package dev.jishu.agent.core

/**
 * 离线语音识别结果整理（纯逻辑，可 JVM 单测）。
 *
 * Vosk 中文小模型的 result JSON 里词与词之间用空格分隔（如「今天 天气 不错」），
 * 直接填入输入框会多出空格；这里只去掉两个中文字符之间的空白，
 * 英文单词/中英混排的空格保留，统一折叠空白并 trim。
 */
object OfflineText {
    private val CJK_SPACE = Regex("(?<=[\u3400-\u4DBF\u4E00-\u9FFF\uF900-\uFAFF])\\s+(?=[\u3400-\u4DBF\u4E00-\u9FFF\uF900-\uFAFF])")
    private val WS = Regex("\\s+")

    fun clean(raw: String): String {
        if (raw.isBlank()) return ""
        return raw.replace(WS, " ").replace(CJK_SPACE, "").trim()
    }

    /** 拼接多个分段结果：段间先补空格再 clean，中文段之间自动去掉空格，英文段之间保留一个空格。 */
    fun join(segments: List<String>): String {
        val parts = segments.map { clean(it) }.filter { it.isNotEmpty() }
        if (parts.isEmpty()) return ""
        return clean(parts.joinToString(" "))
    }
}
