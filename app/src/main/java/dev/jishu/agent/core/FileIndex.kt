package dev.jishu.agent.core

import java.io.File
import java.nio.file.Files as JFiles

/** 文件类型口径（分类首页的六张卡 + 其它兜底）。 */
enum class FileCategory(val label: String) {
    IMAGE("图片"), VIDEO("视频"), AUDIO("音频"),
    ARCHIVE("压缩包"), PACKAGE("安装包"), DOC("文档"), OTHER("其它");

    companion object {
        /** 按扩展名归类（不认识的归 OTHER）。 */
        fun of(fileName: String): FileCategory {
            val ext = fileName.substringAfterLast('.', "").lowercase()
            return when (ext) {
                "png", "jpg", "jpeg", "gif", "webp", "bmp", "heic", "svg" -> IMAGE
                "mp4", "mkv", "webm", "avi", "mov", "m4v", "3gp" -> VIDEO
                "mp3", "wav", "ogg", "m4a", "flac", "aac" -> AUDIO
                "zip", "tar", "gz", "xz", "bz2", "tgz", "7z", "rar" -> ARCHIVE
                "apk", "apks", "xapk" -> PACKAGE
                "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx",
                "txt", "md", "csv", "json", "xml", "yaml", "yml", "html", "htm", "log" -> DOC
                else -> OTHER
            }
        }
    }
}

/** 开发占地口径（按路径规则判，最长前缀优先）。 */
enum class DevBucket(val label: String, val hint: String) {
    BUILD_TOOLS("构建工具", "工具链本体，删了要重装"),
    BUILD_DEPS("构建依赖", "下载的缓存，删了会重下"),
    SOURCE("源代码", "项目代码与工作区"),
    BUILD_OUT("构建产物", "编译输出，可重生成"),
    RUNTIME("运行数据", "日志 / 附件 / 快照"),
    SYSTEM("系统基座", "rootfs 其余"),
}

data class TypeStat(val category: FileCategory, val count: Int, val bytes: Long)

/** 统计粒度：「单元目录」= 规则目录（如 .gradle/caches、opt/android-sdk）或桶根。 */
data class UnitStat(val rel: String, val bytes: Long, val count: Int)

data class BucketStat(
    val bucket: DevBucket,
    val count: Int,
    val bytes: Long,
    val units: List<UnitStat>,
)

data class IndexResult(
    val scannedAt: Long,
    val totalBytes: Long,
    val fileCount: Int,
    val dirCount: Int,
    val workspaceRel: String?,
    val types: List<TypeStat>,
    val buckets: List<BucketStat>,
    /** 全树文件清单（打开详情页直接用，不再二次走盘） */
    val entries: List<Hit> = emptyList(),
) {
    fun type(c: FileCategory): TypeStat = types.firstOrNull { it.category == c } ?: TypeStat(c, 0, 0)
    fun bucket(b: DevBucket): BucketStat = buckets.firstOrNull { it.bucket == b } ?: BucketStat(b, 0, 0, emptyList())
    /** 最占空间的单元目录（跨桶合并，字节数降序）。 */
    fun topUnits(n: Int = 10): List<UnitStat> =
        buckets.flatMap { it.units }.sortedByDescending { it.bytes }.take(n)
    /** 某类型的全部文件（内存里筛，新的在前）。 */
    fun entriesOf(c: FileCategory): List<Hit> =
        entries.filter { FileCategory.of(it.name) == c }.sortedByDescending { it.mtime }
    /** 某桶的全部文件（内存里筛，新的在前）。 */
    fun entriesOf(b: DevBucket): List<Hit> =
        entries.filter { FileIndex.resolve(it.rel, workspaceRel).first == b }.sortedByDescending { it.mtime }
}

/** 详情页的一行。 */
data class Hit(val rel: String, val name: String, val size: Long, val mtime: Long)

/** 清理建议：只放「删了会重生成/重下载」的桶，不含附件等用户数据。 */
data class Suggestion(
    val title: String,
    val desc: String,
    val bytes: Long,
    val count: Int,
    val units: List<String>,
)

/**
 * 机枢私有目录（ctx.filesDir）的文件索引。
 *
 * 两套口径独立统计、不互斥：同一张图片既是「图片」又计入它所在目录的桶。
 * 纯 JVM 逻辑（不碰 Android API），单测直接跑。
 *
 * 扫描规则：
 *  - 跳过 symlink（rootfs 是 link2symlink 建的，跟进去会双算/转圈）
 *  - 跳过 rootfs 里的伪文件系统（proc / sys / dev）
 *  - 桶按路径规则判定，最长前缀优先；规则外的都归 SYSTEM
 */
object FileIndex {
    const val CACHE_NAME = ".file_index.tsv"
    const val CACHE_TTL_MS = 15 * 60 * 1000L
    const val HIT_LIMIT = 2000

    private val SKIP_DIRS = setOf("rootfs/proc", "rootfs/sys", "rootfs/dev")

    /** 工作区（项目目录）里按名字归到「构建产物」的子目录 */
    private val WORKSPACE_OUT_DIRS = setOf("build", "out", "dist", ".cxx", ".gradle", ".dart_tool")

    private val RAW_RULES = listOf(
        "rootfs/opt/android-sdk" to DevBucket.BUILD_TOOLS,
        "rootfs/opt/gradle" to DevBucket.BUILD_TOOLS,
        "rootfs/opt/maven-repo" to DevBucket.BUILD_DEPS,
        "rootfs/root/flutter" to DevBucket.BUILD_TOOLS,
        "rootfs/root/go" to DevBucket.BUILD_TOOLS,
        "rootfs/root/.gradle/wrapper" to DevBucket.BUILD_TOOLS,
        "rootfs/root/.gradle/caches" to DevBucket.BUILD_DEPS,
        "rootfs/root/.gradle/jdks" to DevBucket.BUILD_DEPS,
        "rootfs/root/.gradle" to DevBucket.BUILD_DEPS,
        "rootfs/root/.pub-cache" to DevBucket.BUILD_DEPS,
        "rootfs/root/.dart-tool" to DevBucket.BUILD_DEPS,
        "rootfs/root/.kotlin" to DevBucket.BUILD_DEPS,
        "rootfs/root/.m2" to DevBucket.BUILD_DEPS,
        "rootfs/root/build-cache" to DevBucket.BUILD_OUT,
        "rootfs/root/build515" to DevBucket.BUILD_OUT,
        "rootfs/root/kobuild" to DevBucket.BUILD_OUT,
        "rootfs/root/build" to DevBucket.BUILD_OUT,
        "rootfs/root/projects" to DevBucket.SOURCE,
        "rootfs/root/jishu_review" to DevBucket.SOURCE,
        "rootfs/root/repo" to DevBucket.SOURCE,
        "rootfs/root/ref" to DevBucket.SOURCE,
        "rootfs/root/work" to DevBucket.SOURCE,
        "rootfs/usr/lib/jvm" to DevBucket.BUILD_TOOLS,
        "rootfs/usr/lib/llvm-19" to DevBucket.BUILD_TOOLS,
        "rootfs/usr/lib/python3.13" to DevBucket.BUILD_TOOLS,
        "rootfs/usr/lib/python3" to DevBucket.BUILD_TOOLS,
    )

    /** 最长前缀优先（同长保持原顺序）。 */
    private val RULES: List<Pair<String, DevBucket>> =
        RAW_RULES.sortedByDescending { it.first.length }

    fun cacheFile(root: File): File = File(root, CACHE_NAME)

    /**
     * 位置人话标签：项目名 / 附件 / 容器路径。回答「这个文件是啥、在哪」。
     */
    fun whereLabel(rel: String, workspaceRel: String? = null): String {
        val ws = workspaceRel?.trim('/')?.ifEmpty { null }
        val dir = rel.substringBeforeLast('/', "")
        if (ws != null && (dir == ws || dir.startsWith("$ws/"))) {
            val sub = dir.removePrefix(ws).trim('/')
            val name = ws.substringAfterLast('/')
            return if (sub.isEmpty()) "项目 $name" else "项目 $name/$sub"
        }
        return when {
            dir == "attachments" || dir.startsWith("attachments/") -> "附件"
            dir == "rootfs/root" || dir.startsWith("rootfs/root/") ->
                "容器 ~" + dir.removePrefix("rootfs/root")
            dir == "rootfs" -> "容器 /"
            dir.startsWith("rootfs/") -> "容器 /" + dir.removePrefix("rootfs/")
            dir.isEmpty() -> "files 根目录"
            else -> dir
        }
    }

    /**
     * 受保护原因（null = 可删）。构建工具链、项目源代码、rootfs 系统基座，
     * 以及运行时的凭证/记忆/提示词资产：文件页只给看与打开，不给删。
     */
    fun protectedReason(rel: String, workspaceRel: String? = null): String? {
        val (bucket, _) = resolve(rel, workspaceRel)
        return when (bucket) {
            DevBucket.BUILD_TOOLS -> "构建工具链，删了要重装"
            DevBucket.SOURCE -> "项目源代码"
            DevBucket.SYSTEM -> "rootfs 系统文件"
            else -> when {
                rel == "memory.json" -> "机枢长期记忆"
                rel == "github.token" -> "GitHub 令牌"
                rel.startsWith("credentials/") -> "登录凭证"
                rel.startsWith("prompts/") -> "提示词资产"
                rel.startsWith("experts/") -> "专家配置"
                rel.startsWith("characters/") -> "角色数据"
                else -> null
            }
        }
    }

    /** 清理建议：构建产物（编译输出）与构建依赖缓存（下载物）—— 删了都会重生成/重下载。 */
    fun suggestions(r: IndexResult): List<Suggestion> {
        val out = ArrayList<Suggestion>()
        val bo = r.bucket(DevBucket.BUILD_OUT)
        if (bo.bytes > 0) {
            out += Suggestion(
                "构建产物", "编译输出，删了构建会重新生成",
                bo.bytes, bo.count, bo.units.map { it.rel },
            )
        }
        val bd = r.bucket(DevBucket.BUILD_DEPS)
        if (bd.bytes > 0) {
            out += Suggestion(
                "构建依赖缓存", "删了下次构建会重新下载",
                bd.bytes, bd.count, bd.units.map { it.rel },
            )
        }
        return out.sortedByDescending { it.bytes }
    }

    /** 缓存是否过期（时间戳倒挂也算过期）。 */
    fun isExpired(at: Long, now: Long = System.currentTimeMillis()): Boolean =
        at <= 0L || at > now || now - at > CACHE_TTL_MS

    /**
     * 扫描 root 整棵树，产出两套口径的统计。IO 密集，调用方放 Dispatchers.IO。
     * @param workspaceRel 工作区（项目目录）相对 root 的路径，如 rootfs/root/JiShu
     * @param onProgress 每扫 500 个文件回调一次（已扫文件数）
     */
    fun scan(root: File, workspaceRel: String? = null, onProgress: (Int) -> Unit = {}): IndexResult {
        val catCount = HashMap<FileCategory, Int>()
        val catBytes = HashMap<FileCategory, Long>()
        val bCount = HashMap<DevBucket, Int>()
        val bBytes = HashMap<DevBucket, Long>()
        val units = HashMap<DevBucket, HashMap<String, LongArray>>()
        val entries = ArrayList<Hit>()
        var total = 0L
        var files = 0
        val dirs = walkFiles(root) { rel, f ->
            val size = f.length()
            files++
            total += size
            entries.add(Hit(rel, f.name, size, f.lastModified()))
            if (files % 500 == 0) onProgress(files)
            val cat = FileCategory.of(f.name)
            catCount[cat] = (catCount[cat] ?: 0) + 1
            catBytes[cat] = (catBytes[cat] ?: 0L) + size
            val (bucket, unit) = resolve(rel, workspaceRel)
            bCount[bucket] = (bCount[bucket] ?: 0) + 1
            bBytes[bucket] = (bBytes[bucket] ?: 0L) + size
            val acc = units.getOrPut(bucket) { HashMap() }.getOrPut(unit) { LongArray(2) }
            acc[0] += size
            acc[1] += 1
        }
        onProgress(files)
        return IndexResult(
            scannedAt = System.currentTimeMillis(),
            totalBytes = total,
            fileCount = files,
            dirCount = dirs,
            workspaceRel = workspaceRel,
            types = FileCategory.values().map { TypeStat(it, catCount[it] ?: 0, catBytes[it] ?: 0L) },
            buckets = DevBucket.values().map { b ->
                val us = (units[b] ?: emptyMap())
                    .map { (u, a) -> UnitStat(u, a[0], a[1].toInt()) }
                    .sortedByDescending { it.bytes }
                BucketStat(b, bCount[b] ?: 0, bBytes[b] ?: 0L, us)
            },
            entries = entries,
        )
    }

    /** 某类型的全部文件（新的在前，最多 [limit] 条）。 */
    fun listCategory(root: File, workspaceRel: String?, cat: FileCategory, limit: Int = HIT_LIMIT): List<Hit> {
        val out = ArrayList<Hit>()
        walkFiles(root) { rel, f ->
            if (FileCategory.of(f.name) == cat) out.add(Hit(rel, f.name, f.length(), f.lastModified()))
        }
        out.sortByDescending { it.mtime }
        return if (out.size > limit) ArrayList(out.subList(0, limit)) else out
    }

    /** 某桶的全部文件（新的在前，最多 [limit] 条）。 */
    fun listBucket(root: File, workspaceRel: String?, bucket: DevBucket, limit: Int = HIT_LIMIT): List<Hit> {
        val out = ArrayList<Hit>()
        walkFiles(root) { rel, f ->
            if (resolve(rel, workspaceRel).first == bucket) out.add(Hit(rel, f.name, f.length(), f.lastModified()))
        }
        out.sortByDescending { it.mtime }
        return if (out.size > limit) ArrayList(out.subList(0, limit)) else out
    }

    /**
     * 路径 → (桶, 单元目录)。规则顺序：
     * 1. 工作区内：node_modules → 依赖；build/out/dist/.cxx → 产物；其余 → 源代码
     * 2. 任意位置 node_modules → 依赖
     * 3. 固定规则（最长前缀优先）
     * 4. rootfs/root 下：点目录 → 依赖；散落文件 → 运行数据；其余一级目录 → 源代码
     * 5. rootfs 其余 → 系统基座
     * 6. rootfs 之外（files 根下的附件/日志/快照）→ 运行数据
     */
    internal fun resolve(rel: String, workspaceRel: String?): Pair<DevBucket, String> {
        val ws = workspaceRel?.trim('/')?.ifEmpty { null }
        if (ws != null && (rel == ws || rel.startsWith("$ws/"))) {
            val sub = rel.removePrefix(ws).trim('/')
            val parts = sub.split('/')
            val nmIdx = parts.indexOf("node_modules")
            if (nmIdx >= 0) {
                return DevBucket.BUILD_DEPS to (ws + "/" + parts.take(nmIdx + 1).joinToString("/"))
            }
            val outIdx = parts.indexOfFirst { it in WORKSPACE_OUT_DIRS }
            if (outIdx >= 0) {
                return DevBucket.BUILD_OUT to (ws + "/" + parts.take(outIdx + 1).joinToString("/"))
            }
            return DevBucket.SOURCE to ws
        }
        if (rel.contains("/node_modules/")) {
            return DevBucket.BUILD_DEPS to (rel.substringBefore("/node_modules").trimEnd('/') + "/node_modules")
        }
        for ((prefix, bucket) in RULES) {
            if (rel == prefix || rel.startsWith("$prefix/")) return bucket to prefix
        }
        if (rel.startsWith("rootfs/root/")) {
            val rest = rel.removePrefix("rootfs/root/")
            val first = rest.substringBefore('/')
            return when {
                first.startsWith(".") -> DevBucket.BUILD_DEPS to "rootfs/root/$first"
                !rest.contains('/') -> DevBucket.RUNTIME to "rootfs/root"
                else -> DevBucket.SOURCE to "rootfs/root/$first"
            }
        }
        if (rel.startsWith("rootfs/")) {
            val seg = rel.removePrefix("rootfs/").substringBefore('/')
            return DevBucket.SYSTEM to (if (seg.isEmpty()) "rootfs" else "rootfs/$seg")
        }
        if (!rel.contains('/')) return DevBucket.RUNTIME to "(根目录文件)"
        return DevBucket.RUNTIME to rel.substringBefore('/')
    }

    /** 遍历 root 下所有普通文件（跳过 symlink 与伪文件系统）；返回目录数。 */
    private fun walkFiles(root: File, onFile: (String, File) -> Unit): Int {
        val rootAbs = root.absolutePath.trimEnd('/')
        var dirs = 0
        val stack = ArrayDeque<File>()
        stack.addLast(root)
        while (stack.isNotEmpty()) {
            val dir = stack.removeLast()
            val relDir = dir.absolutePath.removePrefix(rootAbs).trimStart('/')
            if (relDir in SKIP_DIRS) continue
            dirs++
            val kids = dir.listFiles() ?: continue
            for (f in kids) {
                if (runCatching { JFiles.isSymbolicLink(f.toPath()) }.getOrDefault(false)) continue
                if (f.isDirectory) stack.addLast(f)
                else if (f.isFile) onFile(f.absolutePath.removePrefix(rootAbs).trimStart('/'), f)
            }
        }
        return dirs
    }

    /** 缓存落盘（纯文本 TSV，避免依赖 org.json —— JVM 单测里 android stub 是 not mocked）。 */
    fun saveCache(root: File, r: IndexResult): Boolean = runCatching {
        val sb = StringBuilder()
        sb.append("v2\t").append(r.scannedAt).append('\t').append(r.totalBytes)
            .append('\t').append(r.fileCount).append('\t').append(r.dirCount)
            .append('\t').append(r.workspaceRel ?: "-").append('\n')
        for (t in r.types) {
            sb.append("T\t").append(t.category.name).append('\t')
                .append(t.count).append('\t').append(t.bytes).append('\n')
        }
        for (b in r.buckets) {
            sb.append("B\t").append(b.bucket.name).append('\t')
                .append(b.count).append('\t').append(b.bytes).append('\n')
            for (u in b.units) {
                sb.append("U\t").append(b.bucket.name).append('\t')
                    .append(u.rel).append('\t').append(u.bytes).append('\t').append(u.count).append('\n')
            }
        }
        // E 行：全树文件清单（详情页直接从这里筛，不再走盘）
        for (e in r.entries) {
            sb.append("E\t").append(e.rel).append('\t')
                .append(e.size).append('\t').append(e.mtime).append('\n')
        }
        cacheFile(root).writeText(sb.toString(), Charsets.UTF_8)
        true
    }.getOrDefault(false)

    /** 读缓存；格式不认识/损坏返回 null（当作没缓存）。 */
    fun loadCache(root: File): IndexResult? = runCatching {
        val lines = cacheFile(root).readLines(Charsets.UTF_8)
        if (lines.isEmpty()) return null
        val head = lines[0].split('\t')
        if (head.size < 6 || head[0] != "v2") return null
        val types = HashMap<FileCategory, TypeStat>()
        val entries = ArrayList<Hit>()
        val bCount = HashMap<DevBucket, Int>()
        val bBytes = HashMap<DevBucket, Long>()
        val units = HashMap<DevBucket, ArrayList<UnitStat>>()
        for (i in 1 until lines.size) {
            val p = lines[i].split('\t')
            when (p.getOrNull(0)) {
                "T" -> if (p.size >= 4) {
                    val c = runCatching { FileCategory.valueOf(p[1]) }.getOrNull()
                    if (c != null) types[c] = TypeStat(c, p[2].toIntOrNull() ?: 0, p[3].toLongOrNull() ?: 0L)
                }
                "B" -> if (p.size >= 4) {
                    val b = runCatching { DevBucket.valueOf(p[1]) }.getOrNull()
                    if (b != null) {
                        bCount[b] = p[2].toIntOrNull() ?: 0
                        bBytes[b] = p[3].toLongOrNull() ?: 0L
                    }
                }
                "U" -> if (p.size >= 5) {
                    val b = runCatching { DevBucket.valueOf(p[1]) }.getOrNull()
                    if (b != null) units.getOrPut(b) { ArrayList() }
                        .add(UnitStat(p[2], p[3].toLongOrNull() ?: 0L, p[4].toIntOrNull() ?: 0))
                }
                "E" -> if (p.size >= 4) {
                    val rel = p[1]
                    entries.add(
                        Hit(
                            rel,
                            rel.substringAfterLast('/'),
                            p[2].toLongOrNull() ?: 0L,
                            p[3].toLongOrNull() ?: 0L,
                        )
                    )
                }
            }
        }
        IndexResult(
            scannedAt = head[1].toLongOrNull() ?: 0L,
            totalBytes = head[2].toLongOrNull() ?: 0L,
            fileCount = head[3].toIntOrNull() ?: 0,
            dirCount = head[4].toIntOrNull() ?: 0,
            workspaceRel = head[5].takeIf { it != "-" },
            types = FileCategory.values().map { types[it] ?: TypeStat(it, 0, 0) },
            buckets = DevBucket.values().map { b ->
                BucketStat(b, bCount[b] ?: 0, bBytes[b] ?: 0L, units[b] ?: ArrayList())
            },
            entries = entries,
        )
    }.getOrNull()
}
