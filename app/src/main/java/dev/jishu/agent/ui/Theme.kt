package dev.jishu.agent.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import dev.jishu.agent.core.sanitizeCountInput
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/* ============================================================
 * 机枢设计系统 · ColorOS 取向的浅色体系
 *  - 灰底 + 白卡：层次靠色块和极淡描边，不用阴影
 *  - 单一强调色（绿），只用于主操作与选中态
 *  - 圆角：卡片 18 / 控件 14 / 徽标 8 / 胶囊 999
 *  - 字号阶梯：24 / 15 / 14 / 12 / 11 / 10
 * ============================================================ */

// ---------- 色板（@Composable getter 读当前主题：UI 文件里 Accent/Card 等引用一行不用改） ----------
@get:Composable val Bg: Color get() = LocalJiShuColors.current.bg
@get:Composable val Card: Color get() = LocalJiShuColors.current.card
@get:Composable val CardAlt: Color get() = LocalJiShuColors.current.cardAlt
@get:Composable val Accent: Color get() = LocalJiShuColors.current.accent
@get:Composable val AccentSoft: Color get() = LocalJiShuColors.current.accentSoft
@get:Composable val AccentDeep: Color get() = LocalJiShuColors.current.accentDeep
@get:Composable val TextMain: Color get() = LocalJiShuColors.current.textMain
@get:Composable val TextSub: Color get() = LocalJiShuColors.current.textSub
@get:Composable val TextDim: Color get() = LocalJiShuColors.current.textDim
@get:Composable val Line: Color get() = LocalJiShuColors.current.line
@get:Composable val Warn: Color get() = LocalJiShuColors.current.warn
@get:Composable val WarnSoft: Color get() = LocalJiShuColors.current.warnSoft
@get:Composable val Danger: Color get() = LocalJiShuColors.current.danger
@get:Composable val DangerSoft: Color get() = LocalJiShuColors.current.dangerSoft

// ---------- 形状（@Composable getter 读当前主题的圆角） ----------
@get:Composable val CardShape get() = RoundedCornerShape(LocalJiShuColors.current.cardRadius)
// 聊天气泡：ColorOS 用四角对称的大圆角，不做「出气口」小尖角
@get:Composable val BubbleShape get() = RoundedCornerShape(LocalJiShuColors.current.bubbleRadius)
@get:Composable val FieldShape get() = RoundedCornerShape(LocalJiShuColors.current.fieldRadius)
@get:Composable val ChipShape get() = RoundedCornerShape(LocalJiShuColors.current.chipRadius)
@get:Composable val ButtonShape get() = RoundedCornerShape(LocalJiShuColors.current.buttonRadius)

@Composable
fun JiShuTheme(
    colors: JiShuColors = LocalJiShuColors.current,
    fontScale: Float = 1f,
    content: @Composable () -> Unit,
) {
    // scheme 现取当前色板：Material3 组件（Button/Switch 默认色）也跟着主题走
    val scheme = lightColorScheme(
        primary = colors.accent,
        onPrimary = Color.White,
        primaryContainer = colors.accentSoft,
        onPrimaryContainer = colors.accentDeep,
        secondary = colors.accentDeep,
        background = colors.bg,
        onBackground = colors.textMain,
        surface = colors.card,
        onSurface = colors.textMain,
        surfaceVariant = colors.cardAlt,
        onSurfaceVariant = colors.textSub,
        outline = colors.line,
        error = colors.danger,
        onError = Color.White,
    )
    // fontScale 只缩放 sp 文字、不动 dp：改 LocalDensity 的 fontScale，
    // 几百处字号无需逐个乘系数，滑块一拖全局生效。
    androidx.compose.runtime.CompositionLocalProvider(
        LocalJiShuColors provides colors,
        androidx.compose.ui.platform.LocalDensity provides object : androidx.compose.ui.unit.Density {
            override val density: Float = androidx.compose.ui.platform.LocalDensity.current.density
            override val fontScale: Float = fontScale
        },
    ) {
        MaterialTheme(colorScheme = scheme) {
            Surface(color = colors.bg, modifier = Modifier.fillMaxSize()) { content() }
        }
    }
}

/* ---------------- 页面标题 ---------------- */

@Composable
fun JHeader(
    title: String,
    subtitle: String? = null,
    subtitleColor: Color = TextDim,
    leading: @Composable (() -> Unit)? = null,
    titleTrailing: @Composable RowScope.() -> Unit = {},
    subtitleTrailing: @Composable RowScope.() -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
) {
    Row(
        Modifier
            .fillMaxWidth()
            // 不透明底色：LazyColumn 的卡片会滚到标题区下方，透明时两者文字直接叠在一起
            .background(Bg)
            .padding(start = if (leading != null) 8.dp else 20.dp, end = 12.dp, top = 16.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leading?.invoke()
        Column(Modifier.weight(1f)) {
            // 标题行只放标题 + 主操作 chip。24sp 大字后面如果紧跟两个 chip，
            // 实测在 591px 宽的屏上会把三者挤成一条，右侧按钮再压上来就局促了。
            // 标题与 chip 按基线对齐：原来用 CenterVertically，24sp 大字和 28dp 高的
            // chip 各自居中会让上沿参差不齐（实测截图里 chip 顶比标题高出一截）。
            //
            // 标题不设 weight、chip 设 weight(1f, fill=false)：
            // 原先是反过来的（标题 weight(1f, fill=false)），chip 只有 widthIn(max=130.dp)。
            // 绑了子模型后 chip 文案变成「buddy · qwenwork/…」≈130dp，两个 chip 一起把
            // 行内剩余空间吃光，标题被压到不足一个字宽，「对话」竖排成两行（实测截图）。
            // weight 让 chip 拿剩余空间但 fill=false 不强制撑满：短文案时 chip 收缩到内容宽，
            // 标题仍是自然宽度；长文案时 chip 在 130dp 上限内截断，标题寸土不失。
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    title,
                    color = TextMain,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.3.sp,
                    // 底部留 2dp，让文字基线略高于 chip 下沿，视觉上齐平
                    modifier = Modifier.padding(bottom = 2.dp),
                )
                Spacer(Modifier.width(12.dp))
                titleTrailing()
            }
            if (!subtitle.isNullOrBlank()) {
                // 副标题独占一行（chip 已回到标题行）。这里刻意不给 weight：
                // 上一版加了 weight(1f)，chip 占宽后把副标题压到不足一行，开头字被 Ellipsis 裁掉。
                Row(
                    Modifier.padding(top = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        subtitle,
                        color = subtitleColor,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        // 副标题拿剩余空间并吸收收缩：Row 里非 weight 的元素先按自然宽测量，
                        // weight 元素拿剩下的。所以右侧的余额 / 用量数字会先拿到自己的完整宽度，
                        // 不会被挤窄——实测截图里「92.05M」被挤成两行，就是因为这里没给 weight，
                        // 而右侧两个 Text 又没设 maxLines，三方互相抢宽谁都不肯让。
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    // 让出一段空隙：余额要落在「模型 chip」的下方，
                    // 紧贴文案会读成「第 3 轮 · ¥10.39」的一整句，且位置对不上 chip。
                    Spacer(Modifier.width(34.dp))
                    subtitleTrailing()
                }
            }
        }
        actions()
    }
}

/* ---------------- 容器 ---------------- */

@Composable
fun JCard(
    modifier: Modifier = Modifier,
    pad: Dp = 16.dp,
    bg: Color = Card,
    border: Color = Line,
    gap: Dp = 10.dp,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier),
        shape = CardShape,
        color = bg,
        border = BorderStroke(1.dp, border),
    ) {
        Column(
            Modifier.padding(pad),
            verticalArrangement = Arrangement.spacedBy(gap),
            content = content,
        )
    }
}

/** 卡片内的小标题 */
@Composable
fun JCardTitle(text: String, trailing: @Composable (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(text, color = TextMain, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        trailing?.invoke()
    }
}

@Composable
fun JRawLabel(text: String) {
    Text(text, color = TextMain, fontSize = 13.sp, fontWeight = FontWeight.Medium)
}

@Composable
fun JHint(text: String) {
    Text(text, color = TextDim, fontSize = 11.sp, lineHeight = 16.sp)
}

@Composable
fun JMonoHint(text: String, color: Color = TextDim, modifier: Modifier = Modifier, singleLine: Boolean = false) {
    Text(
        text,
        color = color,
        fontSize = 10.sp,
        lineHeight = 15.sp,
        fontFamily = FontFamily.Monospace,
        modifier = modifier,
        // 列表里一行元信息跟着数据变长（运行次数、时间），需要它自己省略而不是挤走右侧按钮
        maxLines = if (singleLine) 1 else Int.MAX_VALUE,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
fun JDivider(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().size(height = 1.dp, width = 0.dp).background(Line))
}

/* ---------------- 按钮 ---------------- */

enum class JBtn { Primary, Secondary, Ghost, Danger }

@Composable
fun JButton(
    text: String,
    modifier: Modifier = Modifier,
    kind: JBtn = JBtn.Primary,
    enabled: Boolean = true,
    small: Boolean = false,
    onClick: () -> Unit,
) {
    val (container, content) = when (kind) {
        JBtn.Primary -> Accent to Color.White
        JBtn.Secondary -> AccentSoft to AccentDeep
        JBtn.Ghost -> CardAlt to TextSub
        JBtn.Danger -> DangerSoft to Danger
    }
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier,
        shape = ButtonShape,
        contentPadding = androidx.compose.foundation.layout.PaddingValues(
            horizontal = if (small) 16.dp else 24.dp,
            vertical = if (small) 8.dp else 12.dp,
        ),
        colors = ButtonDefaults.buttonColors(
            containerColor = container,
            contentColor = content,
            disabledContainerColor = CardAlt,
            disabledContentColor = TextDim,
        ),
    ) {
        Text(
            text,
            fontSize = if (small) 12.sp else 14.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
fun JIconButton(
    icon: ImageVector,
    desc: String,
    modifier: Modifier = Modifier,
    tint: Color = TextSub,
    bg: Color = Card,
    border: Color = Line,
    onClick: () -> Unit,
) {
    Surface(shape = RoundedCornerShape(999.dp), color = bg, border = BorderStroke(1.dp, border), modifier = modifier) {
        IconButton(onClick = onClick, modifier = Modifier.size(38.dp)) {
            Icon(icon, contentDescription = desc, tint = tint, modifier = Modifier.size(18.dp))
        }
    }
}

/* ---------------- 输入 ---------------- */

@Composable
fun JField(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    placeholder: String = "",
    password: Boolean = false,
    number: Boolean = false,
    singleLine: Boolean = true,
    maxLines: Int = 1,
    modifier: Modifier = Modifier,
    fill: Color = CardAlt,
) {
    Column(modifier.fillMaxWidth()) {
        Text(label, color = TextSub, fontSize = 12.sp, fontWeight = FontWeight.Medium)
        OutlinedTextField(
            value = value,
            // 数字框在入口就过滤：只留数字与 k/m/万 倍率。
            // 以前不过滤，用户填 "128k"（提示里就是这么写的）能存进 state，
            // 但保存时 toIntOrNull() 解析失败回落成「自动」，表现为「填了存不住」。
            // 过滤 + parseCount 两头发力：输入时就拿不到非法字符，保存时又认得倍率。
            onValueChange = { onChange(if (number) sanitizeCountInput(it) else it) },
            modifier = Modifier.fillMaxWidth().padding(top = 5.dp),
            placeholder = { Text(placeholder, fontSize = 13.sp, color = TextDim) },
            singleLine = singleLine,
            maxLines = maxLines,
            shape = FieldShape,
            textStyle = androidx.compose.ui.text.TextStyle(fontSize = 14.sp, color = TextMain),
            visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = KeyboardOptions(
                keyboardType = if (number) KeyboardType.Number else KeyboardType.Text
            ),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = fill,
                unfocusedContainerColor = fill,
                focusedBorderColor = Accent,
                unfocusedBorderColor = Line,
                cursorColor = Accent,
            ),
        )
    }
}

/* ---------------- 其它小组件 ---------------- */

@Composable
fun JChip(text: String, fg: Color, bg: Color, onClick: (() -> Unit)? = null) {
    Surface(
        shape = ChipShape,
        color = bg,
        modifier = if (onClick != null) Modifier.clickable { onClick() } else Modifier,
    ) {
        Text(
            text,
            color = fg,
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
        )
    }
}

/* ---------------- 胶囊选择器 ---------------- */
/**
 * 单选胶囊：预设主题/档位这类「平级中选一个」的场景统一用它。
 * 不用 JButton —— 按钮有边框和高度差，一排铺开时像四个操作而不是四个选项。
 */
@Composable
fun JPill(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val fg = if (selected) Color.White else TextSub
    val bg = if (selected) Accent else CardAlt
    Surface(
        modifier = modifier.clickable { onClick() },
        shape = RoundedCornerShape(999.dp),
        color = bg,
        border = if (selected) null else BorderStroke(1.dp, Line),
    ) {
        Box(
            Modifier
                .heightIn(min = 34.dp)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text,
                color = fg,
                fontSize = 12.sp,
                fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/* ---------------- 自定义滑块行 ---------------- */
/**
 * 滑块行：标题 / 轨道 / 当前值。
 * 不用 material3 的 Slider —— 它自带 48dp 触摸高度 + 上下留白，一排放 4 个会把卡片撑得稀松，
 * 而且拇指是默认的紫色调体系里的样式，和这里「实心绿轨道 + 白底圆环拇指」不一致。
 * 轨道自己做：6dp 圆头轨道 + 主色进度段 + 9dp 拇指；整行 30dp 可点可拖。
 */
@Composable
fun JRangeRow(
    title: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
    valueText: String = "%.2f×".format(value),
) {
    val fmt = valueText
    val accent = Accent
    val track = Line
    val thumbRing = Card
    val span = (valueRange.endInclusive - valueRange.start).let { if (it == 0f) 1f else it }
    val frac = ((value - valueRange.start) / span).coerceIn(0f, 1f)

    Column(Modifier.fillMaxWidth().padding(top = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, color = TextMain, fontSize = 13.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
            Text(
                fmt,
                color = accent,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier
                    .background(AccentSoft, RoundedCornerShape(8.dp))
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            )
        }
        Box(
            Modifier
                .fillMaxWidth()
                .height(30.dp)
                .pointerInput(valueRange, span) {
                    fun emit(x: Float) {
                        val f = (x / size.width.toFloat()).coerceIn(0f, 1f)
                        val v = valueRange.start + f * span
                        // 保留两位，避免 0.30000004 这类浮点尾巴反复触发重组
                        onChange(Math.round(v * 100f) / 100f)
                    }
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        emit(down.position.x)
                        down.consume()
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) break
                            emit(change.position.x)
                            change.consume()
                        }
                    }
                }
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val trackH = 6.dp.toPx()
                val cy = size.height / 2f
                val r = trackH / 2f
                drawRoundRect(
                    color = track,
                    topLeft = Offset(0f, cy - r),
                    size = Size(size.width, trackH),
                    cornerRadius = CornerRadius(r, r),
                )
                val fillW = (size.width * frac).coerceAtLeast(trackH)
                drawRoundRect(
                    color = accent,
                    topLeft = Offset(0f, cy - r),
                    size = Size(fillW, trackH),
                    cornerRadius = CornerRadius(r, r),
                )
                val tr = 9.dp.toPx()
                val cx = (size.width * frac).coerceIn(tr, size.width - tr)
                drawCircle(thumbRing, radius = tr, center = Offset(cx, cy))
                drawCircle(accent, radius = tr, center = Offset(cx, cy), style = Stroke(width = 2.dp.toPx()))
            }
        }
    }
}

@Composable
fun JSwitchRow(
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    accent: Color = Accent,
) {
    // 垂直 9dp 与 JNavRow / JListRow 对齐：三种行混排时节奏才一致
    Row(Modifier.fillMaxWidth().padding(vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            if (title.isNotEmpty()) {
                Text(title, color = TextMain, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            }
            if (subtitle != null) {
                Text(subtitle, color = TextDim, fontSize = 11.sp, modifier = Modifier.padding(top = 2.dp))
            }
        }
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = accent,
                checkedBorderColor = accent,
                uncheckedThumbColor = Color.White,
                uncheckedTrackColor = Color(0xFFDCE0E5),
                uncheckedBorderColor = Color(0xFFDCE0E5),
            ),
        )
    }
}

@Composable
fun JStat(value: String, label: String, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = CardShape,
        color = Card,
        border = BorderStroke(1.dp, Line),
    ) {
        Column(
            // 固定最小高度 + 上下对称内边距：数值位数变化（52 / 128000）时卡片不会跳，
            // 数字与标签之间留足 5dp——原来只有 2dp，两位数字就已经贴到一起了。
            Modifier
                .heightIn(min = 68.dp)
                .padding(horizontal = 6.dp, vertical = 12.dp)
                .fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                value,
                color = TextMain,
                fontSize = 21.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                label,
                color = TextDim,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 5.dp),
            )
        }
    }
}

/* ============================================================
 * 三种标准行：所有页面的「一条设置项」都应该是这三种之一。
 *
 * 之前设置页、能力页各写一套（MenuRow 用 12.5/10.5sp，JListRow 用 13/11sp，
 * 间距 8dp 与 9dp 混用），同一个 App 里两套行样式，扫读时节奏对不上。
 * 这里把参数定死在一处：标题 13sp Medium、副标题 11sp、行高 9dp。
 * ============================================================ */

/** 可点行：标题 + 说明 + 右箭头。箭头是「这一行能点」的唯一视觉信号。 */
@Composable
fun JNavRow(
    title: String,
    subtitle: String? = null,
    enabled: Boolean = true,
    trailing: @Composable (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (enabled) Modifier.clickable { onClick() } else Modifier)
            .padding(vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                color = if (enabled) TextMain else TextDim,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    subtitle,
                    color = TextDim,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        if (trailing != null) {
            Box(Modifier.padding(start = 10.dp)) { trailing() }
        } else if (enabled) {
            Icon(
                Icons.Filled.ChevronRight,
                null,
                tint = TextDim,
                modifier = Modifier.padding(start = 6.dp).size(16.dp),
            )
        }
    }
}

/** 说明行：只描述事实，不可点。标题比可点行淡一档，避免看起来像按钮。 */
@Composable
fun JInfoRow(title: String, subtitle: String? = null) {
    Row(Modifier.fillMaxWidth().padding(vertical = 7.dp)) {
        Column(Modifier.weight(1f)) {
            Text(title, color = TextSub, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
            if (!subtitle.isNullOrBlank()) {
                Text(
                    subtitle,
                    color = TextDim,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
    }
}

/** 列表行：白底、极淡分隔，用于设置/工具/技能 */
@Composable
fun JListRow(
    title: String,
    subtitle: String? = null,
    trailing: @Composable (() -> Unit)? = null,
    titleMono: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier)
            .padding(vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                color = TextMain,
                fontSize = 13.sp,
                fontWeight = if (titleMono) FontWeight.SemiBold else FontWeight.Medium,
                fontFamily = if (titleMono) FontFamily.Monospace else FontFamily.Default,
            )
            if (subtitle != null) {
                Text(
                    subtitle,
                    color = TextDim,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        if (trailing != null) {
            Box(Modifier.padding(start = 10.dp)) { trailing() }
        }
    }
}

/** 分组标题（间距留白 + 小号灰字，ColorOS 的 section label） */
@Composable
fun JGroupLabel(text: String) {
    Text(
        text,
        color = TextSub,
        fontSize = 12.sp,
        fontWeight = FontWeight.Medium,
        modifier = Modifier.padding(start = 6.dp, top = 4.dp, bottom = 0.dp),
    )
}

/* ============================================================
 * 可配置主题（模块六·自由配色）
 *  把原先硬编码的色板/圆角收进 JiShuColors，经 LocalJiShuColors 下发。
 *  顶层 val 改成 getter 读 current，所以 8 个 UI 文件里的 Accent/Card/BubbleShape
 *  等引用一行不用改，就自动跟随用户选的主题。
 * ============================================================ */

data class JiShuColors(
    val dark: Boolean = false,
    val bg: Color = Color(0xFFEEF0F3),
    val card: Color = Color(0xFFFFFFFF),
    val cardAlt: Color = Color(0xFFF5F7F9),
    val accent: Color = Color(0xFF00A870),
    val accentSoft: Color = Color(0xFFE6F6F0),
    val accentDeep: Color = Color(0xFF007E57),
    val textMain: Color = Color(0xFF16181D),
    val textSub: Color = Color(0xFF6B7280),
    val textDim: Color = Color(0xFF9AA1AA),
    val line: Color = Color(0xFFEDEFF2),
    val warn: Color = Color(0xFFE07C00),
    val warnSoft: Color = Color(0xFFFFF3E3),
    val danger: Color = Color(0xFFDB4A44),
    val dangerSoft: Color = Color(0xFFFCECEB),
    val cardRadius: Dp = 18.dp,
    val bubbleRadius: Dp = 20.dp,
    val fieldRadius: Dp = 14.dp,
    val chipRadius: Dp = 8.dp,
    val buttonRadius: Dp = 14.dp,
)

/** 由「明暗 + 主色 + 圆角缩放」派生出一整套色板与圆角。 */
fun jiShuColors(dark: Boolean, accent: Color, radiusScale: Float): JiShuColors {
    // 底色从 F4F5F7 加深到 EEF0F3：原来白卡(F4F5F7 底上)对比差只有 5，
    // 实测截图里助手气泡几乎看不出来，像是纯文本流。加深后白卡才有"卡片"感。
    val bg = if (dark) Color(0xFF14161A) else Color(0xFFEEF0F3)
    val card = if (dark) Color(0xFF1E2126) else Color(0xFFFFFFFF)
    val cardAlt = if (dark) Color(0xFF262A31) else Color(0xFFF5F7F9)
    val textMain = if (dark) Color(0xFFECEEF1) else Color(0xFF16181D)
    val textSub = if (dark) Color(0xFF9AA1AA) else Color(0xFF6B7280)
    val textDim = if (dark) Color(0xFF6B7280) else Color(0xFF9AA1AA)
    val line = if (dark) Color(0xFF2E3238) else Color(0xFFEDEFF2)
    // 主色派生：soft = 主色兑到底色（很浅的底），deep = 主色向黑/白收 22%
    val accentSoft = androidx.compose.ui.graphics.lerp(accent, if (dark) card else Color.White, 0.88f)
    val accentDeep = androidx.compose.ui.graphics.lerp(accent, if (dark) Color.White else Color.Black, 0.22f)
    val warn = if (dark) Color(0xFFE08A20) else Color(0xFFE07C00)
    val warnSoft = if (dark) Color(0xFF3A2E18) else Color(0xFFFFF3E3)
    val danger = if (dark) Color(0xFFE85B55) else Color(0xFFDB4A44)
    val dangerSoft = if (dark) Color(0xFF3A2220) else Color(0xFFFCECEB)
    fun r(base: Float) = (base * radiusScale).coerceIn(4f, 40f).dp
    return JiShuColors(
        dark = dark, bg = bg, card = card, cardAlt = cardAlt,
        accent = accent, accentSoft = accentSoft, accentDeep = accentDeep,
        textMain = textMain, textSub = textSub, textDim = textDim, line = line,
        warn = warn, warnSoft = warnSoft, danger = danger, dangerSoft = dangerSoft,
        cardRadius = r(18f), bubbleRadius = r(20f), fieldRadius = r(14f),
        chipRadius = r(8f), buttonRadius = r(14f),
    )
}

val LocalJiShuColors = androidx.compose.runtime.staticCompositionLocalOf { jiShuColors(false, Color(0xFF00A870), 1f) }

/* 主题配置（模块六）：纯数据，AppState 持有并持久化到 Prefs */
data class ThemeConfig(
    val dark: Boolean = false,
    val accentArgb: Int = 0xFF00A870.toInt(),
    val radiusScale: Float = 1f,
    val fontScale: Float = 1f,
    val lineHeightScale: Float = 1f,
    val codeFontScale: Float = 1f,
)
