# 机枢 1.2 改造方案：会话体验补强 + CodeForge 多 Agent 移植

> 状态：待用户确认后实施。本文档基于对现有代码的实地勘察写成。

## 一、现状勘察结论（四个问题的根因）

### 1. 会话标题不能重命名
- `SessionRepo`（`store/SessionRepo.kt`）**没有任何 rename/update title 函数**，只有 `updateSessionBranch`。
- 会话弹窗（`ChatScreen.kt` 1765 行起）每个会话项只有「导出 / 删除」两个按钮，**没有重命名入口**。

### 2. 消息条数不实时更新
- `AppState.sessionMetas` 是缓存列表，只有 `newSession / switchSession / deleteSession` 时才调 `refreshSessions()` 重查库。
- **`send()` 发完消息不刷新**——所以消息数要等下次切会话才变。
- 附带 bug：`listSessions()` 的 SQL 只查了 `id/title/updated_at/COUNT`，**没查 `branch/workdir/character_id`**，构造 `SessionMeta` 时这三字段恒为默认空值。

### 3. 角色不能在会话直接绑定
- 仓库层其实**已具备**：`createSession(characterId)` / `setSessionCharacter()` / `findSessionByCharacter()` 都在；引擎有 `engine.currentCharacterId`。
- `send()` 里有一段**隐式绑定**：消息以 `@角色名` 或角色名开头时会自动切角色并持久化。
- **缺的是显式 UI**：会话弹窗里看不到当前绑定了谁，也不能手动绑定/切换/解绑。

### 4. 多 Agent 基础已有一半
- `DelegateTaskTool`（`delegate_task` 工具）：主 Agent 把子任务派给**单个**专业角色，**串行**执行、结论直接回给主 Agent。用户看不到派发过程。
- 角色库：23 个专家预设（`delegatable=true`）+ 6 个内置角色，可委派池已就绪。
- git 分支隔离开发（上批已交付）：主对话=main，新对话=独立分支+独立工作副本，一键合并+冲突预检。**这套机制正好是多 Agent 的"任务工作副本"底座**。

## 二、我补充发现的问题

| # | 问题 | 说明 |
|---|------|------|
| A | 列表 SQL 丢字段 | 见上，修 SQL 后列表项才能显示角色名/分支 |
| B | 绑定角色无反馈 | send() 隐式切角色后，顶部/列表不显示当前角色，用户无感知 |
| C | 派发过程不可见 | delegate_task 的结论混在对话里，用户不知道主 Agent 派了什么、给谁 |
| D | 委派只能串行 | 一次一个角色，无法并行多任务；结论无结构化汇总 |
| E | 无解绑入口 | 绑了角色只能再发消息覆盖，不能显式回到"默认人格" |

## 三、方案总览（分两期）

### P0：会话体验补强（改动小、当天可完成）
1. **会话重命名**：`SessionRepo.renameSession(id, title)` + 会话弹窗每项加「重命名」按钮 → 弹输入框（预填当前标题）→ 落库 + 刷新缓存。
2. **消息数实时刷新**：`send()` 消息落库后、流式结束后各调一次 `refreshSessions()`（做防抖，避免高频 SQL）。
3. **列表 SQL 修字段**：`listSessions()` 补查 `branch/workdir/character_id`，`SessionMeta` 构造补全；列表项副标题显示「角色名 · 分支」（有则显示）。
4. **会话内显式绑角色**：会话弹窗每项加「角色」按钮 → 弹角色选择列表（含"默认人格"选项=解绑）→ `setSessionCharacter` + 刷新；顶部标题栏显示当前会话生效角色（可点击快切）。

### P1：CodeForge 多 Agent 移植（核心工作量）
5. **`dispatch_team` 工具**（主 Agent 用）：入参 `goal + tasks[{title, instruction, type}]`；内部为每个任务起独立子 Agent 协程（各自独立上下文、可指定角色），**并行执行**；任务间禁止改同一处代码（任务书规范写入工具描述）。
6. **任务状态机 + 看板 UI**：`PENDING → RUNNING → REVIEWED/FAILED → MERGED/STOPPED`；新页面「多 Agent 看板」显示每任务标题/角色/状态/进度（settled/total），实时刷新。
7. **任务工作副本复用 git 分支隔离**：每个子任务 = 一个独立分支 + 独立工作副本（`项目名.任务名`），子 Agent 在里面随意改/构建，与主项目隔离。
8. **`merge_task` 合并 + 冲突预检**：看板上对 REVIEWED 任务点「合并」→ 预检冲突 → 合进主分支；失败可重试或丢弃。
9. **派发记录面板**：对话页可展开看本次会话派发过哪些团队、各自由谁干什么、结论摘要。

## 四、多 Agent 方案详设（CodeForge → 机枢 映射）

| CodeForge 机制 | 机枢移植方案 |
|---|---|
| `dispatch_team(goal, tasks)` 拆解派遣 | 同名新工具；`goal` 原样透传，`tasks` 2-4 个为宜 |
| 子 Agent 独立 git 分支并行执行 | 每任务独立分支+工作副本（复用已有 git 隔离）；协程并行 |
| 终态唤醒控制器逐个审查 | 机枢单 App 常驻，用协程 + 状态流；保持"派遣后不轮询、终态才处理"纪律 |
| `merge_task` 审查通过才合并 | 看板操作：REVIEWED → 合并（冲突预检）→ MERGED |
| 看板实时进度 settled/total | 看板 UI 顶部进度行 + 每任务状态徽标 |
| 任务书=内容+验收+约束 | 工具 schema 强制 `title/instruction/acceptance` |
| 隐私硬约束 | **全部本地执行**：子 Agent 的文件读写/git/Gradle/APK 打包均在手机沙箱，不上传 |

### 关键设计决策
- **并行模型**：`dispatch_team` 内部用 `coroutineScope { tasks.map { async { ... } }.awaitAll() }`，每任务一个子 Agent 实例（独立 systemPrompt = 角色卡 + 任务书）。
- **防递归**：子 Agent 的工具集里**移除** `dispatch_team`（否则子子孙孙无穷尽），保留 `delegate_task` 单层委派。
- **结果回收**：每任务产出结构化结论（改了什么/为什么/风险），汇总结论回给主 Agent。
- **看板数据**：新增 `TeamTask` 表（id/sessionId/title/instruction/status/branch/workdir/result/createdAt），`TeamRepo` 管理；看板读库实时刷新。

## 五、涉及文件预估

**P0**：
- `store/SessionRepo.kt`：`renameSession()` + `listSessions()` SQL 补字段
- `ui/AppState.kt`：`renameSession()` 包装 + send() 后刷新 + 会话角色绑定/解绑函数
- `ui/ChatScreen.kt`：会话弹窗加「重命名/角色」按钮 + 顶部角色显示

**P1**：
- `tools/DispatchTeamTool.kt`（新）：团队派遣工具
- `store/TeamRepo.kt`（新）：任务状态持久化
- `ui/TeamBoardScreen.kt`（新）：多 Agent 看板
- `agent/AgentEngine.kt`：子 Agent 实例化（角色+任务书 systemPrompt、裁剪工具集）
- `ui/AppState.kt`：团队执行器（协程并行 + 状态回流）
- `ui/ChatScreen.kt`：看板入口 + 派发记录面板

## 六、风险与约束
- **P1 工作量大**：建议 P0 先交付一版（1.2.x），P1 单独一批（1.3.0）。
- **并行构建资源**：多个子 Agent 同时跑 Gradle 会抢内存/构建锁——需限制"同时构建中"的任务数（建议 1 个，其余排队），或子任务默认不构建、由主 Agent 决定。
- **隐私红线不变**：所有执行本地化，团队任务的工作副本也在 `/sdcard` 本地。

## 七、请确认
1. 分期是否按 P0（先）/ P1（后）走？还是一次全做？
2. 会话绑角色：除"角色选择列表"外，是否需要"新建会话时就选角色"的入口？
3. 多 Agent 看板放独立页面还是对话页抽屉？
4. P1 的并行构建限制（同时只允许 1 个 Gradle）是否接受？
