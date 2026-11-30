package dev.jishu.agent.ui

import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Circle
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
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
@OptIn(ExperimentalFoundationApi::class)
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

    // 多选：长按任一条目进入，点其它条目切换勾选，顶部条给全选/删除/取消
    var selecting by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var batchDeleting by remember { mutableStateOf(false) }

    // 切根时回到该根根部
    LaunchedEffect(rootIdx) {
        cur = when (rootIdx) {
            0 -> workspaceRoot
            1 -> containerRoot
            else -> appFilesRoot
        }
        filter = ""
        selecting = false
        selected = emptySet()
    }

    // 子目录里按返回先退上级，根目录才交回 App 层退页面
    BackHandler(enabled = true) {
        if (selecting) {
            selecting = false
            selected = emptySet()
            return@BackHandler
        }
        val parent = cur.parentFile
        if (parent != null && cur.path != root.path && parent.path.startsWith(root.path)) {
            cur = parent
        } else {
            onBack()
        }
    }

    // 排序：0=名称 1=时间新→旧 2=大小大→小
    var sortMode by remember { mutableStateOf(0) }

    // 当前目录条目：文件夹恒在最前，再按所选方式排；过滤命中名称；超 2000 项截断
    // 只 listFiles 一次，结果同时给列表和截断提示用
    val (entries, truncated) = remember(cur, filter, tick, sortMode) {
        val all = runCatching { cur.listFiles() }.getOrNull()?.toList() ?: emptyList()
        val f = filter.trim()
        val dirFirst = compareByDescending<File> { it.isDirectory }
        val cmp = when (sortMode) {
            1 -> dirFirst.thenByDescending { it.lastModified() }
            2 -> dirFirst.thenByDescending { it.length() }
            else -> dirFirst.thenBy { it.name.lowercase() }
        }
        val hit = all.asSequence()
            .filter { f.isBlank() || it.name.contains(f, ignoreCase = true) }
            .sortedWith(cmp)
            .toList()
        hit.take(2000) to (hit.size > 2000)
    }

    // 目录子项数：每条一次 listFiles 在 rootfs/usr 这类大目录里很贵，按路径+tick 缓存
    val dirCounts = remember(cur, tick) { HashMap<String, Int>() }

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
        /* ---------- 顶栏 ----------
         * 原来这里是「刷新」「新建文件夹」两个实心大按钮并排，占掉标题行右半边，
         * 而这两个操作都是低频（刷新还有 3 秒自动轮询兜底）。改成两个圆图标按钮：
         * 和设置页 / 角色库页的顶栏操作保持一致，标题行也能留出更多宽度给路径。
         */
        JHeader(
            title = if (selecting) "已选 ${selected.size} 项" else "文件",
            subtitle = if (selecting) "点条目切换勾选 · 长按也可" else displayPath,
            leading = {
                IconButton(onClick = {
                    if (selecting) { selecting = false; selected = emptySet() } else onBack()
                }) {
                    Icon(
                        Icons.Filled.ArrowBack,
                        contentDescription = if (selecting) "退出多选" else "返回",
                        tint = TextMain,
                    )
                }
            },
            actions = {
                if (selecting) {
                    JButton("全选", small = true, kind = JBtn.Secondary) { selected = entries.map { it.path }.toSet() }
                    Spacer(Modifier.width(8.dp))
                    JButton("删除", small = true, kind = JBtn.Danger) { batchDeleting = true }
                    Spacer(Modifier.width(8.dp))
                    JButton("取消", small = true, kind = JBtn.Ghost) { selecting = false; selected = emptySet() }
                } else {
                    JIconButton(Icons.Outlined.Refresh, "刷新") { tick++ }
                    Spacer(Modifier.width(8.dp))
                    JIconButton(Icons.Outlined.CreateNewFolder, "新建文件夹", tint = AccentDeep) {
                        creating = true; newName = ""
                    }
                }
            },
        )

        /* ---------- 筛选区 ----------
         * 原来这里是一张塞了 5 行的 JCard：三个根切换 chip、面包屑、一个大号 OutlinedTextField
         * 搜索框（自带 label「搜索」+ 上下留白，光它就占 80dp），再一行排序 chip。
         * 整块将近 280dp，把真正的文件列表挤到屏幕外面只剩 5 条。
         * 现在收成：一行根切换 + 一行面包屑 + 一行「搜索框和排序并排」，约 130dp。
         */
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            // 根切换：用 JPill 而不是 JChip —— 三选一是单选语义，pill 的选中态（实心）
            // 比 chip 的浅色底更明确，且高度足够手指点。
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf("工作区" to 0, "容器" to 1, "App" to 2).forEach { (label, idx) ->
                    JPill(label, rootIdx == idx, { rootIdx = idx }, Modifier.weight(1f))
                }
            }

            // 面包屑：从属关系用「›」而不是「/」，和路径的斜杠区分开
            Row(
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(top = 8.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    when (rootIdx) {
                        0 -> "工作区"
                        1 -> "/"
                        else -> "App"
                    },
                    color = AccentDeep,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { cur = root }
                        .padding(horizontal = 4.dp, vertical = 3.dp),
                )
                val rel = cur.path.removePrefix(root.path).trim('/')
                if (rel.isNotEmpty()) {
                    var acc = root.path
                    rel.split('/').forEach { seg ->
                        acc += "/$seg"
                        val target = File(acc)
                        Text("›", color = TextDim, fontSize = 11.5.sp, modifier = Modifier.padding(horizontal = 1.dp))
                        Text(
                            seg,
                            color = TextSub,
                            fontSize = 11.5.sp,
                            maxLines = 1,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable { cur = target }
                                .padding(horizontal = 4.dp, vertical = 3.dp),
                        )
                    }
                }
            }

            // 搜索 + 排序并排：搜索框做成紧凑胶囊（没有 label 行、没有 OutlinedTextField 的外框留白）
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = CardAlt,
                    modifier = Modifier.weight(1f),
                ) {
                    Row(
                        Modifier.padding(horizontal = 9.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.Outlined.Search,
                            contentDescription = null,
                            tint = TextDim,
                            modifier = Modifier.size(15.dp),
                        )
                        Box(Modifier.weight(1f).padding(start = 7.dp)) {
                            if (filter.isEmpty()) {
                                Text("在当前目录过滤", color = TextDim, fontSize = 12.5.sp)
                            }
                            BasicTextField(
                                value = filter,
                                onValueChange = { filter = it },
                                singleLine = true,
                                textStyle = TextStyle(fontSize = 12.5.sp, color = TextMain),
                                cursorBrush = SolidColor(Accent),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        if (filter.isNotEmpty()) {
                            Text(
                                "✕",
                                color = TextDim,
                                fontSize = 12.sp,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(4.dp))
                                    .clickable { filter = "" }
                                    .padding(horizontal = 4.dp),
                            )
                        }
                    }
                }
                Spacer(Modifier.width(8.dp))
                // 排序做成一个循环切换的小按钮，不再占一整行三个 chip：
                // 点一次换一种排法，图标+当前排法一目了然，省下的高度全给列表。
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = if (sortMode == 0) CardAlt else AccentSoft,
                ) {
                    Row(
                        Modifier
                            .clickable { sortMode = (sortMode + 1) % 3 }
                            .padding(horizontal = 10.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            when (sortMode) {
                                1 -> "时间"
                                2 -> "大小"
                                else -> "名称"
                            },
                            color = if (sortMode == 0) TextSub else AccentDeep,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        Text(" ↓", color = if (sortMode == 0) TextSub else AccentDeep, fontSize = 12.sp)
                    }
                }
            }
        }

        /* ---------- 列表 ---------- */
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // 上级目录：做成一行轻量条目，和普通文件行同构（不再是一张独立卡片，
            // 那张卡片和文件条目看起来完全一样，用户分不清哪个是真目录）。
            if (cur.path != root.path) {
                item(key = "__parent__") {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { cur.parentFile?.let { cur = it } }
                            .padding(vertical = 8.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.Filled.ArrowBack,
                            contentDescription = null,
                            tint = TextSub,
                            modifier = Modifier.size(15.dp),
                        )
                        Text(
                            "上级目录",
                            color = TextSub,
                            fontSize = 12.5.sp,
                            modifier = Modifier.padding(start = 10.dp),
                        )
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
                val picked = selected.contains(f.path)
                // 选中态用整行浅色底而不是换一张卡片：原来是 bg 参数切换，
                // 卡片圆角和间距不变但底色突变，多选时整页像在闪。
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (picked) AccentSoft else Card)
                        .combinedClickable(
                            onClick = {
                                if (selecting) {
                                    selected = if (picked) selected - f.path else selected + f.path
                                } else {
                                    when {
                                        isDir -> cur = f
                                        f.name.endsWith(".apk", true) -> runCatching { installApkFile(ctx, f) }
                                            .onFailure { notice = "无法调起安装：${it.message}" }
                                        isTextLike(f) -> preview = f
                                        else -> runCatching { openFileGeneric(ctx, f) }
                                            .onFailure { notice = "没有能打开这个文件的应用" }
                                    }
                                }
                            },
                            onLongClick = {
                                if (!selecting) selecting = true
                                selected = if (picked) selected - f.path else selected + f.path
                            },
                        )
                        .padding(horizontal = 12.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // 勾选框：用图标而不是 ☑/☐ 文字，和系统多选一致，也不受字体影响对齐
                    if (selecting) {
                        Icon(
                            if (picked) Icons.Filled.CheckCircle else Icons.Outlined.Circle,
                            contentDescription = if (picked) "已选中" else "未选中",
                            tint = if (picked) AccentDeep else TextDim,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(10.dp))
                    }
                    // 类型图标：原来是一列 emoji（📁📦🖼🎵🎬🗜📕📄），
                    // emoji 在不同 ROM 上字形与基线都不一样，混在灰黑界面里很跳。
                    // 换成同族线性图标，颜色按类型区分，文件夹统一用主色实心。
                    Box(
                        Modifier
                            .size(34.dp)
                            .clip(RoundedCornerShape(9.dp))
                            .background(if (isDir) AccentSoft else CardAlt),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            if (isDir) Icons.Outlined.Folder else fileIcon(f),
                            contentDescription = null,
                            tint = if (isDir) AccentDeep else TextSub,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Column(Modifier.weight(1f).padding(start = 11.dp)) {
                        Text(
                            f.name,
                            color = TextMain,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val meta = if (isDir) {
                            val n = dirCounts.getOrPut(f.path) {
                                runCatching { f.listFiles() }.getOrNull()?.size ?: 0
                            }
                            "$n 项"
                        } else {
                            "${fmtFileSize(f.length())} · ${fmtFileTime(f.lastModified())}"
                        }
                        Text(meta, color = TextDim, fontSize = 10.5.sp, maxLines = 1, modifier = Modifier.padding(top = 1.dp))
                    }
                    if (!selecting) {
                        Icon(
                            Icons.Filled.MoreVert,
                            contentDescription = "更多操作",
                            tint = TextDim,
                            modifier = Modifier
                                .size(20.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .clickable { menuFor = f }
                                .padding(horizontal = 2.dp),
                        )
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
            runCatching { f.readTextLimited() }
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

    /* ---------- 批量删除确认 ---------- */
    if (batchDeleting) {
        val victims = entries.filter { selected.contains(it.path) }
        AlertDialog(
            onDismissRequest = { batchDeleting = false },
            containerColor = Card,
            shape = RoundedCornerShape(20.dp),
            title = { Text("删除 ${victims.size} 项", fontSize = 15.sp) },
            text = {
                Text(
                    (
                        "以下内容将被永久删除，不可恢复：\n" +
                            victims.take(8).joinToString("\n") { "· " + it.name } +
                            (if (victims.size > 8) "\n… 等共 ${victims.size} 项" else "")
                        ),
                    color = TextSub,
                    fontSize = 13.sp,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    var okCount = 0
                    var badCount = 0
                    victims.forEach { v ->
                        val r = runCatching {
                            if (v.isDirectory) v.deleteRecursively() else v.delete()
                        }.getOrDefault(false)
                        if (r) okCount++ else badCount++
                    }
                    notice = if (badCount == 0) "已删除 $okCount 项"
                    else "删除完成：成功 $okCount 项，失败 $badCount 项（可能被容器占用）"
                    batchDeleting = false
                    selecting = false
                    selected = emptySet()
                    tick++
                }) { Text("删除", color = Danger, fontSize = 13.sp) }
            },
            dismissButton = { TextButton(onClick = { batchDeleting = false }) { Text("取消", color = TextSub, fontSize = 13.sp) } },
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

/**
 * 按扩展名给一个线性图标。
 *
 * 原来是一列 emoji（📦🖼🎵🎬🗜📕📄）。emoji 的问题有三个：
 *  - 各 ROM 字形不同，同一个 📁 在 ColorOS 和原生 Android 上完全两个样；
 *  - 彩色字形和这页的灰/青配色冲突，一排下来像贴纸；
 *  - 基线依赖字体，和右侧 13sp 文件名顶部对不齐，行看起来是歪的。
 * 换成同族 Outlined 图标后，颜色可以自己控，尺寸和文字行高也一致。
 * apk 没有现成图标，借 Archive（包/盒子的语义和安装包最接近）。
 */
private fun fileIcon(f: File): ImageVector = when (f.extension.lowercase()) {
    "apk" -> Icons.Outlined.Archive
    "png", "jpg", "jpeg", "gif", "webp", "bmp", "heic" -> Icons.Outlined.Image
    "mp3", "wav", "ogg", "m4a", "flac", "aac" -> Icons.Outlined.MusicNote
    "mp4", "mkv", "webm", "avi", "mov", "m4v" -> Icons.Outlined.Movie
    "zip", "tar", "gz", "xz", "bz2", "7z", "tgz", "rar" -> Icons.Outlined.Archive
    "pdf" -> Icons.Outlined.PictureAsPdf
    else -> Icons.Outlined.Description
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
