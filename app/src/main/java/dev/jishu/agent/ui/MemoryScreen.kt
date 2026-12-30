package dev.jishu.agent.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.jishu.agent.core.MemoryRecall
import dev.jishu.agent.core.MemoryStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 记忆宫殿管理弹窗：长期记忆的查看 / 搜索 / 编辑 / 删除 / 导出。
 *
 * 为什么是弹窗而不是独立页：记忆是低频管理动作（看一眼、删一条、导个份），
 * 不值得占一个底部 tab；入口在能力页「技能与记忆」卡里，与技能管理同一层级。
 *
 * 数据口径：直接读 MemoryStore（文件型存储，几十条量级），每次变更 bumpMemoryVersion
 * 让 LaunchedEffect 重读——不做增量同步，文件就是唯一事实源。
 */
@Composable
fun MemoryManagerDialog(app: AppState, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    var entries by remember { mutableStateOf<List<MemoryStore.Entry>>(emptyList()) }
    var loaded by remember { mutableStateOf(false) }
    var search by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf<MemoryStore.Entry?>(null) }
    var msg by remember { mutableStateOf("") }
    var msgErr by remember { mutableStateOf(false) }

    // memoryVersion 变化（本页改完 / 别处自动沉淀）都重读
    LaunchedEffect(app.memoryVersion) {
        entries = withContext(Dispatchers.IO) { runCatching { app.memory.all() }.getOrDefault(emptyList()) }
        loaded = true
    }

    val fmt = remember { SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()) }
    val shown = remember(entries, search) {
        val q = search.trim()
        if (q.isEmpty()) {
            // distinctBy 兜底：导入的旧文件可能残留同 key 重复条，LazyColumn 的 key 撞了会直接崩
            entries.sortedByDescending { it.ts }.distinctBy { it.key }
        } else {
            // 与 memory 工具同一套召回排序：支持中文 2-gram 分词、相关度排序、同 key 去重
            MemoryRecall.recallEntries(q, entries, limit = entries.size.coerceAtLeast(1))
        }
    }

    // 导出：SAF 让用户自己选落点（Download / 云盘 / 其它 App），不申请存储权限
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val arr = JSONArray()
                    entries.forEach { e ->
                        arr.put(JSONObject().apply {
                            put("key", e.key); put("value", e.value); put("kind", e.kind)
                            put("ts", e.ts); put("source", e.source); put("sid", e.sid)
                        })
                    }
                    ctx.contentResolver.openOutputStream(uri)?.use { it.write(arr.toString(2).toByteArray()) }
                        ?: error("打不开导出文件")
                }
            }
            msgErr = res.isFailure
            msg = res.fold({ "已导出 ${entries.size} 条记忆" }, { "导出失败：${it.message ?: it.javaClass.simpleName}" })
        }
    }

    JAlertDialog(
        onDismissRequest = onClose,
        containerColor = Card,
        shape = RoundedCornerShape(24.dp),
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "记忆宫殿",
                    color = TextMain, fontSize = 20.sp, fontWeight = FontWeight.Normal,
                    modifier = Modifier.weight(1f),
                )
                JChip("${entries.size} 条", TextSub, CardAlt)
            }
        },
        text = {
            Column(Modifier.fillMaxWidth()) {
                JField("搜索", search, { search = it }, placeholder = "按名字 / 内容 / 类别过滤")
                Spacer(Modifier.height(8.dp))
                when {
                    !loaded -> JHint("读取中…")
                    entries.isEmpty() -> JHint("还没有长期记忆。对话里让我「记住…」，或开启自动沉淀。", maxLines = 2)
                    shown.isEmpty() -> JHint("没有匹配「$search」的记忆")
                    else -> LazyColumn(
                        Modifier.fillMaxWidth().heightIn(max = 380.dp),
                        verticalArrangement = Arrangement.spacedBy(0.dp),
                    ) {
                        items(shown, key = { it.key }) { e ->
                            MemoryRow(
                                entry = e,
                                timeText = fmt.format(Date(e.ts)),
                                onClick = { editing = e },
                            )
                        }
                    }
                }
                if (msg.isNotBlank()) {
                    JMonoHint(msg, color = if (msgErr) Danger else AccentDeep, modifier = Modifier.padding(top = 6.dp))
                }
            }
        },
        confirmButton = {
            JDialogTextButton(
                onClick = { exportLauncher.launch("jishu-memory-${SimpleDateFormat("yyyyMMdd", Locale.getDefault()).format(Date())}.json") },
                enabled = entries.isNotEmpty(),
            ) { Text("导出", color = if (entries.isNotEmpty()) AccentDeep else TextDim, fontSize = 13.sp) }
        },
        dismissButton = {
            JDialogTextButton(onClick = onClose) { Text("关闭", color = TextSub, fontSize = 13.sp) }
        },
    )

    editing?.let { origin ->
        MemoryEditDialog(
            entry = origin,
            onClose = { editing = null },
            onSave = { key, value, kind ->
                scope.launch {
                    val ok = withContext(Dispatchers.IO) {
                        runCatching {
                            // 改名 = 先存新再删旧：反过来若 save 失败，旧条目已被删，事实就丢了
                            // save 现在返回 Entry?：写盘失败会返回 null，不能再当「已保存」
                            val saved = app.memory.save(key, value, kind, source = origin.source, sid = origin.sid)
                            if (saved == null) return@runCatching false
                            if (key != origin.key) app.memory.delete(origin.key)
                            true
                        }.getOrDefault(false)
                    }
                    msgErr = !ok
                    msg = if (ok) "已保存「$key」" else "保存失败"
                    if (ok) { editing = null; app.bumpMemoryVersion() }
                }
            },
            onDelete = {
                scope.launch {
                    val ok = withContext(Dispatchers.IO) { runCatching { app.memory.delete(origin.key) }.getOrDefault(false) }
                    msgErr = !ok
                    msg = if (ok) "已删除「${origin.key}」" else "删除失败"
                    editing = null
                    if (ok) app.bumpMemoryVersion()
                }
            },
        )
    }
}

/** 单条记忆行：名字 + 类别/来源徽标 + 内容首行 + 时间。整行可点进编辑。 */
@Composable
private fun MemoryRow(entry: MemoryStore.Entry, timeText: String, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().clickable { onClick() }.padding(vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        entry.key,
                        color = TextMain,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Spacer(Modifier.width(6.dp))
                    JChip(kindLabel(entry.kind), AccentDeep, AccentSoft)
                    if (entry.source == "auto") {
                        Spacer(Modifier.width(4.dp))
                        JChip("自动", Warn, WarnSoft)
                    }
                }
                val first = entry.value.lineSequence().firstOrNull()?.trim().orEmpty()
                if (first.isNotBlank()) {
                    Text(
                        first,
                        color = TextDim,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
                Text(
                    timeText,
                    color = TextDim,
                    fontSize = 11.sp,
                    maxLines = 1,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        JDivider(Modifier.padding(horizontal = 2.dp))
    }
}

private fun kindLabel(kind: String): String = when (kind) {
    "preference" -> "偏好"
    "fact" -> "事实"
    "project" -> "项目"
    else -> "其它"
}

/** 编辑弹窗：名字 / 类别 / 内容 + 删除（两段式确认，与技能删除同一交互）。 */
@Composable
private fun MemoryEditDialog(
    entry: MemoryStore.Entry,
    onClose: () -> Unit,
    onSave: (key: String, value: String, kind: String) -> Unit,
    onDelete: () -> Unit,
) {
    var key by remember { mutableStateOf(entry.key) }
    var value by remember { mutableStateOf(entry.value) }
    var kind by remember { mutableStateOf(entry.kind) }
    var confirming by remember { mutableStateOf(false) }

    // 与 MemoryTool.save 同一套限制，两个入口写出来的数据口径一致
    val ready = key.trim().length in 2..60 && value.trim().length in 4..600

    JAlertDialog(
        onDismissRequest = onClose,
        containerColor = Card,
        shape = RoundedCornerShape(24.dp),
        title = { Text("编辑记忆", color = TextMain, fontSize = 18.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.fillMaxWidth()) {
                JField("记忆名", key, { key = it }, placeholder = "短而有辨识度，2~60 字")
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("preference", "fact", "project", "other").forEach { k ->
                        JChip(
                            kindLabel(k),
                            if (kind == k) TextMain else TextSub,
                            if (kind == k) Line else CardAlt,
                            onClick = { kind = k },
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                JField(
                    "内容", value, { value = it },
                    singleLine = false, maxLines = 8,
                    modifier = Modifier.heightIn(min = 120.dp),
                )
                if (entry.source == "auto") {
                    JMonoHint(
                        "这条是自动沉淀的（来自会话 #${entry.sid}）。改错了我下次会按新内容来。",
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
                if (confirming) {
                    JMonoHint("删掉后我就忘了这条事实。不可撤销。", color = Danger, modifier = Modifier.padding(top = 6.dp))
                }
            }
        },
        confirmButton = {
            JDialogTextButton(onClick = { onSave(key.trim(), value.trim(), kind) }, enabled = ready) {
                Text("保存", color = if (ready) AccentDeep else TextDim, fontSize = 13.sp)
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                JDialogTextButton(onClick = { if (confirming) onDelete() else confirming = true }, modifier = Modifier.weight(1f)) {
                    Text(if (confirming) "确认删除" else "删除", color = Danger, fontSize = 13.sp, maxLines = 1)
                }
                JDialogTextButton(onClick = onClose, modifier = Modifier.weight(1f)) { Text("取消", color = TextSub, fontSize = 13.sp, maxLines = 1) }
            }
        },
    )
}