package dev.jishu.agent.ui

import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image as FImage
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
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import dev.jishu.agent.core.DevBucket
import dev.jishu.agent.core.FileCategory
import dev.jishu.agent.core.Hit
import dev.jishu.agent.core.IndexResult
import dev.jishu.agent.core.FileIndex
import dev.jishu.agent.core.FileOps
import dev.jishu.agent.core.ProotEnv
import dev.jishu.agent.core.Suggestion
import dev.jishu.agent.core.UnitStat
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * 文件页：分类首页（存储占用 / 文件类型 / 开发占地 / 清理建议）+ 目录树子页。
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
    // 分类页是唯一主页；目录树浏览只是子页（从「浏览目录树」/「最占空间」/「清理」进）
    var browsePath by remember { mutableStateOf<String?>(null) }
    val path = browsePath
    if (path != null) {
        FilesBrowseScreen(app, onBack = { browsePath = null }, initialPath = path)
    } else {
        FilesCategoryScreen(app, onBack = onBack) { p -> browsePath = p }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FilesBrowseScreen(
    app: AppState,
    onBack: () -> Unit,
    initialPath: String? = null,
) {
    val ctx = LocalContext.current
    val prefs = app.prefs
    val wsRelB = remember {
        val p = prefs.projectDir.trimEnd('/')
        if (File(ProotEnv.ROOTFS + p).isDirectory) "rootfs$p" else "rootfs/root"
    }
    fun relOf(f: File): String =
        f.absolutePath.removePrefix(ctx.filesDir.absolutePath).trimStart('/')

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
    // initialPath != null：从分类页跳进来，落到 App 根下的该路径（目录或文件的父目录）
    var rootIdx by remember { mutableStateOf(if (initialPath != null) 2 else 0) }
    val root = when (rootIdx) {
        0 -> workspaceRoot
        1 -> containerRoot
        else -> appFilesRoot
    }

    var cur by remember {
        mutableStateOf(
            initialPath?.let { p ->
                val f0 = File(p)
                if (f0.isDirectory) f0 else f0.parentFile ?: appFilesRoot
            } ?: root
        )
    }
    var filter by remember { mutableStateOf("") }
    // 搜索框默认收起：顶栏刷新旁边的搜索小图标点一下才展开，省掉常驻的一整行
    var searchOpen by remember { mutableStateOf(false) }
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
    // 文本预览可切编辑；zip/gz 解压弹层；新建菜单（新建文件夹 / 从系统导入）
    var previewEditing by remember { mutableStateOf(false) }
    var previewEditText by remember { mutableStateOf("") }
    var zipFor by remember { mutableStateOf<File?>(null) }
    var createMenu by remember { mutableStateOf(false) }
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            runCatching {
                val name = queryDisplayName(ctx, uri) ?: ("import_" + System.currentTimeMillis())
                val dst = File(cur, name)
                ctx.contentResolver.openInputStream(uri)!!.use { ins ->
                    dst.outputStream().use { outs -> ins.copyTo(outs) }
                }
                notice = "已导入 $name"
                tick++
            }.onFailure { notice = "导入失败：${it.message}" }
        }
    }

    // 多选：长按任一条目进入，点其它条目切换勾选，顶部条给全选/删除/取消
    var selecting by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var batchDeleting by remember { mutableStateOf(false) }

    // 切根时回到该根根部；首次组合不重置（initialPath 跳转要保留落点）
    var rootInit by remember { mutableStateOf(false) }
    LaunchedEffect(rootIdx) {
        if (!rootInit) {
            rootInit = true
            return@LaunchedEffect
        }
        cur = when (rootIdx) {
            0 -> workspaceRoot
            1 -> containerRoot
            else -> appFilesRoot
        }
        filter = ""
        searchOpen = false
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
    // 隐藏文件：默认隐藏 . 开头的（rootfs 里 .gradle/.pub-cache 这类太多，干扰阅读）
    var showHidden by remember { mutableStateOf(false) }

    // 当前目录条目：文件夹恒在最前，再按所选方式排；过滤命中名称；超 2000 项截断
    // 只 listFiles 一次，结果同时给列表和截断提示用
    val (entries, truncated) = remember(cur, filter, tick, sortMode, showHidden) {
        val all = runCatching { cur.listFiles() }.getOrNull()?.toList() ?: emptyList()
        val f = filter.trim()
        val dirFirst = compareByDescending<File> { it.isDirectory }
        val cmp = when (sortMode) {
            1 -> dirFirst.thenByDescending { it.lastModified() }
            2 -> dirFirst.thenByDescending { it.length() }
            else -> dirFirst.thenBy { it.name.lowercase() }
        }
        val hit = all.asSequence()
            .filter { showHidden || !it.name.startsWith(".") }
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
        // 项目目录不存在时 workspaceRoot 退到 /root，副标题要跟着显示实际路径
        0 -> workspaceLabel + cur.path.removePrefix(workspaceRoot.path)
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
            subtitle = if (selecting) "长按切换勾选" else displayPath,
            titleSize = 24.sp,
            titleWeight = FontWeight.Normal,
            titleEllipsize = true,
            titleColor = TextMain,
            leading = {
                JIconButton(
                    Icons.Filled.ArrowBack,
                    if (selecting) "退出多选" else "返回",
                ) { if (selecting) { selecting = false; selected = emptySet() } else onBack() }
            },
            actions = {
                if (selecting) {
                    JButton("全选", small = true, kind = JBtn.Secondary) { selected = entries.map { it.path }.toSet() }
                    Spacer(Modifier.width(8.dp))
                    JButton("删除", small = true, kind = JBtn.Danger) { batchDeleting = true }
                    Spacer(Modifier.width(8.dp))
                    JButton("取消", small = true, kind = JBtn.Ghost) { selecting = false; selected = emptySet() }
                } else {
                    JIconButton(Icons.Outlined.Search, "搜索",
                        tint = if (searchOpen || filter.isNotEmpty()) AccentDeep else TextSub) {
                        searchOpen = !searchOpen
                    }
                    Spacer(Modifier.width(8.dp))
                    // 排序也收进顶栏：点一下在 名称/时间/大小 间循环，省掉内容区一整行
                    JIconButton(Icons.Outlined.SwapVert, "排序：${when (sortMode) { 1 -> "时间"; 2 -> "大小"; else -> "名称" }}",
                        tint = if (sortMode == 0) TextSub else AccentDeep) {
                        sortMode = (sortMode + 1) % 3
                    }
                    Spacer(Modifier.width(8.dp))
                    JIconButton(Icons.Outlined.Refresh, "刷新") { tick++ }
                    Spacer(Modifier.width(8.dp))
                    JIconButton(
                        if (showHidden) Icons.Outlined.Visibility else Icons.Outlined.VisibilityOff,
                        if (showHidden) "隐藏 . 开头的文件" else "显示隐藏文件",
                        tint = if (showHidden) AccentDeep else TextSub,
                    ) { showHidden = !showHidden }
                    Spacer(Modifier.width(8.dp))
                    JIconButton(Icons.Outlined.CreateNewFolder, "新建 / 导入", tint = AccentDeep) {
                        createMenu = true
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
        JCard(modifier = Modifier.padding(horizontal = 16.dp), gap = 8.dp) {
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

            // 面包屑：根名（工作区 / / / App）已由上方胶囊表达，不再重复一行三个字。
            // 只在进入子目录时才显示相对路径，开头放一个可点的小文件夹图标回根。
            val rel = cur.path.removePrefix(root.path).trim('/')
            if (rel.isNotEmpty()) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(top = 8.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Outlined.Folder,
                        contentDescription = "回到根目录",
                        tint = AccentDeep,
                        modifier = Modifier
                            .size(14.dp)
                            .clip(scaledShape(4.dp))
                            .clickable { cur = root },
                    )
                    var acc = root.path
                    rel.split('/').forEach { seg ->
                        acc += "/$seg"
                        val target = File(acc)
                        Text("›", color = TextDim, fontSize = 11.sp, modifier = Modifier.padding(horizontal = 1.dp))
                        Text(
                            seg,
                            color = TextSub,
                            fontSize = 12.5.sp,
                            softWrap = false,
                            modifier = Modifier
                                .clip(scaledShape(6.dp))
                                .clickable { cur = target }
                                .padding(horizontal = 4.dp, vertical = 3.dp),
                        )
                    }
                }
            }

            // 搜索框：默认收起，顶栏搜索图标点一下才展开；排序已移到顶栏图标，这里不再占一整行。
            if (searchOpen) {
                Surface(
                    shape = FieldShape,
                    color = CardAlt,
                    modifier = Modifier.fillMaxWidth(),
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
                            BasicTextField(
                                value = filter,
                                onValueChange = { filter = it },
                                singleLine = true,
                                textStyle = TextStyle(
                                    fontSize = 12.5.sp,
                                    lineHeight = 17.sp,
                                    color = TextMain,
                                ),
                                cursorBrush = SolidColor(Accent),
                                modifier = Modifier.fillMaxWidth(),
                                decorationBox = { inner ->
                                    // 占位文案画进同一个 decorationBox：以前在 Box 里另画一个 Text，
                                    // 两者行高/基线不一样，光标会飘到文字左上方（截图那个错位）
                                    Box(contentAlignment = Alignment.CenterStart) {
                                        if (filter.isEmpty()) {
                                            Text(
                                                "在当前目录过滤",
                                                color = TextDim,
                                                fontSize = 12.5.sp,
                                                lineHeight = 17.sp,
                                            )
                                        }
                                        inner()
                                    }
                                },
                            )
                        }
                        if (filter.isNotEmpty()) {
                            Text(
                                "✕",
                                color = TextDim,
                                fontSize = 13.sp,
                                modifier = Modifier
                                    .clip(scaledShape(4.dp))
                                    .clickable { filter = "" }
                                    .padding(horizontal = 4.dp),
                            )
                        }
                    }
                }
            }
        }

        /* ---------- 列表 ---------- */
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            // top = 6dp：根切换胶囊行紧贴第一条卡片，给一条缝把「筛选区」和「列表」分开。
            // 原来 top 是 0，胶囊圆角和卡片圆角几乎贴在一起，看着像糊成一块。
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // 上级目录：做成一行轻量条目，和普通文件行同构（不再是一张独立卡片，
            // 那张卡片和文件条目看起来完全一样，用户分不清哪个是真目录）。
            if (cur.path != root.path) {
                item(key = "__parent__") {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(FieldShape)
                            .background(Card)
                            .clickable { cur.parentFile?.let { cur = it } }
                            .padding(vertical = 12.dp, horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.Filled.ArrowBack,
                            contentDescription = null,
                            tint = TextSub,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            "上级目录",
                            color = TextSub,
                            fontSize = 16.sp,
                            modifier = Modifier.padding(start = 10.dp),
                        )
                    }
                }
            }

            if (entries.isEmpty()) {
                item {
                    JCard {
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
                // 每行一张白卡落在灰底上；选中态整行 AccentSoft 高亮。
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(FieldShape)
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
                                        FileOps.isZip(f) || FileOps.isGzip(f) -> zipFor = f
                                        isTextLike(f) -> { preview = f; previewEditing = false }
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
                        .padding(horizontal = 14.dp, vertical = 12.dp),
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
                    Icon(
                        if (isDir) Icons.Outlined.Folder else fileIcon(f),
                        contentDescription = null,
                        tint = if (isDir) TextMain else TextSub,
                        modifier = Modifier.size(22.dp),
                    )
                    Column(Modifier.weight(1f).padding(start = 14.dp)) {
                        Text(
                            f.name,
                            color = TextMain,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Normal,
                        )
                        val meta = if (isDir) {
                            val n = dirCounts.getOrPut(f.path) {
                                runCatching { f.listFiles() }.getOrNull()?.size ?: 0
                            }
                            "$n 项"
                        } else {
                            "${fmtFileSize(f.length())} · ${fmtFileTime(f.lastModified())}"
                        }
                        Text(meta, color = TextDim, fontSize = 12.5.sp, lineHeight = 17.sp, modifier = Modifier.padding(top = 3.dp))
                    }
                    if (!selecting) {
                        JIconButton(
                            Icons.Filled.MoreVert,
                            "更多操作",
                            tint = TextDim,
                            bg = ControlFaint,
                        ) { menuFor = f }
                    }
                }
            }

            if (truncated) {
                item {
                    JCard { JHint("目录过大，仅显示前 2000 项") }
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
        JAlertDialog(
            onDismissRequest = { preview = null; previewEditing = false },
            containerColor = Card,
            shape = BubbleShape,
            title = { Text(f.name, fontSize = 16.sp, fontWeight = FontWeight.SemiBold) },
            text = {
                Box(Modifier.heightIn(max = 420.dp)) {
                    if (previewEditing) {
                        BasicTextField(
                            value = previewEditText,
                            onValueChange = { previewEditText = it },
                            textStyle = TextStyle(
                                fontSize = 12.5.sp,
                                color = TextMain,
                                lineHeight = 18.sp,
                                fontFamily = FontFamily.Monospace,
                            ),
                            cursorBrush = SolidColor(Accent),
                            modifier = Modifier.fillMaxWidth().heightIn(min = 220.dp)
                                .verticalScroll(rememberScrollState()),
                        )
                    } else {
                        Column(Modifier.verticalScroll(rememberScrollState())) {
                            Text(text, color = TextSub, fontSize = 12.5.sp, lineHeight = 18.sp, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
                        }
                    }
                }
            },
            confirmButton = {
                if (previewEditing) {
                    JDialogTextButton(onClick = {
                        val ok = runCatching { f.writeText(previewEditText) }.isSuccess
                        notice = if (ok) "已保存 ${f.name}" else "保存失败"
                        if (ok) tick++
                        preview = null
                        previewEditing = false
                    }) { Text("保存", color = AccentDeep, fontSize = 13.sp) }
                } else {
                    JDialogTextButton(onClick = {
                        previewEditText = text
                        previewEditing = true
                    }) { Text("编辑", color = AccentDeep, fontSize = 13.sp) }
                }
            },
            dismissButton = {
                JDialogTextButton(onClick = { preview = null; previewEditing = false }) {
                    Text(if (previewEditing) "取消" else "关闭", color = TextSub, fontSize = 13.sp)
                }
            },
        )
    }

    /* ---------- 长按菜单：重命名 / 删除 ---------- */
    menuFor?.let { f ->
        JAlertDialog(
            onDismissRequest = { menuFor = null },
            containerColor = Card,
            shape = BubbleShape,
            title = { Text(f.name, fontSize = 16.sp, fontWeight = FontWeight.SemiBold) },
            text = {
                Column {
                    Text("重命名", color = TextMain, fontSize = 16.sp, modifier = Modifier.fillMaxWidth().clickable {
                        renaming = f; renameText = f.name; menuFor = null
                    }.padding(vertical = 12.dp))
                    if (!f.isDirectory) {
                        JDivider(Modifier.padding(start = 2.dp))
                        Text("分享", color = TextMain, fontSize = 16.sp, modifier = Modifier.fillMaxWidth().clickable {
                            runCatching { shareFile(ctx, f) }.onFailure { notice = "分享失败：${it.message}" }
                            menuFor = null
                        }.padding(vertical = 12.dp))
                    }
                    JDivider(Modifier.padding(start = 2.dp))
                    Text("删除", color = Danger, fontSize = 16.sp, modifier = Modifier.fillMaxWidth().clickable {
                        deleting = f; menuFor = null
                    }.padding(vertical = 12.dp))
                    JDivider(Modifier.padding(start = 2.dp))
                    Text("取消", color = TextSub, fontSize = 16.sp, modifier = Modifier.fillMaxWidth().clickable { menuFor = null }.padding(vertical = 12.dp))
                }
            },
        )
    }

    /* ---------- 重命名 ---------- */
    renaming?.let { f ->
        JAlertDialog(
            onDismissRequest = { renaming = null },
            containerColor = Card,
            shape = BubbleShape,
            title = { Text("重命名", fontSize = 15.sp) },
            text = { JField("新名称", renameText, { renameText = it }, placeholder = "文件或文件夹名") },
            confirmButton = {
                JDialogTextButton(onClick = {
                    val nn = renameText.trim()
                    val ok = nn.isNotEmpty() && nn != f.name && runCatching { f.renameTo(File(f.parentFile, nn)) }.getOrDefault(false)
                    notice = if (ok) "已重命名" else "重命名失败（名称占用或非法）"
                    if (ok) tick++
                    renaming = null
                }) { Text("确定", color = AccentDeep, fontSize = 13.sp) }
            },
            dismissButton = { JDialogTextButton(onClick = { renaming = null }) { Text("取消", color = TextSub, fontSize = 13.sp) } },
        )
    }

    /* ---------- 删除确认（受保护文件只给二次警告，不硬拦） ---------- */
    deleting?.let { f ->
        val isDir = f.isDirectory
        val prot = FileIndex.protectedReason(relOf(f), wsRelB)
        JAlertDialog(
            onDismissRequest = { deleting = null },
            containerColor = Card,
            shape = BubbleShape,
            title = { Text(if (prot != null) "⚠ 删除受保护文件" else "删除${if (isDir) "文件夹" else "文件"}", fontSize = 15.sp) },
            text = {
                Text(
                    "「${f.name}」将被永久删除${if (isDir) "（含里面的全部内容）" else ""}，不可恢复。" +
                        if (prot != null) "\n\n⚠ 受保护：$prot。\n删除可能影响构建 / 记忆 / 凭证，确定仍要删除？" else "",
                    color = if (prot != null) Danger else TextSub,
                    fontSize = 13.sp,
                )
            },
            confirmButton = {
                JDialogTextButton(onClick = {
                    val ok = runCatching { if (isDir) f.deleteRecursively() else f.delete() }.getOrDefault(false)
                    notice = if (ok) "已删除" else "删除失败"
                    if (ok) tick++
                    deleting = null
                }) { Text(if (prot != null) "仍然删除" else "删除", color = Danger, fontSize = 13.sp) }
            },
            dismissButton = { JDialogTextButton(onClick = { deleting = null }) { Text("取消", color = TextSub, fontSize = 13.sp) } },
        )
    }

    /* ---------- 批量删除确认（含受保护项时给二次警告） ---------- */
    if (batchDeleting) {
        val victims = entries.filter { selected.contains(it.path) }
        val guarded = victims.mapNotNull { v ->
            val r = FileIndex.protectedReason(relOf(v), wsRelB) ?: return@mapNotNull null
            v to r
        }
        JAlertDialog(
            onDismissRequest = { batchDeleting = false },
            containerColor = Card,
            shape = BubbleShape,
            title = { Text(if (guarded.isEmpty()) "删除 ${victims.size} 项" else "⚠ 含 ${guarded.size} 项受保护文件", fontSize = 15.sp) },
            text = {
                Column {
                    Text(
                        "以下内容将被永久删除，不可恢复：\n" +
                            victims.joinToString("\n") { "· " + it.name },
                        color = TextSub,
                        fontSize = 13.sp,
                    )
                    if (guarded.isNotEmpty()) {
                        Text(
                            "\n⚠ 受保护文件（删除可能影响构建 / 记忆 / 凭证）：\n" +
                                guarded.take(8).joinToString("\n") { (v, r) -> "· ${v.name}（$r）" } +
                                "\n确定仍要删除？",
                            color = Danger,
                            fontSize = 13.sp,
                        )
                    }
                }
            },
            confirmButton = {
                JDialogTextButton(onClick = {
                    var okCount = 0
                    var badCount = 0
                    victims.forEach { v ->
                        val r = runCatching {
                            if (v.isDirectory) v.deleteRecursively() else v.delete()
                        }.getOrDefault(false)
                        if (r) okCount++ else badCount++
                    }
                    notice = if (badCount == 0) "已删除 $okCount 项"
                    else "删除完成：成功 $okCount 项，$badCount 项失败"
                    batchDeleting = false
                    selecting = false
                    selected = emptySet()
                    tick++
                }) { Text(if (guarded.isEmpty()) "删除" else "仍然删除", color = Danger, fontSize = 13.sp) }
            },
            dismissButton = { JDialogTextButton(onClick = { batchDeleting = false }) { Text("取消", color = TextSub, fontSize = 13.sp) } },
        )
    }

    /* ---------- 新建菜单：新建文件夹 / 从系统导入 ---------- */
    if (createMenu) {
        JAlertDialog(
            onDismissRequest = { createMenu = false },
            containerColor = Card,
            shape = BubbleShape,
            title = { Text("新建 / 导入", fontSize = 15.sp) },
            text = {
                Column {
                    Text("新建文件夹", color = TextMain, fontSize = 16.sp, modifier = Modifier.fillMaxWidth().clickable {
                        creating = true; newName = ""; createMenu = false
                    }.padding(vertical = 12.dp))
                    JDivider(Modifier.padding(start = 2.dp))
                    Text("从系统导入文件", color = TextMain, fontSize = 16.sp, modifier = Modifier.fillMaxWidth().clickable {
                        createMenu = false
                        runCatching { importLauncher.launch(arrayOf("*/*")) }
                            .onFailure { notice = "无法打开文件选择器" }
                    }.padding(vertical = 12.dp))
                    JDivider(Modifier.padding(start = 2.dp))
                    Text("取消", color = TextSub, fontSize = 16.sp, modifier = Modifier.fillMaxWidth().clickable { createMenu = false }.padding(vertical = 12.dp))
                }
            },
        )
    }

    /* ---------- zip 查看 / 解压 ---------- */
    zipFor?.let { f ->
        val isZip = FileOps.isZip(f)
        val entries = remember(f) { if (isZip) FileOps.listZip(f) else null }
        JAlertDialog(
            onDismissRequest = { zipFor = null },
            containerColor = Card,
            shape = BubbleShape,
            title = { Text(f.name, fontSize = 16.sp, fontWeight = FontWeight.SemiBold) },
            text = {
                Box(Modifier.heightIn(max = 360.dp)) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        when {
                            isZip && entries == null ->
                                Text("不是有效的 zip 文件", color = Danger, fontSize = 13.sp)
                            isZip -> entries!!.forEach { e ->
                                Text(
                                    if (e.isDir) e.name else "${e.name}  (${fmtFileSize(e.size)})",
                                    color = TextSub,
                                    fontSize = 12.sp,
                                    lineHeight = 17.sp,
                                    fontFamily = FontFamily.Monospace,
                                )
                            }
                            else -> Text("gzip 单文件，解压后得到去掉 .gz 的文件", color = TextSub, fontSize = 13.sp)
                        }
                    }
                }
            },
            confirmButton = {
                JDialogTextButton(onClick = {
                    val target = if (isZip) File(f.parentFile, f.nameWithoutExtension) else f.parentFile
                    val res = runCatching {
                        if (isZip) FileOps.extractZip(f, target!!)
                        else if (FileOps.gunzip(f) != null) 1 else -1
                    }.getOrDefault(-1)
                    notice = when {
                        res < 0 -> "解压失败"
                        isZip -> "已解压 $res 个文件到 ${target!!.name}/"
                        else -> "已解压到 ${f.name.removeSuffix(".gz")}"
                    }
                    if (res >= 0) tick++
                    zipFor = null
                }) { Text("解压", color = AccentDeep, fontSize = 13.sp) }
            },
            dismissButton = { JDialogTextButton(onClick = { zipFor = null }) { Text("取消", color = TextSub, fontSize = 13.sp) } },
        )
    }

    /* ---------- 新建文件夹 ---------- */
    if (creating) {
        JAlertDialog(
            onDismissRequest = { creating = false },
            containerColor = Card,
            shape = BubbleShape,
            title = { Text("新建文件夹", fontSize = 15.sp) },
            text = { JField("名称", newName, { newName = it }, placeholder = "在 ${cur.name.ifBlank { "/" }} 下创建") },
            confirmButton = {
                JDialogTextButton(onClick = {
                    val nn = newName.trim()
                    val ok = nn.isNotEmpty() && !nn.contains('/') && runCatching { File(cur, nn).mkdirs() }.getOrDefault(false)
                    notice = if (ok) "已创建" else "创建失败（重名或非法名称）"
                    if (ok) tick++
                    creating = false
                }) { Text("创建", color = AccentDeep, fontSize = 13.sp) }
            },
            dismissButton = { JDialogTextButton(onClick = { creating = false }) { Text("取消", color = TextSub, fontSize = 13.sp) } },
        )
    }
}


/* ---------------- 分类页（文件类型 + 开发占地 + 存储占用） ---------------- */

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FilesCategoryScreen(app: AppState, onBack: () -> Unit, onOpenDir: (String) -> Unit) {
    val ctx = LocalContext.current
    val prefs = app.prefs
    val wsRel = remember {
        val p = prefs.projectDir.trimEnd('/')
        if (File(ProotEnv.ROOTFS + p).isDirectory) "rootfs$p" else "rootfs/root"
    }

    var index by remember { mutableStateOf<IndexResult?>(null) }
    var scanning by remember { mutableStateOf(false) }
    var scanned by remember { mutableStateOf(0) }
    var tick by remember { mutableStateOf(0) }
    var detailCat by remember { mutableStateOf<FileCategory?>(null) }
    var detailBucket by remember { mutableStateOf<DevBucket?>(null) }
    var unitSel by remember { mutableStateOf<String?>(null) }
    var hits by remember { mutableStateOf<List<Hit>?>(null) }
    var hitsLoading by remember { mutableStateOf(false) }
    var detailTick by remember { mutableStateOf(0) }
    var pendingClean by remember { mutableStateOf<Suggestion?>(null) }
    var notice by remember { mutableStateOf("") }
    var selecting by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var batchDeleting by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<File?>(null) }
    var previewEditing by remember { mutableStateOf(false) }
    var previewEditText by remember { mutableStateOf("") }
    var zipFor by remember { mutableStateOf<File?>(null) }
    var menuFor by remember { mutableStateOf<Hit?>(null) }
    var renaming by remember { mutableStateOf<Hit?>(null) }
    var renameText by remember { mutableStateOf("") }
    var propsFor by remember { mutableStateOf<Hit?>(null) }
    var deletingOne by remember { mutableStateOf<Hit?>(null) }
    // 本次会话已删掉/改名的相对路径：不等重扫，先从清单里滤掉（删完立即消失）
    var removed by remember { mutableStateOf<Set<String>>(emptySet()) }

    // 首次进页面：有缓存先画（哪怕过期也先秒开），再按 TTL 决定要不要后台重扫
    LaunchedEffect(tick) {
        if (tick == 0) {
            val c = withContext(Dispatchers.IO) { FileIndex.loadCache(ctx.filesDir) }
            if (c != null) index = c
            if (c != null && !FileIndex.isExpired(c.scannedAt)) return@LaunchedEffect
        }
        scanning = true
        scanned = 0
        val res = withContext(Dispatchers.IO) {
            FileIndex.scan(ctx.filesDir, wsRel) { n -> scanned = n }
        }
        index = res
        withContext(Dispatchers.IO) { FileIndex.saveCache(ctx.filesDir, res) }
        removed = emptySet()
        scanning = false
    }

    // 详情列表：直接筛索引里的清单（内存操作，秒开，不再二次走盘）
    LaunchedEffect(index, detailCat, detailBucket, unitSel, detailTick, removed) {
        val i = index
        val cat = detailCat
        val bucket = detailBucket
        val u = unitSel
        val rm = removed
        if (i == null || (cat == null && bucket == null)) {
            hits = null
            return@LaunchedEffect
        }
        hitsLoading = true
        val list = withContext(Dispatchers.Default) {
            val base = if (cat != null) i.entriesOf(cat) else i.entriesOf(bucket!!)
            val byUnit = if (u != null) base.filter { it.rel.startsWith("$u/") } else base
            if (rm.isEmpty()) byUnit else byUnit.filter { it.rel !in rm }
        }
        hits = if (list.size > FileIndex.HIT_LIMIT) list.take(FileIndex.HIT_LIMIT) else list
        hitsLoading = false
    }

    // 换页面时清掉多选与提示
    LaunchedEffect(detailCat, detailBucket) {
        notice = ""
        selecting = false
        selected = emptySet()
        unitSel = null
    }

    BackHandler(enabled = true) {
        when {
            selecting -> {
                selecting = false
                selected = emptySet()
            }
            unitSel != null -> unitSel = null
            detailCat != null -> detailCat = null
            detailBucket != null -> detailBucket = null
            else -> onBack()
        }
    }

    val idx = index
    val catC = detailCat
    val bucketC = detailBucket
    val inDetail = catC != null || bucketC != null
    val unitName = unitSel?.let { unitLabel(it, wsRel) }
    val hitsSum = hits?.sumOf { it.size } ?: 0L

    fun tapHit(h: Hit) {
        if (selecting) {
            selected = if (selected.contains(h.rel)) selected - h.rel else selected + h.rel
            return
        }
        val f = File(ctx.filesDir, h.rel)
        when {
            f.name.endsWith(".apk", true) -> runCatching { installApkFile(ctx, f) }
                .onFailure { notice = "无法调起安装：${it.message}" }
            FileOps.isZip(f) || FileOps.isGzip(f) -> zipFor = f
            isTextLike(f) -> {
                preview = f
                previewEditing = false
            }
            else -> runCatching { openFileGeneric(ctx, f) }
                .onFailure { notice = "没有能打开这个文件的应用" }
        }
    }

    fun longPressHit(h: Hit) {
        selecting = true
        selected = if (selected.contains(h.rel)) selected - h.rel else selected + h.rel
    }

    Column(Modifier.fillMaxSize().background(Bg)) {
        JHeader(
            title = if (selecting) "已选 ${selected.size} 项" else when {
                catC != null -> catC.label
                bucketC != null -> unitName ?: bucketC.label
                else -> "文件"
            },
            subtitle = if (selecting) "长按切换勾选" else when {
                catC != null -> idx?.let {
                    "这一棵树里 ${it.type(catC).count} 个 · ${fmtFileSize(it.type(catC).bytes)}"
                } ?: "统计中…"
                bucketC != null -> if (unitName != null) {
                    "${hits?.size ?: 0} 个 · ${fmtFileSize(hitsSum)}"
                } else idx?.let {
                    "${it.bucket(bucketC).count} 个 · ${fmtFileSize(it.bucket(bucketC).bytes)} · ${bucketC.hint}"
                } ?: "统计中…"
                scanning -> "正在扫描：已扫 $scanned 项…"
                else -> idx?.let {
                    "共 ${it.fileCount} 个文件 · ${fmtFileSize(it.totalBytes)}"
                } ?: "正在统计文件…"
            },
            titleSize = 24.sp,
            titleWeight = FontWeight.Normal,
            titleEllipsize = true,
            titleColor = TextMain,
            leading = {
                JIconButton(
                    Icons.Filled.ArrowBack,
                    if (selecting) "退出多选" else if (inDetail) "返回" else "返回",
                ) {
                    when {
                        selecting -> {
                            selecting = false
                            selected = emptySet()
                        }
                        unitSel != null -> unitSel = null
                        catC != null -> detailCat = null
                        bucketC != null -> detailBucket = null
                        else -> onBack()
                    }
                }
            },
            actions = {
                if (selecting) {
                    JButton("全选", small = true, kind = JBtn.Secondary) {
                        selected = (hits ?: emptyList()).map { it.rel }.toSet()
                    }
                    Spacer(Modifier.width(8.dp))
                    JButton("分享", small = true, kind = JBtn.Secondary) {
                        val fs = (hits ?: emptyList())
                            .filter { selected.contains(it.rel) }
                            .map { File(ctx.filesDir, it.rel) }
                        runCatching { shareFiles(ctx, fs) }.onFailure { notice = "分享失败：${it.message}" }
                    }
                    Spacer(Modifier.width(8.dp))
                    JButton("删除", small = true, kind = JBtn.Danger) { batchDeleting = true }
                    Spacer(Modifier.width(8.dp))
                    JButton("取消", small = true, kind = JBtn.Ghost) {
                        selecting = false
                        selected = emptySet()
                    }
                } else {
                    JIconButton(
                        Icons.Outlined.Refresh,
                        if (inDetail) "刷新列表" else "重新扫描",
                    ) { if (inDetail) detailTick++ else tick++ }
                }
            },
        )

        when {
            inDetail -> {
                val units = if (bucketC != null) idx?.bucket(bucketC)?.units ?: emptyList() else emptyList()
                val list0 = hits
                when {
                    bucketC != null && unitSel == null && units.isNotEmpty() -> BucketUnits(
                        list = units,
                        wsRel = wsRel,
                        modifier = Modifier.weight(1f),
                        onPick = { unitSel = it },
                    )
                    catC == FileCategory.IMAGE && list0 != null && list0.isNotEmpty() -> ImagesGrid(
                        list = list0,
                        rootDir = ctx.filesDir,
                        modifier = Modifier.weight(1f),
                        onOpen = { h -> tapHit(h) },
                    )
                    else -> LazyColumn(
                        Modifier.weight(1f).fillMaxWidth(),
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        val list = hits
                        if (notice.isNotBlank()) {
                            item(key = "notice") { JCard(bg = DangerSoft) { JHint(notice) } }
                        }
                        if (list == null) {
                            item(key = "loading") {
                                JCard { JHint(if (hitsLoading) "正在读取…" else "统计中…") }
                            }
                        } else if (list.isEmpty()) {
                            item(key = "empty") {
                                JCard { JHint("这里没有文件") }
                            }
                        } else {
                            items(list, key = { it.rel }) { h ->
                                val f = File(ctx.filesDir, h.rel)
                                val prot = FileIndex.protectedReason(h.rel, wsRel)
                                val picked = selected.contains(h.rel)
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .clip(FieldShape)
                                        .background(if (picked) AccentSoft else Card)
                                        .combinedClickable(
                                            onClick = { tapHit(h) },
                                            onLongClick = { longPressHit(h) },
                                        )
                                        .padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (selecting) {
                                        Icon(
                                            if (picked) Icons.Filled.CheckCircle else Icons.Outlined.Circle,
                                            contentDescription = if (picked) "已选中" else "未选中",
                                            tint = if (picked) AccentDeep else TextDim,
                                            modifier = Modifier.size(18.dp),
                                        )
                                        Spacer(Modifier.width(10.dp))
                                    }
                                    Icon(
                                        fileIcon(f),
                                        contentDescription = null,
                                        tint = TextSub,
                                        modifier = Modifier.size(22.dp),
                                    )
                                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                                        Text(
                                            h.name,
                                            color = TextMain,
                                            fontSize = 15.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            "${FileCategory.of(h.name).label} · ${fmtFileSize(h.size)} · " +
                                                FileIndex.whereLabel(h.rel, wsRel),
                                            color = TextDim,
                                            fontSize = 12.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.padding(top = 2.dp),
                                        )
                                        if (prot != null) {
                                            Row(
                                                Modifier.padding(top = 3.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Icon(
                                                    Icons.Outlined.Lock,
                                                    contentDescription = "受保护",
                                                    tint = TextDim,
                                                    modifier = Modifier.size(12.dp),
                                                )
                                                Text(
                                                    " 受保护 · $prot（删前会再次警告）",
                                                    color = TextDim,
                                                    fontSize = 11.5.sp,
                                                )
                                            }
                                        }
                                    }
                                    if (!selecting) {
                                        JIconButton(
                                            Icons.Filled.MoreVert,
                                            "更多操作",
                                            tint = TextDim,
                                            bg = ControlFaint,
                                        ) { menuFor = h }
                                    }
                                }
                            }
                            if (list.size >= FileIndex.HIT_LIMIT) {
                                item(key = "trunc") {
                                    JCard { JHint("只显示前 ${FileIndex.HIT_LIMIT} 项，可点上面目录缩小范围") }
                                }
                            }
                        }
                    }
                }
            }
            idx == null -> Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text("正在统计文件…", color = TextSub, fontSize = 14.sp)
            }
            else -> CategoryHome(
                idx = idx,
                modifier = Modifier.weight(1f),
                onOpenCategory = { detailCat = it },
                onOpenBucket = { detailBucket = it },
                onClean = { pendingClean = it },
                onJump = { rel ->
                    val target = if (rel == "(根目录文件)") ctx.filesDir.absolutePath
                    else File(ctx.filesDir, rel).absolutePath
                    onOpenDir(target)
                },
                onBrowseRoot = { onOpenDir(ctx.filesDir.absolutePath) },
            )
        }
    }

    /* ---------- 清理确认（只清构建产物 / 依赖缓存） ---------- */
    pendingClean?.let { sg ->
        JAlertDialog(
            onDismissRequest = { pendingClean = null },
            containerColor = Card,
            shape = BubbleShape,
            title = { Text("清理${sg.title}", fontSize = 15.sp) },
            text = {
                val units = FileOps.topMost(sg.units)
                Text(
                    sg.desc + "。\n将删除 ${sg.count} 个文件（${fmtFileSize(sg.bytes)}）：\n" +
                        units.take(8).joinToString("\n") { "· " + it.removePrefix("rootfs/") } +
                        if (units.size > 8) "\n· …" else "",
                    color = TextSub,
                    fontSize = 13.sp,
                )
            },
            confirmButton = {
                JDialogTextButton(onClick = {
                    val units = FileOps.topMost(sg.units)
                    val gone = (index?.entries ?: emptyList())
                        .filter { e -> units.any { e.rel == it || e.rel.startsWith("$it/") } }
                        .map { it.rel }
                        .toSet()
                    units.forEach { rel -> FileOps.deleteRecursive(File(ctx.filesDir, rel)) }
                    removed = removed + gone
                    pendingClean = null
                    tick++
                }) { Text("删除", color = Danger, fontSize = 13.sp) }
            },
            dismissButton = { JDialogTextButton(onClick = { pendingClean = null }) { Text("取消", color = TextSub, fontSize = 13.sp) } },
        )
    }

    /* ---------- 多选删除确认（受保护项二次警告） ---------- */
    if (batchDeleting) {
        val victims = (hits ?: emptyList()).filter { selected.contains(it.rel) }
        val guarded = victims.mapNotNull { h ->
            val r = FileIndex.protectedReason(h.rel, wsRel) ?: return@mapNotNull null
            h to r
        }
        JAlertDialog(
            onDismissRequest = { batchDeleting = false },
            containerColor = Card,
            shape = BubbleShape,
            title = { Text(if (guarded.isEmpty()) "删除 ${victims.size} 项" else "⚠ 含 ${guarded.size} 项受保护文件", fontSize = 15.sp) },
            text = {
                Column {
                    Text(
                        "以下内容将被永久删除，不可恢复：\n" +
                            victims.take(20).joinToString("\n") { "· " + it.name } +
                            if (victims.size > 20) "\n· …共 ${victims.size} 项" else "",
                        color = TextSub,
                        fontSize = 13.sp,
                    )
                    if (guarded.isNotEmpty()) {
                        Text(
                            "\n⚠ 受保护文件（删除可能影响构建 / 记忆 / 凭证）：\n" +
                                guarded.take(8).joinToString("\n") { (h, r) -> "· ${h.name}（$r）" } +
                                "\n确定仍要删除？",
                            color = Danger,
                            fontSize = 13.sp,
                        )
                    }
                }
            },
            confirmButton = {
                JDialogTextButton(onClick = {
                    var okN = 0
                    var badN = 0
                    var goneNow = removed
                    victims.forEach { h ->
                        val r = runCatching { File(ctx.filesDir, h.rel).delete() }.getOrDefault(false)
                        if (r) {
                            okN++
                            goneNow = goneNow + h.rel
                        } else badN++
                    }
                    removed = goneNow
                    notice = if (badN == 0) "已删除 $okN 项" else "已删除 $okN 项，$badN 项失败"
                    batchDeleting = false
                    selecting = false
                    selected = emptySet()
                    detailTick++
                    tick++
                }) { Text(if (guarded.isEmpty()) "删除" else "仍然删除", color = Danger, fontSize = 13.sp) }
            },
            dismissButton = { JDialogTextButton(onClick = { batchDeleting = false }) { Text("取消", color = TextSub, fontSize = 13.sp) } },
        )
    }

    /* ---------- 文本预览 / 编辑 ---------- */
    preview?.let { f ->
        val text = remember(f) {
            runCatching { f.readTextLimited() }
                .getOrElse { "读取失败：${it.message}" }
        }
        JAlertDialog(
            onDismissRequest = { preview = null; previewEditing = false },
            containerColor = Card,
            shape = BubbleShape,
            title = { Text(f.name, fontSize = 16.sp, fontWeight = FontWeight.SemiBold) },
            text = {
                Box(Modifier.heightIn(max = 420.dp)) {
                    if (previewEditing) {
                        BasicTextField(
                            value = previewEditText,
                            onValueChange = { previewEditText = it },
                            textStyle = TextStyle(
                                fontSize = 12.5.sp,
                                color = TextMain,
                                lineHeight = 18.sp,
                                fontFamily = FontFamily.Monospace,
                            ),
                            cursorBrush = SolidColor(Accent),
                            modifier = Modifier.fillMaxWidth().heightIn(min = 220.dp)
                                .verticalScroll(rememberScrollState()),
                        )
                    } else {
                        Column(Modifier.verticalScroll(rememberScrollState())) {
                            Text(text, color = TextSub, fontSize = 12.5.sp, lineHeight = 18.sp, fontFamily = FontFamily.Monospace)
                        }
                    }
                }
            },
            confirmButton = {
                if (previewEditing) {
                    JDialogTextButton(onClick = {
                        val ok = runCatching { f.writeText(previewEditText) }.isSuccess
                        notice = if (ok) "已保存 ${f.name}" else "保存失败"
                        if (ok) detailTick++
                        preview = null
                        previewEditing = false
                    }) { Text("保存", color = AccentDeep, fontSize = 13.sp) }
                } else {
                    JDialogTextButton(onClick = {
                        previewEditText = text
                        previewEditing = true
                    }) { Text("编辑", color = AccentDeep, fontSize = 13.sp) }
                }
            },
            dismissButton = {
                JDialogTextButton(onClick = { preview = null; previewEditing = false }) {
                    Text(if (previewEditing) "取消" else "关闭", color = TextSub, fontSize = 13.sp)
                }
            },
        )
    }

    /* ---------- zip 查看 / 解压 ---------- */
    zipFor?.let { f ->
        val isZip = FileOps.isZip(f)
        val entries = remember(f) { if (isZip) FileOps.listZip(f) else null }
        JAlertDialog(
            onDismissRequest = { zipFor = null },
            containerColor = Card,
            shape = BubbleShape,
            title = { Text(f.name, fontSize = 16.sp, fontWeight = FontWeight.SemiBold) },
            text = {
                Box(Modifier.heightIn(max = 360.dp)) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        when {
                            isZip && entries == null ->
                                Text("不是有效的 zip 文件", color = Danger, fontSize = 13.sp)
                            isZip -> entries!!.forEach { e ->
                                Text(
                                    if (e.isDir) e.name else "${e.name}  (${fmtFileSize(e.size)})",
                                    color = TextSub,
                                    fontSize = 12.sp,
                                    lineHeight = 17.sp,
                                    fontFamily = FontFamily.Monospace,
                                )
                            }
                            else -> Text("gzip 单文件，解压后得到去掉 .gz 的文件", color = TextSub, fontSize = 13.sp)
                        }
                    }
                }
            },
            confirmButton = {
                JDialogTextButton(onClick = {
                    val target = if (isZip) File(f.parentFile, f.nameWithoutExtension) else f.parentFile
                    val res = runCatching {
                        if (isZip) FileOps.extractZip(f, target!!)
                        else if (FileOps.gunzip(f) != null) 1 else -1
                    }.getOrDefault(-1)
                    notice = when {
                        res < 0 -> "解压失败"
                        isZip -> "已解压 $res 个文件到 ${target!!.name}/"
                        else -> "已解压到 ${f.name.removeSuffix(".gz")}"
                    }
                    if (res >= 0) detailTick++
                    zipFor = null
                }) { Text("解压", color = AccentDeep, fontSize = 13.sp) }
            },
            dismissButton = { JDialogTextButton(onClick = { zipFor = null }) { Text("取消", color = TextSub, fontSize = 13.sp) } },
        )
    }

    /* ---------- 单条 ⋮ 菜单：打开 / 分享 / 重命名 / 复制路径 / 属性 / 多选 / 删除 ---------- */
    menuFor?.let { h ->
        val f = File(ctx.filesDir, h.rel)
        val prot = FileIndex.protectedReason(h.rel, wsRel)
        JAlertDialog(
            onDismissRequest = { menuFor = null },
            containerColor = Card,
            shape = BubbleShape,
            title = { Text(h.name, fontSize = 16.sp, fontWeight = FontWeight.SemiBold) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    JMenuRow("打开") { menuFor = null; tapHit(h) }
                    JDivider(Modifier.padding(start = 2.dp))
                    JMenuRow("分享") {
                        menuFor = null
                        runCatching { shareFile(ctx, f) }.onFailure { notice = "分享失败：${it.message}" }
                    }
                    JDivider(Modifier.padding(start = 2.dp))
                    JMenuRow("重命名") { renaming = h; renameText = h.name; menuFor = null }
                    JDivider(Modifier.padding(start = 2.dp))
                    JMenuRow("复制路径") {
                        menuFor = null
                        val path = containerPath(ctx.filesDir, h.rel)
                        runCatching {
                            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                            cm.setPrimaryClip(android.content.ClipData.newPlainText("path", path))
                            notice = "已复制：$path"
                        }.onFailure { notice = "复制失败：${it.message}" }
                    }
                    JDivider(Modifier.padding(start = 2.dp))
                    JMenuRow("属性") { propsFor = h; menuFor = null }
                    JDivider(Modifier.padding(start = 2.dp))
                    JMenuRow("多选") {
                        menuFor = null
                        selecting = true
                        selected = selected + h.rel
                    }
                    JDivider(Modifier.padding(start = 2.dp))
                    JMenuRow("删除", color = Danger, tail = if (prot != null) "需二次确认" else null) {
                        menuFor = null
                        deletingOne = h
                    }
                    JDivider(Modifier.padding(start = 2.dp))
                    JMenuRow("取消") { menuFor = null }
                }
            },
        )
    }

    /* ---------- 重命名 ---------- */
    renaming?.let { h ->
        JAlertDialog(
            onDismissRequest = { renaming = null },
            containerColor = Card,
            shape = BubbleShape,
            title = { Text("重命名", fontSize = 15.sp) },
            text = { JField("新名称", renameText, { renameText = it }, placeholder = "文件或文件夹名") },
            confirmButton = {
                JDialogTextButton(onClick = {
                    val nn = renameText.trim()
                    val f = File(ctx.filesDir, h.rel)
                    val ok = nn.isNotEmpty() && nn != h.name &&
                        runCatching { f.renameTo(File(f.parentFile, nn)) }.getOrDefault(false)
                    notice = if (ok) "已重命名为 $nn" else "重命名失败（名称占用或非法）"
                    if (ok) {
                        removed = removed + h.rel
                        detailTick++
                        tick++
                    }
                    renaming = null
                }) { Text("确定", color = AccentDeep, fontSize = 13.sp) }
            },
            dismissButton = { JDialogTextButton(onClick = { renaming = null }) { Text("取消", color = TextSub, fontSize = 13.sp) } },
        )
    }

    /* ---------- 属性 ---------- */
    propsFor?.let { h ->
        val prot = FileIndex.protectedReason(h.rel, wsRel)
        JAlertDialog(
            onDismissRequest = { propsFor = null },
            containerColor = Card,
            shape = BubbleShape,
            title = { Text("属性", fontSize = 15.sp) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    JHint(h.name)
                    Text(
                        "路径：${containerPath(ctx.filesDir, h.rel)}\n" +
                            "类型：${FileCategory.of(h.name).label}（${h.name.substringAfterLast('.', "无扩展名")}）\n" +
                            "大小：${fmtFileSize(h.size)}（${h.size} 字节）\n" +
                            "修改：${SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(h.mtime))}\n" +
                            "位置：${FileIndex.whereLabel(h.rel, wsRel)}" +
                            if (prot != null) "\n受保护：$prot" else "",
                        color = TextSub,
                        fontSize = 12.5.sp,
                        lineHeight = 19.sp,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            },
            confirmButton = { JDialogTextButton(onClick = { propsFor = null }) { Text("关闭", color = AccentDeep, fontSize = 13.sp) } },
        )
    }

    /* ---------- 单条删除确认（受保护项二次警告） ---------- */
    deletingOne?.let { h ->
        val prot = FileIndex.protectedReason(h.rel, wsRel)
        JAlertDialog(
            onDismissRequest = { deletingOne = null },
            containerColor = Card,
            shape = BubbleShape,
            title = { Text(if (prot != null) "⚠ 删除受保护文件" else "删除文件", fontSize = 15.sp) },
            text = {
                Text(
                    "「${h.name}」将被永久删除，不可恢复。" +
                        if (prot != null) "\n\n⚠ 受保护：$prot。\n删除可能影响构建 / 记忆 / 凭证，确定仍要删除？" else "",
                    color = if (prot != null) Danger else TextSub,
                    fontSize = 13.sp,
                )
            },
            confirmButton = {
                JDialogTextButton(onClick = {
                    val ok = runCatching { File(ctx.filesDir, h.rel).delete() }.getOrDefault(false)
                    notice = if (ok) "已删除 ${h.name}" else "删除失败"
                    deletingOne = null
                    if (ok) {
                        removed = removed + h.rel
                        detailTick++
                        tick++
                    }
                }) { Text(if (prot != null) "仍然删除" else "删除", color = Danger, fontSize = 13.sp) }
            },
            dismissButton = { JDialogTextButton(onClick = { deletingOne = null }) { Text("取消", color = TextSub, fontSize = 13.sp) } },
        )
    }
}

/** 菜单行：整行可点，右侧可带灰色小尾巴。 */
@Composable
private fun JMenuRow(
    text: String,
    color: Color = TextMain,
    tail: String? = null,
    onClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().clickable { onClick() }.padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, color = color, fontSize = 16.sp, modifier = Modifier.weight(1f))
        if (tail != null) Text(tail, color = TextDim, fontSize = 12.sp)
    }
}

/** filesDir 内的相对路径 → 用户看得懂的路径（rootfs 下去掉前缀，变容器内 / 路径）。 */
private fun containerPath(filesDir: File, rel: String): String =
    if (rel.startsWith("rootfs/")) "/" + rel.removePrefix("rootfs/")
    else File(filesDir, rel).absolutePath

/** 桶的二级列表：先按单元目录（项目 / 缓存目录）分组，再点进去看文件。 */
@Composable
private fun BucketUnits(
    list: List<UnitStat>,
    wsRel: String?,
    modifier: Modifier = Modifier,
    onPick: (String) -> Unit,
) {
    LazyColumn(
        modifier.fillMaxWidth(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items(list, key = { "u-" + it.rel }) { u ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(FieldShape)
                    .background(Card)
                    .clickable { onPick(u.rel) }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Outlined.Folder,
                    contentDescription = null,
                    tint = AccentDeep,
                    modifier = Modifier.size(20.dp),
                )
                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                    Text(
                        unitLabel(u.rel, wsRel),
                        color = TextMain,
                        fontSize = 15.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "${u.count} 个文件",
                        color = TextDim,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
                Text(fmtFileSize(u.bytes), color = TextSub, fontSize = 13.sp)
                Text(" ›", color = TextDim, fontSize = 13.sp)
            }
        }
    }
}

/** 单元目录的人话标签（项目名 / 容器路径）。 */
private fun unitLabel(rel: String, wsRel: String?): String =
    if (rel == "(根目录文件)") rel else FileIndex.whereLabel("$rel/_", wsRel)

@Composable
private fun CategoryHome(
    idx: IndexResult,
    modifier: Modifier = Modifier,
    onOpenCategory: (FileCategory) -> Unit,
    onOpenBucket: (DevBucket) -> Unit,
    onClean: (Suggestion) -> Unit,
    onJump: (String) -> Unit,
    onBrowseRoot: () -> Unit,
) {
    LazyColumn(
        modifier.fillMaxWidth(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "storage") { StorageCard(idx, onOpenBucket) }

        item(key = "browse-root") {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(FieldShape)
                    .background(Card)
                    .clickable { onBrowseRoot() }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Outlined.Folder, contentDescription = null, tint = AccentDeep, modifier = Modifier.size(18.dp))
                Text(
                    "浏览目录树",
                    color = TextMain,
                    fontSize = 14.5.sp,
                    modifier = Modifier.padding(start = 10.dp).weight(1f),
                )
                Text("›", color = TextDim, fontSize = 14.sp)
            }
        }

        val sugs = FileIndex.suggestions(idx)
        if (sugs.isNotEmpty()) {
            item(key = "clean-title") { CategorySectionTitle("清理建议") }
            items(sugs, key = { "c-" + it.title }) { sg ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(FieldShape)
                        .background(Card)
                        .clickable { onClean(sg) }
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(sg.title, color = TextMain, fontSize = 14.5.sp)
                        Text(
                            sg.desc,
                            color = TextDim,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                    Text(fmtFileSize(sg.bytes), color = TextSub, fontSize = 13.sp)
                    Text(" ›", color = TextDim, fontSize = 13.sp)
                }
            }
        }

        item(key = "types-title") { CategorySectionTitle("文件类型") }
        val cats = listOf(
            FileCategory.IMAGE, FileCategory.VIDEO, FileCategory.AUDIO,
            FileCategory.ARCHIVE, FileCategory.PACKAGE, FileCategory.DOC,
        )
        items(cats.chunked(3), key = { row -> "t-" + row.joinToString { it.name } }) { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                row.forEach { c ->
                    val t = idx.type(c)
                    StatCard(
                        title = c.label,
                        big = t.count.toString(),
                        unit = "项",
                        sub = fmtFileSize(t.bytes),
                        modifier = Modifier.weight(1f),
                    ) { onOpenCategory(c) }
                }
                repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }

        item(key = "buckets-title") { CategorySectionTitle("开发占地") }
        items(DevBucket.values().toList().chunked(3), key = { row -> "b-" + row.joinToString { it.name } }) { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                row.forEach { b ->
                    val st = idx.bucket(b)
                    StatCard(
                        title = b.label,
                        big = fmtFileSize(st.bytes),
                        unit = "",
                        sub = "${st.count} 个文件",
                        modifier = Modifier.weight(1f),
                    ) { onOpenBucket(b) }
                }
                repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }

        item(key = "top-title") { CategorySectionTitle("最占空间") }
        val top = idx.topUnits(10)
        if (top.isEmpty()) {
            item(key = "top-empty") { JCard { JHint("还没有可统计的文件") } }
        } else {
            items(top, key = { "u-" + it.rel }) { u ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(FieldShape)
                        .background(Card)
                        .clickable { onJump(u.rel) }
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            u.rel.removePrefix("rootfs/"),
                            color = TextMain,
                            fontSize = 14.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            "${u.count} 个文件",
                            color = TextDim,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                    Text(fmtFileSize(u.bytes), color = TextSub, fontSize = 13.sp)
                    Text(" ›", color = TextDim, fontSize = 13.sp)
                }
            }
        }
    }
}

@Composable
private fun CategorySectionTitle(text: String) {
    Text(
        text,
        color = TextMain,
        fontSize = 15.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(start = 2.dp, top = 4.dp),
    )
}

@Composable
private fun StatCard(
    title: String,
    big: String,
    unit: String,
    sub: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Column(
        modifier
            .clip(FieldShape)
            .background(Card)
            .clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 12.dp),
    ) {
        Text(title, color = TextSub, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.Bottom) {
            Text(big, color = TextMain, fontSize = 19.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            if (unit.isNotEmpty()) {
                Text(" $unit", color = TextDim, fontSize = 12.sp, modifier = Modifier.padding(bottom = 2.dp))
            }
        }
        Text(sub, color = TextDim, fontSize = 12.sp, maxLines = 1, modifier = Modifier.padding(top = 2.dp))
    }
}

@Composable
private fun bucketColor(b: DevBucket): Color = when (b) {
    DevBucket.BUILD_TOOLS -> AccentDeep
    DevBucket.BUILD_DEPS -> Accent
    DevBucket.SOURCE -> AccentSoft
    DevBucket.BUILD_OUT -> Warn
    DevBucket.RUNTIME -> Danger
    DevBucket.SYSTEM -> ControlStrong
}

@Composable
private fun StorageCard(idx: IndexResult, onOpenBucket: (DevBucket) -> Unit) {
    JCard(gap = 10.dp) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text("存储占用", color = TextSub, fontSize = 13.sp, modifier = Modifier.weight(1f))
            Text(fmtFileSize(idx.totalBytes), color = TextMain, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
        }
        // 六段色条：按桶占比，点下面任意一行进桶详情
        Row(
            Modifier
                .fillMaxWidth()
                .height(10.dp)
                .clip(scaledShape(5.dp))
                .background(ControlSoft),
        ) {
            idx.buckets.filter { it.bytes > 0 }.forEach { b ->
                Box(
                    Modifier
                        .weight(b.bytes.toFloat().coerceAtLeast(1f))
                        .fillMaxHeight()
                        .background(bucketColor(b.bucket)),
                )
            }
        }
        idx.buckets.forEach { b ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(scaledShape(6.dp))
                    .clickable { onOpenBucket(b.bucket) }
                    .padding(vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(9.dp)
                        .clip(scaledShape(5.dp))
                        .background(bucketColor(b.bucket)),
                )
                Text(
                    b.bucket.label,
                    color = TextMain,
                    fontSize = 13.5.sp,
                    modifier = Modifier.padding(start = 8.dp).weight(1f),
                )
                Text(fmtFileSize(b.bytes), color = TextSub, fontSize = 13.sp)
                Text(" ›", color = TextDim, fontSize = 13.sp)
            }
        }
        Text(
            "共 ${idx.fileCount} 个文件 · ${idx.dirCount} 个目录" +
                if (idx.workspaceRel != null) " · 工作区 ${idx.workspaceRel.removePrefix("rootfs")}" else "",
            color = TextDim,
            fontSize = 12.sp,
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


/* ---------------- 二期：缩略图 / 分享 / 导入改名 ---------------- */

private val thumbCache = android.util.LruCache<String, Bitmap>(64)

private fun loadThumb(f: File, req: Int = 320): Bitmap? {
    thumbCache.get(f.path)?.let { return it }
    return runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > req || bounds.outHeight / sample > req) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        BitmapFactory.decodeFile(f.path, opts)?.also { thumbCache.put(f.path, it) }
    }.getOrNull()
}

@Composable
private fun ThumbImage(f: File, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) {
    val bmp by produceState<Bitmap?>(initialValue = thumbCache.get(f.path), f.path) {
        if (value == null) value = withContext(Dispatchers.IO) { loadThumb(f) }
    }
    Box(
        modifier
            .background(CardAlt)
            .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        val b = bmp
        if (b != null) {
            FImage(
                bitmap = b.asImageBitmap(),
                contentDescription = f.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Icon(Icons.Outlined.Image, contentDescription = null, tint = TextDim, modifier = Modifier.size(24.dp))
        }
    }
}

@Composable
private fun ImagesGrid(
    list: List<Hit>,
    rootDir: File,
    modifier: Modifier = Modifier,
    onOpen: (Hit) -> Unit,
) {
    LazyColumn(
        modifier.fillMaxWidth(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(list.chunked(3), key = { row -> "img-" + row.joinToString { it.rel } }) { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { h ->
                    Column(Modifier.weight(1f)) {
                        ThumbImage(
                            f = File(rootDir, h.rel),
                            modifier = Modifier.fillMaxWidth().aspectRatio(1f).clip(FieldShape),
                            onClick = { onOpen(h) },
                        )
                        Text(
                            h.name,
                            color = TextSub,
                            fontSize = 11.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 3.dp, start = 2.dp),
                        )
                    }
                }
                repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/** 分享文件（ACTION_SEND + FileProvider）。 */
internal fun shareFile(ctx: Context, f: File) {
    val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".fileprovider", f)
    val mime = android.webkit.MimeTypeMap.getSingleton()
        .getMimeTypeFromExtension(f.extension.lowercase()) ?: "*/*"
    val send = Intent(Intent.ACTION_SEND).apply {
        type = mime
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    ctx.startActivity(Intent.createChooser(send, "分享 ${f.name}"))
}

/** 多选分享（精选 1 个走 ACTION_SEND，多个走 ACTION_SEND_MULTIPLE）。 */
internal fun shareFiles(ctx: Context, files: List<File>) {
    if (files.isEmpty()) return
    if (files.size == 1) {
        shareFile(ctx, files[0])
        return
    }
    val uris = ArrayList<android.net.Uri>()
    files.forEach { f ->
        runCatching {
            uris.add(FileProvider.getUriForFile(ctx, ctx.packageName + ".fileprovider", f))
        }
    }
    if (uris.isEmpty()) return
    val send = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
        type = "*/*"
        putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    ctx.startActivity(Intent.createChooser(send, "分享 ${files.size} 个文件"))
}

/** 从系统文件选择器拿到的 uri 查显示名。 */
internal fun queryDisplayName(ctx: Context, uri: android.net.Uri): String? {
    return runCatching {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) c.getString(idx) else null
                } else null
            }
    }.getOrNull()
}
