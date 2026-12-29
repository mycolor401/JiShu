package dev.jishu.agent.ui

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.jishu.agent.core.Prefs
import dev.jishu.agent.runtime.AndroidToolRuntime
import dev.jishu.agent.tools.EnvTool
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Linux 环境领域（AppState 拆分第 3 块）。
 *
 * 覆盖三类状态，共同点是「都描述这台手机里的 proot 环境」：
 * 1. 环境总览：自检文本、检测中标记；
 * 2. 可选工具一键装：每个工具的安装状态；
 * 3. 在线搭构建工具 + apt 换源：长任务进度与结果。
 *
 * 字段里 4 个是 `private set`（envStatus / envBusy / envToolState / buildEnvStep），
 * 迁移时改成普通可写属性——它们本来只被 AppState 内部写，搬到独立类后外部写会
 * 破坏状态机，所以由类自己持有并对外只读：见各属性的 [private set] 说明。
 *
 * 拆分第二轮第 5 步：探测 / 工具一键装 / 在线搭构建工具 / apt 换源的逻辑
 * 也从 AppState 搬入本类（原靠 probe 回调桥接，现直接注入 ctx/prefs 与
 * runtimeProvider lambda——runtime() 要读当前 sessionId，必须延迟求值，
 * 沿用 PluginState 的写法）。AppState 只留同名薄转发，调用点零改动。
 *
 * 环境面板的 6 个展开开关（envOpen*）不在这里：它们是纯 UI 壳状态，
 * 已归位 [UiShellState]，混进来会让这个类开始依赖 Compose 布局语义。
 */
class EnvState(
    private val ctx: Context,
    private val prefs: Prefs,
    private val scope: CoroutineScope,
    /** 工具运行时（原 AppState.runtime()，lambda 延迟求值）。 */
    private val runtimeProvider: () -> AndroidToolRuntime,
) {

    /** 环境自检文本（root shell 跑一次，展示 proot/rootfs/版本/体积） */
    var envStatus by mutableStateOf("")
        private set

    /** 环境自检进行中：防连点重复跑 root shell */
    var envBusy by mutableStateOf(false)
        private set

    /** 每个工具的运行时状态文本：未检测 / …检测中 / …安装中 / ✅已装 / ❌失败 / ⬜未装 */
    var envToolState by mutableStateOf<Map<String, String>>(emptyMap())
        private set

    /** 在线搭建构建工具进行中 */
    var buildEnvBusy by mutableStateOf(false)
        private set

    /** 在线搭建构建工具的结果提示 */
    var buildEnvMsg by mutableStateOf<String?>(null)

    /** 实时步骤（轮询 guest 命令写的进度文件），如「第 2/6 步：apt 安装 JDK21」 */
    var buildEnvStep by mutableStateOf("")
        private set

    /** apt 换源进行中 */
    var aptBusy by mutableStateOf(false)
        private set

    /** apt 换源结果 */
    var aptResult by mutableStateOf<String?>(null)
        private set

    fun envToolStatus(id: String): String = envToolState[id] ?: "未检测"

    /* ---------------- 由 AppState 驱动的写入口 ---------------- */

    /** 跑一次环境自检：防重入 + 异常兜底，探测实现见 [probeEnvStatus]。 */
    fun refreshEnvStatus() {
        if (envBusy) return
        envBusy = true
        scope.launch {
            val txt = runCatching { probeEnvStatus() }.getOrElse { "环境自检失败：${it.message}" }
            envStatus = txt
            envBusy = false
        }
    }

    fun applyEnvStatus(text: String) {
        envStatus = text
    }

    fun markEnvTool(id: String, state: String) {
        envToolState = envToolState + (id to state)
    }

    fun applyEnvToolState(map: Map<String, String>) {
        envToolState = map
    }

    fun beginBuildEnv() {
        buildEnvBusy = true
        buildEnvMsg = null
        buildEnvStep = ""
    }

    fun updateBuildEnvStep(step: String) {
        buildEnvStep = step
    }

    fun finishBuildEnv(msg: String?) {
        buildEnvMsg = msg
        buildEnvBusy = false
    }

    fun beginApt() {
        if (aptBusy) return
        aptBusy = true
        aptResult = null
    }

    fun finishApt(result: String) {
        aptResult = result
        aptBusy = false
    }

    /* ---------------- Linux 环境总览（模块二） ---------------- */

    private suspend fun probeEnvStatus(): String = withContext(Dispatchers.IO) {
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
            val out = runtimeProvider().shell(cmd, useRoot = false, timeoutSec = 60, workdir = null)
            val txt = buildString {
                append("exit=").append(out.code).append('\n')
                append(out.stdout.trim())
                if (out.stderr.isNotBlank()) append("\n[stderr] ").append(out.stderr.trim())
            }
            txt
    }

    /* ---------------- 可选工具一键装（模块二） ---------------- */

    fun checkEnvTool(tool: EnvToolItem): Unit = runEnvToolCmd(tool, tool.checkCmd, install = false)

    fun installEnvTool(tool: EnvToolItem) {
        val cmd = if (tool.aptInstallCmd.isNotBlank()) tool.aptInstallCmd else tool.installCmd
        runEnvToolCmd(tool, cmd, install = true)
    }

    /**
     * 同步装一个环境工具：真正跑完 apt/yum 命令、更新状态、返回(是否成功, 结果消息)。
     * 供插件套件装配用——等真实结果，而不是"触发即返回"的假安装。
     */
    suspend fun installEnvToolSync(tool: EnvToolItem): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val linuxEnv = linuxEnvById(prefs.selectedEnvId)
        val cmd = if (tool.aptInstallCmd.isNotBlank()) tool.aptInstallCmd else tool.installCmd
        val nd = ctx.applicationInfo.nativeLibraryDir
        val wrapped = dev.jishu.agent.core.ProotEnv.wrap(nd, cmd)
        val out = runtimeProvider().shell(wrapped, useRoot = false, timeoutSec = 600, workdir = null)
        val firstLine = out.stdout.trim().lineSequence().firstOrNull { it.isNotBlank() }?.take(70) ?: ""
        val pair = if (out.code == 0) {
            true to ("✅ 已装" + firstLine.let { if (it.isBlank()) "" else "（$it）" })
        } else {
            val err = out.stderr.ifBlank { out.stdout }.trim().lineSequence().firstOrNull { it.isNotBlank() }?.take(70) ?: "exit=${out.code}"
            false to ("❌ 失败：$err")
        }
        withContext(Dispatchers.Main) { markEnvTool(tool.id, pair.second) }
        pair
    }

    /* ---------------- 在线搭建构建工具（全在线：apt JDK + 下 Gradle/SDK + 内置 arm64 工具覆盖） ---------------- */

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
        beginBuildEnv()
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
            fun setStep(s: String) { scope.launch(Dispatchers.Main) { updateBuildEnvStep(s) } }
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
                    finishBuildEnv(null)
                    buildEnvMsg = "❌ " + lastErr.ifBlank { "下载失败(检查网络/镜像源)" }
                }
                return@launch
            }
            setStep("解压装配(不装 dpkg)")
            val nd = ctx.applicationInfo.nativeLibraryDir
            fun sh(cmd: String) = runtimeProvider().shell(dev.jishu.agent.core.ProotEnv.wrap(nd, cmd), useRoot = false, timeoutSec = 600, workdir = null)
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
                finishBuildEnv(null)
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
        markEnvTool(tool.id, "…${if (install) "安装" else "检测"}中")
        scope.launch(Dispatchers.IO) {
            val nd = ctx.applicationInfo.nativeLibraryDir
            val wrapped = dev.jishu.agent.core.ProotEnv.wrap(nd, guestCmd)
            val out = runtimeProvider().shell(wrapped, useRoot = false, timeoutSec = if (install) 600 else 60, workdir = null)
            val firstLine = { s: String -> s.trim().lineSequence().firstOrNull { it.isNotBlank() }?.take(70) ?: "" }
            val res = if (out.code == 0) {
                "✅ 已装" + firstLine(out.stdout).let { if (it.isBlank()) "" else "（$it）" }
            } else if (install) {
                "❌ 失败：" + firstLine(out.stderr.ifBlank { out.stdout }).ifBlank { "exit=${out.code}" }
            } else {
                "⬜ 未装"
            }
            scope.launch(Dispatchers.Main) { markEnvTool(tool.id, res) }
        }
    }

    /* ---------------- apt 一键换源（Ubuntu/Debian/Kali） ---------------- */

    /** 把当前选中的 Ubuntu/Debian/Kali 环境的 apt 源一键换成国内镜像并 apt update。 */
    fun aptMirror(mirrorId: String) {
        if (aptBusy) return
        beginApt()
        scope.launch(Dispatchers.IO) {
            val res = try {
                val nd = ctx.applicationInfo.nativeLibraryDir
                val envTool = EnvTool(nd)
                val args = org.json.JSONObject().apply {
                    put("action", "apt_mirror")
                    if (mirrorId.isNotBlank()) put("mirror", mirrorId)
                }
                envTool.run(args, runtimeProvider())
            } catch (e: Exception) {
                "❌ 换源失败：${e.message}"
            }
            scope.launch(Dispatchers.Main) { finishApt(res) }
        }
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
