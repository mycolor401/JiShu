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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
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
private class TerminalState(
    private val runtimeFactory: () -> ToolRuntime,
    initialRoot: Boolean = false,
) {
    val lines = mutableStateListOf<String>()
    var cwd by mutableStateOf("~")
    var running by mutableStateOf(false)
    var useRoot by mutableStateOf(initialRoot)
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
            cmd == "clear" -> { lines.clear(); return }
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
fun TerminalScreen(app: AppState) {
    val scope = rememberCoroutineScope()
    val term = remember { TerminalState({ app.runtime() }, app.prefs.useRootByDefault) }
    var rootOk by remember { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(Unit) {
        rootOk = withContext(Dispatchers.IO) { A11yBootstrap.hasRoot() }
    }
    var input by remember { mutableStateOf("") }
    val listState = rememberLazyListState()

    LaunchedEffect(term.lines.size) {
        if (term.lines.isNotEmpty()) listState.animateScrollToItem(term.lines.size - 1)
    }

    Column(Modifier.fillMaxSize()) {
        JHeader(
            title = "终端",
        ) {
            JChip(
                if (term.useRoot) "root 模式" else "app 模式",
                if (term.useRoot) Danger else TextSub,
                if (term.useRoot) DangerSoft else CardAlt,
            )
        }

        RootCard(
            useRoot = term.useRoot,
            rootOk = rootOk,
            onToggle = { term.useRoot = it },
        )

        Box(Modifier.height(12.dp))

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
            }
        }

        Box(Modifier.size(12.dp))

        Column(Modifier.fillMaxWidth().background(Card)) {
            Box(Modifier.divider1())
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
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
                        focusedContainerColor = CardAlt,
                        unfocusedContainerColor = CardAlt,
                        focusedBorderColor = Line,
                        unfocusedBorderColor = Color.Transparent,
                        cursorColor = Accent,
                    ),
                )
                Box(Modifier.width(10.dp))
                val enabled = !term.running && input.isNotBlank()
                Surface(
                    shape = CircleShape,
                    color = if (enabled) Accent else Color(0xFFE4E7EB),
                    modifier = Modifier.size(46.dp).clickable(enabled = enabled) {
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
                    Text("以 root 身份执行", color = TextMain, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    Row(Modifier.padding(top = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                        when (rootOk) {
                            null -> JChip("检测中…", TextDim, CardAlt)
                            true -> JChip("su 可用", AccentDeep, Color(0xFFE3F4EC))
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
                        uncheckedTrackColor = Color(0xFFD6DAE0),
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


