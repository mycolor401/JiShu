package dev.jishu.agent.core

import android.content.Context
import java.io.File

/**
 * 机枢自带的 Linux 容器环境（proot + arm64 rootfs）。
 *
 * 设计要点：
 * - proot 四件套（proot / loader / talloc / android-shmem）随 APK 内置在 jniLibs，
 *   安装后落在 nativeLibraryDir，是真实文件，可直接 exec（不依赖用户装 Termux）。
 * - rootfs 位于 /data/local/tmp/jishu-rootfs：该分区属 shell_data_file，
 *   su 域对它具备 execute 权限，可绕开 app_data_file 上的 chcon 限制。
 * - 容器内是原生 arm64 的 JDK21 + Gradle 8.14.9 + build-tools 34，可在手机上真编 APK。
 */
object ProotEnv {

    /** App 私有目录（新用户安装机枢后的 dataDir，如 /data/user/0/dev.jishu.agent）。
     * 由 init(context) 注入；未注入用默认值兜底。
     * rootfs 放这里：App 进程可直接读写、无需 root，卸载即清理，不污染系统分区。 */
    @Volatile
    private var appDataDir: String = "/data/user/0/dev.jishu.agent"

    /** App 启动早期调用一次，注入真实私有目录（兼容多用户 / 工作资料）。 */
    fun init(context: Context) {
        val d = runCatching { context.dataDir?.absolutePath }.getOrNull()
            ?: runCatching { context.filesDir?.parentFile?.absolutePath }.getOrNull()
            ?: runCatching { context.applicationInfo?.dataDir }.getOrNull()
        if (!d.isNullOrBlank()) appDataDir = d
    }

    /** 首次把 assets 里的静态 busybox 释放到 App 私有目录并加可执行位。
     * 真 chroot 方案的核心工具；释放失败不影响启动(wrap 会 fallback proot)。 */
    fun ensureBusybox(context: Context): Boolean {
        val f = File(BUSYBOX)
        if (f.isFile && f.canExecute() && f.length() > 100_000) return true
        return try {
            f.parentFile?.mkdirs()
            context.assets.open(ASSET_BUSYBOX).use { inp ->
                f.outputStream().use { out -> inp.copyTo(out) }
            }
            f.setReadable(true, false)
            f.setExecutable(true, false)
            f.isFile && f.canExecute()
        } catch (e: Exception) {
            false
        }
    }

    /** rootfs 根目录：机枢 App 私有目录下，App 进程可直读直写、无需 root。 */
    val ROOTFS: String get() = "$appDataDir/files/rootfs"

    /** proot 运行期临时目录，与 rootfs 同属 App 私有目录 */
    val TMP_DIR: String get() = "$appDataDir/files/tmp"

    /** busybox 静态二进制落地路径(App 私有目录，首次从 assets 释放)。
     * Eta 式真 chroot 方案的核心工具：提供 chroot/tar/unshare/mv/mkdir 等 applet，
     * 静态 arm64(musl) 不依赖 libc，Android 原生可直接跑。 */
    val BUSYBOX: String get() = "$appDataDir/files/busybox"

    /** APK assets 里内置的 busybox(静态 arm64) */
    const val ASSET_BUSYBOX = "busybox"

    /** 旧版 rootfs 位置，仅用于一次性迁移 */
    const val LEGACY_ROOTFS = "/data/local/tmp/jishu-rootfs"
    const val LEGACY_TMP_DIR = "/data/local/tmp/jishu-tmp"

    /** 容器内构建用的最小 PATH */
    const val GUEST_PATH =
        "/usr/lib/jvm/java-21-openjdk/bin:/opt/gradle/bin:/usr/local/bin:/usr/bin:/bin"

    const val JAVA_HOME = "/usr/lib/jvm/java-21-openjdk"

    /** APK assets 里内置环境包的文件名。
     * 特意不用 .gz 后缀：aapt2 会自动解压 .gz/.bz2 并去掉后缀，
     * 那样既让 noCompress 失效，包体也会被重新 deflate 压一遍。 */
    const val ASSET_ROOTFS = "rootfs.bin"

    /** 轻量包里不再内置 rootfs.bin，构建环境单独放在外部存储这个路径。
     * 736M 的环境只需首次部署一次，之后每次发版都重打进 APK 会让包卡在 747M，
     * 安装几分钟还容易失败。首次部署时由 RootfsInstaller 用 root 直接解压这个文件。 */
    val EXTERNAL_ROOTFS: String get() = "$appDataDir/files/rootfs.bin"

    /** 内置包的条目总数，用于解压进度百分比 */
    const val ROOTFS_ENTRIES = 21750

    /** 环境版本：升级内置包时递增，用来判断已落地环境是否需要重装 */
    const val ENV_VERSION = 19

    /**
     * 核心组件：判定「环境可用」的硬底线，缺任一即装不上/不就绪。
     * 在线下载的通用 Linux(如 Debian/Ubuntu/Kali 裸 rootfs)都带 bin/bash，能满足。
     */
    // 核心组件：解压后校验，缺一不落地(防半成品 rootfs 进容器报 /usr/bin/env not found)。
    // bin/bash=shell；usr/bin/env=coreutils(proot/chroot 进容器 exec 用它)；bin/sh=POSIX shell；etc/passwd=用户库。
    val CORE_REQUIRED = listOf("bin/bash", "usr/bin/env", "bin/sh", "etc/passwd")

    /**
     * 构建组件：编 APK 才需要(JDK21/Gradle/Android SDK)。
     * 缺失不阻塞安装——裸 Debian 等通用 Linux 也能装上当普通 Linux 用，
     * 但装完会列出来提示按需补装(插件套件或 apt)。
     */
    val BUILD_COMPONENTS = listOf(
        "usr/lib/jvm/java-21-openjdk/bin/java",
        "opt/gradle/bin/gradle",
        "opt/android-sdk/build-tools/34.0.0/aapt2",
    )

    /** 全部关键文件(核心 + 构建)，兼容旧引用 */
    val REQUIRED = CORE_REQUIRED + BUILD_COMPONENTS

    /** 构建组件存在性检测：兼容容器内建的绝对路径软链(如 java-21-openjdk -> /usr/lib/jvm/jdk-21.0.13+9)。
     *  App 进程(容器外)File.exists() 跟随绝对软链会解析到宿主机路径而误判缺失，故软链目标拼回 ROOTFS 再试。 */
    fun buildComponentExists(relPath: String): Boolean {
        // 逐级向下解析：软链可能在中间级(如 java-21-openjdk 是目录软链，bin/java 是其子路径)，
        // 只查最后一级会漏掉；绝对目标(容器内路径)拼回 ROOTFS 再判。
        var cur = File(ROOTFS)
        for (seg in relPath.split("/")) {
            if (seg.isEmpty()) continue
            cur = File(cur, seg)
            runCatching {
                if (java.nio.file.Files.isSymbolicLink(cur.toPath())) {
                    val t = java.nio.file.Files.readSymbolicLink(cur.toPath())
                    cur = if (t.isAbsolute) File(ROOTFS, t.toString().removePrefix("/"))
                           else cur.parentFile.resolve(t.toString()).normalize()
                }
            }
        }
        return cur.exists()
    }

    /** 单引号安全转义，避免模型给的参数变成命令注入 */
    fun sq(s: String): String = "'" + s.replace("'", "'\\''") + "'"

    fun nativeProot(nativeLibDir: String): File = File(nativeLibDir, "libproot.so")

    /** 检查 proot 三件套是否随 APK 就位 */
    fun prootReady(nativeLibDir: String): Boolean =
        nativeProot(nativeLibDir).isFile && File(nativeLibDir, "libloader.so").isFile

    /**
     * ⚠️ 仅在 rootfs 位于 App 进程可读路径时有效。
     *
     * 当 rootfs 放在 /data/local/tmp（shell_data_file）时，App 自身 stat 会被 SELinux 拒绝，
     * 结果恒为「全部缺失」——这类场景必须改用 `rt.shell(..., useRoot = false)` 在容器内自检
     * （见 EnvTool.status 的 STATUS_READY / STATUS_MISSING 协议）。
     */
    fun missingParts(): List<String> = REQUIRED.filterNot { File(ROOTFS, it).isFile }

    /** 同 [missingParts]：仅适用于 App 可读路径下的 rootfs。 */
    fun rootfsReady(): Boolean = missingParts().isEmpty()

    /**
     * 核心环境就绪：只看 bin/bash + 版本，不管构建组件(JDK/Gradle/SDK)。
     * 与 RootfsInstaller.verify() 的「已就绪」口径一致——构建组件由 setupBuildEnv 在线装，
     * 装之前本就缺失，不能用 rootfsReady()(含构建组件)当前置，否则鸡生蛋永远提示「请先装环境」。
     */
    fun coreReady(): Boolean {
        if (CORE_REQUIRED.any { !File(ROOTFS, it).isFile }) return false
        val version = File(ROOTFS, ".env-version").takeIf { it.canRead() }?.readText()?.trim()?.toIntOrNull()
        return version != null && version >= ENV_VERSION
    }

    /** 粗略占用体积（MB）；rootfs 在 /data/local/tmp 时会返回 0（原因同 [missingParts]）。 */
    fun rootfsSizeMb(): Long {
        val root = File(ROOTFS)
        if (!root.isDirectory) return 0
        var sum = 0L
        runCatching {
            root.walkTopDown().forEach { if (it.isFile) sum += it.length() }
        }
        return sum / (1024 * 1024)
    }

    /**
     * 把一条「容器内」命令包装成可在宿主机执行的命令。
     *
     * @param nativeLibDir APK 的 nativeLibraryDir（含 libproot.so）
     * @param guestCmd     容器内要执行的 bash 命令
     * @param extraEnv     容器内追加的环境变量
     */
    fun wrap(
        nativeLibDir: String,
        guestCmd: String,
        extraEnv: Map<String, String> = emptyMap(),
    ): String {
        val nd = nativeLibDir
        val env = buildMap {
            put("PATH", GUEST_PATH)
            put("JAVA_HOME", JAVA_HOME)
            // Adoptium JDK 的 java 依赖 libjli.so(在 $JAVA_HOME/lib)、libjvm.so(在 lib/server)，
            // chroot/proot 里动态链接器默认不认 → 必须显式给 LD_LIBRARY_PATH，否则 java -version
            // 报「$ORIGIN 解析异常」跑不起来（gradle/apksigner 同理）
            put("LD_LIBRARY_PATH", "$JAVA_HOME/lib:$JAVA_HOME/lib/server")
            put("HOME", "/root")
            put("ANDROID_HOME", "/opt/android-sdk")
            put("LANG", "en_US.UTF-8")
            putAll(extraEnv)
        }.entries.joinToString(" ") { "${it.key}=${it.value}" }

        // Eta 式真 chroot：busybox unshare -m --propagation private 建私有挂载命名空间，
        // 命名空间内 busybox chroot 成功(Android chroot 系统调用对普通 uid 放开，目标目录归自己所有)，
        // 比 proot -0 无 ptrace 开销、更快更稳。
        val chroot = buildString {
            append(sq(BUSYBOX)).append(" unshare -m --propagation private ")
            append(sq(BUSYBOX)).append(" chroot ").append(ROOTFS)
            append(" /usr/bin/env ").append(env).append(' ')
            append("/bin/bash -c ").append(sq(guestCmd))
        }
        // fallback：busybox 缺失 / rootfs 未就绪 / chroot 或 unshare 探活失败 → 回退 proot -0
        val proot = buildString {
            append("cd ").append(nd).append(" && ")
            append("LD_LIBRARY_PATH=").append(nd).append(' ')
            append("PROOT_LOADER=").append(nd).append("/libloader.so ")
            append("PROOT_TMP_DIR=").append(TMP_DIR).append(' ')
            // 本机 seccomp 会拦掉 proot 的加速路径，必须关掉
            append("PROOT_NO_SECCOMP=1 ")
            // -0 = 模拟 root(uid 0)：否则容器内是 App 的真实 uid，dpkg 装包会报
            // "requested operation requires superuser privilege"(apt update 能过、install 过不去)
            append("./libproot.so -0 -r ").append(ROOTFS)
            append(" -w /root ")
            append(" -b /dev -b /proc -b /sys ")
            append("/usr/bin/env ").append(env).append(' ')
            append("/bin/bash -c ").append(sq(guestCmd))
        }
        return buildString {
            append("mkdir -p ").append(TMP_DIR).append(" 2>/dev/null; ")
            // 探活=完整主路径跑 ':'(unshare+chroot+sh)，成功才走 chroot；否则 fallback proot -0
            append("if [ -x ").append(sq(BUSYBOX)).append(" ] && [ -d ").append(ROOTFS).append("/bin ] && ")
            append(sq(BUSYBOX)).append(" unshare -m --propagation private ")
            append(sq(BUSYBOX)).append(" chroot ").append(ROOTFS).append(" /bin/sh -c ':' 2>/dev/null; then ")
            append(chroot)
            append("; else ")
            append(proot)
            append("; fi")
        }
    }
}
