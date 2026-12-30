# 机枢 UI 重构计划：单主屏 + 按需中枢 + 管理中心式设置

> 目标形态（对齐 ChatGPT / Antigravity 手机端的「打开即用」体验）：**平时只有一个主屏（对话）**；其他一切从会话抽屉进入——**任务中枢按需出现**、**原有「能力」与「设置」合并为一个管理中心**；子页全部改为压栈打开，**底栏最终取消**。
>
> 约束：不改 Agent 引擎、AppState 业务逻辑、RunCenter 模型、存储与网络层；1449 已验收的修复全部不得回退。
> 基线：1449（`dev.jishu.agent`，versionCode 1449，源码在手机 /storage/emulated/0/projects/JiShu，本地副本 jishu-src）。

---

## 0. 设计原则

1. **一个主屏**：对话页是唯一一级页面；打开 App 就是上一次的会话＋输入框。
2. **中枢不常驻、但不缺席**：一切安静时不可见；有「需要你 / 运行中 / 最近完成」时通过对话页顶部 `HubStrip`、会话抽屉入口、系统通知三个入口出现，本身是全屏二级页，**不占 tab**。
3. **设置只放配置，能力归到「管理中心」**：不是把中枢/能力硬塞进设置的长列表，而是把设置重组为三段式（常用 / 任务与能力 / 设备与数据），原「能力」页的卡片按领域归位。
4. **导航是栈，不是数字**：删掉 `tab: Int` + `backStack` + `shell.tabRequest = N` 的隐式约定，换成 `sealed Screen` 栈；`tabRequest` 只在过渡阶段保留兼容 shim，最后彻底删除。

---

## 1. 目标信息架构

```
主屏 Home（对话页，唯一一级页）
├─ 顶栏：☰（带「需要你」红点）｜ 对话 + 当前会话标题 ｜ ✎ 新对话 ｜ ⋯ 更多
│        副标题：轮次/耗时/临时态/未配置提示 ＋ 余额 · token（现状不变）
├─ HubStrip（条件显示：别的会话需要你 / 运行中 / 团队待处理）──► 中枢（压栈）
├─ 消息流 ＋ AskCard ＋ 输入胶囊（现状不变）
└─ 根级浮层：ApprovalDialog、DocReader、退出确认（现状不变）

☰ 会话抽屉（左缘滑动或点 ☰）
├─ 机枢（标题）＋ ✎ 新对话
├─ ● 任务中枢　[需要你 N / 运行中 M] ──► 中枢
├─ 🔍 搜索会话（复用现有会话选择器）
├─ 📌 置顶　＋　全部会话（长按/更多：置顶、重命名、归档…）
├─ 临时对话（快捷入口，可选）
└─ ⚙ 管理中心 ──► Settings

中枢（全屏二级页，内容布局不改）
└─ 左上返回箭头；从 HubStrip / 抽屉 / 通知 / 管理中心进入，返回回来源页

管理中心（原设置页重组，三段式）
├─ 常用：模型 · 智能体与 Shell · 提示词 · 快捷指令 · 通知与中枢 · 语音 · 主题外观
├─ 任务与能力：多 Agent 团队与 Git · 改动回滚 · 定时任务（自动化）· 技能与记忆（含自动沉淀）· 工具与权限（原能力概览/界面操作/MCP）· 脚本库› · 角色› · 文件管理›
└─ 设备与数据：Linux 工具环境 · 用量与余额 · 权限 · 备份 · 生图与生视频 · 运行与诊断 · 关于

压栈子页（不再属于任何 tab）
└─ 脚本库(旧4) · 角色(旧5) · 文件(旧6) · 虚拟屏(旧7) · 终端(旧8) · 任务审查(旧9)
```

主屏顶栏示意：

```
┌──────────────────────────────────────────────┐
│ ☰(●1)  对话  写秋日西湖三段短文…        ✎  ⋯ │
│        第 3 轮  12s               ¥12.4 · 6k │
├──────────────────────────────────────────────┤
│ ● 需要你 1 · 运行中 1 ›   ← HubStrip（条件渲染）│
├──────────────────────────────────────────────┤
│                 … 消息流 …                    │
│ ┌──────────────────────────────────────────┐ │
│ │ 让机枢做事，或贴一张图和文件      ＋ 🎤 ↑ │ │
│ └──────────────────────────────────────────┘ │
└──────────────────────────────────────────────┘
```

---

## 2. 现有入口 → 新落点 映射表

| 现状 | 代码位置（锚点） | 新落点 / 入口 |
|---|---|---|
| tab 0 对话 | App.kt:43-52, 270-293 | **Home**（唯一一级页） |
| tab 1 中枢（底栏角标） | App.kt:221 `hubBadgeCount()`；HubScreen.kt:67 | **全屏二级页**；入口＝HubStrip（HubStrip.kt:44 改为 `openHub()`）、抽屉「任务中枢」（带角标）、通知、管理中心「任务与活动」概览卡；`☰` 上显示红点数字 |
| tab 2 能力（ToolsScreen） | ToolsScreen.kt:104-735，JHeader:232，卡片 233/266/405/449/490/518/536/558/619/636/725 | 拆入管理中心：工具与权限（能力概览、界面操作、MCP）、团队与 Git（团队、改动回滚）、脚本库/角色/文件管理（压栈子页入口）、技能与记忆（含自动沉淀）、用量与余额（设备与数据） |
| tab 3 设置（SettingsScreen） | SettingsScreen.kt:145 起；SettingSection 调用 371/565/742/841/901/999/1064/1189/1228/1360/1371/1390；Linux 环境 BuildEnvSection:2544（调用 738） | **管理中心**，13 个分区按三段重排（见 §1 与 §4 Phase 4） |
| 子页 4/5/6/7/8 | App.kt when 分支；ToolsScreen.kt:384/388/413/440/457/478/524 | 压栈子页 `Screen.Sub(id)`，从管理中心对应行进入，返回回管理中心 |
| 子页 9 任务审查 | AppState.kt:1714-1720 `openTaskReview` → tabRequest=9；App.kt:106-110 backStack=listOf(1) | `Screen.Review(taskId)`；栈 `Home → Hub → Review`（从通知直达同样先垫 Hub），返回逐级回中枢→主屏 |
| 会话列表弹窗 | ChatScreen.kt:228 `showSessions`、1241；ChatSession.kt 会话选择器 | 升级为**左侧抽屉**（复用选择器的搜索/置顶/重命名/归档逻辑） |
| 对话页「更多」菜单 | ChatScreen.kt:1467-1530 | 保持不动；底部可加一项「管理中心」（可选） |
| HubStrip | HubStrip.kt:22-58，点击 `tabRequest = 1` | 点击 `openHub()`（压栈），其余不变；顺手修「每次重组全量 hubSnapshot()」：`remember` 关键输入或下沉缓存 |
| 通知深链 | AppState.kt:1718,1735,1749,1765,1884,2105,2406,2981 | 全部走 navigator 的类型化意图，不再写数字 |
| 其它写 `tabRequest` 的点 | ChatScreen.kt:804（=7）；ChatMessageList.kt:268（=3）；AutomationCards.kt:92（=0）；HubCards.kt:364/367（=0）/371（=3）；ToolsScreen onOpenTab | 改为 `openSub(7)` / `openSettings()` / `openHome()` |
| 底栏 | App.kt:172-267 | Phase 1 四→三 → Phase 2 三→二 → Phase 3 **删除**（含键盘隐藏逻辑、badge 渲染） |

---

## 3. 导航内核改造（Phase 0 落地，其余阶段只切路由）

### 3.1 模型

新文件 `ui/AppNav.kt`（纯 Kotlin，可单测）：

```kotlin
sealed interface Screen {
    data object Home : Screen
    data object Hub : Screen
    data object Settings : Screen
    data class Sub(val id: Int) : Screen            // 4 脚本库 5 角色 6 文件 7 虚拟屏 8 终端
    data class Review(val taskId: String) : Screen  // 原 tab 9
}

class AppNavigator {
    var stack by mutableStateOf(listOf<Screen>(Screen.Home))
        private set
    val current: Screen get() = stack.last()
    val canGoBack: Boolean get() = stack.size > 1
    fun open(s: Screen) { if (stack.last() != s) stack = stack + s }   // 同级去重
    fun back(): Boolean { if (stack.size <= 1) return false; stack = stack.dropLast(1); return true }
    fun resetHome() { stack = listOf(Screen.Home) }
    /** 通知/外部意图：替换到指定页面，保证下方总有 Home（Review 下方必垫 Hub） */
    fun openFromIntent(s: Screen) { ... }
    companion object {
        /** 旧 tabRequest 语义兼容：0 对话 1 中枢 2 能力(→设置·能力区) 3 设置 4..8 子页 9 审查 */
        fun legacyScreen(t: Int): Screen? = when (t) { ... }
    }
}
```

- 在 `JiShuApp` 里 `val nav = remember { AppNavigator() }`；`Crossfade(targetState = nav.current)`（页面切换动画可后置为 AnimatedContent 右滑入）。
- 保留 `onOpenTab(Int)` 形参（ToolsScreen 内部调用多），内部改为 `nav` 映射，减少一次性改动面。
- 状态保持：`shell.scrolledSessionId / jumpToBottomSessionId / restoreScroll* / keyboardOpen / settingsOpen / hubLegacyOpen` 继续留在 `UiShellState`，不受栈结构影响。**去掉** `shell.toolsExpanded` 时，把能力页展开态迁到设置页分区 key（如 `cap:ui`）。
- **返回键优先级**（重写 App.kt:118-155 的 when）：
  1. 选区工具条 Shown → 收起
  2. `nav.canGoBack` → `nav.back()`
  3. 当前 Settings 且 `settingsOpen.isNotEmpty()` → 收起
  4. 当前 Settings → `nav.back()`（即回 Home）
  5. `state.turn.busy` → 退出确认弹窗
  6. 否则 `activity.finish()`
- **键盘**：底栏删除后 `keyboardOpen` 不再控制底栏；仅保留输入胶囊/键盘高度的现有测量逻辑。Phase 3 真机确认 IME 弹出后消息区高度、输入框位置与 1449 一致（重点看 adjustResize 与 `keyboardHeightPx`）。

### 3.2 意图接口（替换 `shell.tabRequest`）

在 `UiShellState` 增加（Phase 0 与 tabRequest 并存，Phase 4 删除 tabRequest）：

```kotlin
var navIntent by mutableStateOf<NavIntent?>(null)   // data class NavIntent(val screen: Screen, val settingsSection: String? = null)
```

| 调用点 | 现在 | 改为 |
|---|---|---|
| AppState.kt:1718 openTaskReview | tabRequest=9 | `NavIntent(Review(id))` |
| AppState.kt:1735 openSessionFromHub | tabRequest=0 | `NavIntent(Home)` + switchSession |
| AppState.kt:1749 openTeamBoard | tabRequest=2 | `NavIntent(Settings, cap:team)` |
| AppState.kt:1705 sendDocAnnotations / 1884 / 2105 / 2406 / 2981 | tabRequest=0 | `NavIntent(Home)` |
| ChatMessageList.kt:268 onOpenSettings | tabRequest=3 | `NavIntent(Settings)` |
| ChatScreen.kt:804 VdChatPreview | tabRequest=7 | `NavIntent(Sub(7))` |
| AutomationCards.kt:92 | tabRequest=0 | `NavIntent(Home)` |
| HubCards.kt:364/367 | tabRequest=0 | `NavIntent(Home)` |
| HubCards.kt:371 | tabRequest=3 | `NavIntent(Settings)` |
| HubStrip.kt:44 | tabRequest=1 | `NavIntent(Hub)` |
| ToolsScreen onOpenTab(4..8) | navTo | `NavIntent(Sub(id))` / 回调给 navigator |

---

undefined
## 4. 分阶段实施（每阶段独立出包、独立验收、可单独回滚）

### Phase 0 — 导航内核 + 兼容层（不改任何视觉）｜约 0.5 天

**改动**
- 新增 `ui/AppNav.kt`（Screen / AppNavigator / legacyScreen 映射）与单测 `AppNavTest.kt`：映射表 0..9、open 去重、back、Review 栈形、未知值返回 null。
- `App.kt`：把 `tab/backStack/navTo/navBack` 换成 `AppNavigator`，但渲染仍按 `Screen → 旧页面`，底栏仍是 4 个。
- `UiShellState` 增加 `navIntent`；`LaunchedEffect` 同时消费 `navIntent` 与旧的 `tabRequest`（转 legacyScreen）。
- 不改 AppState 调用点（继续写 tabRequest，由兼容层翻译）。

**验收**
- 现有 670+ 单测 + 新增 `AppNavTest` 全过；`assembleDebug` 成功。
- 真机冒烟：4 个 tab、子页 4–8 打开与返回、任务审查返回落到中枢、分享进 App 落对话页、通知深链、退出确认弹窗，行为与 1449 完全一致。

**回滚**：只改 App.kt 与 UiShellState，还原即回到 1449 壳层。

---

### Phase 1 — 去掉「能力」tab，能力并入管理中心（底栏 4 → 3）｜约 1 天

**目标**：底栏只留 对话 / 中枢 / 设置；ToolsScreen 的内容迁入设置页。

**改动**
- `App.kt` tabs 列表删「能力」（对话/中枢/设置 索引 0/1/2），badge 判定由 `i == 1` 改成按 Screen 判定。
- 设置页新增分区 **「能力与工具」**（Phase 4 再重排进三段）。实现方式二选一：
  - a.（推荐）把 `ToolsScreen.kt` 主体（104-735）抽成 `ToolsContent(app, onOpenSub)`，去掉 JHeader 与自身滚动容器，由设置页分区直接调用；`ToolsScreen` 仅留 `JHeader + ToolsContent` 以备回退。
  - b. 设置页放一行「能力与工具」，点它压栈进 `Screen.Tools` 二级页。
- 展开态：`toolsExpanded` 的 key（ui/script/character/team/fs/skill/mcp）迁到设置页分区 id（cap:ui 等），或继续由 `CapabilitiesBlock` 读写 `toolsExpanded`（返回键分支相应改为「Settings 下 toolsExpanded 非空 → 置空」）。
- `AppState.openTeamBoard`（AppState.kt:1749）由 `tabRequest=2` 改为 `NavIntent(Settings, cap:team)`；`ToolsScreen` 的 `onOpenTab(4..8)` 改走 `nav.open(Sub(id))`。

**验收（真机逐项）**
- 底栏 3 项：对话 / 中枢 / 设置；「能力」不再以 tab 出现。
- 设置 → 能力与工具：11 张卡片都在且可用：能力概览（工具/技能数）、界面操作（→虚拟屏/终端）、脚本库（→4）、角色（→5）、团队与 Git（团队任务/冲突/GitHub）、文件管理（→6）、改动回滚、技能与记忆（含自动沉淀）、MCP（列表/编辑/重连）。
- 子页打开后按返回回设置页（不是对话）。
- 通知深链/中枢团队卡 → 任务审查子页，返回落中枢；审批弹窗、临时会话不受影响。

**风险**：设置页变长 → 分区默认折叠；ToolsScreen 自带滚动容器，嵌入时去掉嵌套滚动避免「滚不动」。

---

### Phase 2 — 中枢改按需全屏页（底栏 3 → 2）｜约 1 天

**目标**：底栏只剩 对话 / 设置；中枢保留全部能力但不再是 tab。

**改动**
- `App.kt`：tabs 删「中枢」；`Screen.Hub` 压栈渲染 `HubScreen`，**左上加返回箭头**（JHeader 若有 leading 槽位直接传，否则 HubScreen 顶栏左侧放 `JIconButton(ArrowBack, 返回)` 并调整标题内边距）。
- 入口：
  1. `HubStrip` → `nav.open(Screen.Hub)`（条件显示逻辑不动）。
  2. `☰` 上的中枢入口（Phase 3 前可临时在「更多」菜单放一项，保证 idle 可达）。
  3. 通知深链：`openTaskReview` → `nav.openFromIntent(Review(id))`，栈固定 `[Home, Hub, Review(id)]`；`openSessionFromHub` 仍回 Home。
  4. 管理中心顶部「任务与活动」概览卡（Phase 4）→ Hub。
- 角标：原底栏「中枢」角标移到 `☰`（红点 + 数字，读屏 `contentDescription = 会话与任务，N 项需要你`）；`HubStrip` 继续承担对话页内的显性提醒。
- 返回语义：HubStrip 进 Hub → 返回回对话（原滚动位置保持）；通知进 Review → 返回 Hub → 返回 对话。
- **顺手修**：`HubStrip` 每次重组调 `hubSnapshot()` → `remember` 关键输入或让 `hubSnapshot` 缓存（上一轮审查已列，也是 ANR 疑点之一）。

**验收（真机逐项）**
- 空闲：主屏无中枢 tab；☰ 无红点；HubStrip 不出现。
- 另一会话运行中/等审批：HubStrip 出现 → 点进中枢（全屏、左上有返回）→ 返回回原会话原滚动位置。
- 中枢全部卡片可用：审批（允许/总是允许/拒绝）、提问（去回答）、待审查（审查/打回）、失败（重试）、运行中（点开回会话并流式可见）、最近完成、置顶 chips、状态与自动化折叠区。
- 角标数与 `hubBadgeCount` 一致；处理完一项递减，为 0 红点消失。
- 四类通知点击落点正确，且「进→退→退」返回栈正确。

**风险**：深链与返回落点是本阶段最大回归面（1449 清单第 9 条即此类）→ 每个入口都走一遍进/退。

---

### Phase 3 — 去掉底栏，单主屏 + 会话抽屉｜约 1.5 天

**目标**：最终形态。主屏只有对话；会话列表变左侧抽屉；设置入口在抽屉底部 + ⋯ 菜单；底栏代码删除。

**改动**
- `App.kt`：删除 `Scaffold.bottomBar` 整块（172-267）、`tabs`、键盘隐藏底栏分支；可退休 Scaffold，改 `Box(Modifier.fillMaxSize().background(Bg))` + `Crossfade/AnimatedContent`；确认状态栏/导航栏 inset 仍正确。
- 会话抽屉：`ModalNavigationDrawer`（`gesturesEnabled = 当前是 Home 且 !keyboardOpen`）或自绘左侧滑入面板：
  - 标题「机枢」+ ✎ 新对话（`state.newSession()`，关抽屉）；
  - ● 任务中枢 行：右侧 `需要你 N · 运行中 M ›`（来自 `hubBadgeCount()` / `hubSnapshot()`），点 → 关抽屉 + `nav.open(Hub)`；
  - 搜索框 + 置顶 + 全部会话：**复用 ChatSession.kt 选择器的列表/搜索/重命名/置顶/归档/更多操作**，抽为 `SessionListContent(state, ...)`；替换 ChatScreen 的 `showSessions` 弹窗（1241）；
  - 底部 ⚙ 管理中心 行 → 关抽屉 + `nav.open(Settings)`；
  - 会话点击：`switchSession(id)` + 关抽屉；运行中的会话显示小圆点。
- 顶栏：`JHeader` 左侧加 `☰` 按钮（`contentDescription = 会话与任务`，需要你 > 0 时右上红点数字），点开抽屉；原「当前会话标题 ▾」点击也开抽屉（`onShowSessions` 改 `drawer.open()`）。
- ⋯ 菜单加「管理中心」（放「临时对话/记忆」之后、导出之前）。
- 输入胶囊、麦克风不变。

**验收（真机逐项）**
- 主屏无任何底栏；冷启动落 Home；状态栏/导航栏底色正常。
- 点 ☰、左缘滑动都能开抽屉；键盘弹出时左滑不误触。
- 抽屉：新对话、搜索、置顶排序、会话切换、更多操作（置顶/重命名/归档/删除确认）、任务中枢（角标一致）、管理中心；切会话后正确恢复阅读位置。
- 返回键：抽屉开 → 关抽屉；Settings/Sub/Hub/Review → 逐级回；Home 空闲 → 退出；Home 回合运行中 → 「机枢还在工作」弹窗。
- 临时会话：更多→临时对话；运行中离开仍清服务/通知/胶囊（回归 1449 清单 6/7）。
- IME 弹出/收起后消息区与输入框位置正常。
- 通知权限关闭时 Hub 内提示卡仍可见。

**回滚/过渡**：若抽屉手势与消息区交互冲突，可先只留点按 ☰ 入口、关闭 gesturesEnabled，再迭代。

---

### Phase 4 — 管理中心（设置页三段式重组）+ 清理 tabRequest｜约 1.5–2 天

**改动**
- `SettingsScreen.kt`：
  - 加三段分组标题（常用 / 任务与能力 / 设备与数据），把现有分区按 §2 映射重排（能力与工具分区按领域拆成 团队与 Git / 工具与权限 / 技能与记忆 / 子页入口）；
  - `NavIntent.settingsSection` 生效：进设置后自动展开并 `animateScrollToItem` 到对应分区（openTeamBoard 一步到团队）；
  - 用量卡片（ToolsScreen.kt:725 附近）移到「设备与数据 · 用量与余额」；
  - 权限分区放「设备与数据」顶部，避免无障碍/通知权限被埋太深；
  - 顶部轻量搜索框（可选，按分区标题过滤）。
- 清理：删 `UiShellState.tabRequest`、`toolsExpanded`（迁完后）以及各屏/AppState 对它们的写入（§3.2 表中 11 处 + ToolsScreen 回调）；`legacyScreen` 仅留单测引用，不进生产路径。
- 删 Phase 3 过渡遗留的会话弹窗代码。

**验收**
- 设置页三段顺序正确、所有原分区都在（对照 §2 表逐一点开）。
- `openTeamBoard` → 直达管理中心「团队与 Git」分区并展开；返回落来源页。
- `grep -rn tabRequest src/main` 为 0；`grep -n toolsExpanded` 为 0。
- §6 全量回归清单通过。

---

## 5. 逐文件改动清单

| 文件 | 改动 | 阶段 |
|---|---|---|
| `ui/AppNav.kt`（新） | Screen / AppNavigator / legacy 映射 | P0 |
| `ui/AppNavTest.kt`（新） | 栈与映射单测 | P0 |
| `ui/App.kt` | tab/backStack → navigator（P0）；删能力 tab（P1）；删中枢 tab + Hub 压栈（P2）；删底栏/Scaffold 调整（P3）；删兼容层（P4） | P0–P4 |
| `ui/UiShellState.kt` | +navIntent / settingsSection（P0）；-tabRequest / -toolsExpanded（P4） | P0, P4 |
| `ui/ToolsScreen.kt` | 抽 `ToolsContent`、去 JHeader；onOpenTab 实参改 nav 回调 | P1 |
| `ui/SettingsScreen.kt` | 新增「能力与工具」分区（P1）；三段分组 + settingsSection 定位（P4） | P1, P4 |
| `ui/HubScreen.kt` | 加返回（P2）；「任务与活动」概览卡（可选 P4） | P2 |
| `ui/HubStrip.kt` | 点击 navIntent(Hub)（P2）；snapshot 记忆化（P2） | P2 |
| `ui/SessionDrawer.kt`（新） | 左侧抽屉内容（复用会话选择器逻辑） | P3 |
| `ui/ChatScreen.kt` | 顶栏加 ☰（P3）；showSessions 改抽屉（P3） | P3 |
| `ui/ChatSession.kt` | 选择器列表抽为可复用的 SessionListContent | P3 |
| `ChatMessageList.kt:268`、`AutomationCards.kt:92`、`HubCards.kt:364/367/371` | tabRequest → navIntent | P2–P4 |
| `ui/AppState.kt`（1705/1718/1735/1749/1765/1884/2105/2406/2981） | 仅改这些赋值，走 `shell.navIntent`，不改业务逻辑 | P2–P4 |
| `ToolsScreen.kt` 子页回调（384/388/413/440/457/478/524） | onOpenTab → 回调给 navigator | P1 |

**不动**：AgentEngine、RunCenter、ApprovalState、AgentNotifier、SessionRepo/DB、DiffParser/DiffView、DocReader、ChatMessageList 消息渲染、ChatComposer、Theme。

---

## 6. 回归清单（每阶段出包后都过一遍，来自 1449 验收）

1. 审批弹窗改动预览：严格模式覆盖已有文件 → DiffView（改动内容 +N −M、红绿行、无 @@ 合成头）。
2. 流式回复不出现朗读/停止朗读，完成后出现朗读。
3. 朗读→停止：按钮变回朗读，音频转储播放器 stopped/released 且无后续分段续播。
4. 临时会话运行中离开 → 无 RunnerService、无本应用通知、无胶囊悬浮窗、会话列表无它。
5. 临时会话后台等审批 → 通知栏无审批通知（普通会话对照有 approval-N）。
6. 删除「深度研究」重启不回填（若测了记得还原）。
7. 中枢「运行中」卡片 → 回对话页并切到该会话（流式可见）。
8. 退出确认弹窗（回合运行中按返回）。
9. 键盘弹出时输入框贴键盘（P3 后尤其要验）。
10. 通知深链：审批/提问/完成/团队 → 对应页面，逐级返回正确。

---

## 7. 风险与缓解

| 风险 | 概率 | 影响 | 缓解 |
|---|---|---|---|
| 深链/返回栈错乱（任务审查、通知） | 中 | 高 | P0 写清 openFromIntent 规则（Review 必垫 Hub）；每个入口走「进→退→退」 |
| 设置页过长、能力难找 | 中 | 中 | 三段标题 + 默认折叠 + settingsSection 直达 + 可选搜索 |
| 抽屉手势与消息横向交互冲突 | 中 | 中 | 仅 Home 且无键盘启用手势；先做点按 ☰ 兜底 |
| 键盘/inset 回归（底栏删除后） | 中 | 中 | P3 真机专测 IME 展开/收起；不动 keyboardOpen/keyboardHeightPx 逻辑 |
| 大页面重组 ANR 风险 | 低-中 | 高 | 分区折叠；HubStrip snapshot 记忆化；验收带长文本流式压测 |
| ToolsScreen 嵌入后双层滚动 | 中 | 低 | 抽 ToolsContent 时去内部滚动容器，统一由设置页滚动 |
| 中枢 idle 时无入口 | 低 | 中 | 抽屉常驻「任务中枢」行 + ☰ 红点 + 管理中心概览卡 |
| 遗漏 tabRequest 写入 | 低 | 中 | P0 兼容层兜底；P4 grep 清零 + 全入口回归 |

---

## 8. 工作量与出包节奏

| 阶段 | 内容 | 估计 | 出包 versionCode |
|---|---|---|---|
| P0 | 导航内核 + 兼容 + 单测 | 0.5 天 | 1450 |
| P1 | 能力并入设置，底栏 4→3 | 1 天 | 1451 |
| P2 | 中枢按需全屏页，底栏 3→2 | 1 天 | 1452 |
| P3 | 去底栏 + 会话抽屉 | 1.5 天 | 1453 |
| P4 | 管理中心三段式 + 清理旧导航 | 1.5–2 天 | 1454 |
| QA | 1449 回归清单 + 各阶段真机验收 | 1 天 | — |

合计约 6.5–7 人天；每阶段单独 commit（feat(ui): ...）并单独出 APK，先在 1449 上叠 P0 出 1450 冒烟，再逐阶段推进。

---

## 9. 备选与取舍

- **若坚持「只有主页 + 所有东西都在设置」**：去掉抽屉里的「任务中枢」行，改由管理中心顶部「任务与活动」卡进入 Hub。代价：有任务等你时除非在对话页看到 HubStrip，否则要多点两层；不推荐默认这样做。
- **底栏只留 2 项（对话/设置）停下观察**：即 P2 结束时的中间状态，可先发一版观察再进 P3，风险最小。
- **不做**：不改消息渲染/气泡样式、不改输入胶囊、不改主题、不引入 Navigation-Compose（保持手写栈，少依赖）。
