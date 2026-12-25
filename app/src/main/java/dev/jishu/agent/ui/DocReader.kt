package dev.jishu.agent.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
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
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.jishu.agent.core.Annotation
import dev.jishu.agent.core.AnnotationFormat
import dev.jishu.agent.core.DocBlock
import dev.jishu.agent.core.DocRequest

/**
 * 文档全屏阅读浮层（P3）：长回复按块展示，可对任意一块添加批注；
 * 底部「发给机枢」把批注按统一格式注入对话输入框，由用户确认后再发送。
 */
@Composable
fun DocReader(state: AppState, req: DocRequest, onClose: () -> Unit) {
    val blocks = remember(req.markdown) { AnnotationFormat.blocks(req.markdown) }
    val annotations = remember(req.markdown) { mutableStateListOf<Annotation>() }
    var target by remember(req.markdown) { mutableStateOf<DocBlock?>(null) }

    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(color = Bg, modifier = Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().statusBarsPadding()) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 2.dp, end = 12.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onClose) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = "返回", tint = TextMain)
                    }
                    Column(Modifier.weight(1f).padding(start = 2.dp)) {
                        Text(
                            req.title,
                            color = TextMain,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            blocks.size.toString() + " 个段落 · 逐块批注后发给机枢",
                            color = TextDim,
                            fontSize = 11.sp,
                            modifier = Modifier.padding(top = 1.dp),
                        )
                    }
                }
                LazyColumn(
                    Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    itemsIndexed(blocks, key = { i, b -> i.toString() + "-" + b.text.hashCode() }) { _, block ->
                        Surface(
                            color = Card,
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(1.dp, Line),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(Modifier.padding(horizontal = 13.dp, vertical = 10.dp)) {
                                MdText(block.text, fontSize = 14.sp, lineHeight = 21.sp)
                                Row(
                                    Modifier.fillMaxWidth().padding(top = 6.dp),
                                    horizontalArrangement = Arrangement.End,
                                ) {
                                    Text(
                                        "＋ 批注",
                                        color = AccentDeep,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.Medium,
                                        modifier = Modifier.clip(RoundedCornerShape(8.dp))
                                            .clickable { target = block }
                                            .padding(horizontal = 7.dp, vertical = 4.dp),
                                    )
                                }
                            }
                        }
                    }
                }
                Surface(color = Card, border = BorderStroke(1.dp, Line)) {
                    Row(
                        Modifier.fillMaxWidth().navigationBarsPadding()
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                if (annotations.isEmpty()) "点段落右下角「批注」添加意见"
                                else "已批注 " + annotations.size + " 条",
                                color = if (annotations.isEmpty()) TextDim else TextMain,
                                fontSize = 12.sp,
                                fontWeight = if (annotations.isEmpty()) FontWeight.Normal else FontWeight.Medium,
                            )
                            if (annotations.isNotEmpty()) {
                                Text(
                                    "发给机枢会填入输入框，确认后再发送",
                                    color = TextDim,
                                    fontSize = 10.5.sp,
                                    modifier = Modifier.padding(top = 1.dp),
                                )
                            }
                        }
                        if (annotations.isNotEmpty()) {
                            Text(
                                "清空",
                                color = Danger,
                                fontSize = 12.sp,
                                modifier = Modifier.clip(RoundedCornerShape(8.dp))
                                    .clickable { annotations.clear() }
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                        }
                        JButton(
                            "发给机枢（" + annotations.size + "）",
                            enabled = annotations.isNotEmpty(),
                            small = true,
                        ) {
                            state.sendDocAnnotations(req, annotations.toList())
                            onClose()
                        }
                    }
                }
            }
        }
    }

    target?.let { block ->
        AnnotationDialog(
            block = block,
            onDismiss = { target = null },
            onConfirm = { a ->
                annotations.add(a)
                target = null
            },
        )
    }
}

@Composable
private fun AnnotationDialog(
    block: DocBlock,
    onDismiss: () -> Unit,
    onConfirm: (Annotation) -> Unit,
) {
    var quote by remember(block) { mutableStateOf(AnnotationFormat.clipQuote(block.text, 300)) }
    var note by remember(block) { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Card,
        shape = CardShape,
        title = { Text("添加批注", color = TextMain, fontSize = 17.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    value = quote,
                    onValueChange = { quote = it },
                    label = { Text("原文引用（可修改）") },
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = AccentDeep,
                        cursorColor = AccentDeep,
                    ),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it },
                    label = { Text("你的批注") },
                    placeholder = { Text("例如：这段数据过期了 / 请展开说明") },
                    minLines = 2,
                    maxLines = 5,
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = AccentDeep,
                        cursorColor = AccentDeep,
                    ),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(Annotation(quote.trim(), note.trim())) },
                enabled = note.isNotBlank(),
            ) {
                Text(
                    "添加",
                    color = if (note.isNotBlank()) AccentDeep else TextDim,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消", color = TextSub, fontSize = 13.sp) }
        },
    )
}
