package dev.jishu.agent.ui

/** 国内 apt 换源镜像(公开、稳定，写入 rootfs 的 /etc/apt/sources.list)。 */
data class AptMirror(
    val id: String,
    val name: String,
    val distro: EnvDistro,
    val baseUrl: String,
)

/** 预置国内 apt 镜像(Debian / Ubuntu / Kali × 清华/阿里/中科大/浙大/华为云/网易)。 */
val APT_MIRRORS = listOf(
    // —— Debian ——
    AptMirror("debian_tsinghua", "清华大学", EnvDistro.DEBIAN, "https://mirrors.tuna.tsinghua.edu.cn/debian/"),
    AptMirror("debian_aliyun", "阿里云", EnvDistro.DEBIAN, "https://mirrors.aliyun.com/debian/"),
    AptMirror("debian_ustc", "中科大", EnvDistro.DEBIAN, "https://mirrors.ustc.edu.cn/debian/"),
    AptMirror("debian_huawei", "华为云", EnvDistro.DEBIAN, "https://mirrors.huaweicloud.com/debian/"),
    AptMirror("debian_163", "网易", EnvDistro.DEBIAN, "http://mirrors.163.com/debian/"),
    // —— Ubuntu ——
    AptMirror("ubuntu_tsinghua", "清华大学", EnvDistro.UBUNTU, "https://mirrors.tuna.tsinghua.edu.cn/ubuntu/"),
    AptMirror("ubuntu_zju", "浙江大学", EnvDistro.UBUNTU, "https://mirrors.zju.edu.cn/ubuntu/"),
    AptMirror("ubuntu_ustc", "中科大", EnvDistro.UBUNTU, "https://mirrors.ustc.edu.cn/ubuntu/"),
    // —— Kali ——
    AptMirror("kali_tsinghua", "清华大学", EnvDistro.KALI, "https://mirrors.tuna.tsinghua.edu.cn/kali/"),
    AptMirror("kali_aliyun", "阿里云", EnvDistro.KALI, "https://mirrors.aliyun.com/kali/"),
    AptMirror("kali_ustc", "中科大", EnvDistro.KALI, "https://mirrors.ustc.edu.cn/kali/"),
)

/** 某发行版可用的镜像列表。 */
fun mirrorsFor(distro: EnvDistro): List<AptMirror> = APT_MIRRORS.filter { it.distro == distro }

/** 某发行版的默认镜像(第一个)。 */
fun defaultMirror(distro: EnvDistro): AptMirror? = APT_MIRRORS.firstOrNull { it.distro == distro }

/** 按 id 找镜像。 */
fun aptMirrorById(id: String): AptMirror? = APT_MIRRORS.firstOrNull { it.id == id }

/**
 * 生成 /etc/apt/sources.list 内容。
 * 镜像站的 <distro>/ 目录即多架构归档(含 arm64)，故 arm64 rootfs 直接用即可。
 */
fun aptSourcesContent(env: LinuxEnv, mirror: AptMirror): String {
    val suite = env.aptSuite
    val comp = env.aptComponent
    val base = mirror.baseUrl.trimEnd('/')
    return when (env.distro) {
        EnvDistro.UBUNTU ->
            "deb $base $suite $comp\n" +
                "deb $base $suite-updates $comp\n" +
                "deb $base $suite-backports $comp\n" +
                "deb $base $suite-security $comp\n"
        EnvDistro.KALI ->
            "deb $base $suite $comp\n"
        else -> // Debian
            "deb $base $suite $comp\n" +
                "deb $base $suite-updates $comp\n"
    }
}
