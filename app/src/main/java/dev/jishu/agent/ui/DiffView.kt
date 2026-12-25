package dev.jishu.agent.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.jishu.agent.core.DiffLine
import dev.jishu.agent.core.DiffLineType
import dev.jishu.agent.core.DiffParser
import dev.jishu.agent.core.FileDiff
import dev.jishu.agent.core.Hunk
import kotlinx.coroutines.launch

private const val DIFF_FOLD_THRESHOLD = 80

private sealed class DiffRow {
    abstract val key: String
    data class FileHead(val fi: Int, val file: FileDiff) : DiffRow() {
        override val key: String get() = "fh-" + fi
    }
    data class HunkHead(val fi: Int, val hi: Int, val hunk: Hunk) : DiffRow() {
        override val key: String get() = "hh-" + fi + "-" + hi
    }
    data class LineRow(val fi: Int, val hi: Int, val li: Int, val line: DiffLine) : DiffRow() {
        override val key: String get() = "ln-" + fi + "-" + hi + "-" + li
    }
    data class Collapsed(val fi: Int, val hi: Int, val count: Int) : DiffRow() {
        override val key: String get() = "cl-" + fi + "-" + hi
    }
    data class Binary(val fi: Int) : DiffRow() {
        override val key: String get() = "bn-" + fi
    }
    data class Rename(val fi: Int, val from: String, val to: String) : DiffRow() {
        override val key: String get() = "rn-" + fi
    }
}

private fun buildDiffRows(files: List<FileDiff>, expanded: Map<String, Boolean>): List<DiffRow> {
    val rows = ArrayList<DiffRow>()
    files.forEachIndexed { fi, f ->
        rows.add(DiffRow.FileHead(fi, f))
        if (f.isBinary) rows.add(DiffRow.Binary(fi))
        if (f.isRename) rows.add(DiffRow.Rename(fi, f.oldPath, f.newPath))
        f.hunks.forEachIndexed { hi, h ->
            if (!h.synthetic) rows.add(DiffRow.HunkHead(fi, hi, h))
            val foldedKey = fi.toString() + "-" + hi
            if (h.lines.size > DIFF_FOLD_THRESHOLD && expanded[foldedKey] != true) {
                rows.add(DiffRow.Collapsed(fi, hi, h.lines.size))
            } else {
                h.lines.forEachIndexed { li, ln -> rows.add(DiffRow.LineRow(fi, hi, li, ln)) }
            }
        }
    }
    return rows
}

/**
 * 统一 diff 渲染（P3）。
 *
 * - [lazy] = true：自带 LazyColumn + 悬浮「下一处变更」按钮，用于任务审查子页。
 * - [lazy] = false：普通 Column，嵌入审批弹窗已有的垂直滚动区。
 *
 * 超过 80 行的 hunk 默认折叠，点按展开；每行独立横向滚动，适合手机窄屏看长行。
 */
@Composable
fun DiffView(
    diffText: String,
    modifier: Modifier = Modifier,
    lazy: Boolean = true,
    onCopied: (String) -> Unit = {},
) {
    val files = remember(diffText) { DiffParser.parse(diffText) }
    val expanded = remember(diffText) { mutableStateMapOf<String, Boolean>() }
    val expandedSnap = expanded.toMap()
    val rows = remember(files, expandedSnap) { buildDiffRows(files, expandedSnap) }
    if (files.isEmpty()) {
        Text("没有可显示的改动", color = TextDim, fontSize = 12.sp, modifier = modifier.padding(10.dp))
        return
    }
    if (!lazy) {
        Column(modifier.fillMaxWidth()) {
            rows.forEach { row ->
                DiffRowView(row, expanded, onCopied)
            }
        }
        return
    }
    val changeIdx = remember(rows) {
        rows.mapIndexedNotNull { i, r ->
            if (r is DiffRow.LineRow && (r.line.type == DiffLineType.ADD || r.line.type == DiffLineType.DEL)) i else null
        }
    }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var cursor by remember(diffText) { mutableStateOf(0) }
    Box(modifier) {
        LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
            itemsIndexed(rows, key = { _, r -> r.key }) { _, row ->
                DiffRowView(row, expanded, onCopied)
            }
        }
        if (changeIdx.isNotEmpty()) {
            Box(
                Modifier.align(Alignment.BottomEnd).padding(10.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(AccentDeep)
                    .clickable {
                        val target = changeIdx[cursor % changeIdx.size]
                        cursor += 1
                        scope.launch { listState.animateScrollToItem(target) }
                    }
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            ) {
                Text("下一处变更 ↓", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Medium)
            }
        }
    }
}

@Composable
private fun DiffRowView(
    row: DiffRow,
    expanded: MutableMap<String, Boolean>,
    onCopied: (String) -> Unit,
) {
    when (row) {
        is DiffRow.FileHead -> {
            val cb = LocalClipboardManager.current
            val f = row.file
            val path = f.path.ifBlank { "改动内容" }
            Row(
                Modifier.fillMaxWidth().background(CardAlt).padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Outlined.Description, null, tint = TextDim, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    path,
                    color = TextMain,
                    fontSize = 11.5.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (f.added > 0) {
                    Text("+" + f.added, color = AccentDeep, fontSize = 10.5.sp, fontFamily = FontFamily.Monospace)
                    Spacer(Modifier.width(5.dp))
                }
                if (f.removed > 0) {
                    Text("−" + f.removed, color = Danger, fontSize = 10.5.sp, fontFamily = FontFamily.Monospace)
                    Spacer(Modifier.width(5.dp))
                }
                if (f.path.isNotBlank()) {
                    Icon(
                        Icons.Outlined.ContentCopy,
                        contentDescription = "复制路径",
                        tint = TextDim,
                        modifier = Modifier.size(15.dp).clip(CircleShape)
                            .clickable {
                                cb.setText(AnnotatedString(f.path))
                                onCopied(f.path)
                            }
                            .padding(2.dp),
                    )
                }
            }
        }
        is DiffRow.HunkHead -> {
            val h = row.hunk
            Text(
                "@@ -" + h.oldStart + "," + h.oldCount + " +" + h.newStart + "," + h.newCount + " @@",
                color = TextDim,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier.fillMaxWidth().background(CardAlt.copy(alpha = 0.55f))
                    .padding(horizontal = 10.dp, vertical = 3.dp),
            )
        }
        is DiffRow.Collapsed -> {
            val k = row.fi.toString() + "-" + row.hi
            Row(
                Modifier.fillMaxWidth().background(CardAlt)
                    .clickable { expanded[k] = true }
                    .padding(horizontal = 10.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "@@ … 已折叠 " + row.count + " 行，点按展开",
                    color = AccentDeep,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
        }
        is DiffRow.Binary -> {
            Text(
                "（二进制文件，无逐行差异）",
                color = TextDim,
                fontSize = 11.sp,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 5.dp),
            )
        }
        is DiffRow.Rename -> {
            val path = if (row.from.isBlank() || row.to.isBlank()) row.to.ifBlank { row.from } else row.from + " → " + row.to
            Text(
                "重命名：" + path,
                color = TextDim,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 5.dp),
            )
        }
        is DiffRow.LineRow -> {
            val t = row.line.type
            val bg = when (t) {
                DiffLineType.ADD -> AccentSoft
                DiffLineType.DEL -> DangerSoft
                else -> Color.Transparent
            }
            val fg = when (t) {
                DiffLineType.ADD -> AccentDeep
                DiffLineType.DEL -> Danger
                DiffLineType.CTX -> TextSub
                DiffLineType.META -> TextDim
            }
            val sign = when (t) {
                DiffLineType.ADD -> "+"
                DiffLineType.DEL -> "-"
                DiffLineType.CTX -> " "
                DiffLineType.META -> ""
            }
            val num = when (t) {
                DiffLineType.ADD -> row.line.newNo
                DiffLineType.DEL -> row.line.oldNo
                DiffLineType.CTX -> row.line.newNo
                DiffLineType.META -> null
            }
            val hScroll = rememberScrollState()
            Row(
                Modifier.fillMaxWidth().background(bg).padding(vertical = 1.dp).horizontalScroll(hScroll),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    if (num != null) num.toString() else "",
                    color = TextDim.copy(alpha = 0.7f),
                    fontSize = 9.5.sp,
                    fontFamily = FontFamily.Monospace,
                    textAlign = TextAlign.End,
                    maxLines = 1,
                    modifier = Modifier.width(36.dp).padding(end = 5.dp),
                )
                Text(sign, color = fg, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                Spacer(Modifier.width(2.dp))
                Text(
                    row.line.text.ifEmpty { " " },
                    color = fg,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    lineHeight = 15.sp,
                    softWrap = false,
                    modifier = Modifier.padding(end = 14.dp),
                )
            }
        }
    }
}
