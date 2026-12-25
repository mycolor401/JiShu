package dev.jishu.agent.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.jishu.agent.gui.VirtualDisplay
import dev.jishu.agent.gui.VirtualDisplayControl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 虚拟屏页：给用户自己开/关第二块屏幕、往里丢应用、在那块屏幕上点。
 *
 * 为什么要有这个页：虚拟屏原来只有模型能通过 vdisplay 工具调，
 * 用户自己完全够不着（界面上没有任何入口），等于一个只有 AI 能用的功能。
 *
 * 能力边界照实写（2026-11-30 实机复核）：那块屏**能截图、能读控件树、能按文字点**。
 * 现在用的是 PUBLIC VirtualDisplay，无障碍认可它（dumpsys accessibility 显示
 * "2 valid displays: 0, 69"），所以 ui_dump / ui_find / click_text 加 display_id 都能用。
 * 早期"读不到控件树、只能按坐标点"的结论针对的是 overlay 屏，已作废。
 *
 * 这个页面的预览优先走 daemon 的磁盘双缓冲（[VirtualDisplayControl.liveFrame]）：
 * daemon 按 10fps 把最新帧写进两块缓冲区并原子切换索引，App 直接读文件，
 * 0 次命令往返 —— 这是预览能流畅起来的关键（之前每帧要走一次 su + 两次 dumpsys，约 350ms）。
 */
@Composable
fun VirtualDisplayScreen(app: AppState, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    var info by remember { mutableStateOf<VirtualDisplayControl.Info?>(null) }
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }
    var bmp by remember { mutableStateOf<Bitmap?>(null) }
    var shotAt by remember { mutableStateOf(0L) }
    var auto by remember { mutableStateOf(true) }
    // live 通道已消费到的帧序号：相同就说明没有新帧，跳过重绘
    var liveSeq by remember { mutableStateOf(-1L) }
    var pickerOpen by remember { mutableStateOf(false) }
    var apps by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    // 预览框的实际尺寸（px）：点击坐标要按它和图片原尺寸换算
    var boxW by remember { mutableStateOf(0) }
    var boxH by remember { mutableStateOf(0) }

    val rt = remember { app.runtime() }

    suspend fun refreshList() {
        info = withContext(Dispatchers.IO) {
            runCatching { VirtualDisplayControl.list(rt).firstOrNull() }
                .getOrElse { null }
        }
    }

    /**
     * 取一帧用于预览。
     *
     * 性能要点（实测踩过，别改回去）：
     * daemon 死掉时，原来的实现会依次白等 snapshotBitmap(6s) → snapshotViaFile(6s)
     * → captureTo(screencap ~350ms + 两次 dumpsys)。一轮就是十几秒，
     * 而外层 while 循环每 1.2 秒调一次，等于把界面拖进持续十几秒的 IO 等待里
     * （实测触发 ANR：/data/anr/trace_01、trace_02）。
     *
     * 所以：**先判 daemon 死活，死了就立刻返回**，不要走任何昂贵兜底。
     * 兜底路径只留给「用户手动点刷新」这种明确意图的场景。
     */
    suspend fun grab() {
        val d = info ?: return
        val out = withContext(Dispatchers.IO) {
            runCatching {
                // 心跳是纯文件读（毫秒级），用它做闸门，避免 daemon 死时白等
                if (!VirtualDisplayControl.alive(rt)) return@runCatching null
                VirtualDisplayControl.snapshotBitmap(rt, scale = 2)
                    ?: VirtualDisplayControl.snapshotViaFile(rt)
            }.getOrNull()
        }
        if (out != null) {
            bmp = out
            shotAt = System.currentTimeMillis()
        }
    }

    /**
     * 用户手动点「刷新」时才走完整兜底链（含 screencap / 无障碍截图）。
     *
     * 这条路径慢（几百毫秒到几秒），但它是用户主动触发的，慢也可以接受；
     * 绝不能放进自动刷新循环里。
     */
    suspend fun grabFull() {
        val d = info ?: return
        val out = withContext(Dispatchers.IO) {
            runCatching {
                VirtualDisplayControl.snapshotBitmap(rt, scale = 2)
                    ?: VirtualDisplayControl.snapshotViaFile(rt)
                    ?: run {
                        val f = File(app.ctx.filesDir, "shots/vd_${d.displayId}.png").apply { parentFile?.mkdirs() }
                        if (VirtualDisplayControl.captureTo(rt, d.displayId, f)) {
                            BitmapFactory.decodeFile(f.absolutePath)
                        } else null
                    }
            }.getOrNull()
        }
        if (out != null) {
            bmp = out
            shotAt = System.currentTimeMillis()
        }
    }

    /**
     * 读 live 双缓冲里的最新帧（0 次命令往返）。
     *
     * 返回 false 表示还没有新帧（或 live 没开），调用方跳过重绘即可。
     * 这里不做任何 shell / socket 调用，纯两次文件读，所以可以开到 15fps。
     */
    suspend fun grabLive(): Boolean {
        val r = withContext(Dispatchers.IO) {
            runCatching { VirtualDisplayControl.liveFrame(rt, liveSeq) }.getOrNull()
        } ?: return false
        liveSeq = r.first
        bmp = r.second
        shotAt = System.currentTimeMillis()
        return true
    }

    LaunchedEffect(Unit) { refreshList() }

    /**
     * 进页面先做一次隔离自检。
     *
     * 场景：上次 `vdisplay launch isolate=true` 之后 App 被系统回收，
     * appops 的 ignore 留在系统里，而虚拟屏早没了 —— 用户表现是
     * 「那个应用以后再也不弹通知了」，且完全想不到是虚拟屏干的。
     * 这里在屏不存在时把残留全部还原，并刷新内存镜像给 UI 显示。
     */
    LaunchedEffect(Unit) {
        val n = withContext(Dispatchers.IO) {
            runCatching { VirtualDisplayControl.restoreOrphanIsolation(rt) }.getOrDefault(0)
        }
        if (n > 0) msg = "已还原 $n 个应用的上次隔离设置（虚拟屏当时已经不在了）"
        withContext(Dispatchers.IO) { runCatching { VirtualDisplayControl.refreshIsolated(rt) } }
    }

    /**
     * 预览刷新。
     *
     * 有 live 通道就走 live（daemon 按 fps 推帧、App 直接读文件），16fps 轮询即可；
     * live 不可用时退回原来的「每 1.2 秒抓一帧」，保证任何情况下都有画面。
     *
     * 关键点：live 开启/关闭必须在切屏、切自动刷新、离开页面时都配对执行，
     * 否则 daemon 会一直按帧率往闪存写裸帧（每秒约 1MB），既耗电又伤存储。
     */
    LaunchedEffect(info?.displayId, auto) {
        val d = info ?: return@LaunchedEffect
        if (!auto) {
            withContext(Dispatchers.IO) { runCatching { VirtualDisplayControl.setLive(rt, 0) } }
            return@LaunchedEffect
        }
        // 开 live：10fps、1/3 下采样（1080p → 360x792，一帧约 1.1MB）
        val liveOn = withContext(Dispatchers.IO) {
            runCatching { VirtualDisplayControl.setLive(rt, 10, 3) }.getOrDefault(false)
        }
        if (liveOn) {
            // 先抓一帧兜底，避免 live 首帧还没写盘时画面空着
            grab()
            while (auto) {
                val got = grabLive()
                delay(if (got) 60L else 120L)
            }
            withContext(Dispatchers.IO) { runCatching { VirtualDisplayControl.setLive(rt, 0) } }
        } else {
            // live 不可用（老 daemon / 文件未就绪）：退回轮询
            while (auto) {
                grab()
                delay(1200)
            }
        }
    }

    // 离开页面时一定要关掉 live：否则 daemon 会一直写盘。
    // 必须放到后台线程：setLive 走文件通道时要轮询 result，主线程上等就是直接卡 UI。
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose {
            Thread {
                runCatching { VirtualDisplayControl.setLive(rt, 0) }
            }.start()
        }
    }

    /** 真机尺寸与密度：虚拟屏默认按它来，比例才对得上。 */
    fun realScreen(): Triple<Int, Int, Int> {
        val wm = app.ctx.getSystemService(android.content.Context.WINDOW_SERVICE) as android.view.WindowManager
        val dm = android.util.DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(dm)
        return Triple(dm.widthPixels, dm.heightPixels, dm.densityDpi)
    }

    fun toggle() {
        if (busy) return
        busy = true
        msg = ""
        scope.launch {
            val was = info
            val err = withContext(Dispatchers.IO) {
                runCatching {
                    if (was == null) {
                        // 按真机比例开：宽高密度都跟主屏一致，画面才不会变形
                        val p = realScreen()
                        if (VirtualDisplayControl.create(rt, p.first, p.second, p.third) == null) {
                            "创建失败：" + VirtualDisplayControl.daemonLog(rt).ifBlank { "daemon 没起来（需要 root）" }
                        } else null
                    } else {
                        val r = VirtualDisplayControl.destroy(rt)
                        if (r.ok) null else "关闭失败：" + r.message
                    }
                }.getOrElse { it.message ?: it.javaClass.simpleName }
            }
            refreshList()
            bmp = null
            busy = false
            msg = if (err != null) "操作失败：$err" else if (was == null) {
                "已开启虚拟屏。选个应用丢进去，就能在这里操作它。"
            } else {
                "已关闭虚拟屏。"
            }
        }
    }

    fun applyScale(w: Int, h: Int) {
        if (busy) return
        busy = true
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching { VirtualDisplayControl.resize(rt, w, h, info?.dpi ?: realScreen().third) }
                    .getOrElse { "err " + (it.message ?: "未知") }
            }
            refreshList()
            bmp = null
            busy = false
            msg = if (r.startsWith("ok")) "画面尺寸已改为 ${w}x$h" else "改尺寸失败：$r"
        }
    }

    fun loadApps() {
        scope.launch {
            apps = withContext(Dispatchers.IO) {
                val pm = app.ctx.packageManager
                pm.getInstalledApplications(0)
                    .filter { pm.getLaunchIntentForPackage(it.packageName) != null }
                    .mapNotNull { ai ->
                        val label = runCatching { pm.getApplicationLabel(ai).toString() }.getOrDefault("")
                        if (label.isBlank()) null else label to ai.packageName
                    }
                    .sortedBy { it.first }
            }
            pickerOpen = true
        }
    }

    fun launchPkg(pkg: String) {
        val d = info ?: return
        pickerOpen = false
        busy = true
        scope.launch {
            val err = withContext(Dispatchers.IO) {
                runCatching { VirtualDisplayControl.launchOnDisplay(rt, d.displayId, pkg) }
                    .getOrElse { it.message ?: it.javaClass.simpleName }
            }
            delay(1200)
            grab()
            busy = false
            msg = if (err == null) "已在那块屏上启动 $pkg" else "启动失败：$err"
        }
    }

    Column(Modifier.fillMaxSize()) {
        JHeader(
            title = "虚拟屏",
            subtitle = when {
                busy -> "处理中…"
                info != null -> "已开启 · displayId=${info!!.displayId} · ${info!!.width}x${info!!.height}"
                else -> "没开。开一块第二屏，把应用丢进去跑，主屏不受影响"
            },
            subtitleColor = if (info != null) AccentDeep else TextDim,
            leading = {
                IconButton(onClick = onBack) {
                    Icon(Icons.Filled.ArrowBack, contentDescription = "返回", tint = TextMain)
                }
            },
            actions = {
                if (info != null) {
                    IconButton(onClick = { scope.launch { grab() } }) {
                        Icon(Icons.Filled.Refresh, contentDescription = "刷新画面", tint = TextSub)
                    }
                }
            },
        )

        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                JCard {
                    JCardTitle(if (info == null) "开启虚拟屏" else "虚拟屏运行中")
                    JHint(
                        if (info == null) {
                            "开启后系统会多出一块看不见的屏幕。应用在那块屏上跑，" +
                                "你在主屏该干嘛干嘛，两边互不打断。"
                        } else {
                            "画面每秒会自动刷新。点画面就等于点那块屏上的对应位置。"
                        }
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        JButton(
                            text = if (info == null) "开启" else "关闭",
                            kind = if (info == null) JBtn.Primary else JBtn.Danger,
                            enabled = !busy,
                        ) { toggle() }
                        Spacer(Modifier.width(10.dp))
                        if (info != null) {
                            JButton("选应用", kind = JBtn.Secondary, enabled = !busy) { loadApps() }
                        }
                    }
                    // 返回上一级：只作用于这块屏，不影响主屏。
                    // 桌面按钮已移除——桌面/图标/旋转对「不干扰」这个目标没帮助，
                    // 而且需要额外开启系统装饰，代价大收益小。
                    if (info != null) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            JButton("返回上一级", kind = JBtn.Ghost, small = true, enabled = !busy) {
                                val d = info ?: return@JButton
                                busy = true
                                scope.launch {
                                    withContext(Dispatchers.IO) {
                                        rt.shell("input -d ${d.displayId} keyevent 4", true, 20, null)
                                    }
                                    delay(600)
                                    grab()
                                    busy = false
                                    msg = "已发送返回"
                                }
                            }
                        }
                    }
                    if (msg.isNotBlank()) JMonoHint(msg, if (msg.startsWith("操作失败") || msg.startsWith("启动失败")) Danger else TextSub)
                }
            }

            if (info != null) {
                item {
                    JCard(pad = 10.dp) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            JCardTitle("画面", trailing = {
                                JChip(
                                    if (auto) "自动刷新" else "已暂停",
                                    if (auto) AccentDeep else TextSub,
                                    if (auto) AccentSoft else CardAlt,
                                    onClick = { auto = !auto },
                                )
                            })
                        }
                        val shown = bmp
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 180.dp, max = 420.dp)
                                .background(Color(0xFF14161A), RoundedCornerShape(10.dp))
                                .onSizeChanged { boxW = it.width; boxH = it.height }
                                .then(
                                    if (shown != null) Modifier.pointerInput(shown, info?.displayId, boxW, boxH) {
                                        detectTapGestures { off ->
                                            val d = info ?: return@detectTapGestures
                                            if (boxW <= 0 || boxH <= 0) return@detectTapGestures
                                            // ContentScale.Fit：先算图片在框里的实际绘制区域，再折算成屏幕坐标
                                            val sx = boxW.toFloat() / shown.width
                                            val sy = boxH.toFloat() / shown.height
                                            val s = minOf(sx, sy)
                                            val dw = shown.width * s
                                            val dh = shown.height * s
                                            val ox = (boxW - dw) / 2f
                                            val oy = (boxH - dh) / 2f
                                            val px = (off.x - ox) / s
                                            val py = (off.y - oy) / s
                                            if (px < 0 || py < 0 || px > shown.width || py > shown.height) {
                                                return@detectTapGestures
                                            }
                                            val tx = px.toInt()
                                            val ty = py.toInt()
                                            scope.launch {
                                                withContext(Dispatchers.IO) {
                                                    rt.shell(
                                                        "input -d ${d.displayId} tap $tx $ty",
                                                        true, 30, null,
                                                    )
                                                }
                                                delay(500)
                                                grab()
                                            }
                                        }
                                    } else Modifier
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (shown != null) {
                                Image(
                                    shown.asImageBitmap(),
                                    contentDescription = "虚拟屏画面",
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            } else {
                                Text("正在取画面…", color = TextDim, fontSize = 12.sp)
                            }
                        }
                        JMonoHint(
                            if (shotAt > 0) "点画面 = 点那块屏的对应坐标 · 画面尺寸 ${bmp?.width}x${bmp?.height}"
                            else "等待第一次截图",
                        )
                    }
                }

                item {
                    JCard(bg = CardAlt) {
                        JChip("能力说明", AccentDeep, AccentSoft)
                        JHint(
                            "这块屏能截图、能读控件树、能按文字或控件 id 精确点击，" +
                                "主屏的焦点、触控、键盘都不会受影响。"
                        )
                        JHint("模型用法：ui_dump / ui_find / ui_action click_text 都加 display_id=${info!!.displayId}。")
                    }
                }

                // 隔离：禁通知 + 拒音频焦点。
                // 必须写明「按应用，不按屏幕」——这是 Android 的限制，不是实现偷懒。
                item {
                    JCard {
                        JCardTitle("隔离这个应用")
                        var isoOn by remember { mutableStateOf(false) }
                        var isoMsg by remember { mutableStateOf("") }
                        var isoPkg by remember { mutableStateOf("") }
                        // 已隔离列表必须放在 Compose state 里：
                        // isolatedList() 返回普通 List，改了也不会触发重组，
                        // 界面就会一直显示旧文案（点了还原但还写着"隔离中"）。
                        var isoList by remember { mutableStateOf(emptyList<String>()) }
                        JHint(
                            "开起来后：它发通知不会进你的通知栏；它抢音频焦点会被拒，" +
                                "不会打断你正在放的歌。"
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            OutlinedTextField(
                                value = isoPkg,
                                onValueChange = { isoPkg = it.trim() },
                                singleLine = true,
                                placeholder = { Text("包名，如 com.tencent.mm", fontSize = 12.sp, color = TextDim) },
                                textStyle = androidx.compose.ui.text.TextStyle(fontSize = 12.sp),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = Accent,
                                    unfocusedBorderColor = Line,
                                ),
                                modifier = Modifier.weight(1f),
                            )
                            Spacer(Modifier.width(8.dp))
                            JButton(
                                text = if (isoOn) "还原" else "隔离",
                                kind = if (isoOn) JBtn.Ghost else JBtn.Primary,
                                small = true,
                                enabled = !busy && isoPkg.isNotBlank(),
                            ) {
                                busy = true
                                scope.launch {
                                    val on = !isoOn
                                    val r = withContext(Dispatchers.IO) {
                                        runCatching { VirtualDisplayControl.setIsolation(rt, isoPkg, on) }
                                            .getOrElse { VirtualDisplayControl.IsolateResult(false, it.message ?: "失败") }
                                    }
                                    // 从持久化里读回真实列表，避免「点了还原但界面还显示隔离中」的状态漂移。
                                    // 注意 isolatedList() 返回的是普通 List，不会触发重组，
                                    // 所以必须落到 Compose state 上才会刷新文案。
                                    isoList = withContext(Dispatchers.IO) {
                                        runCatching {
                                            VirtualDisplayControl.refreshIsolated(rt)
                                            VirtualDisplayControl.isolatedList()
                                        }.getOrDefault(emptyList())
                                    }
                                    isoOn = isoPkg in isoList
                                    isoMsg = r.detail
                                    busy = false
                                }
                            }
                        }
                        if (isoMsg.isNotBlank()) JMonoHint(isoMsg, TextSub)
                        if (isoList.isNotEmpty()) {
                            JMonoHint("隔离中：${isoList.joinToString(", ")}")
                        }
                        JHint(
                            "注意：Android 的通知和音频是按「应用」管的，不按屏幕。" +
                                "所以你在主屏同时用同一个应用时，也会一起被禁通知。"
                        )
                        JHint("另外它挡不住应用自己出声——系统没有「只让某块屏静音」的开关，本机也没有分应用音量。")
                    }
                }

                // 比例无级调节：按真机比例起步，拖动即可改变这块屏的分辨率。
                // 走 VirtualDisplay.resize，屏上的应用不会被关掉（这点比销毁重建强）。
                item {
                    JCard {
                        JCardTitle("画面比例")
                        JHint("拖动即改分辨率，比例跟着变；屏上正在跑的应用不会被打断。")
                        var scale by remember(info!!.width) { mutableStateOf(info!!.width.toFloat()) }
                        val real = remember { realScreen() }
                        val maxW = (real.first * 1.2f).toInt().coerceAtLeast(1080)
                        JRangeRow(
                            title = "宽度（高度按真机比例自动算）",
                            value = scale,
                            valueRange = 360f..maxW.toFloat(),
                            onChange = { v ->
                                scale = v
                            },
                            valueText = "${scale.toInt()} px",
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            JButton("应用", kind = JBtn.Primary, small = true, enabled = !busy) {
                                val w = scale.toInt()
                                val h = (w * real.second.toFloat() / real.first).toInt()
                                applyScale(w, h)
                            }
                            Spacer(Modifier.width(8.dp))
                            JButton("跟随真机", kind = JBtn.Secondary, small = true, enabled = !busy) {
                                applyScale(real.first, real.second)
                            }
                        }
                        JMonoHint("当前 ${info!!.width}x${info!!.height} · 真机 ${real.first}x${real.second}")
                        if (msg.isNotBlank()) JMonoHint(msg, if (msg.contains("失败")) Danger else TextSub)
                    }
                }
            } else {
                item {
                    JCard(bg = CardAlt) {
                        JChip("提醒", TextSub, Card)
                        JHint(
                            "关闭虚拟屏时会先把那块屏上的任务清掉再销毁。" +
                                "否则系统会把那些任务搬到主屏，你正在用的界面会被突然顶掉。"
                        )
                    }
                }
            }
        }
    }

    if (pickerOpen) {
        var query by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { pickerOpen = false },
            title = { Text("选一个应用丢进虚拟屏", fontSize = 16.sp, fontWeight = FontWeight.SemiBold) },
            text = {
                Column {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        singleLine = true,
                        placeholder = { Text("搜应用名或包名", fontSize = 13.sp, color = TextDim) },
                        textStyle = androidx.compose.ui.text.TextStyle(fontSize = 13.sp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = Accent,
                            unfocusedBorderColor = Line,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    val hit = apps.filter {
                        query.isBlank() || it.first.contains(query, true) || it.second.contains(query, true)
                    }
                    if (hit.isEmpty()) {
                        JHint("没有匹配的应用（共 ${apps.size} 个可启动应用）")
                    }
                    LazyColumn(Modifier.heightIn(max = 380.dp)) {
                        // 每一项都必须是可点的整行：之前只画了文字没挂 clickable，
                        // 点上去毫无反应，等于这个弹窗只能看不能用。
                        items(hit) { (label, pkg) ->
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .clickable { launchPkg(pkg) }
                                    .padding(vertical = 10.dp),
                            ) {
                                Text(
                                    label,
                                    color = TextMain,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                                JMonoHint(pkg, singleLine = true)
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { pickerOpen = false }) { Text("取消") } },
        )
    }
}