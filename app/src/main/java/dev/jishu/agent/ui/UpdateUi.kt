package dev.jishu.agent.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import io.github.suqi8.coui.kmp.basic.LinearProgressIndicator
import io.github.suqi8.coui.kmp.basic.ProgressIndicatorDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.jishu.agent.core.RemoteRelease
import dev.jishu.agent.core.ReleaseNote
import dev.jishu.agent.core.Updater
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 在线更新的全局状态。
 *
 * 为什么不放在 Composable 的 remember 里：下载要能「后台下载」——用户切到别的
 * 标签页（或离开设置页）时，设置页整个离开组合，`rememberCoroutineScope` 会被取消，
 * 下载就静默中止、进度也一起丢掉。挂在进程级单例里，切页回来进度还在、
 * 下载继续，弹窗里的「后台下载」才是真话。
 */
internal object UpdateCenter {

    var checking by mutableStateOf(false)
    var release by mutableStateOf<RemoteRelease?>(null)
    var message by mutableStateOf("")
    var downloading by mutableStateOf(false)
    var percent by mutableStateOf(0)
    var detail by mutableStateOf("")
    var failText by mutableStateOf("")
    /** 下载完成后的本地文件路径；null = 还没下好 */
    var savedPath by mutableStateOf<String?>(null)
    /** 刚查到有新版本、还没把弹窗弹出来（界面读取后立刻清零） */
    var wantDialog by mutableStateOf(false)

    private val cancelled = AtomicBoolean(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    fun savedFile(): File? = savedPath?.let { File(it) }

    /** 有没有比本机更新的版本可装。 */
    fun hasNewer(localCode: Int): Boolean {
        val r = release ?: return false
        return Updater.isNewer(r, localCode)
    }

    /**
     * 上次成功拿到发布信息的时间戳（毫秒）。
     *
     * 配套 [Updater.shouldRefetch]：旧实现把 `release` 永久缓存，命中缓存时连网络请求都不发。
     * 装完 1406 点过一次之后，缓存里就钉死「最新 = 1406」；1407 发出来再点按钮
     * 直接 return「已是最新版本」——而且那句文案上一次就写过、值没变，Compose 不重组，
     * 屏幕上连一个字都不动，「点了啥都没发生」就是这么来的。
     */
    private var fetchedAt = 0L

    /** 查最新发布。缓存只在有效期内复用；用户手动点（force）一律重新拉。 */
    fun check(localCode: Int, force: Boolean = false) {
        if (checking || downloading) return
        val cached = release
        val age = if (fetchedAt > 0L) System.currentTimeMillis() - fetchedAt else -1L
        if (!Updater.shouldRefetch(cached != null, age, force)) {
            when {
                !Updater.isNewer(cached!!, localCode) -> {
                    message = "已是最新版本"
                    return
                }
                else -> { message = ""; return }
            }
        }
        checking = true
        // 每次点都先把文案清掉：上一次检查留下的「已是最新版本」如果原样再写一遍，
        // 状态值没变化，界面不会重组，用户看着就像按钮没反应。
        message = ""
        scope.launch {
            // 让「检查中…」至少显示一帧：本地网络快时整次检查 100ms 内结束，
            // 按钮从「在线更新」直接跳结果，用户根本看不到它在动。
            val t0 = System.currentTimeMillis()
            val r = runCatching { withContext(Dispatchers.IO) { Updater.fetchLatest() } }
            val spent = System.currentTimeMillis() - t0
            if (spent < 300) delay(300 - spent)
            checking = false
            r.onSuccess { rel ->
                release = rel
                fetchedAt = System.currentTimeMillis()
                message = when {
                    rel.apk == null -> "最新发布里没有找到安装包"
                    Updater.isNewer(rel, localCode) -> ""
                    else -> "已是最新版本"
                }
                // 查到有新版就直接把合并弹窗弹出来，不用用户再点一次按钮
                if (rel.apk != null && Updater.isNewer(rel, localCode)) wantDialog = true
            }.onFailure {
                // 失败时清掉时间戳：网络恢复后再点必须重新请求，不能被旧缓存挡住
                fetchedAt = 0L
                message = "检查失败：${it.message ?: it.javaClass.simpleName}"
            }
        }
    }

    fun startDownload() {
        val apk = release?.apk ?: return
        if (downloading) return
        downloading = true
        percent = 0
        detail = "正在测速选最快的地址…"
        failText = ""
        savedPath = null
        cancelled.set(false)
        scope.launch {
            val dir = File("/sdcard/Download/JiShu")
            val dest = File(dir, apk.name)
            val out = withContext(Dispatchers.IO) {
                Updater.downloadApk(
                    asset = apk,
                    dest = dest,
                    cancelled = cancelled,
                    onProgress = { p, d ->
                        // 回调在 IO 线程，状态写回主线程
                        scope.launch {
                            percent = p
                            detail = d
                        }
                    },
                )
            }
            downloading = false
            if (out.ok) {
                detail = out.message
                savedPath = dest.absolutePath
            } else {
                failText = out.message
                detail = ""
            }
        }
    }

    /**
     * 取消下载。
     *
     * 两步都要做：置标记让下载循环在下一块数据前收手；再掐掉当前 OkHttp 连接，
     * 否则线程正卡在 read 上（readTimeout 60 秒），点了按钮要等一分钟才有反应。
     */
    fun cancel() {
        cancelled.set(true)
        Updater.abortDownload()
    }

    /** 清掉「已下载」标记（用户删了文件、或装完后）。 */
    fun clearSaved() {
        savedPath = null
        failText = ""
        detail = ""
    }
}

/**
 * 「关于」页里的在线更新入口。
 *
 * 把两件事合成一个入口：
 *   1. 检查 GitHub 最新发布（比对 versionCode，单调自增）；
 *   2. 有新版本时弹出的**同一个弹窗**里既放这一版的变更说明（公告），
 *      也放下载与安装按钮 —— 不再出现「先弹公告、再点另一个按钮才知道能不能升」。
 *
 * 下载走 [Updater.downloadApk]（自动挑最快镜像 + sha256 校验），
 * 装包复用文件页那套 FileProvider + ACTION_VIEW，权限不足时先去打开「安装未知应用」。
 */
@Composable
internal fun UpdateControl(
    localCode: Long,
    verName: String,
    onShowChangelog: () -> Unit,
) {
    val ctx = LocalContext.current
    var dialog by remember { mutableStateOf(false) }

    val code = localCode.toInt()
    val checking = UpdateCenter.checking
    val downloading = UpdateCenter.downloading
    val percent = UpdateCenter.percent
    val message = UpdateCenter.message
    // 检查结果里「有新版本」会置 wantDialog：读到就弹窗并立刻清零，
    // 避免下次进设置页又被弹一遍。用 LaunchedEffect 而不是直接在组合里写状态：
    // 组合期写回自己读的状态会引起一次多余的重组。
    LaunchedEffect(UpdateCenter.wantDialog) {
        if (UpdateCenter.wantDialog) {
            dialog = true
            UpdateCenter.wantDialog = false
        }
    }

    Row(
        Modifier.fillMaxWidth().padding(top = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        JButton(
            text = when {
                checking -> "检查中…"
                downloading -> "下载中 $percent%"
                else -> if (UpdateCenter.hasNewer(code)) "发现新版本" else "在线更新"
            },
            small = true,
            kind = JBtn.Primary,
            enabled = !checking && !downloading,
            onClick = {
                // 用户手动点：有已知新版本就直接开弹窗；否则一律 force 重新拉一次。
                // 不传 force 的话会命中旧缓存（见 UpdateCenter.check 的注释）——
                // 装完 1406 点过一次之后，1407 发出来再点按钮就只会返回「已是最新版本」，
                // 连请求都不发，看着像「点了啥都没发生」。
                if (UpdateCenter.hasNewer(code)) dialog = true
                else UpdateCenter.check(code, force = true)
            },
        )
        Spacer(Modifier.width(8.dp))
        TextButton(onClick = onShowChangelog) {
            Text("更新公告", color = TextSub, fontSize = 12.sp)
        }
    }
    if (message.isNotBlank()) {
        JHint(message, maxLines = 2)
    }

    val rel = UpdateCenter.release
    if (dialog && rel != null) {
        UpdateDialog(
            rel = rel,
            localCode = localCode,
            verName = verName,
            onDismiss = { dialog = false },
            onInstall = { f -> installDownloaded(ctx, f) },
        )
    }
}

@Composable
private fun UpdateDialog(
    rel: RemoteRelease,
    localCode: Long,
    verName: String,
    onDismiss: () -> Unit,
    onInstall: (File) -> Unit,
) {
    val downloading = UpdateCenter.downloading
    val percent = UpdateCenter.percent
    val detail = UpdateCenter.detail
    val failText = UpdateCenter.failText
    val saved = UpdateCenter.savedFile()
    val apk = rel.apk

    AlertDialog(
        onDismissRequest = { if (!downloading) onDismiss() },
        containerColor = Card,
        shape = androidx.compose.foundation.shape.RoundedCornerShape(24.dp),
        title = {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("发现新版本", color = TextMain, fontSize = 18.sp, fontWeight = FontWeight.Normal)
                    // 版本号来自 git tag，可能很长：占剩余宽并单行省略，别把标题挤成竖排。
                    Text(
                        "  ${rel.versionLabel}",
                        color = AccentDeep, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
                Text(
                    // 公告与更新合并：这句就是那一版的「主线一句话」
                    if (rel.title.isNotBlank()) rel.title else "新版发布说明",
                    color = TextSub, fontSize = 12.sp, lineHeight = 17.sp,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        },
        text = {
            Column(Modifier.fillMaxWidth()) {
                // 新版的变更说明：和启动后的更新公告共用同一份分组渲染
                val groups = rel.notes.ifEmpty {
                    listOf(ReleaseNote.Group("更新内容", listOf("完整改动见发布页 ${rel.tag}")))
                }
                ChangelogGroups(
                    groups = groups,
                    maxHeight = 260.dp,
                    footer = buildString {
                        append("本机 v$verName")
                        if (localCode > 0) append("($localCode)")
                        append(" → 新版 ${rel.versionLabel}")
                        if (apk != null && apk.size > 0) append(" · 安装包 ${rel.sizeText}")
                    },
                )
                if (downloading || saved != null || failText.isNotBlank()) {
                    Spacer(Modifier.height(10.dp))
                    if (downloading) {
                        LinearProgressIndicator(
                            progress = percent / 100f,
                            modifier = Modifier.fillMaxWidth(),
                            height = 4.dp,
                            colors = ProgressIndicatorDefaults.progressIndicatorColors(
                                foregroundColor = Accent,
                                backgroundColor = Track,
                            ),
                        )
                    }
                    val line = when {
                        downloading -> detail.ifBlank { "下载中…" }
                        saved != null -> "已保存：${saved.name}"
                        failText == "已取消" -> "已取消下载，可重新点「下载并安装」"
                        else -> "下载失败：$failText"
                    }
                    Text(
                        line,
                        color = when {
                            saved != null -> AccentDeep
                            failText.isNotBlank() && !downloading -> Danger
                            else -> TextSub
                        },
                        fontSize = 11.5.sp,
                        lineHeight = 16.sp,
                        modifier = Modifier.padding(top = 5.dp),
                    )
                }
            }
        },
        confirmButton = {
            when {
                downloading -> TextButton(onClick = { UpdateCenter.cancel() }) {
                    Text("取消下载", color = Danger, fontSize = 13.sp)
                }
                saved != null -> TextButton(onClick = { onInstall(saved) }) {
                    Text("安装", color = AccentDeep, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
                else -> TextButton(onClick = { UpdateCenter.startDownload() }) {
                    Text("下载并安装", color = AccentDeep, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(if (downloading) "后台下载" else "稍后", color = TextSub, fontSize = 13.sp)
            }
        },
    )
}

/**
 * 装下载好的 APK。
 *
 * 「安装未知应用」这一项在 Android 8+ 必须由用户逐应用授权，没开时 startActivity
 * 会静默什么都不发生 —— 所以先查 canRequestPackageInstalls，没开就跳去授权页。
 */
private fun installDownloaded(ctx: Context, apk: File) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        val pm = ctx.packageManager
        if (!pm.canRequestPackageInstalls()) {
            Toast.makeText(ctx, "请先在系统页里允许机枢「安装未知应用」，返回后再点安装", Toast.LENGTH_LONG).show()
            runCatching {
                ctx.startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + ctx.packageName),
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
            return
        }
    }
    runCatching { installApkFile(ctx, apk) }
        .onFailure { Toast.makeText(ctx, "无法调起安装：${it.message}", Toast.LENGTH_SHORT).show() }
}
