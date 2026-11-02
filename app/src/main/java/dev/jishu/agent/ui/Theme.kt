package dev.jishu.agent.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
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
    actions: @Composable RowScope.() -> Unit = {},
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = if (leading != null) 8.dp else 20.dp, end = 12.dp, top = 16.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leading?.invoke()
        Column(Modifier.weight(1f)) {
            // 标题与 titleTrailing（余额 / 模型 / 思考 chip）同一行，垂直居中对齐：
            // chip 有固定行高，按底边对齐会显得下沉；居中时文字与 chip 视觉重心一致。
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    title,
                    color = TextMain,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.3.sp,
                )
                Spacer(Modifier.width(10.dp))
                titleTrailing()
            }
            if (!subtitle.isNullOrBlank()) {
                Text(
                    subtitle,
                    color = subtitleColor,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    modifier = Modifier.padding(top = 3.dp),
                )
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
            onValueChange = onChange,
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

@Composable
fun JSwitchRow(
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    accent: Color = Accent,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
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
            Modifier.padding(vertical = 14.dp).fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(value, color = TextMain, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Text(label, color = TextDim, fontSize = 11.sp, modifier = Modifier.padding(top = 2.dp))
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
    val bg: Color = Color(0xFFF4F5F7),
    val card: Color = Color(0xFFFFFFFF),
    val cardAlt: Color = Color(0xFFF7F8FA),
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
    val bg = if (dark) Color(0xFF14161A) else Color(0xFFF4F5F7)
    val card = if (dark) Color(0xFF1E2126) else Color(0xFFFFFFFF)
    val cardAlt = if (dark) Color(0xFF262A31) else Color(0xFFF7F8FA)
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
