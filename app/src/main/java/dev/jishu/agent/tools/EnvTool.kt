package dev.jishu.agent.tools

import dev.jishu.agent.core.EnvInstallState
import dev.jishu.agent.core.ProotEnv
import dev.jishu.agent.core.Prefs
import dev.jishu.agent.core.Risk
import dev.jishu.agent.core.RootfsInstaller
import dev.jishu.agent.core.ToolRuntime
import dev.jishu.agent.core.ToolSpec
import dev.jishu.agent.ui.aptMirrorById
import dev.jishu.agent.ui.aptSourcesContent
import dev.jishu.agent.ui.defaultMirror
import dev.jishu.agent.ui.linuxEnvById
import org.json.JSONObject

/**
 * 查看 / 安装机枢自带的构建容器环境（proot + arm64 rootfs）。
 *
 * - status：只读探测（proot 二进制、rootfs 关键组件、版本、占用体积）
 * - prepare：把 APK assets 里内置的 rootfs.tar.gz 解压到 /data/local/tmp（需 root，后台进行）
 * - apt_mirror：对 Ubuntu/Debian/Kali 环境一键换源到国内镜像并 apt update（需 root）
 */
class EnvTool(
    private val nativeLibDir: String,
) : Tool {

    override val spec = ToolSpec(
        name = "build_env",
        description = """查看或安装机枢自带的构建容器（proot + arm64 rootfs，内置 JDK21 / Gradle 8.5 / Android SDK 34 / Maven 依赖）。
status：只读检查 proot 二进制、rootfs 关键组件、环境版本与占用体积。
prepare：把 APK 内置的环境包解压到 ${ProotEnv.ROOTFS}（需 root，约 1.2GB，1–4 分钟，在后台进行，立即返回）。
apt_mirror：对当前选中的 Ubuntu/Debian/Kali 环境一键换源到国内镜像并 apt update（需 root；可选 mirror 参数指定镜像 id）。
首次使用或换机后，先 status，未就绪再 prepare；prepare 后用 status 轮询进度。""",
        schema = objectSchema(
            props = mapOf(
                "action" to prop("string", "status / prepare / apt_mirror", listOf("status", "prepare", "apt_mirror")),
                "mirror" to prop("string", "apt_mirror 专用：国内镜像 id(留空=用已选/默认镜像)"),
            ),
            required = listOf("action"),
        ),
        risk = Risk.LOW,
    )

    override fun riskFor(args: JSONObject): Risk =
        if (args.optString("action") == "prepare") Risk.HIGH else Risk.LOW

    override suspend fun run(args: JSONObject, rt: ToolRuntime): String {
        return when (val action = args.optString("action", "status")) {
            "status" -> status(rt)
            "prepare" -> prepare(rt)
            "apt_mirror" -> aptMirror(rt, args)
            else -> throw ToolError("未知 action：$action，支持 status / prepare / apt_mirror")
        }
    }

    /**
     * 探活结果缓存。
     *
     * status 的探活脚本里有 `du -sh` 扫 2 万多个文件、1.2GB 的 rootfs，
     * 模型排查构建问题时常常连着调好几次 status，每次都重跑一遍纯属浪费。
     * 缓存按 [probeKey] 失效：rootfs 目录 mtime 变（装完/删掉/新解压）或环境版本变就自动重探；
     * 再加 30s TTL 兜底，避免安装过程改了内部文件而目录 mtime 没动的情况。
     */
    private data class ProbeCache(val key: String, val at: Long, val stdout: String, val ready: Boolean)

    /** 探活缓存有效期：即便 key 没变，超过这个时间也重探一次兜底。 */
    private val PROBE_TTL_MS = 30_000L

    @Volatile
    private var probeCache: ProbeCache? = null

    /** 探活缓存 key：环境版本 + proot 落地路径 + rootfs 目录 mtime + .env-version 标记文件的 mtime/size。 */
    private fun probeKey(): String {
        val rf = java.io.File(ProotEnv.ROOTFS)
        val marker = java.io.File(rf, ".env-version")
        return buildString {
            append(ProotEnv.ENV_VERSION).append('|')
            append(nativeLibDir).append('|')
            append(rf.lastModified()).append('|')
            append(marker.lastModified()).append(':').append(marker.length())
        }
    }

    private fun status(rt: ToolRuntime): String {
        val key = probeKey()
        val cached = probeCache?.takeIf { it.key == key && System.currentTimeMillis() - it.at < PROBE_TTL_MS }
        // 安装进行中一律实时探测：此时 rootfs 每几秒都在变，缓存只会让进度滞后
        val out: String
        val ready: Boolean
        if (cached != null && !EnvInstallState.running) {
            out = cached.stdout
            ready = cached.ready
        } else {
            val r = rt.shell(probeCmd(), useRoot = false, timeoutSec = 120, workdir = null)
            out = r.stdout
            ready = out.contains("STATUS_READY")
            probeCache = ProbeCache(key, System.currentTimeMillis(), out, ready)
        }
        val missingLine = out.lineSequence().firstOrNull { it.startsWith("STATUS_MISSING:") }
        val head = buildString {
            append("proot 内置：").append(if (ProotEnv.prootReady(nativeLibDir)) "✅ 就位" else "❌ 缺失")
            append("　容器环境：").append(if (ready) "✅ 就绪，可直接 build_apk" else "❌ 未就绪")
            if (missingLine != null) {
                append("（缺：").append(missingLine.removePrefix("STATUS_MISSING:").trim()).append("）")
            }
            append("\n容器根目录：").append(ProotEnv.ROOTFS)
            if (EnvInstallState.running) {
                append("\n安装进度：").append(EnvInstallState.percent).append("% ")
                append(EnvInstallState.detail)
            } else if (EnvInstallState.lastResult != null) {
                append("\n上次安装：").append(if (EnvInstallState.ok) "✅ " else "❌ ")
                append(EnvInstallState.lastResult)
            } else if (!ready) {
                append("\n提示：可执行 build_env{action=prepare} 从 APK 内置包离线安装。")
            }
            append('\n')
        }
        return head + "\n" + out.trim()
    }

    /** 探活脚本本身。独立出来是为了让 status 能整体缓存/复用，也方便单点调试。 */
    private fun probeCmd(): String = buildString {
        append("ND=").append(ProotEnv.sq(nativeLibDir)).append("; ")
        append("RF=").append(ProotEnv.sq(ProotEnv.ROOTFS)).append("; ")
        append("echo '[proot 二进制]'; ")
        append("for f in libproot.so libloader.so libtalloc.so; do ")
        append("[ -f \$ND/\$f ] && echo \"OK \$f \$(stat -c%s \$ND/\$f) bytes\" || echo \"缺失 \$f\"; done; ")
        append("echo '[rootfs 关键组件]'; ")
        append("MISS=''; ")
        append("for f in bin/bash usr/lib/jvm/java-21-openjdk/bin/java opt/gradle/bin/gradle ")
        append("opt/android-sdk/build-tools/34.0.0/aapt2 opt/maven-repo; do ")
        append("[ -e \"\$RF/\$f\" ] && echo \"OK \$f\" || { echo \"缺失 \$f\"; MISS=\"\$MISS \$f\"; }; done; ")
        append("[ -z \"\$MISS\" ] && echo 'STATUS_READY' || echo \"STATUS_MISSING:\$MISS\"; ")
        append("echo \"[环境版本] \$(cat \$RF/.env-version 2>/dev/null || echo 无标记)\"; ")
        // 注意：不能写成 `du ... || echo 不存在`。App 身份读不了 rootfs 里部分 root 属主的目录
        // （如 root/.gradle），du 会边报错边正常输出体积，但退出码是 1，导致误报「rootfs 不存在」。
        // 所以体积是否存在只看目录是否存在、以及 du 有没有输出，不看退出码。
        append("echo '[体积]'; ")
        append("if [ -d \$RF ]; then ")
        append("S=\$(du -sh \$RF 2>/dev/null | tail -n1 | cut -f1); ")
        append("[ -n \"\$S\" ] && echo \"\$S　(部分目录无读权限，未计入)\" || echo '体积未知（du 无输出）'; ")
        append("else echo 'rootfs 不存在'; fi")
    }

    private fun prepare(rt: ToolRuntime): String {
        if (EnvInstallState.running) {
            return "安装已在进行中：${EnvInstallState.percent}%　${EnvInstallState.detail}\n" +
                "稍后用 build_env{action=status} 查看进度。"
        }
        // rootfs 在机枢私有目录，App 自己解压/读写，无需 root；有 root 时顺便迁移旧位置
        val (ready, missing) = RootfsInstaller.verify(RootfsInstaller.suPath(), ProotEnv.ENV_VERSION)
        if (ready) {
            return "✅ 内置构建环境已就绪（${ProotEnv.ROOTFS}），可直接用 build_apk 构建。"
        }
        if (!RootfsInstaller.assetAvailable(rt.appCtx)) {
            // 没内置包时，若配了在线下载地址，就改成「下载 → 解压」一步到位
            val prefs = Prefs(rt.appCtx)
            val env = linuxEnvById(prefs.selectedEnvId)
            val url = prefs.envUrl(prefs.selectedEnvId)
            if (url.isNotBlank()) {
                EnvInstallState.reset()
                val began = EnvInstallState.start(rt.appCtx, downloadUrl = url)
                if (!began) return "安装任务已在运行，请稍后查询 status。"
                return buildString {
                    append("⏳ 已开始在线下载并安装「").append(env.name).append("」\n")
                    append("下载地址：").append(url).append('\n')
                    append("落地：").append(ProotEnv.EXTERNAL_ROOTFS).append(" → ").append(ProotEnv.ROOTFS).append('\n')
                    append("约 ").append(env.sizeMb).append("MB，下载+解压视网速与闪存而定。\n")
                    append("期间可用 build_env{action=status} 查看进度。")
                    if (env.hasApt) append("\n装完后可用 build_env{action=apt_mirror} 一键换国内源。")
                }
            }
            return "❌ 当前 APK 未内置环境包，且未配置在线下载地址。\n" +
                "可行做法：① 在设置里填 rootfs 下载地址后重试；② 安装 release 完整包后再装；" +
                "③ 若本机已有 ${ProotEnv.ROOTFS}，直接 build_apk 即可，无需安装。"
        }
        EnvInstallState.reset()
        val began = EnvInstallState.start(rt.appCtx)
        if (!began) return "安装任务已在运行，请稍后查询 status。"
        return buildString {
            append("⏳ 已开始后台安装内置构建环境\n")
            append("目标：").append(ProotEnv.ROOTFS).append('\n')
            if (missing.isNotEmpty()) append("当前缺失：").append(missing.joinToString(", ")).append('\n')
            append("约 1.2GB，需 1–4 分钟（取决于闪存速度）。\n")
            append("安装期间可用 build_env{action=status} 查看进度；完成后 build_apk 即可直接构建。")
        }
    }

    /** apt 一键换源：把选中发行版的 /etc/apt/sources.list 指向国内镜像，并 proot 内 apt update。 */
    private fun aptMirror(rt: ToolRuntime, args: JSONObject): String {
        val prefs = Prefs(rt.appCtx)
        val env = linuxEnvById(prefs.selectedEnvId)
        if (!env.hasApt) {
            return "❌ 当前选中的环境「${env.name}」(${env.distro.label})不走 apt，无需换源。\n" +
                "apt 换源仅对 Ubuntu / Debian / Kali 环境有效。"
        }
        val mirror = args.optString("mirror").takeIf { it.isNotBlank() }?.let { aptMirrorById(it) }
            ?: aptMirrorById(prefs.aptMirrorId(env.distro.name))
            ?: defaultMirror(env.distro)
            ?: return "❌ 没有适合 ${env.distro.label} 的国内镜像。"
        // 换源写的是机枢私有目录里的 sources.list，App 自己即可，无需 root
        val sources = aptSourcesContent(env, mirror)
        // 1) 写 /etc/apt/sources.list（root shell 直接写文件）
        val writeCmd = buildString {
            append("RF=").append(ProotEnv.sq(ProotEnv.ROOTFS)).append("; ")
            append("mkdir -p \$RF/etc/apt && ")
            append("cat > \$RF/etc/apt/sources.list <<'JISHU_EOF'\n")
            append(sources)
            append("JISHU_EOF\n")
            append("echo WROTE_OK")
        }
        val w = rt.shell(writeCmd, useRoot = false, timeoutSec = 60, workdir = null)
        if (!w.stdout.contains("WROTE_OK")) {
            return "❌ 写 sources.list 失败：\n" + (w.stdout + "\n" + w.stderr).take(600)
        }
        // 2) apt update（proot 进 rootfs，先确保 DNS）
        val guest = "rm -f /etc/resolv.conf 2>/dev/null; printf 'nameserver 223.5.5.5\\nnameserver 8.8.8.8\\n' > /etc/resolv.conf; " +
            "export DEBIAN_FRONTEND=noninteractive; apt-get update 2>&1 | tail -25"
        val u = rt.shell(ProotEnv.wrap(nativeLibDir, guest), useRoot = false, timeoutSec = 300, workdir = null)
        val ok = u.code == 0 || u.stdout.contains("Reading package lists") || u.stdout.contains("Fetched")
        return buildString {
            append(if (ok) "✅ 已换源并更新索引\n" else "⚠️ 已写入源，apt update 可能有错\n")
            append("环境：").append(env.name).append('\n')
            append("镜像：").append(mirror.name).append("　").append(mirror.baseUrl).append('\n')
            append("sources.list:\n").append(sources.trim()).append('\n')
            if (!ok) append("apt 输出:\n").append((u.stdout + "\n" + u.stderr).take(600))
        }
    }
}
