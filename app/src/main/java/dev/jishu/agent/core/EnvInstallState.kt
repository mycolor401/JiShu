package dev.jishu.agent.core

import android.content.Context
import java.util.concurrent.atomic.AtomicBoolean
import java.io.File

/**
 * 内置构建环境的安装状态（单飞）。
 *
 * 解压 1.2G 需要 1–4 分钟，远超一次工具调用的合理等待，所以安装一律走后台线程，
 * 工具与 UI 只读这里的状态。同一时刻只允许一个安装任务。
 */
object EnvInstallState {

    private val started = AtomicBoolean(false)

    @Volatile var running: Boolean = false
        private set

    @Volatile var percent: Int = 0
        private set

    @Volatile var detail: String = ""
        private set

    /** 上次安装的结论（成功/失败文本），未安装过为 null */
    @Volatile var lastResult: String? = null
        private set

    @Volatile var ok: Boolean = false
        private set

    @Volatile var finishedAt: Long = 0L
        private set

    /** 立即返回；已在安装中则直接返回 false。 */
    fun start(
        ctx: Context,
        version: Int = ProotEnv.ENV_VERSION,
        downloadUrl: String? = null,
        stripComponents: Int = 0,
        expectedSha256: String = "",
        /** 环境 id；给了就做 TOFU 记账（首次下载记下指纹，以后必须一致）。 */
        envId: String = "",
    ): Boolean {
        if (!started.compareAndSet(false, true)) return false
        running = true
        percent = 0
        detail = "准备中"
        ok = false
        lastResult = null
        Thread({
            val res = try {
                // 阶段一：按需在线下载环境包（仅当配了 URL 且本地无内置包时）。
                // 下载占总进度前 70%、解压占后 30%，让进度条反映两段真实耗时。
                val dlUrl = downloadUrl?.takeIf { it.isNotBlank() }
                var downloaded = false
                var failMsg: String? = null
                if (dlUrl != null) {
                    // 下载前清掉旧 rootfs.bin 残留(可能是旧发行版/旧版包)，避免落地 rename 撞旧包失败
                    val stale = File(ProotEnv.EXTERNAL_ROOTFS)
                    if (stale.exists()) stale.delete()
                    detail = "下载环境包"
                    percent = 0
                    /*
                     * 期望指纹：代码里硬编的（LinuxEnv.sha256）优先；
                     * 没硬编就用上次下载记下的（TOFU）。两者都没有 = 首次下载，不校验但记下指纹。
                     */
                    val prefs = Prefs(ctx)
                    val pinned = expectedSha256.ifBlank { prefs.envSha(envId) }
                    val dl = RootfsDownloader.download(
                        url = dlUrl,
                        dest = File(ProotEnv.EXTERNAL_ROOTFS),
                        expectedSha256 = pinned,
                        onProgress = { p, d -> percent = p * 70 / 100; detail = d },
                        onLog = { detail = it },
                    )
                    if (dl.ok) {
                        downloaded = true
                        // 首次（或新下载）记下指纹：下次下载必须一致，换包会被抓到
                        if (envId.isNotBlank() && dl.sha256.isNotBlank() && prefs.envSha(envId).isBlank()) {
                            prefs.setEnvSha(envId, dl.sha256)
                        }
                        detail = "下载完成，开始解压"
                    } else {
                        failMsg = dl.message
                    }
                }
                // 下载失败直接以失败结论结束，不进入解压；否则解压（downloaded 决定进度映射）
                if (failMsg != null) {
                    RootfsInstaller.Outcome(false, failMsg)
                } else {
                    RootfsInstaller.install(
                        ctx = ctx,
                        expectedVersion = version,
                        stripComponents = stripComponents,
                        onProgress = { p, d ->
                            percent = if (downloaded) 70 + p * 30 / 100 else p
                            detail = d
                        },
                        onLog = { detail = it },
                    )
                }
            } catch (e: Throwable) {
                RootfsInstaller.Outcome(false, "安装异常：${e.message ?: e.javaClass.simpleName}")
            }
            ok = res.ok
            lastResult = res.message
            detail = if (res.ok) "安装完成" else "安装失败"
            percent = if (res.ok) 100 else percent
            finishedAt = System.currentTimeMillis()
            running = false
            started.set(false)
        }, "rootfs-installer").start()
        return true
    }

    /** 取消正在进行的下载（解压阶段无法中断，取消只对下载生效）。 */
    fun cancel() {
        if (running) RootfsDownloader.cancel()
    }

    /** 构建工具就地搭建(setupBuildEnv)的结论同步：让设置页"上次安装结果"不再停留在 rootfs 安装时的旧提示。 */
    fun reportBuildEnv(msg: String, ok: Boolean) {
        lastResult = msg
        this.ok = ok
        finishedAt = System.currentTimeMillis()
    }

    fun reset() {
        if (!running) {
            percent = 0
            detail = ""
            lastResult = null
            ok = false
        }
    }
}
