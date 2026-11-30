# JiShu 提效重构方案

> 基于 2026-11-19 实测数据制定。目标不是"重写"，是**降低每次改动的定位成本 + 把重复流程固化成命令**。

## 一、现状实测

| 指标 | 数值 |
|---|---|
| Kotlin 总量 | 32,814 行 / 123 文件 |
| `ui` 包 | 16,174 行 / 34 文件（占全库 **49%**） |
| `AppState.kt` | **3,324 行 / 单类**，86 个 `mutableStateOf`，110 个方法 |
| 次大文件 | SettingsScreen 2,120 / ToolsScreen 1,528 / ChatMessageList 1,128 / ChatScreen 1,090 |
| `@Composable` | 119 个 |
| 单测 | 1,613 行 / 13 文件 |
| 未提交改动 | **126 个文件**，其中 42 个 .kt（+2120 / −3089） |
| git | 仅容器内可用（proot rootfs），最后提交 `997fee8` |

### 诊断结论

1. **结构失衡在 ui 层，不在业务层**。core/tools/llm/store 合计约 1.1 万行、文件数百行级，是健康的；问题集中在 `AppState` 单类 3,324 行 + 两个 2,000 行的 Composable 文件。
2. **86 个状态字段天然分成 12 个领域，无跨领域字段**——这是拆分可行的直接证据（见第二节）。
3. **最大的真实成本不是运行性能，是「改一处要读三千行」**。所以我把它定义为「定位成本」，而不是架构问题。
4. **当前无干净回滚点**。126 个在途改动未提交，此时动结构等于在流沙上盖楼。

## 二、AppState 拆分边界（按实测字段归属）

86 个字段的实际归属，边界干净、互不交叠：

| 领域 | 字段数 | 代表字段 |
|---|---|---|
| `TurnState` 流式/工具执行 | 17 | streamingText, runningTool, progressIteration, stepPaused, compacting |
| `CharacterState` 角色/群聊 | 10 | characters, activeCharacterId, persona, groups, groupMessages |
| `UiShellState` 子页开关 | 9 | settingsOpen, toolsExpanded, envOpen*, tabRequest |
| `EnvState` 环境/Linux/构建 | 8 | envStatus, envBusy, buildEnv*, aptBusy, aptResult |
| `MiscState` 杂项 | 8 | configVersion, themeConfig, notice, a11yReady, mcpStatuses |
| `SessionState` 会话/压缩 | 7 | sessionId, sessionModelId, compact*, sessionMetas |
| `GitState` 版本控制 | 7 | currentBranch, gitDirty, gitBusy, rollingBack |
| `ComposerState` 输入/附件 | 6 | chatInput, pendingAtts, shareText, shareUris |
| `ApprovalState` 审批/追问 | 4 | approval, ask, askCustom, approvalRemainSec |
| `BalanceState` 余额 | 4 | balance, balanceLoading, balanceError, balanceAt |
| `ScriptState` 脚本 | 3 | scriptsVersion, runningScript, scriptLog |
| `PluginState` 插件 | 2 | pluginBusy, pluginMsg |

## 三、关键技术选择：用接口委托做到**零调用点改动**

AppState 被 26 个文件引用（ui 包内 17 个）。直接搬字段会让 26 个文件全部编译报错，风险极高。

**正确做法**——Kotlin 接口委托，字段名的读写路径完全不变：

```kotlin
// 1. 定义字段契约
interface TurnFields {
    var streamingText: String
    var runningTool: String
    // …17 个
}

// 2. 状态与它的方法一起搬走
class TurnState {
    override var streamingText by mutableStateOf("")
    override var runningTool by mutableStateOf("")
    fun resetTurn() { /* 原来 AppState 里的相关方法搬进来 */ }
}

// 3. AppState 只做组合 + 委托
class AppState(val ctx: Context) : TurnFields by turnState {
    val turnState = TurnState()
    // 旧的 state.streamingText 读写照常工作，调用点一行不用改
}
```

收益：`AppState.kt` 从 3,324 行降到约 800~1,000 行，职责清晰；**风险仅限单个文件**，任何一步编译不过都能立刻发现，而不是那种要改 26 个文件的大手术。

## 四、分阶段执行（按「风险递增 + 收益递减」排序）

### 阶段 0：建立回滚点（必做，前置）
- 提交当前 126 个在途改动（含 42 个 .kt）。
- 打 tag `pre-refactor`。
- 验收：`git status` 干净，`git tag` 能看到标记。
- **不做这步，后面全部免谈。**

### 阶段 1：流程提效（直接减少我的无效轮次）
把重复踩坑固化成脚本，`tools/` 下各一条命令：

1. `tools/verify_apk.sh` —— 一条命令完成 构建 → 签名校验 → MD5 → 落盘。**今天验证签名我曾重试 3 轮**（路径变量被污染、`java` 不在 PATH、未进容器），根因就是每次手拼。固化后从 3~4 轮降到 1 轮。
2. `tools/run_tests.sh` —— 容器内跑单测并输出失败摘要。
3. `docs/` 补一份「容器内命令执行方式」，避免每次现拼 proot 参数。

验收：上述脚本各自首次运行即成功，无需人工干预。

### 阶段 2：削平 AppState（收益最高，风险可控）
按体量从大到小，每次只搬一个领域、单独验证：

1. `TurnState`（17 字段，最大且最内聚）
2. `EnvState` + `PluginState`（10 字段，几乎全是 UI 开关，简单）
3. `GitState` + `BalanceState` + `ScriptState`（14 字段，低耦合）
4. `CharacterState`、`SessionState`、`ComposerState`、`ApprovalState`

每步验收：`assembleDebug` 通过 + 13 个测试文件全绿。**一次只搬一个，编译失败时能立刻定位是哪个领域。**

### 阶段 3：拆 UI 大文件（零逻辑风险）
- `SettingsScreen.kt` 2,120 行 → 按 section 拆成同包多个文件（每个 section 一个 `@Composable` 文件）。
- `ToolsScreen.kt` 1,528 行同理。
- 纯文件搬迁，不改逻辑，用 `git mv` 保留历史。

### 阶段 4：纯逻辑下沉 + 补测（长期收益）
- 已经有 `ChatLogic` / `GroupChatLogic` 的先例，继续把 AppState 里的纯计算（如 compact 切分、消息合并）搬到 `core/`。
- 优先补测 AppState 拆分后暴露的边界逻辑，而非追求覆盖率数字。

## 五、明确不做

- ❌ 不引入 MVI / ViewModel 架构，不动 AGP、Kotlin、Compose 版本。
- ❌ 不顺手加功能或改 UI 样式——重构期间只动结构。
- ❌ 不一次性改多个领域——每步独立可回滚。
- ❌ 不追求「重构完再出包」，每阶段结束都出一次可运行包。

## 六、预期收益

| 项 | 前 | 后（预估） |
|---|---|---|
| AppState.kt | 3,324 行 | ~800–1,000 行 |
| 改一处状态需读的上下文 | 3,000+ 行 | 100–200 行（单个领域文件） |
| 最大 Composable 文件 | 2,120 行 | ~400 行 |
| 验签/出包轮次 | 3–4 轮试错 | 1 条命令 |
| 单测覆盖 | 1,613 行 | 新增覆盖拆分后的核心逻辑 |
