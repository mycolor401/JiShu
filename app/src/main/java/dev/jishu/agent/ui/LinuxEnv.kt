package dev.jishu.agent.ui

/** 机枢可选 Linux 环境的发行版类型(决定用 yum 还是 apt、以及 apt 换源的 suite)。 */
enum class EnvDistro(val label: String, val pkgMgr: String) {
    EULEROS("EulerOS", "yum"),
    DEBIAN("Debian", "apt"),
    UBUNTU("Ubuntu", "apt"),
    KALI("Kali", "apt"),
}

/** 机枢可选的 Linux 环境(在线下载后统一解压到机枢目录 /data/jishu/rootfs)。 */
data class LinuxEnv(
    val id: String,
    val name: String,
    val desc: String,
    val sizeMb: Int,
    /** rootfs 下载地址；空=待配置(本地预装或用户在设置页填)。 */
    val url: String = "",
    /** 默认推荐(功能最全，装完直接编 APK)。 */
    val recommended: Boolean = false,
    /** 发行版类型。 */
    val distro: EnvDistro = EnvDistro.EULEROS,
    /** apt 源 suite(bookworm/noble/jammy/kali-rolling)；EulerOS 为空。 */
    val aptSuite: String = "",
    /** apt 源 component。 */
    val aptComponent: String = "main",
    /** 是否支持 apt 一键换源。 */
    val hasApt: Boolean = false,
    /** 解压时去掉的前导路径层数(proot-dist 预构建包带一层前缀目录，需 strip=1)。 */
    val stripComponents: Int = 0,
    /**
     * 该环境包的期望 sha256（小写十六进制）。空 = 不做内容校验（只校大小）。
     *
     * 为什么默认留空而不是随便填一串：这些 URL 指向的 rootfs 会随上游发新版本变化，
     * 硬编一个值会在上游更新当天让所有老用户下载失败。填值的时机是「自己镜像/自建源」
     * 或者我们发一个锁定版本的包——那时必须填，否则等于没有完整性保护。
     */
    val sha256: String = "",
    /** 档位分组：基础系统 / 构建 / 安全。 */
    val tier: String = "基础系统",
)

/**
 * 预置可选 Linux 环境。
 * - build_full：机枢核心，EulerOS 736M 本地预装(含 JDK21/Gradle/Android SDK/Maven)，能直接编 APK。
 * - ubuntu/debian/kali：公开 rootfs 下载 + 国内 apt 一键换源 + 工具 apt 按需装，全部公开源，可分发给别人。
 */
val LINUX_ENVS = listOf(
    LinuxEnv(
        id = "build_full",
        name = "完整构建环境（离线包）",
        desc = "JDK21 + Gradle 8.14.9 + Android SDK + Maven 全离线包（需本地 rootfs.bin），装完即可编译 APK；在线档位装基础系统后再装基础工具效果相同。",
        sizeMb = 736,
        distro = EnvDistro.EULEROS,
        tier = "Android 构建",
    ),
    LinuxEnv(
        id = "ubuntu_2404",
        name = "Ubuntu 24.04 LTS",
        desc = "Ubuntu 官方 base rootfs(arm64)，apt 装工具，国内镜像加速。",
        sizeMb = 30,
        url = "https://cdimage.ubuntu.com/ubuntu-base/releases/24.04/release/ubuntu-base-24.04.3-base-arm64.tar.gz",
        distro = EnvDistro.UBUNTU,
        aptSuite = "noble",
        aptComponent = "main restricted universe multiverse",
        hasApt = true,
    ),
    LinuxEnv(
        id = "ubuntu_2204",
        name = "Ubuntu 22.04 LTS",
        desc = "Ubuntu 22.04 base rootfs(arm64)，apt 装工具。",
        sizeMb = 28,
        url = "https://cdimage.ubuntu.com/ubuntu-base/releases/22.04/release/ubuntu-base-22.04.5-base-arm64.tar.gz",
        distro = EnvDistro.UBUNTU,
        aptSuite = "jammy",
        aptComponent = "main restricted universe multiverse",
        hasApt = true,
    ),
    LinuxEnv(
        id = "debian_13",
        name = "Debian 13 (trixie)",
        desc = "Debian 13 trixie arm64(proot-dist 预构建包，开箱含 apt/dpkg/bash)，apt 装工具，国内镜像加速。",
        sizeMb = 130,
        url = "https://github.com/termux/proot-distro/releases/download/v4.29.0/debian-trixie-aarch64-pd-v4.29.0.tar.xz",
        distro = EnvDistro.DEBIAN,
        aptSuite = "trixie",
        aptComponent = "main contrib non-free non-free-firmware",
        hasApt = true,
        recommended = true,
        stripComponents = 1,
    ),
    LinuxEnv(
        id = "kali_2026",
        name = "Kali Linux 2026.3",
        desc = "Kali 官方 cloud rootfs(arm64)，安全审计 / 渗透测试工具全家桶。",
        tier = "安全审计",
        sizeMb = 217,
        url = "https://kali.download/cloud-images/current/kali-linux-2026.3-cloud-genericcloud-arm64.tar.xz",
        distro = EnvDistro.KALI,
        aptSuite = "kali-rolling",
        aptComponent = "main contrib non-free non-free-firmware",
        hasApt = true,
    ),
)

/** 默认推荐的环境(功能最全)。 */
val DEFAULT_LINUX_ENV: LinuxEnv = LINUX_ENVS.firstOrNull { it.recommended } ?: LINUX_ENVS.first()

/** 按 id 找环境。 */
fun linuxEnvById(id: String): LinuxEnv = LINUX_ENVS.firstOrNull { it.id == id } ?: DEFAULT_LINUX_ENV
