package dev.jishu.agent.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Text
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
    // 每次进编辑递增：AnimatedContent contentKey 带上它，退出动画未完就重进
    // 同一脚本/新建时不会复活旧组合把已放弃的草稿带回来
    var editSession by remember { mutableStateOf(0) }

    // 依赖版本号重读文件：脚本可能是模型刚存的，也可能是这里刚改的
    val list = remember(app.script.scriptsVersion) { app.scripts.list() }

    // 编辑/新建是整页（主流编辑器样式），不再弹窗：页内推拉动画与角色页同一套，
    // 目标状态带脚本本身，退出动画期间 editing 已清也不会画空白页。
    val page: Triple<Int, String, Script?> = when {
        editing != null -> Triple(1, "edit:$editSession", editing)
        creating -> Triple(1, "create:$editSession", null)
        else -> Triple(0, "list", null)
    }
    BackHandler(enabled = editing != null || creating) {
        // 编辑页内部有未保存确认时它自己的 BackHandler 后组合优先命中；
        // 这里只兜底无改动直退
        editing = null; creating = false
    }
    AnimatedContent(
        targetState = page,
        transitionSpec = {
            val spec = tween<androidx.compose.ui.unit.IntOffset>(
                durationMillis = 300, easing = FastOutSlowInEasing,
            )
            if (targetState.first >= initialState.first) {
                (slideInHorizontally(spec) { it } togetherWith
                    slideOutHorizontally(spec) { -it / 4 })
                    .apply { targetContentZIndex = 1f }
            } else {
                (slideInHorizontally(spec) { -it / 4 } togetherWith
                    slideOutHorizontally(spec) { it })
                    .apply { targetContentZIndex = -1f }
            }
        },
        contentKey = { it.second },
        label = "scriptPageSwitch",
    ) { pg ->
      Box(Modifier.fillMaxSize().background(Bg)) {
        when {
            pg.second != "list" -> ScriptEditorScreen(
                initial = pg.third,
                // 退出动画中的旧页不再接返回/保存/取消，免得保存后又弹放弃确认
                active = pg == page,
                existingNames = list.filter { it.id != pg.third?.id }.map { it.name },
                initialBody = pg.third?.body ?: TEMPLATE,
                onBack = { creating = false; editing = null },
                onSave = { name, desc, body ->
                    val saved = app.scripts.save(
                        name = name,
                        body = body,
                        description = desc,
                        id = pg.third?.id,
                        descriptionAuthoritative = true,
                    )
                    app.script.refreshScripts()
                    creating = false
                    editing = null
                    expanded = saved.id
                },
            )
            else -> Column(Modifier.fillMaxSize()) {
        JHeader(
            title = "脚本库",
            subtitle = if (app.script.runningScript != null) {
                "正在运行「${app.script.runningScript}」…"
            } else {
                "${list.size} 个脚本 · 把点击流程存下来，一点就重放"
            },
            subtitleColor = if (app.script.runningScript != null) AccentDeep else TextDim,
            titleSize = 24.sp,
            titleWeight = FontWeight.Normal,
            titleEllipsize = true,
            titleColor = TextMain,
            leading = { JIconButton(Icons.Filled.ArrowBack, "返回") { onBack() } },
            actions = {
                JButton("新建", small = true, kind = JBtn.Secondary) { editSession++; creating = true }
            },
        )

        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            state = app.scriptsList,
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 0.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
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
                    onEdit = { editSession++; editing = s },
                    onDelete = { deleting = s },
                )
            }

            item {
                JCard {
                    JCardTitle("脚本语法")
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .background(CardAlt, FieldShape)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                    ) {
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
                    }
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
        }
      }
    }

    deleting?.let { s ->
        JAlertDialog(
            onDismissRequest = { deleting = null },
            containerColor = Card,
            shape = CardShape,
            title = { Text("删除脚本？", color = TextMain, fontSize = 18.sp, fontWeight = FontWeight.Normal) },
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
                JDialogTextButton(onClick = { deleting = null }) {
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

    JCard(gap = 8.dp) {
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
                )
                if (script.description.isNotBlank()) {
                    Text(
                        script.description,
                        color = TextDim,
                        fontSize = 12.5.sp,
                        lineHeight = 17.sp,
                        modifier = Modifier.padding(top = 3.dp),
                    )
                }
            }
            if (running) {
                JStatusChip("运行中", JChipKind.Ok)
            } else if (script.runCount > 0) {
                JStatusChip(if (failed) "上次失败" else "上次成功", if (failed) JChipKind.Warn else JChipKind.Ok)
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            // 元信息拆两行：上行「几行 / 跑过几次」，下行时间。
            // 原来挤一行时，脚本一多（9 行·运行 4 次·10-19 11:27）就会被右侧按钮压成省略号，
            // 两行各自短，右边缘对齐反而更整齐。
            Column(Modifier.weight(1f)) {
                JMonoHint("$lines 行 · 运行 ${script.runCount} 次")
                if (script.lastRunAt > 0) {
                    JMonoHint(
                        fmt.format(Date(script.lastRunAt)),
                        color = TextDim,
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
                    .background(CardAlt, FieldShape)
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
                JMonoHint(script.lastStatus, color = Warn)
            }
        }
    }
}

/* ---------------- 运行日志 ---------------- */

@Composable
private fun RunLogCard(app: AppState) {
    val log = app.script.scriptLog
    val ok = log.startsWith("✓")
    val bad = log.startsWith("✗")

    JCard(gap = 8.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (app.script.runningScript != null) "运行日志（进行中）" else "上次运行结果",
                color = if (bad) Warn else TextMain,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            if (app.script.runningScript == null && log.isNotBlank()) {
                JButton("清空", small = true, kind = JBtn.Ghost) { app.clearScriptLog() }
            }
        }
        Box(
            Modifier
                .fillMaxWidth()
                .heightIn(max = 150.dp)
                .background(CardAlt, ChipShape)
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
    }
}

/* ---------------- 编辑器（整页） ---------------- */

@Composable
private fun ScriptEditorScreen(
    initial: Script?,
    active: Boolean,
    existingNames: List<String>,
    initialBody: String,
    onBack: () -> Unit,
    onSave: (String, String, String) -> Unit,
) {
    var name by remember(initial?.id) { mutableStateOf(initial?.name ?: "") }
    var desc by remember(initial?.id) { mutableStateOf(initial?.description ?: "") }
    var body by remember(initial?.id) { mutableStateOf(initialBody) }
    var error by remember(initial?.id) { mutableStateOf("") }
    var showDiscard by remember { mutableStateOf(false) }

    val dirty = name.trim() != (initial?.name ?: "") ||
        desc.trim() != (initial?.description ?: "") || body != initialBody
    fun tryBack() { if (!active) return; if (dirty) showDiscard = true else onBack() }
    // 有改动时系统返回先确认（后组合优先于列表层兜底 BackHandler）
    BackHandler(enabled = dirty && active) { showDiscard = true }

    // 边写边检查语法：存之前就知道第几行有问题，比跑起来才发现好
    val syntax = remember(body) {
        if (body.isBlank()) "" else runCatching { ScriptParser.parse(body) }.exceptionOrNull()
            ?.let { e -> if (e is ScriptParseError) e.message ?: "语法错误" else "语法错误：${e.message}" }
            ?: ""
    }
    fun save() {
        if (!active) return
        when {
            // 同名会静默覆盖已有脚本（save 按名字找 existing），先拦下来
            existingNames.any { it.equals(name.trim(), ignoreCase = true) } ->
                error = "已有同名脚本「${name.trim()}」，换个名字再保存"
            syntax.isNotBlank() -> error = "先修好语法再保存：$syntax"
            else -> onSave(name.trim(), desc.trim(), body)
        }
    }

    Column(Modifier.fillMaxSize()) {
        JHeader(
            title = if (initial == null) "新建脚本" else "编辑脚本",
            subtitle = if (initial == null) "把点击流程存下来，一点就重放" else initial.name,
            titleSize = 24.sp,
            titleWeight = FontWeight.Normal,
            titleEllipsize = true,
            titleColor = TextMain,
            leading = { JIconButton(Icons.Filled.ArrowBack, "返回") { tryBack() } },
            actions = {
                JButton("保存", small = true, enabled = name.isNotBlank() && body.isNotBlank()) { save() }
            },
        )

        Column(
            Modifier.weight(1f).fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            JCard {
                JCardTitle("基本信息")
                Text("脚本名字", color = TextSub, fontSize = 13.sp)
                JInput(
                    value = name,
                    onChange = { name = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = "如「微信发消息」",
                    textStyle = TextStyle(color = TextMain, fontSize = 15.sp),
                    singleLine = true,
                )
                Text("一句话说明", color = TextSub, fontSize = 13.sp)
                JInput(
                    value = desc,
                    onChange = { desc = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = "可留空",
                    textStyle = TextStyle(color = TextMain, fontSize = 15.sp),
                    singleLine = true,
                )
            }

            JCard {
                JCardTitle("脚本内容")
                JInput(
                    value = body,
                    onChange = { body = it; error = "" },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 320.dp),
                    editor = true,
                    placeholder = "click_text(\"发送\")",
                    textStyle = TextStyle(
                        color = TextMain,
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        fontFamily = FontFamily.Monospace,
                    ),
                )
                when {
                    error.isNotBlank() -> JMonoHint(error, color = Warn)
                    syntax.isNotBlank() -> JMonoHint(syntax, color = Warn)
                    body.isNotBlank() -> JStatusChip("语法检查通过", JChipKind.Ok)
                }
                JHint("缩进用 2 个空格，# 开头是注释；动作与条件写法见脚本库底部的「脚本语法」。")
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                JButton("取消", small = true, kind = JBtn.Ghost) { tryBack() }
                JButton(
                    "保存脚本", small = true,
                    enabled = name.isNotBlank() && body.isNotBlank(),
                ) { save() }
            }
            Spacer(Modifier.height(4.dp))
        }
    }

    if (showDiscard && active) {
        JAlertDialog(
            onDismissRequest = { showDiscard = false },
            containerColor = Card,
            shape = CardShape,
            title = { Text("放弃修改？", color = TextMain, fontSize = 18.sp, fontWeight = FontWeight.Normal) },
            text = { Text("还没保存，返回会丢掉这次改动。", color = TextSub, fontSize = 13.sp) },
            confirmButton = {
                JButton("放弃", kind = JBtn.Danger, small = true) {
                    showDiscard = false; onBack()
                }
            },
            dismissButton = {
                JDialogTextButton(onClick = { showDiscard = false }) {
                    Text("继续编辑", color = TextDim, fontSize = 13.sp)
                }
            },
        )
    }
}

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
