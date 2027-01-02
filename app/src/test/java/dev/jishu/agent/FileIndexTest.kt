package dev.jishu.agent

import dev.jishu.agent.core.DevBucket
import dev.jishu.agent.core.FileCategory
import dev.jishu.agent.core.FileIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class FileIndexTest {

    private fun tmp(): File = Files.createTempDirectory("fileindex").toFile()

    private fun put(root: File, rel: String, size: Int, mtime: Long? = null): File {
        val f = File(root, rel)
        f.parentFile?.mkdirs()
        f.writeBytes(ByteArray(size))
        if (mtime != null) f.setLastModified(mtime)
        return f
    }

    @Test
    fun categoryByExtension() {
        assertEquals(FileCategory.IMAGE, FileCategory.of("a.PNG"))
        assertEquals(FileCategory.IMAGE, FileCategory.of("b.webp"))
        assertEquals(FileCategory.VIDEO, FileCategory.of("v.mp4"))
        assertEquals(FileCategory.AUDIO, FileCategory.of("m.flac"))
        assertEquals(FileCategory.ARCHIVE, FileCategory.of("x.tar.gz"))
        assertEquals(FileCategory.PACKAGE, FileCategory.of("app.apk"))
        assertEquals(FileCategory.DOC, FileCategory.of("readme.md"))
        assertEquals(FileCategory.OTHER, FileCategory.of("noext"))
        assertEquals(FileCategory.OTHER, FileCategory.of("data.bin"))
    }

    @Test
    fun resolveBuckets() {
        // 工作区：build/out/.cxx → 产物；node_modules → 依赖；其余 → 源代码
        assertEquals(
            DevBucket.BUILD_OUT,
            FileIndex.resolve("rootfs/root/JiShu/app/build/x.class", "rootfs/root/JiShu").first,
        )
        assertEquals(
            DevBucket.BUILD_DEPS,
            FileIndex.resolve("rootfs/root/JiShu/app/node_modules/a/index.js", "rootfs/root/JiShu").first,
        )
        assertEquals(
            DevBucket.SOURCE,
            FileIndex.resolve("rootfs/root/JiShu/app/src/Main.kt", "rootfs/root/JiShu").first,
        )
        // 规则最长前缀
        assertEquals(
            DevBucket.BUILD_DEPS,
            FileIndex.resolve("rootfs/root/.gradle/caches/modules/a.jar", null).first,
        )
        assertEquals(
            DevBucket.BUILD_TOOLS,
            FileIndex.resolve("rootfs/root/.gradle/wrapper/dists/g.zip", null).first,
        )
        assertEquals(
            DevBucket.BUILD_TOOLS,
            FileIndex.resolve("rootfs/opt/android-sdk/platforms/android.jar", null).first,
        )
        assertEquals(
            DevBucket.SOURCE,
            FileIndex.resolve("rootfs/root/jishu_review/app/Main.kt", null).first,
        )
        // rootfs/root 下：点目录 → 依赖；散文件 → 运行数据；一级目录 → 源代码
        assertEquals(DevBucket.BUILD_DEPS, FileIndex.resolve("rootfs/root/.cache/x", null).first)
        assertEquals(DevBucket.RUNTIME, FileIndex.resolve("rootfs/root/bridge.log", null).first)
        assertEquals(DevBucket.SOURCE, FileIndex.resolve("rootfs/root/campro/x.c", null).first)
        // rootfs 其余 → 系统基座；rootfs 之外 → 运行数据
        assertEquals(DevBucket.SYSTEM, FileIndex.resolve("rootfs/usr/bin/sh", null).first)
        val (rb, ru) = FileIndex.resolve("attachments/a.png", null)
        assertEquals(DevBucket.RUNTIME, rb)
        assertEquals("attachments", ru)
        assertEquals(DevBucket.RUNTIME, FileIndex.resolve("memory.json", null).first)
    }

    @Test
    fun scanAggregatesSkipsSymlinkAndPseudoDirs() {
        val root = tmp()
        put(root, "rootfs/root/jishu_review/app/A.kt", 100)
        put(root, "rootfs/root/jishu_review/app/B.kt", 50)
        put(root, "rootfs/root/jishu_review/app/build/out.apk", 400)
        put(root, "rootfs/root/.gradle/caches/c.jar", 1000)
        put(root, "rootfs/root/pic.png", 30)
        put(root, "attachments/photo.jpg", 200)
        put(root, "rootfs/proc/1/status", 10) // 伪文件系统：跳过
        runCatching {
            Files.createSymbolicLink(
                File(root, "attachments/link").toPath(),
                File(root, "rootfs/root/jishu_review").toPath(),
            )
        }
        val r = FileIndex.scan(root, "rootfs/root/jishu_review")

        assertEquals(6, r.fileCount) // proc 与 symlink 都不算
        assertEquals(1780L, r.totalBytes)
        assertTrue(r.dirCount > 0)

        assertEquals(2, r.type(FileCategory.IMAGE).count)
        assertEquals(230L, r.type(FileCategory.IMAGE).bytes)
        assertEquals(1, r.type(FileCategory.PACKAGE).count)
        assertEquals(400L, r.type(FileCategory.PACKAGE).bytes)
        assertEquals(3, r.type(FileCategory.OTHER).count)
        assertEquals(1150L, r.type(FileCategory.OTHER).bytes)

        assertEquals(150L, r.bucket(DevBucket.SOURCE).bytes)
        assertEquals(400L, r.bucket(DevBucket.BUILD_OUT).bytes)
        assertEquals(1000L, r.bucket(DevBucket.BUILD_DEPS).bytes)
        assertEquals(230L, r.bucket(DevBucket.RUNTIME).bytes)
        assertEquals(0L, r.bucket(DevBucket.SYSTEM).bytes)
        assertEquals(
            150L + 400L + 1000L + 230L,
            r.buckets.sumOf { it.bytes },
        )

        val top = r.topUnits(3)
        assertEquals("rootfs/root/.gradle/caches", top[0].rel)
        assertEquals(1000L, top[0].bytes)
        assertEquals("rootfs/root/jishu_review/app/build", top[1].rel)
        assertEquals(400L, top[1].bytes)
        assertEquals("attachments", top[2].rel)
    }

    @Test
    fun protectedReason_blocksToolsSourceSystemAndSecrets() {
        // 构建工具 / 项目源代码 / 系统基座：受保护，不可删
        assertNotNull(FileIndex.protectedReason("rootfs/opt/android-sdk/x.sh", null))
        assertNotNull(FileIndex.protectedReason("rootfs/root/flutter/bin/dart", null))
        assertNotNull(FileIndex.protectedReason("rootfs/root/jishu_review/app/Main.kt", null))
        assertNotNull(FileIndex.protectedReason("rootfs/usr/bin/sh", null))
        assertNotNull(FileIndex.protectedReason("rootfs/root/JiShu/lib/a.dart", "rootfs/root/JiShu"))
        // 运行数据里的凭证 / 记忆 / 提示词资产
        assertNotNull(FileIndex.protectedReason("memory.json", null))
        assertNotNull(FileIndex.protectedReason("github.token", null))
        assertNotNull(FileIndex.protectedReason("credentials/x.json", null))
        assertNotNull(FileIndex.protectedReason("prompts/a.md", null))
        // 可删：构建依赖缓存 / 构建产物 / 附件 / 普通文档
        assertNull(FileIndex.protectedReason("rootfs/root/.gradle/caches/a.jar", null))
        assertNull(FileIndex.protectedReason("rootfs/root/jishu_review/app/build/out.apk", "rootfs/root/jishu_review"))
        assertNull(FileIndex.protectedReason("attachments/photo.png", null))
        assertNull(FileIndex.protectedReason("attachments/notes.md", null))
    }

    @Test
    fun whereLabel_saysWhereTheFileIs() {
        assertEquals("附件", FileIndex.whereLabel("attachments/a.png", null))
        assertEquals("容器 ~/jishu_review", FileIndex.whereLabel("rootfs/root/jishu_review/x.kt", null))
        assertEquals("项目 JiShu/app/src", FileIndex.whereLabel("rootfs/root/JiShu/app/src/Main.kt", "rootfs/root/JiShu"))
        assertEquals("项目 JiShu", FileIndex.whereLabel("rootfs/root/JiShu/a.txt", "rootfs/root/JiShu"))
        assertEquals("容器 /usr/bin", FileIndex.whereLabel("rootfs/usr/bin/sh", null))
        assertEquals("容器 /", FileIndex.whereLabel("rootfs/x", null))
        assertEquals("files 根目录", FileIndex.whereLabel("memory.json", null))
    }

    @Test
    fun entriesOf_usesInMemoryList() {
        val root = tmp()
        put(root, "attachments/b.png", 20, 9_000L)
        put(root, "attachments/a.png", 10, 1_000L)
        put(root, "rootfs/root/jishu_review/app/A.kt", 50)
        put(root, "rootfs/root/.gradle/caches/c.jar", 100)
        val r = FileIndex.scan(root, "rootfs/root/jishu_review")
        assertEquals(4, r.entries.size)
        // 图片新的在前
        assertEquals(listOf("b.png", "a.png"), r.entriesOf(FileCategory.IMAGE).map { it.name })
        // 桶清单直接从 entries 出，和走盘的 listBucket 一致
        assertEquals(
            FileIndex.listBucket(root, "rootfs/root/jishu_review", DevBucket.RUNTIME).map { it.rel }.toSet(),
            r.entriesOf(DevBucket.RUNTIME).map { it.rel }.toSet(),
        )
        assertEquals(1, r.entriesOf(DevBucket.BUILD_DEPS).size)
        assertEquals("A.kt", r.entriesOf(DevBucket.SOURCE).first().name)
    }

    @Test
    fun listCategoryAndBucket_filterSortLimit() {
        val root = tmp()
        put(root, "attachments/old.png", 10, 1_000L)
        put(root, "attachments/new.png", 20, 9_000L)
        put(root, "attachments/a.txt", 5, 5_000L)
        val img = FileIndex.listCategory(root, null, FileCategory.IMAGE)
        assertEquals(listOf("new.png", "old.png"), img.map { it.name })
        val bucket = FileIndex.listBucket(root, null, DevBucket.RUNTIME)
        assertEquals(3, bucket.size)
        assertEquals("new.png", bucket[0].name)
        assertEquals(1, FileIndex.listCategory(root, null, FileCategory.IMAGE, 1).size)
        assertEquals(0, FileIndex.listCategory(root, null, FileCategory.VIDEO).size)
    }

    @Test
    fun cacheRoundTripAndExpiry() {
        val root = tmp()
        put(root, "rootfs/root/flutter/a.dart", 300)
        put(root, "attachments/b.png", 100)
        val r = FileIndex.scan(root, "rootfs/root/JiShu")
        assertTrue(FileIndex.saveCache(root, r))
        val c = FileIndex.loadCache(root)
        assertNotNull(c)
        c!!
        assertEquals(r.totalBytes, c.totalBytes)
        assertEquals(r.fileCount, c.fileCount)
        assertEquals(r.dirCount, c.dirCount)
        assertEquals(r.workspaceRel, c.workspaceRel)
        assertEquals(r.types, c.types)
        assertEquals(r.buckets, c.buckets)
        assertEquals(r.entries, c.entries) // 清单也落盘：详情页免走盘
        assertTrue(c.scannedAt > 0L)

        // 未过期
        assertFalse(FileIndex.isExpired(c.scannedAt))
        // 过期 / 倒挂
        val now = System.currentTimeMillis()
        assertTrue(FileIndex.isExpired(now - FileIndex.CACHE_TTL_MS - 1, now))
        assertTrue(FileIndex.isExpired(now + 60_000, now))
        // 没有缓存文件 → null
        assertNull(FileIndex.loadCache(tmp()))
    }
}
