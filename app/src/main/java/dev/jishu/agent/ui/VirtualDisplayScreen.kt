package dev.jishu.agent.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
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
import dev.jishu.agent.gui.VdLiveGate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * live 通道的轮询间隔。
 *
 * 必须明显小于一帧周期（PAGE 档 8fps = 125ms），否则消费端吃不满 daemon 推的帧。
 * 40ms → 一帧最多晚 40ms 被看到（平均 20ms）。
 * 代价是每秒 25 次「读 28 字节索引文件」：seq 没变时 liveFrame 直接返回 null，
 * 不会碰几 MB 的帧缓冲，可以忽略。
 */
private const val LIVE_POLL_MS = 40L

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
    /**
     * 上一帧的托管槽：用来「延迟一代回收」旧 Bitmap。
     *
     * 为什么不直接 recycle 刚被换下的那一张：`Image(asImageBitmap)` 的绘制发生在
     * RenderThread，Compose 记录更新到真正绘制之间隔着一帧。当帧回收会撞
     * "Canvas: trying to use a recycled bitmap" 直接崩。
     *
     * 也不指望 GC：16fps、1/3 下采样时一帧 1.1MB，不回收就是每秒 ~18MB 垃圾，
     * GC 会被追着跑，预览越久越卡。留一代刚好——Compose 最多持有当前帧，
     * 上一帧此刻已经没有任何绘制引用。
     *
     * 用数组而不是 mutableStateOf：这个槽不参与重组，没必要多触发一次。
     */
    val retired = remember { arrayOfNulls<Bitmap>(1) }
    /**
     * 连续取帧失败计数（跨重组保留）。
     *
     * 用数组而不是 mutableStateOf：它只被 grab() 读写、不参与任何渲染，
     * 做成 state 会让每次失败都触发一次无谓重组。
     */
    val shotFail = remember { intArrayOf(0) }
    var pickerOpen by remember { mutableStateOf(false) }
    var apps by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var appsLoading by remember { mutableStateOf(false) }
    // 预览框的实际尺寸（px）：点击坐标要按它和图片原尺寸换算
    var boxW by remember { mutableStateOf(0) }
    var boxH by remember { mutableStateOf(0) }

    val rt = remember { app.runtime() }

    suspend fun refreshList() {
        info = withContext(Dispatchers.IO) {
            // peekAny 而不是 list()：界面只用 displayId/尺寸/dpi（sfToken 没有任何地方读），
            // list() 每次都会顺带算 token，缓存未命中时进一次页面白付 ~222ms。
            runCatching { VirtualDisplayControl.peekAny(rt) }
                .getOrElse { null }
        }
    }

    /** 换帧的唯一入口：负责回收上一帧，别处不要再直接给 bmp 赋值。 */
    fun setFrame(nb: Bitmap) {
        val old = bmp
        bmp = nb
        if (old != null && old !== nb) {
            retired[0]?.recycle()
            retired[0] = old
        }
        shotAt = System.currentTimeMillis()
    }

    /**
     * 清空画面（关屏 / 改尺寸时用）。
     *
     * 必须连「延迟一代」那个槽一起回收：只把 bmp 置空的话，retired 里那张会一直
     * 挂在组合作用域上直到页面销毁，改几次尺寸就攒几张全尺寸位图。
     * 这里两张都是确定不再绘制的（界面已经走空态分支），可以立刻回收。
     */
    fun clearFrame() {
        /*
         * 只置空、不主动 recycle。
         *
         * 上一版这里写了 `retired[0]?.recycle()`，有崩溃风险：
         * clearFrame 由「关屏 / 改尺寸」触发，那是主线程上的按钮回调。
         * 此时 Compose 已经提交了「bmp = null」这帧的重组，但 RenderThread
         * 可能还在绘制**上一次**提交的图层——那张图层引用的正是被我们换下来的
         * bitmap。主线程此刻 recycle，RenderThread 下一帧就会撞
         * "Canvas: trying to use a recycled bitmap" 直接崩。
         *
         * 这个风险不值得为省两张大图去冒：clearFrame 是低频操作（关屏、改尺寸），
         * 一次漏回收两张 2MB 的位图，交给 GC 完全能处理；
         * 而崩溃是用户直接撞见的。高频路径（setFrame 每帧换图）仍然延迟一代回收，
         * 那里才是真正需要省的地方。
         */
        bmp = null
        retired[0] = null
        shotAt = 0L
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
     *
     * 另外：连续两次取不到帧就自动暂停刷新。
     * 心跳活着但 ImageReader 卡住（daemon 假活）时，alive() 是 true，
     * 每轮仍要白等 snapshotBitmap(6s) + snapshotViaFile(6s) = 12 秒，
     * 而外层 1.2 秒就来一次 —— 这跟「daemon 死掉」是同一个 ANR 场景，只是
     * 闸门判不出来。连续两次失败基本可以断定不是偶发抖动，此时停下比继续烧 IO 好。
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
            shotFail[0] = 0
            setFrame(out)
            return
        }
        // 计数放在 remember 的数组里：它不参与重组，没必要做成 state
        shotFail[0] += 1
        if (shotFail[0] >= 2) {
            auto = false
            msg = if (!VirtualDisplayControl.alive(rt))
                "daemon 已停止响应，已暂停自动刷新。可点「刷新」重试，或关掉虚拟屏重开。"
            else "连续取不到画面（daemon 在跑但不出帧），已暂停自动刷新。"
            shotFail[0] = 0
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
        if (out != null) setFrame(out)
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
        setFrame(r.second)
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
     * 有 live 通道就走 live（daemon 按 fps 推帧、App 直接读文件）；
     * live 不可用时退回「每 1.2 秒抓一帧」，保证任何情况下都有画面。
     *
     * 档位由 [VdLiveGate.Consumer] 决定，这个页面是 PAGE 档（8fps @ scale=2，
     * 720x1584）：实测 daemon CPU ~17%，与改前 6fps@scale3 的 ~16% 基本持平，
     * 换来帧率 +33%、像素 2.25 倍（用户：「开销得保持，流畅度也得保持，清晰度别太差」）。
     * 静止屏不产帧（OWN_CONTENT_ONLY 下 SurfaceFlinger 不合成）、离开页面即关，
     * 所以这笔开销只在「画面真在变」时发生。
     *
     * 关键点：live 开启/关闭必须在切屏、切自动刷新、离开页面时都配对执行，
     * 否则 daemon 会一直按帧率往闪存写裸帧，既耗电又伤存储。
     * 这些配对都由 [VdLiveGate] 的登记表管（acquire/release 成对）。
     */
    LaunchedEffect(info?.displayId, auto) {
        val d = info ?: return@LaunchedEffect
        if (!auto) return@LaunchedEffect
        var held = false
        try {
            // 走全局闸门：与对话页小窗共用引用计数，避免「小窗放大跳过来」时
            // 旧页关命令后到、把新页刚开的推帧关掉（表现成新页一直等待画面）。
            held = withContext(Dispatchers.IO) {
                runCatching { VdLiveGate.acquire(rt, VdLiveGate.Consumer.PAGE) }.getOrDefault(false)
            }
            if (held) {
                liveSeq = -1L  // 换屏后帧序号重置
                grab()         // 首帧兜底
                /*
                 * 轮询间隔必须**明显小于**一帧周期，不能按「拿到帧才快、没帧就慢」来分档。
                 *
                 * PAGE 档 8fps = 125ms 一帧。之前写成 got→60ms / !got→140ms：
                 *   t=0 拿到帧→睡60 → t=60 没新帧→睡140 → t=200 才读到 125ms 那帧
                 * 结果消费端被锁在 5fps，daemon 明明推了 8 帧只吃到 5 帧。
                 * （那段注释里「120ms → 6~7fps」也是同一个坑。）
                 *
                 * 现在固定 40ms 查一次：一帧最多晚 40ms 被看到（平均 20ms），
                 * 8fps 能完整吃掉。代价是每秒 25 次「读 28 字节索引文件」——
                 * seq 没变时 liveFrame 直接返回 null，不会去碰几 MB 的帧缓冲，
                 * 所以这笔开销可以忽略（App 进程实测 CPU 2~4%）。
                 */
                while (auto) {
                    grabLive()
                    delay(LIVE_POLL_MS)
                }
            } else {
                // live 不可用（老 daemon / 文件未就绪）：退回命令轮询
                while (auto) {
                    grab()
                    delay(1200)
                }
            }
        } finally {
            if (held) VdLiveGate.release(rt, VdLiveGate.Consumer.PAGE)
        }
    }
    // 关推帧统一由 VdLiveGate.release 在 finally 里做；这里不再裸线程 setLive(0)，
    // 否则切页时与另一页的 acquire 竞态，谁后到谁说了算。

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
            clearFrame()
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
            clearFrame()
            busy = false
            msg = if (r.startsWith("ok")) "画面尺寸已改为 ${w}x$h" else "改尺寸失败：$r"
        }
    }

    fun loadApps() {
        /*
         * 卡顿主因（实测本机 465 个包 / 只有 87 个可启动）：
         * 上一版是 getInstalledApplications(0) 拿 465 条，再对**每一条**调
         * getLaunchIntentForPackage —— 那是 465 次 intent 解析，几百毫秒起步，
         * 而且扫完才 pickerOpen = true。用户点「选应用」后要盯着空屏等，
         * 体感就是「点了卡一下才出弹窗」。
         *
         * 现在三处一起改：
         *  1. queryIntentActivities(MAIN/LAUNCHER) 一次 binder 拿回 87 条，不做无效解析；
         *  2. 弹窗立刻打开显示「正在读取…」，不等扫描；
         *  3. 结果按进程缓存，第二次点开直接显示，零等待。
         */
        if (VdAppsCache.list.isNotEmpty()) {
            apps = VdAppsCache.list
            pickerOpen = true
            return
        }
        pickerOpen = true
        appsLoading = true
        scope.launch {
            val list = withContext(Dispatchers.IO) { queryLaunchableApps(app.ctx) }
            apps = list
            VdAppsCache.list = list
            appsLoading = false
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
            /*
             * 原来固定 delay(1200) 再抓帧：选完应用要干等 1.2 秒按钮才恢复，
             * 是「选应用卡顿」的另一半。live 循环本来就会持续刷新，这里只需要
             * 给 Activity 启动留一点时间抓个首帧兜底，500ms 足够。
             */
            delay(500)
            grab()
            busy = false
            msg = if (err == null) "已在那块屏上启动 $pkg" else "启动失败：$err"
        }
    }

    Column(Modifier.fillMaxSize()) {
        JHeader(
            title = "虚拟屏",
            titleSize = 15.sp,
            titleWeight = FontWeight.SemiBold,
            titleColor = TextMain,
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
                        /*
                         * 手势用 pointerInput(Unit) + rememberUpdatedState 取最新值。
                         *
                         * 为什么不能把 shown / boxW / boxH 放进 key：preview 每帧换一张新
                         * Bitmap，key 跟着变，PointerInputScope 会被整个重建。16fps 下就是
                         * 每秒重建 16 次手势识别器（每次都要重新挂 suspend 协程 + hit 检测链），
                         * 纯属白烧。这些值只需要在「手指抬起那一刻」读一次，包进
                         * rememberUpdatedState 就能既不重建、也不读到旧帧。
                         *
                         * 顺带去掉了原先的 `if (shown != null)`：那时第一帧到达会让 Modifier
                         * 链整体换一次，现在手势常驻，判空放在回调里。
                         */
                        val curBmp = rememberUpdatedState(shown)
                        val curDisplay = rememberUpdatedState(info?.displayId)
                        val curInfo = rememberUpdatedState(info)
                        val curW = rememberUpdatedState(boxW)
                        val curH = rememberUpdatedState(boxH)
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 180.dp, max = 420.dp)
                                .background(Color(0xFF14161A), RoundedCornerShape(10.dp))
                                .onSizeChanged { boxW = it.width; boxH = it.height }
                                .pointerInput(Unit) {
                                    /*
                                     * 手势：点 → tap；按住拖 → swipe。
                                     *
                                     * 原来只有 detectTapGestures：手指一动就判成「不是 tap」，
                                     * 整次手势直接丢掉 —— 所以在预览里滑不动聊天记录。
                                     * （用户实测：虚拟屏里往下滑没反应，只有点能用。）
                                     * 这里改成自己接 awaitEachGesture：按下后盯位移，
                                     * 超过 touchSlop 算拖动（抬手发 swipe），没超过算点（发 tap）。
                                     *
                                     * 坐标换算与点击那版同一套：触点 = 框内坐标 →
                                     * 除以缩放比得图片坐标 → 乘 (屏宽/图宽) 得真实像素。
                                     * 必须乘回去 —— 1438 之前漏了这步，落点偏到左上角。
                                     */
                                    val slop = viewConfiguration.touchSlop
                                    awaitEachGesture {
                                        val down = awaitFirstDown(requireUnconsumed = false)
                                        val did = curDisplay.value
                                        val img = curBmp.value
                                        val bw = curW.value
                                        val bh = curH.value
                                        if (did == null || img == null || bw <= 0 || bh <= 0) {
                                            // 还没有画面：这次手势不消费，等它自然收尾
                                            waitForUpOrCancellation()
                                            return@awaitEachGesture
                                        }
                                        val s = minOf(bw.toFloat() / img.width, bh.toFloat() / img.height)
                                        val ox = (bw - img.width * s) / 2f
                                        val oy = (bh - img.height * s) / 2f
                                        val info0 = curInfo.value
                                        val realW = info0?.width?.takeIf { it > 0 } ?: img.width
                                        val realH = info0?.height?.takeIf { it > 0 } ?: img.height
                                        /**
                                         * 框内坐标 → 屏上真实像素。
                                         *
                                         * [clamp] 区分两种用法：**点击**落在黑边（letterbox）里就该丢弃
                                         * （返回 null，不然会点到画外）；**拖动**的终点经常滑出图外，
                                         * 那时要钳到屏内继续滑，不能因为「超出图片」就整条手势不发。
                                         */
                                        fun toScreen(o: Offset, clamp: Boolean): Pair<Int, Int>? {
                                            val px = (o.x - ox) / s
                                            val py = (o.y - oy) / s
                                            if (!clamp && (px < 0 || py < 0 || px > img.width || py > img.height)) {
                                                return null
                                            }
                                            return (px * realW / img.width).toInt().coerceIn(0, realW - 1) to
                                                (py * realH / img.height).toInt().coerceIn(0, realH - 1)
                                        }
                                        val startPos = down.position
                                        var lastPos = startPos
                                        var dragged = false
                                        var cancelled = false
                                        var upTime = down.uptimeMillis
                                        /*
                                         * 必须把每一次移动 consume 掉，否则外层 LazyColumn
                                         * 会抢走这条 drag 去滚整个虚拟屏页面 ——
                                         * 表现就是「在预览上往下滑，虚屏里的聊天记录没动，
                                         * 页面自己滚了一下」。预览区内的手势归预览。
                                         */
                                        down.consume()
                                        while (true) {
                                            val ev = awaitPointerEvent()
                                            val ch = ev.changes.firstOrNull { it.id == down.id }
                                            /*
                                             * 指针从 changes 里消失 = 这次手势被系统取消了
                                             * （屏幕边缘返回手势截走、来电/通知盖上来等）。
                                             * 必须标 cancelled 并**什么都不发**：
                                             * 原来这里直接 break，dragged 还是 false，
                                             * 于是走到 else 分支发了一次 tap ——
                                             * 用户只是从边缘划了一下，虚屏里却莫名点了一下。
                                             */
                                            if (ch == null) {
                                                cancelled = true
                                                break
                                            }
                                            lastPos = ch.position
                                            upTime = ch.uptimeMillis
                                            if (!ch.pressed) break
                                            ch.consume()
                                            if (!dragged && (lastPos - startPos).getDistance() > slop) {
                                                dragged = true
                                            }
                                        }
                                        if (cancelled) return@awaitEachGesture
                                        if (dragged) {
                                            val a = toScreen(startPos, clamp = true) ?: return@awaitEachGesture
                                            val b = toScreen(lastPos, clamp = true) ?: return@awaitEachGesture
                                            if (a == b) return@awaitEachGesture
                                            // 时长用真实手势耗时，夹到 80..800ms：
                                            // 太短系统当成 fling 会滑飞，太长像卡住
                                            val dur = (upTime - down.uptimeMillis).coerceIn(80L, 800L)
                                            scope.launch {
                                                withContext(Dispatchers.IO) {
                                                    rt.shell(
                                                        "input -d $did swipe ${a.first} ${a.second} " +
                                                            "${b.first} ${b.second} $dur",
                                                        true, 30, null,
                                                    )
                                                }
                                            }
                                        } else {
                                            val p = toScreen(startPos, clamp = false) ?: return@awaitEachGesture
                                            scope.launch {
                                                withContext(Dispatchers.IO) {
                                                    rt.shell("input -d $did tap ${p.first} ${p.second}", true, 30, null)
                                                }
                                                // 不在这里 sleep+grab：live 通道自己会推新帧，
                                                // 这里再抓一次只会跟推帧抢 ImageReader（表现为掉帧）。
                                            }
                                        }
                                    }
                                },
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
                                /*
                                 * 虚拟屏现在用 OWN_CONTENT_ONLY：没往这块屏投应用时
                                 * SurfaceFlinger 不产帧，daemon 拿不到画面会返回 noframe。
                                 * 这里给一张明确的状态占位，而不是黑底上一句含糊的
                                 * 「正在取画面」——那会让人以为预览坏了。
                                 */
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Center,
                                ) {
                                    Icon(
                                        Icons.Filled.Refresh,
                                        contentDescription = null,
                                        tint = AccentDeep,
                                        modifier = Modifier.size(32.dp),
                                    )
                                    Spacer(Modifier.height(10.dp))
                                    Text(
                                        "虚拟屏已就绪",
                                        color = Color(0xFFECEEF1),
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        "往这块屏启动应用后，画面会显示在这里",
                                        color = Color(0xFF9AA1AA),
                                        fontSize = 13.sp,
                                    )
                                    Spacer(Modifier.height(10.dp))
                                    JChip("点右上角刷新可重试", AccentDeep, AccentSoft)
                                }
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
                                placeholder = { Text("包名，如 com.tencent.mm", fontSize = 13.sp, color = TextDim) },
                                textStyle = androidx.compose.ui.text.TextStyle(fontSize = 13.sp),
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
            containerColor = Card,
            title = { Text("选一个应用丢进虚拟屏", fontSize = 17.sp, fontWeight = FontWeight.SemiBold) },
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
                    if (appsLoading && apps.isEmpty()) {
                        JHint("正在读取应用列表…")
                    } else if (hit.isEmpty()) {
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

/**
 * 可启动应用列表缓存（进程内）。
 *
 * 应用列表基本不变，每次点开「选应用」都重扫一遍纯属白等。
 * 装在 object 里而不是 composable 的 remember：页面切走再回来 remember 会丢，
 * 而用户恰恰是「开屏→选应用→退出→再进来选第二个」这个序列最频繁。
 */
internal object VdAppsCache {
    var list: List<Pair<String, String>> = emptyList()
}

/**
 * 只查 LAUNCHER 入口。
 *
 * 比 getInstalledApplications + 逐个 getLaunchIntentForPackage 便宜一个量级：
 * 前者一次 binder 调用直接返回系统已解析好的启动入口（本机 87 条），
 * 后者要拿全量 465 个包再逐条做 intent 解析，绝大多数是系统服务、根本不可启动。
 */
internal fun queryLaunchableApps(ctx: android.content.Context): List<Pair<String, String>> {
    val pm = ctx.packageManager
    val intent = android.content.Intent(android.content.Intent.ACTION_MAIN)
        .addCategory(android.content.Intent.CATEGORY_LAUNCHER)
    @Suppress("DEPRECATION")
    val hits = pm.queryIntentActivities(intent, 0) ?: return emptyList()
    val seen = HashSet<String>(hits.size)
    val out = ArrayList<Pair<String, String>>(hits.size)
    for (ri in hits) {
        val pkg = ri.activityInfo?.packageName ?: continue
        // 同一个应用可能有多个启动入口（分身/快捷方式），按包名去重
        if (!seen.add(pkg)) continue
        val label = runCatching { ri.loadLabel(pm).toString() }.getOrDefault("")
        if (label.isNotBlank()) out.add(label to pkg)
    }
    out.sortBy { it.first }
    return out
}
