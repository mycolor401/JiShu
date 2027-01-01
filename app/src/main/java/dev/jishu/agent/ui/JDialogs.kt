package dev.jishu.agent.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import io.github.suqi8.coui.kmp.basic.Button
import io.github.suqi8.coui.kmp.basic.ButtonDefaults
import io.github.suqi8.coui.kmp.window.WindowDialog

/** 弹窗按钮行内标记：JButton/JDialogTextButton 见此标记自动 fillMaxWidth，
 * 配合 JAlertDialog 的 weight 分配实现 COUI DialogButtonBar 式等宽填充。
 * 根因：COUI Button 默认 minWidth=132dp（大档），三按钮行总宽超面板，
 * Row 先测 dismiss 两按钮各占 132，confirm 被挤成竖条（真机实证）。
 * 槽外（正文表单按钮）不提供此标记，不受影响。 */
internal val LocalDialogButtonFill = compositionLocalOf { false }

/**
 * COUI 迁移批3：弹窗/菜单包装层。
 *
 * 路线选择：根部 COUI Scaffold 宿主已撤（拦截右缘返回手势，真机实证），
 * 故不用 OverlayDialog/OverlayDropdownMenu（依赖 Scaffold 的 COUIPopupHost），
 * 弹窗走窗口级 WindowDialog（官方文档：无需 Scaffold、任意作用域可用、
 * 支持系统返回手势关闭）。禁止再加全屏根宿主。菜单是例外：WindowListPopup
 * 是 Dialog 窗口必然抢焦点收键盘，JMenu 改走非焦点 Compose Popup（见下）。
 *
 * JAlertDialog 签名对齐原 M3 AlertDialog 的在用参数子集，50 处调用点只改名；
 * containerColor 透传为面板底色，shape 保留参数兼容但不再生效
 * （圆角由 COUI DialogDefaults 决定，45dp 量级/贴底形态）。
 * title/text 是任意 composable（表单/列表），不走 WindowDialog 的
 * String 型 title/summary，渲染在 content 槽内；content 槽官方为无内边距，
 * 这里按 COUI insideMargin 口径自加 24dp 横向内边距。
 */
@Composable
fun JAlertDialog(
    onDismissRequest: () -> Unit,
    // 可空：纯菜单/列表型弹窗无按钮行（如文件长按菜单），传 null 不渲染按钮行
    confirmButton: (@Composable () -> Unit)? = null,
    modifier: Modifier = Modifier,
    dismissButton: (@Composable () -> Unit)? = null,
    // 三按钮弹窗的第三个槽（删除/恢复默认等，排在 dismiss 左侧）：
    // 必须与 dismiss/confirm 平级各占 weight(1f) 才真等分——塞进 dismiss 槽
    // 内 Row 再等分是 1/4+1/4+1/2，保存宽一倍（真机实证）。
    secondaryButton: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
    containerColor: Color = Card,
    @Suppress("UNUSED_PARAMETER") shape: Shape = CardShape,
) {
    WindowDialog(
        show = true,
        modifier = modifier,
        backgroundColor = containerColor,
        onDismissRequest = onDismissRequest,
    ) {
        Column(Modifier.fillMaxWidth()) {
            if (title != null) {
                Box(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 24.dp)) {
                    title()
                }
            }
            if (text != null) {
                // 面板最大高 600dp（DialogDefaults.MaxHeight）：正文封顶 460dp，
                // 保证标题+按钮行不被挤出面板；正文内部自带滚动/heightIn 的
                // 调用点会被此约束自然压低，不产生嵌套滚动。
                Box(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 460.dp)
                        .padding(
                            start = 24.dp, end = 24.dp,
                            top = if (title != null) 12.dp else 24.dp,
                        ),
                ) {
                    text()
                }
            }
            // 按钮行等宽填充（COUI DialogButtonBar 口径）：每个槽 weight(1f)，
            // 单按钮占满整行、两按钮各半、三按钮各 1/3，间距统一 8dp。
            if (secondaryButton != null || dismissButton != null || confirmButton != null) {
                CompositionLocalProvider(LocalDialogButtonFill provides true) {
                    Row(
                        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (secondaryButton != null) {
                            Box(Modifier.weight(1f)) { secondaryButton() }
                        }
                        if (dismissButton != null) {
                            Box(Modifier.weight(1f)) { dismissButton() }
                        }
                        if (confirmButton != null) {
                            Box(Modifier.weight(1f)) { confirmButton() }
                        }
                    }
                }
            }
        }
    }
}

/**
 * 弹窗按钮槽内的次要按钮：与 JButton(small=true) 同走 COUI Button Small 档，
 * 同高同基线（批0+1 错位教训：M3 TextButton 裸文字与 COUI 胶囊混排必错位）。
 * 底色统一 CardAlt，文字色由调用点内层 Text 自带（Danger/TextSub/AccentDeep），
 * 故删除类按钮是「灰底红字」而非淡红底，语义靠字色区分。
 * contentPadding 保留参数兼容（原 M3 签名），不再生效。
 */
@Composable
fun JDialogTextButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    @Suppress("UNUSED_PARAMETER") contentPadding: PaddingValues = PaddingValues(0.dp),
    content: @Composable RowScope.() -> Unit,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = if (LocalDialogButtonFill.current) modifier.fillMaxWidth() else modifier,
        cornerRadius = ButtonDefaults.CornerRadiusSmall,
        // 与 JButton(small=true) 同口径显式钉尺寸（56×30dp），不用 COUI
        // Small 默认档，保证弹窗钮与页内 small 钮同高同基线
        minWidth = 56.dp,
        minHeight = 30.dp,
        insideMargin = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
        colors = ButtonDefaults.buttonColors(
            color = ControlSoft,
            disabledColor = ControlSoft,
            contentColor = TextMain,
            disabledContentColor = TextDim,
        ),
        content = content,
    )
}

/**
 * 菜单包装：签名对齐原 M3 DropdownMenu 在用子集，4 处调用点（发送语义菜单、
 * 对话页顶栏三点、抽屉会话行、会话管理行）共用这一条链路。
 *
 * 【为什么不用 COUI WindowListPopup —— 别改回去】
 * 批3曾走 WindowListPopup，它是 Dialog 窗口、必然抢焦点：主页键盘开着时
 * 长按发送键弹「插话/排队/中断」菜单、或点顶栏三点，输入框丢 IME 连接 →
 * 系统收键盘 → 布局跳一下，关菜单后还得再点输入框才能继续打字（用户实测）。
 * 当时调用点传的 PopupProperties(focusable=false) 被包装层直接丢弃，注释
 * 写着保键盘、实现根本没保。
 *
 * 现在走 Compose Popup 且强制 focusable=false：菜单不抢焦点、不动 IME，
 * 键盘原样留着，选完/点外关闭后可直接继续打字。代价是非焦点 Popup 接不到
 * 返回键，这里统一补 BackHandler（菜单开着时返回只关菜单），调用点不用各自补。
 * properties 只尊重 dismissOnClickOutside，focusable/dismissOnBackPress
 * 一律按上面口径钉死，防止某个调用点传默认值又把键盘抢走。
 */
@Composable
fun JMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    containerColor: Color = Card,
    shape: Shape = CardShape,
    properties: PopupProperties = PopupProperties(),
    content: @Composable () -> Unit,
) {
    BackHandler(enabled = expanded) { onDismissRequest() }
    if (!expanded) return
    val density = LocalDensity.current
    val positionProvider = remember(density) {
        JMenuPositionProvider(
            gapPx = with(density) { 4.dp.roundToPx() },
            marginPx = with(density) { 8.dp.roundToPx() },
        )
    }
    Popup(
        popupPositionProvider = positionProvider,
        onDismissRequest = onDismissRequest,
        properties = PopupProperties(
            focusable = false,
            dismissOnBackPress = false,
            dismissOnClickOutside = properties.dismissOnClickOutside,
        ),
    ) {
        Surface(
            modifier = modifier.widthIn(min = 196.dp, max = 280.dp),
            shape = shape,
            color = containerColor,
            shadowElevation = 6.dp,
            border = BorderStroke(0.5.dp, Line),
        ) {
            Column(
                Modifier
                    // 按最长一项定宽：不加 IntrinsicSize.Max 时 JMenuItem 的
                    // fillMaxWidth 会直接吃满 widthIn 上限，四处菜单一律 280dp
                    .width(IntrinsicSize.Max)
                    .heightIn(max = 480.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(vertical = 8.dp),
            ) {
                content()
            }
        }
    }
}

/**
 * 菜单定位：与锚点（父布局，即各调用点的 Box）右端对齐（RTL 左端），
 * 优先锚点下方，下方放不下翻到上方（发送键在屏底、键盘上方，必然走上方），
 * 四边留 margin 钳制不贴边。windowSize 是可见显示区（键盘开着时已扣掉
 * 键盘高度），发送键锚点在键盘上方、下方空间不够，菜单自然往上翻不压键盘。
 */
private class JMenuPositionProvider(
    private val gapPx: Int,
    private val marginPx: Int,
) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val maxX = (windowSize.width - popupContentSize.width - marginPx).coerceAtLeast(marginPx)
        val x = if (layoutDirection == LayoutDirection.Ltr) {
            anchorBounds.right - popupContentSize.width
        } else {
            anchorBounds.left
        }.coerceIn(marginPx, maxX)
        val below = anchorBounds.bottom + gapPx
        val above = anchorBounds.top - gapPx - popupContentSize.height
        val maxY = (windowSize.height - popupContentSize.height - marginPx).coerceAtLeast(marginPx)
        val y = when {
            below + popupContentSize.height <= windowSize.height - marginPx -> below
            above >= marginPx -> above
            else -> below.coerceIn(marginPx, maxY)
        }
        return IntOffset(x, y)
    }
}

/**
 * 点外关闭的穿透守卫。非焦点 Popup 带 FLAG_NOT_TOUCH_MODAL：点外时菜单
 * 关闭、且那一下同时落到下层——菜单开着再点触发钮会关掉又立刻重开
 * （toggle 关不掉），发送菜单开着点发送键会关菜单的同时把消息发出去。
 * 修法：onDismissRequest 里 markDismissed()，触发钮 onClick 先问
 * shouldIgnoreTrigger()，关闭后 400ms 内的点击视为同一下穿透、吞掉。
 * 点菜单项是调用点直接关菜单、不走 mark，关后立刻再点触发钮不受影响。
 */
class MenuDismissGuard {
    private var lastDismissAtMs = 0L

    fun markDismissed() {
        lastDismissAtMs = System.currentTimeMillis()
    }

    fun shouldIgnoreTrigger(): Boolean =
        System.currentTimeMillis() - lastDismissAtMs < 400L
}

/**
 * 菜单行：text 是任意 composable（带色/字重），无法塞进 COUI DropdownItem
 * 的 String 型 text，故行本体保留自绘（COUI 行高/内边距口径：最小 48dp、
 * 横向 20dp），表面/定位由 JMenu 的 Popup 提供。contentPadding 兼容不生效。
 */
@Composable
fun JMenuItem(
    text: @Composable () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
    @Suppress("UNUSED_PARAMETER") contentPadding: PaddingValues = PaddingValues(0.dp),
) {
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leadingIcon != null) {
            leadingIcon()
            Spacer(Modifier.width(12.dp))
        }
        Box(Modifier.weight(1f)) { text() }
        if (trailingIcon != null) {
            Spacer(Modifier.width(12.dp))
            trailingIcon()
        }
    }
}
