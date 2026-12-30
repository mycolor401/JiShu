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
import androidx.compose.material3.Text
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
 * 记忆宫殿管理页（批 4，原 MemoryManagerDialog 整页化）：长期记忆的查看 / 搜索 /
 * 编辑 / 删除 / 导出。入口两处：工具页「技能与记忆」与对话页顶栏菜单，
 * 都经 Editor(kind=memory) 压栈，返回逐级弹栈。
 *
 * 单条编辑不再套一层弹窗：同页切换成表单（页底 删除/取消/保存 等宽，
 * 有改动返回先确认），删完/存完切回列表。删除仍是两段式确认。
 *
 * 数据口径：直接读 MemoryStore（文件型存储，几十条量级），每次变更 bumpMemoryVersion
 * 让 LaunchedEffect 重读——不做增量同步，文件就是唯一事实源。
 */
@Composable
internal fun MemoryManagerPage(app: AppState, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    var entries by remember { mutableStateOf<List<MemoryStore.Entry>>(emptyList()) }
    var loaded by remember { mutableStateOf(false) }
    var search by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf<MemoryStore.Entry?>(null) }
    var msg by remember { mutableStateOf("") }
    var msgErr by remember { mutableStateOf(false) }
    // 编辑表单草稿（上提到页面层：dirty 要喂给骨架的返回确认）
    var editKey by remember { mutableStateOf("") }
    var editValue by remember { mutableStateOf("") }
    var editKind by remember { mutableStateOf("other") }
    var confirmingDelete by remember { mutableStateOf(false) }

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

    val origin = editing
    // 与 MemoryTool.save 同一套限制，两个入口写出来的数据口径一致
    val editReady = editKey.trim().length in 2..60 && editValue.trim().length in 4..600
    val editDirty = origin != null &&
        (editKey != origin.key || editValue != origin.value || editKind != origin.kind)

    EditorPageScaffold(
        app = app,
        title = if (origin == null) "记忆宫殿" else "编辑记忆",
        subtitle = if (origin == null) "${entries.size} 条" else origin.key,
        dirty = editDirty,
        // 编辑态返回 = 切回列表（dirty 时骨架已先弹放弃确认）；列表态返回 = 弹栈
        onBack = { if (editing != null) editing = null else onBack() },
        bottomBar = { requestBack ->
            if (origin == null) {
                JButton("关闭", modifier = Modifier.weight(1f), kind = JBtn.Ghost, small = true) { onBack() }
                JButton(
                    "导出", modifier = Modifier.weight(1f), small = true,
                    enabled = entries.isNotEmpty(),
                ) {
                    exportLauncher.launch(
                        "jishu-memory-${SimpleDateFormat("yyyyMMdd", Locale.getDefault()).format(Date())}.json"
                    )
                }
            } else {
                JButton(
                    if (confirmingDelete) "确认删除" else "删除",
                    modifier = Modifier.weight(1f), kind = JBtn.Danger, small = true,
                ) {
                    if (!confirmingDelete) {
                        confirmingDelete = true
                    } else {
                        scope.launch {
                            val ok = withContext(Dispatchers.IO) {
                                runCatching { app.memory.delete(origin.key) }.getOrDefault(false)
                            }
                            msgErr = !ok
                            msg = if (ok) "已删除「${origin.key}」" else "删除失败"
                            editing = null
                            if (ok) app.bumpMemoryVersion()
                        }
                    }
                }
                JButton("取消", modifier = Modifier.weight(1f), kind = JBtn.Ghost, small = true) { requestBack() }
                JButton("保存", modifier = Modifier.weight(1f), small = true, enabled = editReady) {
                    val key = editKey.trim()
                    val value = editValue.trim()
                    val kind = editKind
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
                }
            }
        },
    ) {
        if (origin == null) {
            Column(Modifier.fillMaxWidth()) {
                JField("搜索", search, { search = it }, placeholder = "按名字 / 内容 / 类别过滤")
                Spacer(Modifier.height(8.dp))
                when {
                    !loaded -> JHint("读取中…")
                    entries.isEmpty() -> JHint("还没有长期记忆。对话里让我「记住…」，或开启自动沉淀。", maxLines = 2)
                    shown.isEmpty() -> JHint("没有匹配「$search」的记忆")
                    else -> LazyColumn(
                        Modifier.fillMaxWidth().heightIn(max = 560.dp),
                        verticalArrangement = Arrangement.spacedBy(0.dp),
                    ) {
                        items(shown, key = { it.key }) { e ->
                            MemoryRow(
                                entry = e,
                                timeText = fmt.format(Date(e.ts)),
                                onClick = {
                                    editing = e
                                    editKey = e.key
                                    editValue = e.value
                                    editKind = e.kind
                                    confirmingDelete = false
                                },
                            )
                        }
                    }
                }
                if (msg.isNotBlank()) {
                    JMonoHint(msg, color = if (msgErr) Danger else AccentDeep, modifier = Modifier.padding(top = 6.dp))
                }
            }
        } else {
            Column(Modifier.fillMaxWidth()) {
                JField("记忆名", editKey, { editKey = it }, placeholder = "短而有辨识度，2~60 字")
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("preference", "fact", "project", "other").forEach { k ->
                        JChip(
                            kindLabel(k),
                            if (editKind == k) TextMain else TextSub,
                            if (editKind == k) Line else CardAlt,
                            onClick = { editKind = k },
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                JField(
                    "内容", editValue, { editValue = it },
                    singleLine = false, maxLines = 8,
                    modifier = Modifier.heightIn(min = 120.dp),
                    editor = true,
                )
                if (origin.source == "auto") {
                    JMonoHint(
                        "这条是自动沉淀的（来自会话 #${origin.sid}）。改错了我下次会按新内容来。",
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
                if (confirmingDelete) {
                    JMonoHint("删掉后我就忘了这条事实。不可撤销。", color = Danger, modifier = Modifier.padding(top = 6.dp))
                }
            }
        }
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
                    JStatusChip(kindLabel(entry.kind), JChipKind.Ok)
                    if (entry.source == "auto") {
                        Spacer(Modifier.width(4.dp))
                        JStatusChip("自动", JChipKind.Warn)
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
