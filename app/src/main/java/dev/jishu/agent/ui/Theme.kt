package dev.jishu.agent.ui

import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.draw.scale
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.Spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.layout
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import dev.jishu.agent.core.sanitizeCountInput
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.Icon
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.ripple.RippleAlpha
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RippleConfiguration
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.suqi8.coui.kmp.basic.Button
import io.github.suqi8.coui.kmp.basic.ButtonDefaults
import io.github.suqi8.coui.kmp.basic.Chip
import io.github.suqi8.coui.kmp.basic.ChipDefaults
import io.github.suqi8.coui.kmp.basic.Slider
import io.github.suqi8.coui.kmp.basic.SliderDefaults
import io.github.suqi8.coui.kmp.basic.HorizontalDivider
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.basic.Switch
import io.github.suqi8.coui.kmp.basic.SwitchDefaults
import io.github.suqi8.coui.kmp.basic.InputField
import io.github.suqi8.coui.kmp.basic.TextField
import io.github.suqi8.coui.kmp.basic.TextFieldDefaults
import io.github.suqi8.coui.kmp.basic.TextFieldMode
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.unit.DpSize
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.preference.SwitchPreference
import io.github.suqi8.coui.kmp.effect.LocalCOUIMaterialEffectEnabled
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.suqi8.coui.kmp.theme.ColorSchemeMode
import io.github.suqi8.coui.kmp.theme.ThemeController

/* ============================================================
 * 机枢设计系统 · ColorOS 取向的浅色体系
 *  - 灰底 + 白卡：层次靠色块和极淡描边，不用阴影
 *  - 单一强调色（绿），只用于主操作与选中态
 *  - 圆角：卡片 18 / 控件 14 / 徽标 8 / 胶囊 999
 *  - 字号阶梯：11 / 12.5 / 13 / 15 / 16 / 18 / 22（24+ 为展示大标题）
 * ============================================================ */

// ---------- 色板（@Composable getter 读当前主题：UI 文件里 Accent/Card 等引用一行不用改） ----------
@get:Composable val Bg: Color get() = LocalJiShuColors.current.bg
@get:Composable val Card: Color get() = LocalJiShuColors.current.card
@get:Composable val CardAlt: Color get() = LocalJiShuColors.current.cardAlt
/** 圆钮浅档（输入框 +/麦克风、抽屉/面板/文件行圆钮）：只落在白卡上，
 *  不需要 ControlSoft 那档显形深度——36~40dp 大圆面用 ControlSoft 显脏显黑
 *  （真机反馈），浅一档与白卡协调、轮廓仍看得见。落在 CardAlt 上的控件
 *  继续用 ControlSoft，别混用。 */
@get:Composable val ControlFaint: Color get() = LocalJiShuColors.current.controlFaint
/** 次级控件底（Secondary/Ghost 按钮、未选胶囊、中性徽标）：比 CardAlt 再深一档，
 *  在白卡和 CardAlt 卡上都显形——原来直接用 CardAlt，落在 CardAlt 卡（如对话页
 *  APK 文件卡、嵌套 JCard）上按钮底与卡同色隐形，72dp 最小宽全变成右侧留白。 */
@get:Composable val ControlSoft: Color get() = LocalJiShuColors.current.controlSoft
/** 次级控件选中档（JPill 选中）：比 ControlSoft 再深一档，选中/未选一眼可分。 */
@get:Composable val ControlStrong: Color get() = LocalJiShuColors.current.controlStrong
@get:Composable val Accent: Color get() = LocalJiShuColors.current.accent
@get:Composable val AccentSoft: Color get() = LocalJiShuColors.current.accentSoft
@get:Composable val AccentLine: Color get() = LocalJiShuColors.current.accentLine
@get:Composable val Track: Color get() = LocalJiShuColors.current.track
@get:Composable val GlassAlpha: Float get() = LocalJiShuColors.current.glassAlpha
@get:Composable val AccentDeep: Color get() = LocalJiShuColors.current.accentDeep
/** 主按钮/发送键底色：accent 压黑 22%，白字在默认绿上 4.8:1（accent 本体只有 3.1:1）。
 *  暗色下 accentDeep 是提亮版（给暗底文字用），不能拿来垫白字，故单独一档。 */
@get:Composable val AccentStrong: Color get() = LocalJiShuColors.current.accentStrong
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
/** 主题圆角缩放比（chip 基准 11dp 反推；滑杆 0.5~1.6，clamp 后以 chip 为准）。 */
@get:Composable val RadiusScale: Float get() = LocalJiShuColors.current.chipRadius / 11.dp
/**
 * 小元素圆角（进度条/代码块/小徽标，原写死 1~6dp）：不硬归 ChipShape(11dp)
 * ——6dp 的条变 11dp 就成药丸了。按基准值等比跟主题缩放，默认档视觉不变。
 */
@Composable
fun scaledShape(base: Dp) = RoundedCornerShape(base * RadiusScale)
/**
 * 触控目标扩到 48dp、布局尺寸不变：子内容按 48dp 测量居中，父级只占
 * [layoutWidth]×[layoutHeight]。顶栏/页脚图标钮用它，不撑高栏板与消息行；
 * 命中区超出布局边界的部分靠 Compose 子节点溢出命中（父级不 clip 时有效）。
 */
fun Modifier.touchTarget48(layoutWidth: Dp, layoutHeight: Dp): Modifier = this.layout { measurable, constraints ->
    val touch = 48.dp.roundToPx()
    val placeable = measurable.measure(
        constraints.copy(minWidth = touch, maxWidth = touch, minHeight = touch, maxHeight = touch)
    )
    val w = layoutWidth.roundToPx(); val h = layoutHeight.roundToPx()
    layout(w, h) { placeable.place((w - touch) / 2, (h - touch) / 2) }
}

/**
 * 全局点击反馈收一档（用户 2026-12-30 反馈涟漪/阴影太重）：
 * - foundation/M3 涟漪 alpha 压到默认约四成（pressed 0.10→0.04 等），
 *   颜色不写死、继续跟 LocalContentColor，明暗主题都对。
 *   带 alpha 的 RippleConfiguration 构造已弃用但仍是唯一能调 alpha 的入口，
 *   无 warningsAsErrors，弃用警告可接受；将来被移除再换自研 Indication。
 * - COUI 材质层全局关（见 JiShuTheme 内 LocalCOUIMaterialEffectEnabled）：
 *   Button/IconButton/Chip/搜索胶囊/弹窗菜单的内阴影、边缘光、触摸聚光
 *   一并去掉，只留按压缩放+按压色罩，贴合本设计系统「不用阴影」的口径。
 */
@Suppress("DEPRECATION")
private val SoftRippleConfiguration = RippleConfiguration(
    rippleAlpha = RippleAlpha(
        draggedAlpha = 0.06f,
        focusedAlpha = 0.04f,
        hoveredAlpha = 0.03f,
        pressedAlpha = 0.04f,
    ),
)

@Composable
fun JiShuTheme(
    colors: JiShuColors = LocalJiShuColors.current,
    fontScale: Float = 1f,
    content: @Composable () -> Unit,
) {
    // scheme 按明暗分支：dark=true 时用官方暗色基准兜住 AlertDialog / Dropdown / 文本手柄，
    // 否则这些 M3 组件仍按浅色语义渲染（原实现无条件 lightColorScheme）。
    val scheme = (if (colors.dark) androidx.compose.material3.darkColorScheme() else lightColorScheme())
        .copy(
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
        // M3 默认 surfaceTint=Purple40，AlertDialog 的 tonalElevation 会把容器色
        // 往紫色混——这就是弹窗背景发紫的根因。设透明后容器色就是显式传入的
        // containerColor（Card），明暗主题都不串色。
        surfaceTint = Color.Transparent,
    )
    // fontScale 只缩放 sp 文字、不动 dp：改 LocalDensity 的 fontScale，
    // 几百处字号无需逐个乘系数，滑块一拖全局生效。
    val couiController = remember(colors.dark, colors.accent) {
        ThemeController(
            colorSchemeMode = if (colors.dark) ColorSchemeMode.Dark else ColorSchemeMode.Light,
            keyColor = colors.accent,
            isDark = colors.dark,
        )
    }
    androidx.compose.runtime.CompositionLocalProvider(
        LocalJiShuColors provides colors,
        androidx.compose.ui.platform.LocalDensity provides object : androidx.compose.ui.unit.Density {
            override val density: Float = androidx.compose.ui.platform.LocalDensity.current.density
            override val fontScale: Float = fontScale
        },
    ) {
        MaterialTheme(colorScheme = scheme) {
            COUITheme(controller = couiController) {
                // COUI 迁移批0 曾在根部套 COUI Scaffold 给 Overlay* 提供 PopupHost，
                // 真机反馈主页右缘返回/面板拖动被宿主层拦截，已撤下：当前生产页面
                // 还没有 Overlay* 组件，批3 弹窗
                // 改走 Window* 变体（窗口级、无需宿主），或届时只在需要 Overlay 的
                // 层级局部挂宿主，不再全屏常驻一层。
                CompositionLocalProvider(
                    LocalRippleConfiguration provides SoftRippleConfiguration,
                    LocalCOUIMaterialEffectEnabled provides false,
                    // 全仓选区水滴/高亮统一主题色（唯一口径）：cursorBrush 只管
                    // 光标竖杠，水滴走 LocalTextSelectionColors，不在根部提供就
                    // 回落系统默认蓝——绿杠+蓝水滴（真机反馈，编辑页/输入框都中）。
                    // 放 COUITheme 内层，COUI TextField/InputField 也读到这一份；
                    // 深色气泡的白色高亮由 CopyMenu 局部覆盖，不受影响。
                    LocalTextSelectionColors provides TextSelectionColors(
                        handleColor = colors.accent,
                        backgroundColor = colors.accent.copy(alpha = 0.28f),
                    ),
                ) {
                    Surface(color = colors.bg, modifier = Modifier.fillMaxSize()) { content() }
                }
            }
        }
    }
}

/* ---------------- 页面标题 ---------------- */

@Composable
fun JHeader(
    title: String,
    subtitle: String? = null,
    subtitleColor: Color = TextDim,
    /** 标题字号：默认 24sp 大标题；按需给 15~17sp 做「状态即主文字」的紧凑顶栏 */
    titleSize: TextUnit = 24.sp,
    titleColor: Color = TextMain,
    titleWeight: FontWeight = FontWeight.Bold,
    /** 标题超长时省略并占用剩余宽度（会话标题等用户文本用） */
    titleEllipsize: Boolean = false,
    /** 点标题的回调（例如点会话标题打开会话抽屉切换） */
    onTitleClick: (() -> Unit)? = null,
    leading: @Composable (() -> Unit)? = null,
    titleTrailing: @Composable RowScope.() -> Unit = {},
    subtitleTrailing: @Composable RowScope.() -> Unit = {},
    // 默认值即对话页那套（10/5）：用户要求「其它页顶栏大文字向对话页对齐，以对话页为主」。
    // 之前默认还是 12/10，只有对话页自己传 10/5，结果四页标题比对话页低 2dp。
    padTop: Dp = 10.dp,
    padBottom: Dp = 5.dp,
    /**
     * 紧凑模式：只收上下留白（10/5 → 6/3），标题字号、副标题间距与其它页完全一致。
     * 用户口径：大文字标题和位置不许动（四页对齐），只压顶栏自身高度。
     */
    compact: Boolean = false,
    /** 外部修饰：叠层页面用它传 zIndex + onSizeChanged（量出栏高给内容做顶部留白）。 */
    modifier: Modifier = Modifier,
    /**
     * 栏板不透明度（1=不透明）。由调用方按设置算好传入
     * （core.headerBarAlpha：开关关=1，开=强度值 0.5~1.0），JHeader 不读 prefs。
     * 1428 起定版为「伪玻璃」：半透明 + 底部 8dp 渐变带，不做真模糊。
     */
    barAlpha: Float = 1f,
    /**
     * 底部渐变带：栏板色 → 全透明。只有叠层页面（内容从栏下滚过）才开，
     * 非叠层页面开了会平白多出 8dp 高度、把下方内容顶下去。
     */
    fadeBottom: Boolean = false,
    // actions 必须留在最后一个参数：调用方（ChatScreen）是用尾随 lambda 传它的，
    // 尾随 lambda 只绑最后一个参数，把它挪到前面就会编译不过。
    actions: @Composable RowScope.() -> Unit = {},
) {
    /*
     * 伪玻璃顶栏：文字区半透明（barAlpha）+ 底部 8dp 渐变带。
     * 1421~1427 七版真模糊在这台设备上都不生效（日志证明每帧在画、就是不糊），
     * 用户拍板退回伪玻璃：零 GPU 特效、零离屏渲染、无 API 版本门槛。
     * 开关关 = barAlpha 1 + 无渐变带 = 不透明旧视觉。标题字号/位置/留白全部不动。
     */
    // 结构：标题行（leading + 标题 + actions）/ 副标题行（整行宽）。
    // 旧结构把标题+副标题塞进 weight(1f) 的 Column、actions 在右：
    // actions 一多（文件页 4 图标钮、角色页 3 文字钮）副标题就被挤成
    // 竖排一字一行（真机实证）。副标题下沉独占整行后，actions 再多
    // 也只和标题抢宽（标题本身有省略兜底），副标题永不竖排。
    // 大标题页副标题下沉整行；对话页小标题（17sp）保持原紧凑结构，
    // 否则标题行被 40dp 圆钮撑高后再叠副标题行，顶栏平白高约 19dp。
    val subtitleBelow = titleSize >= 20.sp
    // 单根 Column：渐变带必须与标题栏同属一个根节点。旧结构是两个兄弟节点，
    // 对话页塞在 Column 里没事，但叠层页（Box 直接子级）渐变带会按 Box
    // 默认对齐叠到栏顶而不是栏下——接二级页玻璃前先收成单根。
    Column(modifier.fillMaxWidth()) {
    Column(
        Modifier.fillMaxWidth().background(Bg.copy(alpha = barAlpha))
    ) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(
                start = if (leading != null) 8.dp else 20.dp, end = 12.dp,
                top = if (compact) 6.dp else padTop,
                bottom = if (subtitle.isNullOrBlank() || !subtitleBelow) (if (compact) 3.dp else padBottom) else 0.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leading?.invoke()
        if (leading != null) Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                title,
                color = titleColor,
                fontSize = titleSize,
                fontWeight = titleWeight,
                letterSpacing = if (titleSize >= 20.sp) 0.3.sp else 0.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .padding(bottom = if (subtitle.isNullOrBlank() && titleSize < 20.sp) 0.dp else 2.dp)
                    .then(if (titleEllipsize) Modifier.weight(1f, fill = false) else Modifier)
                    .then(
                        if (onTitleClick != null) Modifier
                            .clip(ChipShape)
                            .clickable { onTitleClick() }
                        else Modifier
                    ),
            )
            Spacer(Modifier.width(12.dp))
            titleTrailing()
        }
        if (!subtitleBelow && !subtitle.isNullOrBlank()) {
            Row(
                Modifier.padding(top = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    subtitle,
                    color = subtitleColor,
                    fontSize = 13.sp,
                    lineHeight = 17.sp,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Spacer(Modifier.width(12.dp))
                subtitleTrailing()
            }
        }
        }
        actions()
    }
    if (subtitleBelow && !subtitle.isNullOrBlank()) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(
                    // 与标题左对齐：leading 40dp 圆钮 + 8 间距 + 外层 8 = 56
                    start = if (leading != null) 56.dp else 20.dp, end = 12.dp,
                    top = 5.dp, bottom = if (compact) 3.dp else padBottom,
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                subtitle,
                color = subtitleColor,
                fontSize = 13.sp,
                lineHeight = 17.sp,
                modifier = Modifier.weight(1f, fill = false),
            )
            Spacer(Modifier.width(12.dp))
            subtitleTrailing()
        }
    }
    }
    // 底部 8dp 渐变带：栏板色 → 全透明，卡片滚到这里被柔和遮住。
    // 叠层页开（能力/设置/总览 + 开了玻璃的对话页），非叠层页不开。
    if (fadeBottom) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(8.dp)
                .background(
                    Brush.verticalGradient(
                        0f to Bg.copy(alpha = barAlpha),
                        1f to Bg.copy(alpha = 0f),
                    )
                )
        )
    }
    }
}

/* ---------------- 容器 ---------------- */

/** JCard 嵌套深度：白卡里再套卡自动转 CardAlt 灰底，分界不靠猜。 */
private val LocalJCardDepth = compositionLocalOf { 0 }

@Composable
fun JCard(
    modifier: Modifier = Modifier,
    pad: Dp = 16.dp,
    bg: Color = Card,
    border: Color = Color.Transparent,
    gap: Dp = 8.dp,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    // 子页内部统一口径（与管理中心一级一致）：内容进白卡容器落在灰底上，
    // 分组分界靠卡本身，不再平铺裸行。嵌套卡（白卡内）自动转 CardAlt。
    val depth = LocalJCardDepth.current
    val surface = if (depth > 0 && bg == Card && border == Color.Transparent) CardAlt else bg
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clip(CardShape).clickable { onClick() } else Modifier),
        shape = CardShape,
        color = surface,
        border = BorderStroke(1.dp, border),
    ) {
        Box {
            GlassHighlight()
            CompositionLocalProvider(LocalJCardDepth provides depth + 1) {
                Column(
                    Modifier.padding(horizontal = pad, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(gap),
                    content = content,
                )
            }
        }
    }
}

/** 卡片内的小标题 */
@Composable
fun JCardTitle(text: String, trailing: @Composable (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(text, color = TextMain, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        trailing?.invoke()
    }
}

/**
 * 二级页分组：组标题（13sp 灰字，与一级 JGroupCard 同口径）+ 白卡容器。
 * 内容行在卡内，行间靠行自身分割线/留白，分界与管理中心一级一致。
 */
@Composable
fun JFlatSection(
    title: String,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 6.dp, top = 10.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                title,
                color = TextDim,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            trailing?.invoke()
        }
        val depth = LocalJCardDepth.current
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = CardShape,
            color = if (depth > 0) CardAlt else Card,
        ) {
            Box {
                GlassHighlight()
                CompositionLocalProvider(LocalJCardDepth provides depth + 1) {
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        content = content,
                    )
                }
            }
        }
        Spacer(Modifier.height(6.dp))
    }
}

@Composable
fun JRawLabel(text: String) {
    Text(text, color = TextMain, fontSize = 13.sp, fontWeight = FontWeight.Medium)
}

/**
 * 一句灰色说明（12sp 灰字）。
 *
 * 默认全文折行显示（maxLines 不限）：说明是给用户看的，藏起来等于没写。
 * 调用方传了 maxLines 才截断，真的被截断时点文字展开/收起（ExpandableDesc
 * 按排版后的 hasVisualOverflow 判，不按字数猜）。
 */
@Composable
fun JHint(text: String, maxLines: Int = Int.MAX_VALUE) {
    // 判据从「字数 > 26」改成排版后的真实截断：字数阈值在不同屏宽/字号下不准，
    // 短文案会挂上一个点了没变化的点击区，长文案在宽屏上又可能没被截断。
    ExpandableDesc(text, maxLines = maxLines, lineHeight = 17.sp)
}

/**
 * 可点开的说明文字：默认截断 [maxLines] 行，**真的被截断时**点文字本身展开全文，再点收起。
 *
 * 为什么按 hasVisualOverflow 判而不是按字数：字数阈值在不同屏宽/字号下不准，
 * 短文案不该挂着一个没用的点击区；而截断判定是排版后的事实，任何屏宽都准。
 *
 * 点击只落在文字上：外层行（开关行 / 可点行 / 格子）自己的点击不受影响——
 * 内层 clickable 消费掉落在文字上的 tap，不会触发外层的动作（开关不会被误拨、
 * 「回滚」这类危险动作不会因为想读说明而被误触）。
 *
 * 修的是用户实测的「说明文案有些点不开」：JSwitchRow / JNavRow / JInfoRow 的副标题
 * 和 JTile 的 meta 原来只有 maxLines + 省略号，长文案永远只能看到半截。
 */
@Composable
internal fun ExpandableDesc(
    text: String,
    modifier: Modifier = Modifier,
    maxLines: Int = Int.MAX_VALUE,
    color: Color = TextDim,
    fontSize: TextUnit = 12.5.sp,
    lineHeight: TextUnit = 17.sp,
) {
    var open by remember(text) { mutableStateOf(false) }
    var clipped by remember(text) { mutableStateOf(false) }
    Text(
        text,
        color = color,
        fontSize = fontSize,
        lineHeight = lineHeight,
        maxLines = if (open) Int.MAX_VALUE else maxLines,
        overflow = TextOverflow.Ellipsis,
        // 展开态不更新 clipped：展开后必然不溢出，若跟着置 false，收起按钮就没了
        onTextLayout = { r -> if (!open) clipped = r.hasVisualOverflow },
        modifier = modifier.then(
            if (clipped || open) Modifier.clickable { open = !open } else Modifier
        ),
    )
}

@Composable
fun JMonoHint(text: String, color: Color = TextDim, modifier: Modifier = Modifier, singleLine: Boolean = false) {
    Text(
        text,
        color = color,
        fontSize = 11.sp,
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
    HorizontalDivider(modifier = modifier.fillMaxWidth(), thickness = 1.dp, color = Line)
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
        JBtn.Primary -> AccentStrong to Color.White
        JBtn.Secondary -> ControlSoft to TextMain
        JBtn.Ghost -> ControlSoft to TextSub
        JBtn.Danger -> DangerSoft to Danger
    }
    // COUI 迁移批1：内部换 COUI Button（自带按压回弹/材质层），去掉自研弹性缩放；
    // 四种 kind 靠 buttonColors(color/disabledColor/contentColor/disabledContentColor)
    // 映射现有 token，签名与调用点不变。small 走 COUI Small 尺寸档。
    Button(
        onClick = onClick,
        enabled = enabled,
        // 弹窗按钮行内等宽填充（见 LocalDialogButtonFill）；行外保持自然宽
        modifier = if (LocalDialogButtonFill.current) modifier.fillMaxWidth() else modifier,
        cornerRadius = if (small) LocalJiShuColors.current.buttonRadius * 0.75f else LocalJiShuColors.current.buttonRadius,
        // 全仓主按钮收紧（真机两轮反馈过大）：大档最小宽 132→104→80dp、
        // 高 44→40dp、内边距 18/9→16/7、字号 14.5→14；small 不再用 COUI
        // Small 默认档（官方 52×28dp、边距 12/4），显式钉 56×30dp 与之
        // 基本同高、只收宽，避免默认档随库版本漂移。长文案按文字自然宽。
        // 虚拟屏「开启/关闭/选应用」走的就是本组件（无旁路），上轮 104×44
        // 已生效但仍显大，故再收一档；全仓调用一处口径。
        minWidth = if (small) 56.dp else 80.dp,
        minHeight = if (small) 30.dp else 40.dp,
        insideMargin = androidx.compose.foundation.layout.PaddingValues(
            horizontal = if (small) 12.dp else 16.dp,
            vertical = if (small) 4.dp else 7.dp,
        ),
        colors = ButtonDefaults.buttonColors(
            color = container,
            // 禁用底也不能用 CardAlt：落在 CardAlt 卡上同样隐形，只靠文字变淡区分
            disabledColor = ControlSoft,
            contentColor = content,
            disabledContentColor = TextDim,
        ),
    ) {
        Text(
            text,
            fontSize = if (small) 12.5.sp else 14.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (enabled) content else TextDim,
            // 按钮文字永不竖排：宽度不够时省略，而不是一字一行
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * COUI 批5：行内文字操作（编辑/删除/刷新…）统一入口，内部 COUI Button
 * 透明底。原 M3 TextButton 直用 29 处收编到这里，调用点只改名，
 * content 里的 Text 字号/颜色原样保留。minWidth/minHeight 压到 0：
 * COUI 默认 132/44 是大档值，行内小操作会被撑爆（批3 三按钮教训）。
 */
@Composable
fun JTextButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit,
) {
    Button(
        onClick = onClick,
        // 弹窗按钮行内等宽填充（见 LocalDialogButtonFill）；行外保持自然宽
        modifier = if (LocalDialogButtonFill.current) modifier.fillMaxWidth() else modifier,
        enabled = enabled,
        cornerRadius = 999.dp,
        minWidth = 0.dp,
        minHeight = 0.dp,
        insideMargin = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 6.dp),
        colors = ButtonDefaults.buttonColors(
            color = Color.Transparent,
            disabledColor = Color.Transparent,
            contentColor = TextMain,
            disabledContentColor = TextDim,
        ),
        content = content,
    )
}

@Composable
fun JIconButton(
    icon: ImageVector,
    desc: String,
    modifier: Modifier = Modifier,
    // 顶栏按钮默认白色圆形浮钮（对齐 ChatGPT / Muse 的顶栏样式）
    tint: Color = TextMain,
    bg: Color = Card,
    border: Color = Color.Transparent,
    onClick: () -> Unit,
) {
    // COUI 迁移批1：内部换 COUI IconButton（40dp 圆钮+按压动效），
    // 白圆浮钮外观靠 backgroundColor/cornerRadius 保留；border 非透明时
    // 外层描边圈保留（COUI IconButton 无描边参数）。
    // 视觉 40dp 圆钮不变，命中区扩到 48dp（touchTarget48 不占布局）：
    // 外层 48dp 透明命中层接圆钮外圈的点按，内层 COUI 钮管视觉与涟漪。
    Box(modifier = modifier.touchTarget48(40.dp, 40.dp), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .size(48.dp)
                .clearAndSetSemantics { }
                .clip(RoundedCornerShape(999.dp))
                .clickable(
                    interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                    indication = null,
                    onClick = onClick,
                )
        )
        IconButton(
            onClick = onClick,
            backgroundColor = bg,
            cornerRadius = 20.dp,
            minWidth = 40.dp,
            minHeight = 40.dp,
        ) {
            Icon(icon, contentDescription = desc, tint = tint, modifier = Modifier.size(19.dp))
        }
        if (border != Color.Transparent) {
            Box(
                Modifier
                    .size(40.dp)
                    .border(BorderStroke(1.dp, border), RoundedCornerShape(999.dp))
            )
        }
    }
}
/* ---------------- 输入 ---------------- */

/**
 * COUI 迁移批2：内部输入框统一走 COUI TextField（Rectangle 描边式）。
 * JField 与各页直用处都收编到这里，保签名、调用点零改动。
 * minHeight 压到 54dp（COUI 默认 62）贴近原 M3 高度，防表单跳高；
 * label 走框外小字（与 JField 原形态一致），placeholder 作框内提示。
 * 垂直对齐：单行靠 minHeight+COUI 内容居中。
 * 多行与 editor=true（编辑器型大框，固定 height / heightIn(min=大)）
 * 都不走 COUI：COUI TextField 内容天生垂直居中且无对齐参数，340dp
 * 框里一行字悬在正中（真机实证）；多行时框高只按 value 行数算，
 * placeholder 折行比 value 多就溢出框外（快捷指令两行 placeholder
 * 第二行掉到框下，真机实证）。改外框自绘描边、内层 BasicTextField
 * 顶对齐：多行框高随行数长（到 maxLines 后内层滚动），placeholder
 * 参与撑高（有字时透明占位，框高不跳）；editor 内容超框高时内层
 * 自己滚动（COUI None 模式内层真机空白，已弃）。editor 时 modifier
 * 的高度约束作用于编辑框本体（label 在框外，不占框高）。
 * maxLines/minLines > 1 即多行，哪怕调用点忘了 singleLine=false
 * （批注框就是只传了 minLines=2/maxLines=4）。
 */
@Composable
fun JInput(
    value: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    label: String = "",
    placeholder: String = "",
    singleLine: Boolean = true,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    minLines: Int = 1,
    textStyle: androidx.compose.ui.text.TextStyle =
        androidx.compose.ui.text.TextStyle(fontSize = 15.sp, lineHeight = 21.sp, color = TextMain),
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    password: Boolean = false,
    mode: TextFieldMode = TextFieldMode.Rectangle,
    enabled: Boolean = true,
    isError: Boolean = false,
    editor: Boolean = false,
) {
    val effectiveSingleLine = singleLine && maxLines <= 1 && minLines <= 1
    // 行高兜底：调用点只给 fontSize 时补 1.4 倍行高，
    // 否则多行文字行距过紧、框高与内容对不齐
    val style = textStyle.copy(
        color = if (textStyle.color == Color.Unspecified) TextMain else textStyle.color,
        lineHeight = if (textStyle.lineHeight == androidx.compose.ui.unit.TextUnit.Unspecified &&
            textStyle.fontSize != androidx.compose.ui.unit.TextUnit.Unspecified
        ) (textStyle.fontSize.value * 1.4f).sp else textStyle.lineHeight,
    )
    // 无 label 时 modifier 直达输入框：height/weight 等尺寸约束不能被 Column 包装吞掉
    // （提示词编辑 height(340dp)、脚本 heightIn(min=220dp)、终端 Row weight 都靠它）。
    // 密码多行无调用点，仍走 COUI 保眼睛切换；其余多行/editor 自绘（见上）。
    if (label.isEmpty() && (editor || (!effectiveSingleLine && !password))) {
        var focused by remember { mutableStateOf(false) }
        val shape = RoundedCornerShape(LocalJiShuColors.current.fieldRadius)
        Box(
            modifier.then(
                if (mode == TextFieldMode.None) Modifier
                else Modifier.clip(shape).border(
                    0.5.dp,
                    when {
                        isError -> Danger
                        focused -> Accent
                        else -> Line
                    },
                    shape,
                )
            ),
            contentAlignment = Alignment.TopStart,
        ) {
            // 内层不用 COUI TextField None 模式：真机实证它在固定高框里
            // 内容不显示（提示词层编辑打开空白，批3后回归）。长文本场景
            // foundation BasicTextField 顶对齐+内滚动行为确定。
            BasicTextField(
                value = value,
                onValueChange = onChange,
                modifier = (if (editor) Modifier.matchParentSize() else Modifier.fillMaxWidth())
                    .padding(horizontal = 14.dp, vertical = 10.dp)
                    .onFocusChanged { focused = it.isFocused },
                enabled = enabled,
                // 自绘框没有 COUI 的禁用态压暗，手动给一档
                textStyle = if (enabled) style else style.copy(color = TextDim),
                keyboardOptions = keyboardOptions,
                visualTransformation = visualTransformation,
                singleLine = false,
                maxLines = if (editor) Int.MAX_VALUE else maxLines,
                minLines = if (editor) 1 else minLines,
                cursorBrush = SolidColor(Accent),
                decorationBox = { inner ->
                    Box {
                        if (placeholder.isNotEmpty() && (!editor || value.isEmpty())) {
                            // 多行时 placeholder 始终参与布局撑高：空值时显形，
                            // 有字时透明占位——框高按 placeholder 行数起步、
                            // 随内容长，placeholder 不再溢出框外，输入时不跳高。
                            Text(
                                placeholder,
                                style = style.copy(
                                    color = if (value.isEmpty()) TextDim else Color.Transparent,
                                ),
                                maxLines = if (editor) Int.MAX_VALUE else maxLines,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.clearAndSetSemantics { },
                            )
                        }
                        inner()
                    }
                },
            )
        }
    } else if (label.isEmpty()) {
        TextField(
            value = value,
            onValueChange = onChange,
            modifier = modifier,
            backgroundMode = mode,
            insideMargin = DpSize(14.dp, 10.dp),
            colors = TextFieldDefaults.textFieldColors(
                labelColor = TextDim,
                borderColor = Accent,
                unfocusedBorderColor = Line,
                errorColor = Danger,
            ),
            cornerRadius = LocalJiShuColors.current.fieldRadius,
            minHeight = if (mode == TextFieldMode.None || !effectiveSingleLine) 0.dp else 54.dp,
            label = placeholder,
            enabled = enabled,
            isError = isError,
            // 密码框用 COUI 自带眼睛切换（批2 新增，原 M3 版无可见切换）
            showPasswordToggle = password,
            textStyle = style,
            keyboardOptions = keyboardOptions,
            singleLine = effectiveSingleLine,
            maxLines = maxLines,
            minLines = minLines,
            visualTransformation = if (password) VisualTransformation.None else visualTransformation,
            cursorBrush = SolidColor(Accent),
        )
    } else {
        // editor 时高度约束给编辑框本体，Column 只占满宽，否则框高被 label 吃掉一截
        Column(if (editor) Modifier.fillMaxWidth() else modifier) {
            Text(label, color = TextSub, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(4.dp))
            JInput(
                value = value, onChange = onChange, placeholder = placeholder,
                singleLine = singleLine, maxLines = maxLines, minLines = minLines,
                textStyle = textStyle, keyboardOptions = keyboardOptions,
                visualTransformation = visualTransformation, password = password,
                mode = mode, enabled = enabled, isError = isError, editor = editor,
                modifier = if (editor) modifier else Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
fun JField(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    placeholder: String = "",
    password: Boolean = false,
    number: Boolean = false,
    singleLine: Boolean = true,
    // 默认与 singleLine 联动（同 JInput）：多行框不传 maxLines 时不再被 1 行封顶
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    modifier: Modifier = Modifier,
    // 原灰填充色参数：COUI Rectangle 无填充，保留签名兼容调用点，不再生效
    fill: Color = CardAlt,
    editor: Boolean = false,
) {
    JInput(
        value = value,
        // 数字框在入口就过滤：只留数字与 k/m/万 倍率（原逻辑保留）
        onChange = { onChange(if (number) sanitizeCountInput(it) else it) },
        modifier = modifier.fillMaxWidth(),
        label = label,
        placeholder = placeholder,
        singleLine = singleLine,
        maxLines = maxLines,
        editor = editor,
        password = password,
        keyboardOptions = KeyboardOptions(
            keyboardType = when {
                password -> KeyboardType.Password
                number -> KeyboardType.Number
                else -> KeyboardType.Text
            }
        ),
    )
}

/** 搜索框：COUI SearchBar 的 InputField 胶囊（40dp，含清除钮）；全量 SearchBar 的展开结果语义不合内联过滤场景，不用。 */
@Composable
fun JSearchField(
    value: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "搜索",
) {
    InputField(
        query = value,
        onQueryChange = onChange,
        onSearch = {},
        expanded = false,
        onExpandedChange = {},
        label = placeholder,
        modifier = modifier.fillMaxWidth(),
    )
}

/* ---------------- 其它小组件 ---------------- */

/**
 * 只读状态标签保留自研（批5 评估）：COUI Chip 是可勾选筛选件
 * （minHeight 32/minWidth 52、选中态语义），TagView 只有约 14dp 高，
 * 都与现 11.5sp 胶囊标签（68 处、多为只读状态）尺寸/语义不合，
 * 硬迁会全仓行高跳动。可点选的胶囊走 JPill（已换 COUI Chip）。
 */
@Composable
fun JChip(text: String, fg: Color, bg: Color, onClick: (() -> Unit)? = null) {
    val shape = RoundedCornerShape(999.dp)
    Surface(
        shape = shape,
        color = bg,
        modifier = if (onClick != null) Modifier.clip(shape).clickable { onClick() } else Modifier,
    ) {
        Text(
            text,
            color = fg,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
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
    // COUI 批5：内部换 COUI Chip（可勾选胶囊正是它的语义），签名不变。
    // 中性选中态保留：选中浅灰底+深色字、未选更浅底+次级字，
    // 靠 chipColors 映射 token，不用 COUI 默认的主色实心选中。
    // minWidth 压到 0（默认 52 会撑宽短标签），minHeight 36 对齐原行高。
    Chip(
        selected = selected,
        onClick = onClick,
        label = text,
        modifier = modifier,
        minWidth = 0.dp,
        minHeight = 36.dp,
        insideMargin = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp),
        colors = ChipDefaults.chipColors(
            containerColor = ControlSoft,
            selectedContainerColor = ControlStrong,
            disabledContainerColor = ControlSoft.copy(alpha = 0.5f),
            selectedDisabledContainerColor = ControlStrong.copy(alpha = 0.5f),
            contentColor = TextSub,
            selectedContentColor = TextMain,
            disabledContentColor = TextDim,
            selectedDisabledContentColor = TextMain,
        ),
    )
}

/* ---------------- 自定义滑块行 ---------------- */
/**
 * 滑块行：标题 / 轨道 / 当前值。
 * COUI 批5：内部换 COUI Slider。原自研理由是 M3 Slider 48dp 触摸高度
 * 撑卡片；COUI Slider 布局高 28dp（轨道 20 按压涨到 28），与原自研
 * 30dp 整行接近，高度结论成立才迁。颜色靠 sliderColors 映射 token，
 * 值仍保留两位小数（避免浮点尾巴反复触发重组）。
 */
@Composable
fun JRangeRow(
    title: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
    valueText: String = "%.2f×".format(value),
    /** 默认值 + 复位回调：两者都给了且当前值偏离默认值时，值旁出现紧凑「复位」。不传则与旧版一致。 */
    defaultValue: Float? = null,
    onReset: (() -> Unit)? = null,
) {
    val fmt = valueText
    val accent = Accent
    val track = Line

    Column(Modifier.fillMaxWidth().padding(top = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, color = TextMain, fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
            if (onReset != null && defaultValue != null &&
                kotlin.math.abs(value - defaultValue) > 0.001f
            ) {
                JTextButton(onClick = onReset) {
                    Text("复位", color = AccentDeep, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
                }
            }
            Text(
                fmt,
                color = accent,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier
                    .background(AccentSoft, ChipShape)
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            )
        }
        Slider(
            value = value.coerceIn(valueRange.start, valueRange.endInclusive),
            onValueChange = { onChange(Math.round(it * 100f) / 100f) },
            valueRange = valueRange,
            modifier = Modifier.fillMaxWidth(),
            colors = SliderDefaults.sliderColors(
                foregroundColor = accent,
                backgroundColor = track,
            ),
        )
    }
}

/**
 * 全仓开关颜色唯一口径：checked 轨道跟随主题强调色 Accent（默认主题绿，
 * 用户换主题色时一并跟随，不写死绿值），未选轨道 Track、滑块白。
 * 裸 COUI Switch 默认蓝色（真机反馈：选模型多选蓝、「支持图片输入」绿，
 * 同页两色），所有开关一律走 JSwitch / JSwitchRow，禁止直接用裸 Switch。
 */
@Composable
fun jSwitchColors(accent: Color = Accent) = SwitchDefaults.switchColors(
    checkedThumbColor = Color.White,
    checkedTrackColor = accent,
    uncheckedThumbColor = Color.White,
    uncheckedTrackColor = Track,
)

/**
 * 裸开关的统一封装：尺寸/行为与 COUI Switch 原样，仅颜色走 [jSwitchColors]。
 * [accent] 默认主题强调色；仅危险语义开关（如终端 root）显式传 Danger 保留红，
 * 其余 JSwitch 一律不传、保持主题绿唯一口径。
 */
@Composable
fun JSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    accent: Color = Accent,
) {
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = modifier,
        enabled = enabled,
        colors = jSwitchColors(accent),
    )
}

@Composable
fun JSwitchRow(
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    accent: Color = Accent,
) {
    // COUI 批4：内部换 SwitchPreference（整行可点、开关拖拽跟手），签名不变。
    // insideMargin 横向清零：行都在 JCard/页面 padding 内，COUI 默认 16dp 会双重缩进；
    // 纵向 12dp 与原自研行高对齐。长说明由 summary 全文展示（原 ExpandableDesc
    // 折叠展开不再有，信息不丢、行变高）。
    SwitchPreference(
        title = title,
        summary = subtitle,
        checked = checked,
        onCheckedChange = onChange,
        insideMargin = androidx.compose.foundation.layout.PaddingValues(vertical = 12.dp),
        switchColors = jSwitchColors(accent),
    )
}

@Composable
fun JStat(value: String, label: String, modifier: Modifier = Modifier) {
    // 统计格永远是次级表面（CardAlt + Line 描边），不能用 Card：
    // 调用点都在白卡/白弹窗里（设备卡、用量弹窗），Card 底+透明描边时
    // 格子边界完全看不见，短值（74%）居中在半宽列里、长值
    // （100% · 26.9℃）贴近右缘，整卡看起来左右留白不一样（真机截图）。
    // 格子显形后两列等宽、左右内边距对称一眼可辨，与嵌套 JCard
    // 自动转 CardAlt 同一口径。
    Surface(
        modifier = modifier,
        shape = FieldShape,
        color = CardAlt,
        border = BorderStroke(1.dp, Line),
    ) {
        Column(
            // 固定最小高度 + 上下对称内边距：数值位数变化（52 / 128000）时卡片不会跳，
            // 数字与标签之间留足 5dp——原来只有 2dp，两位数字就已经贴到一起了。
            Modifier
                .heightIn(min = 74.dp)
                .padding(horizontal = 8.dp, vertical = 14.dp)
                .fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            // 值长了自动降档字号而不是省略：电量「88% · 18.9℃」曾被截成
            // 「88% · 18.9…」，温度尾巴看不见（真机截图）。半宽卡内宽约
            // 150dp，16sp 下 11 字符约 100dp，余量充足；再长继续降。
            Text(
                value,
                color = TextMain,
                fontSize = when {
                    value.length <= 6 -> 22.sp
                    value.length <= 9 -> 18.sp
                    value.length <= 13 -> 16.sp
                    else -> 13.sp
                },
                fontWeight = FontWeight.Bold,
                // 行高钉死 26sp：降字号只缩字形不缩行盒，同排两卡标签不错位
                lineHeight = 26.sp,
                maxLines = 1,
                softWrap = false,
                // 超长值兜底省略，不硬裁切
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                label,
                color = TextDim,
                fontSize = 12.5.sp,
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
    // COUI 批4：内部换 ArrowPreference（自带右箭头/按压层），签名不变。
    // trailing 自定义尾件走 endActions（箭头仍在；现无 trailing 调用点）；
    // insideMargin 同 JSwitchRow 口径。
    ArrowPreference(
        title = title,
        summary = subtitle?.takeIf { it.isNotBlank() },
        enabled = enabled,
        onClick = if (enabled) onClick else null,
        insideMargin = androidx.compose.foundation.layout.PaddingValues(vertical = 12.dp),
        endActions = { trailing?.invoke() },
    )
}

/** 说明行：只描述事实，不可点。标题比可点行淡一档，避免看起来像按钮。 */
@Composable
fun JInfoRow(title: String, subtitle: String? = null) {
    Row(Modifier.fillMaxWidth().padding(vertical = 7.dp)) {
        Column(Modifier.weight(1f)) {
            Text(title, color = TextMain.copy(alpha = 0.72f), fontSize = 15.sp, fontWeight = FontWeight.Normal)
            if (!subtitle.isNullOrBlank()) {
                ExpandableDesc(
                    subtitle,
                    fontSize = 12.5.sp,
                    lineHeight = 17.sp,
                    modifier = Modifier.padding(top = 3.dp),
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
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                color = TextMain,
                fontSize = if (titleMono) 14.sp else 16.sp,
                fontWeight = if (titleMono) FontWeight.Medium else FontWeight.Normal,
                fontFamily = if (titleMono) FontFamily.Monospace else FontFamily.Default,
            )
            if (subtitle != null) {
                Text(
                    subtitle,
                    color = TextDim,
                    fontSize = 12.5.sp,
                    lineHeight = 17.sp,
                    modifier = Modifier.padding(top = 3.dp),
                )
            }
        }
        if (trailing != null) {
            Box(Modifier.padding(start = 10.dp)) { trailing() }
        }
    }
}

/* ============================================================
 * 入口层共用件（一级分组卡 / 入口行 / 状态徽标 / 图标块 / 箭头）
 *
 * 管理中心与工具与能力原来各写一套：管理中心彩色图标块白卡，
 * 工具页裸行黑图标（tint 参数传了却没用上），徽标色、箭头样式
 * （Filled/Outlined、16~20dp）也各行其是。收进这里一处定死，
 * 两页与各二级页共用，之后改一处全层级跟随，不再漂移。
 * ============================================================ */

/**
 * 入口图标语义色板（唯一来源）：由用户主色派生（见 tintFor），
 * 换主色/暗色自动跟随。原 SectionTint（设置）与 CapTint（工具）
 * 两套同义异名对象已合并到这里。
 */
object JTint {
    @get:Composable val Core: Color get() = tintFor(0)     // 模型 / 界面操作等核心动作
    @get:Composable val Persona: Color get() = tintFor(1)  // 角色 / 主题外观等人格面
    @get:Composable val Runtime: Color get() = tintFor(2)  // Shell / 团队 / 文件等工程面
    @get:Composable val Data: Color get() = tintFor(3)     // 权限 / 备份 / 回滚等系统数据面
    @get:Composable val Auto: Color get() = tintFor(4)     // 快捷 / 自动化 / 技能
}

/** 状态徽标语义：颜色只由语义决定，调用点不再手配 fg/bg。 */
enum class JChipKind { Neutral, Ok, Warn, Danger }

@Composable
fun JStatusChip(text: String, kind: JChipKind = JChipKind.Neutral) {
    val (fg, bg) = when (kind) {
        JChipKind.Neutral -> TextSub to ControlSoft
        JChipKind.Ok -> AccentDeep to AccentSoft
        JChipKind.Warn -> Warn to WarnSoft
        JChipKind.Danger -> Danger to DangerSoft
    }
    JChip(text, fg, bg)
}

/** 彩色图标块：语义色实底 + 白字形（ColorOS 设置同款）；warn 转浅警示底+警示色字形
 *  （暗色 Warn 是浅橙，实底配白字形对比不够）。 */
@Composable
fun JIconBlock(icon: ImageVector, tint: Color, warn: Boolean = false) {
    Box(
        Modifier
            .size(34.dp)
            .clip(ChipShape)
            .background(if (warn) WarnSoft else tint),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon, null,
            tint = if (warn) Warn else Color.White,
            modifier = Modifier.size(20.dp),
        )
    }
}

/** 入口行右箭头：全层级唯一口径（Outlined / 18dp / TextDim 60%）。 */
@Composable
fun JChevron() {
    Icon(
        Icons.Outlined.ChevronRight,
        null,
        tint = TextDim.copy(alpha = 0.6f),
        modifier = Modifier.size(18.dp),
    )
}

/**
 * 一级分组卡（ColorOS 设置式）：组标题 + 白卡容器，白卡落在灰底上即分界。
 * title 为 null 时不画组标题（单行复用同一容器）。
 * 卡内放 JEntryRow，行间内缩分割线由行自己画（最后一行传 showDivider=false）。
 */
@Composable
fun JGroupCard(
    title: String?,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        if (title != null) {
            Text(
                title,
                color = TextDim,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 6.dp, bottom = 8.dp),
            )
        }
        // 与 JCard/JFlatSection 同口径：嵌在白卡里自动转 CardAlt，
        // 内容再套卡继续加深，分界不靠猜
        val depth = LocalJCardDepth.current
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = CardShape,
            color = if (depth > 0) CardAlt else Card,
        ) {
            Box {
                GlassHighlight()
                CompositionLocalProvider(LocalJCardDepth provides depth + 1) {
                    Column(Modifier.fillMaxWidth(), content = content)
                }
            }
        }
    }
}

/** 入口行：彩色图标块 + 标题 16 / 摘要 12.5 + 状态徽标 + ›。行高全组统一。 */
@Composable
fun JEntryRow(
    icon: ImageVector,
    title: String,
    summary: String,
    tint: Color,
    warn: Boolean = false,
    badge: (@Composable () -> Unit)? = null,
    showDivider: Boolean = true,
    onClick: () -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable { onClick() }
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            JIconBlock(icon, tint, warn)
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text(
                    title,
                    color = TextMain,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Normal,
                )
                Text(
                    summary,
                    color = TextDim,
                    fontSize = 12.5.sp,
                    lineHeight = 16.sp,
                    modifier = Modifier.padding(top = 1.dp),
                )
            }
            if (badge != null) {
                badge()
                Spacer(Modifier.width(4.dp))
            }
            JChevron()
        }
        if (showDivider) {
            Box(
                Modifier
                    .fillMaxWidth()
                    // 分割线与标题文字左对齐（14 内边距 + 34 图标块 + 12 间距），
                    // 不穿过图标块，组内分界一眼可辨。
                    .padding(start = 60.dp, end = 14.dp)
                    .height(1.dp)
                    .background(Line.copy(alpha = 0.7f)),
            )
        }
    }
}

/** 分组标题（间距留白 + 小号灰字，ColorOS 的 section label） */
@Composable
fun JGroupLabel(text: String) {
    Text(
        text,
        color = TextDim,
        fontSize = 13.sp,
        fontWeight = FontWeight.Medium,
        modifier = Modifier.padding(start = 6.dp, top = 10.dp, bottom = 0.dp),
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
    val controlFaint: Color = Color(0xFFF1F2F5),
    val controlSoft: Color = Color(0xFFEAEBEE),
    val controlStrong: Color = Color(0xFFD9DBDE),
    val accent: Color = Color(0xFF00A870),
    val accentSoft: Color = Color(0xFFE6F6F0),
    val accentDeep: Color = Color(0xFF007E57),
    val accentStrong: Color = Color(0xFF008357),
    val textMain: Color = Color(0xFF16181D),
    val textSub: Color = Color(0xFF6B7280),
    val textDim: Color = Color(0xFF67707E),
    val line: Color = Color(0xFFEDEFF2),
    val warn: Color = Color(0xFFE07C00),
    val warnSoft: Color = Color(0xFFFFF3E3),
    val danger: Color = Color(0xFFDB4A44),
    val dangerSoft: Color = Color(0xFFFCECEB),
    val cardRadius: Dp = 24.dp,
    val bubbleRadius: Dp = 22.dp,
    val fieldRadius: Dp = 16.dp,
    val chipRadius: Dp = 11.dp,
    val buttonRadius: Dp = 16.dp,
    // 选中/展开态描边：原来各处硬编码 BFE8D8 / CFEDE1，暗色下是一圈发白绿边。
    val accentLine: Color = accent,
    // 开关/滑块未选中轨道：原来 Theme.kt 与 TerminalScreen.kt 各写了一份。
    val track: Color = Color(0xFFAEB6C2),
    // 玻璃上沿高光强度，由主题外观页滑块控制
    val glassAlpha: Float = 0.14f,
)

/** 由「明暗 + 主色 + 圆角缩放」派生出一整套色板与圆角。 */
fun jiShuColors(dark: Boolean, accent: Color, radiusScale: Float, glassAlpha: Float = 0.14f): JiShuColors {
    // 暗色分层策略：靠「明度差 + 提亮描边 + 顶部高光」建立层次，不靠阴影。
    // 旧值 card/bg 仅 1.12:1、line/card 1.24:1，卡片和背景糊成一片——
    // 这是暗色模式看不出卡片结构的根因，不是缺模糊效果。
    val bg = if (dark) Color(0xFF0C0E12) else Color(0xFFF2F3F7)
    val card = if (dark) Color(0xFF181B22) else Color(0xFFFFFFFF)
    // cardAlt 保持比 card 更亮：工具卡/思考块是浮在内容前面的次级表面。
    val cardAlt = if (dark) Color(0xFF232830) else Color(0xFFF7F8FB)
    // 次级控件底：cardAlt 向文字色掺一档，与 card/cardAlt 两层表面都拉开，
    // 按钮/胶囊/徽标落在任何一层上都显形（同色隐形=右侧假留白，真机实证）。
    val controlFaint = androidx.compose.ui.graphics.lerp(cardAlt, if (dark) Color(0xFFF2F4F8) else Color(0xFF14161B), if (dark) 0.04f else 0.025f)
    val controlSoft = androidx.compose.ui.graphics.lerp(cardAlt, if (dark) Color(0xFFF2F4F8) else Color(0xFF14161B), if (dark) 0.08f else 0.06f)
    val controlStrong = androidx.compose.ui.graphics.lerp(cardAlt, if (dark) Color(0xFFF2F4F8) else Color(0xFF14161B), if (dark) 0.16f else 0.13f)
    val textMain = if (dark) Color(0xFFF2F4F8) else Color(0xFF14161B)
    // 浅色 textSub 636B78 落 ControlSoft 仅 4.47:1，压一档到 5C646F 过 AA
    val textSub = if (dark) Color(0xFFA9B2C0) else Color(0xFF5C646F)
    // textDim 浅色 9199A6 在白卡上仅 2.87:1（说明全显但太淡等于没显）→ 67707E：
    // 白卡 5.0:1、灰底 4.5:1，过 WCAG AA。暗色 828C9B 在卡上 5.1:1 本就达标，不动。
    val textDim = if (dark) Color(0xFF8A95A5) else Color(0xFF67707E)
    // line 2E3238(1.24:1) → 38414F(1.48:1)：玻璃感的边界靠这圈线立起来。
    val line = if (dark) Color(0xFF323843) else Color(0xFFE8EAF0)
    val accentSoft = androidx.compose.ui.graphics.lerp(accent, if (dark) card else Color.White, 0.88f)
    val accentDeep = androidx.compose.ui.graphics.lerp(accent, if (dark) Color.White else Color.Black, 0.22f)
    // 主按钮底：明暗都压黑（暗色 accentDeep 提亮、垫白字对比更差）。
    // 压黑比例按亮度自适应：固定 22% 只够默认绿，海洋/晨雾等亮主色白字仍 <4.5:1；
    // 逐步压到相对亮度 ≤0.183（白字 4.5:1 的界）为止，默认绿在 22% 即达标、不变色。
    var strongMix = 0.22f
    var accentStrong = androidx.compose.ui.graphics.lerp(accent, Color.Black, strongMix)
    while (accentStrong.luminance() > 0.183f && strongMix < 0.65f) {
        strongMix += 0.03f
        accentStrong = androidx.compose.ui.graphics.lerp(accent, Color.Black, strongMix)
    }
    val warn = if (dark) Color(0xFFF2BD68) else Color(0xFFE07C00)
    val warnSoft = if (dark) Color(0xFF3A2E18) else Color(0xFFFFF3E3)
    val danger = if (dark) Color(0xFFF07883) else Color(0xFFDB4A44)
    val dangerSoft = if (dark) Color(0xFF3A2220) else Color(0xFFFCECEB)
    val accentLine = if (dark) androidx.compose.ui.graphics.lerp(accent, card, 0.55f)
                     else androidx.compose.ui.graphics.lerp(accent, Color.White, 0.62f)
    // 关闭态开关轨道：旧值 DCE0E5 配白色 thumb，在白色弹窗上对比仅约 1.3:1，
    // 几乎看不出轮廓。改深后轨道对白底约 2:1，thumb 边界也清楚了。
    val track = if (dark) Color(0xFF4A5462) else Color(0xFFAEB6C2)
    fun r(base: Float) = (base * radiusScale).coerceIn(4f, 40f).dp
    return JiShuColors(
        dark = dark, bg = bg, card = card, cardAlt = cardAlt,
        controlFaint = controlFaint, controlSoft = controlSoft, controlStrong = controlStrong,
        accent = accent, accentSoft = accentSoft, accentDeep = accentDeep, accentStrong = accentStrong,
        textMain = textMain, textSub = textSub, textDim = textDim, line = line,
        warn = warn, warnSoft = warnSoft, danger = danger, dangerSoft = dangerSoft,
        cardRadius = r(24f), bubbleRadius = r(22f), fieldRadius = r(16f),
        chipRadius = r(11f), buttonRadius = r(16f),
        accentLine = accentLine, track = track, glassAlpha = glassAlpha,
    )
}

val LocalJiShuColors = androidx.compose.runtime.staticCompositionLocalOf { jiShuColors(false, Color(0xFF00A870), 1f) }

/** 分组语义色：从用户主色派生，换主色时分类色跟着走，暗色下不再出现扎眼纯绿块。 */
@Composable
fun tintFor(kind: Int): Color {
    val c = LocalJiShuColors.current
    val base = c.accent
    val mix = if (c.dark) 0.45f else 0.55f
    return when (kind) {
        0 -> base                                                           // 动作 / 核心
        1 -> androidx.compose.ui.graphics.lerp(base, Color(0xFF8B5CF6), mix) // 人格 / 外观
        2 -> androidx.compose.ui.graphics.lerp(base, Color(0xFF3A7BD5), mix) // 工程 / 运行时
        3 -> c.textSub                                                      // 系统 / 数据
        4 -> c.warn                                                         // 技能 / 自动化
        else -> c.accentDeep
    }
}

/* 主题配置（模块六）：纯数据，AppState 持有并持久化到 Prefs */
/**
 * 对话排版的三项缩放（字号 / 行距 / 代码字号），一次提供给消息流子树。
 *
 * 字号走 [LocalDensity] 的 `fontScale`：`.sp` 换算成 px 时乘 `density * fontScale`，
 * 而 `.dp` 只用 `density`——所以只放大字号、间距和卡片尺寸一像素不动。
 * 行距与代码字号**没法**靠 fontScale 表达（那是整段一起乘），所以各给一个 CompositionLocal，
 * 由 [dev.jishu.agent.ui.MdText] 里读。
 *
 * 为什么要有这三个：`lineHeightScale` 与 `codeFontScale` 早在主题配置里存在、
 * 设置页也各有一个滑块，但**从来没接到渲染上**（只在用户气泡一行和思考区两处硬乘了系数），
 * 滑块拖了没反应。现在统一走这里，三个滑块都生效。
 */
val LocalChatLineScale = androidx.compose.runtime.staticCompositionLocalOf { 1f }
val LocalCodeFontScale = androidx.compose.runtime.staticCompositionLocalOf { 1f }

@Composable
fun ChatFontScale(
    scale: Float,
    lineScale: Float = 1f,
    codeScale: Float = 1f,
    content: @Composable () -> Unit,
) {
    if (scale == 1f && lineScale == 1f && codeScale == 1f) { content(); return }
    val d = androidx.compose.ui.platform.LocalDensity.current
    androidx.compose.runtime.CompositionLocalProvider(
        androidx.compose.ui.platform.LocalDensity provides object : androidx.compose.ui.unit.Density {
            override val density: Float = d.density
            override val fontScale: Float = d.fontScale * scale
        },
        LocalChatLineScale provides lineScale,
        LocalCodeFontScale provides codeScale,
    ) { content() }
}

/* ---------------- 主题配置模型 ---------------- */

/**
 * 明暗模式三档。旧版只有「暗色模式」一个布尔开关，升级时按旧值迁移：
 * 开 → [DARK]，关 → [LIGHT]，用户原来的选择不丢（见 ThemeState 迁移）。
 */
enum class ThemeMode {
    LIGHT, DARK, SYSTEM;

    val label: String
        get() = when (this) {
            LIGHT -> "浅色"
            DARK -> "深色"
            SYSTEM -> "跟随系统"
        }

    companion object {
        /** 存档字符串 → 模式；认不出（旧存档没有这个键）返回 null，调用方走旧布尔迁移。 */
        fun fromStored(s: String?): ThemeMode? = when (s) {
            "light" -> LIGHT
            "dark" -> DARK
            "system" -> SYSTEM
            else -> null
        }
    }

    fun toStored(): String = when (this) {
        LIGHT -> "light"
        DARK -> "dark"
        SYSTEM -> "system"
    }
}

/** 旧存档没有模式键时，按旧「暗色模式」布尔迁移，绝不擅自改成跟随系统。 */
fun migrateThemeMode(storedMode: String?, legacyDark: Boolean): ThemeMode =
    ThemeMode.fromStored(storedMode) ?: if (legacyDark) ThemeMode.DARK else ThemeMode.LIGHT

/** 默认主色（机枢绿）。明/暗两槽的初始值都是它。 */
val DEFAULT_ACCENT_ARGB: Int = 0xFF00A870.toInt()

/**
 * 一整套主题配置：明暗模式、明/暗各一份主色、缩放、卡片高光、栏板玻璃。
 *
 * 栏板玻璃（顶栏半透明）以前是独立于主题的一套设置，套预设/存主题都不带它；
 * 现在收进这里，预设、我的主题、主题码都完整包含，[dev.jishu.agent.ui.ThemeState.glassCfg]
 * 只是它的派生视图。注意与 [glassAlpha] 区分：那个是卡片表面的高光强度，
 * [barGlassAlpha] 是栏板的不透明度，两回事、两个滑块。
 */
data class ThemeConfig(
    val mode: ThemeMode = ThemeMode.LIGHT,
    /** 浅色时的主色。明/暗分别记，切换模式不互相冲掉（旧单主色迁移时两槽都填旧值）。 */
    val accentLightArgb: Int = DEFAULT_ACCENT_ARGB,
    /** 深色时的主色。 */
    val accentDarkArgb: Int = DEFAULT_ACCENT_ARGB,
    val radiusScale: Float = 1f,
    val fontScale: Float = 1f,
    val lineHeightScale: Float = 1f,
    val codeFontScale: Float = 1f,
    // 卡片高光强度（0~0.4）：0=纯色卡片，0.14=默认，越大上沿反射越亮
    val glassAlpha: Float = 0.14f,
    /**
     * 对话正文单独的字号缩放（0.8~1.6）。
     *
     * 与 [fontScale] 的区别：那个经 LocalDensity 对所有 sp 生效（按钮/副标题也跟着变），
     * 这个只乘聊天消息正文，用来单独把正文调大而其它界面不变。
     */
    val chatFontScale: Float = 1f,
    /** 栏板玻璃：二级页顶栏开关。 */
    val barGlassTop: Boolean = true,
    /** 栏板玻璃：对话页顶栏开关。 */
    val barGlassChat: Boolean = false,
    /** 栏板玻璃不透明度（0.5~1.0，越高越实）。 */
    val barGlassAlpha: Float = 0.88f,
) {
    /** 当前实际明暗：跟随系统时看系统，其余两档就是字面意思。 */
    fun resolvedDark(systemDark: Boolean): Boolean = when (mode) {
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
        ThemeMode.SYSTEM -> systemDark
    }

    /** 某个明暗下生效的主色。 */
    fun accentArgbFor(dark: Boolean): Int = if (dark) accentDarkArgb else accentLightArgb

    /** 只改某个明暗的主色，另一槽原样保留。 */
    fun withAccent(dark: Boolean, argb: Int): ThemeConfig =
        if (dark) copy(accentDarkArgb = argb) else copy(accentLightArgb = argb)

    /** 栏板玻璃的派生视图（各页顶栏读这个）。 */
    val barGlass: dev.jishu.agent.core.GlassCfg
        get() = dev.jishu.agent.core.GlassCfg(barGlassTop, barGlassChat, barGlassAlpha)

    fun withBarGlass(g: dev.jishu.agent.core.GlassCfg): ThemeConfig = copy(
        barGlassTop = g.top,
        barGlassChat = g.chat,
        barGlassAlpha = dev.jishu.agent.core.clampGlassAlpha(g.alpha),
    )

    /**
     * 数值收敛到滑块范围、主色强制不透明。导入主题码/读旧存档后统一过一遍，
     * 外来数值再离谱也只会落到边界上，不会把界面撑坏。
     */
    fun sanitized(): ThemeConfig {
        // NaN 过 coerceIn 还是 NaN（比较全 false），会一路毒到字号/圆角计算；
        // 单独兜底回该项默认值。±Infinity coerceIn 能收敛到边界，不用特殊处理。
        fun Float.clampOr(default: Float, min: Float, max: Float): Float =
            if (isNaN()) default else coerceIn(min, max)
        return copy(
            accentLightArgb = accentLightArgb or 0xFF000000.toInt(),
            accentDarkArgb = accentDarkArgb or 0xFF000000.toInt(),
            radiusScale = radiusScale.clampOr(1f, 0.5f, 1.6f),
            fontScale = fontScale.clampOr(1f, 0.85f, 1.3f),
            lineHeightScale = lineHeightScale.clampOr(1f, 0.9f, 1.5f),
            codeFontScale = codeFontScale.clampOr(1f, 0.8f, 1.5f),
            glassAlpha = glassAlpha.clampOr(0.14f, 0f, 0.4f),
            chatFontScale = chatFontScale.clampOr(1f, 0.8f, 1.6f),
            barGlassAlpha = dev.jishu.agent.core.clampGlassAlpha(barGlassAlpha),
        )
    }
}

/* ---------------- 主题序列化 / 主题码 ---------------- */

/**
 * 当前主题码格式（v2）：前缀 + 12 段逗号分隔。
 * 段序：模式(0浅/1深/2跟随), 浅主色, 深主色, 圆角, 字号, 行距, 代码字号,
 * 卡片高光, 对话字号, 栏板玻璃二级页, 栏板玻璃对话页, 栏板不透明度。
 * 顺序固定，别随意插入字段；要加字段就升 v3 前缀。
 */
const val THEME_CODE_PREFIX = "JiShuTheme:v2:"

fun encodeThemeConfig(cfg: ThemeConfig): String = THEME_CODE_PREFIX + listOf(
    cfg.mode.ordinal, cfg.accentLightArgb, cfg.accentDarkArgb, cfg.radiusScale, cfg.fontScale,
    cfg.lineHeightScale, cfg.codeFontScale, cfg.glassAlpha, cfg.chatFontScale,
    cfg.barGlassTop, cfg.barGlassChat, cfg.barGlassAlpha,
).joinToString(",")

/** 主题码解析结果：失败带一句能直接给用户看的原因，不让用户对着「导入失败」猜。 */
sealed interface ThemeDecodeResult {
    /** [legacy] = 旧版主题码（不含模式三档/双主色/栏板玻璃，栏板保留当前设置）。 */
    data class Ok(val cfg: ThemeConfig, val legacy: Boolean) : ThemeDecodeResult
    data class Err(val reason: String) : ThemeDecodeResult
}

/**
 * 解析主题码，兼容三种输入：
 *  - v2 前缀码（当前分享格式；粘贴时前后带杂字也能抠出来）
 *  - 旧版 8 段 / 7 段裸数字串（旧「我的主题」存档与旧分享码）：明暗布尔 → 浅/深档，
 *    单主色同时填明暗两槽，栏板玻璃用 [fallbackBarGlass]（即保留当前设置，不被旧码冲掉）
 *  - 其余一律 [ThemeDecodeResult.Err] 并说明哪一段不对
 */
fun decodeThemeConfigResult(
    s: String,
    fallbackBarGlass: dev.jishu.agent.core.GlassCfg = dev.jishu.agent.core.GlassCfg(),
): ThemeDecodeResult {
    val raw = s.trim()
    if (raw.isEmpty()) return ThemeDecodeResult.Err("主题码是空的，先把整段主题码粘贴进来再导入。")
    val prefixAt = raw.indexOf(THEME_CODE_PREFIX)
    // 粘贴常把句末标点一起带进来（中文和 ASCII 都算）：整段码以数字/true/false
    // 结尾，尾随标点不可能是码的一部分，抠 token 后统一削掉再解析。
    fun String.trimTrailingPunct(): String = trimEnd(
        '。', '，', '、', '；', '：', '！', '？', '）', '】', '》', '"', '\'',
        '.', ',', ';', ':', '!', '?', ')', ']', '}', '>', '`',
    )
    return if (prefixAt >= 0) {
        // 粘贴常带前后缀文字：从前缀抠到第一个空白为止
        val token = raw.substring(prefixAt).takeWhile { !it.isWhitespace() }.trimTrailingPunct()
        decodeThemeCodeV2(token.removePrefix(THEME_CODE_PREFIX))
    } else {
        decodeThemeCodeLegacy(
            raw.takeWhile { !it.isWhitespace() }.trimTrailingPunct(),
            fallbackBarGlass,
        )
    }
}

private fun decodeThemeCodeV2(body: String): ThemeDecodeResult {
    val p = body.split(",")
    if (p.size != 12) {
        return ThemeDecodeResult.Err(
            "主题码字段不全：应有 12 段，实际 ${p.size} 段，多半是复制时少了一截，请整段重新复制。"
        )
    }
    val names = listOf(
        "明暗模式", "浅色主色", "深色主色", "圆角", "字号", "行距",
        "代码字号", "卡片高光", "对话字号", "栏板玻璃（二级页）", "栏板玻璃（对话页）", "栏板不透明度",
    )
    fun err(i: Int) = ThemeDecodeResult.Err("主题码第 ${i + 1} 段「${names[i]}」的值「${p[i]}」不合法，这段码可能被改动过。")
    val modeOrd = p[0].toIntOrNull() ?: return err(0)
    val mode = ThemeMode.entries.getOrNull(modeOrd) ?: return err(0)
    val accentLight = p[1].toIntOrNull() ?: return err(1)
    val accentDark = p[2].toIntOrNull() ?: return err(2)
    val floats = FloatArray(6)
    for (i in 0 until 6) {
        val v = p[3 + i].toFloatOrNull()
        if (v == null || !v.isFinite()) return err(3 + i)
        floats[i] = v
    }
    val barTop = p[9].toBooleanStrictOrNull() ?: return err(9)
    val barChat = p[10].toBooleanStrictOrNull() ?: return err(10)
    val barAlpha = p[11].toFloatOrNull()
    if (barAlpha == null || !barAlpha.isFinite()) return err(11)
    return ThemeDecodeResult.Ok(
        ThemeConfig(
            mode = mode,
            accentLightArgb = accentLight,
            accentDarkArgb = accentDark,
            radiusScale = floats[0],
            fontScale = floats[1],
            lineHeightScale = floats[2],
            codeFontScale = floats[3],
            glassAlpha = floats[4],
            chatFontScale = floats[5],
            barGlassTop = barTop,
            barGlassChat = barChat,
            barGlassAlpha = barAlpha,
        ).sanitized(),
        legacy = false,
    )
}

private fun decodeThemeCodeLegacy(
    body: String,
    fallbackBarGlass: dev.jishu.agent.core.GlassCfg,
): ThemeDecodeResult {
    val p = body.split(",")
    if (p.size != 7 && p.size != 8) {
        return ThemeDecodeResult.Err(
            "认不出这个主题码：既不是以 $THEME_CODE_PREFIX 开头的新版码，也不是旧版的 7/8 段数字串，请确认复制的是完整主题码。"
        )
    }
    val dark = p[0].toBooleanStrictOrNull()
        ?: return ThemeDecodeResult.Err("旧版主题码第 1 段「明暗」的值「${p[0]}」不合法，这段码可能被改动过。")
    val accent = p[1].toIntOrNull()
        ?: return ThemeDecodeResult.Err("旧版主题码第 2 段「主色」的值「${p[1]}」不合法，这段码可能被改动过。")
    val names = listOf("圆角", "字号", "行距", "代码字号", "卡片高光", "对话字号")
    val floats = FloatArray(6) { 1f }
    for (i in 2 until p.size) {
        val v = p[i].toFloatOrNull()
        if (v == null || !v.isFinite()) {
            return ThemeDecodeResult.Err("旧版主题码第 ${i + 1} 段「${names[i - 2]}」的值「${p[i]}」不合法，这段码可能被改动过。")
        }
        floats[i - 2] = v
    }
    return ThemeDecodeResult.Ok(
        ThemeConfig(
            mode = if (dark) ThemeMode.DARK else ThemeMode.LIGHT,
            // 旧版只有一个主色：明暗两槽都填它，之后各自改互不影响
            accentLightArgb = accent,
            accentDarkArgb = accent,
            radiusScale = floats[0],
            fontScale = floats[1],
            lineHeightScale = floats[2],
            codeFontScale = floats[3],
            glassAlpha = floats[4],
            chatFontScale = floats[5],
            // 旧码没有栏板玻璃：保留当前设置，不拿默认值冲掉用户的开关
            barGlassTop = fallbackBarGlass.top,
            barGlassChat = fallbackBarGlass.chat,
            barGlassAlpha = fallbackBarGlass.alpha,
        ).sanitized(),
        legacy = true,
    )
}

/** 解析主题码，失败返回 null（不需要错误原因的调用点用这个）。 */
fun decodeThemeConfig(
    s: String,
    fallbackBarGlass: dev.jishu.agent.core.GlassCfg = dev.jishu.agent.core.GlassCfg(),
): ThemeConfig? = (decodeThemeConfigResult(s, fallbackBarGlass) as? ThemeDecodeResult.Ok)?.cfg

/* ---------------- 预设主题 ---------------- */

/**
 * 一套预设。套用时只覆盖它声明的项：模式、该明暗的主色、圆角、卡片高光、栏板玻璃；
 * 字号/行距/代码字号等阅读参数保留用户微调，另一明暗的主色也不动。
 * [desc] 必须如实写清包含什么——尤其玻璃：卡片高光和栏板玻璃是两回事，别混着说。
 */
data class ThemePreset(
    val name: String,
    val desc: String,
    val mode: ThemeMode,
    val accentArgb: Int,
    val radiusScale: Float = 1f,
    val glassAlpha: Float = 0.14f,
    val barGlass: dev.jishu.agent.core.GlassCfg = dev.jishu.agent.core.GlassCfg(),
)

val themePresets: List<ThemePreset> = listOf(
    ThemePreset(
        name = "暗夜",
        desc = "深色底 + 机枢绿主色；二级页栏板玻璃开，对话页关。",
        mode = ThemeMode.DARK,
        accentArgb = 0xFF00A870.toInt(),
    ),
    ThemePreset(
        name = "纸白",
        desc = "浅色底 + 蓝主色；二级页栏板玻璃开，对话页关。",
        mode = ThemeMode.LIGHT,
        accentArgb = 0xFF3B82F6.toInt(),
    ),
    ThemePreset(
        name = "海洋",
        desc = "深色底 + 青主色，圆角更大；二级页栏板玻璃开且更透，对话页关。",
        mode = ThemeMode.DARK,
        accentArgb = 0xFF06B6D4.toInt(),
        radiusScale = 1.15f,
        barGlass = dev.jishu.agent.core.GlassCfg(top = true, chat = false, alpha = 0.82f),
    ),
    ThemePreset(
        name = "森林",
        desc = "浅色底 + 绿主色，圆角更收；二级页栏板玻璃开，对话页关。",
        mode = ThemeMode.LIGHT,
        accentArgb = 0xFF10B981.toInt(),
        radiusScale = 0.85f,
    ),
    ThemePreset(
        name = "曜石",
        desc = "深色底 + 紫主色；卡片高光更强，二级页与对话页栏板玻璃都开且更透。",
        mode = ThemeMode.DARK,
        accentArgb = 0xFF9B9AFB.toInt(),
        glassAlpha = 0.24f,
        barGlass = dev.jishu.agent.core.GlassCfg(top = true, chat = true, alpha = 0.78f),
    ),
    ThemePreset(
        name = "晨雾",
        desc = "浅色底 + 橙主色；二级页栏板玻璃开，对话页关。",
        mode = ThemeMode.LIGHT,
        accentArgb = 0xFFF59E0B.toInt(),
        barGlass = dev.jishu.agent.core.GlassCfg(top = true, chat = false, alpha = 0.90f),
    ),
)

/** 把预设套到当前配置上（覆盖范围见 [ThemePreset] 说明）。 */
fun ThemeConfig.withPreset(p: ThemePreset): ThemeConfig = copy(
    mode = p.mode,
    radiusScale = p.radiusScale,
    glassAlpha = p.glassAlpha,
).withAccent(dark = p.mode == ThemeMode.DARK, argb = p.accentArgb)
    .withBarGlass(p.barGlass)

/**
 * 当前配置是否与预设完全一致（只比预设覆盖的项）。
 * 套过预设又微调过 → 不一致，界面据此显示「基于某预设已修改」。
 */
fun ThemeConfig.matchesPreset(p: ThemePreset): Boolean =
    mode == p.mode &&
        accentArgbFor(p.mode == ThemeMode.DARK) == p.accentArgb &&
        kotlin.math.abs(radiusScale - p.radiusScale) < 0.001f &&
        kotlin.math.abs(glassAlpha - p.glassAlpha) < 0.001f &&
        barGlassTop == p.barGlass.top &&
        barGlassChat == p.barGlass.chat &&
        kotlin.math.abs(barGlassAlpha - p.barGlass.alpha) < 0.001f

/* ---------------- 我的主题（多槽命名存档） ---------------- */

/**
 * 一个命名主题槽。存的是主题码原文而不是解码后的配置：
 * 旧版单槽迁移过来的码不含栏板玻璃，套用时要按「保留当前栏板」解码，
 * 提前解码成配置就会把这层语义丢掉。
 */
data class NamedTheme(val name: String, val code: String) {
    fun config(
        fallbackBarGlass: dev.jishu.agent.core.GlassCfg = dev.jishu.agent.core.GlassCfg(),
    ): ThemeConfig? = decodeThemeConfig(code, fallbackBarGlass)
}

/** 多槽存档序列化：一行一个，名字 URL 编码后与主题码用制表符分隔（名字里有逗号/空格都不怕）。 */
fun encodeSavedThemes(list: List<NamedTheme>): String = list.joinToString("\n") {
    java.net.URLEncoder.encode(it.name, "UTF-8") + "\t" + it.code
}

/** 解析多槽存档；坏行跳过、同名只留第一个，一行坏不拖垮整份列表。 */
fun decodeSavedThemes(raw: String): List<NamedTheme> {
    if (raw.isBlank()) return emptyList()
    val seen = HashSet<String>()
    return raw.split("\n").mapNotNull { line ->
        val tab = line.indexOf('\t')
        if (tab <= 0) return@mapNotNull null
        val name = try {
            java.net.URLDecoder.decode(line.substring(0, tab), "UTF-8")
        } catch (e: Exception) {
            return@mapNotNull null
        }.trim()
        val code = line.substring(tab + 1).trim()
        if (name.isEmpty() || code.isEmpty() || !seen.add(name)) null
        else NamedTheme(name, code)
    }
}

/** 旧版单槽「我的主题」迁移成多槽列表的第一项；旧码解不出就不迁（不造假槽）。 */
fun migrateLegacySavedTheme(oldCode: String): List<NamedTheme> =
    if (oldCode.isNotBlank() && decodeThemeConfig(oldCode) != null) {
        listOf(NamedTheme("我的主题", oldCode.trim()))
    } else {
        emptyList()
    }

/** 主题名规范化：去首尾空白、内部连续空白（含粘贴带进来的制表符/换行）压成一个空格。 */
fun normalizeThemeName(name: String): String = name.trim().replace(Regex("\\s+"), " ")

/** 没填名字保存时自动起一个不重名的：「我的主题 1」「我的主题 2」… */
fun nextAutoThemeName(existing: List<NamedTheme>): String {
    val names = existing.map { it.name }.toSet()
    var i = 1
    while ("我的主题 $i" in names) i++
    return "我的主题 $i"
}

/* ---------------- 自定义主色 hex ---------------- */

/** ARGB → 「#RRGGBB」回填文本。 */
fun hexOfArgb(argb: Int): String = "#%06X".format(argb and 0xFFFFFF)

/** hex 解析结果：成功给颜色，失败给一句能直接显示的原因。 */
data class HexParse(val argb: Int?, val error: String?)

/**
 * 解析自定义主色，接受 #RRGGBB / RRGGBB / #RGB 简写，全角井号也认。
 * 失败原因具体到「几位不对 / 哪个字符不对」，不让用户对着没反应的按钮猜。
 */
fun parseHexColorDetailed(input: String): HexParse {
    val t = input.trim().replace('＃', '#').removePrefix("#").trim()
    if (t.isEmpty()) return HexParse(null, "还没填颜色。格式是 #RRGGBB，比如 #7C4DFF。")
    val bad = t.firstOrNull { it !in '0'..'9' && it !in 'a'..'f' && it !in 'A'..'F' }
    if (bad != null) {
        return HexParse(null, "「$bad」不是十六进制字符，只能用 0-9 和 A-F，比如 #7C4DFF。")
    }
    return when (t.length) {
        6 -> HexParse((0xFF000000L or t.toLong(16)).toInt(), null)
        3 -> {
            val expanded = t.map { "$it$it" }.joinToString("")
            HexParse((0xFF000000L or expanded.toLong(16)).toInt(), null)
        }
        else -> HexParse(null, "需要 6 位十六进制（#RRGGBB），你填了 ${t.length} 位。")
    }
}

/** 解析 #RRGGBB / RRGGBB，失败返回 null。 */
fun parseHexColor(input: String): Int? = parseHexColorDetailed(input).argb


/* ---------------- 分段控件（Expressive ButtonGroup 思路，手写，零新增依赖） ---------------- */

/**
 * 一体式分段选择：外框连成一体，选中项是一块高亮胶囊，表达「多选一」。
 * 相比一排分散的 JPill，边界更清楚、选中态更聚焦。纯表现层，选中回调由调用方处理。
 *
 * 批5 评估后保留自研，不换 COUI SegmentButton：唯一调用点是主题预设，
 * selectedIndex 可为 -1（用户调过滑杆、无预设命中），COUI 文档未声明
 * 支持无选中态，硬迁要么误显第一项选中、要么赌它不崩，都不值。
 * 等 COUI 明确支持 -1 或调用点不再需要无选中态时再迁。
 */
@Composable
fun JSegmented(
    items: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(999.dp)),
        color = CardAlt,
        border = BorderStroke(1.dp, Line),
    ) {
        Row(Modifier.padding(3.dp)) {
            items.forEachIndexed { i, label ->
                val on = i == selectedIndex
                // 颜色平滑过渡，点击仍有即时刻度感；不引入持续动画
                val segBg by androidx.compose.animation.animateColorAsState(
                    targetValue = if (on) Card else Color.Transparent,
                    animationSpec = spring(stiffness = Spring.StiffnessMedium),
                    label = "seg_bg_$i",
                )
                val segFg by androidx.compose.animation.animateColorAsState(
                    targetValue = if (on) TextMain else TextSub,
                    animationSpec = spring(stiffness = Spring.StiffnessMedium),
                    label = "seg_fg_$i",
                )
                Box(
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(999.dp))
                        .background(segBg)
                        .clickable { onSelect(i) }
                        .padding(horizontal = 4.dp, vertical = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        label,
                        color = segFg,
                        fontSize = 13.sp,
                        fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
