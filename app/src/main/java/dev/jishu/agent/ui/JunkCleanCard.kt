package dev.jishu.agent.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.jishu.agent.core.JunkItem
import dev.jishu.agent.core.classifyJunk
import dev.jishu.agent.core.humanSize
import dev.jishu.agent.core.junkScanDirs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 垃圾清理卡（总览页最底、设备卡下面）。
 *
 * 分类与保留期全部在 core.classifyJunk（纯函数，有单测）；这里只做 IO：
 * 扫描（列目录+算体积）→ 预览（按类别汇总，可展开明细）→ 两段式确认删除。
 *
 * 安全口径：
 *  - 扫描范围锁死在 junkScanDirs，rootfs/repos/凭据/技能永远不进候选；
 *  - 删除前必须先看预览再点确认，不做「一键静默清」；
 *  - 删除失败逐条计数不中断，结果如实报（删了几个、失败几个）。
 */
@Composable
fun JunkCleanCard(app: AppState) {
    val scope = rememberCoroutineScope()
    var items by remember { mutableStateOf<List<JunkItem>>(emptyList()) }
    var scanned by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var confirming by remember { mutableStateOf(false) }
    var showDetail by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }

    val total = items.sumOf { it.size }
    val byCat = items.groupBy { it.category }
        .mapValues { (_, list) -> list.sumOf { it.size } to list.size }

    fun scan() {
        if (busy) return
        busy = true
        msg = ""
        confirming = false
        scope.launch {
            items = withContext(Dispatchers.IO) { scanJunk(app.ctx.filesDir, app.ctx.cacheDir) }
            scanned = true
            busy = false
        }
    }

    fun clean() {
        if (busy || items.isEmpty()) return
        busy = true
        scope.launch {
            val (ok, fail, freed) = withContext(Dispatchers.IO) {
                var ok = 0; var fail = 0; var freed = 0L
                items.forEach { it ->
                    val f = File(it.path)
                    val size = it.size
                    if (runCatching { f.deleteRecursively() }.getOrDefault(false)) {
                        ok++; freed += size
                    } else fail++
                }
                Triple(ok, fail, freed)
            }
            msg = "已清理 $ok 项，释放 ${humanSize(freed)}" + if (fail > 0) "（$fail 项删除失败）" else ""
            items = emptyList()
            scanned = false
            confirming = false
            busy = false
        }
    }

    JCard {
        JCardTitle("垃圾清理") {
            TextButton(onClick = { scan() }, enabled = !busy) {
                Text(if (busy) "处理中…" else "扫描", color = AccentDeep, fontSize = 12.sp)
            }
        }
        when {
            !scanned && msg.isBlank() ->
                JHint("清理构建日志、代码备份、工具输出、过期检查点与历史截图；构建环境和项目仓库不碰", maxLines = 2)
            scanned && items.isEmpty() -> JHint("很干净，没有可清理的垃圾")
            scanned -> {
                byCat.forEach { (cat, pair) ->
                    val (size, count) = pair
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // 左侧类别名可长可短，右侧体积必须整段留在同一行：
                        // 左拿剩余并单行省略，右不换行（都设 weight 会两败，「N 项」被压成竖排）。
                        Text(
                            "$cat（$count 项）",
                            color = TextSub, fontSize = 12.sp,
                            maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Text(humanSize(size), color = TextMain, fontSize = 12.sp, maxLines = 1, softWrap = false)
                    }
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "合计 ${items.size} 项",
                        color = TextMain, fontSize = 13.sp,
                        fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Text(humanSize(total), color = AccentDeep, fontSize = 14.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold, maxLines = 1, softWrap = false)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = { showDetail = !showDetail }) {
                        Text(if (showDetail) "收起明细" else "查看明细", color = TextSub, fontSize = 11.5.sp)
                    }
                    TextButton(onClick = { if (confirming) clean() else confirming = true }, enabled = !busy) {
                        Text(if (confirming) "确认删除 ${items.size} 项" else "清理", color = Danger, fontSize = 11.5.sp)
                    }
                }
                if (confirming) JMonoHint("删除不可撤销。保留期内的新文件与构建环境/仓库/凭据不在清单里。", color = Warn)
                if (showDetail) {
                    items.sortedByDescending { it.size }.take(30).forEach { it ->
                        Text(
                            "${humanSize(it.size)}  ${it.path.substringAfter("/files/").substringAfter("/cache/")}",
                            color = TextDim, fontSize = 10.5.sp, maxLines = 1,
                        )
                    }
                    if (items.size > 30) JHint("仅显示最大的 30 项，共 ${items.size} 项")
                }
            }
        }
        if (msg.isNotBlank()) JMonoHint(msg, color = AccentDeep)
    }
}

/** 递归体积（目录合计）。IO 线程调用。 */
private fun sizeOf(f: File): Long =
    if (f.isFile) f.length()
    else f.walkTopDown().filter { it.isFile }.sumOf { it.length() }

/**
 * 按 junkScanDirs 扫描。"" 是 files 根（只列散文件，不递归进子目录）；
 * checkpoints 只把子目录当候选；cache 前缀的目录落在 cacheDir 下。
 */
private fun scanJunk(filesDir: File, cacheDir: File): List<JunkItem> {
    val now = System.currentTimeMillis()
    val out = ArrayList<JunkItem>()
    junkScanDirs.forEach { rel ->
        val dir = when {
            rel == "" -> filesDir
            rel.startsWith("cache/") -> File(cacheDir, rel.removePrefix("cache/"))
            else -> File(filesDir, rel)
        }
        if (!dir.isDirectory) return@forEach
        val children = dir.listFiles() ?: return@forEach
        children.forEach { f ->
            // 根目录只清散文件；checkpoints 只清子目录；其余目录只清散文件
            if (rel == "" && f.isDirectory) return@forEach
            if (rel == "checkpoints" && !f.isDirectory) return@forEach
            if (rel != "" && rel != "checkpoints" && f.isDirectory) return@forEach
            val cat = classifyJunk(rel, f.name, f.isDirectory, now - f.lastModified())
                ?: return@forEach
            out += JunkItem(f.absolutePath, sizeOf(f), cat)
        }
    }
    return out
}