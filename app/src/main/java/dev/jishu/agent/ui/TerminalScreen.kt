package dev.jishu.agent.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.jishu.agent.core.ToolRuntime
import dev.jishu.agent.gui.A11yBootstrap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 终端：逐条命令执行 + 持久 cwd 跟踪。
 *
 * 如实说明：这不是 PTY。Android 本机 toybox 没有 script(1)，本 App 也没有内置 JNI PTY，
 * 所以 vim/top 这类全屏交互程序跑不了。日常的 ls/cat/grep/pm/am/脚本完全可用。
 */
class TerminalState(
    private val runtimeFactory: () -> ToolRuntime,
    initialRoot: Boolean = false,
) {
    val lines = mutableStateListOf<String>()
    var cwd by mutableStateOf("~")
    var running by mutableStateOf(false)
    var useRoot by mutableStateOf(initialRoot)
    /**
     * 已经自动跟随滚动到的行数。提升进 TerminalState 后随 AppState 存活，
     * 用来区分"命令真的产生了新行"（要滚到底）和"切 tab 回来 effect 重跑"（不要滚）。
     */
    var lastScrolledSize = 0
    private val history = mutableListOf<String>()

    init {
        lines.add("机枢 Shell · 逐条执行，cwd 会保留（非 PTY）")
        lines.add("输入 help 查看内置命令")
    }

    fun run(scope: kotlinx.coroutines.CoroutineScope, raw: String) {
        val cmd = raw.trim()
        if (cmd.isEmpty() || running) return
        lines.add("❯ $cmd")
        when {
            // clear 把行清空后必须把跟随水位一并归零，否则新命令的行数从 0 重新涨，
            // 永远追不上旧水位，就再也不会自动滚到底了。
            cmd == "clear" -> { lines.clear(); lastScrolledSize = 0; return }
            cmd == "help" -> {
                lines.add("内置命令：clear 清屏 / help 帮助 / pwd 显示路径 / root 切换 root")
                lines.add("其它命令走系统 sh，支持管道：ls -la | grep txt")
                return
            }
            cmd == "root" -> {
                useRoot = !useRoot
                lines.add("root 模式：${if (useRoot) "开" else "关"}")
                return
            }
            cmd == "pwd" -> { lines.add(cwd); return }
        }
        history.add(cmd)
        running = true
        scope.launch {
            val rt = runtimeFactory()
            val base = if (cwd == "~") "~" else cwd
            val wrapped =
                "cd ${q(base)} 2>/dev/null || cd ~; { $cmd ; } 2>&1; printf '\\n__JISHU_PWD__%s' \"\$(pwd)\""
            val out = withContext(Dispatchers.IO) {
                rt.shell(wrapped, useRoot, 120, null)
            }
            val text = out.stdout
            val marker = text.lastIndexOf("__JISHU_PWD__")
            if (marker >= 0) {
                val newPwd = text.substring(marker + "__JISHU_PWD__".length).trim()
                if (newPwd.isNotEmpty()) cwd = newPwd
                val body = text.substring(0, marker).trimEnd('\n')
                if (body.isNotBlank()) lines.add(body)
            } else {
                if (text.isNotBlank()) lines.add(text.trimEnd())
            }
            if (out.stderr.isNotBlank()) lines.add("stderr: " + out.stderr.trimEnd())
            if (out.timedOut) lines.add("（超时已终止）")
            running = false
        }
    }

    private fun q(s: String) = "'" + s.replace("'", "'\\''") + "'"
}

@Composable
fun TerminalScreen(app: AppState, onBack: () -> Unit = {}) {
    val scope = rememberCoroutineScope()
    // TerminalState 与列表 state 都提升到 AppState：切 tab 组合销毁后不再重建，
    // 历史与滚动位置都随 AppState 存活（原来用 remember，切回来历史清空、位置回顶）。
    val term = app.terminal
    var rootOk by remember { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(Unit) {
        rootOk = withContext(Dispatchers.IO) { A11yBootstrap.hasRoot() }
    }
    var input by remember { mutableStateOf("") }
    val listState = app.terminalList

    LaunchedEffect(term.lines.size) {
        // 只在行数真的"增长"时跟随到底。切 tab 回来 LaunchedEffect 会随组合重建再跑一次，
        // 但此时 size == lastScrolledSize（都提升了、值保留）→ 不滚，位置原样停住。
        // 这正是"终端页切来切去自己会动"的根因：旧代码无条件 animateScrollToItem。
        if (term.lines.size > term.lastScrolledSize) {
            term.lastScrolledSize = term.lines.size
            // 空态（只有开头两行提示）时列表里还排着「常用/应用/进程」那些示例命令，
            // 滚到 last 会把视口停在中间（用户反馈「首次打开滚动默认在中间」）。
            // 空态就该停在顶部看提示；同时 item 下标要算上开头的状态条（index 0），
            // 最后一行 = lines.size（旧代码 lines.size-1 少算一格，也会偏）。
            if (term.lines.size > 2) {
                listState.animateScrollToItem(term.lines.size)
            } else {
                listState.scrollToItem(0)
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        // 顶栏：root 状态做成可点的 chip，点一下就切换。
        // 原来下面还有一整张 RootCard 讲同一件事（标题+开关+两行说明+警告），
        // 占了 200dp 却只说「现在是不是 root」，而它本来一个 chip 就能表达。
        // 顶栏只留标题：root 状态在下方状态条里已经有了，
        // 原来顶栏 chip + 副标题 + 状态条 chip 三处说同一件事，重复得厉害。
        // 终端从底栏 tab 降级成子页后补返回箭头（tab 时代不需要，子页要能逐级退）。
        JHeader(
            title = "终端",
            titleSize = 15.sp,
            titleWeight = FontWeight.SemiBold,
            titleColor = TextMain,
            leading = {
                androidx.compose.material3.IconButton(onClick = onBack) {
                    Icon(
                        Icons.Filled.ArrowBack,
                        contentDescription = "返回",
                        tint = TextMain,
                    )
                }
            },
        )

        Box(Modifier.height(10.dp))

        Surface(
            color = Card,
            shape = CardShape,
            border = androidx.compose.foundation.BorderStroke(1.dp, Line),
            modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp),
        ) {
            LazyColumn(
                Modifier.fillMaxSize(),
                state = listState,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                // 顶部状态条：当前 cwd 与执行模式。原来只有两行灰字说明，
                // 用户不知道自己在哪个目录、以什么身份跑，这两条信息本该一直可见。
                item(key = "term-status") {
                    Row(
                        Modifier.fillMaxWidth().padding(bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            term.cwd,
                            color = AccentDeep,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                            modifier = Modifier.weight(1f),
                        )
                        // 可点：这里成了唯一的 root 切换入口（顶栏那个已删）
                        JChip(
                            if (rootOk == false) "无 root" else if (term.useRoot) "root" else "app",
                            if (term.useRoot) Danger else TextDim,
                            if (term.useRoot) DangerSoft else CardAlt,
                            onClick = { if (rootOk != false) term.useRoot = !term.useRoot },
                        )
                    }
                    Box(Modifier.fillMaxWidth().height(1.dp).background(Line))
                }
                items(term.lines) { line ->
                    SelectionContainer {
                        Text(
                            line,
                            color = when {
                                line.startsWith("❯") -> AccentDeep
                                line.startsWith("stderr:") -> Danger
                                line.startsWith("（超时") -> Warn
                                line.startsWith("机枢 Shell") || line.startsWith("输入 help") -> TextDim
                                else -> TextMain
                            },
                            fontSize = 11.5.sp,
                            fontFamily = FontFamily.Monospace,
                            lineHeight = 16.sp,
                            fontWeight = if (line.startsWith("❯")) FontWeight.SemiBold else FontWeight.Normal,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
                if (term.running) {
                    item {
                        Text("▍运行中…", color = TextDim, fontSize = 11.5.sp, fontFamily = FontFamily.Monospace)
                    }
                }
                // 空态引导：原来只有两行说明，下面一片空白，用户不知道能干什么。
                // 给几条可点的常用命令，比让人自己想去敲什么更有用。
                // 空态：按用途分组的常用命令，点一条直接执行。
                // 原来四行等距平铺，看着像文档目录；分组后像「工具箱」。
                if (term.lines.size <= 2 && !term.running) {
                    // 每条命令配一句人话说明：光给命令名，不熟 shell 的人不知道它干什么
                    val groups = listOf(
                        "常用" to listOf(
                            "pwd" to "显示当前所在目录",
                            "ls /sdcard" to "列出手机存储根目录",
                            "df -h" to "看各分区剩余空间",
                        ),
                        "应用" to listOf(
                            "pm list packages | head" to "列出已安装应用的包名",
                            "dumpsys activity top | head -20" to "看当前前台应用的信息",
                        ),
                        "进程" to listOf(
                            "ps -A | head -15" to "列出正在运行的进程",
                            "dumpsys meminfo | head -20" to "看内存占用概况",
                        ),
                    )
                    groups.forEach { (label, cmds) ->
                        item(key = "grp-$label") {
                            Text(
                                label,
                                color = TextSub,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.padding(top = 10.dp, bottom = 2.dp),
                            )
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                cmds.forEach { (cmd, note) ->
                                    Column(
                                        Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(8.dp))
                                            .clickable { term.run(scope, cmd) }
                                            .padding(horizontal = 8.dp, vertical = 7.dp),
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text("❯", color = Accent, fontSize = 11.5.sp, fontFamily = FontFamily.Monospace)
                                            Text(
                                                cmd,
                                                color = AccentDeep,
                                                fontSize = 11.5.sp,
                                                fontFamily = FontFamily.Monospace,
                                                maxLines = 1,
                                                modifier = Modifier.padding(start = 8.dp),
                                            )
                                        }
                                        Text(
                                            note,
                                            color = TextDim,
                                            fontSize = 10.5.sp,
                                            modifier = Modifier.padding(start = 16.dp, top = 1.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        Box(Modifier.size(12.dp))

        // 输入区：与对话页一致的白胶囊，浮在灰底上。
        // 原来是一条通栏白底 + 虚线分隔，和对话页的胶囊风格不统一。
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = Card,
                shadowElevation = 2.dp,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 8.dp),
            ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    modifier = Modifier.weight(1f),
                    placeholder = { Text("输入命令，如 ls -la /sdcard", color = TextDim, fontSize = 13.sp) },
                    singleLine = false,
                    maxLines = 4,
                    shape = FieldShape,
                    textStyle = TextStyle(fontSize = 13.sp, fontFamily = FontFamily.Monospace, color = TextMain),
                    // 回车键只换行（ImeAction.Default + singleLine=false → 键盘右下角为换行键）
                    // 执行命令请点右侧发送按钮
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Default),
                    colors = OutlinedTextFieldDefaults.colors(
                        // 融进外层白胶囊：输入框自身不要底色和边框
                        focusedContainerColor = Color.Transparent,
                        unfocusedContainerColor = Color.Transparent,
                        focusedBorderColor = Color.Transparent,
                        unfocusedBorderColor = Color.Transparent,
                        cursorColor = Accent,
                    ),
                )
                Box(Modifier.width(10.dp))
                val enabled = !term.running && input.isNotBlank()
                Surface(
                    shape = CircleShape,
                    color = if (enabled) Accent else Color.Transparent,
                    modifier = Modifier.size(40.dp).clip(CircleShape).clickable(enabled = enabled) {
                        term.run(scope, input); input = ""
                    },
                ) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Filled.ArrowUpward,
                            contentDescription = "执行",
                            tint = if (enabled) Color.White else TextDim,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
            }
        }
    }
}

@Composable
private fun Modifier.divider1(): Modifier = this.fillMaxWidth().height(1.dp).background(Line)

/**
 * root 开关卡片。
 *
 * 这里不只是一个 Switch：用户经常不知道「开了 root 意味着什么」，
 * 所以把能力、风险、当前是否真的可用都写在卡片上，开关直接反映真实状态而不是纯偏好。
 */
@Composable
private fun RootCard(
    useRoot: Boolean,
    rootOk: Boolean?,
    onToggle: (Boolean) -> Unit,
) {
    val available = rootOk != false
    Surface(
        color = Card,
        shape = CardShape,
        border = androidx.compose.foundation.BorderStroke(1.dp, Line),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).offset(y = (-1).dp),
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 11.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("以 root 身份执行", color = TextMain, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    Row(Modifier.padding(top = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                        when (rootOk) {
                            null -> JChip("检测中…", TextDim, CardAlt)
                            true -> JChip("su 可用", AccentDeep, AccentLine)
                            false -> JChip("未检测到 su", Danger, DangerSoft)
                        }
                        Spacer8()
                        Text(
                            if (useRoot) "当前命令走 su -c" else "当前命令走本 app 身份",
                            color = TextDim,
                            fontSize = 10.5.sp,
                        )
                    }
                }
                Switch(
                    checked = useRoot && available,
                    onCheckedChange = { onToggle(it) },
                    enabled = available,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.White,
                        checkedTrackColor = Danger,
                        uncheckedThumbColor = Color.White,
                        uncheckedTrackColor = Track,
                    ),
                )
            }

            Box(Modifier.padding(top = 8.dp).fillMaxWidth().height(1.dp).background(Line))

            Text(
                if (available) "可读写 /data、改系统设置、跨应用 dump；root 下无沙箱，命令出错没人拦，工具审批照常生效。"
                else "未检测到可用的 su，开关保持禁用；命令仍以 app 身份执行。",
                color = if (available) TextSub else Danger,
                fontSize = 10.5.sp, lineHeight = 14.sp,
                modifier = Modifier.padding(top = 7.dp),
            )
        }
    }
}

@Composable
private fun Spacer8() = Box(Modifier.width(8.dp))


