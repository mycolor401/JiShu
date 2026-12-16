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
import androidx.compose.material3.LinearProgressIndicator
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

    /** 查最新发布。已经查到过最新版就直接复用，避免每次点按钮都发一次网络请求。 */
    fun check(localCode: Int, force: Boolean = false) {
        if (checking || downloading) return
        val cached = release
        if (!force && cached != null) {
            when {
                !Updater.isNewer(cached, localCode) -> {
                    message = "已是最新版本"
                    return
                }
                else -> { message = ""; return }
            }
        }
        checking = true
        message = "正在检查更新…"
        scope.launch {
            val r = runCatching { withContext(Dispatchers.IO) { Updater.fetchLatest() } }
            checking = false
            r.onSuccess { rel ->
                release = rel
                message = when {
                    rel.apk == null -> "最新发布里没有找到安装包"
                    Updater.isNewer(rel, localCode) -> ""
                    else -> "已是最新版本"
                }
                // 查到有新版就直接把合并弹窗弹出来，不用用户再点一次按钮
                if (rel.apk != null && Updater.isNewer(rel, localCode)) wantDialog = true
            }.onFailure {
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

    fun cancel() {
        cancelled.set(true)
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
                if (UpdateCenter.hasNewer(code)) dialog = true
                else UpdateCenter.check(code)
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
                    Text("发现新版本", color = TextMain, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                    Text(
                        "  ${rel.versionLabel}",
                        color = AccentDeep, fontSize = 13.sp, fontWeight = FontWeight.Bold,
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
                            modifier = Modifier.fillMaxWidth().height(4.dp),
                            color = Accent,
                            trackColor = Track,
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
