package dev.jishu.agent.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.jishu.agent.script.Script
import dev.jishu.agent.script.ScriptParseError
import dev.jishu.agent.script.ScriptParser
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 脚本库页。
 *
 * 这里解决的是「同一套点击流程别让模型每次重新摸索」：
 * 存一次，之后点一下就跑。模型侧也有 script_run，两边共用同一份文件。
 *
 * 编辑用纯文本而不是可视化编排：脚本本来就是给人改一行两行用的，
 * 拖拽编排在这类流程上反而更慢，还挡住「一眼看出顺序」。
 */
@Composable
fun ScriptsScreen(app: AppState, onBack: () -> Unit) {
    var editing by remember { mutableStateOf<Script?>(null) }
    var creating by remember { mutableStateOf(false) }
    var expanded by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<Script?>(null) }
    var seedBody by remember { mutableStateOf("") }

    // 依赖版本号重读文件：脚本可能是模型刚存的，也可能是这里刚改的
    val list = remember(app.script.scriptsVersion) { app.scripts.list() }

    Column(Modifier.fillMaxSize()) {
        JHeader(
            title = "脚本库",
            subtitle = if (app.script.runningScript != null) {
                "正在运行「${app.script.runningScript}」…"
            } else {
                "${list.size} 个脚本 · 把点击流程存下来，一点就重放"
            },
            subtitleColor = if (app.script.runningScript != null) AccentDeep else TextDim,
            titleSize = 22.sp,
            titleWeight = FontWeight.Bold,
            titleEllipsize = true,
            titleColor = TextMain,
            leading = { JIconButton(Icons.Filled.ArrowBack, "返回") { onBack() } },
            actions = {
                JButton("新建", small = true, kind = JBtn.Secondary) {
                    seedBody = TEMPLATE
                    creating = true
                }
            },
        )

        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            state = app.scriptsList,
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 0.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(0.dp),
        ) {
            // 运行中的实时日志置顶，跑的时候不用来回找
            if (app.script.runningScript != null || app.script.scriptLog.isNotBlank()) {
                item { RunLogCard(app) }
            }

            if (list.isEmpty()) {
                item {
                    JCard {
                        JCardTitle("还没有脚本")
                        JHint(
                            "脚本是一串「点哪里、等多久、什么时候分支」的指令。" +
                                "比如「打开微信→搜索张三→发一句早安」，存下来以后一句话就能重跑。" +
                                "\n\n可以点右上角「新建」手写，也可以让模型做一遍流程后说「把这套步骤存成脚本」。",
                        )
                    }
                }
            }

            items(list, key = { it.id }) { s ->
                ScriptRow(
                    script = s,
                    expanded = expanded == s.id,
                    running = app.script.runningScript == s.name,
                    busy = app.script.runningScript != null,
                    onToggle = { expanded = if (expanded == s.id) null else s.id },
                    onRun = { app.runScript(s) },
                    onStop = { app.stopScript() },
                    onEdit = { editing = s },
                    onDelete = { deleting = s },
                )
            }

            item {
                JCard(bg = CardAlt) {
                    JChip("脚本语法", AccentDeep, AccentSoft)
                    JMonoHint(
                        "var who = \"张三\"\n" +
                            "launch(\"com.tencent.mm\")\n" +
                            "wait(1500)\n" +
                            "if find_text(\"搜索\"):\n" +
                            "  click_text(\"搜索\")\n" +
                            "  input_text(\$who)\n" +
                            "repeat 2:\n" +
                            "  swipe(500, 1200, 500, 600)",
                    )
                    JHint(
                        "动作：launch / wait / click_text / click_id / click_desc / click_xy / " +
                            "long_press / input_text / swipe / back / home / screenshot / log；" +
                            "条件：find_text / find_id / find_desc / package_is（可 and / or / not）；" +
                            "控制：if-elif-else、repeat、while … max_iterations、break、label/goto；" +
                            "等待：wait_for、assert_text。缩进用 2 个空格。",
                    )
                }
            }
        }
    }

    val target = editing
    if (creating || target != null) {
        ScriptEditorDialog(
            initial = target,
            initialBody = if (target == null) seedBody else target.body,
            onDismiss = { creating = false; editing = null },
            onSave = { name, desc, body ->
                val saved = app.scripts.save(
                    name = name,
                    body = body,
                    description = desc,
                    id = target?.id,
                )
                app.script.refreshScripts()
                creating = false
                editing = null
                expanded = saved.id
            },
        )
    }

    deleting?.let { s ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            containerColor = Card,
            shape = RoundedCornerShape(24.dp),
            title = { Text("删除脚本？", color = TextMain, fontSize = 17.sp, fontWeight = FontWeight.SemiBold) },
            text = {
                Text(
                    "「${s.name}」会被删除，不能恢复。",
                    color = TextSub,
                    fontSize = 13.sp,
                )
            },
            confirmButton = {
                JButton("删除", kind = JBtn.Danger, small = true) {
                    app.scripts.delete(s.id)
                    app.script.refreshScripts()
                    deleting = null
                }
            },
            dismissButton = {
                TextButton(onClick = { deleting = null }) {
                    Text("取消", color = TextDim, fontSize = 13.sp)
                }
            },
        )
    }
}

/* ---------------- 单个脚本 ---------------- */

@Composable
private fun ScriptRow(
    script: Script,
    expanded: Boolean,
    running: Boolean,
    busy: Boolean,
    onToggle: () -> Unit,
    onRun: () -> Unit,
    onStop: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val fmt = remember { SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()) }
    val lines = remember(script.body) { script.body.lines().count { it.isNotBlank() } }
    val failed = script.lastStatus.startsWith("fail")

    Column(Modifier.fillMaxWidth()) {
      Column(
        Modifier.fillMaxWidth().padding(vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Row(
            Modifier.fillMaxWidth().clickable { onToggle() },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    script.name,
                    color = TextMain,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (script.description.isNotBlank()) {
                    Text(
                        script.description,
                        color = TextDim,
                        fontSize = 13.sp,
                        lineHeight = 17.sp,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
            if (running) {
                JChip("运行中", AccentDeep, AccentSoft)
            } else if (script.runCount > 0) {
                JChip(if (failed) "上次失败" else "上次成功", if (failed) Warn else AccentDeep, if (failed) WarnSoft else AccentSoft)
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            // 元信息拆两行：上行「几行 / 跑过几次」，下行时间。
            // 原来挤一行时，脚本一多（9 行·运行 4 次·10-19 11:27）就会被右侧按钮压成省略号，
            // 两行各自短，右边缘对齐反而更整齐。
            Column(Modifier.weight(1f)) {
                JMonoHint("$lines 行 · 运行 ${script.runCount} 次", singleLine = true)
                if (script.lastRunAt > 0) {
                    JMonoHint(
                        fmt.format(Date(script.lastRunAt)),
                        color = TextDim,
                        singleLine = true,
                        modifier = Modifier.padding(top = 1.dp),
                    )
                }
            }
            if (running) {
                JButton("停止", small = true, kind = JBtn.Danger, onClick = onStop)
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    JButton("编辑", small = true, kind = JBtn.Ghost, onClick = onEdit)
                    JButton("运行", small = true, enabled = !busy, onClick = onRun)
                    // 删除放在卡片上而不是展开区底部：藏起来等于没有
                    JButton("删除", small = true, kind = JBtn.Danger, onClick = onDelete)
                }
            }
        }

        if (expanded) {
            JDivider()
            Box(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 280.dp)
                    .background(CardAlt, RoundedCornerShape(16.dp))
                    .verticalScroll(rememberScrollState())
                    .padding(12.dp),
            ) {
                Text(
                    script.body,
                    color = TextMain,
                    fontSize = 12.5.sp,
                    lineHeight = 19.sp,
                    fontFamily = FontFamily.Monospace,
                )
            }
            if (failed) {
                Text(script.lastStatus, color = Warn, fontSize = 11.sp)
            }
        }
      }
      JDivider()
    }
}

/* ---------------- 运行日志 ---------------- */

@Composable
private fun RunLogCard(app: AppState) {
    val log = app.script.scriptLog
    val ok = log.startsWith("✓")
    val bad = log.startsWith("✗")

    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (app.script.runningScript != null) "运行日志（进行中）" else "上次运行结果",
                color = if (bad) Warn else TextMain,
                fontSize = 16.sp,
                fontWeight = FontWeight.Normal,
                modifier = Modifier.weight(1f),
            )
            if (app.script.runningScript == null && log.isNotBlank()) {
                JButton("清空", small = true, kind = JBtn.Ghost) { app.clearScriptLog() }
            }
        }
        Spacer(Modifier.height(8.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .heightIn(max = 150.dp)
                .background(CardAlt, RoundedCornerShape(12.dp))
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            Text(
                log.ifBlank { "（无输出）" },
                color = if (bad) Warn else TextMain,
                fontSize = 12.5.sp,
                lineHeight = 19.sp,
                fontFamily = FontFamily.Monospace,
            )
        }
        when {
            bad -> Unit
            // 有条件块未命中时说清「跑完了但可能没做你要的事」，别让用户误判成功
            log.contains("条件未命中") -> JHint("执行完毕，但有条件未命中，请确认上方日志是否符合预期")
            else -> JHint("全部步骤完成")
        }
        Spacer(Modifier.height(6.dp))
        JDivider()
    }
}

/* ---------------- 编辑器 ---------------- */

@Composable
private fun ScriptEditorDialog(
    initial: Script?,
    initialBody: String,
    onDismiss: () -> Unit,
    onSave: (String, String, String) -> Unit,
) {
    var name by remember { mutableStateOf(initial?.name ?: "") }
    var desc by remember { mutableStateOf(initial?.description ?: "") }
    var body by remember { mutableStateOf(initialBody) }
    var error by remember { mutableStateOf("") }

    // 边写边检查语法：存之前就知道第几行有问题，比跑起来才发现好
    val syntax = remember(body) {
        if (body.isBlank()) "" else runCatching { ScriptParser.parse(body) }.exceptionOrNull()
            ?.let { e -> if (e is ScriptParseError) e.message ?: "语法错误" else "语法错误：${e.message}" }
            ?: ""
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Card,
        shape = RoundedCornerShape(24.dp),
        title = {
            Text(
                if (initial == null) "新建脚本" else "编辑脚本",
                color = TextMain,
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
            )
        },
        text = {
            Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("脚本名字，如「微信发消息」", color = TextDim, fontSize = 13.sp) },
                    textStyle = TextStyle(color = TextMain, fontSize = 15.sp),
                    singleLine = true,
                    shape = FieldShape,
                    colors = fieldColors(),
                )
                OutlinedTextField(
                    value = desc,
                    onValueChange = { desc = it },
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    placeholder = { Text("一句话说明（可留空）", color = TextDim, fontSize = 13.sp) },
                    textStyle = TextStyle(color = TextMain, fontSize = 14.sp),
                    singleLine = true,
                    shape = FieldShape,
                    colors = fieldColors(),
                )
                OutlinedTextField(
                    value = body,
                    onValueChange = { body = it; error = "" },
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(min = 220.dp),
                    placeholder = { Text("click_text(\"发送\")", color = TextDim, fontSize = 13.sp) },
                    textStyle = TextStyle(
                        color = TextMain,
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        fontFamily = FontFamily.Monospace,
                    ),
                    shape = FieldShape,
                    colors = fieldColors(),
                )
                when {
                    error.isNotBlank() -> Text(error, color = Warn, fontSize = 12.sp, modifier = Modifier.padding(top = 7.dp))
                    syntax.isNotBlank() -> Text(syntax, color = Warn, fontSize = 12.sp, modifier = Modifier.padding(top = 7.dp))
                    body.isNotBlank() -> Text("语法检查通过", color = AccentDeep, fontSize = 12.sp, modifier = Modifier.padding(top = 7.dp))
                }
            }
        },
        confirmButton = {
            JButton("保存", small = true, enabled = name.isNotBlank() && body.isNotBlank()) {
                if (syntax.isNotBlank()) {
                    error = "先修好语法再保存：$syntax"
                } else {
                    onSave(name.trim(), desc.trim(), body)
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消", color = TextDim, fontSize = 13.sp) }
        },
    )
}

@Composable
private fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = AccentDeep,
    unfocusedBorderColor = Line,
    cursorColor = AccentDeep,
    focusedContainerColor = CardAlt,
    unfocusedContainerColor = CardAlt,
)

private val TEMPLATE = """
# 打开设置看电池电量示例
# 缩进用 2 个空格；# 开头是注释
launch("com.android.settings")
wait(1500)
if find_text("电池"):
  click_text("电池")
  wait(800)
  screenshot()
log("到这一步了")
""".trimIndent()
