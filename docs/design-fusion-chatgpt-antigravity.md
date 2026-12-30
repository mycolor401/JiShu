# 机枢 · ChatGPT × Antigravity 移动端融合设计方案

> 基线：`dev.jishu.agent` v1.2.8 / versionCode 1441（手机 `/storage/emulated/0/projects/JiShu`，2026-12-22 代码快照）
> 状态：**设计方案，未改代码**。代码锚点按类/函数名给出（行号会漂移，动手前先 grep 复核）。
> 相关：`docs/refactor-plan.md`、`docs/process/learnings.md`

---

## 0. 结论

**做一个「中枢」，而不是把两个 App 的功能清单拼在一起。**

- **对话 = ChatGPT 的那一半**：打开就能问、能说（语音）、能看图；保持 BYOK 多厂商，不绑账号。
- **中枢 = Antigravity 手机端的那一半**：mission control——「需要你 / 运行中 / 最近完成」三段，置顶优先，点一下就能批审批、答提问、审 diff、合并任务。
- **底座 = 机枢已有的本地 Agent**：无障碍、虚拟显示、proot Linux、MCP、多 Agent 团队——这是 ChatGPT 和 Antigravity 手机端都不具备的。

现状核对：机枢的「里子」已有约七成（多协议 LLM、Agent 引擎、审批/提问队列、团队任务看板、git worktree / diff / 冲突裁决、任务清单、记忆管理、65 个单测文件）；真正缺的是**统一中枢、通知闭环、语音、评审体验**四块。

---

## 1. 目标与非目标

### 1.1 目标（均可验收）

1. 打开机枢，30 秒内能回答：「什么在等我？什么在跑？什么刚跑完？」
2. 人在任何 App 或锁屏状态：审批 / 提问 / 任务完成 / 待审查 / 失败时收到系统通知；点通知直达对应会话或审查页。
3. 对话页随手可用：文字、语音、图片、拍照；重答 / 重新编辑 / 分叉（已有）+ 朗读（新增）+ 临时会话（新增）。
4. 团队任务从「能力页里的卡片」升级为一等公民：中枢可见、通知可达、审查页可看 diff、可合并 / 打回。
5. 长回复 / 报告可全屏阅读，可对段落批注，并把「引用 + 批注」发回给 Agent。
6. 不破坏现有能力：分享到机枢、选中文字、定时任务、脚本、角色/群聊、MCP、自动返航开关等全部回归通过。

### 1.2 非目标（明确不做）

- 不做账号体系 / 云同步 / 远程控制桌面 / 远端云 Agent（需后端与账号，与「本地 BYOK、数据不出机」定位冲突）。
- 不逆向 ChatGPT 客户端、不接 ChatGPT 账号；继续走官方协议 + BYOK（OpenAI Chat Completions / Responses / Anthropic 已支持）。
- 不引入新的重型三方依赖（容器内离线构建、`/opt/maven-repo` 优先）；diff、语音、通知全部自研 + 系统 API。
- 不改 `AgentEngine` 主循环，只在事件 / 状态收口处挂钩子；原则上不动表结构——仅临时会话（v17 加一列）与可选的团队 checklist（v18 加一列）各做一次「只加列」迁移。

---

## 2. 基线盘点（现状 → 目标）

| 领域 | 现状（代码证据） | 目标 | 差距 |
|---|---|---|---|
| 导航 | `ui/App.kt`：底栏 4 个（对话/总览/能力/设置），子页 4–8；`ApprovalDialog` 挂根级；`AskCard` 在对话页流内（`ChatScreen.kt` 内调用 `AskCard(state)`） | 底栏 对话 / **中枢** / 能力 / 设置；中枢带「需要你」角标；新增子页 9（任务审查）、文档阅读根级浮层 | 中 |
| 回合运行 | `AppState.launchTurn` 用 `runningJobs`（按会话并行）+ `turnFor(sid)`；`handleEvent` 按 sid 写状态；`busySessions()` | 同一运行时成为中枢「运行中」数据源 | 小 |
| 审批 | `ui/ApprovalState.kt`：队列 + 每条独立倒计时 + 超时自动拒绝；`take()` 只能取队首；`AppState.showApproval` 调用 `approvalState.show(req, APPROVAL_TIMEOUT_SEC){...}` | 可按 token 处置任意一条；入队 / 处置 / 超时联动通知 | 小 |
| 提问 | `core/AskBus.kt` 单槽；`AskBus.listener` 收到提问自动切会话 + tab 0 + 必要时返航；`AskCard.kt` 仅在提问所属会话的流内显示 | 后台时发通知并深链；前台行为不变 | 小 |
| 团队任务 | `agent/TeamRunner.kt`、`store/TeamRepo.kt`（`TeamTask` 六态：PENDING/RUNNING/REVIEWED/FAILED/MERGED/STOPPED）；`AppState`：`teamDispatch / mergeTeamTask / loadTaskDiff / loadTeamConflicts / loadConflictStages / resolveConflict / reworkTeamTask / stopTeamTask / deleteTeamTask`；UI 在 `ToolsScreen`「团队总览」 | 中枢展示、通知可达、`TaskReviewScreen` 独立成页、diff 可读 | 中 |
| 通知 | 仅 `runtime/RunnerService.kt` 低优先级常驻「任务运行中」（点击只回 MainActivity，不带参数）+ 定时任务结果通知；`POST_NOTIFICATIONS` 已声明，`MainActivity` 启动时请求一次；`Perms.notificationsOn` 已有 | 双渠道（需要你 HIGH / 完成 DEFAULT）+ 隐私锁屏文案 + 深链 + 自动取消 | **大** |
| 对话输入 | `ui/ChatComposer.kt`：文字、拍照、相册、文件；图片走 vision 开关；**全库 0 处语音识别 / 朗读** | 语音输入 + 朗读 | **大** |
| 消息操作 | 复制、重新编辑（`recallUser`）、重答（`regenerate`）、分叉（`forkFromMessage`）、导出会话（`exportSession`）已有 | 增加「朗读」「全屏阅读」「批注」 | 小 |
| 记忆 | `core/MemoryStore.kt` + `ui/MemoryScreen.kt`（能力页「技能与记忆」弹窗：查看/搜索/编辑/删除/导出）已有 | 对话页 Header 增加快捷入口 | 小 |
| 会话 | `sessions.pinned / archived`；`setSessionPinned`；`SessionRepo` 已到 v16 | 中枢置顶区；临时会话（不进历史、不写记忆、离开即删） | 小 |
| 任务清单 | `tasks` 表 + `TaskItem / TaskStep / StepState`（`core/TaskLogic.kt`）；`task_update` 工具；总览已有「进行中」 | 中枢运行中展示步骤进度 | 小 |
| 前台判定 | `core/CapsuleBus.kt`：`isForeground()` / `setForeground()`，`MainActivity.onResume/onPause` 已维护 | 通知抑制规则直接复用 | 无 |
| 测试 / 构建 | `app/src/test` 65 个单测文件；`assemble` 依赖单测（`app/build.gradle`）；手机容器内 `tools/build-apk.sh` | 新逻辑沿用纯函数 + 单测 | — |

---

## 3. 信息架构与关键流程

### 3.1 底栏与路由

- `tabs`：对话（0）/ **中枢**（1，原「总览」改名并重构，图标沿用 `SpaceDashboard`）/ 能力（2）/ 设置（3）。
- 子页新增：`9 -> TaskReviewScreen`（团队任务审查）。文档阅读 / 批注用根级全屏浮层（`shell.docRequest`），不占 tab。
- 底栏「中枢」图标右上角加角标：`needYouCount` = 审批 + 提问 + 待审查团队任务 + 失败待处理；>0 显示数字（>9 显示「9+」）；TalkBack 念「中枢，N 项需要你」（底栏现在只有图标 + contentDescription，角标加在 Icon 外层 Box）。
- 默认落地页**保持「对话」**（ChatGPT 习惯）；「中枢」是另一个模式。若后续数据证明用户更常看任务，再调整默认页。

### 3.2 中枢页（`HubScreen`，替换 `OverviewScreen`）

从上到下：

1. **顶栏**：「中枢」+ 副标题（`N 项需要你 · M 个运行中`；空闲时「一切安静」）。
2. **需要你（NEEDS_YOU，最高优先级）**
   - **审批卡**：工具中文名 + 风险 + 参数/命令摘要（单行省略，取 `ApprovalRequest.argsPreview`）+ 会话标题 + 剩余秒数；按钮 `允许`（ALLOW_ONCE）/ `总是允许`（ALLOW_ALWAYS，沿用现有粒度文案：命令前缀 / 逐字 / 工具级）/ `拒绝`（DENY）。点卡片主体 → 打开该会话。多条时显示「另有 N 条」；排序按剩余时间升序（最急在前）。
   - **提问卡**：问题摘要 + 会话标题 + 剩余秒数；按钮 `去回答` → `switchSession(q.sessionId)` + tab 0，进入流内 `AskCard`。**不在中枢内联回答**——`AskBus` 是单槽，回答入口保持唯一。
   - **待审查团队任务卡**：标题 + 项目名 + 分支 + +/- 行统计（`git diff --stat`，复用 `GitRepo.diffStat`）+ `审查` / `打回`。点卡片或「审查」→ `TaskReviewScreen`。
   - **失败任务卡**：标题 + 失败摘要 + `重试`（`reworkTeamTask`）/ `查看`。
3. **运行中（RUNNING）**：每行 = 标题 + 副标题（`第 N 轮 · 步骤 a/b · 正在跑 xxx`）+ 已用时 + 估算 token + 进度条；点行 → 打开对应会话。
   - 数据：`busySessions()` + `turnFor(sid)` 的 `progressIteration / progressStep / progressStepTotal / runningTool / turnStartedAt / estTokens`；团队任务取 `teamTasks` 中 `PENDING / RUNNING`。
4. **置顶会话**：横向 chips（`SessionMeta.pinned`，排序沿用 `pinned DESC, updated_at DESC`）；点击进入会话。
5. **最近完成（DONE）**：最近结束的会话回合（内存环形记录，上限 20，展示 10 条）+ 团队任务 `MERGED / STOPPED`；失败/停止弱色标记；点击进入会话或审查页。
6. **状态与自动化（折叠区）**：保留原总览全部卡片，避免功能回退——`BriefingCard`、今日用量、`BalancesCard`、`AutomationCard`、定时任务、最近通知、`DeviceCard`、`JunkCleanCard`。默认折叠，展开后与原总览一致。
7. **空状态**：无任何运行数据时，顶部显示「开始」卡：仿输入框文案「问点什么，或把活交给机枢…」→ 点击 `newSession()` + tab 0；下方快捷 chips：`深度研究`（Phase 2 起）、`新建团队`（跳能力页团队总览）、`定时任务`（跳设置）。

刷新与性能：
- 数据由纯函数 `RunCenter.build(hubInput, now)` 产出，在相关 Compose 状态变化时重算（`runningJobs`、`teamTasks`、`approvalState`、会话列表均为 Compose 状态）。
- 「已用时」每秒跳动只用一个独立 `clockTick`，仅让时间文本那小段重组（沿用 `TurnState.clockTick` 的做法），**不重建整个列表**。
- 去掉原总览 30 秒轮询中的「进行中任务」全量扫描（改状态驱动 + 进页时 `refreshSessions() / refreshTeamTasks()` 一次）。

### 3.3 对话页（ChatGPT 化）

- **HubStrip（顶部状态条）**：当全机存在「需要你 / 运行中」且不属于当前正在看的会话时，在 Header 下方显示 32dp 细条：`● 需要你 1 · 运行中 2 ›`，点击跳中枢；无内容不占位。
- **语音输入**：`ChatComposer` 输入行加麦克风按钮（附件按钮旁）。点一下开始/停止；录音中按钮变波形 + 计时，可取消；停止后转写结果**填入输入框草稿**（可编辑、不自动发送）。详见 4.4。
- **朗读**：消息图标条 / 长按菜单新增「朗读」（`TtsSpeaker`）；设置里可选「自动朗读回复」（默认关）。
- **全屏阅读**：助手消息字数 ≥ 800 或含二级标题时，菜单出现「全屏阅读」→ 打开 `DocReader` 浮层（3.5）。
- **临时对话**：Header 菜单「临时对话」→ 新建临时会话（不进历史列表、不写记忆、离开即删并提示）；见 4.6。
- **记忆入口**：Header 菜单「记忆」直接打开现有 `MemoryScreen` 弹窗（复用能力页入口）。
- **深度研究**：在现有 `QuickCommand`（`core/Config.kt`，输入框上方快捷指令）内置一条「深度研究」模板（要求：拆解子问题 → 多轮 `web_search / web_fetch` 交叉验证 → 输出带引用来源的 Markdown 报告并保存为 `reports/<主题>.md`）。Phase 2 以模板成本落地；报告卡 / 引用跳转放 Phase 4。

### 3.4 任务审查页（`TaskReviewScreen`，子页 9）

- 入口：中枢待审查卡、系统通知、能力页团队总览（把 `ToolsScreen` 现有的 `TeamTaskRow` 详情与冲突裁决 UI 抽取复用，能力页改为跳转本页）。
- 内容：状态步进条（待跑→运行→待审查→已合并 / 失败 / 停止）、任务说明、类型 / 模型 / 重试次数、结果摘要（Markdown 渲染）、**DiffView**（4.5）、冲突裁决卡（复用 `loadTeamConflicts / loadConflictStages / resolveConflict`）、底部操作栏：`合并`（`mergeTeamTask`）、`打回重做`（`reworkTeamTask`）、`停止`（`stopTeamTask`，运行中显示）、`删除`（`deleteTeamTask`）。
- 路由参数：`UiShellState` 新增 `reviewTaskId: String`；进入时设值并 `navTo(9)`，返回键按现有 `backStack` 逐级回退。

### 3.5 文档阅读与批注（`DocReader` 根级全屏浮层）

- 输入：`DocRequest(title, markdown, sessionId, messageIndex)`。来源：消息菜单「全屏阅读」、未来报告卡。
- 渲染：按 Markdown 块（标题 / 段落 / 列表 / 代码块 / 引用）切分，每块用 `MdText` 渲染；顶部标题栏 + 关闭。
- 批注（v1 **按块**）：每个块右侧 / 长按出现「批注」→ 底部弹层：引用原文（可编辑裁剪）+ 批注输入 → 加入本浮层的批注列表。
- 发送：底部「发给机枢（N）」→ 拼成结构化文本注入 `ComposerState` 草稿，并 `switchSession(sessionId)` + tab 0，用户可补充后再发。格式（`core/AnnotationFormat.kt`，纯函数可测）：

```
【文档批注】《标题》
1. 原文：“……”
   批注：……
2. 原文：“……”
   批注：……
```

- 技术说明：Compose `SelectionContainer` 不暴露选区文本；精确划词需改用 `TextView` 渲染（`InPlaceSelect.kt` 已有 `ActionMode` 取词先例）。v1 做块级批注（引用可编辑），精确划词列 Phase 4 可选。

### 3.6 两条端到端流程

**A（ChatGPT 式）**：打开 → 对话页 → 打字 / 语音 → 普通问答直接返回；需要多步执行时机枢用 `tasks` 建清单 / 调工具 → 顶部出现 HubStrip → 用户切走 / 锁屏 → 需要审批时收到高优先级通知 → 点通知回会话 → 允许 → 任务继续 → 完成收到通知。

**B（Antigravity 式）**：打开 → 点底栏「中枢」（角标 2）→ 「需要你」里审批一条、审查一条 → 允许后该条消失、运行中区出现进度 → 团队任务跑完进待审查并推送 → 点通知进 `TaskReviewScreen` → 看 diff → 合并 → 该任务进「最近完成」。

---

## 4. 核心设计

### 4.1 统一运行模型 `core/RunCenter.kt`

纯 Kotlin、无 Android 依赖（JVM 可单测）。输入由 AppState 组装，输出给中枢 / 角标 / 通知摘要共用。

```kotlin
enum class RunBucket { NEEDS_YOU, RUNNING, DONE }
enum class RunKind { APPROVAL, ASK, TEAM_REVIEW, TEAM_FAILED, TURN_RUNNING, TEAM_RUNNING, TURN_DONE, TEAM_DONE }
enum class RunAction { ALLOW, ALLOW_ALWAYS, DENY, OPEN_ASK, REVIEW, RETRY, OPEN }

data class RunCard(
    val key: String,            // 稳定键：approval:<token> / ask:<id> / team:<taskId> / sid:<id>
    val kind: RunKind,
    val bucket: RunBucket,
    val sessionId: Long = 0L,
    val taskId: String = "",
    val title: String,
    val subtitle: String = "",
    val progress: Float? = null,     // null = 不确定进度
    val progressText: String = "",   // "3/7 步" / "第 4 轮"
    val startedAt: Long = 0L,
    val updatedAt: Long = 0L,
    val pinned: Boolean = false,
    val urgencyMs: Long = Long.MAX_VALUE, // 审批 / 提问剩余毫秒
    val actions: List<RunAction> = emptyList(),
    val payload: String = "",       // argsPreview / 失败摘要
)

data class HubInput(
    val approvals: List<ApprovalSnap>,   // token, toolLabel, risk, argsPreview, sessionId, remainMs
    val ask: AskSnap?,                   // id, prompt, sessionId, remainMs
    val teamTasks: List<TeamTask>,
    val busyTurns: List<TurnSnap>,       // sid, title, iteration, max, step, stepTotal, runningTool, startedAt, estTokens, pinned
    val finishes: List<FinishSnap>,      // sid, title, ok, at, summary, pinned
)

object RunCenter {
    fun build(input: HubInput, now: Long): HubSnapshot   // cards + counts
    fun order(cards: List<RunCard>): List<RunCard>
    fun needYouCount(s: HubSnapshot): Int
}
```

规则：
- 分组：`NEEDS_YOU`（审批 → 提问 → 待审查 → 失败待处理；审批 / 提问按 `urgencyMs` 升序，其余按 `updatedAt` 升序）→ `RUNNING`（置顶在前，`startedAt` 升序）→ `DONE`（按结束时间降序，最多 10 张）。
- 置顶权重只在 `RUNNING / DONE` 内生效；`NEEDS_YOU` 永远在最上面。
- 倒计时文本由 UI 每秒本地递减；只有跨 0 才重排 / 重算（避免每秒重排列表）。
- 会话正在跑（`busySessions`）时，同一会话的「最近完成」记录过滤掉。
- 进程重启后 `approvals / ask / busyTurns / finishes` 天然为空（引擎也不在了）；`teamTasks` 来自库，仍显示待审查 / 失败。

AppState 侧新增：
- `val recentFinishes = ArrayDeque<FinishSnap>()`（主线程读写，上限 20）。在 `launchTurn` 的 `finally`（`runningJobs[sid] === self` 分支、`t.finishRound()` 之前）记录：成功 / 停止 / 失败 + 摘要（`TurnState` 新增 `lastReply: String`，在 `handleEvent` 的 `AssistantDone` 分支更新，取正文截 80 字；每轮开始清空；`catch` 分支标失败）。
- `fun hubInput(): HubInput`：汇总上述数据；`ApprovalState` 暴露快照（见 4.3）。
- `UiShellState` 新增 `reviewTaskId: String`、`docRequest: DocRequest?`。

### 4.2 通知中心 `core/AgentNotifier.kt` + 策略 `core/NotifyPolicy.kt`

**渠道**（`NotificationChannel`，API 26+；现有「任务运行中」低优先级渠道保持不动）：

| 渠道 ID | 名称 | 重要性 | 用途 |
|---|---|---|---|
| `agent_needs_you` | 机枢 · 需要你处理 | IMPORTANCE_HIGH（响铃 / 震动，锁屏可见） | 审批、提问、待审查、失败待处理 |
| `agent_done` | 机枢 · 任务完成 | IMPORTANCE_DEFAULT | 回合完成 / 停止 / 出错、团队任务已合并 / 停止 |

**触发点与规则**：

| 事件 | 挂接位置（现状） | 渠道 | tag / 去重 | 文案（示例） | 点击 |
|---|---|---|---|---|---|
| 审批入队 | `AppState.showApproval(req)`（调 `approvalState.show(...)` 之后） | needs_you | `approval-<token>` | 标题「需要你批准：<工具中文名>」；正文「<会话标题> · <argsPreview 单行截断 60 字> · <N>s 后自动拒绝」 | `EXTRA_OPEN_SESSION=sid` |
| 审批已处理 / 超时 / 清空 | `answerApproval`、超时回调、`clearForSession`、`stop` | — | 取消同 tag | — | — |
| 提问 | `AskBus.listener` 收到 `q != null` | needs_you | `ask-<id>` | 标题「机枢想问你」；正文「<会话标题> · <prompt 截断 60 字>」 | `EXTRA_OPEN_SESSION=ask.sessionId` |
| 提问结束 | `AskBus.listener` 收到 `null` / `answerAsk` / `skipAsk` | — | 取消 `ask-*` | — | — |
| 回合结束 | `launchTurn` 的 `finally` / `catch`（`runningJobs[sid] === self`） | done | `turn-<sid>-<startedAt>` | 「任务完成」/「任务已停止」/「任务出错」+ 会话标题 + 摘要；**仅当回合时长 ≥ 10s** | `EXTRA_OPEN_SESSION=sid` |
| 团队任务 → REVIEWED / FAILED | 统一收口：建议把写状态的地方收成 `setTeamStatus(id, status)`，进入 REVIEWED / FAILED 时回调（`teamDispatch` 状态更新处） | needs_you（REVIEWED）/ done（FAILED） | `team-<taskId>-<status>` | 「任务待审查：<标题>」/「任务失败：<标题>」+ 项目名 | `EXTRA_OPEN_TEAM=taskId`（Phase 1 → 能力页；Phase 3 → 子页 9） |

**策略**（`NotifyPolicy`，纯函数可测）：
- `shouldNotify(foreground, enabled, kind)`：`!foreground && enabled` 才发系统通知。App 在前台时：审批有根级弹窗、提问会被 `AskBus.listener` 自动切会话、回合结束有界面更新，不重复打扰；后台 / 锁屏一律推。
- 前台判定用现成的 `CapsuleBus.isForeground()`（`MainActivity.onResume / onPause` 已维护）。
- 设置开关（`Prefs`）：`notifyNeedsYou / notifyDone / notifyTeam`，默认 true；关闭的类别只更新角标。
- ID = `tag.hashCode()`；同 tag 用 `notify(tag, id, …)` 覆盖，避免刷屏；`setAutoCancel(true)`。
- **锁屏隐私**：`setVisibility(VISIBILITY_PRIVATE)` + `setPublicVersion` 通用文案（「机枢有任务需要你处理 · 点开查看」）；命令 / 对话正文不进锁屏。
- 通知权限：沿用启动时请求一次（`MainActivity` 的 `REQ_NOTIFICATION`）；`Perms.notificationsOn` 为 false 时中枢顶部显示提示条「通知已关闭，后台提醒不可用 · 去开启」，点击跳系统通知设置；不反复弹窗。渠道被用户单独关闭时 `notify` 静默失败，包在 `runCatching` 里。

**深链**：
- `MainActivity.onCreate / onNewIntent` 新增 `consumeOpenIntent(intent)`（放在 `consumeShareIntent` 之后）：读 `EXTRA_OPEN_SESSION / EXTRA_OPEN_TEAM`，清 extra，调 `state.openFromNotification(sessionId, teamId)`。
- `state.openFromNotification`：`scope.launch(Dispatchers.Main)` → `sessionId > 0` 且会话存在 → `switchSession(sessionId)`；`shell.tabRequest = 0`。Phase 1 中 `teamId` 非空先 `shell.tabRequest = 2`（能力页团队总览）；Phase 3 改为 `shell.reviewTaskId = teamId; shell.tabRequest = 9`。`App.kt` 已有 `LaunchedEffect(state.shell.tabRequest)` 消费，直接复用。
- 点通知时若审批还在：根级 `ApprovalDialog` 自动显示队首；同会话多条审批时，中枢「需要你」可直接处理指定 token。
- PendingIntent：`requestCode = tag.hashCode()`，`FLAG_UPDATE_CURRENT or FLAG_IMMUTABLE`，`FLAG_ACTIVITY_SINGLE_TOP`。

**与「自动返航」的关系（`prefs.autoReturnToChat`）**：
- 现状：`AskBus.listener` 与 `ApprovalNeeded` 在 `leftThisTurn[sid] == true` 时调 `returnToChat`，用 `startActivity` + root `am start` 硬把机枢拉回前台——锁屏 / 别的 App 里粗暴，且 Android 10+ 后台启动受限要靠 root 兜底。
- 新增 `prefs.notifyFirst`（默认 true）：为 true 且 App 不在前台时，审批 / 提问**只发通知、不自动返航**；为 false 时完全保留旧行为。回合结束的自动返航不动（只作用于当前会话且用户被工具带离时）。
- 设置项放在「通知与中枢」小节，文案写明两种行为差别。

### 4.3 审批队列的 token 级处置（`ui/ApprovalState.kt`）

现状：`take()` 只能取队首；中枢若展示全部待审批并允许直接点第二条，必须按 token 定向移除。

- `fun pending(): List<ApprovalSnap>`：返回队列快照（token、toolName、risk、argsPreview、sessionId、remainSec），不暴露 `Entry`。
- `fun take(token: Long): ApprovalRequest?`：找到 `req.token == token` 的 `Entry`，取消它的 `timer`、从队列移除、返回请求；找不到返回 null。无参 `take()` 保留（等价队首）。
- `AppState.answerApproval(decision: ApprovalDecision, token: Long? = null)`：`val a = if (token != null) approvalState.take(token) else approvalState.take() ?: return`；随后 `engine.resolveApproval(a.token, decision)` + 取消对应通知。现有弹窗调用 `answerApproval(decision)` 不改。
- 超时回调与 `clearForSession` 同步取消对应通知；`ApprovalDialog` 不变（仍只画队首）。

### 4.4 语音输入与朗读

**权限**：`AndroidManifest.xml` 增加 `RECORD_AUDIO`；`Perms.kt` 增加 `micOn(ctx)` 与权限页条目「麦克风（语音输入）」+ 运行时请求（仿 `requestCalendar`）；拒绝后再点给出引导，不崩溃。

**新增文件**：
- `ui/voice/VoiceInput.kt`：`VoiceInputState`（Idle / Listening / Transcribing / Error）+ `VoiceSheet` 浮层（波形、计时、取消、重试）。
- `core/AsrClient.kt`：OpenAI 兼容转写——`POST {baseUrl}/audio/transcriptions`（multipart：`file`、`model`、`language`、`response_format=json`），解析 `text`；复用 OkHttp 与所选模型档案的 Key（`SecretStore`），超时 60s，错误映射成人话。
- `core/Tts.kt`：`TextToSpeech` 封装（`Locale.SIMPLIFIED_CHINESE`；去 Markdown 标记后朗读；`speak / stop / shutdown`；初始化失败静默降级）。

**配置（Prefs 新增）**：
- `voiceAsrEngine`：`auto`（默认）/ `system` / `api`。
- `voiceAsrProfileId` + `voiceAsrModel`（默认 `whisper-1`）：API 转写复用所选模型档案的 baseUrl 与 Key（Key 不进日志 / 通知）。
- `voiceAutoSpeak`（默认 false）；`voiceLanguage`（默认 `zh-CN`）。

**流程**：
1. 点麦克风 → 检查权限（未授则请求；拒绝提示后结束）。
2. 引擎选择：`auto` = 配了 ASR 档案走 API；否则系统识别可用（`SpeechRecognizer.isRecognitionAvailable` / `RecognizerIntent.ACTION_RECOGNIZE_SPEECH` 可解析）走系统；都不可用 → 提示「去 设置 → 语音 配置转写」。
3. **系统识别**：`rememberLauncherForActivityResult(StartActivityForResult)` 启动 `RecognizerIntent`（`EXTRA_LANGUAGE=zh-CN`、`EXTRA_PARTIAL_RESULTS`、`EXTRA_MAX_RESULTS=1`）→ 取 `EXTRA_RESULTS[0]`。
4. **API 转写**：`MediaRecorder`（AAC 16kHz 单声道 → `cacheDir/voice/`）录到停止 → 上传 → 结果文本；无论成败 `finally` 删除录音文件。
5. 结果只写入 `ComposerState` 草稿并聚焦输入框（可编辑、可再配图），**不自动发送**。
6. 取消 / 退后台：停止录音并删除临时文件。

**朗读**：消息图标条新增喇叭按钮（点一下读 / 再点停）；`voiceAutoSpeak` 开启时在整轮结束（`launchTurn finally`）把 `turn.lastReply` 交给 `Tts.speak`；页面销毁或新朗读开始时 `stop`。

**隐私**：录音只在 `cacheDir/voice/` 短暂存在，转写结束即删；系统识别由系统引擎处理（设置页文案说明）。

### 4.5 Diff 查看器

- `core/DiffParser.kt`（纯逻辑，JVM 可测）：解析 unified diff → `List<FileDiff>`（旧 / 新路径、hunk 列表、行类型 `ADD / DEL / CTX / META`、旧行号 / 新行号、`\ No newline at end of file`、二进制 / 改名标记）。输入来自 `loadTaskDiff(projectDir, branch, cb)`（`git diff` 文本）与 `ApprovalRequest.diff`。
- `ui/DiffView.kt`：Compose `LazyColumn`，等宽字体，横向滚动；`+` 行主色底 / 字、`-` 行危险色底 / 字、`@@` 元信息弱色；文件头吸顶（路径 + `+A −D`）；hunk 超 80 行默认折叠「展开 N 行」；悬浮「下一处变更」；右上角复制路径。
- 不做编辑；语法高亮列 Phase 4 可选（`DiffHighlighter` 轻量关键字着色，不引三方库）。
- 复用：`TaskReviewScreen`；审批弹窗里的 `diff` 预览可顺带换用 `DiffView`（低风险）。

### 4.6 临时会话（Phase 2）

- 入口：`ChatHeader` 菜单「临时对话」；进入后 Header 副标题显示「临时 · 不保存」。
- 机制（**数据库 v17：仅加一列**）：`sessions` 增 `ephemeral INTEGER NOT NULL DEFAULT 0`（`SessionRepo` `onUpgrade` 用 `ALTER TABLE ... ADD COLUMN`，新装库 `onCreate` 同步带上；`SessionMeta.ephemeral`；`createSession(..., ephemeral = true)`）。
  - 列表查询加 `AND ephemeral = 0`（会话列表、中枢、置顶都看不到临时会话）；新增 `purgeEphemeral()`。
  - 不写记忆：`AgentEngine` 按 sid 识别 ephemeral 会话 → 剔除记忆类工具 + 自动沉淀（`launchTurn finally` 里的记忆宫殿段）跳过该会话；系统提示追加「临时对话：不要写入长期记忆」。
  - 离开即删：`switchSession` 到非临时会话 / `newSession` 时 `repo.deleteSession(sid)` 并 toast「临时对话已删除」。
  - 启动清理：AppState 初始化时 IO 线程 `purgeEphemeral()`，清掉上个进程残留的临时会话（含其消息 / 任务）。
- 影响面：`SessionRepo`（迁移 + 查询 + 创建）、`AppState`（`newSession` / `switchSession` / `sessions()`）、`AgentEngine`（工具过滤小改）、`ChatHeader`。

### 4.7 深度研究（可选）

- 轻量（Phase 2）：内置 `QuickCommand`「深度研究」（`core/Config.kt` 的 `QuickCommand` 列表），插入提示词模板：「请以深度研究方式完成：先列出 3–5 个研究子问题，再逐条使用 web_search / web_fetch 查证（优先一手来源），最后输出带 [n] 引用与来源清单的 Markdown 报告，并保存到工作目录 `reports/<主题>.md`。」
- 完整（Phase 4）：报告卡（从会话 / 文件识别 `reports/*.md`）进中枢「最近完成」；引用可点开。

### 4.8 变更清单汇总

**Manifest**：`RECORD_AUDIO`（危险权限，运行时申请）。

**Prefs 新增**：`notifyNeedsYou`、`notifyDone`、`notifyTeam`、`notifyFirst`、`voiceAsrEngine`、`voiceAsrProfileId`、`voiceAsrModel`、`voiceAutoSpeak`、`voiceLanguage`。

**数据库**：v17 `sessions.ephemeral`（Phase 2）；v18 `team_tasks.steps`（Phase 3 可选）。只加列、不改旧列；`onUpgrade` 用 `ALTER TABLE ... ADD COLUMN`，`onCreate` 同步。

**新文件**：
- `core/RunCenter.kt`（+ `RunCenterTest.kt`）
- `core/NotifyPolicy.kt`（+ `NotifyPolicyTest.kt`）、`core/AgentNotifier.kt`
- `ui/HubScreen.kt`、`ui/HubCards.kt`（`OverviewScreen.kt` 改造 / 更名）
- `ui/TaskReviewScreen.kt`（Phase 3）
- `core/DiffParser.kt`（+ `DiffParserTest.kt`）、`ui/DiffView.kt`
- `core/AnnotationFormat.kt`（+ 测试）、`ui/DocReader.kt`
- `core/AsrClient.kt`、`core/Tts.kt`、`ui/voice/VoiceInput.kt`（+ 状态机测试）

**改动文件**：`App.kt`（tab 改名 / 角标 / 子页 9 / 根级 `DocReader`）、`AppState.kt`（钩子：`showApproval`、`AskBus.listener`、`launchTurn`、`answerApproval`、`openFromNotification`、`recentFinishes`、`hubInput`、团队状态收口）、`ApprovalState.kt`、`TurnState.kt`（`lastReply`）、`MainActivity.kt`（`consumeOpenIntent`、权限回调）、`ChatComposer.kt`、`ChatScreen.kt`（ChatHeader / HubStrip）、`SettingsScreen.kt`、`Perms.kt`、`Prefs.kt`、`SessionRepo.kt`（v17）、`ToolsScreen.kt`（Phase 3 改跳 `TaskReviewScreen`）、`AgentEngine.kt`（临时会话工具过滤，小改）。

---

## 5. 分阶段实施计划

| 阶段 | 内容 | 估算 | 验收 |
|---|---|---|---|
| **0 · 基线** | 容器内 `git status` → 提交当前在途改动 → tag `pre-fusion-baseline`；跑 `assembleDebug`（含单测）；核对 `tools/build-apk.sh` 出包流程 | 0.5 天 | git 干净、tag 存在、单测全绿、能出旧包 |
| **1 · 中枢 + 通知闭环** | 4.1 RunCenter；4.3 token 处置；4.2 AgentNotifier + 深链 + `notifyFirst`；`HubScreen`（三段 + 置顶 + 空态 + 旧卡片折叠区）；底栏改名与角标；设置「通知与中枢」；团队状态收口通知 | 4–5 天 | 6.2 的 P1 手测 8 条全过 |
| **2 · 对话页 ChatGPT 化** | 语音输入（系统 + API 兜底）、朗读、临时会话（v17 + 引擎过滤）、HubStrip、记忆入口、内置快捷指令「深度研究」 | 5–6 天 | 6.2 的 P2 手测 7 条 |
| **3 · 评审与产物** | DiffParser + DiffView；`TaskReviewScreen` 抽取 + 子页 9 + 通知 / 中枢深链切换；DocReader + 块级批注 + 注入草稿；可选 v18 团队 checklist | 5–6 天 | 6.2 的 P3 手测 5 条 |
| **4 · 可选** | 报告卡 / 引用跳转；折叠屏 / 平板双栏；分享长图；通知动作按钮（允许 / 拒绝）；精确划词批注；diff 语法着色 | 各 1–3 天 | 单独验收 |

节奏：每个阶段结束出一次可安装包（产物在 `/sdcard/Download`，**由用户手动安装**，不执行 `pm install`，遵循 `docs/process/learnings.md`）；阶段内每完成一个工作包就跑一次 `assembleDebug`（自动触发单测）。

---

## 6. 测试与验收

### 6.1 单元测试（纯逻辑，容器内 JVM 可跑）
- `RunCenterTest`：排序（NEEDS_YOU 永远最前；审批按剩余时间；置顶在 RUNNING/DONE 内生效；DONE 截断 10 条）、同一会话 busy 时过滤 finish、角标计数。
- `NotifyPolicyTest`：前台不推 / 后台推 / 开关关闭不推；tag 生成与截断（≥60 字截断、换行归一）；回合时长 < 10s 不推。
- `ApprovalStateTest`（扩展现有）：`take(token)` 移除指定条目、只取消它的计时器、不影响队首与其它条目；`take()` 仍取队首；`pending()` 字段齐全。
- `DiffParserTest`：单 / 多文件、hunk、增删计数、无换行标记、二进制、空 diff。
- `VoiceStateTest`：Idle→Listening→Transcribing→Done/Error；权限拒绝；引擎选择（auto 三分支）。
- `AnnotationFormatTest`：多条批注拼接、含换行 / 引号 / 超长引用裁剪。
- `SessionRepo` 迁移：v16→v17 老库加列后旧会话 `ephemeral=0` 可读；`purgeEphemeral` 只删临时会话。

### 6.2 真机手测

**Phase 1**
1. 后台审批：发一个需要审批的任务 → 立刻按 Home / 锁屏 → 1–2s 内收到高优先级通知（响铃 / 震动，锁屏只显示通用文案）→ 点通知 → 回到该会话、审批弹窗可见 → 允许 → 任务继续，通知消失。
2. 多审批并发：两个会话各触发一条审批 → 中枢「需要你」显示 2 条 → 点第二条「允许」只放行第二条，第一条仍在；等第一条超时 → 自动拒绝、通知与卡片同时消失。
3. 后台提问：任务调用 ask_user → 切到桌面 → 收到「机枢想问你」→ 点通知 → 进入该会话并看到 `AskCard` → 回答后任务继续。
4. 完成通知：后台跑一个 ≥10s 的任务到结束 → 收到「任务完成」；前台盯着同一任务结束 → 不发系统通知。
5. 团队：派遣 2 个任务 → 全部进「待审查」→ 收到通知 → 点击到能力页团队总览；打回一个 → 重跑 → 再进待审查。
6. 中枢三段：制造「需要你 + 运行中 + 已完成」同时存在 → 顺序、置顶、角标数字正确；空状态显示「开始」卡并能一键进新对话。
7. 前台抑制：App 停在中枢时来审批 → 无系统通知，中枢「需要你」实时出现；根级弹窗可见。
8. 开关与降级：关掉通知权限 / 渠道 → 中枢顶部提示条出现、功能不崩；关掉 `notifyFirst` → 恢复旧「自动返航」行为。

**Phase 2**
1. 首次点麦克风 → 请求录音权限；拒绝 → 有解释不崩；授权 → 说话 → 文本进输入框可编辑，不自动发送。
2. 无系统识别 + 未配 ASR → 明确提示去设置；配好 ASR 档案后录音 → 转写成功，`cacheDir/voice` 无残留。
3. 朗读：点喇叭读出回复；连点两条只读最后一条；`voiceAutoSpeak` 开启后整轮结束自动读。
4. 临时对话：不在会话列表出现、不写记忆、离开即删（会话列表 / 数据库均查不到）；Header 显示「临时」。
5. HubStrip：别的会话在跑 / 等审批时对话页顶部出现，点击进中枢；空闲时不显示。
6. 深度研究快捷指令：点一下把模板填入草稿。
7. 回归：分享进机枢、选中文字进机枢、拍照 / 相册 / 文件、重答 / 重新编辑 / 分叉、导出会话。

**Phase 3**
1. 审查页：多文件 diff 显示、+/- 着色、hunk 折叠 / 展开、「下一处变更」、复制路径。
2. 合并 / 打回 / 冲突：沿用旧逻辑回归（含三方冲突裁决）。
3. 从通知 / 中枢进入审查页后，返回键逐级回中枢。
4. DocReader：长回复全屏；块级批注；「发给机枢」→ 回会话，输入框出现【文档批注】草稿，发送后模型能引用。
5. 审批弹窗写文件 diff 改用 `DiffView` 渲染正常。

### 6.3 回归与出包
- `assembleDebug` 自动跑全部单测（`app/build.gradle` 已把测试挂为 assemble 依赖）；65 个既有测试文件 + 新增全绿。
- 出包走 `tools/build-apk.sh`；版本号由 `version.properties` 单调自增；出包前按 learnings 写 `docs/changelog-draft.md`；产物在 `/sdcard/Download/JiShu-v…(code).apk`，用户手动装。

---

## 7. 风险与对策

| 风险 | 影响 | 对策 |
|---|---|---|
| 通知与「自动返航」行为冲突，老用户觉得「审批不再弹到我面前」 | 中 | `notifyFirst` 开关 + 设置文案说明；默认新行为，可一键回旧行为；P1 手测 8 覆盖两条路径 |
| 多会话并发下审批错配 | 高 | `take(token)` + 单测；`ApprovalDialog` 继续只画队首；中枢卡片带 token |
| 录音权限 / 系统识别在国产 ROM 不可用 | 中 | 三档引擎（auto / system / api）+ 明确报错文案 + 权限页引导；API 走 OpenAI 兼容端点，可选国内厂商 |
| Compose 选区无法直接取词 | 低 | v1 块级批注 + 可编辑引用；精确划词列 Phase 4（改 TextView 渲染复用 `InPlaceSelect` 先例） |
| AppState 继续膨胀（现 3,449 行） | 中 | 新逻辑全放独立类（RunCenter / NotifyPolicy / AgentNotifier / DiffParser / AsrClient / Tts），AppState 只做 ≤100 行接线；纯函数单测 |
| 中枢每秒刷新导致列表重组 / 掉帧 | 低 | 排序只在状态变化时重算；秒级「已用时」用独立 tick 只更新文本（同 `TurnState.clockTick`） |
| 进程被杀后的状态丢失 | 低 | 引擎与审批同生共死，不承诺进程重启后恢复审批；持久化的团队任务再审 / 失败仍显示 |
| 数据库迁移破坏老数据 | 中 | 只 `ADD COLUMN ... DEFAULT`；迁移单测 + 真机库副本验证；同签名覆盖安装不丢数据 |
| 通知正文泄露敏感命令 / 内容 | 中 | `VISIBILITY_PRIVATE` + 通用锁屏文案；设置可关类别 |
| 容器内构建慢（2–3 分钟）且 git 仅容器可用 | 低 | 每工作包后 `assembleDebug`；提交在容器内做；每阶段出包 |

---

## 8. 动手前需要拍板的默认值（括号内为推荐）
1. 默认落地页：对话（推荐，ChatGPT 习惯）还是中枢？
2. 后台审批 / 提问默认「通知优先、不抢前台」（推荐）还是保留自动返航？
3. 语音默认引擎：`auto`（有 ASR 档案走 API，否则系统识别）（推荐）。
4. 团队失败任务进「需要你」（推荐：进，带重试按钮）。
5. 临时会话离开即删（推荐）还是保留 24 小时？
6. 通知锁屏隐藏正文（推荐：隐藏，仅通用文案）。

---

## 附：关键代码锚点速查（按当前快照）

| 主题 | 位置 |
|---|---|
| 底栏 / 路由 / 根级弹窗 | `ui/App.kt`：`tabs`、`JiShuApp`、`navTo / navBack`、`ApprovalDialog(state)` |
| 中枢（原总览） | `ui/OverviewScreen.kt`（225 行，整页重构为 `HubScreen`） |
| 回合启动 / 收尾 / 事件 | `ui/AppState.kt`：`launchTurn`、`handleEvent`、`runningJobs`、`busySessions()`、`turnFor(sid)` |
| 回合字段 | `ui/TurnState.kt`：`progressIteration / progressStep / progressStepTotal / runningTool / turnStartedAt / estTokens / clockTick` |
| 审批 | `ui/ApprovalState.kt`：`show / applyAsk / take / clearForSession`；`AppState.showApproval / answerApproval / clearApproval` |
| 提问 | `core/AskBus.kt`：`Ask(id, prompt, options, allowCustom, timeoutSec, sessionId)`、`clampTimeoutSec`；`AppState` 的 `AskBus.listener` 接线（约 2072 行）；`ui/AskCard.kt` |
| 团队 | `agent/TeamRunner.kt`、`store/TeamRepo.kt`（`TeamTask`）、`AppState` 的 `teamDispatch / refreshTeamTasks / mergeTeamTask / loadTaskDiff / loadTeamConflicts / resolveConflict / reworkTeamTask / stopTeamTask / deleteTeamTask`、`ui/ToolsScreen.kt` 团队总览 |
| 通知现状 | `runtime/RunnerService.kt`（`updateNotification / buildNotification / ensureChannel`）、`runtime/ScheduleRunner.kt` |
| 前台判定 | `core/CapsuleBus.kt`：`isForeground() / setForeground()`；`MainActivity.onResume / onPause` |
| 权限 | `ui/Perms.kt`：`notificationsOn / calendarOn / ...`；`MainActivity` 的 `REQ_NOTIFICATION` |
| 会话与迁移 | `store/SessionRepo.kt`（`sessions / messages / tasks / team_tasks ...`、`onCreate / onUpgrade`、`createSession / deleteSession / listTasks / setSessionPinned`） |
| 对话输入与消息操作 | `ui/ChatComposer.kt`（拍照 / 相册 / 文件）、`ui/ChatMessageList.kt`、`ui/ChatScreen.kt`（`ChatHeader`、`AskCard(state)`）、`AppState` 的 `send / regenerate / recallUser / forkFromMessage / continueWriting / exportSession` |
| 记忆 | `core/MemoryStore.kt`、`ui/MemoryScreen.kt`、`AppState.memory` |
| 快捷指令 | `core/Config.kt`：`QuickCommand` |
| 构建 / 出包 | `app/build.gradle`（`assemble` 依赖单测）、`tools/build-apk.sh`、`docs/process/learnings.md` |
