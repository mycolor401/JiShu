# 机枢 UI 高级玻璃拟态 · 落地实施方案 v1

> 基线：`/data/media/0/projects/JiShu`，versionCode 1334，Compose BOM 2023.10.01，minSdk 26 / targetSdk 34。
> 约束：只动 `ui/`；不碰 agent/tools/llm/core/store/gui/runtime/mcp。
> 本文行号基于当前工作区实测，改前先 grep 复核，仓库会漂。

---

## 0. 先说结论：那份档案有 4 处跟这个仓库对不上

| 档案建议 | 本仓库实际情况 | 处置 |
|---|---|---|
| 新建 `ui/theme/AgentColors.kt` + `AgentTheme.kt` | 已有 `ui/Theme.kt` 的 `JiShuColors` / `jiShuColors()` / `LocalJiShuColors` / `JiShuTheme()`，且用户在「主题外观」页可自调暗色·主色·圆角·字号，持久化在 `core/Prefs.kt:517` | **禁止新建**。写死色板会绕过用户设置，用户一改主题这套就死了。改为扩展现有 `jiShuColors()` |
| 新建 `ui/components/` 目录 | 无此目录，15 个 `J*` 组件已成体系在 `Theme.kt`（JCard/JHeader/JButton/JChip/JPill/JField/JSwitchRow/JStat/JDivider/JGroupLabel/JNavRow/JListRow/JRangeRow/JInfoRow/JIconButton） | **禁止新建目录**。新组件追加到 `ui/Glass.kt` 单文件，保持扁平 |
| `Modifier.blur` / RenderEffect 做真磨砂 | 项目 0 处使用。minSdk 26 无 `RenderEffect`（API 31+）；`ChatMessageList` 流式期间每 40ms 重组一次，逐帧重采样背景会在中端机上直接吃滚动 | **不做真 blur**。用「半透明填充 + 顶部高光 + 提亮描边」的伪玻璃，GPU 成本为零 |
| `shadowElevation = 8.dp` | `Theme.kt:213` JCard 注释明确写「层次靠色块和极淡描边，不用阴影」；暗色下 8dp 黑阴影等于没有，浅色下反而把卡片糊成一圈脏边 | **不加投影**。层次用明度差 + 描边 + 高光建立 |

真正该做的，是档案完全没提到的三件事，见下。

---

## 1. 病灶：暗色模式现在是破的

当前 `jiShuColors(dark=true)`（`Theme.kt:756-769`）给的关键值，实测对比度不成立：

| 令牌 | 当前值 | 与相邻层对比度 | 问题 |
|---|---|---|---|
| `bg` | `#14161A` | — | — |
| `card` | `#1E2126` | 对 bg **1.12:1** | 卡片在背景上几乎不可见，「卡片感」为零 |
| `line` | `#2E3238` | 对 card **1.24:1** | 描边看不见，等于没有边界 |
| `textDim` | `#6B7280` | 对 card **3.28:1** | 低于 WCAG AA 4.5:1，11sp 副标题/耗时/模型名暗色下发灰难读 |

**暗色模式「糊成一团」的根因在这里，不是缺玻璃效果。**

另有 18 处硬编码浅色值直接漏进暗色主题，是真实可见的白块：

```
Theme.kt:552-553      JSwitchRow uncheckedTrack     0xFFDCE0E5  → 暗色下开关是一条刺眼白杠
MdText.kt:324         行内代码 Span 背景             0xFFF0F2F5  → 暗色下白底浅字，基本读不到
TerminalScreen.kt:365 "su 可用" chip 底              0xFFE3F4EC
TerminalScreen.kt:384 Switch 未选中轨                0xFFD6DAE0
SettingsScreen.kt:342 / 466 / 1565 / 1833 / 2516  选中描边 0xFFBFE8D8
SettingsScreen.kt:1840 未选中描边                    0xFFDCE0E5
SettingsScreen.kt:2033 能力卡展开描边                0xFFCFEDE1
ToolsScreen.kt:805    能力卡展开描边                 0xFFCFEDE1
InPlaceSelect.kt:117  下拉面板底                     0xFF2A2E35  → 反向 bug：浅色主题下是一块黑
```

还有两套写死的饱和分类色，暗色下对比度不足且不跟主色走：

```
ToolsScreen.kt:782-787    CapTint: 00A870 / 8B5CF6 / 3A7BD5 / 6B7280 / E07C00
SettingsScreen.kt:129-133 分组色: 00A870 / 3A7BD5 / E07C00 / 6B7280 / 8B5CF6
```

**所以顺序必须先补病灶、后上玻璃。** 在一堆白块上刷玻璃，只会更脏。

---

## 2. P0 · 修暗色令牌（半小时，收益最大）

改一处 `jiShuColors()`，全 App 生效。`Theme.kt:753-776` 整体替换：

```kotlin
fun jiShuColors(dark: Boolean, accent: Color, radiusScale: Float): JiShuColors {
    // 暗色分层策略：靠「明度差 + 提亮描边 + 顶部高光」建立层次，不靠阴影。
    // 实测旧值 card/bg 只有 1.12:1、line/card 1.24:1，卡片和背景糊成一片，
    // 这是暗色模式看不出卡片结构的原因，不是缺模糊效果。
    val bg = if (dark) Color(0xFF0F1218) else Color(0xFFEEF0F3)
    val card = if (dark) Color(0xFF1F2630) else Color(0xFFFFFFFF)
    // cardAlt 保持比 card 更亮的方向：工具卡/思考块是「浮在内容前面」的次级表面。
    val cardAlt = if (dark) Color(0xFF2A323D) else Color(0xFFF5F7F9)
    val textMain = if (dark) Color(0xFFF0F3F8) else Color(0xFF16181D)
    val textSub = if (dark) Color(0xFFA8B2C1) else Color(0xFF6B7280)
    // textDim 6B7280(3.28:1) → 8892A3(4.85:1)：11sp 的副标题、耗时、模型名
    // 在暗色下必须过 AA，否则整屏「看起来蒙了层灰」。
    val textDim = if (dark) Color(0xFF8892A3) else Color(0xFF9AA1AA)
    // line 2E3238(1.24:1) → 38414F(1.48:1)：玻璃感的边界全靠这圈线立起来
    val line = if (dark) Color(0xFF38414F) else Color(0xFFEDEFF2)
    val accentSoft = androidx.compose.ui.graphics.lerp(accent, if (dark) card else Color.White, 0.88f)
    val accentDeep = androidx.compose.ui.graphics.lerp(accent, if (dark) Color.White else Color.Black, 0.22f)
    val warn = if (dark) Color(0xFFF2BD68) else Color(0xFFE07C00)
    val warnSoft = if (dark) Color(0xFF3A2E18) else Color(0xFFFFF3E3)
    val danger = if (dark) Color(0xFFF07883) else Color(0xFFDB4A44)
    val dangerSoft = if (dark) Color(0xFF3A2220) else Color(0xFFFCECEB)
    fun r(base: Float) = (base * radiusScale).coerceIn(4f, 40f).dp
    return JiShuColors(
        dark = dark, bg = bg, card = card, cardAlt = cardAlt,
        accent = accent, accentSoft = accentSoft, accentDeep = accentDeep,
        textMain = textMain, textSub = textSub, textDim = textDim, line = line,
        warn = warn, warnSoft = warnSoft, danger = danger, dangerSoft = dangerSoft,
        cardRadius = r(18f), bubbleRadius = r(20f), fieldRadius = r(14f),
        chipRadius = r(8f), buttonRadius = r(14f),
        accentLine = if (dark) androidx.compose.ui.graphics.lerp(accent, card, 0.55f)
                     else androidx.compose.ui.graphics.lerp(accent, Color.White, 0.62f),
        track = if (dark) Color(0xFF3A424E) else Color(0xFFDCE0E5),
    )
}
```

`JiShuColors` data class 末尾追加两个派生令牌（放最后，带默认值，避免动到唯一构造点的参数顺序）：

```kotlin
    // 选中/展开态的高亮描边：原来各处硬编码 0xFFBFE8D8 / 0xFFCFEDE1，
    // 暗色下是一圈发白绿边。改成主色向背景收，明暗自动适配。
    val accentLine: Color = accent,
    // 开关/滑块的未选中轨道：原来 Theme.kt 与 TerminalScreen.kt 各写了一份 0xFFDCE0E5/D6DAE0
    val track: Color = Color(0xFFDCE0E5),
```

核算（WCAG 相对亮度）：

| 组合 | 对比度 | 判定 |
|---|---|---|
| card `#1F2630` / bg `#0F1218` | 1.24:1 | 填充差靠描边补，符合玻璃逻辑 |
| line `#38414F` / card | 1.48:1 | 边界可见不刺眼 |
| line / bg | 1.83:1 | ✓ |
| textMain `#F0F3F8` / card | 13.7:1 | ✓ |
| textSub `#A8B2C1` / card | 7.1:1 | ✓ |
| textDim `#8892A3` / card | 4.85:1 | 过 AA ✓ |
| warn `#F2BD68` / card | 8.9:1 | ✓ |
| danger `#F07883` / card | 5.6:1 | ✓ |

### P0 附带 A：消灭 18 处硬编码

- `Theme.kt:552-553` → `uncheckedTrackColor = track, uncheckedBorderColor = track`
- `MdText.kt:324` → `background = CardAlt`（行内代码跟次级表面走）
- `TerminalScreen.kt:365` → `JChip("su 可用", AccentDeep, accentLine)`；`:384` → `track`
- `SettingsScreen.kt:342/466/1565/1833/2516` → `border = BorderStroke(1.dp, if (sel) accentLine else Color.Transparent)`
- `SettingsScreen.kt:1840` → `if (selected) Accent else track`
- `SettingsScreen.kt:2033`、`ToolsScreen.kt:805` → `if (expanded) accentLine else Line`
- `InPlaceSelect.kt:117` → `background(CardAlt, RoundedCornerShape(12.dp))`

### P0 附带 B：`JiShuTheme` 用错色系

`Theme.kt:104` 无条件 `lightColorScheme(...)`。`dark=true` 时 Material3 的默认容器（AlertDialog 底、DropdownMenu、Tooltip、文本选择手柄、Ripple）仍按浅色语义走。改成按明暗分支：

```kotlin
val scheme = (if (colors.dark) androidx.compose.material3.darkColorScheme()
              else lightColorScheme())
    .copy(
        primary = colors.accent, onPrimary = Color.White,
        primaryContainer = colors.accentSoft, onPrimaryContainer = colors.accentDeep,
        secondary = colors.accentDeep,
        background = colors.bg, onBackground = colors.textMain,
        surface = colors.card, onSurface = colors.textMain,
        surfaceVariant = colors.cardAlt, onSurfaceVariant = colors.textSub,
        outline = colors.line,
        error = colors.danger, onError = Color.White,
    )
```

用 `.copy()` 而非 `darkColorScheme(12 参数)`：M3 其余字段（surfaceContainerLow、outlineVariant、scrim 等）由官方暗色基准兜住，改动面最小。

---

## 3. P1 · 玻璃表面（新建一个文件，不动架构）

新建 `ui/Glass.kt`（单文件，不进新目录）：

```kotlin
package dev.jishu.agent.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 玻璃高光层：上沿一条 1dp 白色渐隐线，模拟光源打在玻璃上沿。
 *
 * 为什么不用 Modifier.blur / graphicsLayer(renderEffect)：
 *  1. minSdk 26，RenderEffect 要 API 31+，26~30 上直接不可用；
 *  2. 消息流流式期间每 40ms 重组，逐帧重采样背景会把滚动帧率吃掉；
 *  3. 玻璃的视觉层次本来来自「边缘反射 + 填充差」，不来自真模糊。
 *     在深色背景上这层高光的观感收益约等于 blur 的 80%，成本为零。
 */
@Composable
fun BoxScope.GlassHighlight(alpha: Float = 0.14f) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(1.dp)
            .align(Alignment.TopCenter)
            .background(
                Brush.verticalGradient(
                    listOf(Color.White.copy(alpha = alpha), Color.Transparent),
                )
            )
    )
}

/** 玻璃卡：只在暗色下加高光，浅色主题保持现有观感不动。 */
@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    radius: Dp = 22.dp,
    tint: Color = Card,
    borderColor: Color = Line,
    highlight: Float = 0.14f,
    content: @Composable BoxScope.() -> Unit,
) {
    val shape = RoundedCornerShape(radius)
    Surface(
        modifier = modifier,
        shape = shape,
        color = tint,
        border = BorderStroke(1.dp, borderColor),
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        Box(Modifier.fillMaxSize().clip(shape)) {
            content()
            if (LocalJiShuColors.current.dark) GlassHighlight(highlight)
        }
    }
}
```

### 接入点 1：`Theme.kt:213` JCard —— 19 处调用共享，唯一杠杆点

```kotlin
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
        Box {
            if (LocalJiShuColors.current.dark) GlassHighlight()
            Column(
                Modifier.padding(pad),
                verticalArrangement = Arrangement.spacedBy(gap),
                content = content,
            )
        }
    }
}
```

签名不变、调用点零改动。

### 接入点 2：`Theme.kt:137` JHeader

`.background(Bg)` 是不透明死板色（原注释：LazyColumn 卡片会滚到标题区下方，透明会叠字）。保留不透明底，末尾补一条底部渐隐分隔线：

```kotlin
// 在现有 Row 外层包一个 Column，Row 之后追加：
Box(
    Modifier
        .fillMaxWidth()
        .height(1.dp)
        .background(
            Brush.verticalGradient(
                listOf(Line.copy(alpha = 0.9f), Color.Transparent)
            )
        )
)
```

### 接入点 3：`Theme.kt:407` JPill

选中态现在 `bg = Accent, fg = White`，实心大色块，暗色下太抢：

```kotlin
val fg = if (selected) AccentDeep else TextSub
val bg = if (selected) accentSoft else CardAlt
val bd = if (selected) BorderStroke(1.dp, Accent.copy(alpha = 0.45f))
         else BorderStroke(1.dp, Line)
```

`accentSoft` 已是主色向 card 收 88% 的派生色，明暗自动适配。

---

## 4. P2 · 主聊天页三层分明

现状：助手气泡 `Surface(color = Card)` 全宽无描边（`ChatMessageList.kt:677`）、用户气泡 `background(Accent)`（`:640`）、输入区 `Surface(radius 22, Card, shadowElevation 2)`（`ChatComposer.kt:336`）。**三者都用 `Card`**，整屏只有一个平面。

改成三层，全部走已有令牌：

| 层 | 位置 | 现在 | 改为 |
|---|---|---|---|
| 底 | 页面 | `Bg` | 不动 |
| 中 | 助手气泡 / 输入区 | `Card` | `Card` + `GlassHighlight`（仅暗色） |
| 前 | 工具卡 / 思考块 / 插话 | `CardAlt` | 不动，方向已正确 |

**1) 助手气泡** `ChatMessageList.kt:677` 那层 Surface 换成：

```kotlin
GlassCard(
    modifier = Modifier.fillMaxWidth(),
    radius = LocalJiShuColors.current.bubbleRadius,
    tint = Card,
    content = {
        Column(Modifier.padding(horizontal = 15.dp, vertical = 13.dp)) {
            MdText(m.text, cursor = streaming)
        }
    },
)
```

**只换 Surface 这一层**，外层 `CopyLongPressBox`（`:670-676`，长按选中 + 边界回调）一个字不能动，那是复制/选中的主路径。

**2) 输入区** `ChatComposer.kt:336-341`：`shadowElevation = 2.dp` 在暗色下是脏黑边，换成描边 + 高光：

```kotlin
Surface(
    shape = RoundedCornerShape(22.dp),
    color = Card,
    border = BorderStroke(1.dp, Line),
    modifier = Modifier.fillMaxWidth()
        .padding(top = 8.dp, bottom = if (compact) 16.dp else 8.dp),
) {
    Box {
        Column(Modifier.fillMaxWidth()) { /* 原文一行不动 */ }
        if (LocalJiShuColors.current.dark) GlassHighlight(0.10f)
    }
}
```

**不动** `BasicTextFieldLike`、`showStop`/`onSend`/`onCancel` 分支、`Color.White` 停止方块（`:424`）——那是功能不是装饰。

**3) 工具卡** `ChatMessageList.kt:1472` `ToolRunBlock`：`RoundedCornerShape(10.dp)` 与全局 18/22 圆角体系脱节，改 `14.dp`；状态点加一层静态光晕（跑着时看得见在跑，**不是**假进度）：

```kotlin
Box(contentAlignment = Alignment.Center) {
    if (!done) Box(Modifier.size(13.dp).clip(CircleShape).background(Accent.copy(alpha = 0.18f)))
    Box(Modifier.size(7.dp).clip(CircleShape).background(if (failCount > 0) Danger else Accent))
}
```

`done` 由现有 `items` 是否仍在流式推导，**不引入任何百分比**——档案第 6 节明令禁止伪造进度，这条守住。

---

## 5. P3 · 语义色收回色板

`ToolsScreen.kt:782` `CapTint` 与 `SettingsScreen.kt:129` 分组色共 10 个写死值，暗色下饱和色打底、对比度不足。改成主色派生的同色系变体（`Theme.kt` 内追加）：

```kotlin
@Composable
fun tintFor(kind: Int): Color {
    val c = LocalJiShuColors.current
    val base = c.accent
    val mix = if (c.dark) 0.45f else 0.55f
    return when (kind) {
        0 -> base                                                             // 动作 / 核心
        1 -> androidx.compose.ui.graphics.lerp(base, Color(0xFF8B5CF6), mix)   // 人格
        2 -> androidx.compose.ui.graphics.lerp(base, Color(0xFF3A7BD5), mix)   // 工程
        3 -> c.textSub                                                        // 系统
        4 -> c.warn                                                           // 技能
        else -> c.accentDeep
    }
}
```

`CapTint` 从 `private object` 改成 `@Composable fun capTint(k)`，5 处调用点各改一行。收益：用户换主色时分类色跟着走，暗色下不再出现扎眼纯绿块。

---

## 6. 明确不做（避免下一轮踩回来）

| 不做 | 原因 |
|---|---|
| 真 blur / 毛玻璃背景板 | minSdk 26 无 RenderEffect；流式重组逐帧重采样掉帧 |
| 卡片投影 shadowElevation | 项目既定取向「不用阴影」；暗色下无效，浅色下脏边 |
| 新建 `ui/theme/` `ui/components/` 目录 | 已有 Theme.kt + 15 个 J* 组件，新建就是第二套主题系统 |
| 加「玻璃模式」开关 | 要往 `ThemeConfig` + `AppState.applyThemeConfig` + `core/Prefs.kt` 加字段，属于碰持久化层。玻璃作为暗色默认表现即可，零字段 |
| 收敛字号阶梯（现 24/15/14/13/12/11/10.5/10 八级） | 几百处 sp 替换，收益是审美不是功能，风险高于收益 |
| 持续动画 / 呼吸光效 / 流动渐变 | 档案明令禁止高耗能效果，且会跟流式滚动抢帧 |

---

## 7. 验收（每期独立可验）

**P0**
- `grep -rn "0xFFDCE0E5\|0xFFBFE8D8\|0xFFCFEDE1\|0xFFF0F2F5\|0xFFE3F4EC\|0xFFD6DAE0" app/src/main/java/dev/jishu/agent/ui/` → 应为空
- 暗色逐页翻：开关无白杠、行内代码可读、选中描边是主色不是浅绿、AlertDialog 底不再是浅色

**P1**
- `./gradlew assembleDebug` 通过
- 暗色下每张卡上沿一条极淡白线；浅色主题观感零变化（高光只在 dark 分支画）

**P2**
- 流式滚动掉帧对比：`dumpsys gfxinfo dev.jishu.agent` 不应上升
- 长按助手气泡仍能选中复制（`CopyLongPressBox` 未动）
- 输入区发送/停止切换正常

**P3**
- 设置页换主色，工具页分类色跟着变
- 暗色下 10 个分类色无扎眼纯绿块

**全量**
```bash
./gradlew testDebugUnitTest
./gradlew assembleDebug
```
本项目出包走 `sh files/build_jishu.sh release|debug`（root=true），产物落 `/sdcard/Download/JiShu-v{name}({code}).apk`。

---

## 8. 回滚

改动全在 8 个 UI 文件，**零逻辑文件**：

```
ui/Theme.kt           令牌重算 + JCard/JHeader/JPill/JSwitchRow + scheme 分支
ui/Glass.kt           新增（删掉即回滚）
ui/MdText.kt          1 行（行内代码底色）
ui/TerminalScreen.kt  2 行
ui/SettingsScreen.kt  7 行（硬编码 → 令牌）
ui/ToolsScreen.kt     2 行 + capTint
ui/ChatMessageList.kt 2 处气泡/工具卡外壳
ui/ChatComposer.kt    1 处输入区外壳
```

回滚 = 还原这 7 个文件 + 删 `Glass.kt`。不涉数据库、Prefs、会话数据、工具协议，无需迁移，装回旧版 APK 不丢数据。

---

## 9. 工作量

| 期 | 内容 | 预计 |
|---|---|---|
| P0 | 令牌重算 + 18 处硬编码 + scheme 分支 | 0.5 h（收益最大） |
| P1 | Glass.kt + JCard/JHeader/JPill | 0.5 h |
| P2 | 气泡/输入区/工具卡三层 | 1 h |
| P3 | 语义色统一 | 0.5 h |
| 合计 | | 约 2.5 h + 1 次构建 |

分四次提交，每期一次 assembleDebug 验过再进下一期。**P0 必须单独下一次**——它是 bug 修复，不该跟视觉改版混在同一版本发布。
