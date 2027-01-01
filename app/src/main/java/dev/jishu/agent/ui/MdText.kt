package dev.jishu.agent.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.jishu.agent.core.Markdown
import dev.jishu.agent.core.clipSpans
import dev.jishu.agent.core.graphemeCount
import dev.jishu.agent.core.graphemePrefixEnd
import dev.jishu.agent.core.msToNextGrapheme
import dev.jishu.agent.core.revealNext
import dev.jishu.agent.core.revealedGraphemes

/**
 * 把 Markdown.parse 的结果渲染成气泡里的排版。
 *
 * 排版取向：
 *  - 中文正文行高给足（22sp），段间 7dp，比「一整段大 Text」更像正常阅读的面板
 *  - 粗体用 SemiBold 而不是 Bold，浅色底上 Bold 发糊
 *  - 行内代码用浅浅的灰底 + 深绿字，不抢眼但能一眼分清「这是标识符」
 *  - 代码块/表格可横向滚，别把气泡顶宽
 */
@Composable
fun MdText(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = TextMain,
    fontSize: TextUnit = 15.sp,
    lineHeight: TextUnit = 22.sp,
    cursor: Boolean = false,
) {
    // 行距与代码字号由外层 ChatFontScale 提供（设置→外观的那两个滑块）。
    // 字号不用在这里乘：它走 LocalDensity.fontScale，.sp 换算时自动带上。
    val lineScale = LocalChatLineScale.current
    val codeScale = LocalCodeFontScale.current
    val line = if (lineScale == 1f) lineHeight else (lineHeight.value * lineScale).sp
    /*
     * 增量解析：解析器实例跨 text 变化持久，靠它把「已收口的段落」缓存下来，
     * 流式时每次 flush 只重解析末尾还在长的那一段。
     *
     * 原来这里是 `remember(text) { Markdown.parse(text) }`：流式每 40ms 换一个
     * 新 String，remember 的 key 必然失效，等于把已经吐出来的全文完整重解析一遍。
     * 一轮 3000 字 / 60 秒＝1500 次 flush，累计两百多万字符，主线程因此常驻近 20% 单核。
     *
     * 非流式（历史消息）同样安全：text 不变则 remember 不重算；即便重算，
     * Incremental 发现不是上一版的延长就整段作废，退化成一次普通 parse。
     */
    val parser = remember { Markdown.Incremental() }
    val blocks = remember(text) { parser.parse(text) }

    if (blocks.isEmpty()) {
        if (text.isNotBlank() || cursor) {
            val hit = rememberTextHitTarget()
            Text(
                if (cursor) "▍" else text,
                color = color,
                fontSize = fontSize,
                lineHeight = line,
                modifier = Modifier.textHitTarget(hit),
                onTextLayout = { hit?.layout = it },
            )
        }
        return
    }

    // 流式光标贴在最后一块正文末尾，避免它自己占一整行
    var cursorPlaced = false

    /*
     * 逐字显现（借鉴 Eta）：只在流式（cursor=true）时启用，只作用于尾部段落块。
     * 已收口的块按 key(offset) 直接整块显示（不参与动画），只有还在长的那块
     * 按字素逐个露出来——速度 36 字素/秒起步、随积压加速，追平就停。
     *
     * 【驱动节奏：算准下一个字何时出现，睡到那一刻再醒】
     * 原来用 withFrameNanos 每帧推进（120Hz 屏上 = 每秒 120 次重组），
     * 而字素出场起步只有 36/秒 —— 多出来的 84 次全是白跑，而且每次醒来
     * 都要重算 graphemePrefixEnd（BreakIterator 全量 O(n)）、重新 substring、
     * 重建 AnnotatedString（remember 的 key 含文本，必然失效）。
     * 实测四项合计 1~2ms/帧，而 120Hz 的帧预算是 8.33ms —— 这是对话页
     * 「流式时不够流畅」的主要来源（gfxinfo：掉帧 37%、Slow issue draw commands 最多）。
     *
     * 现在只睡到下一个字该出来的时刻（[msToNextGrapheme]），唤醒次数从固定 120/s
     * 降到实际出字数（36/s 起步、积压大时按同一条公式加速）。
     * **速度曲线（revealNext 的 36×(1+积压/60)）一个字都没改**，观感同前。
     *
     * 追平后直接 break（不再空转）：LaunchedEffect 的 key 里含 tailPara?.text，
     * 新文字一到就重启协程；重启时 revealOffset 相同所以 revealShown 不清零，
     * 接着从旧字数往后显。也就是说「追平 → 退出 → 新字到 → 重启继续」这一条链
     * 靠 key 变化接上，循环里不需要轮询。
     */
    var revealShown by remember { mutableFloatStateOf(0f) }   // 已显现字素数
    var revealOffset by remember { mutableStateOf(-1) }  // 当前动画段落块的 offset 身份（Int，与 MdBlock.offset 一致）
    val tailPara = blocks.lastOrNull()?.takeIf { cursor && it is Markdown.MdBlock.Para } as? Markdown.MdBlock.Para
    val revealTotal = remember(tailPara?.text) {
        if (tailPara == null) 0 else graphemeCount(tailPara.text)
    }
    LaunchedEffect(tailPara?.offset, tailPara?.text) {
        if (tailPara == null) return@LaunchedEffect
        // 换了一块（新段落开始）：动画重新从头数
        if (revealOffset != tailPara.offset) {
            revealOffset = tailPara.offset
            revealShown = 0f
        }
        var last = System.nanoTime()
        while (true) {
            val cur = revealShown.toDouble()
            val total = revealTotal
            if (cur >= total) break
            // 睡到下一个字素该出现的那一刻（下限 16ms，避免比 60Hz 还勤）
            val waitMs = msToNextGrapheme(cur, total)
            if (waitMs < 0) break
            kotlinx.coroutines.delay(waitMs)
            val now = System.nanoTime()
            // 用「实际过去的时间」推进，而不是用预算时间：delay 有抖动，
            // 用预算时间会累积误差，久了显现速度就偏快或偏慢。
            val dtMs = ((now - last) / 1_000_000L).coerceAtLeast(0L)
            last = now
            revealShown = revealNext(cur, total, dtMs).toFloat()
            if (revealShown >= total) break
        }
    }

    Column(modifier, verticalArrangement = Arrangement.spacedBy(7.dp)) {
        blocks.forEachIndexed { idx, b ->
            val isLast = idx == blocks.lastIndex
            val tail = if (isLast && cursor && b is Markdown.MdBlock.Para) " ▍" else ""
            if (tail.isNotEmpty()) cursorPlaced = true
            // 本块的显现上限（字符数）；-1 = 不限（非尾部块 / 非流式）
            val revealChars = if (b === tailPara) {
                graphemePrefixEnd(b.text, revealedGraphemes(revealShown.toDouble()))
            } else -1

            // 块级复用（借鉴 Eta）：按源码偏移做 key，已收口的块身份不变、
            // 流式追加时 Compose 直接跳过它们的重组，只有尾部还在长的那块重画。
            // 前面几个块的 remember（spans 的 AnnotatedString）也因此能保留下来。
            key(b.offset) {
            when (b) {
                is Markdown.MdBlock.Para -> ParaText(b, color, fontSize, line, tail, revealChars)

                is Markdown.MdBlock.Heading -> {
                    val size = when (b.level) {
                        1 -> 18.sp
                        2 -> 16.sp
                        else -> 15.sp
                    }
                    val hit = rememberTextHitTarget()
                    Text(
                        spans(b.text, b.spans, color, size, FontWeight.Bold),
                        color = color,
                        fontSize = size,
                        lineHeight = size * 1.45f,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .padding(top = if (idx == 0) 0.dp else 3.dp)
                            .textHitTarget(hit),
                        onTextLayout = { hit?.layout = it },
                    )
                }

                is Markdown.MdBlock.Item -> Row(Modifier.fillMaxWidth()) {
                    val markerHit = rememberTextHitTarget()
                    Text(
                        b.marker,
                        color = TextSub,
                        fontSize = fontSize,
                        lineHeight = line,
                        modifier = Modifier
                            .padding(start = (b.depth * 12).dp)
                            .width(if (b.marker.length > 2) 26.dp else 18.dp)
                            .textHitTarget(markerHit),
                        onTextLayout = { markerHit?.layout = it },
                    )
                    Box(modifier = Modifier.weight(1f)) {
                        val itemHit = rememberTextHitTarget()
                        Text(
                            spans(b.text, b.spans, color, fontSize, FontWeight.SemiBold),
                            color = color,
                            fontSize = fontSize,
                            lineHeight = line,
                            modifier = Modifier.fillMaxWidth().textHitTarget(itemHit),
                            onTextLayout = { itemHit?.layout = it },
                        )
                    }
                }

                is Markdown.MdBlock.Quote -> Row(Modifier.fillMaxWidth().padding(vertical = 1.dp)) {
                    Box(Modifier.width(3.dp).height(if (b.text.length > 40) 40.dp else 20.dp).background(Accent.copy(alpha = 0.35f)))
                    Box(modifier = Modifier.weight(1f)) {
                        val quoteHit = rememberTextHitTarget()
                        Text(
                            spans(b.text, b.spans, TextSub, fontSize, FontWeight.SemiBold),
                            color = TextSub,
                            fontSize = fontSize,
                            lineHeight = line,
                            modifier = Modifier.fillMaxWidth().padding(start = 9.dp).textHitTarget(quoteHit),
                            onTextLayout = { quoteHit?.layout = it },
                        )
                    }
                }

                is Markdown.MdBlock.Code -> CodeBox(b.lang, b.code)

                is Markdown.MdBlock.Table -> TableBox(b.lines)

                is Markdown.MdBlock.Rule -> Box(
                    Modifier.fillMaxWidth().padding(vertical = 3.dp).height(1.dp).background(Line),
                )
            }
            }
        }

        // 最后一块是代码/表格这类不能挂光标时，单独补一个
        if (cursor && !cursorPlaced) {
            Text("▍", color = Accent, fontSize = fontSize, lineHeight = line)
        }
    }
}

/**
 * 段落正文。
 *
 * @param revealChars 逐字显现的字符上限：-1 = 整块全显；>=0 = 只显示到第 revealChars 个字符。
 *        只有「正在流式的最尾段」会传非负值，已收口的块永远 -1（整块直接画，不参与动画）。
 */
@Composable
private fun ParaText(
    b: Markdown.MdBlock.Para,
    color: Color,
    fontSize: TextUnit,
    lineHeight: TextUnit,
    tail: String,
    revealChars: Int = -1,
) {
    // 裁剪在这里做：文本截到 revealChars，spans 区间也跟着裁到同一上限——
    // 不裁的话 addStyle 的区间会超出截短后的文本长度，直接抛越界异常。
    val shownText = if (revealChars in 0 until b.text.length) b.text.substring(0, revealChars) else b.text
    val shownSpans = if (revealChars in 0 until b.text.length) dev.jishu.agent.core.clipSpans(b.spans, revealChars) else b.spans
    val hit = rememberTextHitTarget()
    Text(
        spans(shownText, shownSpans, color, fontSize, FontWeight.SemiBold, tail),
        color = color,
        fontSize = fontSize,
        lineHeight = lineHeight,
        modifier = Modifier.textHitTarget(hit),
        onTextLayout = { hit?.layout = it },
    )
}

/**
 * 代码块，右上角带独立复制按钮。
 *
 * 为什么需要：整条消息的长按复制拿的是「整段回答」（说明文字 + 所有代码块），
 * 而用户看代码时的真实意图几乎总是「只复制这段代码」。没有这个按钮，
 * 就只能复制到一大段夹着解释的文字，还得自己从里面抠。
 *
 * 复制反馈就地显示「已复制」并在 1.5 秒后恢复，不占用全局提示条——
 * 代码块可能一次出现好几个，用全局 notice 会互相覆盖。
 */
@Composable
private fun CodeBox(lang: String, code: String) {
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    // 代码字号滑块（设置→外观）：在对话字号之上再叠乘的一档（见下面字号注释）
    val codeScale = LocalCodeFontScale.current
    var copied by remember(code) { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            kotlinx.coroutines.delay(1500)
            copied = false
        }
    }

    Box(
        Modifier
            .fillMaxWidth()
            .background(CardAlt, ChipShape)
            .padding(start = 12.dp, end = 8.dp, top = 8.dp, bottom = 10.dp),
    ) {
        Column(Modifier.padding(end = 44.dp)) {
            if (lang.isNotBlank()) {
                val langHit = rememberTextHitTarget()
                Text(
                    lang.lowercase(),
                    color = TextDim,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.padding(bottom = 5.dp).textHitTarget(langHit),
                    onTextLayout = { langHit?.layout = it },
                )
            }
            // 代码块也改折行：早先 softWrap=false + horizontalScroll，超宽代码/日志被截断、
            // 要左右滑才看全(和表格一个毛病)。现直接软换行，长行折起来不用滑；
            // 去掉 horizontalScroll 后 Text 不再被裹进横向滚动容器，外层长按也能选中。
            //
            // 字号乘 codeScale（设置→外观「代码字号」）。注意实际大小是
            // 13sp × codeScale × 对话字号：外层 ChatFontScale 已把对话字号
            // 乘进 LocalDensity.fontScale，.sp 换算时自动带上。主题页预览
            // 小样不在那层密度里，必须手动把两项都乘上才与这里同口径。
            val codeHit = rememberTextHitTarget()
            Text(
                code,
                color = TextMain,
                fontSize = 13.sp * codeScale,
                lineHeight = 18.sp * codeScale,
                fontFamily = FontFamily.Monospace,
                softWrap = true,
                modifier = Modifier.textHitTarget(codeHit),
                onTextLayout = { codeHit?.layout = it },
            )
        }
        // 复制按钮固定右上角，不随代码长度移动
        Box(
            Modifier
                .align(Alignment.TopEnd)
                .clip(ChipShape)
                .clickable {
                    clipboard.setText(androidx.compose.ui.text.AnnotatedString(code))
                    copied = true
                }
                .padding(horizontal = 8.dp, vertical = 5.dp),
        ) {
            Text(
                if (copied) "已复制" else "复制",
                color = if (copied) Accent else TextSub,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

@Composable
private fun TableBox(lines: List<String>) {
    // 表格是等宽文本，跟着「代码字号」一起缩放（同一档阅读参数）
    val codeScale = LocalCodeFontScale.current
    // 去掉 |---|:--:| 这种分隔行，它只有排版意义，没有信息量
    val rows = lines.filterNot { row ->
        val body = row.replace("|", "").replace(" ", "").replace(":", "").replace("-", "")
        row.contains("-") && body.isEmpty()
    }.map { row ->
        // 拆成单元格：去首尾 | 再按 | 切。真表格才能列对齐、长内容换行，
        // 早先直接把整行当等宽文本渲染，列对不齐且超宽要左右滑(用户反馈)。
        row.trim().removePrefix("|").removeSuffix("|").split("|").map { it.trim() }
    }
    if (rows.isEmpty()) return
    val cols = rows.maxOf { it.size }.coerceAtLeast(1)
    Column(
        Modifier
            .fillMaxWidth()
            .background(CardAlt, ChipShape)
            .padding(horizontal = 11.dp, vertical = 4.dp),
    ) {
        rows.forEachIndexed { i, cells ->
            // 每列 weight 均分屏宽：列等宽即对齐，长内容 softWrap 换行，不用左右滑。
            // 行间加分隔线 + 上下留白：原来只有表头下有一条线，多行单元格各自
            // 换行时看不出哪几行属于同一条记录（真机截图图三图四）。
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 5.dp),
            ) {
                (0 until cols).forEach { c ->
                    val cellHit = rememberTextHitTarget()
                    Text(
                        cells.getOrElse(c) { "" },
                        color = if (i == 0) TextMain else TextSub,
                        fontSize = 11.sp * codeScale,
                        lineHeight = 16.sp * codeScale,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = if (i == 0) FontWeight.SemiBold else FontWeight.Normal,
                        softWrap = true,
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 3.dp)
                            .textHitTarget(cellHit),
                        onTextLayout = { cellHit?.layout = it },
                    )
                }
            }
            if (i < rows.size - 1) {
                // 表头下用实线、数据行间用淡一档的线：分界清楚但不抢内容
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(if (i == 0) Line else Line.copy(alpha = 0.55f)),
                )
            }
        }
    }
}

/**
 * 把纯文本 + 区间样式拼成 AnnotatedString。
 *
 * 必须 remember：这个函数在每条可见消息的每个块上都会被调一次，而
 * buildAnnotatedString 每次都会造一个全新的 AnnotatedString（内部含 ParcelableSpan 数组）。
 * 不缓存的话，列表每重组一次就凭空多出几十个对象——实测空闲时堆稳定在 12MB 不涨，
 * 却每 4 秒回收 13MB，约 3.25MB/s 的纯分配 churn，GC total 每次 125~150ms。
 *
 * 缓存键必须包含全部会影响结果的输入：文本、区间、颜色、字号、粗体权重、尾随光标。
 * 漏掉任何一个都会渲染出错（比如切换主题后仍用旧颜色）。
 */
@Composable
private fun spans(
    text: String,
    list: List<Markdown.MdSpan>,
    color: Color,
    fontSize: TextUnit,
    boldWeight: FontWeight,
    tail: String = "",
): AnnotatedString {
    // buildAnnotatedString 的 lambda 不是 @Composable 上下文，先把当前主题色取到局部再进 lambda
    val dim = TextDim
    // 行内代码**不能**设 SpanStyle.background：Compose 把 span 背景画在选中高亮之上，
    // 于是被选中的行内代码段会被自己的底色盖掉高亮，看着像「没选中、不显示亮条」
    // （用户实测的 bug）。改用等宽 + 深绿 + 稍粗字重来区分，选中高亮就能正常盖上。
    val deep = AccentDeep
    // 主题色也在键里：换主题/换角色配色时 dim、deep 会变，不带上就会沿用旧 SpanStyle
    return remember(text, list, color, fontSize, boldWeight, tail, dim, deep) {
        buildAnnotatedString {
            append(text)
            if (tail.isNotEmpty()) append(tail)
            list.forEach { s ->
                val end = s.end.coerceAtMost(text.length)
                if (s.start >= end) return@forEach
                val style = when (s.inline) {
                    Markdown.Inline.Bold -> SpanStyle(fontWeight = boldWeight, color = color)
                    Markdown.Inline.Italic -> SpanStyle(fontStyle = FontStyle.Italic)
                    Markdown.Inline.Strike -> SpanStyle(
                        textDecoration = TextDecoration.LineThrough,
                        color = dim,
                    )
                    Markdown.Inline.Code -> SpanStyle(
                        fontFamily = FontFamily.Monospace,
                        fontSize = fontSize * 0.92f,
                        fontWeight = FontWeight.Medium,
                        color = deep,
                    )
                }
                addStyle(style, s.start, end)
            }
        }
    }
}
