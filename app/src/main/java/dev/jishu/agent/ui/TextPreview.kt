package dev.jishu.agent.ui

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream

/**
 * 只读文件开头的一段内容，用于「附件 / 文本预览」。
 *
 * 为什么不用 InputStream.readNBytes（API 33 才有）：
 * 本项目 minSdk 是 26，在 Android 8~12 上调用它会抛 NoSuchMethodError。
 * 关键点在于 NoSuchMethodError 是 Error 而不是 Exception，
 * runCatching / catch (e: Exception) 都拦不住，进程会直接崩。
 * 所以这里手写等价逻辑：分块读，读够上限就停，不把大文件整个载入内存。
 */
fun File.readTextLimited(limitBytes: Int = DEFAULT_PREVIEW_BYTES): String {
    inputStream().buffered().use { ins ->
        val (bytes, truncated) = ins.readBytesLimited(limitBytes)
        return bytes.decodeUtf8DroppingPartialTail(truncated)
    }
}

/**
 * 最多读 limitBytes 字节，读到量就立即停止。
 * 返回 (数据, 是否因为达到上限而截断)。
 */
fun InputStream.readBytesLimited(limitBytes: Int): Pair<ByteArray, Boolean> {
    require(limitBytes > 0) { "limitBytes must be > 0" }
    val out = ByteArrayOutputStream(minOf(limitBytes, 64 * 1024))
    val buf = ByteArray(8 * 1024)
    var total = 0
    while (total < limitBytes) {
        val want = minOf(buf.size, limitBytes - total)
        val n = read(buf, 0, want)
        if (n <= 0) break
        out.write(buf, 0, n)
        total += n
    }
    val data = out.toByteArray()
    // 只有「读满了上限」才可能刚好切在一个多字节字符中间
    return data to (data.size >= limitBytes)
}

/** 默认只读前 64KB：够看清开头，又不至于把超大文本整体吞进内存。 */
const val DEFAULT_PREVIEW_BYTES: Int = 64 * 1024

/**
 * UTF-8 解码。若末尾正好被截在一个多字节字符中间，
 * 先丢掉那几个不完整的字节，避免预览末尾出现一个乱码方块。
 */
private fun ByteArray.decodeUtf8DroppingPartialTail(truncated: Boolean): String {
    if (!truncated || isEmpty()) return toString(Charsets.UTF_8)
    var i = size - 1
    var steps = 0
    while (i >= 0 && steps < 4) {
        val c = this[i].toInt() and 0xFF
        if (c and 0x80 == 0) return toString(Charsets.UTF_8)          // ASCII：字符完整
        if (c and 0xC0 == 0xC0) {                                      // 首字节：算出它还需要几个后续字节
            val need = when {
                c and 0xF8 == 0xF0 -> 3                                // 4 字节字符
                c and 0xF0 == 0xE0 -> 2                                // 3 字节字符
                c and 0xE0 == 0xC0 -> 1                                // 2 字节字符
                else -> 0
            }
            val have = size - 1 - i
            return if (have >= need) toString(Charsets.UTF_8) else copyOf(i).toString(Charsets.UTF_8)
        }
        i--
        steps++
    }
    return toString(Charsets.UTF_8)
}
