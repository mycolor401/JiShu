package dev.jishu.agent

import dev.jishu.agent.core.DevBucket
import dev.jishu.agent.core.FileIndex
import dev.jishu.agent.core.FileOps
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class FileOpsTest {

    private fun tmp(): File = Files.createTempDirectory("fileops").toFile()

    private fun makeZip(dst: File, entries: Map<String, String>) {
        dst.parentFile?.mkdirs()
        ZipOutputStream(dst.outputStream()).use { z ->
            for ((name, content) in entries) {
                z.putNextEntry(ZipEntry(name))
                z.write(content.toByteArray())
                z.closeEntry()
            }
        }
    }

    @Test
    fun zipListAndExtractRoundTrip() {
        val root = tmp()
        val zip = File(root, "a.zip")
        makeZip(
            zip,
            mapOf(
                "dir/x.txt" to "hello",
                "y.txt" to "world!",
                "../evil.txt" to "nope",
                "/abs.txt" to "nope",
            ),
        )
        val list = FileOps.listZip(zip)
        assertNotNull(list)
        assertEquals(4, list!!.size)
        assertTrue(list.any { it.name == "dir/x.txt" })

        val dest = File(root, "out")
        val n = FileOps.extractZip(zip, dest)
        assertEquals(2, n)
        assertEquals("hello", File(dest, "dir/x.txt").readText())
        assertEquals("world!", File(dest, "y.txt").readText())
        // zip-slip 的条目被跳过
        assertTrue(!File(root, "evil.txt").exists())
        assertTrue(!File(root, "..").absolutePath.contains("evil"))
        // 非法 zip 返回 null / -1
        val bad = File(root, "bad.zip").apply { writeText("not a zip") }
        assertNull(FileOps.listZip(bad))
        assertEquals(-1, FileOps.extractZip(bad, File(root, "out2")))
    }

    @Test
    fun gunzipWritesFileWithoutGzSuffix() {
        val root = tmp()
        val gz = File(root, "log.txt.gz")
        GZIPOutputStream(gz.outputStream()).use { it.write("data123".toByteArray()) }
        val out = FileOps.gunzip(gz)
        assertNotNull(out)
        assertEquals("log.txt", out!!.name)
        assertEquals("data123", out.readText())
        assertTrue(FileOps.isGzip(gz))
        assertTrue(FileOps.isZip(File(root, "a.zip")))
    }

    @Test
    fun deleteRecursiveCountsFreedBytes() {
        val root = tmp()
        File(root, "d/a.txt").apply { parentFile?.mkdirs(); writeText("12345") }
        File(root, "d/sub/b.txt").apply { parentFile?.mkdirs(); writeText("123") }
        val freed = FileOps.deleteRecursive(File(root, "d"))
        assertEquals(8L, freed)
        assertTrue(!File(root, "d").exists())
        assertEquals(0L, FileOps.deleteRecursive(File(root, "nope")))
    }

    @Test
    fun topMostDedupesNestedPaths() {
        assertEquals(
            listOf("rootfs/root/.gradle"),
            FileOps.topMost(listOf("rootfs/root/.gradle", "rootfs/root/.gradle/caches", "rootfs/root/.gradle/caches/x")),
        )
        assertEquals(
            listOf("a", "b"),
            FileOps.topMost(listOf("a/x", "b/y", "a", "b/")),
        )
    }

    @Test
    fun suggestionsOnlyBuildBuckets() {
        val root = tmp()
        File(root, "rootfs/root/jishu_review/app/build/out.apk").apply {
            parentFile?.mkdirs(); writeBytes(ByteArray(400))
        }
        File(root, "rootfs/root/.gradle/caches/c.jar").apply {
            parentFile?.mkdirs(); writeBytes(ByteArray(1000))
        }
        File(root, "attachments/photo.png").apply {
            parentFile?.mkdirs(); writeBytes(ByteArray(500))
        }
        val r = FileIndex.scan(root, "rootfs/root/jishu_review")
        val sugs = FileIndex.suggestions(r)
        assertEquals(2, sugs.size)
        // 按大小降序：依赖缓存 1000 > 产物 400
        assertEquals("构建依赖缓存", sugs[0].title)
        assertEquals(1000L, sugs[0].bytes)
        assertEquals("构建产物", sugs[1].title)
        assertEquals(400L, sugs[1].bytes)
        // 附件不进清理建议
        assertTrue(sugs.none { it.title.contains("运行") })
        assertTrue(sugs.none { it.units.any { u -> u.startsWith("attachments") } })
    }
}
