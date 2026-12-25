package dev.jishu.agent.gui

import dev.jishu.agent.core.ToolRuntime
import android.graphics.Bitmap
import android.net.LocalSocket
import android.net.LocalSocketAddress
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream

/**
 * 虚拟屏控制层：工具（vdisplay）与界面页共用同一套实现。
 *
 * 实现是 ROOT 常驻进程（app_process 跑 VdDaemon）+ PUBLIC VirtualDisplay，
 * 取代早期的 `settings put global overlay_display_devices`。
 *
 * 为什么必须换（实机验证 + AOSP 源码确认）：
 *  - overlay 那套创建的是 TYPE_OVERLAY 屏，AccessibilityManagerService.isValidDisplay()
 *    对 TYPE_OVERLAY 硬编码 return false，所以那类屏**永远读不到控件树**；
 *    而且它会在主屏画一个带标题的预览窗（"叠加视图 #1：1280x720，160 dpi"），关不掉。
 *  - PUBLIC 的 VirtualDisplay（TYPE_VIRTUAL 且不带 FLAG_PRIVATE）能通过该校验：
 *    实测 dumpsys accessibility 出现 "2 valid displays: 0, 69"，
 *    ui_dump display_id=69 能读到完整节点树，ui_action click_text 也能直接点。
 *    且它不创建任何可见窗口，主屏上那行悬浮字自然消失。
 *
 * 通信（v2 改动，P0 性能重写）：
 *  - 首选 unix abstract socket（名字 [SOCK_NAME]），由 App 直连：
 *    App 是普通应用进程，连 socket 不需要 root，单次往返 <5ms。
 *  - 兜底是同一目录下的 cmd/result 文件通道（带自增序号）：纯文件 IO，
 *    两侧都不 fork su，即使 socket 被 SELinux 拦也还能用。
 *  - 两条通道都**不再每次命令 fork 一个 su**。旧实现每条命令要 3~8 次
 *    `su -c cat/printf/rm`，这是预览卡、操作慢的真正原因；
 *    daemon 侧取帧本身只要 30~46ms，时间全耗在 fork 上。
 *
 * 通信目录放在 App 私有目录（[dirOf]），不再用 /data/local/tmp：
 * 实测 2026-11-30 13:12 系统把整个 /data/local/tmp/jishu_vd 抹掉了，
 * daemon、dex、日志一起消失，表现就是"虚拟屏突然没了、还关不掉"。
 */
object VirtualDisplayControl {

    /** daemon 的 abstract socket 名（两侧必须一致）。 */
    private const val SOCK_NAME = "jishu-vd-sock"

    private const val STATUS_FILE = "status"
    private const val CMD_FILE = "cmd"
    private const val RESULT_FILE = "result"
    private const val LOG_FILE = "daemon.log"
    private const val ISO_FILE = "isolation.json"

    /** daemon 每次启动重新生成的握手令牌（见 VdDaemon 的 authToken）。 */
    private const val TOKEN_FILE = "token"

    /** 心跳超时：daemon 每 500ms 刷新一次，超过这个时长没更新就当它死了。 */
    private const val HEARTBEAT_TIMEOUT_MS = 8000L

    /**
     * 通信目录（App 私有）。每次按 filesDir 现算，避免进程重启后拿到旧路径。
     *
     * 权限必须是 0700：daemon 是 root，能截屏能建虚屏 —— 任何能写这个目录的进程
     * 都能控它（F-01 的残留面）。实测该目录一直是 drwxrwxrwx（mkdir 继承的 umask）。
     * 目录收到 0700 之后，token 文件即便保留 644（App 要读它）也出不去：
     * 别的应用连目录都进不来。
     */
    fun dirOf(rt: ToolRuntime): File = File(rt.filesDir, "jishu_vd").apply {
        mkdirs()
        // 0700 = 448。App 自己有 rwx，daemon 是 root 不受限（读写照样通）
        runCatching { android.system.Os.chmod(absolutePath, 448) }
    }

    /** 虚拟屏状态。displayId=-1 表示没开。 */
    data class Info(
        val displayId: Int,
        val width: Int,
        val height: Int,
        val dpi: Int,
        /** 截图用的 SurfaceFlinger token（screencap -d 需要它；走 daemon 取帧则不需要） */
        val sfToken: Long? = null,
    )

    data class DestroyResult(val ok: Boolean, val message: String)
    data class IsolateResult(val ok: Boolean, val detail: String)

    private data class Reply(val line: String, val body: ByteArray? = null) {
        val ok: Boolean get() = line.startsWith("ok")
    }

    // ------------------------------------------------------------------ 状态

    /**
     * 读 status 文件判断 daemon 是否活着。
     *
     * 直接 File 读，不走 shell：App 与 daemon 共享同一个私有目录，
     * 这里一次 su 都不需要（旧实现读一次心跳就要 fork 一个 su）。
     */
    fun status(rt: ToolRuntime): String? {
        val f = File(dirOf(rt), STATUS_FILE)
        if (!f.isFile) return null
        val s = runCatching { f.readText().trim() }.getOrNull().orEmpty()
        if (s.isEmpty()) return null
        // 心跳超过阈值就当它死了（daemon 每 500ms 刷新）
        val ts = s.split(" ").lastOrNull()?.toLongOrNull() ?: return s
        if (System.currentTimeMillis() - ts > HEARTBEAT_TIMEOUT_MS) return null
        return s
    }

    /** daemon 进程是否在（心跳活着才算）。 */
    fun alive(rt: ToolRuntime): Boolean = status(rt) != null

    /** 当前虚拟屏列表（目前只支持一块，接口留成 List 便于以后扩）。 */
    fun list(rt: ToolRuntime): List<Info> {
        val st = status(rt) ?: return emptyList()
        val p = st.split(" ")
        if (!st.startsWith("running")) return emptyList()
        val displayId = p.getOrNull(2)?.toIntOrNull() ?: return emptyList()
        if (displayId < 0) return emptyList()
        val w = p.getOrNull(3)?.toIntOrNull() ?: 0
        val h = p.getOrNull(4)?.toIntOrNull() ?: 0
        val dpi = p.getOrNull(5)?.toIntOrNull() ?: 0
        return listOf(Info(displayId, w, h, dpi, cachedToken(rt, displayId)))
    }

    /**
     * 只读心跳拿指定屏的信息，**不计算 sfToken**。
     *
     * [list] 会顺带算 token（缓存未命中时是两次 dumpsys，实测 ~222ms），
     * 而 daemon 直出截图这条路径根本用不到 token，不该为它付这笔钱。
     */
    fun peekDisplay(rt: ToolRuntime, displayId: Int): Info? {
        val st = status(rt) ?: return null
        if (!st.startsWith("running")) return null
        val p = st.split(" ")
        val id = p.getOrNull(2)?.toIntOrNull() ?: return null
        if (id != displayId) return null
        return Info(
            displayId = id,
            width = p.getOrNull(3)?.toIntOrNull() ?: 0,
            height = p.getOrNull(4)?.toIntOrNull() ?: 0,
            dpi = p.getOrNull(5)?.toIntOrNull() ?: 0,
        )
    }

    /**
     * 只读心跳拿「当前那块虚拟屏」，不校验 displayId、也不算 sfToken。
     *
     * 给 vdisplay resize / launch 这类「只知道要一块屏、不知道 id」的调用用：
     * 它们要的是 displayId/尺寸/dpi，用 list() 会白付两次 dumpsys（~222ms）。
     */
    fun peekAny(rt: ToolRuntime): Info? {
        val st = status(rt) ?: return null
        if (!st.startsWith("running")) return null
        val p = st.split(" ")
        val id = p.getOrNull(2)?.toIntOrNull() ?: return null
        if (id < 0) return null
        return Info(
            displayId = id,
            width = p.getOrNull(3)?.toIntOrNull() ?: 0,
            height = p.getOrNull(4)?.toIntOrNull() ?: 0,
            dpi = p.getOrNull(5)?.toIntOrNull() ?: 0,
        )
    }

    /**
     * SurfaceFlinger token 缓存。
     *
     * 取一次要跑两次 dumpsys（display + SurfaceFlinger，合计 ~120ms），
     * 而 token 在一屏生命周期内不会变，所以缓存起来按需失效。
     *
     * 必须是 ConcurrentHashMap：list()（IO 线程）与 captureTo / tokenFor（工具线程）
     * 会并发读写。普通 HashMap 并发 put 在扩容时可能形成环形链表，
     * 表现为一次 get 把 CPU 打满、线程卡死且没有任何异常——最难查的那种。
     */
    private val tokenCache = java.util.concurrent.ConcurrentHashMap<Int, Pair<Long, Long>>() // displayId -> (token, atMs)

    private fun cachedToken(rt: ToolRuntime, displayId: Int): Long? {
        val now = System.currentTimeMillis()
        tokenCache[displayId]?.let { (t, at) -> if (now - at < 30_000L) return t }
        val t = sfTokenOf(rt, displayId) ?: return null
        tokenCache[displayId] = t to now
        return t
    }

    /** displayId → SurfaceFlinger display token（screencap 兜底路径才需要）。 */
    fun sfTokenOf(rt: ToolRuntime, displayId: Int): Long? {
        val disp = rt.shell("dumpsys display", true, 40, null).stdout
        if (disp.isBlank()) return null
        val name = VirtualDisplay.parseNames(disp)[displayId] ?: return null
        val sf = rt.shell("dumpsys SurfaceFlinger", true, 40, null).stdout
        if (sf.isBlank()) return null
        return VirtualDisplay.parseSfVirtualTokens(sf).firstOrNull { it.second == name }?.first
    }

    /**
     * 带 30 秒缓存的 token 查询。对外只暴露这一个，别让调用方自己去跑 dumpsys。
     *
     * 为什么必须公开：截图工具（UiTools）原先自己抄了一份一模一样的 sfTokenOf，
     * 两份实现各自跑 dumpsys display(96KB) + dumpsys SurfaceFlinger(389KB)，
     * 每次截图白付 ~222ms。token 在一屏生命周期内不变，缓存完全安全。
     */
    fun tokenFor(rt: ToolRuntime, displayId: Int): Long? = cachedToken(rt, displayId)

    // ------------------------------------------------------------------ 通道

    /**
     * 与 daemon 的持久连接。
     *
     * 复用同一条 socket：连一次 ~1ms，但每帧都重连就没意义了。
     * 请求/响应整体串行（同一个锁），因为回复没有 id 字段，
     * 并发发两条会互相串话；虚拟屏场景本来就是串行操作，不值得为并发加协议。
     */
    private val connLock = Any()
    private var sock: LocalSocket? = null
    private var sockIn: InputStream? = null
    private var sockOut: OutputStream? = null

    /**
     * socket 失败负缓存。
     *
     * 实测本机 untrusted_app 域连不上 root(ksu) 域的 abstract socket，
     * 每连必失败。原实现每条命令都会先试一次 connect —— 一次失败要几十毫秒，
     * 预览/批量操作时这笔开销会叠加起来。
     *
     * 所以失败后一段时间内直接走文件通道；过期后再试一次，
     * 这样用户以后换了设备或 ROM 策略变化，socket 还能自动恢复。
     */
    @Volatile
    private var sockDeadUntil = 0L
    private const val SOCK_RETRY_MS = 60_000L

    private fun openSocket(rt: ToolRuntime): Boolean {
        if (sockIn != null) return true
        if (System.currentTimeMillis() < sockDeadUntil) return false
        // 握手令牌：daemon 启动时随机生成、写到私有目录的 token 文件（root 建，但
        // writeText 里 setReadable(true,false) 设了全局可读，App 能读到）。
        // 没有 token 就不必连了 —— 连上也会被 `err auth required` 拒掉。
        val token = runCatching { File(dirOf(rt), "token").readText().trim() }.getOrNull().orEmpty()
        if (token.isEmpty()) {
            sockDeadUntil = System.currentTimeMillis() + SOCK_RETRY_MS
            return false
        }
        val ok = runCatching {
            val s = LocalSocket()
            s.connect(LocalSocketAddress(SOCK_NAME, LocalSocketAddress.Namespace.ABSTRACT))
            s.soTimeout = 15000
            val inp = s.inputStream
            val out = s.outputStream
            // 第一条必须是 auth <token>，daemon 校验通过才回 ok auth
            out.write(("auth $token\n").toByteArray(Charsets.UTF_8))
            out.flush()
            val reply = readLine(inp)?.trim().orEmpty()
            if (!reply.startsWith("ok auth")) {
                runCatching { s.close() }
                return@runCatching false
            }
            sock = s
            sockIn = inp
            sockOut = out
            true
        }.getOrDefault(false)
        if (!ok) sockDeadUntil = System.currentTimeMillis() + SOCK_RETRY_MS
        return ok
    }

    /**
     * 关掉 socket 连接。
     *
     * 必须持 connLock：send() 里是「val out = sockOut; val inp = sockIn」取本地引用后
     * 再读写。若 killStrayDaemons 在锁外把字段置 null 并 close，另一线程正拿着旧引用
     * 往已关闭的流里写，得到的是 SocketException → 白跑一次 socket 失败再回落文件通道，
     * 还会把 sockDeadUntil 之外的状态搅乱。synchronized 可重入，send() 内部调用它安全。
     */
    private fun closeSocket() {
        synchronized(connLock) {
            runCatching { sockIn?.close() }
            runCatching { sockOut?.close() }
            runCatching { sock?.close() }
            sock = null
            sockIn = null
            sockOut = null
        }
    }

    /** 从流里读一行（\n 结尾）。行都很短，逐字节读足够快，且不会像 BufferedReader 那样预读缓冲。 */
    private fun readLine(input: InputStream): String? {
        val sb = StringBuilder()
        while (sb.length < 512) {
            val c = input.read()
            if (c < 0) return if (sb.isEmpty()) null else sb.toString()
            if (c == '\n'.code) return sb.toString()
            if (c != '\r'.code) sb.append(c.toChar())
        }
        return null
    }

    /**
     * 发一条命令并取回复。
     *
     * 优先 socket；连不上就回落到文件通道。两条路的返回值语义完全一致。
     */
    private fun send(rt: ToolRuntime, cmd: String, waitMs: Long = 4000, wantBody: Boolean = false): Reply {
        synchronized(connLock) {
            if (openSocket(rt)) {
                val out = sockOut
                val inp = sockIn
                if (out != null && inp != null) {
                    val r = runCatching {
                        out.write((cmd + "\n").toByteArray(Charsets.UTF_8))
                        out.flush()
                        val line = readLine(inp) ?: return@runCatching Reply("err no reply")
                        var body: ByteArray? = null
                        if (wantBody && line.startsWith("ok")) {
                            // 二进制体长度写在回复行最后一段
                            val len = line.trim().split(" ").lastOrNull()?.toIntOrNull() ?: 0
                            if (len > 0) {
                                val buf = ByteArray(len)
                                var off = 0
                                while (off < len) {
                                    val n = inp.read(buf, off, len - off)
                                    if (n <= 0) break
                                    off += n
                                }
                                body = if (off == len) buf else null
                            }
                        }
                        Reply(line.trim(), body)
                    }.getOrElse { Reply("err ${it.message ?: it.javaClass.simpleName}") }
                    // 传输层失败才重连，业务层的 "err xxx" 不动连接
                    if (r.line.startsWith("err ") && (r.line.contains("Broken pipe") || r.line.contains("no reply")
                            || r.line.contains("Socket closed") || r.line.contains("reset"))) {
                        closeSocket()
                    } else {
                        return r
                    }
                }
            }
            /*
             * 文件通道必须在**同一把锁里**，不能落在 synchronized 外面。
             *
             * 两条命令共用同一个 cmd 文件：A 写完 payload、还在等 result 时，
             * B 进来把同一个文件覆盖成自己的 payload，A 就永远等不到自己的序号
             * （只能白等满 waitMs 报 timeout），B 也可能读到 A 的结果。
             * 旧代码把 sendViaFile 放在锁外，等于把这条竞态留给了「socket 不可用时」
             * ——而本机实测 socket 正是连不上（untrusted_app 连不了 ksu 域的 abstract socket），
             * 也就是说线上跑的一直是这条没保护的路径。
             */
            return sendViaFile(rt, cmd, waitMs)
        }
    }

    /**
     * 上一条命令用掉的序号。见 [nextSeq]。
     */
    private var lastIssuedSeq = 0L

    /**
     * 生成下一条命令的序号。
     *
     * 为什么用「当前毫秒 + 进程内单调保护」而不是从 0 起自增：
     * daemon 只跳过「与上一条完全相同」的序号（`seq == lastSeq` → 静默丢弃，不执行不回写），
     * 而 daemon 的 lastSeq **跨 App 进程重启存活**。App 侧若从 1 起算，
     * 重启后的第一条命令就会撞上上一轮的 #1 被丢掉——实测复现过：
     * App 读到上一轮残留的 result 误判成功（destroy 报「已关闭」实际没执行），
     * 或者白等满超时报 err timeout。时间戳跨重启必然不同；
     * 进程内同毫秒连发时用 lastIssuedSeq+1 兜底，保证严格递增、永不与上一条相等。
     */
    private fun nextSeq(): Long {
        var t = System.currentTimeMillis()
        if (t <= lastIssuedSeq) t = lastIssuedSeq + 1
        lastIssuedSeq = t
        return t
    }

    /**
     * 文件通道兜底。
     *
     * daemon 轮询 cmd 文件，看到新序号就执行并把结果写成 "#<seq> <reply>"。
     * 这里只认自己那个序号，所以绝不会把上一条的 "ok" 当成本条的成功
     * （旧实现靠删 result 文件规避，一旦删除失败就误判）。
     *
     * cmd 必须由 App 创建：实测 daemon 以 root 建的 cmd 是 644/owner root，
     * App 在 untrusted_app 域根本写不进去（Permission denied），通道直接废掉。
     * 所以 daemon 侧不再创建也不删除 cmd；万一这里遇到不可写的旧 cmd，
     * 删掉重建一次即可（App 对这个目录有写权限）。
     */
    private fun sendViaFile(rt: ToolRuntime, cmd: String, waitMs: Long): Reply {
        val dir = dirOf(rt)
        // 序号见 nextSeq()：时间戳派生，跨 App 重启也不会与 daemon 记住的上一条相同
        val mySeq = nextSeq()
        val cmdFile = File(dir, CMD_FILE)
        val resFile = File(dir, RESULT_FILE)
        /*
         * 文件通道也要带令牌。
         *
         * daemon 是 root，能截屏能建虚屏；1432 只给 socket 加了 uid + token 校验，
         * 漏了这条路（startFileChannel 直接读 dir/cmd 就执行）。任何能写这个文件的
         * 进程都能控它 —— 而 files/jishu_vd 实测是 drwxrwxrwx。
         * 现在 payload 变成 `#<seq> auth:<token> <cmd>`，daemon 侧对不上就回 err 不执行。
         *
         * token 文件没有（daemon 还没起过/旧版 daemon）→ 直接失败，让它走上层重起逻辑，
         * 不要发一条注定被拒的明文命令下去。
         */
        val token = runCatching { File(dir, TOKEN_FILE).readText().trim() }.getOrNull().orEmpty()
        if (token.isEmpty()) return Reply("err no token")
        val payload = "#$mySeq auth:$token $cmd"
        val wrote = runCatching {
            cmdFile.writeText(payload)
            cmdFile.setReadable(true, false)
        }.isSuccess
        if (!wrote) {
            // 旧 cmd 可能是 root 建的、不可写：删掉重建
            runCatching { cmdFile.delete() }
            runCatching {
                cmdFile.writeText(payload)
                cmdFile.setReadable(true, false)
            }
        }
        val prefix = "#$mySeq "
        val deadline = System.currentTimeMillis() + waitMs
        while (System.currentTimeMillis() < deadline) {
            Thread.sleep(10)
            val s = runCatching { resFile.readText().trim() }.getOrNull().orEmpty()
            if (s.startsWith(prefix)) return Reply(s.removePrefix(prefix).trim())
        }
        return Reply("err timeout")
    }

    // ------------------------------------------------------------------ daemon 生命周期

    /**
     * daemon 日志（启动失败时给用户看真实原因）。
     *
     * 只取最后几行、且优先挑真正像错误的那些行。
     * 原来直接 takeLast(20) 全塞进界面，用户看到的是满屏时间戳与启动信息，
     * 真正的原因（比如 "boot failed: ..."）反而被淹没了。
     */
    fun daemonLog(rt: ToolRuntime): String =
        runCatching {
            val lines = File(dirOf(rt), LOG_FILE).readText().lines().filter { it.isNotBlank() }
            if (lines.isEmpty()) return@runCatching ""
            // 优先取带失败关键字的行，没有就退回最后几行
            val bad = lines.filter {
                val s = it.lowercase()
                s.contains("fail") || s.contains("error") || s.contains("exception") ||
                    s.contains("unavailable") || s.contains("denied") || s.contains("cannot")
            }
            val pick = if (bad.isNotEmpty()) bad.takeLast(4) else lines.takeLast(4)
            // 去掉行首的时间戳（19 位毫秒值），只留可读内容
            pick.joinToString("\n") { it.replaceFirst(Regex("""^\d{10,}\s*"""), "") }
        }.getOrDefault("")

    /** 一行版 daemon 状态，用于错误提示（不刷屏）。 */
    fun daemonBrief(rt: ToolRuntime): String {
        val st = status(rt) ?: return "daemon 未响应（心跳超时）"
        val p = st.split(" ")
        val pid = p.getOrNull(1) ?: "?"
        return "daemon pid=$pid 状态=" + (p.getOrNull(0) ?: "?") + " displayId=" + (p.getOrNull(2) ?: "?")
    }

    /**
     * 协议版本：必须与 VdDaemon.java 里的 PROTO 常量一致。
     *
     * 为什么需要：daemon 是独立进程，App 升级后旧的 daemon 可能还活着。
     * 如果不校验版本，App 会直接复用旧 daemon，而旧 daemon 不认识新命令
     * （实测踩过：新逻辑全都"没生效"，因为跑的还是上一版 daemon）。
     *
     * v4：daemon 的 FLAGS 由 AUTO_MIRROR(16) 改为 OWN_CONTENT_ONLY(8)。改行为必须升版本，
     * 否则升级后 ping 到旧 daemon 报 v3 仍匹配、被复用 → 镜像主屏的旧进程还在跑，
     * 新 FLAGS 永不生效（实测装新包第一次开仍套娃）。两处 PROTO 必须与 VdDaemon.java 一致。
     *
     * v7：daemon 的 FLAGS 增加 TRUSTED(0x400)。不升版本的话，旧 daemon 进程还活着、
     * 还持有一块「不可信」的虚屏，ping 到 v6 刚好匹配就直接复用了 ——
     * 修复等于没做。这种情况不是理论：daemon 是常驻进程，装完新包它并不会自己退出。
     *
     * v8：daemon 三处行为修正（token 写入挪到赢下单例之后 / 帧缓存按档位回落 /
     * 关屏与换尺寸清缓存）。同样必须升——这台的 daemon 是常驻的，不升就一直跑旧逻辑。
     */
    private const val PROTO = 8

    /**
     * daemon 是否可通信，且协议版本匹配。
     *
     * 返回 false 有两种情况，调用方的处理都是「杀掉重起」：
     *  - 完全没有 daemon
     *  - 有 daemon 但版本不对（旧版）
     */
    private fun pingOk(rt: ToolRuntime): Boolean {
        val line = send(rt, "ping", 1500).line
        if (!line.startsWith("ok pong")) return false
        // 形如：ok pong <dispId> v3
        val ver = line.split(" ").lastOrNull()?.removePrefix("v")?.toIntOrNull()
        return ver == PROTO
    }

    /**
     * 确保 daemon 在跑，且只有一个。
     *
     * 曾经的事故：只用心跳判断存活，心跳一超时就再起一个 daemon。旧进程其实还活着
     * 并持有 VirtualDisplay，于是出现两个 daemon、两块虚屏，而 App 只认其中一块——
     * 另一块永远关不掉，用户表现是「关掉虚拟屏后主屏还是被干扰、点不动」。
     *
     * 现在的规则：
     *  1. socket ping 通 → 复用（最快路径，一次 su 都不用）；
     *  2. 心跳活但 ping 不通 → 那是旧版 daemon（v1 目录在 /data/local/tmp），
     *     杀掉重起，保证跑的是当前 assets 里的 dex；
     *  3. 都不通 → 按进程名清残留，起新的。
     */
    fun ensureDaemon(rt: ToolRuntime): Boolean {
        /*
         * 先读心跳文件做快速判定，再去 ping。
         *
         * 为什么要这个顺序：daemon 不在时，ping 会白等满超时（文件通道下是 1.5 秒），
         * 而用户点「开启」时正卡在这段等待上，体感就是「点了半天界面没反应」。
         * 心跳文件是纯本地读（不用 su、不用 socket），几毫秒就能判断 daemon 死活：
         * 没有心跳 = 一定没 daemon，直接跳过 ping。
         */
        if (status(rt) != null && pingOk(rt)) return true
        killStrayDaemons(rt)
        return startDaemon(rt)
    }

    private fun startDaemon(rt: ToolRuntime): Boolean {
        val dex = extractDex(rt) ?: return false
        val dir = dirOf(rt)
        val dexFile = dex
        /*
         * 必须用 setsid 让 daemon 脱离当前 shell 的会话。
         *
         * 踩过的坑（实测）：直接 `nohup app_process ... &` 起的 daemon，在 su shell 退出后
         * 会被系统连带杀掉（boot.log 里只留下孤零零一行 "Killed"），
         * 于是用户每次点按钮都要重新起 daemon —— 界面表现为「点了半天没反应，特别卡」。
         * 实测 setsid 启动后等 5 秒、10 秒都稳定存活。
         * 另外要显式 `< /dev/null` 重定向 stdin，否则子进程可能因终端消失而收信号。
         */
        val o = rt.shell(
            "cd ${dir.absolutePath} && " +
                "setsid env CLASSPATH=${dexFile.absolutePath} app_process /system/bin VdDaemon " +
                // argv[1] = 本 App 的 uid：daemon 用它校验 socket 调用方（SO_PEERCRED），
                // 不是这个 uid 的连接一律拒掉。漏传会让 daemon 退回「不校验 uid」档。
                "${dir.absolutePath} ${android.os.Process.myUid()} " +
                "> ${dir.absolutePath}/boot.log 2>&1 < /dev/null & echo started",
            true, 30, null,
        )
        if (o.code != 0) return false
        repeat(12) {
            Thread.sleep(250)
            if (pingOk(rt)) return true
        }
        return false
    }

    /**
     * 杀掉所有 daemon 进程（含残留的旧版本）。
     *
     * 两个都不能踩的坑：
     *
     * ① 不能用 `ps -A -o PID,CMD | grep VdDaemon`：实测这台机器上 ps 的 CMD 列
     *    对 app_process 起的进程根本匹配不到 VdDaemon，清理从来没生效过。
     *
     * ② **绝对不能用 shell for 循环逐个 pid 去 fork `tr` 读 cmdline**：
     *    本机 /proc 有上千个条目，实测这样的全表扫描要 **13096ms**（13 秒）！
     *    一次调用就把界面拖死十几秒，这是「点一下卡半天」最直接的元凶。
     *
     * 现在只用**一次 grep** 把含标记的 cmdline 文件列出来（grep 自己完成遍历，
     * 不 fork），再用纯 shell 参数展开取 pid，全程只有 1 个进程。
     *
     * 标记写成 "Vd""Daemon" 两段拼接：本命令自身的 cmdline 里只会出现
     * `"Vd""Daemon"` 这个字面量，不会出现完整的 VdDaemon，
     * 因此 grep 不会匹配到执行它的这个 shell（早期直接写全名会把脚本自己杀掉，exit 137）。
     */
    fun killStrayDaemons(rt: ToolRuntime) {
        closeSocket()
        /*
         * 杀掉所有 daemon 进程，并在**同一条 shell 里**等它们真正消失。
         *
         * 为什么等待逻辑必须放进这条命令：
         *
         * ① 不能用「status 文件消失」当判据。kill -9 是 SIGKILL，进程没有机会跑
         *    halt()，也就不会写 idle 心跳或删 status —— 那个文件会原封不动留在原地。
         *    （上一版就是这么写的，判据永远不成立，等于必然空转满 300ms，
         *    比原来直接 sleep(300) 还多一层轮询开销。）
         *
         * ② 也不能在 Kotlin 侧轮询 `/proc/<pid>`：App 在 untrusted_app 域，
         *    看别的 uid（这里是 root）的 /proc 目录要 fork su，每轮一次往返，
         *    反而比直接睡更慢。
         *
         * 所以：kill 完立刻在同一进程里 `while [ -d /proc/$p ]` 自旋，
         * 确认 pid 目录消失就退出（实测 SIGKILL 后进程很快被 init 回收，通常 <50ms），
         * 最多等 300ms 兜底。全程一次 su，不再有额外往返。
         *
         * 标记写成 "Vd""Daemon" 两段拼接：本命令自身的 cmdline 里只会出现
         * `"Vd""Daemon"` 这个字面量，不会出现完整的 VdDaemon，
         * 因此 grep 不会匹配到执行它的这个 shell（早期直接写全名会把脚本自己杀掉，exit 137）。
         */
        rt.shell(
            "P=\"Vd\"\"Daemon\"; " +
                "for f in \$(grep -l -a \"\$P\" /proc/[0-9]*/cmdline 2>/dev/null); do " +
                "p=\${f#/proc/}; p=\${p%/cmdline}; " +
                "case \"\$p\" in ''|*[!0-9]*) continue;; esac; " +
                "kill -9 \"\$p\" 2>/dev/null; " +
                // 等这个 pid 真正消失。sleep 0.01 在 toybox 上可用，但每次 spawn 实测 ~25ms，
                // 所以 12 轮 ≈ 300ms 上限（不是按 10ms 算的 120ms）。
                // 注意：Kotlin 的字符串拼接表达式里只能用 // 注释，写 shell 的 # 会编译不过。
                "n=0; while [ -d /proc/\$p ] && [ \$n -lt 12 ]; do " +
                "n=\$((n+1)); sleep 0.01 2>/dev/null || break; done; " +
                "done; true",
            true, 20, null,
        )
        tokenCache.clear()
        // daemon 都杀掉了，socket 的「失败负缓存」也得清：否则重启后的前 60 秒
        // 一律走慢路径（文件通道），而新 daemon 的 socket 明明是好的。
        // 另外每次启动 daemon 都会换一把新 token，旧连接本来也就作废了。
        sockDeadUntil = 0L
    }

    /**
     * 把 assets/vd_daemon.dex 释放到私有目录，返回可用的 dex 文件。
     *
     * **文件名必须带内容标识，不能固定叫 daemon.dex。**
     *
     * 踩过的坑（1198 实测）：旧实现固定用 daemon.dex，判断大小不同就 copyTo(overwrite=true)。
     * 但那个文件是首版 daemon（root 身份）创建的、owner root 644，App 在 untrusted_app 域
     * 根本没有写权限 —— 覆盖直接失败，extractDex 返回 null，startDaemon 立刻放弃，
     * 表现就是「点开启毫无反应，boot.log 为空，daemon 根本没起来」。
     * （1197 那次能起来，只是因为当时目录里还没有旧 dex，属于侥幸。）
     *
     * 现在按 assets 内容的长度+hash 生成文件名（如 daemon_20740_a1b2c3.dex）：
     * 新版本 → 新文件名 → App 自己创建，永远不会遇到「无权覆盖别人的文件」。
     * 顺带把上一版 daemon 用过的旧 dex 删掉，别在用户存储里堆垃圾。
     */
    private fun extractDex(rt: ToolRuntime): File? {
        val dir = dirOf(rt)
        val bytes = runCatching {
            rt.appCtx.assets.open("vd_daemon.dex").use { it.readBytes() }
        }.getOrNull() ?: return null
        if (bytes.isEmpty()) return null
        val tag = Integer.toHexString(bytes.contentHashCode()) + "_" + bytes.size
        val f = File(dir, "dex_$tag.dex")
        // 已存在且长度对得上就直接复用（同名文件必然同内容）
        if (f.isFile && f.length() == bytes.size.toLong()) return f
        val ok = runCatching {
            FileOutputStream(f).use { it.write(bytes) }
            f.setReadable(true, false)
            true
        }.getOrDefault(false)
        if (!ok || f.length() != bytes.size.toLong()) return null
        // 清掉旧版本的 dex（只删 dex_*.dex，不碰其它文件）
        runCatching {
            dir.listFiles { x -> x.isFile && x.name.startsWith("dex_") && x.name != f.name }
                ?.forEach { it.delete() }
        }
        return f
    }

    // ------------------------------------------------------------------ 屏操作

    /**
     * 创建虚拟屏；返回 Info，失败返回 null。
     *
     * 关键点：**必须用 daemon 的回复行来构造 Info，不能回头去读 status 心跳。**
     *
     * 踩过的坑：原来 create 成功后调 list(rt) 拿 Info，而 list 读的是 status 文件，
     * daemon 心跳 500ms 才刷一次。创建完立刻读，读到的还是 "idle" → list 返回空
     * → create 返回 null → 界面报「创建失败」，可实际上屏已经建好了（daemon.log 里
     * 明明写着 created displayId=78），用户看到的就是「报错但屏其实开着」这种自相矛盾的状态。
     *
     * daemon 的回复本身就是权威事实：`ok created <displayId> <w> <h> <dpi>`，直接用。
     */
    fun create(rt: ToolRuntime, width: Int = 1080, height: Int = 2376, dpi: Int = 480): Info? {
        if (!ensureDaemon(rt)) return null
        val w = width.coerceIn(320, 3840)
        val h = height.coerceIn(320, 3840)
        val d = dpi.coerceIn(72, 640)
        val r = send(rt, "create $w $h $d", 8000)
        if (!r.ok) return null
        tokenCache.clear()
        // 回复形如：ok created 78 1440 3168 640
        val p = r.line.split(" ")
        val id = p.getOrNull(2)?.toIntOrNull()
        if (id != null && id >= 0) {
            return Info(
                displayId = id,
                width = p.getOrNull(3)?.toIntOrNull() ?: w,
                height = p.getOrNull(4)?.toIntOrNull() ?: h,
                dpi = p.getOrNull(5)?.toIntOrNull() ?: d,
            )
        }
        // 回复格式意外（老版本 daemon）：退回读心跳，但给它一点时间刷新
        repeat(6) {
            Thread.sleep(150)
            list(rt).firstOrNull()?.let { return it }
        }
        return null
    }

    /**
     * 无级调整比例。
     *
     * 走 VirtualDisplay.resize：只改逻辑尺寸，屏上的应用与窗口都保留
     * （overlay 那套只能靠 cmd window size 打补丁，且改完适配器仍认为自己是旧尺寸）。
     */
    fun resize(rt: ToolRuntime, width: Int, height: Int, dpi: Int): String {
        val w = width.coerceIn(320, 3840)
        val h = height.coerceIn(320, 3840)
        val d = dpi.coerceIn(72, 640)
        val r = send(rt, "resize $w $h $d", 8000)
        if (r.ok) tokenCache.clear()
        return r.line
    }

    /** 横竖切换：等价于把宽高互换（应用不重启）。 */
    fun rotate(rt: ToolRuntime): String {
        // peekAny：rotate 只要宽高与 dpi，用不到 sfToken
        val cur = peekAny(rt) ?: return "err no display"
        return resize(rt, cur.height, cur.width, if (cur.dpi > 0) cur.dpi else 480)
    }

    /**
     * 销毁虚拟屏。
     *
     * 顺序不能反：**先移除屏上的 task，再 release()**。
     *
     * 直接 release() 时系统会把这些 task 迁移到主屏，迁过去的 task 又顶到前台，
     * 用户看到的就是「关掉虚拟屏，界面却跳到虚拟屏里那个应用」。
     * 实测 `am stack remove <rootTaskId>` 能干净移除任务（应用进程保留），
     * 所以清完再销毁，界面就留在原处不动。
     *
     * 顺带把隔离还原，避免用户的 appops 被永久改掉（那是全局设置，不随屏消失）。
     */
    fun destroy(rt: ToolRuntime): DestroyResult {
        // 先把隔离还原干净：万一后面关屏失败，用户的 appops 也已经是正常状态
        clearIsolation(rt)
        // 关屏前清空该屏的任务，否则系统会把它们搬到主屏并顶到前台
        // peekAny：destroy 只要 displayId，绝不该在这里付两次 dumpsys
        val cur = peekAny(rt)
        val cleared = if (cur != null) {
            runCatching { clearTasksOnDisplay(rt, cur.displayId) }.getOrDefault(emptyList())
        } else emptyList()
        val r = send(rt, "destroy", 6000)
        if (r.ok) tokenCache.clear()
        val tail = if (cleared.isNotEmpty()) "（已先清掉屏上 $cleared.size 个任务，界面不会跳走）" else ""
        return DestroyResult(r.ok, r.line + tail)
    }

    // ------------------------------------------------------------------ 隔离

    //
    // 边界必须说清：Android 的音频与通知都按 **UID** 管控，不按屏幕。
    // 同一个应用在主屏和虚拟屏是同一个 UID/进程，所以这里做的是
    // 「这个应用整体别来烦我」，不是「只隔离虚拟屏上那一个实例」。
    // 用户在主屏同时用同一个应用时，也会一起被静音/禁通知。
    //

    private val ISO_OPS = listOf("POST_NOTIFICATION", "TAKE_AUDIO_FOCUS")

    /**
     * 已隔离的包（持久化到 [ISO_FILE]）。
     *
     * 为什么必须落盘：原来只存内存，App 进程一被系统回收就丢了。
     * 于是 `vdisplay launch isolate=true` 之后 App 被杀，POST_NOTIFICATION 与
     * TAKE_AUDIO_FOCUS 会永久留在 ignore，destroy 也还原不了——
     * 用户表现是「那个应用以后再也不弹通知了」，还不一定能想到是虚拟屏干的。
     */
    private fun loadIsolation(rt: ToolRuntime): LinkedHashSet<String> {
        val f = File(dirOf(rt), ISO_FILE)
        if (!f.isFile) return LinkedHashSet()
        return runCatching {
            val arr = org.json.JSONArray(f.readText())
            val s = LinkedHashSet<String>()
            for (i in 0 until arr.length()) arr.optString(i).takeIf { it.isNotBlank() }?.let { s.add(it) }
            s
        }.getOrDefault(LinkedHashSet())
    }

    private fun saveIsolation(rt: ToolRuntime, set: Set<String>) {
        runCatching {
            val arr = org.json.JSONArray()
            set.forEach { arr.put(it) }
            val f = File(dirOf(rt), ISO_FILE)
            if (set.isEmpty()) f.delete() else f.writeText(arr.toString())
        }
    }

    /**
     * 打开/关闭某应用的隔离。
     *
     *  - POST_NOTIFICATION=ignore：它发通知不会进通知栏
     *  - TAKE_AUDIO_FOCUS=ignore：它抢音频焦点时会被拒，不会打断你正在放的音乐
     *
     * 注意 TAKE_AUDIO_FOCUS **挡不住它自己出声**：那要看应用是否忽略焦点被拒，
     * 系统这一层没有「只让某屏静音」的 op（无 PLAY_AUDIO 之类），本机也没有 per-app 音量。
     */
    fun setIsolation(rt: ToolRuntime, pkg: String, on: Boolean): IsolateResult {
        if (pkg.isBlank()) return IsolateResult(false, "包名为空")
        val mode = if (on) "ignore" else "default"
        val out = StringBuilder()
        var ok = true
        // 两个 op 拼进一次 su：分离时每次 shell 往返 ~70ms，这条在 launch 的同步链路上。
        // 用 ISO_OPS 拼而不是写死 op 名，与 clearIsolation 共用同一份清单，加 op 不会漏改。
        val one = StringBuilder()
        for (op in ISO_OPS) one.append("cmd appops set $pkg $op $mode 2>&1; ")
        val o = rt.shell(one.toString(), true, 30, null)
        // cmd appops 失败时输出以 Error 开头；整体退出码不可靠（多条串联），按内容判
        if (o.stdout.contains("Error")) {
            ok = false
            out.append(o.stdout.trim()).append('\n')
        }
        val cur = loadIsolation(rt)
        if (on) cur.add(pkg) else cur.remove(pkg)
        saveIsolation(rt, cur)
        return IsolateResult(ok, out.toString().trim().ifEmpty {
            if (on) "$pkg 已隔离：不发通知、不抢音频焦点" else "$pkg 已恢复正常"
        })
    }

    /** 当前已隔离的包。 */
    fun isolatedList(): List<String> = tempIsolated

    /**
     * 内存镜像：`isolatedList()` 不带 rt 参数（UI 侧已在用），所以这里留一份最近读到的快照。
     *
     * 存的是**不可变 List** 而不是 LinkedHashSet：
     * 原来用可变 Set + `clear()` 再 `addAll()`，读侧（UI 线程的 isolatedList()）
     * 正好落在两步之间就会拿到空集，或者在遍历时被写侧改结构抛
     * ConcurrentModificationException。写侧整体替换引用 + @Volatile，
     * 读侧拿到的永远是某个完整快照，不需要再加锁。
     */
    @Volatile
    private var tempIsolated: List<String> = emptyList()

    /** 刷新内存镜像（UI 展示用）。 */
    fun refreshIsolated(rt: ToolRuntime) {
        tempIsolated = loadIsolation(rt).toList()
    }

    /**
     * 还原全部隔离（销毁虚拟屏时调用，避免把用户的设置留在那里）。
     *
     * 一次 su 批量执行，不再「每包 × 每 op」各起一个 shell：
     * 实测一次 su 往返 ~70ms，3 个隔离包 × 2 个 op = 6 次 = 420ms，
     * 而这段就在 vdisplay destroy 的同步链路上，用户能直接感觉到关屏慢。
     * 现在 N 个包也只有 1 次 su。
     */
    fun clearIsolation(rt: ToolRuntime) {
        val set = loadIsolation(rt)
        if (set.isNotEmpty()) {
            val sb = StringBuilder()
            for (p in set) for (op in ISO_OPS) sb.append("cmd appops set $p $op default; ")
            rt.shell(sb.toString(), true, 30, null)
        }
        saveIsolation(rt, emptySet())
        tempIsolated = emptyList()
    }

    /**
     * 还原「孤儿隔离」：隔离文件里还有包，但虚拟屏已经不存在了。
     *
     * 这对应上面说的进程被杀场景。App 启动或打开虚拟屏页时调一次即可。
     * 返回被还原的包数量。
     */
    fun restoreOrphanIsolation(rt: ToolRuntime): Int {
        val set = loadIsolation(rt)
        if (set.isEmpty()) return 0
        /*
         * 判「屏还在不在」只看心跳里的 displayId，不能用 list()：
         * list() 会顺带算 sfToken（缓存未命中 = 两次 dumpsys ~222ms），而这里
         * 在打开虚拟屏页时就会被调一次，token 结果根本用不上。
         */
        if (displayIdOrNull(rt) != null) return 0
        // 屏已经没了，隔离一定是残留，全部还原
        clearIsolation(rt)
        return set.size
    }

    /**
     * 从心跳里读当前虚拟屏的 displayId；daemon 没跑 / 没建屏返回 null。
     *
     * 纯本地文件读（毫秒级、零 su、零 dumpsys），是「屏在不在」这个问题最便宜的问法。
     */
    private fun displayIdOrNull(rt: ToolRuntime): Int? {
        val st = status(rt) ?: return null
        if (!st.startsWith("running")) return null
        return st.split(" ").getOrNull(2)?.toIntOrNull()?.takeIf { it >= 0 }
    }

    // ------------------------------------------------------------------ 启动应用

    /**
     * 在指定屏上启动应用；返回 null 表示成功。
     *
     * 两个坑都在这里处理：
     *
     * ① 跨屏抢任务：直接 `am start --display N` 会在该应用**所有 task** 里挑最顶的递过去，
     *   于是你在主屏开着微信、我在虚屏一开微信，你手上的那份会被搬到虚屏（实测 task 1137）。
     *   修法：虚屏上还没有该应用的 task 时带 MULTIPLE_TASK|NEW_TASK 另起独立任务。
     *
     * ② 应用自己跑回主屏：微信、阅读这类应用启动后**内部会再发 NEW_TASK** 去建主界面，
     *   新任务默认落在主屏（实测微信/阅读必跑，QQ/设置/浏览器不跑）。
     *   修法：启动后等一小会检查任务落在哪，跑到别的屏就用 move-stack 拉回来
     *   （实测拉回后 8 秒稳定不反弹）。
     */
    fun launchOnDisplay(rt: ToolRuntime, displayId: Int, pkg: String, isolate: Boolean = false): String? {
        if (pkg.isBlank()) return "包名为空"
        val o = rt.shell("cmd package resolve-activity --brief $pkg 2>/dev/null | tail -1", true, 20, null)
        val comp = o.stdout.trim().lines().lastOrNull()?.trim().orEmpty()
        if (!comp.contains('/')) return "没解析到 $pkg 的启动 Activity"
        // 先设隔离再启动：这样它一上来就发不出通知，不会先响一下再被拦
        if (isolate) {
            setIsolation(rt, pkg, true)
            refreshIsolated(rt)
        }

        val alreadyHere = hasTaskOnDisplay(rt, displayId, pkg)
        // 0x08000000 = FLAG_ACTIVITY_MULTIPLE_TASK, 0x10000000 = FLAG_ACTIVITY_NEW_TASK
        val flags = if (alreadyHere) "" else "-f 0x18000000 "
        val r = rt.shell("am start --display $displayId ${flags}-n $comp", true, 40, null)
        // am start 一定改了 task 栈，缓存立刻作废（不靠 TTL 兜底）
        invalidateStackCache()
        if (r.code != 0 && !r.stdout.contains("Starting:")) {
            return "启动失败：${r.stderr.ifBlank { r.stdout }}"
        }
        // 给它一点时间把自建的新任务抛出来，然后检查有没有跑掉
        rescueToDisplay(rt, displayId, pkg)
        // 清掉这次 MULTIPLE_TASK 留下的空壳任务（见 clearHeadlessTasks）
        clearHeadlessTasks(rt, pkg)
        return null
    }

    /**
     * 清掉「同包、Activities 为空」的壳任务（后台两张同应用卡片的元凶）。
     *
     * 来历：上面 launchOnDisplay 用 MULTIPLE_TASK|NEW_TASK 另起了一个独立 task，
     * 应用自己随后又发一次 NEW_TASK（走 affinity）把界面塞回它原本的 task ——
     * 前面那个就成了 `Activities=[]` 的空壳，但**还挂在最近任务里**。
     * 实测 QQ：真身 taskId 2860 搬进虚拟屏，空壳 2959 留在 recents，
     * 用户在系统「最近任务」看到两张 QQ 卡片，点空壳那张是空白页。
     *
     * 只删空壳，不碰有 Activity 的任务（真身要留在虚拟屏上用）。
     * `am stack remove` 对空 task 是安全操作：里面没有 Activity，不会 force-stop 应用。
     *
     * 判据解析见 [VirtualDisplay.parseHeadlessTasks]（已单测钉住）。
     * 失败全部吞掉：清壳是「顺手变干净」，清不掉不该让 launch 报错。
     */
    private fun clearHeadlessTasks(rt: ToolRuntime, pkg: String) {
        runCatching {
            val out = rt.shell("dumpsys activity recents", true, 30, null).stdout
            val ids = VirtualDisplay.parseHeadlessTasks(out, pkg)
            if (ids.isEmpty()) return@runCatching
            for (id in ids) rt.shell("am stack remove $id", true, 25, null)
            invalidateStackCache()
        }
    }

    /**
     * 把该应用跑到别处去的任务拉回虚拟屏。
     *
     * 只处理「不在目标屏上的这个包」：不碰其它应用的任务，避免误伤。
     * move-stack 比重新 am start 温和：不会重建界面、不丢应用内状态。
     *
     * 【2026-12-21 修正：首轮之后必须有探测期，别改回「扫一遍没就走」】
     * 旧实现的首轮扫描**不 sleep**，扫不到「跑掉的包」就立即 return false。
     * 但应用自建 task 是发生在 am start **之后**的（实测拼多多 150ms、
     * Gmail 约 740ms——它中间还先被 GrantPermissionsActivity 拦一次），
     * 也就是说首轮扫描那一瞬间，应用还没有把 task 建出来，
     * 这个探测窗口被完整错过，rescue 从来没兜住过「应用自己跳回主屏」这个最常见的情况。
     *
     * 就算 daemon 那边把虚屏改成 TRUSTED（见 VdDaemon.FLAGS），应用自己发的
     * NEW_TASK 仍会默认落在主屏的 DefaultTaskDisplayArea ——
     * 这是 Android 的既定行为，不是权限问题。所以这条搬运逻辑必须一直留着，
     * 且必须覆盖到 150~1000ms 这个窗口。
     *
     * @param waitMs  发现跑掉之后的持续守护时长（要连续两次扫描都干净才收工）
     * @param probeMs 探测期上限，**只在应用还没建出任何 task 时才会真的等**。
     *               取 900ms：覆盖实测的 150ms（拼多多）与 740ms（Gmail，中间先被权限页拦一次）。
     */
    fun rescueToDisplay(
        rt: ToolRuntime,
        displayId: Int,
        pkg: String,
        waitMs: Long = 3500,
        probeMs: Long = 900,
    ): Boolean {
        /*
         * 第一轮扫描要同时回答两个问题，别拆成两次 scanStacks：
         *   ① 该包在目标屏上有没有 task（= 已经安稳到位）
         *   ② 该包有没有 task 落在别的屏（= 真跑掉了，要搬）
         *
         * 为什么必须区分这两种「没跑掉」：
         *   - 「在目标屏已有 task」→ 绝大多数应用属于这类，可以**零等待直接收工**；
         *   - 「一个 task 都没有」→ 应用还在冷启动、界面还没建出来，这时才需要等。
         *
         * 旧实现在 ② 上没问题，但在 ① 之外一律立即 return，把「还没建出 task」误判成
         * 「不会跑」；而只给 ② 补一个固定 900ms 盲等又会让 ① 那类应用每次白等 900ms，
         * 比旧实现更慢。所以必须按条件等，不能按时间等。
         */
        val first = scanPlacement(rt, displayId, pkg)
        var moved = false
        if (first.strayRootTasks.isNotEmpty()) {
            moveToDisplay(rt, displayId, first.strayRootTasks)
            moved = true
        } else if (first.onTarget) {
            return false
        }

        // 探测期：只在「还没建出 task」或「刚搬过、要盯住后续」时进行
        val probeDeadline = System.currentTimeMillis() + probeMs
        while (!moved && System.currentTimeMillis() < probeDeadline) {
            Thread.sleep(PROBE_STEP_MS)
            val s = scanPlacement(rt, displayId, pkg)
            if (s.strayRootTasks.isNotEmpty()) {
                moveToDisplay(rt, displayId, s.strayRootTasks)
                moved = true
            } else if (s.onTarget) {
                // 应用自己把界面建在了目标屏上：落对了，无需守护期
                return false
            }
        }
        if (!moved) return false

        /*
         * 守护期：搬回来之后应用有可能又发一次 NEW_TASK 再跑掉。
         * 用「连续两轮扫描都没发现跑掉的包」作为收工条件，而不是「搬一次 + 等 400ms 复查一次」——
         * 后者在应用连发两次 NEW_TASK 时会漏掉第二次。
         */
        val deadline = System.currentTimeMillis() + waitMs
        var cleanRounds = 0
        while (System.currentTimeMillis() < deadline) {
            Thread.sleep(RESCUE_STEP_MS)
            val s = scanPlacement(rt, displayId, pkg)
            if (s.strayRootTasks.isNotEmpty()) {
                moveToDisplay(rt, displayId, s.strayRootTasks)
                cleanRounds = 0
            } else {
                cleanRounds++
            }
            if (cleanRounds >= 2) return true
        }
        return true
    }

    /** 探测期步长：比实测最早的 150ms（拼多多）短，保证不会整整漏掉一轮。 */
    private const val PROBE_STEP_MS = 120L

    /** 守护期步长。原实现是 600ms，太粗——应用连发两次 NEW_TASK 时会漏掉第二次。 */
    private const val RESCUE_STEP_MS = 300L

    /** 一次扫描的结果：目标屏上有没有、跑掉到别的屏的 rootTask 有哪些。 */
    private data class Placement(val onTarget: Boolean, val strayRootTasks: List<Int>)

    /**
     * 一次 [scanStacks] 同时算出「在不在目标屏」与「跑掉的有哪些」。
     *
     * 旧实现里 hasTaskOnDisplay 与 stackIdsOfPkgNotOn 各调一次 scanStacks，
     * 一次 launch 要扫三四遍；合并成一次后，探测期每轮只付一遍解析成本。
     */
    private fun scanPlacement(rt: ToolRuntime, displayId: Int, pkg: String): Placement {
        val stacks = scanStacks(rt, pkg)
        return Placement(
            onTarget = stacks.any { it.third && it.second == displayId },
            strayRootTasks = stacks.filter { it.third && it.second != displayId }
                .map { it.first }.distinct(),
        )
    }

    /** 把指定的 rootTask 依次搬到目标屏；每次搬完立刻失效栈缓存，下次扫描读的就是新布局。 */
    private fun moveToDisplay(rt: ToolRuntime, displayId: Int, rootTaskIds: List<Int>) {
        for (stackId in rootTaskIds) {
            rt.shell("am display move-stack $stackId $displayId", true, 25, null)
            invalidateStackCache()
        }
    }

    /**
     * `am stack list` 的短缓存（150ms）。
     *
     * 实测这条命令 61~83ms、输出 28KB / 105 行。而一次 launch 的调用链会反复要它：
     * hasTaskOnDisplay 一次、rescueToDisplay 里每轮一两次。不改的话一条 am start
     * 背后能压上 8 次、约 560ms 的纯 shell 开销。
     *
     * TTL 取 150ms：比任何一次「改完栈再复查」的实际间隔都短
     * （复查前至少 sleep(400~600)），所以不会读到过时的 task 布局；
     * 真正的写操作（am start / am display move-stack / am stack remove）在发起后
     * 立刻 [invalidateStackCache]，不靠 TTL 兜底。
     *
     * 只缓存 shell 输出、不缓存解析结果：解析 105 行不到 1ms，
     * 而 hasPkg 字段是「按包过滤」的产物，缓存解析结果就得为每个包存一份。
     */
    @Volatile
    private var stacksText: String? = null
    @Volatile
    private var stacksTextAt = 0L
    private const val STACKS_TTL_MS = 150L

    private fun invalidateStackCache() {
        stacksText = null
        stacksTextAt = 0L
    }

    /** 取 `am stack list` 的原始输出（走 150ms 缓存）。 */
    private fun stackListText(rt: ToolRuntime): String {
        val now = System.currentTimeMillis()
        val c = stacksText
        if (c != null && now - stacksTextAt < STACKS_TTL_MS) return c
        val out = rt.shell("am stack list", true, 30, null).stdout
        stacksText = out
        stacksTextAt = System.currentTimeMillis()
        return out
    }

    /**
     * 解析 `am stack list`，得到 RootTask(id) → (displayId, 是否是某包的 task)。
     *
     * 层级是 RootTask(id=.. displayId=..) 下面跟 taskId=..，所以要记住当前 RootTask 的 displayId。
     * 抽成一个函数，原来 hasTaskOnDisplay / stackIdsOfPkgNotOn 各抄了一份解析逻辑，
     * 一处改漏就会出现「判定有 task、实际没有」的不一致。
     */
    private fun scanStacks(rt: ToolRuntime, pkg: String?): List<Triple<Int, Int, Boolean>> {
        val out = stackListText(rt)
        if (out.isBlank()) return emptyList()
        val res = ArrayList<Triple<Int, Int, Boolean>>()
        var curId = -1
        var curDisplay = -1
        var hasPkg = false
        fun flush() {
            if (curId > 0) res.add(Triple(curId, curDisplay, hasPkg))
        }
        for (line in out.lines()) {
            if (line.contains("RootTask id=")) {
                flush()
                curId = Regex("""RootTask id=(\d+)""").find(line)?.groupValues?.get(1)?.toIntOrNull() ?: -1
                curDisplay = Regex("""displayId=(-?\d+)""").find(line)?.groupValues?.get(1)?.toIntOrNull() ?: -1
                hasPkg = false
                // 少数版本会把 taskId 直接写在 RootTask 行上
                if (pkg != null && line.contains(pkg)) hasPkg = true
                continue
            }
            if (curId > 0 && pkg != null && line.contains("taskId=") && line.contains(pkg)) hasPkg = true
        }
        flush()
        return res
    }

    /**
     * 移除某块屏上的所有 RootTask，返回被移除的 id 列表。
     *
     * 为什么销毁虚拟屏之前必须做这一步（实机确认的现象）：
     * 直接 `VirtualDisplay.release()` 时，系统不会把屏上的 task 一起销毁，
     * 而是把它们**迁移到主屏**（ActivityTaskManager 在 display 被移除时的兜底行为），
     * 迁移过去的 task 又会顶到前台 —— 用户看到的就是
     * 「我把虚拟屏里那个软件关了，结果界面直接跳到那个软件上」。
     *
     * 实测 `am stack remove <rootTaskId>` 能干净地移除任务且不会 force-stop 应用
     * （移除后进程仍在，只是 task 没了），比先 kill 应用温和得多。
     */
    fun clearTasksOnDisplay(rt: ToolRuntime, displayId: Int): List<Int> {
        val ids = scanStacks(rt, null).filter { it.second == displayId }.map { it.first }.distinct()
        if (ids.isEmpty()) return emptyList()
        for (id in ids) {
            rt.shell("am stack remove $id", true, 25, null)
        }
        /*
         * 每次 remove 之后主动失效栈缓存。
         *
         * 当前循环里的 sleep(250) 恰好比 STACKS_TTL_MS(150) 长，TTL 会自然过期，
         * 所以不加这行「碰巧」也能跑对。但那是依赖两个常量之间的数值巧合：
         * 以后谁把 sleep 改小到 100ms，复查就会读到 remove 之前的栈，
         * 表现为「明明删了还说有残留」，进而多补几刀、甚至删错 id。
         * 写操作一律主动失效，不靠 TTL 兜底 —— 这是 scanStacks 缓存的基本约定。
         */
        invalidateStackCache()
        /*
         * 「关闭卡顿」的直接来源：上一版无条件先 sleep(250) 再查，
         * 而 am stack remove 绝大多数情况下是同步生效的——第一次查就已经空了，
         * 那 250ms 纯属白等（最坏 3 轮 = 750ms，全花在固定睡眠上）。
         *
         * 改成「立刻查 → 没清干净才短间隔重试」：常见路径 0 次 sleep，
         * 最坏 2×120ms，比原来快一个量级，同时保留补刀语义不变。
         */
        repeat(3) { attempt ->
            if (attempt > 0) Thread.sleep(120)
            val left = scanStacks(rt, null).filter { it.second == displayId }.map { it.first }.distinct()
            if (left.isEmpty()) return ids
            for (id in left) rt.shell("am stack remove $id", true, 25, null)
            invalidateStackCache()
        }
        return ids
    }
    private fun stackIdsOfPkgNotOn(rt: ToolRuntime, displayId: Int, pkg: String): List<Int> =
        scanStacks(rt, pkg).filter { it.third && it.second != displayId }.map { it.first }.distinct()

    /** 指定屏上是否已经有该包的 task（用于决定要不要另起一个独立任务）。 */
    fun hasTaskOnDisplay(rt: ToolRuntime, displayId: Int, pkg: String): Boolean =
        scanStacks(rt, pkg).any { it.third && it.second == displayId }

    // ------------------------------------------------------------------ 活帧（预览专用）

    /**
     * 打开/关闭 daemon 的磁盘双缓冲推帧。
     *
     * 预览页打开时开、离开时关。不能常驻：daemon 会按 fps 持续写裸帧到闪存
     * （本机 1440x3168、scale=3 时一帧 2.0MB，6fps 就是约 12MB/s），既耗电又伤存储寿命。
     *
     * @param fps 0 表示关闭
     * @param scale 整数下采样倍数，3 表示 1/3 边长（1440x3168 → 480x1056）
     */
    fun setLive(rt: ToolRuntime, fps: Int, scale: Int = 3): Boolean {
        if (fps <= 0) {
            val r = send(rt, "live 0", 2000)
            return r.ok
        }
        if (!ensureDaemon(rt)) return false
        val r = send(rt, "live ${fps.coerceIn(1, 20)} ${scale.coerceIn(1, 8)}", 3000)
        return r.ok
    }

    /**
     * 直接读 daemon 推来的最新帧（0 次命令往返）。
     *
     * 流程：读索引 `live`（一行 `seq w h buf ts`）→ 读对应缓冲区文件。
     * 索引里带 seq，[lastSeq] 相同说明没有新帧，直接返回 null 让 UI 跳过重绘
     * （避免每秒十几次无意义的 Bitmap 解码与重组）。
     *
     * 双缓冲保证读不到半帧：daemon 只写索引没指的那块，写完才原子切索引。
     */
    fun liveFrame(rt: ToolRuntime, lastSeq: Long = -1): Pair<Long, Bitmap>? {
        val dir = dirOf(rt)
        val idx = File(dir, "live")
        if (!idx.isFile) return null
        val s = runCatching { idx.readText().trim() }.getOrNull().orEmpty()
        if (s.isEmpty()) return null
        val p = s.split(" ")
        if (p.size < 4) return null
        val seqNow = p[0].toLongOrNull() ?: return null
        if (seqNow == lastSeq) return null
        val buf = p[3].toIntOrNull() ?: return null
        // 索引刚切换、daemon 可能还在写另一块——读的是索引指向的那块，安全
        val bmp = decodeRaw(File(dir, "f$buf.raw")) ?: return null
        return seqNow to bmp
    }

    // ------------------------------------------------------------------ 取帧

    /**
     * 从 daemon 直接取一帧并解码成 Bitmap（虚拟屏预览的快速路径）。
     *
     * 为什么要换掉 screencap：
     *  - screencap -d <token> 实测 ~350ms，而且每帧还得跑 dumpsys display + SurfaceFlinger 取 token
     *  - daemon 已在 ImageReader 上持帧，导出裸 RGBA 只要 30~46ms
     *
     * [scale] 是整数下采样倍数（1=原尺寸）。预览用 2~3 足够看清界面，
     * 带宽与解码开销都按平方下降（1080p 一帧 10MB，scale=3 只剩 1.1MB）。
     */
    fun snapshotBitmap(rt: ToolRuntime, scale: Int = 1): Bitmap? {
        val s = scale.coerceIn(1, 8)
        val r = send(rt, "frame $s", 6000, wantBody = true)
        if (!r.ok) return null
        val body = r.body ?: return null
        // 回复行：ok frame <w> <h> <stridePx> <len>
        val p = r.line.split(" ")
        if (p.size < 6) return null
        val w = p[2].toIntOrNull() ?: return null
        val h = p[3].toIntOrNull() ?: return null
        val stridePx = p[4].toIntOrNull() ?: return null
        if (w <= 0 || h <= 0 || stridePx < w) return null
        return runCatching {
            val full = Bitmap.createBitmap(stridePx, h, Bitmap.Config.ARGB_8888)
            full.copyPixelsFromBuffer(java.nio.ByteBuffer.wrap(body))
            if (stridePx == w) {
                full
            } else {
                // stridePx 含对齐填充（1080 实测成 1088），必须裁到真实宽度，否则画面斜切
                val cropped = Bitmap.createBitmap(full, 0, 0, w, h)
                full.recycle()
                cropped
            }
        }.getOrNull()
    }

    /**
     * 让 daemon 把当前帧写成裸文件，再在这里解码。
     *
     * 只有在 socket 不可用（文件通道）时才需要：文件通道传不了二进制体。
     */
    /**
     * 让 daemon 把当前帧写成裸文件，再在这里解码。
     *
     * 只有在 socket 不可用（文件通道）时才需要：文件通道传不了二进制体。
     *
     * scale 必须透传：原来这里写死不带参数，daemon 默认按 2 处理，
     * 于是上层 `snapshotToPng(scale = 1)` 的请求会被**静默降级**成 2——
     * 调用方以为拿到原画质，实际拿到的是半尺寸。
     */
    fun snapshotViaFile(rt: ToolRuntime, scale: Int = 2): Bitmap? {
        val raw = File(dirOf(rt), "frame.raw")
        val r = send(rt, "shot ${raw.absolutePath} ${scale.coerceIn(1, 8)}", 6000)
        if (!r.line.startsWith("ok raw")) return null
        val bmp = decodeRaw(raw)
        // 用完就删：scale=2 的一帧裸 RGBA 约 4.5MB（scale=1 是 18MB），
        // 留在通信目录里既占空间又毫无用处
        // （下一次 shot 会整体覆盖，但失败路径 / 不再用虚拟屏时会永久残留）
        runCatching { raw.delete() }
        return bmp
    }

    /**
     * 解析 daemon 的裸帧文件：`JVD1\n<w> <h> <stridePx> <len>\n<RGBA bytes>`。
     *
     * stridePx 会带对齐填充（1080 宽实测 stridePx=1088），
     * 所以位图要按 stridePx 建、再裁到 w，否则画面会斜切。
     *
     * 像素缓冲是**复用的**，每帧不再 new ByteArray：
     * 1440x3168 的屏按 scale=3 出帧是 480x1056，一帧 2.0MB；预览跑 6fps 时
     * 每帧新 alloc 就是 12MB/s 的 Java 堆垃圾，GC 会被追着跑（这也是预览越开越卡的元凶之一）。
     * Bitmap 本身不复用：UI 侧要同时持有当前帧与上一帧做双缓冲，
     * 复用同一实例会把正在绘制的帧画花；而且 Bitmap 内存在 native heap，不吃 Java GC。
     */
    fun decodeRaw(file: File): Bitmap? {
        if (!file.isFile || file.length() < 16) return null
        return runCatching {
            java.io.RandomAccessFile(file, "r").use { raf ->
                // 头是两行文本："JVD1\n<w> <h> <stridePx> <len>\n"，按行读，不能直接拼
                val magic = readLine(raf) ?: return null
                if (magic.trim() != "JVD1") return null
                val params = readLine(raf) ?: return null
                val p = params.trim().split(" ")
                if (p.size < 3) return null
                val w = p[0].toIntOrNull() ?: return null
                val h = p[1].toIntOrNull() ?: return null
                val stridePx = p[2].toIntOrNull() ?: return null
                if (w <= 0 || h <= 0 || stridePx < w) return null
                if (raf.length() < stridePx.toLong() * h * 4) return null

                val need = stridePx * h * 4
                /*
                 * 整段（分配 + 读文件 + 建 Bitmap）必须在一把锁里。
                 *
                 * 为什么不只是「取缓冲」加锁：liveFrame（预览循环）与 snapshotViaFile
                 * （手动刷新 / 工具截图）可能在各自线程同时进来。若像一开始那样
                 * 「锁内取引用、锁外读文件」，两条线程会拿同一块缓冲各自 readFully，
                 * 后读的把先读的覆盖掉，出来的是两张互相踩花的图。
                 *
                 * 缓冲只增不减：resize 换了尺寸就按新尺寸重分配，缩小时保留大块。
                 * resize 是低频操作，不值得为省几 MB 再加一套收缩逻辑。
                 */
                synchronized(pxLock) {
                    if (pxBuf.size < need) pxBuf = ByteArray(need)
                    val pixels = pxBuf
                    raf.readFully(pixels, 0, need)

                    val full = Bitmap.createBitmap(stridePx, h, Bitmap.Config.ARGB_8888)
                    // ByteBuffer 只包前 need 字节：缓冲比这帧大时不能把尾部旧数据也读进去
                    full.copyPixelsFromBuffer(java.nio.ByteBuffer.wrap(pixels, 0, need))
                    if (stridePx == w) {
                        full
                    } else {
                        // 裁到真实宽度，否则画面斜切
                        val cropped = Bitmap.createBitmap(full, 0, 0, w, h)
                        full.recycle()
                        cropped
                    }
                }
            }
        }.getOrNull()
    }

    /** 帧像素复用缓冲（见 [decodeRaw]）。只在 pxLock 内读写。 */
    private var pxBuf = ByteArray(0)
    private val pxLock = Any()

    /** 从当前位置读一行（到 \n 为止），超过上限就放弃，避免坏文件把内存吃满。 */
    private fun readLine(raf: java.io.RandomAccessFile): String? {
        val sb = StringBuilder()
        while (sb.length < 256) {
            val c = raf.read()
            if (c < 0) return if (sb.isEmpty()) null else sb.toString()
            if (c == '\n'.code) return sb.toString()
            sb.append(c.toChar())
        }
        return null
    }

    /** 把当前帧存成 PNG 文件（给模型看图用）。成功返回文件。 */
    fun snapshotToPng(rt: ToolRuntime, file: File, scale: Int = 1): File? {
        val bmp = snapshotBitmap(rt, scale) ?: snapshotViaFile(rt, scale) ?: return null
        return runCatching {
            file.parentFile?.mkdirs()
            FileOutputStream(file).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bmp.recycle()
            file.takeIf { it.length() > 0 }
        }.getOrNull()
    }

    /**
     * 截取指定屏到 file。
     *
     * 顺序：daemon 直出（最快，30~46ms）→ 无障碍 takeScreenshot → screencap(SF token)。
     * 后两条是兜底：daemon 没跑、或要截主屏/别的屏时仍然能用。
     *
     * 这里**必须复用 list() 里已经算好的 sfToken**，不能再调一次 sfTokenOf：
     * sfTokenOf 要跑 dumpsys display（实测 121ms）+ dumpsys SurfaceFlinger（101ms），
     * 而 list() → cachedToken 已经把它算过一遍并缓存 30 秒。早先这里又独立算了一次，
     * 一次兜底截图平白多等 222ms（dumpsys 输出 96KB + 389KB，全是白读）。
     */
    fun captureTo(rt: ToolRuntime, displayId: Int, file: File): Boolean {
        file.parentFile?.mkdirs()
        /*
         * token 只在**真要走 screencap 时**才算。
         *
         * 原来是开头就 list(rt)：那个函数会顺带算 sfToken（缓存未命中 = 两次 dumpsys
         * ~222ms），但前两条路径（daemon 直出 / 无障碍）成功时根本用不到 token，
         * 等于每次截图都先付一笔大概率白花的钱。
         * 现在先用 peekAny 判「是不是我们的屏」，token 留到最后兜底那一步再算。
         */
        val ours = peekDisplay(rt, displayId) != null
        if (ours) {
            if (snapshotToPng(rt, file) != null) return true
            if (snapshotToPng(rt, file, scale = 2) != null) return true
        }
        if (A11yService.instance?.captureScreen(file, displayId) == true && file.length() > 0L) return true
        // 走到这里才需要 token：我们的屏走 30 秒缓存，别的屏（主屏/外接）现算
        val token = tokenFor(rt, displayId) ?: return false
        val o = rt.shell("screencap -d $token -p ${file.absolutePath} && chmod 666 ${file.absolutePath}", true, 30, null)
        return o.code == 0 && file.length() > 0L
    }

    // ------------------------------------------------------------------ 展示

    fun fmt(i: Info): String = buildString {
        append("displayId=").append(i.displayId)
        if (i.width > 0) append(" 尺寸=").append(i.width).append('x').append(i.height)
        if (i.dpi > 0) append(" dpi=").append(i.dpi)
        if (i.sfToken != null) append(" 截图token=").append(i.sfToken)
    }
}
