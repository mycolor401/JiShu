package dev.jishu.agent.ui

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.jishu.agent.core.Prefs
import dev.jishu.agent.gui.A11yService
import dev.jishu.agent.runtime.AndroidToolRuntime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 插件套件 + 脚本库的运行期状态（AppState 拆分第 6 块）。
 *
 * 两类放在一起，因为它们共享同一个模式：**都是「有一件后台任务在跑，界面要显示进度」**。
 * 字段少、边界清楚，属于拆分末尾收尾的一块。
 *
 * 注意：脚本的存储（ScriptStore）不在这里，它是 AppState 里的 `val scripts`，
 * 因为 script_* 工具与 UI 共用同一份文件存储，那个对象要跨层级传。这里只管状态。
 */
class PluginState(
    private val ctx: Context,
    private val prefs: Prefs,
    private val scope: CoroutineScope,
    /** 技能列表要的工具运行时（原 AppState.runtime()，lambda 延迟求值）。 */
    private val runtimeProvider: () -> AndroidToolRuntime,
    /** 环境域动作（第 5 步拆环境前先回调桥接，见拆分方案）。 */
    private val setupBuildEnv: () -> Unit,
    private val installEnvToolSync: suspend (EnvToolItem) -> Pair<Boolean, String>,
) {

    /** 正在安装的 bundle id（null=空闲） */
    var pluginBusy by mutableStateOf<String?>(null)
        private set

    /** 安装结果提示 */
    var pluginMsg by mutableStateOf("")
        private set

    fun beginInstall(bundleId: String) {
        pluginBusy = bundleId
        pluginMsg = ""
    }

    fun finishInstall(msg: String) {
        pluginMsg = msg
        pluginBusy = null
    }

    fun setMsg(msg: String) {
        pluginMsg = msg
    }

    /** 只清忙碌标记（结果消息稍后再单独设） */
    fun setBusyNull() {
        pluginBusy = null
    }

    /* ---------------- 拆分第二轮第 4 步搬入：插件安装逻辑 ---------------- */

    /** 已安装的技能名集合 */
    fun installedSkillNames(): Set<String> =
        runCatching { dev.jishu.agent.tools.Skills.list(runtimeProvider()).map { it.first }.toSet() }.getOrDefault(emptySet())

    /** 一键装配件（安装事务：批量 create 技能，统计新增/已存在/失败） */
    fun installBundle(bundle: PluginBundle) {
        if (pluginBusy != null) return
        beginInstall(bundle.id)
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
                        !coreReady && dev.jishu.agent.core.EnvInstallState.start(
                            ctx,
                            downloadUrl = prefs.envUrl(prefs.selectedEnvId).ifBlank { null },
                            stripComponents = linuxEnvById(prefs.selectedEnvId).stripComponents,
                            expectedSha256 = linuxEnvById(prefs.selectedEnvId).sha256,
                            envId = prefs.selectedEnvId,
                        ) -> buildEnv = true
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
                setBusyNull()
                val toolPart = if (envOk + envFail > 0) {
                    if (envFail > 0) "环境工具 成功 $envOk · 失败 $envFail（${envFailMsgs.joinToString("；")}）"
                    else "环境工具 $envOk 项已装好"
                } else ""
                val envPart = when {
                    envTriggered == 0 -> ""
                    buildEnvReady -> " · 构建环境已就绪（JDK21+Gradle 8.14.9+SDK34）" + if (toolPart.isNotEmpty()) "；$toolPart" else ""
                    buildEnv -> " · 已触发构建环境安装（gradle/java/SDK 后台进行，进度见设置页）" + if (toolPart.isNotEmpty()) "；$toolPart" else ""
                    buildEnvSetup -> " · 正在线搭建构建工具(apt JDK/Gradle + 下载 Android SDK，约十几分钟，完成后设置页会显示就绪；maven 依赖首次构建在线拉)" + if (toolPart.isNotEmpty()) "；$toolPart" else ""
                    buildEnvMissing.isNotEmpty() -> " · 在线 Linux 缺构建组件（${buildEnvMissing.joinToString(", ") { it.substringAfterLast('/') }}），编 APK 需补装：① 设置页切「完整构建环境」并配 EulerOS 下载地址（或改装 full 包）；② 或终端 apt install openjdk-21-jdk-headless gradle 自装（SDK/aapt2 需 full 包）。" + if (toolPart.isNotEmpty()) "；$toolPart" else ""
                    toolPart.isNotEmpty() -> " · $toolPart"
                    else -> " · 环境工具已触发（结果见设置页环境状态）"
                }
                finishInstall("「${bundle.name}」装配完成：技能 新增/更新 $ok · 已存在 $skip · 失败 $fail$envPart")
            }
        }
    }

    // ---------- 技能种子（拆分第二轮第 14 步自 AppState 搬入） ----------
    // ---------- 技能种子 ----------

    fun seedSkillsIfEmpty() {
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

/**
 * 脚本库运行期状态。列表版本号、正在跑的脚本、逐步日志。
 */
class ScriptState(
    private val ctx: Context,
    private val scope: CoroutineScope,
    private val scripts: dev.jishu.agent.script.ScriptStore,
) {

    /** 列表版本号：File 变化不会触发重组，靠它手动刷新 */
    var scriptsVersion by mutableStateOf(0)
        private set

    /** 正在跑的脚本名；非 null 时页面上显示运行中并禁掉别的运行入口 */
    var runningScript by mutableStateOf<String?>(null)

    /**
     * 脚本逐步日志（实时追加），跑完替换成完整报告。
     *
     * 初始值留空，真正的历史日志由 AppState 在 IO 线程补上：
     * 原来构造时就调 restoreScriptLog()，而它是「列目录 + 逐个 readText + JSON 解析」
     * 全量扫一遍 scripts/，跑在 AppState 构造里就是主线程磁盘 IO，
     * 脚本攒到几十个时首帧会明显发顿。日志晚几十毫秒出现毫无影响。
     */
    var scriptLog by mutableStateOf("")
        private set

    /** 列表有变动时调用，让 UI 重新读目录 */
    fun bumpVersion() {
        scriptsVersion += 1
    }

    /** 语义化别名：界面「刷新」按钮直接调它 */
    fun refreshScripts(): Unit = bumpVersion()

    fun appendLog(line: String) {
        scriptLog = if (scriptLog.isEmpty()) line else scriptLog + "\n" + line
    }

    fun replaceLog(text: String) {
        scriptLog = text
    }

    fun finishRun() {
        runningScript = null
    }

    /* ---------------- 拆分第二轮第 4 步搬入：脚本运行逻辑 ---------------- */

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
                    if (scriptLog.isBlank()) replaceLog(restored)
                }
            }
        }
    }

    /** 把时间戳渲染成 MM-dd HH:mm，用本地时区 */
    private fun formatClock(ts: Long): String =
        java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.getDefault())
            .format(java.util.Date(ts))

    private var scriptJob: Job? = null

    /** 从界面手动运行：和模型的 script_run 走同一个解释器，行为一致 */
    fun runScript(cfg: dev.jishu.agent.script.Script) {
        if (runningScript != null) return
        runningScript = cfg.name
        val svc = A11yService.instance
        if (svc == null) {
            replaceLog("✗ 无障碍服务未连接。请到「能力 → 界面操作」里开启后再跑脚本。")
            runningScript = null
            return
        }
        replaceLog("开始执行「${cfg.name}」…")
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
                replaceLog(synchronized(logBuf) { logBuf.toString() })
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
            val result = withContext(Dispatchers.IO) { runner.run(cfg.body) }
            withContext(Dispatchers.IO) {
                scripts.recordRun(
                    cfg.id,
                    result.startsWith("✓"),
                    result.lines().firstOrNull() ?: "",
                    log = result,
                )
            }
            flusher.cancel()
            replaceLog(result)
            finishRun()
            refreshScripts()
        }
    }

    fun clearScriptLog() {
        replaceLog("")
    }

    fun stopScript() {
        scriptJob?.cancel()
        scriptJob = null
        finishRun()
        appendLog("（已手动停止）")
    }
}
