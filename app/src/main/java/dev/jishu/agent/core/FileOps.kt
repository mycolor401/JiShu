package dev.jishu.agent.core

import java.io.File
import java.util.zip.GZIPInputStream
import java.util.zip.ZipFile

/**
 * 文件杂项操作：zip 列表/解压、gz 单文件解压、递归删除、路径去重。
 * 纯 JVM 逻辑，单测直接跑。
 */
object FileOps {

    data class ZipEntryInfo(val name: String, val size: Long, val isDir: Boolean)

    fun isZip(f: File): Boolean = f.extension.equals("zip", ignoreCase = true)

    fun isGzip(f: File): Boolean = f.extension.equals("gz", ignoreCase = true)

    /** 列出 zip 条目（最多 [limit] 条）；不是合法 zip 返回 null。 */
    fun listZip(f: File, limit: Int = 200): List<ZipEntryInfo>? = runCatching {
        ZipFile(f).use { z ->
            val out = ArrayList<ZipEntryInfo>()
            val it = z.entries()
            while (it.hasMoreElements() && out.size < limit) {
                val e = it.nextElement()
                out.add(ZipEntryInfo(e.name, if (e.isDirectory) 0L else e.size, e.isDirectory))
            }
            out
        }
    }.getOrNull()

    /**
     * 解压 zip 到 destDir，返回成功写出的文件数；打不开返回 -1。
     * 条目路径做 zip-slip 校验：绝对路径、带 `..` 的、解析后跑出 destDir 的一律跳过。
     */
    fun extractZip(zip: File, destDir: File, maxFiles: Int = 20000): Int = runCatching {
        val destAbs = destDir.canonicalPath
        destDir.mkdirs()
        var n = 0
        ZipFile(zip).use { z ->
            val it = z.entries()
            while (it.hasMoreElements() && n < maxFiles) {
                val e = it.nextElement()
                val name = e.name
                if (name.startsWith("/") || name.contains("..")) continue
                val target = File(destDir, name)
                val tAbs = target.canonicalPath
                if (tAbs != destAbs && !tAbs.startsWith(destAbs + File.separator)) continue
                if (e.isDirectory) {
                    target.mkdirs()
                    continue
                }
                target.parentFile?.mkdirs()
                z.getInputStream(e).use { ins ->
                    target.outputStream().use { outs -> ins.copyTo(outs) }
                }
                n++
            }
        }
        n
    }.getOrDefault(-1)

    /** 单文件 gunzip：默认去掉 .gz 后缀写到同目录；返回输出文件或 null。 */
    fun gunzip(gz: File, out: File? = null): File? = runCatching {
        val dst = out ?: File(gz.parentFile, gz.name.removeSuffix(".gz"))
        if (dst == gz) return null
        GZIPInputStream(gz.inputStream()).use { ins ->
            dst.outputStream().use { outs -> ins.copyTo(outs) }
        }
        dst
    }.getOrNull()

    /** 递归删除，返回释放的字节数（删不掉的也算不到）。 */
    fun deleteRecursive(f: File): Long {
        if (!f.exists()) return 0L
        var freed = 0L
        if (f.isDirectory) {
            f.listFiles()?.forEach { freed += deleteRecursive(it) }
            f.delete()
        } else {
            freed = f.length()
            f.delete()
        }
        return freed
    }

    /** 剔除被其它路径包含的项（删父目录就够，避免重复删/计算）。 */
    fun topMost(paths: List<String>): List<String> {
        val sorted = paths.filter { it.isNotBlank() }.distinct().sortedBy { it.length }
        val out = ArrayList<String>()
        for (p in sorted) {
            val pn = p.trimEnd('/')
            if (out.none { pn == it || pn.startsWith("$it/") }) out.add(pn)
        }
        return out
    }
}
