package dev.jishu.agent.ui

import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import dev.jishu.agent.core.ProotEnv
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.delay

/**
 * 文件浏览器（参考 aimini 的文件页）：双根目录树 + 搜索 + 文件操作。
 *
 * 两个根：
 *  - 工作区：当前绑定项目在容器内的目录（prefs.projectDir，如 /root/JiShu）
 *  - 容器：整个 Alpine rootfs（/）
 * 二者都落在 App 私有目录下的 rootfs 里，App 进程可直读直写、无需 root。
 *
 * 能力：进入/上级/面包屑跳转、当前层名称过滤、APK 安装、文本预览、
 * 系统打开、长按重命名/删除、新建文件夹。大目录（>2000 项）截断防卡。
 */
@Composable
fun FilesScreen(app: AppState, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val prefs = app.prefs

    // 三根：0=工作区（项目目录） 1=容器（rootfs 整树） 2=App 私有 files 目录
    // 项目未绑定/目录不在时，工作区退到容器 /root（RndApp、work 等实际内容所在）
    val workspaceRoot = remember {
        val f = File(ProotEnv.ROOTFS + prefs.projectDir)
        if (f.isDirectory) f else File(ProotEnv.ROOTFS + "/root")
    }
    val workspaceLabel = remember {
        if (File(ProotEnv.ROOTFS + prefs.projectDir).isDirectory) prefs.projectDir else "/root"
    }
    val containerRoot = remember { File(ProotEnv.ROOTFS) }
    // App 私有目录 /data/user/0/<pkg>/files：附件、engine.log、crash、rootfs 都在这。
    // 以前只有 rootfs 内部两个根，用户在文件页看不到自己发过的图片和日志。
    val appFilesRoot = remember { ctx.filesDir }
    val appFilesLabel = appFilesRoot.absolutePath
    var rootIdx by remember { mutableStateOf(0) }
    val root = when (rootIdx) {
        0 -> workspaceRoot
        1 -> containerRoot
        else -> appFilesRoot
    }

    var cur by remember { mutableStateOf(root) }
    var filter by remember { mutableStateOf("") }
    var tick by remember { mutableStateOf(0) } // 增删改后 +1 强制重读目录

    // 实时性：文件可能在页面外变化——对话页发附件、终端/Agent 建文件、别的 App 写入。
    // 原来只有页面内增删改 tick++ 和手动「刷新」按钮，页面外变化必须退出重进才看到。
    // 现在：ON_RESUME 立刻刷一次；页面停留期间定期重读目录(LazyColumn 的 key 是路径，
    // 重算不闪不滚动)；ON_PAUSE 停轮询，退后台不耗电。
    // 间隔按目录规模自适应：常规目录 3s(实时性)；500 项以上的大目录(如 rootfs/usr)
    // listFiles 开销大，降频到 10s，实时性让位流畅。
    val lifecycleOwner = LocalLifecycleOwner.current
    var pageResumed by remember { mutableStateOf(true) }
    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_RESUME -> {
                    pageResumed = true
                    tick++
                }
                Lifecycle.Event.ON_PAUSE -> pageResumed = false
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    // 弹层状态
    var preview by remember { mutableStateOf<File?>(null) }
    var menuFor by remember { mutableStateOf<File?>(null) }       // 长按菜单
    var renaming by remember { mutableStateOf<File?>(null) }
    var renameText by remember { mutableStateOf("") }
    var deleting by remember { mutableStateOf<File?>(null) }
    var creating by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }
    var notice by remember { mutableStateOf("") }

    // 切根时回到该根根部
    LaunchedEffect(rootIdx) {
        cur = when (rootIdx) {
            0 -> workspaceRoot
            1 -> containerRoot
            else -> appFilesRoot
        }
        filter = ""
    }

    // 子目录里按返回先退上级，根目录才交回 App 层退页面
    BackHandler(enabled = true) {
        val parent = cur.parentFile
        if (parent != null && cur.path != root.path && parent.path.startsWith(root.path)) {
            cur = parent
        } else {
            onBack()
        }
    }

    // 当前目录条目：文件夹优先、再按名；过滤命中名称；超 2000 项截断
    val entries: List<File> = remember(cur, filter, tick) {
        val all = runCatching { cur.listFiles() }.getOrNull()?.toList() ?: emptyList()
        val f = filter.trim()
        all.asSequence()
            .filter { f.isBlank() || it.name.contains(f, ignoreCase = true) }
            .sortedWith(compareByDescending<File> { it.isDirectory }.thenBy { it.name.lowercase() })
            .take(2000)
            .toList()
    }
    val truncated = remember(cur, filter, tick) {
        (runCatching { cur.listFiles() }.getOrNull()?.size ?: 0) > 2000
    }

    // 轮询必须放在 entries 之后：间隔按目录规模自适应，要读 entries.size
    // (Kotlin 局部属性先声明后使用，放前面编译不过)。
    LaunchedEffect(pageResumed, entries.size) {
        while (pageResumed) {
            delay(if (entries.size > 500) 10_000L else 3_000L)
            tick++
        }
    }

    val displayPath = when (rootIdx) {
        0 -> prefs.projectDir + cur.path.removePrefix(workspaceRoot.path)
        1 -> cur.path.removePrefix(containerRoot.path).ifBlank { "/" }
        // App 根：直接给绝对路径，用户在系统层面确认的就是这个位置
        else -> cur.path
    }

    Column(Modifier.fillMaxSize().background(Bg)) {
        /* ---------- 顶栏（与脚本库/角色库等子页统一的 JHeader） ---------- */
        JHeader(
            title = "文件",
            subtitle = displayPath,
            leading = {
                IconButton(onClick = onBack) {
                    Icon(Icons.Filled.ArrowBack, contentDescription = "返回", tint = TextMain)
                }
            },
            actions = {
                JButton("刷新", small = true, kind = JBtn.Secondary) { tick++ }
                Spacer(Modifier.width(8.dp))
                JButton("新建文件夹", small = true, kind = JBtn.Primary) { creating = true; newName = "" }
            },
        )

        /* ---------- 列表 ---------- */
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            /* 根切换 + 面包屑 + 搜索：一张筛选卡，和其他页的筛选区一致 */
            item {
                JCard {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        JChip("工作区", if (rootIdx == 0) AccentDeep else TextSub, if (rootIdx == 0) AccentSoft else CardAlt, onClick = { rootIdx = 0 })
                        JChip("容器 Rootfs", if (rootIdx == 1) AccentDeep else TextSub, if (rootIdx == 1) AccentSoft else CardAlt, onClick = { rootIdx = 1 })
                        JChip("App 文件", if (rootIdx == 2) AccentDeep else TextSub, if (rootIdx == 2) AccentSoft else CardAlt, onClick = { rootIdx = 2 })
                    }
                    // 面包屑：容器视角路径，每一级可点
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(if (rootIdx == 0) workspaceLabel else if (rootIdx == 1) "/" else appFilesLabel, color = AccentDeep, fontSize = 11.5.sp,
                            modifier = Modifier.clickable { cur = root }.padding(vertical = 3.dp))
                        val rel = cur.path.removePrefix(root.path).trim('/')
                        if (rel.isNotEmpty()) {
                            var acc = root.path
                            rel.split('/').forEach { seg ->
                                acc += "/$seg"
                                val target = File(acc)
                                Text(" / $seg", color = TextSub, fontSize = 11.5.sp,
                                    modifier = Modifier.clickable { cur = target }.padding(vertical = 3.dp))
                            }
                        }
                    }
                    JField("搜索", filter, { filter = it }, placeholder = "按名称过滤当前目录")
                }
            }

            // 上级目录
            if (cur.path != root.path) {
                item {
                    JCard(bg = CardAlt) {
                        Row(
                            Modifier.fillMaxWidth().clickable { cur.parentFile?.let { cur = it } }.padding(2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("📂 ..", color = TextSub, fontSize = 13.sp)
                        }
                    }
                }
            }

            if (entries.isEmpty()) {
                item {
                    JCard(bg = CardAlt) {
                        JHint(
                            when {
                                filter.isNotBlank() -> "没有匹配「$filter」的项"
                                !cur.isDirectory -> "目录不存在（项目未绑定或路径已变）"
                                else -> "空目录"
                            },
                        )
                    }
                }
            }

            items(entries, key = { it.path }) { f ->
                val isDir = f.isDirectory
                JCard {
                    Row(
                        Modifier.fillMaxWidth().clickable {
                            when {
                                isDir -> cur = f
                                f.name.endsWith(".apk", true) -> runCatching { installApkFile(ctx, f) }
                                    .onFailure { notice = "无法调起安装：${it.message}" }
                                isTextLike(f) -> preview = f
                                else -> runCatching { openFileGeneric(ctx, f) }
                                    .onFailure { notice = "没有能打开这个文件的应用" }
                            }
                        }.padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(if (isDir) "📁" else fileEmoji(f), fontSize = 16.sp)
                        Column(Modifier.weight(1f).padding(start = 10.dp)) {
                            Text(f.name, color = TextMain, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            val meta = if (isDir) {
                                val n = runCatching { f.listFiles() }.getOrNull()?.size ?: 0
                                "目录 · $n 项"
                            } else {
                                "${fmtFileSize(f.length())} · ${fmtFileTime(f.lastModified())}"
                            }
                            Text(meta, color = TextDim, fontSize = 10.5.sp, maxLines = 1)
                        }
                        Text("⋯", color = TextDim, fontSize = 15.sp,
                            modifier = Modifier.clickable { menuFor = f }.padding(horizontal = 8.dp, vertical = 2.dp))
                    }
                }
            }

            if (truncated) {
                item {
                    JCard(bg = CardAlt) { JHint("目录过大，仅显示前 2000 项") }
                }
            }
            if (notice.isNotBlank()) {
                item {
                    JCard(bg = DangerSoft) { JHint(notice) }
                }
            }
        }
    }

    /* ---------- 文本预览 ---------- */
    preview?.let { f ->
        val text = remember(f) {
            runCatching { f.inputStream().buffered().use { it.readNBytes(64 * 1024).toString(Charsets.UTF_8) } }
                .getOrElse { "读取失败：${it.message}" }
        }
        AlertDialog(
            onDismissRequest = { preview = null },
            containerColor = Card,
            shape = RoundedCornerShape(20.dp),
            title = { Text(f.name, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            text = {
                Box(Modifier.heightIn(max = 420.dp)) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        Text(text, color = TextSub, fontSize = 11.sp, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
                    }
                }
            },
            confirmButton = { TextButton(onClick = { preview = null }) { Text("关闭", color = AccentDeep, fontSize = 13.sp) } },
        )
    }

    /* ---------- 长按菜单：重命名 / 删除 ---------- */
    menuFor?.let { f ->
        AlertDialog(
            onDismissRequest = { menuFor = null },
            containerColor = Card,
            shape = RoundedCornerShape(20.dp),
            title = { Text(f.name, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            text = {
                Column {
                    Text("重命名", color = AccentDeep, fontSize = 13.sp, modifier = Modifier.fillMaxWidth().clickable {
                        renaming = f; renameText = f.name; menuFor = null
                    }.padding(vertical = 12.dp))
                    JDivider()
                    Text("删除", color = Danger, fontSize = 13.sp, modifier = Modifier.fillMaxWidth().clickable {
                        deleting = f; menuFor = null
                    }.padding(vertical = 12.dp))
                    JDivider()
                    Text("取消", color = TextSub, fontSize = 13.sp, modifier = Modifier.fillMaxWidth().clickable { menuFor = null }.padding(vertical = 12.dp))
                }
            },
            confirmButton = {},
        )
    }

    /* ---------- 重命名 ---------- */
    renaming?.let { f ->
        AlertDialog(
            onDismissRequest = { renaming = null },
            containerColor = Card,
            shape = RoundedCornerShape(20.dp),
            title = { Text("重命名", fontSize = 15.sp) },
            text = { JField("新名称", renameText, { renameText = it }, placeholder = "文件或文件夹名") },
            confirmButton = {
                TextButton(onClick = {
                    val nn = renameText.trim()
                    val ok = nn.isNotEmpty() && nn != f.name && runCatching { f.renameTo(File(f.parentFile, nn)) }.getOrDefault(false)
                    notice = if (ok) "已重命名" else "重命名失败（名称占用或非法）"
                    if (ok) tick++
                    renaming = null
                }) { Text("确定", color = AccentDeep, fontSize = 13.sp) }
            },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text("取消", color = TextSub, fontSize = 13.sp) } },
        )
    }

    /* ---------- 删除确认 ---------- */
    deleting?.let { f ->
        val isDir = f.isDirectory
        AlertDialog(
            onDismissRequest = { deleting = null },
            containerColor = Card,
            shape = RoundedCornerShape(20.dp),
            title = { Text("删除${if (isDir) "文件夹" else "文件"}", fontSize = 15.sp) },
            text = { Text("「${f.name}」将被永久删除${if (isDir) "（含里面的全部内容）" else ""}，不可恢复。", color = TextSub, fontSize = 13.sp) },
            confirmButton = {
                TextButton(onClick = {
                    val ok = runCatching { if (isDir) f.deleteRecursively() else f.delete() }.getOrDefault(false)
                    notice = if (ok) "已删除" else "删除失败"
                    if (ok) tick++
                    deleting = null
                }) { Text("删除", color = Danger, fontSize = 13.sp) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("取消", color = TextSub, fontSize = 13.sp) } },
        )
    }

    /* ---------- 新建文件夹 ---------- */
    if (creating) {
        AlertDialog(
            onDismissRequest = { creating = false },
            containerColor = Card,
            shape = RoundedCornerShape(20.dp),
            title = { Text("新建文件夹", fontSize = 15.sp) },
            text = { JField("名称", newName, { newName = it }, placeholder = "在 ${cur.name.ifBlank { "/" }} 下创建") },
            confirmButton = {
                TextButton(onClick = {
                    val nn = newName.trim()
                    val ok = nn.isNotEmpty() && !nn.contains('/') && runCatching { File(cur, nn).mkdirs() }.getOrDefault(false)
                    notice = if (ok) "已创建" else "创建失败（重名或非法名称）"
                    if (ok) tick++
                    creating = false
                }) { Text("创建", color = AccentDeep, fontSize = 13.sp) }
            },
            dismissButton = { TextButton(onClick = { creating = false }) { Text("取消", color = TextSub, fontSize = 13.sp) } },
        )
    }
}

/* ---------------- 工具函数 ---------------- */

private val TEXT_EXTS = setOf(
    "txt", "md", "markdown", "json", "kt", "kts", "java", "xml", "log", "sh", "bash", "zsh",
    "py", "js", "ts", "tsx", "jsx", "html", "htm", "css", "yml", "yaml", "toml", "ini", "cfg",
    "conf", "properties", "gradle", "csv", "sql", "go", "rs", "c", "h", "cpp", "lua", "rb", "pl",
)

internal fun isTextLike(f: File): Boolean {
    if (f.length() > 2L * 1024 * 1024) return false
    val ext = f.extension.lowercase()
    return ext in TEXT_EXTS || (ext.isEmpty() && f.length() < 256 * 1024)
}

private fun fileEmoji(f: File): String = when (f.extension.lowercase()) {
    "apk" -> "📦"
    "png", "jpg", "jpeg", "gif", "webp", "bmp" -> "🖼"
    "mp3", "wav", "ogg", "m4a", "flac" -> "🎵"
    "mp4", "mkv", "webm", "avi", "mov" -> "🎬"
    "zip", "tar", "gz", "xz", "bz2", "7z", "tgz" -> "🗜"
    "pdf" -> "📕"
    else -> "📄"
}

private fun fmtFileSize(bytes: Long): String = when {
    bytes >= 1024L * 1024 * 1024 -> "%.1f GB".format(bytes / 1024.0 / 1024 / 1024)
    bytes >= 1024L * 1024 -> "%.1f MB".format(bytes / 1024.0 / 1024)
    bytes >= 1024L -> "%d KB".format(bytes / 1024)
    else -> "$bytes B"
}

private fun fmtFileTime(ms: Long): String =
    SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(ms))

/** APK 调起系统安装（与对话页文件卡片同一套 FileProvider 方案）。 */
internal fun installApkFile(ctx: Context, f: File) {
    val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".fileprovider", f)
    ctx.startActivity(
        Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    )
}

/** 其他文件交给系统应用打开。 */
internal fun openFileGeneric(ctx: Context, f: File) {
    val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".fileprovider", f)
    val mime = android.webkit.MimeTypeMap.getSingleton()
        .getMimeTypeFromExtension(f.extension.lowercase()) ?: "*/*"
    ctx.startActivity(
        Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    )
}
