package dev.jishu.agent.ui

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.lazy.LazyListState
import dev.jishu.agent.agent.AgentEngine
import dev.jishu.agent.core.AgentEvent
import dev.jishu.agent.core.GitRepo
import dev.jishu.agent.core.Attachment
import dev.jishu.agent.core.Attachments
import dev.jishu.agent.core.ApprovalDecision
import dev.jishu.agent.core.ApprovalRequest
import dev.jishu.agent.core.CrashGuard
import dev.jishu.agent.core.AskBus
import dev.jishu.agent.core.ChatMessage
import dev.jishu.agent.core.Prefs
import dev.jishu.agent.core.COMPACT_NO_SAFE_CUT
import dev.jishu.agent.core.COMPACT_TOO_FEW
import dev.jishu.agent.runtime.Scheduler
import dev.jishu.agent.core.Role
import dev.jishu.agent.core.Risk
import dev.jishu.agent.core.TaskItem
import dev.jishu.agent.core.TaskLogic
import dev.jishu.agent.core.StepState
import dev.jishu.agent.gui.A11yBootstrap
import dev.jishu.agent.gui.A11yService
import dev.jishu.agent.llm.BalanceClient
import dev.jishu.agent.mcp.McpManager
import dev.jishu.agent.mcp.McpStatus
import dev.jishu.agent.runtime.AndroidToolRuntime
import dev.jishu.agent.store.SessionMeta
import dev.jishu.agent.store.SessionRepo
import dev.jishu.agent.store.TeamRepo
import dev.jishu.agent.store.TeamTask
import dev.jishu.agent.tools.DispatchTeamTool
import dev.jishu.agent.tools.TeamTaskSpec
import dev.jishu.agent.agent.TeamRunner
import dev.jishu.agent.tools.*
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import dev.jishu.agent.runtime.RunnerService
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 界面用的消息。
 *
 * @Immutable 是性能注解，不是装饰：images 是 List<String>，而 List 接口无法被 Compose
 * 编译器证明稳定，整个类因此被判为 unstable，MessageRow 每次重组都不能跳过——
 * 20 条可见消息会跟着一起重排。标了 Immutable 就是向编译器承诺「实例构造后不再改变」，
 * 这里确实是 data class + 全 val、从数据库读出后不再修改，承诺成立。
 */
@Immutable
data class UiMessage(
    val role: Role,
    val text: String,
    val toolName: String? = null,
    val toolOk: Boolean = true,
    val reasoning: String = "",
    /** 用户消息附带的图片本地路径，用于气泡里画缩略图 */
    val images: List<String> = emptyList(),
    /** 用户消息附带的文件（非图片），气泡里显示文件名/大小 */
    val files: List<Attachment> = emptyList(),
    /** 工具执行耗时（毫秒）；非工具消息为 0 */
    val ms: Long = 0,
    /** 工具调用参数摘要（ToolStarted.argsPreview）；非工具消息为空 */
    val toolArgs: String = "",
    /** 助手消息的思考耗时（毫秒）：思考块折叠时显示「想了 3.2 秒」 */
    val reasoningMs: Long = 0,
    /**
     * 本地系统提示行（不落库，只在当前进程内可见）。
     *
     * 用来把「这一轮被手动停止」这类边界事件在消息流里留一条痕迹：
     * 以前停止只飘一条 notice，几秒后自己消失，翻回去看不出这里为什么断了，
     * 观感上就像「它自己卡住不说话了」。非空时按居中灰字渲染，不占气泡。
     */
    val note: String = "",
    /**
     * 列表稳定标识，仅用于 LazyColumn 的 key。
     *
     * 为什么不用下标做 key：聊天列表有两种真实会发生的「非追加」变更——撤回最后一条
     * ([deleteMessage]) 与重新生成 ([regenerate])，它们会移除/替换列表尾部元素。
     * 用下标当 key 时，被移除位置上原本挂着的是「展开中的工具卡」这类 local state，
     * Compose 会把这个 state 顺势交给接替该位置的新消息，表现为「删掉一条后，
     * 上一条的工具卡莫名展开了」。给每条消息一个自增 id 后，位置与身份解耦。
     *
     * 从数据库读出的历史消息在 [toUiMessage] 里现分配，流式新增的消息在创建处分配，
     * 同一次进程内不会重复（进程重启后整体重排也无所谓：key 只需要在一次组合内稳定）。
     */
    val key: Long = nextUiKey(),
    /**
     * 对应的数据库主键；0 表示这条没有落库（本地提示行、流式占位、临时摘要头）。
     *
     * 为什么单独带一份：删除 / 撤回这类操作原先靠「界面下标 → 在库里按同一口径重数到第 N 条」，
     * 口径要两边严格一致才不出错。可界面里混着不落库的本地行（note 提示、出错行、流式占位），
     * 一旦中间多一条，重数就整体错位，表现是「点删除，删掉的是相邻那条问答」。
     * 主键由 SQLite 只增不减地分配，跨轮次稳定，用它定位不需要任何口径约定。
     */
    val dbId: Long = 0,
)

/** UiMessage 的 key 发号器。只在主线程（组合/状态更新）取号，无需同步。 */
private var uiKeySeq = 0L
private fun nextUiKey(): Long = ++uiKeySeq

/**
 * 持久化消息 → 界面消息。返回 null 表示这条不该显示。
 *
 * 空内容的助手消息要丢掉：工具轮次里经常出现 content 为空的 assistant 占位，
 * 渲染出来就是一个空白气泡。
 */
private fun ChatMessage.toUiMessage(): UiMessage? = when (role) {
    Role.USER -> UiMessage(Role.USER, content, images = images, files = files, dbId = id)
    Role.ASSISTANT -> if (content.isBlank()) null
    else UiMessage(Role.ASSISTANT, content, reasoning = reasoning, reasoningMs = reasoningMs, dbId = id)
    Role.TOOL -> UiMessage(Role.TOOL, content, toolName = toolName, toolOk = toolOk, ms = ms, dbId = id)
    // 库里可能残留旧版本压缩写入的 SYSTEM 摘要行（v13 及以前是插进消息流的）。
    // 新版本摘要存在 sessions.compact_digest 上、不进消息流，但旧数据不能被当成
    // 「看不见的空白」吞掉——照常渲染成摘要卡片，用户至少知道这里曾经压过一次。
    Role.SYSTEM -> UiMessage(Role.SYSTEM, content)
    else -> null
}

/**
 * 一次会话加载的产物：全量原文（给界面）+ 压缩状态（给顶部摘要卡）。
 *
 * 为什么打成一个类：这两份数据必须来自同一次查库，
 * 否则「界面已刷新、摘要水位还是旧的」会让分界线画错位置。
 */
private data class Loaded(
    val ui: List<UiMessage>,
    val upto: Long,
    val digest: String,
    val archived: Int,
)

/**
 * 全局状态：手写 ViewModel（离线无 lifecycle-viewmodel-compose）。
 */
/** 流式文本的批量刷新间隔：60ms ≈ 每 3~4 帧刷一次，既跟得上手感又不至于每 token 重排 */
private const val STREAM_FLUSH_MS = 60L

class AppState(val ctx: Context) {
    // 后台协程作用域。声明必须早于 init：冷启动懒加载(见下)要在 init 里 launch，
    // Kotlin 属性按声明顺序初始化，scope 放最前面才不会 NPE。
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    // prefs/repo 是轻量构造(SharedPreferences/Room 建连不查库)，保持同步——
    // 后面一堆 by mutableStateOf 的初始值要从 prefs 读，异步不了。
    val prefs = Prefs(ctx)
    val repo = SessionRepo(ctx)

    // 冷启动懒加载：ProotEnv/EngineLog/角色 seed 全是重活(解压 busybox、翻 assets、
    // 写文件)，原先同步跑在构造里，首帧被拖住几百毫秒。全部挪 IO 协程：
    // 首帧只做轻量状态初始化，重活跟首帧抢时间，谁先谁后用得出来。
    // 注意 seed 改的是 prefs.charactersJson，而 characters State 在类下方已用旧值
    // 初始化，所以 seed 完成后必须回主线程把 characters 刷新一次。
    init {
        scope.launch(Dispatchers.IO) {
            runCatching {
                dev.jishu.agent.core.ProotEnv.init(ctx)
                // 释放静态 busybox 到 App 私有目录(真 chroot 方案核心工具；失败则 wrap fallback proot)
                dev.jishu.agent.core.ProotEnv.ensureBusybox(ctx)
            }
            // 引擎持久化日志：关键节点写文件，断开/崩溃后可直接复盘（logcat 环形 buffer 会被冲掉）
            runCatching { dev.jishu.agent.core.EngineLog.init(ctx) }
            // 首次启动角色库为空时，灌入预置专业角色库(专家)，只灌一次
            runCatching {
                if (!prefs.presetSeeded) {
                    val existing = CharacterCard.listFromJson(prefs.charactersJson)
                    val haveIds = existing.map { it.id }.toSet()
                    val toAdd = ExpertPresets.loadAll(ctx)
                        .filter { it.id !in haveIds }
                    if (toAdd.isNotEmpty()) {
                        prefs.charactersJson = CharacterCard.listToJson(existing + toAdd)
                    }
                    prefs.presetSeeded = true
                } else {
                    // 老用户升级补齐：专家预设库是后加的，之前启动过（presetSeeded 已 true）的
                    // 安装不会走到上面的首灌分支，角色库里就没有那批专家。这里按 id 差集补灌，
                    // 只加 expert_ 前缀的预设，不碰用户自建角色、不重复加。
                    val existing = CharacterCard.listFromJson(prefs.charactersJson)
                    val haveIds = existing.map { it.id }.toSet()
                    val missing = ExpertPresets.loadAll(ctx).filter { it.id !in haveIds }
                    if (missing.isNotEmpty()) {
                        prefs.charactersJson = CharacterCard.listToJson(existing + missing)
                    }
                }
                // 旧内置预设合并：早期 6 个硬编码预设与专家库正文重复，
                // 现在正文只留专家库一份，老条目在这里迁走（必须在专家入库之后跑）
                runCatching { migrateLegacyPresets() }
                // 技能预设库：每次启动都按名补齐（assets 有、设备缺的写入；已有的不覆盖）。
                // 不再挂在 presetSeeded 门闩后面 —— 那样后续版本新增的内置技能老用户永远拿不到。
                SkillPresets.seed(ctx)
                // seed 落盘后刷新内存态，否则角色页/群聊成员看到的是空库
                scope.launch(Dispatchers.Main) {
                    characters = CharacterCard.listFromJson(prefs.charactersJson)
                }
            }
            // 上次脚本运行日志：扫 scripts/ 逐个解析，属于纯磁盘活，放 IO 协程补加载
            runCatching { loadLastScriptLog() }
        }
    }

    /**
     * 配置变更信号（模型切换 / 思考等级）。
     * 这两项不进会话历史，但界面和下一轮请求要立刻生效，
     * 递增计数让 Compose 重组，比抽一整套 Flow 简单。
     */
    var configVersion by mutableStateOf(0)
        private set

    /** 主题配置（模块六·自由配色）：明暗/主色/圆角/字号，改一下全局实时生效并持久化 */
    var themeConfig by mutableStateOf(
        ThemeConfig(
            prefs.themeDark, prefs.themeAccentArgb, prefs.themeRadiusScale, prefs.themeFontScale,
            prefs.themeLineHeightScale, prefs.themeCodeFontScale,
        )
    )
        private set

    fun applyThemeConfig(cfg: ThemeConfig) {
        themeConfig = cfg
        prefs.themeDark = cfg.dark
        prefs.themeAccentArgb = cfg.accentArgb
        prefs.themeRadiusScale = cfg.radiusScale
        prefs.themeFontScale = cfg.fontScale
        prefs.themeLineHeightScale = cfg.lineHeightScale
        prefs.themeCodeFontScale = cfg.codeFontScale
    }

    /* ---------------- Linux 环境总览（模块二） ---------------- */

    /** 环境自检文本（root shell 跑一次，展示 proot/rootfs/版本/体积） */
    var envStatus by mutableStateOf("")
        private set
    var envBusy by mutableStateOf(false)
        private set

    fun refreshEnvStatus() {
        if (envBusy) return
        envBusy = true
        scope.launch(Dispatchers.IO) {
            val nd = ctx.applicationInfo.nativeLibraryDir
            val rf = dev.jishu.agent.core.ProotEnv.ROOTFS
            val cmd = buildString {
                append("ND=").append(dev.jishu.agent.core.ProotEnv.sq(nd)).append("; RF=").append(dev.jishu.agent.core.ProotEnv.sq(rf)).append("; ")
                append("echo '[proot 三件套]'; ")
                append("for f in libproot.so libloader.so libtalloc.so; do ")
                append("[ -f \$ND/\$f ] && echo \"OK \$f\" || echo \"缺失 \$f\"; done; ")
                append("echo '[rootfs 关键组件]'; ")
                append("for f in bin/bash usr/lib/jvm/java-21-openjdk/bin/java opt/gradle/bin/gradle opt/android-sdk/build-tools/34.0.0/aapt2 opt/maven-repo; do ")
                append("[ -e \$RF/\$f ] && echo \"OK \$f\" || echo \"缺失 \$f\"; done; ")
                append("echo \"[版本] \$(cat \$RF/.env-version 2>/dev/null || echo 无)\"; ")
                append("echo \"[体积] \$(du -sh \$RF 2>/dev/null | cut -f1)\"; ")
            }
            val out = runtime().shell(cmd, useRoot = false, timeoutSec = 60, workdir = null)
            val txt = buildString {
                append("exit=").append(out.code).append('\n')
                append(out.stdout.trim())
                if (out.stderr.isNotBlank()) append("\n[stderr] ").append(out.stderr.trim())
            }
            scope.launch(Dispatchers.Main) { envStatus = txt; envBusy = false }
        }
    }

    /* ---------------- 可选工具一键装（模块二） ---------------- */

    /** 每个工具的运行时状态文本：未检测 / …检测中 / …安装中 / ✅已装 / ❌失败 / ⬜未装 */
    var envToolState by mutableStateOf<Map<String, String>>(emptyMap())
        private set

    fun envToolStatus(id: String): String = envToolState[id] ?: "未检测"

    fun checkEnvTool(tool: EnvToolItem) = runEnvToolCmd(tool, tool.checkCmd, install = false)

    fun installEnvTool(tool: EnvToolItem) {
        val env = linuxEnvById(prefs.selectedEnvId)
        val cmd = if (env.hasApt && tool.aptInstallCmd.isNotBlank()) tool.aptInstallCmd else tool.installCmd
        runEnvToolCmd(tool, cmd, install = true)
    }

    /**
     * 同步装一个环境工具：真正跑完 apt/yum 命令、更新状态、返回(是否成功, 结果消息)。
     * 供插件套件装配用——等真实结果，而不是"触发即返回"的假安装。
     */
    private suspend fun installEnvToolSync(tool: EnvToolItem): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val env = linuxEnvById(prefs.selectedEnvId)
        val cmd = if (env.hasApt && tool.aptInstallCmd.isNotBlank()) tool.aptInstallCmd else tool.installCmd
        val nd = ctx.applicationInfo.nativeLibraryDir
        val wrapped = dev.jishu.agent.core.ProotEnv.wrap(nd, cmd)
        val out = runtime().shell(wrapped, useRoot = false, timeoutSec = 600, workdir = null)
        val firstLine = out.stdout.trim().lineSequence().firstOrNull { it.isNotBlank() }?.take(70) ?: ""
        val pair = if (out.code == 0) {
            true to ("✅ 已装" + firstLine.let { if (it.isBlank()) "" else "（$it）" })
        } else {
            val err = out.stderr.ifBlank { out.stdout }.trim().lineSequence().firstOrNull { it.isNotBlank() }?.take(70) ?: "exit=${out.code}"
            false to ("❌ 失败：$err")
        }
        withContext(Dispatchers.Main) { envToolState = envToolState + (tool.id to pair.second) }
        pair
    }

    /* ---------------- 在线搭建构建工具（全在线：apt JDK + 下 Gradle/SDK + 内置 arm64 工具覆盖） ---------------- */

    var buildEnvBusy by mutableStateOf(false)
        private set
    var buildEnvMsg by mutableStateOf<String?>(null)

    /** 在线搭建构建工具的实时步骤(轮询 guest 命令写的进度文件)，如"第 2/6 步：apt 安装 JDK21" */
    var buildEnvStep by mutableStateOf("")
        private set

    /**
     * 在线搭建构建工具：apt 装 JDK21、下载 Gradle8.5 + Google build-tools/platform、
     * 用 App 内置的 arm64 静态工具(aapt/aapt2/aidl/zipalign)覆盖 Google 的 x86 版、
     * 并配 Gradle init 在线仓库(google/mavenCentral，首次构建在线拉依赖)。
     * 后台执行，进度/结果看 buildEnvBusy / buildEnvMsg。
     */
    fun setupBuildEnv() {
        if (buildEnvBusy) return
        if (!dev.jishu.agent.core.ProotEnv.coreReady()) {
            buildEnvMsg = "请先在上面「Linux 环境」卡安装基础环境(构建工具要装进容器里)"
            return
        }
        buildEnvBusy = true
        buildEnvMsg = "开始搭建构建工具(下载 JDK/Gradle/SDK 国内镜像 + busybox 解压，全程不装 dpkg，绕开 SELinux)…"
        scope.launch(Dispatchers.IO) {
            val rootfsDir = java.io.File(dev.jishu.agent.core.ProotEnv.ROOTFS)
            val work = java.io.File(rootfsDir, "root/buildtools")
            work.mkdirs()
            // busybox(静态 aarch64，解压用，不依赖 rootfs 库/工具) + arm64 工具包拷进 rootfs
            val bbDst = java.io.File(work, "busybox")
            val toolsOk = runCatching {
                ctx.assets.open("busybox").use { inp -> bbDst.outputStream().use { out -> inp.copyTo(out) } }
                bbDst.setExecutable(true, false)
                java.io.File(work, "rootfs-tools.bin").outputStream().use { out ->
                    ctx.assets.open("rootfs-tools.bin").use { inp -> inp.copyTo(out) }
                }
                true
            }.getOrElse { false }
            var lastErr = if (!toolsOk) "内置 busybox/工具包拷贝失败" else ""
            fun setStep(s: String) { scope.launch(Dispatchers.Main) { buildEnvStep = s } }
            val client = dev.jishu.agent.core.Http.download
            // 单源下载一次（被 dl 的多源循环调用）；use 内用局部返回，成败用 ok 传出
            fun downloadOnce(name: String, url: String, dst: java.io.File, minBytes: Long): Boolean {
                return try {
                    var ok = false
                    val req = okhttp3.Request.Builder().url(url).build()
                    client.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) {
                            lastErr = "下载 $name 失败 HTTP ${resp.code}"
                            android.util.Log.e("SetupBE", "$lastErr url=$url")
                            setStep(lastErr)
                            return@use
                        }
                        val body = resp.body
                        if (body == null) { lastErr = "下载 $name 失败：响应为空"; setStep(lastErr); return@use }
                        val total = body.contentLength()
                        var read = 0L
                        body.byteStream().use { inp ->
                            dst.outputStream().use { out ->
                                val buf = ByteArray(64 * 1024)
                                while (true) {
                                    val n = inp.read(buf); if (n < 0) break
                                    out.write(buf, 0, n); read += n
                                    val pct = if (total > 0) (read * 100 / total).toInt() else 0
                                    setStep("下载 $name ${pct}% (${read / 1024 / 1024}/${if (total > 0) total / 1024 / 1024 else "?"}MB)")
                                }
                                out.flush()
                            }
                        }
                        val sz = dst.length()
                        ok = sz >= minBytes
                        if (!ok) { lastErr = "下载 $name 大小异常：${sz / 1024 / 1024}MB < ${minBytes / 1024 / 1024}MB（疑似下到错误页）"; setStep(lastErr) }
                    }
                    ok
                } catch (e: Exception) { lastErr = "下载 $name 异常：${e.message}"; android.util.Log.e("SetupBE", "$lastErr url=$url", e); setStep(lastErr); false }
            }
            // 多源 fallback：镜像站可能对手机 IP 限流返回 403，逐个源试，成功即停
            fun dl(name: String, urls: List<String>, minBytes: Long): Boolean {
                val dst = java.io.File(work, name)
                for ((idx, url) in urls.withIndex()) {
                    if (dst.exists()) dst.delete()
                    if (downloadOnce(name, url, dst, minBytes)) return true
                    if (idx < urls.size - 1) setStep("$name 当前源失败，切换备用源（${idx + 2}/${urls.size}）")
                }
                return false
            }
            val okDl = toolsOk &&
                dl("jdk.tar.gz", listOf(
                    "https://mirrors.tuna.tsinghua.edu.cn/Adoptium/21/jdk/aarch64/linux/OpenJDK21U-jdk_aarch64_linux_hotspot_21.0.13_9.tar.gz",
                    "https://gh-proxy.com/https://github.com/adoptium/temurin21-binaries/releases/download/jdk-21.0.13%2B9/OpenJDK21U-jdk_aarch64_linux_hotspot_21.0.13_9.tar.gz",
                ), 100L * 1024 * 1024) &&
                dl("gradle.zip", listOf(
                    "https://mirrors.cloud.tencent.com/gradle/gradle-8.5-bin.zip",
                    "https://mirrors.huaweicloud.com/gradle/gradle-8.5-bin.zip",
                    "https://services.gradle.org/distributions/gradle-8.5-bin.zip",
                ), 100L * 1024 * 1024) &&
                dl("bt.zip", listOf(
                    "https://mirrors.cloud.tencent.com/AndroidSDK/build-tools_r36_linux.zip",
                    "https://dl.google.com/android/repository/build-tools_r36_linux.zip",
                ), 10L * 1024 * 1024) &&
                dl("p.zip", listOf(
                    "https://mirrors.cloud.tencent.com/AndroidSDK/platform-35_r02.zip",
                    "https://dl.google.com/android/repository/platform-35_r02.zip",
                ), 10L * 1024 * 1024)
            if (!okDl) {
                scope.launch(Dispatchers.Main) {
                    buildEnvBusy = false; buildEnvStep = ""
                    buildEnvMsg = "❌ " + lastErr.ifBlank { "下载失败(检查网络/镜像源)" }
                }
                return@launch
            }
            setStep("解压装配(不装 dpkg)")
            val nd = ctx.applicationInfo.nativeLibraryDir
            fun sh(cmd: String) = runtime().shell(dev.jishu.agent.core.ProotEnv.wrap(nd, cmd), useRoot = false, timeoutSec = 600, workdir = null)
            val pre = "set -e; BB=/root/buildtools/busybox; cd /root/buildtools; "
            // 拆多步：解压 JDK/Gradle/SDK 各要几十秒，一条大命令会卡住无反馈；每步完成实时更新第 n/5 步
            val steps = listOf(
                "解压 JDK 21(1/5)" to pre + "mkdir -p /usr/lib/jvm /opt/gradle/bin /opt/android-sdk/build-tools/34.0.0 /opt/android-sdk/platforms/android-34 /opt/maven-repo /root/.gradle; \$BB tar xzf jdk.tar.gz -C /usr/lib/jvm && ln -sfn jdk-21.0.13+9 /usr/lib/jvm/java-21-openjdk",
                "解压 Gradle 8.5(2/5)" to pre + "\$BB unzip -q -o gradle.zip -d /opt/gradle && ln -sf gradle-8.5/bin/gradle /opt/gradle/bin/gradle",
                "解压 Android build-tools(3/5)" to pre + "\$BB unzip -q -o bt.zip -d /tmp/btx && cp -a /tmp/btx/android-16/. /opt/android-sdk/build-tools/34.0.0/",
                "解压 Android platform + arm64 工具(4/5)" to pre + "\$BB unzip -q -o p.zip -d /tmp/px && cp /tmp/px/android-35/android.jar /opt/android-sdk/platforms/android-34/; \$BB tar xf rootfs-tools.bin -C /opt/android-sdk/build-tools/34.0.0/ 2>/dev/null || true; chmod +x /opt/android-sdk/build-tools/34.0.0/aapt /opt/android-sdk/build-tools/34.0.0/aapt2 /opt/android-sdk/build-tools/34.0.0/aidl /opt/android-sdk/build-tools/34.0.0/zipalign 2>/dev/null || true",
                "配置 Gradle 仓库并验证(5/5)" to pre + "mkdir -p /opt/android-sdk/licenses; printf '8933bad161af4178b1185d1a37fbf41ea5269c55\\nd56f5187479451eabf01fb78af6dfcb131a6481e\\n24333f8a63b6825ea9c5514f83c2829b004d1fee\\n' > /opt/android-sdk/licenses/android-sdk-license; printf '84831b9409646a918e30573bab4c9c91346d8abd\\n' > /opt/android-sdk/licenses/android-sdk-preview-license; printf '%s\\n' 'allprojects { buildscript { repositories { google(); mavenCentral() } }; repositories { google(); mavenCentral() } }' 'allprojects { p -> p.afterEvaluate { def a = p.extensions.findByName(\"android\"); if (a != null) { a.aapt2FromMavenOverride = \"/opt/android-sdk/build-tools/34.0.0/aapt2\" } } }' > /root/.gradle/init.gradle; rm -rf /root/buildtools /tmp/btx /tmp/px; echo OK_JDK=\$(/usr/lib/jvm/java-21-openjdk/bin/java -version 2>&1 | head -1); echo OK_AAPT2=\$(/opt/android-sdk/build-tools/34.0.0/aapt2 version 2>&1 | head -1); echo SETUP_DONE"
            )
            var failedStep = ""; var failOut = ""; var lastOut = ""
            for ((label, cmd) in steps) {
                setStep(label)
                val r = sh(cmd)
                lastOut = (r.stdout + "\n" + r.stderr).trim()
                if (r.code != 0) { failedStep = label; failOut = lastOut; break }
            }
            val done = failedStep.isEmpty() && lastOut.contains("SETUP_DONE")
            scope.launch(Dispatchers.Main) {
                buildEnvBusy = false
                buildEnvStep = ""
                val msg = when {
                    !toolsOk -> "❌ 内置 busybox/arm64 工具包读取失败"
                    done -> "✅ 构建工具搭建完成(全程无 dpkg，绕开 SELinux)：JDK21/Gradle8.5/Android SDK(arm64 aapt2) 已就位"
                    else -> "❌ ${failedStep.ifBlank { "配置/验证" }}失败：" + failOut.ifBlank { lastOut }.take(900)
                }
                buildEnvMsg = msg
                // 同步"上次安装结果"：否则设置页那行永远停留在 rootfs 安装时的旧"缺少构建组件"提示
                dev.jishu.agent.core.EnvInstallState.reportBuildEnv(msg, done)
            }
        }
    }

    private fun runEnvToolCmd(tool: EnvToolItem, guestCmd: String, install: Boolean) {
        val cur = envToolState[tool.id] ?: ""
        if (cur.startsWith("…")) return
        envToolState = envToolState + (tool.id to "…${if (install) "安装" else "检测"}中")
        scope.launch(Dispatchers.IO) {
            val nd = ctx.applicationInfo.nativeLibraryDir
            val wrapped = dev.jishu.agent.core.ProotEnv.wrap(nd, guestCmd)
            val out = runtime().shell(wrapped, useRoot = false, timeoutSec = if (install) 600 else 60, workdir = null)
            val firstLine = { s: String -> s.trim().lineSequence().firstOrNull { it.isNotBlank() }?.take(70) ?: "" }
            val res = if (out.code == 0) {
                "✅ 已装" + firstLine(out.stdout).let { if (it.isBlank()) "" else "（$it）" }
            } else if (install) {
                "❌ 失败：" + firstLine(out.stderr.ifBlank { out.stdout }).ifBlank { "exit=${out.code}" }
            } else {
                "⬜ 未装"
            }
            scope.launch(Dispatchers.Main) { envToolState = envToolState + (tool.id to res) }
        }
    }

    /* ---------------- apt 一键换源（Ubuntu/Debian/Kali） ---------------- */

    var aptBusy by mutableStateOf(false)
        private set
    var aptResult by mutableStateOf<String?>(null)
        private set

    /** 把当前选中的 Ubuntu/Debian/Kali 环境的 apt 源一键换成国内镜像并 apt update。 */
    fun aptMirror(mirrorId: String) {
        if (aptBusy) return
        aptBusy = true
        scope.launch(Dispatchers.IO) {
            val res = try {
                val nd = ctx.applicationInfo.nativeLibraryDir
                val envTool = EnvTool(nd)
                val args = org.json.JSONObject().apply {
                    put("action", "apt_mirror")
                    if (mirrorId.isNotBlank()) put("mirror", mirrorId)
                }
                envTool.run(args, runtime())
            } catch (e: Exception) {
                "❌ 换源失败：${e.message}"
            }
            scope.launch(Dispatchers.Main) { aptResult = res; aptBusy = false }
        }
    }

    /* ---------------- 角色卡（模块四） ---------------- */

    var characters by mutableStateOf(CharacterCard.listFromJson(prefs.charactersJson))
        private set
    var activeCharacterId by mutableStateOf(prefs.activeCharacterId)
        private set

    fun saveCharacter(card: CharacterCard) {
        val list = characters.toMutableList()
        val idx = list.indexOfFirst { it.id == card.id }
        if (idx >= 0) list[idx] = card else list.add(card)
        characters = list
        prefs.charactersJson = CharacterCard.listToJson(list)
    }

    fun deleteCharacter(id: String) {
        characters = characters.filter { it.id != id }
        prefs.charactersJson = CharacterCard.listToJson(characters)
        if (activeCharacterId == id) { activeCharacterId = ""; prefs.activeCharacterId = "" }
        // 群聊里引用了这个角色的一并剔除：成员被删后群里还在按旧 id 调度，
        // 会出现空名字气泡；成员删光的群直接整组删掉，免得留下一个聊不通的空群。
        val affected = groups.filter { id in it.characterIds }
        if (affected.isNotEmpty()) {
            val pruned = affected.associate { g -> g.id to g.copy(characterIds = g.characterIds - id) }
            val empties = pruned.values.filter { it.characterIds.isEmpty() }.map { it.id }.toSet()
            groups = groups.filter { it.id !in empties }.map { pruned[it.id] ?: it }
            prefs.groupsJson = GroupChat.listToJson(groups)
            empties.forEach { prefs.setGroupMsg(groupMsgKey(it), "[]") }
            if (activeGroupId in empties) { activeGroupId = ""; groupMessages = emptyList() }
        }
    }

    fun setActiveCharacter(id: String) {
        activeCharacterId = id
        prefs.activeCharacterId = id
    }

    /**
     * 导入角色库 JSON。返回 (新增数, 覆盖数)。
     *
     * 为什么要分开报：按 id 相同的条目会被覆盖，只报「新增」的话，
     * 「导入一份和现有 id 完全相同的备份」会显示 0，看起来像导入失败，
     * 实际数据已经换新了。两个数都报，用户才知道到底发生了什么。
     */
    fun importCharacters(json: String): Pair<Int, Int> {
        val imported = CharacterCard.listFromJson(json)
        if (imported.isEmpty()) return 0 to 0
        val list = characters.toMutableList()
        var added = 0
        var updated = 0
        imported.forEach { c ->
            val idx = list.indexOfFirst { it.id == c.id }
            if (idx >= 0) { list[idx] = c; updated++ } else { list.add(c); added++ }
        }
        characters = list
        prefs.charactersJson = CharacterCard.listToJson(list)
        return added to updated
    }

    fun exportCharacters(): String = CharacterCard.listToJson(characters)

    fun activeCharacter(): CharacterCard? = characters.firstOrNull { it.id == activeCharacterId }

    /**
     * 旧内置预设合并迁移：把早期 6 个硬编码预设换成对应的专家条目。
     *
     * 为什么不能直接删：老用户可能已经把它设成会话角色、加进群聊、或调过启用/委派开关。
     * 所以先把开关与绑定关系搬到新 id 上，再删旧条目；新条目不存在（用户自己删过专家）
     * 就整体跳过，绝不凭空删掉用户还在用的角色。
     *
     * 幂等：迁完旧 id 就不在库里了，重复调用什么都不做。
     */
    private fun migrateLegacyPresets() {
        val list = CharacterCard.listFromJson(prefs.charactersJson).toMutableList()
        val byId = list.associateBy { it.id }
        var changed = false

        LEGACY_PRESET_ALIASES.forEach { (legacyId, expertId) ->
            val legacy = byId[legacyId] ?: return@forEach
            val expert = byId[expertId]
            if (expert == null) {
                // 对应专家不在库里（用户删过），保留旧条目，用户自己决定
                return@forEach
            }
            // 开关：用户在旧条目上的选择优先（旧条目是用户实际在用的那个）
            val merged = expert.copy(
                enabled = expert.enabled || legacy.enabled,
                delegatable = expert.delegatable || legacy.delegatable,
                // 会话/群聊绑定稍后统一改指向新 id，这里只搬开关
            )
            val idx = list.indexOfFirst { it.id == expertId }
            list[idx] = merged
            list.removeAll { it.id == legacyId }
            changed = true

            // 绑定关系改指向新 id：全局选用、会话、群聊成员、群聊消息发送者
            if (prefs.activeCharacterId == legacyId) prefs.activeCharacterId = expertId
            runCatching { repo.rebindCharacter(legacyId, expertId) }
            runCatching {
                val gs = GroupChat.listFromJson(prefs.groupsJson).map { g ->
                    if (legacyId in g.characterIds) {
                        g.copy(characterIds = g.characterIds.map { if (it == legacyId) expertId else it }.distinct())
                    } else g
                }
                prefs.groupsJson = GroupChat.listToJson(gs)
            }
        }

        if (changed) {
            characters = list
            prefs.charactersJson = CharacterCard.listToJson(list)
            activeCharacterId = prefs.activeCharacterId
        }
    }

    /* ---------------- 我的人设（user persona） ---------------- */

    var persona by mutableStateOf(prefs.persona)
        private set
    var usePersona by mutableStateOf(prefs.usePersona)
        private set

    fun savePersona(s: String) { persona = s; prefs.persona = s }
    fun setPersonaEnabled(b: Boolean) { usePersona = b; prefs.usePersona = b }

    /** 自动委派总开关：开启后主 Agent 可把子任务派发给"可委派"的专业角色(专家)执行 */
    var autoDelegate by mutableStateOf(prefs.autoDelegate)
        private set
    fun setAutoDelegateEnabled(b: Boolean) { autoDelegate = b; prefs.autoDelegate = b }

    /** 导入单张角色卡：PNG 字节（SillyTavern 标准 tEXt chara 块） */
    fun importCardBytes(bytes: ByteArray): CharacterCard? {
        val c = CharacterCardIO.readPngCard(bytes) ?: return null
        val fresh = c.copy(id = java.util.UUID.randomUUID().toString())
        saveCharacter(fresh)
        return fresh
    }

    /** 导入单张角色卡：JSON 文本 */
    fun importCardJson(text: String): CharacterCard? {
        val c = CharacterCard.fromJson(text.trim()) ?: return null
        val fresh = c.copy(id = java.util.UUID.randomUUID().toString())
        saveCharacter(fresh)
        return fresh
    }

    /** 导出角色卡为 PNG 字节（内嵌 chara 数据） */
    fun exportCardPng(card: CharacterCard): ByteArray? = CharacterCardIO.writePngCard(card)

    /* ---------------- 插件套件（模块三） ---------------- */

    /** 正在安装的 bundle id（null=空闲） */
    var pluginBusy by mutableStateOf<String?>(null)
        private set
    var pluginMsg by mutableStateOf("")
        private set

    /** 已安装的技能名集合 */
    fun installedSkillNames(): Set<String> =
        runCatching { dev.jishu.agent.tools.Skills.list(runtime()).map { it.first }.toSet() }.getOrDefault(emptySet())

    /** 一键装配件（安装事务：批量 create 技能，统计新增/已存在/失败） */
    fun installBundle(bundle: PluginBundle) {
        if (pluginBusy != null) return
        pluginBusy = bundle.id
        pluginMsg = ""
        scope.launch(Dispatchers.IO) {
            var ok = 0; var skip = 0; var fail = 0
            bundle.skills.forEach { sk ->
                val r = runCatching { dev.jishu.agent.tools.SkillImporter.create(ctx, sk.name, sk.markdown) }
                if (r.isSuccess) {
                    if (r.getOrNull()?.overwrote == true) ok++ else skip++
                } else fail++
            }
            // 环境真装：ENV_TOOLS 工具(python/uv/node/apk) 走 installEnvTool(异步,进度见设置页环境状态)；
            // 特殊 "build_env" = 构建 rootfs(gradle/java/SDK/Maven)，EnvInstallState 单飞后台安装。
            var envTriggered = 0; var buildEnv = false; var buildEnvReady = false; var buildEnvSetup = false; var buildEnvMissing: List<String> = emptyList()
            var envOk = 0; var envFail = 0; val envFailMsgs = mutableListOf<String>()
            bundle.envToolIds.forEach { id ->
                if (id == "build_env") {
                    // Android 全栈要的是构建组件(JDK/Gradle/SDK)就绪，不是仅有 bin/bash
                    // (放宽校验后，在线裸 Debian 也有 bin/bash，但编 APK 的组件仍缺)
                    val coreReady = dev.jishu.agent.core.RootfsInstaller.verify(
                        dev.jishu.agent.core.RootfsInstaller.suPath(),
                        dev.jishu.agent.core.ProotEnv.ENV_VERSION,
                    ).first
                    val missingBuild = dev.jishu.agent.core.ProotEnv.BUILD_COMPONENTS.filterNot {
                        java.io.File(dev.jishu.agent.core.ProotEnv.ROOTFS, it).exists()
                    }
                    when {
                        coreReady && missingBuild.isEmpty() -> buildEnvReady = true
                        !coreReady && dev.jishu.agent.core.EnvInstallState.start(ctx, downloadUrl = prefs.envUrl(prefs.selectedEnvId).ifBlank { null }, stripComponents = linuxEnvById(prefs.selectedEnvId).stripComponents) -> buildEnv = true
                        coreReady && missingBuild.isNotEmpty() -> { setupBuildEnv(); buildEnvSetup = true }
                        else -> buildEnvMissing = missingBuild.ifEmpty { dev.jishu.agent.core.ProotEnv.BUILD_COMPONENTS }
                    }
                    envTriggered++
                } else {
                    ENV_TOOLS.find { it.id == id }?.let { tool ->
                        val (done, res) = installEnvToolSync(tool)
                        if (done) envOk++ else { envFail++; if (envFailMsgs.size < 3) envFailMsgs += "${tool.name} ${res}" }
                        envTriggered++
                    }
                }
            }
            scope.launch(Dispatchers.Main) {
                pluginBusy = null
                val toolPart = if (envOk + envFail > 0) {
                    if (envFail > 0) "环境工具 成功 $envOk · 失败 $envFail（${envFailMsgs.joinToString("；")}）"
                    else "环境工具 $envOk 项已装好"
                } else ""
                val envPart = when {
                    envTriggered == 0 -> ""
                    buildEnvReady -> " · 构建环境已就绪（JDK21+Gradle8.5+SDK34）" + if (toolPart.isNotEmpty()) "；$toolPart" else ""
                    buildEnv -> " · 已触发构建环境安装（gradle/java/SDK 后台进行，进度见设置页）" + if (toolPart.isNotEmpty()) "；$toolPart" else ""
                    buildEnvSetup -> " · 正在线搭建构建工具(apt JDK/Gradle + 下载 Android SDK，约十几分钟，完成后设置页会显示就绪；maven 依赖首次构建在线拉)" + if (toolPart.isNotEmpty()) "；$toolPart" else ""
                    buildEnvMissing.isNotEmpty() -> " · 在线 Linux 缺构建组件（${buildEnvMissing.joinToString(", ") { it.substringAfterLast('/') }}），编 APK 需补装：① 设置页切「完整构建环境」并配 EulerOS 下载地址（或改装 full 包）；② 或终端 apt install openjdk-21-jdk-headless gradle 自装（SDK/aapt2 需 full 包）。" + if (toolPart.isNotEmpty()) "；$toolPart" else ""
                    toolPart.isNotEmpty() -> " · $toolPart"
                    else -> " · 环境工具已触发（结果见设置页环境状态）"
                }
                pluginMsg = "「${bundle.name}」装配完成：技能 新增/更新 $ok · 已存在 $skip · 失败 $fail$envPart"
            }
        }
    }

    /* ---------------- 群聊（模块五） ---------------- */

    var groups by mutableStateOf(GroupChat.listFromJson(prefs.groupsJson))
        private set
    var activeGroupId by mutableStateOf("")
        private set
    var groupMessages by mutableStateOf<List<GroupMsg>>(emptyList())
        private set
    var groupSpeaking by mutableStateOf(false)
        private set
    /** 群聊最近一次发言失败的提示；不写进 groupMessages，避免污染下一轮 history。 */
    var groupError by mutableStateOf<String?>(null)
        private set

    fun clearGroupError() {
        groupError = null
    }

    fun activeGroup(): GroupChat? = groups.firstOrNull { it.id == activeGroupId }

    fun openGroup(id: String) {
        activeGroupId = id
        groupMessages = loadGroupMessages(id)
    }

    fun closeGroup() {
        activeGroupId = ""
        groupMessages = emptyList()
    }

    /** 群聊消息持久化：之前退群就清空，用户回看不了记录。按群 id 分键存，限最近 50 条控体积 */
    private fun groupMsgKey(groupId: String) = "group_msgs_$groupId"

    private fun loadGroupMessages(groupId: String): List<GroupMsg> {
        if (groupId.isBlank()) return emptyList()
        // 旧版本把群聊记录塞在主 prefs(jishu.xml) 里。读到旧 key 就搬到独立文件，
        // 并把这个 key 从主文件删掉（用主文件的接口删，不是新文件的），之后不再重复搬。
        val legacy = prefs.kv(groupMsgKey(groupId), "")
        val raw = if (legacy.isNotBlank()) {
            prefs.setGroupMsg(groupMsgKey(groupId), legacy)   // 写进 jishu_group_msgs.xml
            prefs.removeKv(groupMsgKey(groupId))              // 从 jishu.xml 移除
            legacy
        } else {
            prefs.groupMsg(groupMsgKey(groupId), "[]")
        }
        return GroupChatLogic.parseMessages(raw)
    }

    private fun persistGroupMessages(groupId: String) {
        if (groupId.isBlank()) return
        prefs.setGroupMsg(groupMsgKey(groupId), GroupChatLogic.messagesToJson(groupMessages.takeLast(50)))
    }

    fun createGroup(name: String, characterIds: List<String>, mode: String = "round", scenario: String = "") {
        val g = GroupChat(id = java.util.UUID.randomUUID().toString(), name = name, characterIds = characterIds, mode = mode, scenario = scenario.trim())
        groups = groups + g
        prefs.groupsJson = GroupChat.listToJson(groups)
        activeGroupId = g.id
        groupMessages = emptyList()
    }

    fun deleteGroup(id: String) {
        groups = groups.filter { it.id != id }
        prefs.groupsJson = GroupChat.listToJson(groups)
        prefs.setGroupMsg(groupMsgKey(id), "[]")
        if (activeGroupId == id) { activeGroupId = ""; groupMessages = emptyList() }
    }

    fun setGroupMode(mode: String) {
        val g = activeGroup() ?: return
        groups = groups.map { if (it.id == g.id) g.copy(mode = mode) else it }
        prefs.groupsJson = GroupChat.listToJson(groups)
    }

    /**
     * 群聊发言：用户说一句，多个角色依次接话（连发言）。
     *
     * 之前一次只回一个角色，"群聊"名不副实——没有互相接话的讨论感。
     * 现在按调度模式生成本轮发言队列，逐位生成；后发言者的上下文里
     * 包含前面角色本轮刚说的话，于是形成"你一句我一句"的群聊效果。
     * 每条消息生成后立即落 UI + 持久化，下一位的 history 才能看到它。
     */
    fun groupSpeak(userText: String) {
        val g = activeGroup() ?: return
        if (groupSpeaking || userText.isBlank()) return
        val chars = g.characterIds.mapNotNull { cid -> characters.firstOrNull { it.id == cid } }
        if (chars.isEmpty()) return
        groupMessages = groupMessages + GroupMsg(true, "我", "🧑", userText)
        persistGroupMessages(g.id)
        groupSpeaking = true
        groupError = null
        scope.launch(Dispatchers.IO) {
            // 选人失败也不能静默：直接告诉用户这一轮为什么没人说话
            var queueErr: String? = null
            val queue = runCatching { buildSpeakQueue(g, chars, userText) }.getOrElse { e ->
                Log.e("GroupChat", "buildSpeakQueue failed", e)
                dev.jishu.agent.core.Safe.warn("group-queue", e)
                queueErr = "选人失败：${e.javaClass.simpleName} ${e.message ?: ""}".trim()
                emptyList()
            }
            if (queue.isEmpty()) {
                scope.launch(Dispatchers.Main) {
                    groupError = queueErr ?: "本轮没有角色接话（可尝试 @某位角色，或换个说法）"
                    groupSpeaking = false
                }
                return@launch
            }
            Log.i("GroupChat", "speak start, queue=" + queue.map { it.name })
            var lastErr: String? = null
            for (speaker in queue) {
                speakOnce(g, chars, speaker)?.let { lastErr = it }
            }
            scope.launch(Dispatchers.Main) {
                groupError = lastErr
                groupSpeaking = false
            }
        }
    }

    /**
     * 长按插话：只问某一个角色。用户消息也进历史(标注"追问")，
     * 然后该角色单独回一条——不触发群聊连发，不打断群里的节奏。
     */
    fun groupAsk(characterId: String, userText: String) {
        val g = activeGroup() ?: return
        if (groupSpeaking || userText.isBlank()) return
        val speaker = characters.firstOrNull { it.id == characterId } ?: return
        val chars = g.characterIds.mapNotNull { cid -> characters.firstOrNull { it.id == cid } }
        groupMessages = groupMessages + GroupMsg(true, "我", "🧑", "追问 ${speaker.name}：$userText")
        persistGroupMessages(g.id)
        groupSpeaking = true
        groupError = null
        scope.launch(Dispatchers.IO) {
            val err = speakOnce(g, chars, speaker)
            scope.launch(Dispatchers.Main) {
                groupError = err
                groupSpeaking = false
            }
        }
    }

    /** 单次发言：一个角色基于当前群历史生成一条，落 UI + 持久化。speakOnce 之间串行调用。 */
    private suspend fun speakOnce(g: GroupChat, chars: List<CharacterCard>, speaker: CharacterCard): String? {
        val sys = buildGroupSystem(g, chars, speaker)
        val history = groupMessages.filter { it.content.isNotBlank() }.map { m ->
            if (m.isUser) ChatMessage(Role.USER, m.content)
            else ChatMessage(Role.ASSISTANT, "${m.name}：${m.content}")
        }
        val msgs = listOf(ChatMessage(Role.SYSTEM, sys)) + history
        val sb = StringBuilder()
        // 失败不再静默：返回一句话给调用方落到群聊里，同时写 engine.log 留痕
        var fail: String? = null
        try {
            dev.jishu.agent.llm.OpenAiClient(prefs).stream(msgs, emptyList<dev.jishu.agent.core.ToolSpec>()).collect { ev ->
                if (ev is dev.jishu.agent.llm.StreamEvent.Delta) sb.append(ev.text)
            }
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
            Log.e("GroupChat", "stream failed for " + speaker.name, e)
            dev.jishu.agent.core.Safe.warn("group-speak:${speaker.name}", e)
            fail = "${speaker.name} 发言失败：${e.javaClass.simpleName} ${e.message ?: ""}".trim()
        }
        val reply = sb.toString().trim()
        if (reply.isNotBlank()) {
            val msg = GroupMsg(false, speaker.name, speaker.avatar, reply, speaker.id)
            // join() 等主线程把消息落地，下一位的 history 才能读到这句
            scope.launch(Dispatchers.Main) {
                groupMessages = groupMessages + msg
                persistGroupMessages(g.id)
            }.join()
        } else if (fail == null) {
            // 流结束但一个字都没吐出来：同样是失败，别让用户以为角色「已读不回」
            dev.jishu.agent.core.EngineLog.log("safe", "group-speak:${speaker.name} EMPTY_REPLY")
            fail = "${speaker.name} 没有返回内容（回复为空）"
        }
        return fail
    }

    /** 本轮发言队列：谁先说、几个人接。smart 模式会先问模型"该谁接话"。 */
    private suspend fun buildSpeakQueue(g: GroupChat, chars: List<CharacterCard>, userText: String): List<CharacterCard> {
        return when (g.mode) {
            "mention" -> GroupChatLogic.mentionPick(chars, userText)
            "summary" -> chars // 圆桌：全员各一句
            "smart" -> {
                // 智能选人：先让模型判断这个话题跟谁最相关(只回角色名)，
                // 命中则该角色+轮替下一位共 2 人；解析失败/调用失败静默回退轮替。
                val picked = runCatching { pickSmartSpeaker(chars, userText) }.getOrNull()
                if (picked != null) {
                    val idx = chars.indexOfFirst { it.id == picked.id }
                    listOf(picked, chars[(idx + 1) % chars.size]).distinctBy { it.id }
                } else {
                    roundQueue(chars)
                }
            }
            else -> roundQueue(chars)
        }.distinctBy { it.id }
    }

    /** 轮替队列：从上次最后发言者的下一位起，连发 2 人(成员只有 1 人时就 1 人)。 */
    private fun roundQueue(chars: List<CharacterCard>): List<CharacterCard> =
        GroupChatLogic.roundPick(chars, groupMessages.lastOrNull { !it.isUser }?.characterId ?: "")

    /** 问模型"这个话题谁接话最合适"，只回一个角色名；解析不出返回 null(调用方回退轮替)。 */
    private suspend fun pickSmartSpeaker(chars: List<CharacterCard>, userText: String): CharacterCard? {
        if (chars.isEmpty()) return null
        val msgs = GroupChatLogic.smartPickerMessages(chars, userText)
        val sb = StringBuilder()
        try {
            dev.jishu.agent.llm.OpenAiClient(prefs).stream(msgs, emptyList<dev.jishu.agent.core.ToolSpec>()).collect { ev ->
                if (ev is dev.jishu.agent.llm.StreamEvent.Delta) sb.append(ev.text)
            }
        } catch (_: Throwable) { return null }
        return GroupChatLogic.matchSpeaker(chars, sb.toString())
    }

    /**
     * 导出群聊为 Markdown，落 /sdcard/Download/JiShu-group-{群名}-{时间}.md。
     * 返回文件路径(失败返回 null，由调用方 toast)。
     */
    fun exportGroupMarkdown(): String? {
        val g = activeGroup() ?: return null
        val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(java.util.Date())
        val md = GroupChatLogic.toMarkdown(g, characters, groupMessages)
        return try {
            val f = java.io.File("/sdcard/Download", "JiShu-group-${g.name}-$stamp.md")
            f.parentFile?.mkdirs()
            f.writeText(md)
            f.absolutePath
        } catch (e: Throwable) {
            android.util.Log.e("GroupChat", "export failed", e)
            null
        }
    }

    private fun buildGroupSystem(g: GroupChat, chars: List<CharacterCard>, speaker: CharacterCard): String =
        GroupChatLogic.buildSystem(g, chars, speaker)

    /**
     * 切到某个已保存的模型档案（对话页顶部直接切，不必跑设置页）。
     *
     * 两件事同时做：
     *  1) 改全局当前档案 —— 新建的会话从这里继承默认模型；
     *  2) 把这个选择绑到当前会话 —— 回头翻旧会话时，它仍用当时那个模型，不会被你后来换的模型改掉口径。
     * 也就是「全局是默认值，会话是就近覆盖」。
     */
    fun switchModel(id: String) {
        prefs.selectProfile(id)
        prefs.touchRecentProfile(id)
        if (sessionId > 0) runCatching { repo.setSessionModel(sessionId, id) }
        sessionModelId = id
        configVersion++
    }

    /**
     * 当前会话绑定的模型档案 id（空表示未绑定，跟随全局）。
     *
     * 用状态字段缓存而不是每次读库：顶栏 chip 在每次重组时都要显示它，
     * 在 composable 里同步查 SQLite 会把 IO 带到渲染路径上。
     */
    var sessionModelId by mutableStateOf("")
        private set

    private fun refreshSessionModel() {
        sessionModelId = runCatching { repo.sessionBindings(sessionId).modelProfile }.getOrDefault("")
    }

    /** 当前会话实际生效的模型名：优先会话绑定，绑定失效则回落到全局。 */
    fun currentModelName(): String {
        val id = sessionModelId
        if (id.isNotBlank()) {
            prefs.profiles.firstOrNull { it.id == id }?.let { return it.name }
        }
        return prefs.activeProfile.name
    }

    /** 设置思考等级：off / low / medium / high */
    fun setThinkingLevel(level: String) {
        if (level == prefs.thinkingLevel) return
        prefs.thinkingLevel = level
        configVersion++
    }

    /** 拉某个端点的模型清单（设置页用：地址与 key 可以是还没保存的输入） */
    suspend fun fetchModels(baseUrl: String, apiKey: String): Result<List<String>> =
        dev.jishu.agent.llm.OpenAiClient(prefs).fetchModels(baseUrl, apiKey)


    /** 审批无人应答时的等待上限（秒）。超时自动拒绝，任务不会永久卡住。 */
    private val APPROVAL_TIMEOUT_SEC = 300

    /** 跨会话长期记忆（与模型配置一起存在 files/memory.json） */
    val memory = dev.jishu.agent.core.MemoryStore(ctx.filesDir)

    // 提示词分层资产：首启释放 assets/prompts 到 filesDir/prompts（已存在不覆盖，保留用户修改）
    init { dev.jishu.agent.core.PromptAssets.init(ctx) }

    val gitRepo = GitRepo(ctx.applicationInfo.nativeLibraryDir)

    val registry = ToolRegistry(
        listOf(
            ShellTool(prefs),
            ReadTool(), WriteTool(), EditTool(), LsTool(), GlobTool(), GrepTool(), ProjectIndexTool(),
            DirectoryTreeTool(), ReadMultipleTool(), AskUserTool(),
            UiDumpTool(), UiActionTool(), ScreenshotTool(), BgTool(prefs),
            UiFindTool(), UiStatusTool(), UiGuideTool(),
            ClipGetTool(ctx), ClipSetTool(ctx),
            MemoryTool(memory, MemoryTool.Mode.SAVE), MemoryTool(memory, MemoryTool.Mode.QUERY),
            MemoryTool(memory, MemoryTool.Mode.LIST), MemoryTool(memory, MemoryTool.Mode.DELETE),
            NotifyListTool(ctx), NotifyClearTool(),
            WebFetchTool(), HttpRequestTool(), WebSearchTool(),
            CalendarTool(ctx), UsageStatsTool(ctx),
            // 脚本库：一套点击流程存下来，以后一条命令重跑
            ScriptListTool(), ScriptReadTool(), ScriptSaveTool(), ScriptRunTool(), ScriptDeleteTool(),
            AppListTool(ctx), AppLaunchTool(ctx), AppStopTool(ctx), AppClearTool(ctx),
            SkillListTool(), SkillReadTool(), NoteTool(),
            // 会话任务：多步骤指令的执行进度，落 DB，压缩/重启都不丢
            TaskPlanTool(repo), TaskUpdateTool(repo), TaskListTool(repo),
            // 自带构建管道：proot 二进制随 APK 打包，rootfs 在 /data/local/tmp
            EnvTool(ctx.applicationInfo.nativeLibraryDir),
            BuildTool(ctx.applicationInfo.nativeLibraryDir, repo, prefs.projectDir),
            // GitHub 远程辅：默认关，设置里开并配 token 才生效；push/pr 走人工审批
            GitTool(ctx.applicationInfo.nativeLibraryDir, prefs.githubStore, { prefs.githubEnabled }, repo),
            SysCtlTool(),
        )
    )

    val engine = AgentEngine(
        ctx, prefs, repo, registry,
        File(ctx.filesDir.absolutePath),
        File(ctx.cacheDir.absolutePath),
        memory,
    )

    // 专家委派：engine 建成后注册 delegate_task，闭包访问 engine + 角色库，并做防递归
    init {
        val delegateTool = DelegateTaskTool().apply {
            runner = { roleId, task ->
                if (engine.isInSubAgent()) "错误：专家不能再委派(防止无限递归)，请自己完成或直接给出结论。"
                else engine.runSubAgent(roleId, task)
            }
            rolesProvider = { characters.filter { it.enabled && it.delegatable }.map { it.id to it.name } }
        }
        registry.register(delegateTool)
        // 多 Agent 团队派遣：dispatcher 闭包访问 teamRepo/prefs/gitRepo，工具层零依赖
        val dispatchTool = DispatchTeamTool().apply {
            dispatcher = { goal, specs -> teamDispatch(goal, specs) }
        }
        registry.register(dispatchTool)
    }

    /* ================= 多 Agent 团队（CodeForge 移植） =================
     * 一个项目内多个子 Agent 在独立 git 分支 + worktree 并行干活：
     * 模型分三档按任务类型自动分配；全局并行度配额（所有项目共享）；
     * 每项目分支上限，派遣前自动无损清理；单任务可手动指定模型；
     * 子 Agent 干完进 REVIEWED，由主对话逐个审查合并。 */

    val teamRepo = TeamRepo(repo.db)
    private val teamRunner = TeamRunner(
        ctx, prefs, repo, teamRepo, registry,
        File(ctx.filesDir.absolutePath), File(ctx.cacheDir.absolutePath), memory,
    )

    /** 看板用的任务列表（按项目聚合，跨会话）。 */
    var teamTasks by mutableStateOf<List<TeamTask>>(emptyList())
        private set

    /** 运行中/排队中任务的 Job：停任务、取消用。 */
    private val teamJobs = mutableMapOf<String, Job>()

    /** 当前正在跑的子 Agent 数（全局计数，配合 teamMaxParallel 轮询排队，额度改动即时生效）。 */
    private val teamRunning = java.util.concurrent.atomic.AtomicInteger(0)

    /** 刷新团队任务缓存。派遣/状态变化/审查操作后调用。 */
    fun refreshTeamTasks() {
        val project = prefs.projectDir
        scope.launch {
            val list = withContext(Dispatchers.IO) {
                if (project.isBlank()) emptyList() else teamRepo.listByProject(project)
            }
            teamTasks = list
        }
    }

    /**
     * 模型分档解析：CODE→强模型；TEST→中档；DOCS/RESEARCH→轻量。
     * 逐级回退：轻空→中、中空→强、强空→空串（引擎回退主对话当前模型）。
     * spec.model 非空（派遣确认里手动指定）时优先，仅本次生效。
     */
    private fun resolveTeamModel(type: String, manual: String = ""): String {
        if (manual.isNotBlank()) {
            // 手动指定允许写模型名或档案 id：匹配到档案归一成 id；匹配不到（手打错名字）回退分档解析，
            // 避免把非档案 id 写进会话导致引擎 profileFor 找不到又静默回退当前模型
            val hit = prefs.profiles.firstOrNull { it.id == manual || it.model == manual || it.name == manual }
            return hit?.id ?: ""
        }
        return when (type) {
            TeamTask.TYPE_CODE -> prefs.teamModelStrong
            TeamTask.TYPE_TEST -> prefs.teamModelMedium.ifBlank { prefs.teamModelStrong }
            else -> prefs.teamModelLight
                .ifBlank { prefs.teamModelMedium }
                .ifBlank { prefs.teamModelStrong }
        }
    }

    /**
     * 派遣一批子任务（DispatchTeamTool 与看板 UI 共用入口）。
     * 返回人类可读结果：任务 id 清单 + 调度状态；额度不足时返回错误与清理情况。
     */
    suspend fun teamDispatch(goal: String, specs: List<TeamTaskSpec>): String {
        if (!prefs.gitEnabled) return "错误：多 Agent 团队依赖 git 分支隔离，请在能力页「多 Agent 团队与 Git」卡片里开启 git 分支隔离"
        val project = prefs.projectDir
        if (project.isBlank()) return "错误：未设置项目目录（设置里指定后再派遣）"
        // 项目还不是 git 仓库就地初始化：团队模式的第一站（与主对话建分支共用同一就绪逻辑）
        if (!ensureProjectGit(project)) return "错误：git 就绪失败，请检查项目目录权限"

        // 分支上限检查：超额先自动无损清理已终结任务的残留分支，仍超额才拒绝
        val limit = prefs.teamMaxBranches
        var cleaned = 0
        if (teamRepo.activeBranchCount(project) + specs.size > limit) {
            cleaned = teamCleanupStaleBranches(project)
        }
        val active = teamRepo.activeBranchCount(project)
        if (active + specs.size > limit) {
            return "错误：分支额度不足——项目「${File(project).name}」上限 $limit 个并行分支，" +
                "当前占用 $active，本批 $specs.size（已自动清理 $cleaned 个残留分支仍超额）。" +
                "请先到能力页看板合并或停止部分任务。"
        }

        // 逐任务落 PENDING：分支名 team/<id>，模型按档位（或手动指定）解析
        val created = specs.map { spec ->
            val id = "t-" + java.util.UUID.randomUUID().toString().take(8)
            teamRepo.insert(
                TeamTask(
                    id = id,
                    sessionId = sessionId,
                    projectDir = project,
                    title = spec.title,
                    instruction = spec.instruction,
                    type = spec.type,
                    status = TeamTask.STATUS_PENDING,
                    branch = "team/$id",
                    modelId = resolveTeamModel(spec.type, spec.model),
                    characterId = spec.characterId,
                )
            )
            id
        }
        refreshTeamTasks()
        created.forEach { scheduleTeamTask(it) }

        val running = teamRunning.get().coerceAtMost(prefs.teamMaxParallel)
        val queued = created.size - running
        val lines = created.mapNotNull { id -> teamRepo.get(id)?.let { "${it.id} ${it.title}（${it.type}）" } }
        return "已派遣 ${created.size} 个子任务（目标：$goal）。\n" +
            "并行上限 ${prefs.teamMaxParallel}：$running 个已启动${if (queued > 0) "，$queued 个排队等待" else ""}。\n" +
            lines.joinToString("\n") + "\n" +
            "子 Agent 在独立分支工作，完成后进待审查队列，由你逐个审查合并。"
    }

    /** 调度一个任务：轮询等并行额度（全局配额），拿到就跑。 */
    private fun scheduleTeamTask(id: String) {
        val job = scope.launch {
            // 排队等待全局并行额度：轮询而非 Semaphore，teamMaxParallel 改动即时生效
            while (teamRunning.get() >= prefs.teamMaxParallel) { delay(400) }
            teamRunning.incrementAndGet()
            try {
                runTeamTask(id)
            } finally {
                teamRunning.decrementAndGet()
            }
        }
        teamJobs[id] = job
        // 条件删除：打回重做会在旧 job 收尾前注册新 job，直接 remove(id) 会把新 job 误删导致停不掉
        job.invokeOnCompletion { if (teamJobs[id] === job) teamJobs.remove(id) }
    }

    /** 跑一个任务：建 worktree → 子引擎执行 → 状态回流（REVIEWED/回退重排/FAILED）。 */
    private suspend fun runTeamTask(id: String) {
        val task = teamRepo.get(id) ?: return
        teamRepo.update(id) { it.copy(status = TeamTask.STATUS_RUNNING) }
        refreshTeamTasks()
        val rt = runtime()
        val project = task.projectDir
        val workdir = worktreePathFor(project, task.branch)
        val wr = gitRepo.worktreeAdd(rt, project, task.branch, workdir)
        // 分支已存在（打回重做的第二次及以后）：清掉旧 worktree 挂载再挂新的
        if (wr.code != 0 && !wr.stdout.contains("===GIT_RC=0===") && task.retries > 0) {
            gitRepo.worktreeRemove(rt, project, workdir)
            gitRepo.worktreeAdd(rt, project, task.branch, workdir)
        }
        teamRepo.update(id) { it.copy(workdir = workdir) }

        val outcome = teamRunner.runTask(task, task.modelId, task.branch, workdir)
        val brief = outcome.summary.take(2000)
        if (outcome.ok) {
            teamRepo.update(id) { it.copy(status = TeamTask.STATUS_REVIEWED, result = brief) }
        } else if (task.retries < prefs.teamMaxRetries) {
            // 回退重排：retries+1 重新排队（换不换模型由用户在看板决定，这里原样重试）
            teamRepo.update(id) { it.copy(status = TeamTask.STATUS_PENDING, retries = it.retries + 1, result = "第 ${it.retries + 1} 次失败：${brief.take(300)}") }
            scheduleTeamTask(id)
        } else {
            teamRepo.update(id) { it.copy(status = TeamTask.STATUS_FAILED, result = "回退 ${prefs.teamMaxRetries} 次后仍失败：${brief.take(500)}") }
        }
        refreshTeamTasks()
    }

    /** 看板 UI 的派遣包装：内部起协程跑 suspend 的 teamDispatch，结果落 notice。 */
    fun dispatchTeamFromUi(goal: String, specs: List<TeamTaskSpec>) {
        scope.launch {
            val msg = teamDispatch(goal, specs)
            notice = msg.take(300)
        }
    }

    /** 无损清理：删已终结（MERGED/FAILED/STOPPED）任务残留的 worktree + 分支，返回清理数。 */
    private fun teamCleanupStaleBranches(project: String): Int {
        val rt = runtime()
        var n = 0
        teamRepo.listByProject(project)
            .filter { it.status in setOf(TeamTask.STATUS_MERGED, TeamTask.STATUS_FAILED, TeamTask.STATUS_STOPPED) }
            .forEach { t ->
                if (t.branch.isBlank()) return@forEach
                if (t.workdir.isNotBlank()) runCatching { gitRepo.worktreeRemove(rt, project, t.workdir) }
                runCatching { gitRepo.deleteBranch(rt, project, t.branch) }
                n++
            }
        return n
    }

    /** 审查合并：把任务分支合并进主工作区（--no-ff 保留任务轨迹），成功后释放分支。 */
    fun mergeTeamTask(id: String) {
        scope.launch {
            val task = teamRepo.get(id) ?: return@launch
            val rt = runtime()
            val m = withContext(Dispatchers.IO) { gitRepo.merge(rt, task.projectDir, task.branch, "merge: ${task.title}") }
            if (m.code == 0 || m.stdout.contains("===GIT_RC=0===")) {
                teamRepo.update(id) { it.copy(status = TeamTask.STATUS_MERGED) }
                if (task.workdir.isNotBlank()) runCatching { gitRepo.worktreeRemove(rt, task.projectDir, task.workdir) }
                runCatching { gitRepo.deleteBranch(rt, task.projectDir, task.branch) }
                notice = "已合并「${task.title}」到主对话"
            } else {
                notice = "合并「${task.title}」失败/有冲突：${(m.stderr.ifBlank { m.stdout }).take(200)}"
                // 把冲突文件列表捞出来，看板才能给"用我的/用它的"辅助解决
                loadTeamConflicts(task.id, task.projectDir, task.branch)
            }
            refreshTeamTasks()
            refreshGitStatus()
        }
    }

    /* ---------------- 团队看板增强：子任务改动 + 冲突辅助 ---------------- */

    /** 当前主仓库的合并冲突态：哪个分支合过来的、哪些文件冲突。无冲突为 null。 */
    data class TeamConflict(
        val taskId: String,
        val projectDir: String,
        val branch: String,
        val files: List<String>,
    )

    var teamConflict by mutableStateOf<TeamConflict?>(null)
        private set

    /**
     * 子任务详情：分支相对 main 的改动统计 + 提交列表。
     * 回调里回拼好的纯文本，UI 直接塞进 Dialog(加载在 IO，回主线程刷新)。
     */
    fun loadTaskDiff(projectDir: String, branch: String, cb: (String) -> Unit) {
        if (branch.isBlank()) { cb("该任务没有分支信息"); return }
        scope.launch {
            val text = withContext(Dispatchers.IO) {
                val rt = runtime()
                val stat = runCatching { gitRepo.diffStat(rt, projectDir, branch) }.getOrNull()
                val log = runCatching { gitRepo.logSince(rt, projectDir, branch) }.getOrNull()
                buildString {
                    append("== 改动文件(相对 main) ==\n")
                    append(stat?.stdout?.substringBefore("===GIT_RC=")?.trim().orEmpty().ifBlank { "(无改动或分支不存在)" })
                    append("\n\n== 提交记录 ==\n")
                    append(log?.stdout?.substringBefore("===GIT_RC=")?.trim().orEmpty().ifBlank { "(无提交)" })
                }
            }
            cb(text)
        }
    }

    /** 读当前冲突文件列表(git diff --name-only --diff-filter=U)，有冲突则落 teamConflict。 */
    fun loadTeamConflicts(taskId: String, projectDir: String, branch: String) {
        scope.launch {
            val files = withContext(Dispatchers.IO) {
                val rt = runtime()
                val out = runCatching { gitRepo.conflictFiles(rt, projectDir) }.getOrNull()
                out?.stdout?.substringBefore("===GIT_RC=")?.lines()?.map { it.trim() }
                    ?.filter { it.isNotEmpty() }.orEmpty()
            }
            teamConflict = if (files.isEmpty()) null else TeamConflict(taskId, projectDir, branch, files)
        }
    }

    /** 某个冲突文件的三方内容：base(:1) / ours(:2) / theirs(:3)，回调用 (base, ours, theirs)。 */
    fun loadConflictStages(projectDir: String, file: String, cb: (String, String, String) -> Unit) {
        scope.launch {
            val t = withContext(Dispatchers.IO) {
                val rt = runtime()
                fun stage(n: Int): String = runCatching {
                    gitRepo.showStage(rt, projectDir, n, file)
                        .stdout.substringBefore("===GIT_RC=")
                }.getOrDefault("(读取失败)")
                Triple(stage(1), stage(2), stage(3))
            }
            cb(t.first, t.second, t.third)
        }
    }

    /**
     * 冲突裁决：side = "ours"(用主仓库的) / "theirs"(用分支的)。
     * checkout --ours/--theirs + git add，完成后刷新冲突列表。
     */
    fun resolveConflict(file: String, side: String, done: () -> Unit) {
        val c = teamConflict ?: return
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                gitRepo.resolveSide(runtime(), c.projectDir, file, side)
            }
            if (r) {
                notice = "已按「${if (side == "ours") "我的" else "它的"}」解决 $file"
                loadTeamConflicts(c.taskId, c.projectDir, c.branch)
            } else {
                notice = "解决失败，请手动处理"
            }
            done()
        }
    }

    /** 审查打回：REVIEWED → PENDING 重做（retries+1，重新排队）。 */
    fun reworkTeamTask(id: String) {
        val task = teamRepo.get(id) ?: return
        if (task.status != TeamTask.STATUS_REVIEWED) return
        teamRepo.update(id) { it.copy(status = TeamTask.STATUS_PENDING, retries = it.retries + 1) }
        scheduleTeamTask(id)
        refreshTeamTasks()
    }

    /** 停单个任务：取消协程（排队中的也能停），状态落 STOPPED，分支留给看板清理。 */
    fun stopTeamTask(id: String) {
        teamJobs.remove(id)?.cancel()
        teamRepo.update(id) { it.copy(status = TeamTask.STATUS_STOPPED) }
        refreshTeamTasks()
    }

    /** 删任务记录：先停，再删 worktree/分支，最后删库行。 */
    fun deleteTeamTask(id: String) {
        teamJobs.remove(id)?.cancel()
        val task = teamRepo.get(id)
        if (task != null && task.branch.isNotBlank()) {
            val rt = runtime()
            if (task.workdir.isNotBlank()) runCatching { gitRepo.worktreeRemove(rt, task.projectDir, task.workdir) }
            runCatching { gitRepo.deleteBranch(rt, task.projectDir, task.branch) }
        }
        teamRepo.delete(id)
        refreshTeamTasks()
    }

    var sessionId by mutableStateOf(0L)
        private set

    var messages = mutableStateListOf<UiMessage>()

    /**
     * 当前会话的归档摘要（模型侧只看得到它 + 之后的消息，原文仍在 messages 里）。
     *
     * 为什么单独放一个字段而不塞进 messages：压缩改成「水位线归档」后，摘要不再落库成
     * 一条 SYSTEM 消息（那样会跟真实消息混在一起、还要参与排序和下标计算）。
     * 它只是 sessions 表上的一个字段，界面读出来画成顶部一张卡片即可。
     */
    var compactDigest by mutableStateOf("")

    /** 已归档的最后一条消息 id；0 表示这条会话从未压缩过。界面用它标出「摘要分界线」 */
    var compactUpto by mutableStateOf(0L)

    /** 已归档的消息条数（仅用于摘要卡上显示「前 N 条已归档」） */
    var compactArchivedCount by mutableStateOf(0)

    /** 当前会话的任务清单（按创建顺序）。模型用 task_plan 建、task_update 改，这里只负责显示 */
    var tasks = mutableStateListOf<TaskItem>()

    /**
     * 「重新编辑」的一次性投递：把被撤回的用户消息送回输入框。
     * 输入框状态在 ChatScreen 内部，这里用一次性事件桥接，避免把草稿提升成全局状态。
     */
    var draftRequest by mutableStateOf("")
    /** 对话页输入框文字：提升到 AppState，切页面/切 tab 不再丢。 */
    var chatInput by mutableStateOf("")
    /**
     * 待发附件：同 chatInput 提升到 AppState。原来 remember 在 ChatScreen 里，
     * 切 tab(页 Composable 销毁)/回桌面进程被 ROM 回收后重进，选好的图片文件全丢，
     * 用户得重新选一遍。提升后只要 Activity 还活着就在，发送时清空。
     */
    var pendingAtts by mutableStateOf<List<Attachment>>(emptyList())
    // 各页主滚动 state：提升到 AppState，切 tab / 页内返回(如角色详情返回列表)时
    // 页 Composable 销毁重建，用同一个 state 实例就能恢复滚动位置，不再回顶/跳一下
    // (原来 remember 在页内，销毁即丢)。只放"页面主滚动"；对话框/思考块/限高块内的
    // 子滚动是临时态，不提。对话页 listState 按需求不动(随停看历史不被拉)。
    val charsList = LazyListState()
    val settingsScroll = ScrollState(0)
    // 能力/脚本/对话页主滚动 state 同理提升(终端/群聊消息流有 auto-scroll，按需求不碰)。
    // 对话页 listState 用法全部是"读/操作同一实例"，换成 AppState 实例后逻辑一行不改，
    // 只是跨 tab 保持位置，正好修"回对话页跳一下"，不破坏随停不被拉。
    val toolsList = LazyListState()
    val scriptsList = LazyListState()
    val chatList = LazyListState()
    // 设置页/能力页/机枢环境卡的展开分区：提升到 AppState，切 tab 再回来
    // 不再重置成折叠(原来 remember 在页内，页 Composable 销毁即丢，切走再回全收了)
    var settingsOpen by mutableStateOf("")
    var toolsExpanded by mutableStateOf<String?>(null)
    var envOpenEnv by mutableStateOf(false)
    var envOpenLinux by mutableStateOf(false)
    var envOpenApt by mutableStateOf(false)
    var envOpenBuild by mutableStateOf(false)
    var envOpenPlugin by mutableStateOf(false)
    var envOpenTool by mutableStateOf(false)
    var streamingText by mutableStateOf("")
    var streamingReasoning by mutableStateOf("")
    // 流式增量先攒在缓冲里，按 STREAM_FLUSH_MS 刷一次 Compose 状态。
    // 每个 token 直接写 state 会让长回答整段重新排版（Text measure 是 O(n)），
    // 跟随滚动时每帧都在排版几万字，于是掉帧；攒批后 measure 次数直接降一个量级。
    private val streamBuf = StringBuilder()
    private val reasonBuf = StringBuilder()
    private var streamFlushJob: Job? = null
    var busy by mutableStateOf(false)

    /**
     * 会话内容正在加载（冷启动 / 切会话）。
     *
     * 存在的唯一目的：加载完成前不要显示「空会话」引导。此时 messages 还是空的，
     * EmptyState 一旦露出来、紧接着消息又涌进来，就是一次明显的闪烁。
     */
    var loading by mutableStateOf(false)
        private set

    /** 会话加载任务：切会话时取消上一个，避免旧会话的消息晚一步写进新会话 */
    private var reloadJob: Job? = null

    /** 任务面板刷新任务：同上，切换会话时丢弃过期结果 */
    private var tasksJob: Job? = null

    /**
     * 会话列表缓存。
     *
     * 原先 ToolsScreen 在 Composable 里直接调 repo.listSessions()，每次重组都跑一遍 SQL。
     * 改成界面只读这份缓存，查库统一由 refreshSessions() 发起。
     */
    var sessionMetas by mutableStateOf<List<SessionMeta>>(emptyList())

    /** 当前会话绑定的角色名（空=默认人格）。供对话页顶部显示，切换/绑定/解绑时同步。 */
    var sessionCharacterName by mutableStateOf("")
        private set

    /** 会话列表刷新任务：同上，丢弃过期结果 */
    private var sessionsJob: Job? = null

    var approval by mutableStateOf<ApprovalRequest?>(null)

    /** 模型中途提问（ask_user 工具）。非 null 时界面上必须弹出提问框，否则工具会一直挂起。 */
    var ask by mutableStateOf<AskBus.Ask?>(null)
    var askCustom by mutableStateOf("")

    /* ---------------- 系统分享接收 ---------------- */

    /**
     * 别的 App「分享」到机枢的东西先落在这里，由对话页取走并填进输入框。
     *
     * 为什么不用全局草稿：用户分享过来往往只想补一句「总结这个」再发，
     * 所以东西只放到输入框里、绝不自动发送——自动发等于替用户做了决定。
     */
    var shareText by mutableStateOf("")
        private set
    var shareUris by mutableStateOf<List<android.net.Uri>>(emptyList())
        private set
    /** 一次性信号：递增让对话页知道有新分享，避免重组时重复消费 */
    var shareTicket by mutableStateOf(0)
        private set

    /** 切页请求：-1 表示无请求。分享进来时要跳到对话页，那个状态在 JiShuApp 内部 */
    var tabRequest by mutableStateOf(-1)

    fun acceptShare(text: String, uris: List<android.net.Uri>) {
        if (text.isBlank() && uris.isEmpty()) return
        shareText = text
        shareUris = uris
        shareTicket += 1
        tabRequest = 0
    }

    fun consumeShare() {
        shareText = ""
        shareUris = emptyList()
    }

    /* ---------------- 脚本库 ---------------- */

    /**
     * 脚本库：UI 和 script_* 工具读写同一份文件存储。
     * 用户在页面上改一条、模型那边立刻就能读到，不存在两份数据不一致的问题。
     */
    val scripts = dev.jishu.agent.script.ScriptStore(ctx.filesDir)

    /** 列表版本号：File 变化不会触发重组，靠它手动刷新 */
    var scriptsVersion by mutableStateOf(0)
        private set

    /** 正在跑的脚本名；非 null 时页面上显示运行中并禁掉别的运行入口 */
    var runningScript by mutableStateOf<String?>(null)
        private set

    /**
     * 脚本逐步日志（实时追加），跑完替换成完整报告。
     *
     * 初始值留空，真正的历史日志由 [loadLastScriptLog] 在 IO 线程补上：
     * 原来这里直接调 restoreScriptLog()，而它是「列目录 + 逐个 readText + JSON 解析」
     * 全量扫一遍 scripts/，跑在 AppState 构造里就是主线程磁盘 IO，
     * 脚本攒到几十个时首帧会明显发顿。日志晚几十毫秒出现毫无影响。
     */
    var scriptLog by mutableStateOf("")
        private set

    /**
     * 冷启动恢复上次运行日志。
     * 日志现在随脚本一起落盘，重进 App 仍能看到「上次运行结果」，
     * 而不是打开就是一片空白、得再跑一遍才知道上次错在哪。
     */
    private fun restoreScriptLog(): String {
        val last = scripts.list().filter { it.lastRunAt > 0 && it.lastLog.isNotBlank() }
            .maxByOrNull { it.lastRunAt } ?: return ""
        return last.lastLog + "\n\n（以上为「${last.name}」${formatClock(last.lastRunAt)} 的运行记录）"
    }

    /** 启动后在 IO 线程补加载上次的运行日志，读完回主线程更新状态。 */
    fun loadLastScriptLog() {
        scope.launch(Dispatchers.IO) {
            val restored = runCatching { restoreScriptLog() }.getOrDefault("")
            if (restored.isNotBlank()) {
                scope.launch(Dispatchers.Main) {
                    // 别覆盖用户已经看到的新内容：只有还空着才填
                    if (scriptLog.isBlank()) scriptLog = restored
                }
            }
        }
    }

    /** 把时间戳渲染成 MM-dd HH:mm，用本地时区 */
    private fun formatClock(ts: Long): String =
        java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.getDefault())
            .format(java.util.Date(ts))

    private var scriptJob: Job? = null

    fun refreshScripts() {
        scriptsVersion++
    }

    /** 从界面手动运行：和模型的 script_run 走同一个解释器，行为一致 */
    fun runScript(script: dev.jishu.agent.script.Script) {
        if (runningScript != null) return
        runningScript = script.name
        val svc = A11yService.instance
        if (svc == null) {
            scriptLog = "✗ 无障碍服务未连接。请到「能力 → 界面操作」里开启后再跑脚本。"
            runningScript = null
            return
        }
        scriptLog = "开始执行「${script.name}」…"
        scriptJob = scope.launch {
            // 日志用 StringBuilder 累积 + 定时回主线程刷新。
            //
            // 原来是每一行都 `scriptLog = scriptLog + "\n" + line`：
            // ① 每次拼接都复制整条已累积的日志，一千行日志就是 O(N²) 的字符拷贝；
            // ② 每行都 scope.launch 一次主线程，解释器跑得越快，主线程消息队列压得越满；
            // ③ 每一行都触发一次 Compose 重组，日志面板边滚边卡。
            // 改成「解释器线程只管 append，每 80ms 最多回主线程刷一次」，
            // 拼接是摊还 O(1)，主线程唤醒次数与行数解耦，重组次数也跟着降一个量级。
            val logBuf = StringBuilder(scriptLog)
            val logDirty = java.util.concurrent.atomic.AtomicBoolean(false)
            fun flushLog() {
                if (!logDirty.getAndSet(false)) return
                scriptLog = synchronized(logBuf) { logBuf.toString() }
            }
            val flusher = scope.launch(Dispatchers.Main) {
                while (isActive) {
                    kotlinx.coroutines.delay(80)
                    flushLog()
                }
            }
            val runner = dev.jishu.agent.script.ScriptRunner(
                actions = dev.jishu.agent.script.A11yScriptActions(svc),
                shotDir = File(ctx.cacheDir, "script-shots"),
                onLog = { line ->
                    synchronized(logBuf) { logBuf.append('\n').append(line) }
                    logDirty.set(true)
                },
            )
            val result = withContext(Dispatchers.IO) { runner.run(script.body) }
            withContext(Dispatchers.IO) {
                scripts.recordRun(
                    script.id,
                    result.startsWith("✓"),
                    result.lines().firstOrNull() ?: "",
                    log = result,
                )
            }
            flusher.cancel()
            scriptLog = result
            runningScript = null
            refreshScripts()
        }
    }

    fun clearScriptLog() {
        scriptLog = ""
    }

    fun stopScript() {
        scriptJob?.cancel()
        scriptJob = null
        runningScript = null
        scriptLog = scriptLog + "\n（已手动停止）"
    }

    /** 审批倒计时（秒）。无人应答时归零自动拒绝，避免任务永久挂起。 */
    var approvalRemainSec by mutableStateOf(0)
    private var approvalTimer: Job? = null
    var notice by mutableStateOf("")
    var currentBranch by mutableStateOf("main")
    var gitDirty by mutableStateOf(false)
    var gitBusy by mutableStateOf(false)
    var showRollback by mutableStateOf(false)
    /** 上一轮被轮次上限截断：给「继续」入口用。不挂在 notice 上，因为 notice 会自己消失 */
    var turnLimitHit by mutableStateOf(false)

    /** 上一轮是否被长度上限截断（显示「继续」入口用，下一轮开始时清掉）。 */
    var lastTruncated by mutableStateOf(false)
    var runningTool by mutableStateOf("")
    /** 正在执行的工具的参数摘要：执行中占位卡片要显示它 */
    var runningToolArgs by mutableStateOf("")
    /**
     * 本批已宣告、尚未回报完成的工具数（0 = 没有工具在跑）。
     *
     * 为什么需要它：并行只读工具是「先把 N 个 ToolStarted 连发出来，全部跑完再逐个 ToolFinished」。
     * 只留 runningTool 一个单值时，卡片永远只剩最后一个工具的名字和参数，前面几个等于没显示，
     * 看起来就像整批都卡在那一个工具上。串行批次天然恒为 1，收到第一个 ToolFinished 就归零。
     */
    var runningToolCount by mutableStateOf(0)
        private set
    /** 长任务进度：当前轮次 / 轮次上限（0 表示未在跑）。用于顶部细进度条与文案 */
    var progressIteration by mutableStateOf(0)
        private set
    var progressMax by mutableStateOf(0)
        private set

    /** 当前工具开始时间（0 表示没有工具在跑）：执行中卡片算实时耗时用 */
    var toolStartedAt by mutableStateOf(0L)
        private set

    /** 本回合开始时间（0 表示没有回合在跑）：等待条算「已用时」用 */
    var turnStartedAt by mutableStateOf(0L)
        private set

    /**
     * 一秒一跳的时钟刻度（毫秒时间戳）。
     *
     * 为什么单独开一个变量：耗时文案不能靠「每次重组时读一次 System.currentTimeMillis()」——
     * 那样数字只会在别的状态变化时顺带刷新，长工具静默跑几分钟，界面就一直停在「0s」。
     * 只有这个 tick 在变，读到它的那一个 Composable 才会每秒重算一次，代价可控。
     */
    var clockTick by mutableStateOf(0L)
        private set

    /** 每秒推进 [clockTick] 的协程；只在回合进行中活着，避免空转耗电 */
    private var clockJob: Job? = null

    private fun startClock() {
        clockJob?.cancel()
        clockTick = System.currentTimeMillis()
        clockJob = scope.launch {
            while (isActive) {
                delay(1000)
                clockTick = System.currentTimeMillis()
            }
        }
    }

    private fun stopClock() {
        clockJob?.cancel()
        clockJob = null
    }

    /** 单步模式下正在等用户点「继续」 */
    var stepPaused by mutableStateOf(false)

    /** 正在压缩上下文：防止连点重复压缩（每次都要读全量消息再重写，代价不低） */
    var compacting by mutableStateOf(false)

    /**
     * 停止按钮的二次确认。
     *
     * 为什么要确认：停止是不可撤销的——协程一 cancel，正在跑的整轮（可能已经跑了几十次
     * 工具调用、读了十几个文件）就作废，只能从头再来。而停止按钮在顶栏和「正在跑」进度行
     * 各有一个，位置都贴着常用点击区，误触代价很高。实测日志里出现过「跑 17 轮后被停」
     * 却没有任何后续操作的情况，用户自己都没意识到点了停止。
     */
    var showStopConfirm by mutableStateOf(false)

    /**
     * 正在撤回上一条提问：DB 删除是异步的，这期间发送会让新消息落在
     * 「id >= 锚点」区间里被一起删掉，所以必须挡住发送。
     */
    var rollingBack by mutableStateOf(false)
    var a11yReady by mutableStateOf(false)

    /**
     * 系统「设置 → 无障碍」里是否已勾选本服务。
     *
     * 与 [a11yReady] 分开记：勾上了但服务进程还没连上（刚覆盖安装、进程被杀）
     * 时界面类工具其实调不通，这时不能对用户说「已就绪」。
     */
    var a11yEnabled by mutableStateOf(false)

    /* ---------------- 账户余额（仅 DeepSeek 这类有公开余额接口的厂商） ---------------- */
    var balance by mutableStateOf<BalanceClient.Balance?>(null)
    var balanceLoading by mutableStateOf(false)
    var balanceError by mutableStateOf("")
    var balanceAt by mutableStateOf(0L)
        private set

    val mcp = McpManager(prefs)
    var mcpStatuses by mutableStateOf<List<McpStatus>>(emptyList())
        private set

    /**
     * 按会话保存正在跑的回合协程。
     *
     * 旧版只有一个 `job` 字段，切会话时为了「别让旧会话继续写新会话的界面」直接 cancel，
     * 结果用户点一下别的会话就把正在跑的长任务掐了。其实引擎里所有落库调用都带 sessionId，
     * 各会话的回合互不干扰 —— 真正需要隔离的只是「界面状态该给谁看」。
     * 所以协程留着继续跑，界面事件按 sid 过滤。
     */
    private val runningJobs = mutableStateMapOf<Long, Job>()

    /** 当前会话的回合协程 */
    private val job: Job? get() = runningJobs[sessionId]

    /** busy 由「当前会话是否有活跃回合」推导，切会话后界面状态自动跟着变 */
    private fun syncBusy() {
        busy = runningJobs[sessionId]?.isActive == true
    }

    /**
     * 忙时排队队列。
     *
     * 背景：旧版 send() 在 busy 时直接 return，用户消息被静默丢弃——
     *  Agent 跑一个 5 分钟命令期间发的任何话都凭空消失，连提示都没有。
     *
     * 现在改成：busy 时消息进这个队列，当前回合结束后自动取下一条接着跑。
     * 用 ConcurrentLinkedQueue 是因为 finally 续跑逻辑在 IO 线程读、
     * send() 在主线程写，两边会并发碰这个队列。
     */
    private val pendingMessages = java.util.concurrent.ConcurrentLinkedQueue<PendingMsg>()

    /**
     * pendingMessages 的 UI 镜像（Compose 可观察）。
     * 以 _pendingUi 为权威、pendingMessages 作线程安全的续跑来源，
     * 二者由 rebuildPendingFromUi() 保持同步：入队 / 删除 / 清空 / 接续都先动 _pendingUi 再重建。
     */
    private val _pendingUi = mutableStateListOf<PendingMsg>()
    val pendingUi: List<PendingMsg> get() = _pendingUi

    /** 排队中的一条待发送消息。 */
    data class PendingMsg(val text: String, val images: List<String> = emptyList())

    /** 入队一条待发消息（UI 镜像 + 线程安全队列同步）。 */
    private fun enqueuePending(m: PendingMsg) {
        _pendingUi.add(m)
        rebuildPendingFromUi()
    }

    /** 以 _pendingUi 为权威重建 pendingMessages。 */
    private fun rebuildPendingFromUi() {
        pendingMessages.clear()
        pendingMessages.addAll(_pendingUi)
    }

    /** 清空待发队列（UI 镜像 + 线程安全队列同步）。 */
    private fun syncClearPending() {
        _pendingUi.clear()
        rebuildPendingFromUi()
    }

    /** 删除队列里第 [index] 条待发消息。 */
    fun removePending(index: Int) {
        if (index !in _pendingUi.indices) return
        _pendingUi.removeAt(index)
        rebuildPendingFromUi()
    }

    /** 把第 [index] 条待发消息取回输入框继续编辑（从队列移除）。 */
    fun recallPending(index: Int) {
        val m = _pendingUi.getOrNull(index) ?: return
        removePending(index)
        draftRequest = m.text
        notice = "已取回待发消息，可继续编辑"
    }

    /** 清空整条待发队列。 */
    fun clearPending() {
        if (_pendingUi.isEmpty()) return
        syncClearPending()
        notice = "已清空待发队列"
    }

    init {
        // 冷启动：主线程只做内存占位，所有查库统一进 IO。
        //
        // 原来这里在主线程连查 4 次库（latestSessionId / createSession / sessionCharacter /
        // sessionModel / listSessions），冷启动首帧被 SQLite 拖住，低端机上白屏几百毫秒。
        // 现在先置 loading=true 占位（避免「空消息 → EmptyState 闪一下又被顶掉」），
        // 查完再一次性回主线程写状态。
        loading = true
        scope.launch {
            val boot = withContext(Dispatchers.IO) {
                runCatching {
                    val sid = repo.latestSessionId()
                        ?: repo.createSession("第一个会话", branch = "main", workdir = prefs.projectDir)
                    // 角色 + 模型档案一次查出：原来这里分两条 SELECT，冷启动多一趟游标往返
                    val binds = repo.sessionBindings(sid)
                    Triple(sid, binds.characterId, binds.modelProfile)
                }.getOrNull()
            }
            withContext(Dispatchers.Main) {
                val b = boot
                if (b == null) {
                    // 查库失败不能把界面永远卡在 loading：空白比错误提示更让人困惑
                    loading = false
                    notice = "会话加载失败，可尝试新建对话"
                    return@withContext
                }
                // 查库这几毫秒里用户可能已经点了「新建会话」或切了会话，
                // 这时绝不能拿旧的启动结果把他的选择盖掉。
                if (sessionId != 0L) return@withContext
                sessionId = b.first
                // 恢复会话也要把绑定的角色同步给引擎：否则从启动/重启恢复进来的会话
                // currentCharacterId 是空的，角色人设拼不进系统提示，机枢用默认身份回。
                engine.currentCharacterId = b.second
                sessionModelId = b.third
                syncSessionCharacterName()
                loading = false
                reload()
                // 会话列表缓存也异步填：进「能力」页时已经是真实数量，不再先闪 0
                refreshSessions()
            }
        }
        refreshA11y()
        // 技能种子是文件 IO，首屏用不到它，放后台跑
        scope.launch(Dispatchers.IO) { seedSkillsIfEmpty() }
        scope.launch(Dispatchers.IO) { ensureProjectInited() }
        // 升级/清后台后系统可能丢掉闹钟，进应用时补排一次
        runCatching { Scheduler.rescheduleAll(ctx) }
        if (prefs.mcpServers.any { it.enabled && it.url.isNotBlank() }) refreshMcp()
        // 启动维护（IO 线程，不拖慢首屏）：
        // 1) 历史 null 污染一次性回写，之后所有读取路径都不必再靠运行时兜底；
        // 2) 上次是否异常退出，有崩溃日志就提示用户（并把路径给他，能让我直接读）。
        scope.launch(Dispatchers.IO) {
            val fixed = if (prefs.legacyScrubDone) 0 else runCatching {
                repo.scrubLegacyNulls()
            }.getOrDefault(0).also { prefs.legacyScrubDone = true }
            val crash = CrashGuard.lastCrash(ctx)
            withContext(Dispatchers.Main) {
                if (fixed > 0) notice = "已修复 $fixed 条历史消息里的空值污染"
                if (crash != null && crash.name != prefs.lastCrashSeen) {
                    prefs.lastCrashSeen = crash.name
                    notice = "上次启动异常退出，崩溃日志：${crash.absolutePath}（可以让我读它分析）"
                }
            }
        }

        // 工具线程喊话 → 主线程弹框；问题结束后自动收起
        AskBus.listener = { q ->
            scope.launch(Dispatchers.Main) {
                ask = q
                if (q == null) askCustom = ""
            }
        }
    }

    /** 用户回答了模型的提问 */
    fun answerAsk(text: String) {
        if (ask == null) return
        ask = null
        askCustom = ""
        AskBus.answer(text)
    }

    /** 用户跳过提问：让模型用默认假设继续 */
    fun skipAsk() {
        if (ask == null) return
        ask = null
        askCustom = ""
        AskBus.cancel()
    }

    fun refreshA11y() {
        val st = A11yService.state(ctx)
        a11yEnabled = st != A11yService.State.OFF
        a11yReady = st == A11yService.State.CONNECTED
    }

    /**
     * 启动自愈：覆盖安装后系统会摘掉无障碍服务，有 root 就静默补写回来。
     * 放后台线程，等 3 秒确认结果；失败不吵用户（能力页仍然可以看到未开启状态）。
     */
    /* ---- git / github 开关的 State 镜像 ----
     * prefs.gitEnabled 是 SharedPreferences 直读，不是 Compose State：
     * 开关 checked 直接绑它的话，点了视觉不动（要等别的事件触发重组才刷新），
     * 表现为"卡、不实时"。这里各维护一份 mutableStateOf 镜像，UI 读镜像，
     * setter 双写（prefs 持久化 + 镜像驱动重组）。 */
    var gitEnabled by mutableStateOf(prefs.gitEnabled)
        private set
    var githubEnabled by mutableStateOf(prefs.githubEnabled)
        private set

    fun applyGitEnabled(on: Boolean) {
        prefs.gitEnabled = on
        gitEnabled = on
        // 开启时顺手把项目就绪成 git 仓库：用户开了隔离，下一句新建会话就该直接生效。
        // ensureProjectInited 里 runtime() 构造 + git 探测是重 IO(proot 容器 shell)，
        // 之前同步跑在点击回调里，主线程被阻塞几百毫秒——开关"卡一下"的体感来源。
        // 挪到 IO 协程：UI 先翻转，仓库在后台就绪。
        if (on) scope.launch(Dispatchers.IO) { ensureProjectInited() }
    }

    fun applyGithubEnabled(on: Boolean) {
        prefs.githubEnabled = on
        githubEnabled = on
    }

    private fun ensureProjectInited() {
        if (!prefs.gitEnabled) return
        val dir = prefs.projectDir
        if (dir.isBlank()) return
        val rt = runtime()
        if (!gitRepo.isRepo(rt, dir)) {
            val r = gitRepo.init(rt, dir)
            if (r.code == 0 || r.stdout.contains("GIT_OK_INITED")) prefs.projectGitInited = true
        } else {
            prefs.projectGitInited = true
        }
        gitRepo.ensureGitignore(rt, dir)
        // main 还没有任何提交时补一个初始快照，让 main 有 HEAD——worktree 切分支要靠它做 base
        if (prefs.projectGitInited && !gitRepo.hasHead(rt, dir)) {
            gitRepo.commit(rt, dir, "chore: 机枢初始快照")
        }
    }

    /**
     * 新建对话的分支+工作副本：从 main 切出 session-<id> 分支，复制一份完整工作副本到
     * <项目名>.<分支名> 目录（git worktree 与主仓库共享 .git），再回写会话的 branch/workdir。
     */
    /**
     * 确保项目是个可用的 git 仓库（主对话建分支、团队派遣共用）：
     * 不是仓库就地 init，补 .gitignore，没有 HEAD 就落一个初始快照。
     * 返回是否就绪（git 关闭/项目为空返回 false）。
     */
    private fun ensureProjectGit(project: String): Boolean {
        if (!prefs.gitEnabled) return false
        if (project.isBlank()) return false
        val rt = runtime()
        if (!gitRepo.isRepo(rt, project)) {
            val r = gitRepo.init(rt, project)
            if (r.code == 0 || r.stdout.contains("GIT_OK_INITED")) prefs.projectGitInited = true
        }
        gitRepo.ensureGitignore(rt, project)
        if (!gitRepo.hasHead(rt, project)) gitRepo.commit(rt, project, "chore: 机枢初始快照")
        return true
    }

    /** worktree 放项目同级：项目名.分支名（主对话 session 分支与团队 team/ 分支同一套命名，永不互相覆盖）。 */
    private fun worktreePathFor(project: String, branch: String): String {
        val projName = File(project).name
        val parent = File(project).parent ?: "/root"
        return parent + "/" + projName + "." + branch
    }

    private fun prepareBranchWorkspace(sessionId: Long) {
        val project = prefs.projectDir
        if (!ensureProjectGit(project)) return
        val rt = runtime()
        val branch = "session-$sessionId"
        val workdir = worktreePathFor(project, branch)
        val r = gitRepo.worktreeAdd(rt, project, branch, workdir)
        if (r.code == 0 || r.stdout.contains("===GIT_RC=0===")) {
            repo.updateSessionBranch(sessionId, branch, workdir)
            refreshGitStatus()
        }
    }

    fun healA11yOnStart() {
        if (!prefs.autoHealA11y) return
        scope.launch {
            val msg = withContext(Dispatchers.IO) {
                runCatching { A11yBootstrap.healIfNeeded() }.getOrNull()
            }
            if (msg != null) {
                refreshA11y()
                notice = msg
            }
        }
    }

    /** 当前模型能不能查余额（大多数厂商没有这个接口，那就干脆不显示） */
    fun balanceSupported(): Boolean = BalanceClient.supports(prefs.activeProfile.baseUrl)

    /**
     * 刷新余额。默认 30 秒内不重复请求，避免进页面就刷、每轮对话又刷把接口打爆。
     * 失败不清空已有数值，只把原因放到 balanceError 里让界面提示。
     */
    fun refreshBalance(force: Boolean = false) {
        val prof = prefs.activeProfile
        if (!BalanceClient.supports(prof.baseUrl)) {
            balance = null; balanceError = ""; return
        }
        if (prof.apiKey.isBlank()) {
            balance = null; balanceError = "未填写 API Key"; return
        }
        if (balanceLoading) return
        if (!force && balance != null && System.currentTimeMillis() - balanceAt < 30_000L) return
        balanceLoading = true
        balanceError = ""
        scope.launch {
            val r = BalanceClient.fetch(prof.baseUrl, prof.apiKey)
            r.onSuccess { balance = it; balanceAt = System.currentTimeMillis(); balanceError = "" }
                .onFailure { balanceError = it.message?.take(80) ?: "查询失败" }
            balanceLoading = false
        }
    }

    fun runtime(): AndroidToolRuntime = AndroidToolRuntime(
        File(ctx.filesDir.absolutePath), File(ctx.cacheDir.absolutePath), sessionId, ctx, prefs, repo
    )

    /**
     * 把当前会话的消息加载进界面。
     *
     * 异步化的原因：loadMessages 是全表读 + 逐条构造 UiMessage，大会话上要几十毫秒。
     * 它原先跑在主线程，于是 init 里拖住冷启动首帧、switchSession 里卡住切会话。
     *
     * 两道防串台：先 cancel 上一个任务，写回前再校验一次 sessionId。
     * 只靠 cancel 不够——协程取消是协作式的，withContext(IO) 里的查库不会被中断，
     * 快速切换时旧查询仍会跑完，所以必须靠 sessionId 比对把过期结果丢掉。
     *
     * [afterLoad] 在消息写回之后、loading 置回 false 之前执行。需要「加载完再补一条消息」
     * 的调用方（重答）必须走这个回调：直接在外面同步 add 会被这里的 clear() 抹掉。
     */
    fun reload(afterLoad: (() -> Unit)? = null) {
        reloadJob?.cancel()
        val target = sessionId
        loading = true
        reloadJob = scope.launch {
            // 查库和 UiMessage 构造都放 IO：构造是纯计算但量大，没必要占主线程
            val loaded = withContext(Dispatchers.IO) {
                // 原文全量读出来给界面看（一条不删）；摘要与水位线另外读，只用来在顶部画分界卡
                val raw = repo.loadMessages(target)
                val (upto, dg) = repo.compactState(target)
                Loaded(
                    ui = raw.mapNotNull { it.toUiMessage() },
                    upto = upto,
                    digest = dg,
                    archived = if (upto <= 0) 0 else raw.count { it.id in 1..upto },
                )
            }
            withContext(Dispatchers.Main) {
                if (sessionId != target) return@withContext
                messages.clear()
                messages.addAll(loaded.ui)
                compactUpto = loaded.upto
                compactDigest = loaded.digest
                compactArchivedCount = loaded.archived
                loading = false
                afterLoad?.invoke()
            }
            // 会话切换是天然的停顿点：顺手把 WAL 归并回主库并截断。
            // 放 IO 协程尾部、不阻塞上面的界面刷新，失败也不过是 WAL 多留一会儿。
            runCatching { withContext(Dispatchers.IO) { repo.checkpointWal() } }
        }
        reloadTasks()
    }

    /** 只重读任务表：工具改了任务就调它，不必重读整段消息历史 */
    /**
     * 刷新任务面板。
     *
     * 同样异步：它有 6 个调用点，其中 handleEvent 里那个是每次 task_* 工具执行完就调一次，
     * 主线程同步查库会在工具密集的轮次里反复插入卡顿。
     * 与 reload() 一样靠 sessionId 比对丢弃过期结果。
     */
    fun reloadTasks() {
        tasksJob?.cancel()
        val target = sessionId
        tasksJob = scope.launch {
            val ts = withContext(Dispatchers.IO) { repo.listTasks(target) }
            withContext(Dispatchers.Main) {
                if (sessionId != target) return@withContext
                tasks.clear()
                tasks.addAll(ts)
            }
        }
    }

    /**
     * 取消任务：先掐断正在跑的 Agent 协程（busy 由 send 的 finally 复位），
     * 再把「进行中」的步骤标成失败并注明是用户取消 —— 否则用户会看到一步永远卡在 running。
     */
    fun cancelTask(taskId: Long) {
        val task = tasks.firstOrNull { it.id == taskId } ?: return
        job?.cancel()
        val now = System.currentTimeMillis()
        val updated = task.steps.map { s ->
            if (s.state == StepState.RUNNING) {
                s.copy(state = StepState.FAILED, finishedAt = now, detail = "用户手动取消")
            } else s
        }
        repo.updateTaskSteps(taskId, updated)
        reloadTasks()
        notice = "已取消任务《${task.title}》"
    }

    /**
     * 重试任务的失败步骤：不是改个状态图标，而是给 Agent 发一条明确指令让它真去重做。
     * Agent 忙的时候发不出去（send 自己会挡），所以只在空闲时可用。
     */
    fun retryTask(taskId: Long) {
        val task = tasks.firstOrNull { it.id == taskId } ?: return
        val failed = task.steps.withIndex().filter { it.value.state == StepState.FAILED }
        if (failed.isEmpty()) { notice = "这个任务没有失败的步骤"; return }
        if (busy) { notice = "Agent 正在忙，等它停下再重试"; return }
        val list = failed.joinToString("\n") { (i, s) -> "${i + 1}. ${s.title}" }
        send(
            "重试任务《${task.title}》（#${task.id}）里失败的步骤：\n$list\n" +
                "请重新执行这些步骤，每步做完或失败都用 task_update 更新状态，并写清结果或原因。"
        )
    }

    /** 删除任务：DB 和内存一起清，UI 立刻少一张卡 */
    fun deleteTask(taskId: Long) {
        val task = tasks.firstOrNull { it.id == taskId }
        repo.deleteTask(taskId)
        reloadTasks()
        notice = task?.let { "已删除任务《${it.title}》" } ?: "已删除任务"
    }

    /**
     * 手动添加「未来任务」：只有标题、没有任何步骤。
     *
     * 借鉴 CodeForge 的任务面板：用户能先把想做的事记下来，不必等 Agent 开工。
     * 因为 TaskItem.finished 要求 total > 0，空步骤的任务会一直待在「未来任务」Tab；
     * 等模型后续用 task_update 补上步骤，它自动流转到「当前任务」。
     */
    fun addFutureTask(title: String) {
        val t = title.trim()
        if (t.isBlank()) { notice = "任务标题不能为空"; return }
        scope.launch {
            withContext(Dispatchers.IO) { repo.createTask(sessionId, t, emptyList()) }
            reloadTasks()
            notice = "已添加未来任务《$t》"
        }
    }

    /**
     * 步骤级手动改状态：模型卡住时用户能自己把这步标完成/失败/重做。
     * 只动本地状态不动 Agent 协程 —— 改状态是用户在纠正记录，不该顺手再发起一轮请求。
     */
    fun setStepState(taskId: Long, index: Int, state: StepState) {
        val task = tasks.firstOrNull { it.id == taskId } ?: return
        val detail = when (state) {
            StepState.DONE -> "用户手动标记完成"
            StepState.FAILED -> "用户手动标记失败"
            else -> null
        }
        // applyStepUpdate 收 1-based 序号，顺手处理好 startedAt/finishedAt
        val updated = TaskLogic.applyStepUpdate(task.steps, index + 1, state, detail) ?: return
        repo.updateTaskSteps(taskId, updated)
        reloadTasks()
        notice = "已把第 ${index + 1} 步标记为${state.label}"
    }

    fun newSession() {
        // 不打断旧会话：回合照旧跑完并落库，只是界面不再显示它的实时事件。
        // 排队队列按会话隔离（syncClearPending 只清当前会话），也不会串台。
        val newId = repo.createSession("新会话")
        sessionId = newId
        // 角色与模型档案一次读出：原来 sessionCharacter + refreshSessionModel 各查一趟库
        val binds = repo.sessionBindings(newId)
        engine.currentCharacterId = binds.characterId
        sessionModelId = binds.modelProfile
        syncSessionCharacterName()
        messages.clear()
        // 新会话确实是空的，该显示空会话引导。若沿用上一次的 loading=true，
        // 界面会停在「既没消息也不显示引导」的空白状态。
        loading = false
        reloadTasks()
        resetStream()
        engine.resetSessionAllowances()
        refreshSessions()
        // 异步从 main 切分支 + 复制完整工作副本并回写 branch/workdir，不卡新建对话交互
        scope.launch(Dispatchers.IO) { prepareBranchWorkspace(newId) }
    }

    fun switchSession(id: Long) {
        // 关键修复：切会话不再 cancel 正在跑的回合。
        // 引擎的落库都带 sessionId，各会话互不干扰；界面事件由 launchTurn 里
        // 「sid == sessionId」过滤，后台会话跑完切回来 reload 就能看到。
        sessionId = id
        // 切过去后界面该显示那个会话自己的忙闲状态（它可能也在跑）
        syncBusy()
        // 角色独立对话：切会话时把该会话绑定的角色同步给引擎（系统提示按角色拼人设/世界书/剧情记忆）
        // 角色 + 模型档案一次查出，避免切会话连发两条 SELECT
        val binds = repo.sessionBindings(id)
        engine.currentCharacterId = binds.characterId
        sessionModelId = binds.modelProfile
        syncSessionCharacterName()
        // 会话级放行不跨会话：切走就作废，避免在 A 会话放行的危险操作在 B 会话静默生效
        engine.resetSessionAllowances()
        // 先清空再异步加载。reload() 内部的清空发生在查库返回之后，
        // 不在这里补一刀，旧会话的消息会一直挂在屏幕上，等新会话加载完才被替换——看起来像内容串台。
        messages.clear()
        loading = true
        reload()
        // 切会话会改动 updated_at，列表顺序随之变化，顺手刷新缓存
        refreshSessions()
        // 分支隔离：刷新当前对话的分支与未提交状态
        refreshGitStatus()
    }

    /**
     * 角色独立对话（像 Eta）：点某个角色，开/切到该角色的专属会话。
     * 该角色已有会话就切过去（历史接着聊），没有就新建一个绑好角色 id 的会话。
     */
    fun openCharacterSession(roleId: String) {
        val existing = repo.findSessionByCharacter(roleId)
        val sid = existing?.id
            ?: repo.createSession(
                "与 ${characters.firstOrNull { it.id == roleId }?.name ?: "角色"} 的对话",
                characterId = roleId,
            )
        sessionId = sid
        syncBusy()
        engine.currentCharacterId = roleId
        syncSessionCharacterName()
        engine.resetSessionAllowances()
        refreshSessionModel()
        messages.clear()
        loading = true
        reload()
        refreshSessions()
        refreshGitStatus()
        // 开始对话后切回对话页：否则界面还停在角色页(从能力→角色进来的)，
        // 用户点了"开始对话"却看不到对话输入框，以为没跳过去。
        tabRequest = 0
    }

    /**
     * 会话列表缓存。
     *
     * 原先 ToolsScreen 在 Composable 里直接调 repo.listSessions()，每次重组都跑一遍 SQL。
     * 改成界面只读这份缓存，查库统一由 refreshSessions() 发起。
     */

    /** 刷新会话列表缓存。新建 / 删除会话后调用，保证界面看到的是最新数据。 */
    fun refreshSessions() {
        sessionsJob?.cancel()
        sessionsJob = scope.launch {
            val list = withContext(Dispatchers.IO) { repo.listSessions() }
            withContext(Dispatchers.Main) { sessionMetas = list }
        }
    }

    /** 供界面读取的会话列表。只读缓存，不再触发查库。 */
    fun sessions(): List<SessionMeta> = sessionMetas

    /** 同步当前会话的角色显示名（切会话/新建/绑定/解绑后调用）。 */
    private fun syncSessionCharacterName() {
        val id = engine.currentCharacterId
        sessionCharacterName = if (id.isBlank()) "" else characters.firstOrNull { it.id == id }?.name ?: ""
    }

    /** 重命名会话：标题去空白；空标题返回 false 不动库。 */
    fun renameSession(id: Long, title: String): Boolean {
        val ok = repo.renameSession(id, title)
        if (ok) refreshSessions()
        return ok
    }

    /** 会话内显式绑定角色：写入会话 + 同步引擎 + 刷新列表缓存。 */
    fun bindSessionCharacter(roleId: String) {
        repo.setSessionCharacter(sessionId, roleId)
        engine.currentCharacterId = roleId
        syncSessionCharacterName()
        refreshSessions()
    }

    /** 给指定会话绑角色（非当前会话）：只写库 + 刷缓存，切过去时引擎才同步。 */
    fun bindSessionCharacterById(sessionId: Long, roleId: String) {
        repo.setSessionCharacter(sessionId, roleId)
        refreshSessions()
    }

    /** 会话内解绑角色：回到默认人格（引擎空角色 = 不拼角色人设）。 */
    fun unbindSessionCharacter() {
        repo.setSessionCharacter(sessionId, "")
        engine.currentCharacterId = ""
        syncSessionCharacterName()
        refreshSessions()
    }

    /** 删除会话；删的正好是当前会话就切到最近的一个，没有就新建 */
    /** 会话搜索：关键词为空时等价于全部会话 */
    fun searchSessions(q: String): List<dev.jishu.agent.store.SessionHit> =
        if (q.isBlank()) sessions().map { dev.jishu.agent.store.SessionHit(it, "") }
        else repo.searchSessions(q)

    /** 导出会话为 Markdown：先落私有目录，再尽量复制到 /sdcard/Download/JiShu 方便取走 */
    fun exportSession(id: Long) {
        scope.launch {
            val path = runCatching {
                withContext(Dispatchers.IO) {
                    val md = repo.exportMarkdown(id)
                    val name = "JiShu-" +
                            SimpleDateFormat("yyyyMMdd-HHmmss", Locale.getDefault()).format(Date()) + ".md"
                    val priv = File(ctx.filesDir, "exports").apply { mkdirs() }
                    val f = File(priv, name)
                    f.writeText(md)
                    val pubDir = File("/sdcard/Download/JiShu")
                    val pub = File(pubDir, name)
                    runCatching {
                        pubDir.mkdirs()
                        f.copyTo(pub, overwrite = true)
                    }.getOrNull()?.let { pub.absolutePath } ?: f.absolutePath
                }
            }.getOrElse {
                notice = "导出失败：${it.message}"
                return@launch
            }
            notice = "已导出：$path"
        }
    }

    /** 删除会话前清理其 git 分支与工作副本；main 主对话不动（主仓库不能删）。 */
    private fun cleanupSessionGit(sessionId: Long) {
        val bw = repo.sessionBranchWorkdir(sessionId) ?: return
        val branch = bw.first
        val workdir = bw.second
        val project = prefs.projectDir
        if (project.isBlank() || branch.isBlank() || branch == "main") return
        val rt = runtime()
        if (workdir.isNotBlank()) gitRepo.worktreeRemove(rt, project, workdir)
        gitRepo.deleteBranch(rt, project, branch)
    }

    /** 刷新当前对话的 git 状态：所在分支 + 工作副本是否有未提交改动（供界面实时提醒）。 */
    fun refreshGitStatus() {
        val id = sessionId
        val bw = repo.sessionBranchWorkdir(id)
        val branch = bw?.first?.ifBlank { "main" } ?: "main"
        val workdir = bw?.second ?: ""
        currentBranch = branch
        if (branch == "main" || workdir.isBlank()) { gitDirty = false; return }
        scope.launch(Dispatchers.IO) {
            gitDirty = gitRepo.status(runtime(), workdir).isNotBlank()
        }
    }

    /** 当前对话工作副本的提交历史（oid + 标题），供回退选择。 */
    fun gitLog(): List<Pair<String, String>> {
        val id = sessionId
        val workdir = repo.sessionBranchWorkdir(id)?.second?.takeIf { it.isNotBlank() } ?: return emptyList()
        val r = gitRepo.log(runtime(), workdir, 30)
        if (r.code != 0) return emptyList()
        return r.stdout.lines().filter { it.isNotBlank() }.mapNotNull { line ->
            val t = line.trim()
            val oid = t.substringBefore(' ').takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val msg = t.substringAfter(' ', "").ifBlank { "(无标题)" }
            oid to msg
        }
    }

    /** 把当前对话的分支合并回 main：先只读预检冲突，干净才真正合并；main 对话不可合并。 */
    fun mergeCurrentToMain() {
        val id = sessionId
        val bw = repo.sessionBranchWorkdir(id)
        val branch = bw?.first ?: ""
        val project = prefs.projectDir
        if (branch.isBlank() || branch == "main" || project.isBlank()) {
            notice = "只有项目对话能合并回主对话（main）"; return
        }
        if (gitBusy) { notice = "另一个 git 操作正在进行"; return }
        gitBusy = true
        scope.launch(Dispatchers.IO) {
            try {
                val rt = runtime()
                val chk = gitRepo.mergeCheck(rt, project, branch)
                when (chk.code) {
                    0 -> {
                        val m = gitRepo.merge(rt, project, branch, "merge: " + branch + " -> main")
                        notice = if (m.code == 0) "已合并 " + branch + " 到 main"
                                  else "合并失败：" + m.stderr.take(200)
                    }
                    1 -> notice = "检测到冲突，已停止，未改动 main。可回主对话手动解决。" + chk.stdout.take(200)
                    else -> notice = "预检失败：" + chk.stderr.take(200)
                }
            } catch (e: Exception) {
                notice = "合并出错：" + e.message
            } finally {
                gitBusy = false
                refreshGitStatus()
            }
        }
    }

    /** 回退当前对话工作副本到指定 commit（--hard 丢弃其后改动，需用户确认）。 */
    fun rollbackTo(commit: String) {
        val id = sessionId
        val workdir = repo.sessionBranchWorkdir(id)?.second?.takeIf { it.isNotBlank() } ?: return
        if (gitBusy) { notice = "另一个 git 操作正在进行"; return }
        gitBusy = true
        scope.launch(Dispatchers.IO) {
            try {
                val r = gitRepo.reset(runtime(), workdir, commit)
                notice = if (r.code == 0) "已回退到 " + commit else "回退失败：" + r.stderr.take(200)
            } catch (e: Exception) {
                notice = "回退出错：" + e.message
            } finally {
                gitBusy = false
                refreshGitStatus()
            }
        }
    }

    fun removeSession(id: Long) {
        if (busy) { notice = "运行中不能删除会话"; return }
        // 先清 git：分支对话删除时同步移除 worktree 副本和分支，避免孤儿目录/分支占空间
        cleanupSessionGit(id)
        repo.deleteSession(id)
        refreshSessions()
        if (id == sessionId) {
            // 删除后落到最近更新的那个会话。用 LIMIT 1 的轻量查询，
            // 不必像原来那样把全部会话连消息数查出来再取第一个。
            val next = repo.latestSessionId()
            if (next != null) switchSession(next) else newSession()
        }
    }

    fun clearAlwaysAllow() {
        prefs.clearAlwaysAllow()
        notice = "已清除所有「总是允许」授权"
    }

    /**
     * 发送一条用户消息。
     *
     * 忙时（机枢正在工作中）发新消息：直接掐断当前回合，把这条马上发出去——
     * 不等当前任务跑完，下一步就能看见并处理这条新消息。不再排队、不分短按长按。
     */
    fun send(text: String, atts: List<Attachment> = emptyList()) {
        // 消息级指定角色：发 "@pp 你好" 或 "pp你好" 且匹配已建角色名(≥2字)时，当前会话切到该角色。
        // 任意会话里发"pp..."都能让 pp 上场，不必非从"开始对话"进专属会话；同时持久化到会话，重启不丢。
        val t = text.trimStart()
        val roleHit = characters.firstOrNull { c ->
            c.name.length >= 2 && (t.startsWith("@${c.name}") || t.startsWith(c.name))
        }
        val switched = roleHit != null && roleHit.id != engine.currentCharacterId
        if (switched) {
            engine.currentCharacterId = roleHit!!.id
            repo.setSessionCharacter(sessionId, roleHit.id)
        }
        val images = atts.filter { it.isImage }.map { it.path } + atRefImages(text)
        val files = atts.filter { !it.isImage }
        val prompt = buildPrompt(text, atts) + atRefText(text)
        if (prompt.isBlank() && images.isEmpty()) return
        // 压缩会整段删了重写、撤回会按锚点向后删，两者执行期间发出的消息都会被连带清掉
        if (compacting) { notice = "正在压缩上下文，稍等一下再发"; return }
        if (rollingBack) { notice = "正在撤回上一条，稍等一下再发"; return }
        if (!prefs.isConfigured()) {
            notice = "请先在「设置」里填写 API 地址、密钥和模型"
            return
        }
        if (images.isNotEmpty() && !prefs.activeProfile.vision) {
            notice = "当前模型未标记为「支持图片」，图片可能被忽略；可在设置里为该模型打开图片开关"
        } else {
            notice = ""
        }
        if (busy) {
            // 机枢正在工作中：直接掐断当前回合，随后不 return，立即把这条发出去。
            // 用户要的就是"我发新消息，它下一步能看见并处理"，不用等当前任务跑完。
            interruptForCorrection()
            notice = if (stepPaused) "已从暂停态中断，改发这条新消息" else "已中断当前任务，改发这条新消息"
        }
        // 角色切换提示放最后，避免被上面的 notice 覆盖
        if (switched) {
            notice = if (notice.isBlank()) "已切换到角色：${roleHit!!.name}"
                     else "${notice}；已切换到角色：${roleHit.name}"
        }
        messages.add(UiMessage(Role.USER, text.ifBlank { if (files.isNotEmpty()) "（见附件）" else "（见附图）" }, images = images, files = files))
        // 消息数实时：用户消息一进列表就刷会话缓存（refreshSessions 内部会取消上一个未完成的查询，天然防抖）
        refreshSessions()
        turnLimitHit = false
        lastTruncated = false
        resetStream()
        launchTurn(engine.run(sessionId, prompt.ifBlank { "看这张图片，说明你看到了什么。" }, images, files = files))
    }

    /**
     * 追加流式增量并按固定间隔批量刷新。
     * 高频 delta 只进缓冲，不直接写 Compose 状态，避免"每 token 一次重排"。
     */
    private fun appendStream(text: String, reasoning: Boolean) {
        if (reasoning) reasonBuf.append(text) else streamBuf.append(text)
        if (streamFlushJob?.isActive == true) return
        streamFlushJob = scope.launch {
            delay(STREAM_FLUSH_MS)
            flushStream()
        }
    }

    /** 把缓冲里的增量刷进 Compose 状态。streamingText 始终是全量文本，这里做的是追加。 */
    private fun flushStream() {
        if (streamBuf.isNotEmpty()) {
            streamingText = streamingText + streamBuf
            streamBuf.setLength(0)
        }
        if (reasonBuf.isNotEmpty()) {
            streamingReasoning = streamingReasoning + reasonBuf
            reasonBuf.setLength(0)
        }
    }

    /** 清空流式状态：必须连缓冲和待刷任务一起清，否则旧内容会在下一轮被刷出来 */
    private fun resetStream() {
        streamFlushJob?.cancel()
        streamFlushJob = null
        streamBuf.setLength(0)
        reasonBuf.setLength(0)
        streamingText = ""
        streamingReasoning = ""
    }

    /** 引擎事件统一处理：send 与 regenerate 共用，避免两条路径行为不一致 */
    private fun handleEvent(ev: AgentEvent) {
        when (ev) {
            is AgentEvent.AssistantDelta -> appendStream(ev.text, false)
            is AgentEvent.ReasoningDelta -> appendStream(ev.text, true)
            is AgentEvent.AssistantDone -> {
                if (ev.message.content.isNotBlank())
                    messages.add(
                        UiMessage(
                            Role.ASSISTANT, ev.message.content,
                            reasoning = ev.message.reasoning,
                            reasoningMs = ev.message.reasoningMs,
                        )
                    )
                resetStream()
            }
            is AgentEvent.Progress -> {
                progressIteration = ev.iteration
                progressMax = ev.maxIterations
            }
            is AgentEvent.ToolStarted -> {
                // 起点只在批次第一个工具时打一次：并行批次里后面几个 ToolStarted 若跟着重置，
                // 耗时会从最后一个开始算，等于把前面几个的执行时间吞掉
                if (runningToolCount == 0) toolStartedAt = System.currentTimeMillis()
                runningToolCount += 1
                runningTool = ev.name
                runningToolArgs = ev.argsPreview
            }
            is AgentEvent.ToolFinished -> {
                // 收到结果即视为整批结束（并行批次是全部跑完才逐个回报的）
                runningToolCount = 0
                runningTool = ""
        runningToolArgs = ""
                // 任务工具一改完就刷新卡片，用户能在执行过程中看到步骤被逐条勾掉
                if (ev.result.name.startsWith("task_")) reloadTasks()
                val spent = if (toolStartedAt > 0) System.currentTimeMillis() - toolStartedAt else 0L
                messages.add(
                    UiMessage(
                        Role.TOOL, ev.result.output,
                        toolName = ev.result.name, toolOk = ev.result.ok, ms = spent,
                        toolArgs = runningToolArgs,
                    )
                )
                runningToolArgs = ""
            }
            is AgentEvent.ApprovalNeeded -> showApproval(ev.request)
            is AgentEvent.Notice -> {
                notice = ev.text
                // 轮次上限的「继续」入口要一直留着，不能跟着提示条一起消失
                if (ev.text.contains("已达最大轮次")) turnLimitHit = true
                // 被长度上限截断同样给「继续」入口：提示条几秒就退了，入口不能跟着一起消失
                if (ev.text.contains("点「继续」")) lastTruncated = true
            }
            is AgentEvent.StepPaused -> {
                runningTool = ""
                runningToolArgs = ""
                runningToolCount = 0
                stepPaused = true
                notice = "单步模式：已暂停，点右上角「继续」进入下一轮"
            }
            is AgentEvent.Error -> {
                // 出错前已经收到的内容不能凭空消失：引擎已落盘，界面也要显示出来
                flushStream()
                if (streamingText.isNotBlank()) {
                    messages.add(UiMessage(Role.ASSISTANT, streamingText, reasoning = streamingReasoning))
                }
                resetStream()
                messages.add(UiMessage(Role.ASSISTANT, "⚠️ 出错了：${ev.message}"))
                notice = ""
            }
            is AgentEvent.LoopEnd -> {}
        }
    }

    /**
     * 把附件折进用户提示词：
     * - 图片走多模态通道（不进文本），只在正文里留一句占位说明
     * - 文本类文件内联全文（超长自动截断并给出路径）
     * - 二进制只给路径，让模型自己用 read / sh 取
     */
    /** @路径引用：解析用户消息里的 @路径，返回要进多模态的图片路径。 */
    private fun atRefImages(text: String): List<String> {
        val out = mutableListOf<String>()
        Regex("@([^\\s@]+)").findAll(text).forEach { m ->
            val f = resolveAtPath(m.groupValues[1]) ?: return@forEach
            if (f.isFile && f.isImageFile()) out.add(f.absolutePath)
        }
        return out
    }

    /** @路径引用：文本读内容、二进制给路径说明，追加进 prompt。 */
    private fun atRefText(text: String): String {
        val matches = Regex("@([^\\s@]+)").findAll(text).toList()
        if (matches.isEmpty()) return ""
        val sb = StringBuilder("\n\n--- @ 引用文件 ---")
        matches.forEach { m ->
            val raw = m.groupValues[1]
            val f = resolveAtPath(raw)
            if (f == null) {
                sb.append("\n@").append(raw).append(" → 路径不存在")
                return@forEach
            }
            if (f.isDirectory) {
                sb.append("\n@").append(raw).append(" → 目录，含 ").append(f.list()?.size ?: 0).append(" 项")
                return@forEach
            }
            if (f.isImageFile()) {
                sb.append("\n@").append(raw).append(" → 图片已作为图像输入")
                return@forEach
            }
            if (Attachments.isTextName(f.name)) {
                val t = runCatching { f.readText() }.getOrNull()
                if (t == null) {
                    sb.append("\n@").append(raw).append(" → 读取失败")
                    return@forEach
                }
                if (t.length > 96_000) {
                    sb.append("\n@").append(raw).append(" → 文本过大（").append(t.length)
                        .append(" 字符），以下为前 96K，完整文件：").append(f.absolutePath).append("\n")
                        .append(t.take(96_000))
                } else {
                    sb.append("\n@").append(raw).append(" →\n").append(t)
                }
                return@forEach
            }
            sb.append("\n@").append(raw).append(" → 二进制文件 ").append(f.length())
                .append(" 字节，路径 ").append(f.absolutePath).append("（需要时用 read 或 sh 查看）")
        }
        return sb.toString()
    }

    /** 解析 @ 后的路径：绝对路径直接用；相对路径基于项目目录。 */
    private fun resolveAtPath(raw: String): File? {
        val f = if (raw.startsWith("/")) File(raw) else File(prefs.projectDir, raw)
        return f.takeIf { it.exists() }
    }

    private fun File.isImageFile(): Boolean =
        extension.lowercase() in setOf("jpg", "jpeg", "png", "webp", "heic", "heif", "bmp", "gif")

    private fun buildPrompt(text: String, atts: List<Attachment>): String {
        val sb = StringBuilder(text.trim())
        atts.forEach { a ->
            if (a.isImage) return@forEach
            sb.append("\n\n【附件：").append(a.name).append(" · ").append(a.sizeText()).append("】")
            val inline = Attachments.inlineText(a)
            if (inline != null) {
                sb.append("\n```\n").append(inline).append("\n```")
            } else {
                sb.append("\n（二进制或超长文件，已存至 ").append(a.path)
                    .append("；需要时用 read 或 sh 查看）")
            }
        }
        return sb.toString()
    }

    /** 刷新所有 MCP 服务器连通性与工具列表（工具会直接进 registry，模型下一轮就能看到）。 */
    fun refreshMcp() {
        // 先把卡片切成「连接中」，避免用户点完保存看到一片空白以为没生效
        mcpStatuses = prefs.mcpServers.map {
            McpStatus(
                it.id, it.name, false, 0,
                when {
                    !it.enabled -> "已停用"
                    it.url.isBlank() -> "未填地址"
                    else -> "连接中…"
                }
            )
        }
        scope.launch {
            mcpStatuses = try {
                mcp.refreshAll(registry)
            } catch (t: Throwable) {
                android.util.Log.e("JiShuMcp", "MCP 刷新失败", t)
                prefs.mcpServers.map {
                    McpStatus(it.id, it.name, false, 0, "刷新失败：${t.message ?: t.javaClass.simpleName}")
                }
            }
        }
    }

    fun stop() {
        // 是否真的掐掉了一个在跑的回合：没在跑时（例如刚结束、按钮还没消失）
        // 不该往消息流里插「已手动停止」，否则会出现一条莫名的灰字。
        val wasRunning = busy || job?.isActive == true
        engine.continueStep(false)   // 若正卡在单步暂停，先放行再取消，否则协程要等 10 分钟
        val cur = sessionId
        job?.cancel()
        AskBus.abort()          // 正在等用户回答的 ask_user 也要放行，否则协程挂到超时
        runningJobs.remove(cur)
        busy = false
        runningTool = ""
        runningToolArgs = ""
        runningToolCount = 0
        stepPaused = false
        turnLimitHit = false
        clearApproval()
        // 用户明确喊停了，排队中的消息一并作废——否则续跑逻辑会把它们重新拉起来，
        // 出现「我明明按了停止，它却还在跑」的灵异现象。
        syncClearPending()
        // 在消息流里留一条痕迹：以前只有一条 notice 飘两秒就没，用户过一会儿
        // 回看这一段对话，看不出「它为什么停在这里」，观感像自己卡住了。
        // 这条只在内存里，不落库（不需要污染上下文，也不占历史条数）。
        if (wasRunning) {
            flushStream()
            // 已经吐出来的半截正文先落成一条助手消息，再标记停止——
            // 否则用户只看到「已手动停止」，刚才那几段文字凭空消失。
            if (streamingText.isNotBlank()) {
                messages.add(UiMessage(Role.ASSISTANT, streamingText, reasoning = streamingReasoning))
            }
            resetStream()
            messages.add(UiMessage(Role.ASSISTANT, "已手动停止这一轮", note = "已手动停止"))
        }
        notice = "已停止"
    }

    /**
     * 纠错中断：安全掐断当前回合，让随后的新消息能立刻发出去。
     *
     * 和 stop() 的区别：不把 job 置 null、不在这里复位状态。那些交给 launchTurn 里
     * 「job === self」的身份检查——旧协程被取消后发现 job 已指向新回合，就安静退出，
     * 不会把新回合刚启动的前台服务停掉，也不会把 busy 提前复位。
     *
     * 必须先放行两个可能卡住的等待点，否则 cancel 要等超时才生效：
     *  continueStep(false) —— 单步模式的 gate.await()
     *  AskBus.abort()      —— ask_user 的 await()
     */
    private fun interruptForCorrection() {
        engine.continueStep(false)
        AskBus.abort()
        job?.cancel()
    }

    /**
     * 统一的「启动一个回合」入口。
     *
     * 把原先散在 send / continueWriting / regenerate 三处重复的
     * busy=true + RunnerService.start + launch + finally 复位 收拢到一处。
     *
     * finally 里按「job === self」身份检查复位状态，避免被取消的旧协程误停新回合的服务。
     */
    private fun launchTurn(turn: kotlinx.coroutines.flow.Flow<AgentEvent>) {
        // 记住这一回合属于哪个会话：切会话后 handleEvent 不该再往当前界面写别人的内容
        val sid = sessionId
        busy = true
        // 计时从「用户发出去」这一刻起：等待条上的「已用时」就是这个值
        turnStartedAt = System.currentTimeMillis()
        startClock()
        // 长任务保活：任务期间前台服务 + wakelock，切后台/锁屏不被打断
        RunnerService.start(ctx)
        val newJob = scope.launch {
            // 抓住自己这个 Job：finally 里靠它判断「我是否还是当前会话的当前回合」。
            // 纠错场景下 send() 会 cancel 旧 job 再起新 job，旧协程的 finally 若照单全收，
            // 会把新回合刚 start 的前台服务停掉，还会把 busy 复位导致状态错乱。
            val self = coroutineContext[Job]
            try {
                dev.jishu.agent.core.EngineLog.log("turn", "collect start sid=$sid")
                // 只有「这个回合属于当前正在看的会话」时才更新界面；
                // 后台会话继续跑并照常落库，切回来 reload 就能看到。
                turn.collect { ev -> if (sid == sessionId) handleEvent(ev) }
            } catch (e: CancellationException) {
                // 协程被取消（用户点「停止」/ 切会话 / 纠错重发）是正常交棒，不当成错误，
                // 必须原样抛出让 finally 跑完，否则取消语义就断了。
                dev.jishu.agent.core.EngineLog.log("turn", "cancelled self==job=${self == job}")
                throw e
            } catch (e: Exception) {
                // 兜底：主循环里 registry.execute、client.stream 都已各自转成 Failure/ToolResult，
                // 但 repo 写库、compressAt 压缩、previewOf/writeDiffFor 读文件等仍可能抛。
                // 旧代码只有 finally 没有 catch，这类异常会静默冲出协程——用户看到的就是
                // 「跑了几步突然自己停了，还没有任何提示」。这里接住并落成一条错误消息，
                // 让「断开」变得可解释，已产出的内容也不会凭空消失。
                dev.jishu.agent.core.EngineLog.log("turn", "caught ${e.javaClass.simpleName}: ${e.message}")
                Log.e("AppState", "回合协程未捕获异常", e)
                flushStream()
                if (streamingText.isNotBlank()) {
                    messages.add(UiMessage(Role.ASSISTANT, streamingText, reasoning = streamingReasoning))
                }
                resetStream()
                messages.add(
                    UiMessage(
                        Role.ASSISTANT,
                        "⚠️ 机枢意外停止：${e.javaClass.simpleName}" +
                            (e.message?.let { "：$it" } ?: "")
                    )
                )
                notice = "机枢意外停止，已产出的内容已保留"
            } finally {
                dev.jishu.agent.core.EngineLog.log("turn", "finally isCurrent=${runningJobs[sid] === self}")
                // 身份检查改成按会话粒度：同一会话里被新回合顶替的旧协程，不该复位状态、
                // 不该停前台服务；而「别的会话」的回合更不该碰当前会话的界面状态。
                if (runningJobs[sid] === self) {
                    runningJobs.remove(sid)
                    if (sid == sessionId) {
                        busy = false
                        runningTool = ""
                        runningToolArgs = ""
                        runningToolCount = 0
                        progressIteration = 0
                        progressMax = 0
                        stepPaused = false
                        toolStartedAt = 0L
                        turnStartedAt = 0L
                        stopClock()
                        RunnerService.stop(ctx)
                    }
                    // 一轮对话结束余额会变，顺手刷新（refreshBalance 内部有 30 秒节流）
                    runCatching { refreshBalance() }
                    // 消息数实时：助手回复落库后再刷一次，会话列表的条数才是最终值
                    refreshSessions()
                }
            }
        }
        runningJobs[sid] = newJob
    }

    /**
     * 取一条排队消息接着跑。
     *
     * 防御点：
     *  1) 队列空直接返回，不影响正常路径；
     *  2) 用 runCatching 包住，续跑本身出错不能把 finally 之后的调用栈炸掉；
     *  3) 消息补成用户气泡，让用户看到「我刚发的话确实被处理了」，而不是凭空消失。
     */
    private fun drainPending() {
        val next = pendingMessages.poll() ?: return
        if (_pendingUi.isNotEmpty()) _pendingUi.removeAt(0)
        runCatching {
            messages.add(UiMessage(Role.USER, next.text.ifBlank { "（见附图）" }, images = next.images))
            resetStream()
            notice = ""
            launchTurn(engine.run(sessionId, next.text, next.images))
        }.onFailure {
            // 续跑失败要把状态露出来，不能让用户以为消息还在跑
            notice = "排队的消息启动失败：${it.message ?: it.javaClass.simpleName}"
        }
    }

    /**
     * 接着写：不新增用户消息，直接让模型沿着已有上下文再写一轮。
     *
     * 和「重答」的区别是保留已产出的内容；和「发一条『继续』」的区别是不往历史里多塞
     * 一条用户气泡——那样会把原始提问挤远，也污染检索与压缩的锚点。
     */
    fun continueWriting() {
        if (busy) { notice = "正在运行，先停止再继续"; return }
        if (!prefs.isConfigured()) { notice = "请先在「设置」里填写模型"; return }
        if (messages.isEmpty()) { notice = "还没有可续写的内容"; return }
        turnLimitHit = false
        lastTruncated = false
        resetStream()
        launchTurn(engine.resume(sessionId))
    }

    /**
     * 重答：把最后一次提问之后的回复全部回滚，用同一条提问重跑一轮。
     * 不改用户原话，也不会插入第二条用户气泡。
     */
    fun regenerate() {
        if (busy) { notice = "正在运行，先停止再重答"; return }
        if (!prefs.isConfigured()) { notice = "请先在「设置」里填写模型"; return }
        // 截图注入的「画面快照」也是 USER 角色，直接取最后一条会把那句说明当成提问重答
        val idx = messages.indexOfLast {
            it.role == Role.USER && !dev.jishu.agent.core.isScreenSnapshot(it.text)
        }
        if (idx < 0) { notice = "还没有可重答的提问"; return }
        val text = messages[idx].text
        val imgs = messages[idx].images
        // 回滚存储：删掉最后一条用户输入及其后的助手回复/工具结果
        repo.deleteFromLastUserInput(sessionId)
        // 重新加载走 afterLoad 回调：reload() 是异步的，加载完成时会 clear() 再 addAll()。
        // 如果把下面的 add / busy / 起协程写在回调外面，那条用户消息会被 clear() 抹掉，
        // 而且会在加载完成前就开跑一轮，历史还是旧的。
        reload(afterLoad = {
            messages.add(UiMessage(Role.USER, text, images = imgs))
            resetStream()
            launchTurn(engine.run(sessionId, text.ifBlank { "继续" }, imgs))
        })
    }

    /** 一键压缩当前会话上下文：把早期消息折成摘要，立刻省下 token */
    fun compressNow() {
        if (busy) { notice = "运行中不能压缩上下文，先停止或等这一轮结束"; return }
        if (compacting) return
        compacting = true
        notice = "正在压缩上下文…"
        val target = sessionId
        scope.launch {
            // 读全量消息 + 拼摘要 + 删旧写新，几百条时在主线做会明显卡顿，统一挪到 IO
            val res = withContext(Dispatchers.IO) { runCatching { engine.compactNow(target) } }
            compacting = false
            val removed = res.getOrNull()
            if (removed == null) {
                notice = "压缩失败，原消息已保留"
                return@launch
            }
            if (removed == COMPACT_TOO_FEW) {
                notice = "消息还不多，暂时不用压缩"
                return@launch
            }
            if (removed == COMPACT_NO_SAFE_CUT) {
                // 「消息不多」是另一回事：这里是真的压不动，不能说成没什么可压
                notice = "这段历史找不到可安全切分的位置（需要一轮问答整体落在早期区间），本次未改动"
                return@launch
            }
            // 压缩期间用户可能已经切走会话，只有还在同一条会话上才刷新界面
            if (target == sessionId) reload()
            // 措辞刻意强调「原文还在」：压缩现在只影响模型看到多少，库里一条没删。
            // 旧版本这里写的是「原文折成摘要」，读起来像原文已经没了。
            notice = if (removed > 0) "已压缩：模型侧减少 $removed 条，原文仍完整保留，可在上方摘要卡查看"
            else "这次没有需要压缩的内容"
        }
    }

    /** 单步模式：继续下一轮 */
    fun continueStep() {
        stepPaused = false
        engine.continueStep(true)
    }

    /** 收到审批请求：显示弹窗并开始倒计时；超时按拒绝处理，避免任务永久挂起。 */
    private fun showApproval(req: ApprovalRequest) {
        approvalTimer?.cancel()
        val token = req.token
        approval = req
        approvalRemainSec = APPROVAL_TIMEOUT_SEC
        approvalTimer = scope.launch {
            while (approvalRemainSec > 0) {
                delay(1000)
                if (approval?.token != token) return@launch
                approvalRemainSec--
            }
            if (approval?.token == token) {
                // 这里不走 answerApproval：它会把当前倒计时协程一起取消掉
                engine.resolveApproval(token, ApprovalDecision.DENY)
                approval = null
                approvalTimer = null
                approvalRemainSec = 0
                notice = "审批超时，已自动拒绝「" + req.toolName + "」"
            }
        }
    }

    /** 关闭弹窗并停掉倒计时。 */
    private fun clearApproval() {
        approvalTimer?.cancel()
        approvalTimer = null
        approval = null
        approvalRemainSec = 0
    }

    fun answerApproval(decision: ApprovalDecision) {
        val a = approval ?: return
        engine.resolveApproval(a.token, decision)
        clearApproval()
        if (decision == ApprovalDecision.ALLOW_ALWAYS) {
            notice = "已永久允许「${a.toolName}」（${a.risk}）；可在设置里清除"
        }
    }

    /**
     * 重新编辑：撤回 index 这条用户消息及其之后的所有内容（没回复、出错、
     * 或只是想改措辞时都能用），文本送回输入框，改完直接重发。
     */
    fun recallUser(index: Int) {
        if (busy) { notice = "运行中不能重新编辑，请先停止"; return }
        val m = messages.getOrNull(index) ?: return
        if (m.role != Role.USER) return
        // 尾部逐条删除，直到这条之前为止
        while (messages.size > index) messages.removeAt(messages.size - 1)
        resetStream(); runningTool = ""; runningToolArgs = ""; runningToolCount = 0; clearApproval()
        // 按「第几条用户消息」定位 DB 锚点：界面允许改任意一条历史提问，
        // 只删最后一条会在重发后留下重复的旧问答
        val ordinal = dev.jishu.agent.core.userOrdinalBefore(messages.map { it.role }, index)
        rollingBack = true
        scope.launch {
            // 删除失败也必须解锁，否则发送会被永久挡住
            runCatching { withContext(Dispatchers.IO) { repo.deleteFromUserAt(sessionId, ordinal) } }
            rollingBack = false
            draftRequest = m.text
            notice = "已撤回，可修改后重新发送"
        }
    }

    /**
     * 删除单条消息（气泡下「删除」）：内存先移除让界面立即生效，再按主键删 DB 对应行。
     *
     * 定位用消息自带的 dbId 而不是界面下标：下标会随本地提示行、流式占位、出错行漂移，
     * 一旦库与界面的口径对不上，就会变成「删这条、删掉的是隔壁那条」。
     * dbId=0 的是从未落库的本地行（提示/占位），只从内存移除即可。
     */
    fun deleteMessage(index: Int) {
        if (busy) { notice = "正在运行，先停止再删除"; return }
        val m = messages.getOrNull(index) ?: return
        val id = m.dbId
        messages.removeAt(index)
        resetStream(); runningTool = ""; runningToolArgs = ""; runningToolCount = 0; clearApproval()
        if (id <= 0) { notice = "已删除"; return }
        scope.launch {
            val r = runCatching { withContext(Dispatchers.IO) { repo.deleteMessageById(sessionId, id) } }
            notice = if (r.isFailure) "删除失败：${r.exceptionOrNull()?.message ?: "未知错误"}" else "已删除"
        }
    }

    fun rewind() {
        if (busy) { notice = "运行中不能回滚"; return }
        scope.launch {
            val report = withContext(Dispatchers.IO) { runtime().rewindLastBatch() }
            notice = report.trim().ifBlank { "无可回滚改动" }
        }
    }

    fun testConnection(onResult: (String) -> Unit) {
        scope.launch {
            val r = withContext(Dispatchers.IO) { dev.jishu.agent.llm.OpenAiClient(prefs).testConnection() }
            onResult(r)
        }
    }

    fun dispose() {
        job?.cancel()
        scope.cancel()
    }

    // ---------- 技能种子 ----------

    private fun seedSkillsIfEmpty() {
        val dir = File(ctx.filesDir, "skills")
        dir.mkdirs()
        // 种子只播一次：用户把内置技能删干净后重启，不该又被塞回来
        val marker = File(ctx.filesDir, ".skills_seeded")
        if (marker.exists()) return
        if (dir.listFiles()?.isNotEmpty() == true) {
            marker.createNewFile()
            return
        }
        val seed = File(dir, "wechat-send")
        seed.mkdirs()
        File(seed, "SKILL.md").writeText(
            """# 微信发消息

## 用途
在微信里给指定联系人发送一条消息。

## 步骤
1. `sh` 执行 `am start -n com.tencent.mm/.ui.LauncherUI`（或 `ui_action` open_app com.tencent.mm）。
2. 等待 2 秒（`sh`: `sleep 2`），然后 `ui_dump` 看屏幕。
3. 点「通讯录」：`ui_action` click_text 通讯录。
4. 滚动查找联系人：`ui_dump`，若未出现则 `ui_action` swipe(x=540,y=1600,x2=540,y2=800) 后重试。
5. 点联系人 → 点「发消息」→ `ui_action` input(text="要发的内容")。
6. 点「发送」，再 `ui_dump` 确认消息气泡出现。

## 注意
- 发送属于不可撤销动作，执行前必须先向用户确认内容。
- 微信版本差异大，控件文本可能是「发消息」或「聊天」，找不到就 dump 后按实际文本点。
"""
        )
        val seed2 = File(dir, "device-diagnose")
        seed2.mkdirs()
        File(seed2, "SKILL.md").writeText(
            """# 手机体检

## 用途
快速诊断设备状态：内存、存储、电量、温度、当前前台应用。

## 步骤
按顺序用 `sh`（root=true）执行：
1. `cat /proc/meminfo | head -5`  —— 内存
2. `df -h /data /storage/emulated` —— 存储
3. `dumpsys battery | grep -E "level|temperature|status"` —— 电量与温度
4. `dumpsys activity activities | grep mResumedActivity` —— 前台应用
5. `top -b -n 1 -o %CPU | head -12` —— 最吃 CPU 的进程

## 输出
用表格总结，标出异常项（如可用内存 < 500MB、温度 > 45℃、存储 > 90%）。
"""
        )
        marker.createNewFile()
    }
}

/* ---------------- 可选工具定义（模块二） ---------------- */

data class EnvToolItem(
    val id: String,
    val name: String,
    val desc: String,
    val checkCmd: String,
    val installCmd: String,
    /** apt 环境(Ubuntu/Debian/Kali)的安装命令；空=回退用 installCmd(yum) */
    val aptInstallCmd: String = "",
)

val ENV_TOOLS = listOf(
    EnvToolItem("python", "Python 3", "解释器 + pip，跑脚本/数据处理", "python3 --version 2>&1", "yum install -y python3 python3-pip", "apt-get update && apt-get install -y python3 python3-pip"),
    EnvToolItem("uv", "uv", "飞快的 Python 包/环境管理器", "uv --version 2>&1", "pip3 install uv 2>&1", "apt-get update && apt-get install -y python3 python3-pip && pip3 install uv"),
    EnvToolItem("node", "Node.js", "JS 运行时 + npm，前端/构建脚本", "node --version 2>&1", "yum install -y nodejs npm", "apt-get update && apt-get install -y nodejs npm"),
    EnvToolItem("ssh", "SSH 客户端", "ssh/scp，连远程服务器", "ssh -V 2>&1", "yum install -y openssh-clients", "apt-get update && apt-get install -y openssh-client"),
    EnvToolItem("kimi", "Kimi CLI", "Moonshot Kimi 命令行（需自配 key）", "kimi --version 2>&1", "pip3 install kimi 2>&1", "apt-get update && apt-get install -y python3 python3-pip && pip3 install kimi"),
    EnvToolItem("apk", "APK 分析", "aapt2 拆包看权限/图标/Manifest", "aapt2 version 2>&1", "echo aapt2 已随 Android SDK 内置", ""),
)

/**
 * 场景 provision（8 种）：一次装好一类开发环境的完整依赖。
 * 复用 EnvToolItem：checkCmd 判断就绪、aptInstallCmd 一键装齐。
 */
val ENV_SCENARIOS = listOf(
    EnvToolItem("sc_base", "基础构建", "build-essential / git / curl，编译 C/C++ 与拉代码",
        "gcc --version >/dev/null 2>&1 && git --version >/dev/null 2>&1",
        "", "apt-get update && apt-get install -y build-essential git curl ca-certificates"),
    EnvToolItem("sc_common", "常用工具", "压缩 / 文本 / 进程查看：unzip zip file less procps",
        "unzip -v >/dev/null 2>&1 && less --version >/dev/null 2>&1",
        "", "apt-get update && apt-get install -y unzip zip file less procps psmisc"),
    EnvToolItem("sc_python", "Python 开发", "python3 + pip + venv，跑脚本 / 数据处理",
        "python3 --version >/dev/null 2>&1 && pip3 --version >/dev/null 2>&1",
        "yum install -y python3 python3-pip", "apt-get update && apt-get install -y python3 python3-pip python3-venv"),
    EnvToolItem("sc_node", "Node.js", "node + npm，前端 / 构建脚本",
        "node --version >/dev/null 2>&1",
        "yum install -y nodejs npm", "apt-get update && apt-get install -y nodejs npm"),
    EnvToolItem("sc_go", "Go", "golang 工具链",
        "go version >/dev/null 2>&1",
        "yum install -y golang", "apt-get update && apt-get install -y golang"),
    EnvToolItem("sc_php", "PHP", "php-cli",
        "php --version >/dev/null 2>&1",
        "yum install -y php-cli", "apt-get update && apt-get install -y php-cli"),
    EnvToolItem("sc_rust", "Rust", "rustc + cargo",
        "rustc --version >/dev/null 2>&1",
        "yum install -y rust cargo", "apt-get update && apt-get install -y rustc cargo"),
    EnvToolItem("sc_flutter", "Flutter", "JDK21 + Flutter SDK 装到 /opt/flutter（耗时较长）",
        "test -x /opt/flutter/bin/flutter",
        "", "apt-get update && apt-get install -y openjdk-21-jdk curl unzip xz-utils && mkdir -p /opt/flutter && curl -fsSL https://storage.googleapis.com/flutter_infra_release/releases/stable/linux/flutter_linux_arm64-stable.tar.xz | tar -xJ -C /opt/flutter --strip-components=1 && ln -sf /opt/flutter/bin/flutter /usr/local/bin/flutter"),
)

/* ---------------- 角色卡（模块四） ---------------- */

data class CharacterCard(
    val id: String,
    val name: String,
    val avatar: String = "🎭",
    val description: String = "",
    val personality: String = "",
    val scenario: String = "",
    val firstMes: String = "",
    val mesExample: String = "",
    val systemPrompt: String = "",
    val postHistoryInstructions: String = "",
    val alternateGreetings: List<String> = emptyList(),
    val creatorNotes: String = "",
    val creator: String = "",
    val characterVersion: String = "",
    val tags: List<String> = emptyList(),
    /**
     * 角色声明的专属技能（对应 skills/<name>/SKILL.md）。
     * 与 tags 分开存：tags 是给人看的标签，skills 是要真正注入人设块、
     * 提示模型「遇到这类活先 skill_read 读这份手册」的技能名。
     */
    val skills: List<String> = emptyList(),
    val worldBook: String = "",
    val characterBook: String = "",
    val plotMemory: String = "",
    val createdAt: Long = 0L,
    /** 是否启用：停用后不参与角色选用，也不可被委派 */
    val enabled: Boolean = true,
    /** 是否可被自动委派：开启后主 Agent 可把子任务派发给这个角色(专家) */
    val delegatable: Boolean = false,
) {
    /** 世界书统一出口：优先标准 character_book，回退旧 world_book */
    val book: String get() = characterBook.ifBlank { worldBook }

    fun toJson(): String = org.json.JSONObject().apply {
        put("id", id); put("name", name); put("avatar", avatar)
        put("description", description); put("personality", personality)
        put("scenario", scenario); put("first_mes", firstMes)
        put("mes_example", mesExample)
        put("system_prompt", systemPrompt)
        put("post_history_instructions", postHistoryInstructions)
        put("alternate_greetings", org.json.JSONArray(alternateGreetings))
        put("creator_notes", creatorNotes)
        put("creator", creator); put("character_version", characterVersion)
        put("tags", org.json.JSONArray(tags))
        put("skills", org.json.JSONArray(skills))
        put("character_book", book)
        put("world_book", worldBook)
        put("plot_memory", plotMemory)
        put("created_at", createdAt)
        put("enabled", enabled)
        put("delegatable", delegatable)
    }.toString()

    companion object {
        fun fromJson(s: String): CharacterCard? {
            val o = runCatching { org.json.JSONObject(s) }.getOrNull() ?: return null
            val name = o.optString("name").ifBlank { return null }
            val id = o.optString("id").ifBlank { java.util.UUID.randomUUID().toString() }
            val book = o.optString("character_book").ifBlank { o.optString("world_book") }
            return CharacterCard(
                id = id, name = name,
                avatar = o.optString("avatar").ifBlank { "🎭" },
                description = o.optString("description"),
                personality = o.optString("personality"),
                scenario = o.optString("scenario"),
                firstMes = o.optString("first_mes"),
                mesExample = o.optString("mes_example"),
                systemPrompt = o.optString("system_prompt"),
                postHistoryInstructions = o.optString("post_history_instructions"),
                alternateGreetings = o.optJSONArray("alternate_greetings")?.let { a ->
                    (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() }
                } ?: emptyList(),
                creatorNotes = o.optString("creator_notes"),
                creator = o.optString("creator"),
                characterVersion = o.optString("character_version"),
                tags = o.optJSONArray("tags")?.let { a ->
                    (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() }
                } ?: emptyList(),
                skills = o.optJSONArray("skills")?.let { a ->
                    (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() }
                } ?: emptyList(),
                worldBook = o.optString("world_book").ifBlank { book },
                characterBook = book,
                plotMemory = o.optString("plot_memory"),
                createdAt = o.optLong("created_at", 0L),
                enabled = o.optBoolean("enabled", true),
                delegatable = o.optBoolean("delegatable", false),
            )
        }

        fun listToJson(list: List<CharacterCard>): String =
            org.json.JSONArray(list.map { it.toJson() }).toString()

        fun listFromJson(json: String): List<CharacterCard> {
            val arr = runCatching { org.json.JSONArray(json) }.getOrNull() ?: return emptyList()
            return (0 until arr.length()).mapNotNull { fromJson(arr.optString(it)) }
        }
    }
}
