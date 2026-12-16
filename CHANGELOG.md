# 更新日志

版本号规则：`versionName` 手工递增（语义版本），`versionCode` 由构建时
从 `version.properties` 单调自增写入，绝不回退——回退会导致系统以「降级」为由拒装。

## 1.2.8

### 在线更新（code 1399）

「关于」页新增「在线更新」按钮：一键查 GitHub 最新发布、比对 `versionCode`、下载并调起安装。
新版本的变更说明与下载按钮合并在**同一个弹窗**里——不再出现「先弹公告、再点另一个按钮
才知道能不能升」。公告正文与启动后的更新公告共用同一份分组渲染（`ChangelogGroups`），
release 正文由 `Updater.parseNotes` 归一成同样的分组结构，两处不会长出两套排版。

**下载速度**是这一版的另一个重点。实测同一条 10MB 的包：GitHub 直连约 220 KB/s，
`gh-proxy.com` 前缀约 1.2 MB/s，多连接分段能到 5 MB/s 以上。所以下载前先对所有候选地址
做 Range 首段测速、按实测速度排序再下，而不是写死「永远走代理」——代理本身也会挂。
流式 128K 缓冲，120ms 刷一次进度并显示实时速度；落盘前校验 `Content-Length`
与发布页 digest 的 sha256，半截包绝不拿去装。

三个踩过才写死的约束：

- **下载状态挂在进程级 `UpdateCenter`，不在 Composable 的 `remember` 里**。最初写在
  设置页的 `rememberCoroutineScope` 中，用户切到别的 tab 就整个离开组合、协程被取消，
  下载静默中止、进度一起丢——而按钮上写着「后台下载」。挪出去之后切页回来进度还在
- **测速探针必须有硬超时**。`Http.download` 的 `callTimeout` 是 0（大文件下载不能被整体
  超时打断），拿它做 probe，镜像挂掉时会一直阻塞在 readTimeout 上，连续试几个地址就是
  「点了半天没反应」。改用独立的 8 秒超时客户端
- **Manifest 要声明 `REQUEST_INSTALL_PACKAGES`**。原先没有这条，Android 8+ 上机枢根本
  不会出现在「安装未知应用」页里，调起安装被系统静默拦下

### 上下文压缩一直 skip（code 1399）

实测日志里连续 433 次 `compact skip`、一次 `FIRE` 都没有：`thr=850000(set=850000)`，
而 prompt 从 40 万一路涨到 80.5 万仍成功。根因是自动阈值取「窗口 × 85%」，标称 1M 的模型
就是 85 万——那等于「只有快到端点拒收才压」，上下文于是可以滚到几十万 token，
每轮请求越来越慢、越来越贵。

- 自动阈值改为 **窗口 50%**，并叠加「实测水位」：曾以超窗 400 被拒过的 prompt 量级记进
  `Prefs.promptCeiling`（只降不升、按档案指纹分开存），阈值再压到水位的 80%
- `Prefs.compactBudget()` 让 `planCompact` 的 `overBudget` 走同一口径——否则真实上限只有
  34 万的模型永远碰不到那条线
- 预警提示线从「窗口 60%」改为压缩阈值，不再晚于压缩点

顺带修掉一个误判：旧逻辑只要收到 400 就认为历史超窗、下一轮强制压缩。实测那次 400 其实是
`auto does not support parameter(s): temperature`，白白压掉一段上下文。新增
`isContextOverflowError(body)`，只认 context length / too long 这类明确措辞；
`OpenAiClient` 的 `onDegrade` 回调改为把错误体传出来，引擎只在真超窗时标记强制压缩并记水位。

### 任务轮次上限 200 → 500（code 1399）

`MAX_ITERATIONS_CAP` 收到 `CompactPolicy.kt` 一处，设置页与 `Prefs` setter 都引它，
不再各写一份硬编码。之前顶在旧上限 200 的用户由一次性迁移自动抬到 500——他填 200
本来就是想跑满上限，上限抬了却还停在 200 等于没生效。

### 对话里正在工作时手势返回不再直接退出（code 1399）

回合跑在 `AppState` 的 scope 里，Activity finish 之后 `onDestroy` 会 dispose 掉它，
正在跑的构建/下载/工具调用全部当场消失且没有任何提示。根级 `BackHandler` 最后一道口子
加了 `state.turn.busy` 分支，弹「机枢还在工作」确认框（停止并退出 / 继续跑）。
返回栈、设置分区展开那些「先收一层」的分支优先级不变。

### 视觉收紧（code 1399）

- **任务管理卡片**：外层竖向内边距 10→7dp；子任务框（TaskCard）10→6dp，并把「进度条」
  和「取消/重试/删除」两行并成一行（进度条吃剩余宽度、按钮贴右），单条任务从约 85dp
  降到约 46dp；Tab 行 6→3dp、下划线间距 4→2dp；空态提示 10→6dp
- **对话区间距**：`MsgSpace` 的 between 12→8 / afterBubble 6→4 / beforeBubble 10→6 /
  inside 8→6dp；思考块竖向内边距 8→4dp（折叠态约 34→24dp）；「跑了 N 个工具」那行
  行内边距 3→1dp，与上下块贴紧
- **修提示词编辑弹窗背景发粉**：它是全 `SettingsScreen.kt` 里唯一没写 `containerColor`
  的 `AlertDialog`，走 M3 默认的 surfaceContainerHigh，而主题把 `surfaceTint` 设成了透明，
  于是显出偏粉紫的容器色。补上 `containerColor = Card`，文本框底色改 `CardAlt`

### 新增测试（code 1399）

`CompactThresholdTest`（自动阈值 50% 与实测水位、超窗 400 判定、轮次上限常量）、
`UpdaterTest`（构建号解析、镜像候选、release 正文转分组公告、大小格式化）。
全库 37 个测试文件、380 条用例。

### Agent 评测：把「跑得怎么样」变成能算的数字（code 1398）

机枢有 28 项单测覆盖纯逻辑，但「这一版 Agent 到底跑得怎么样」一直没有量化口径——
工具成功率、任务完成率、平均轮次、token 效率、压缩率，全靠翻 `engine.log` 肉眼数。

新增 `core/AgentMetrics.kt`（274 行）把这些做成可重复计算的指标，两条数据来源：

1. 从 `engine.log` 解析（事后复盘，不侵入运行主流程）
2. 从会话数据直接算（单测里构造 `ChatMessage` / `TaskItem` 验证口径）

三条设计约束，都是踩过坑才写死的：

- **不碰 Android、不碰 org.json**——JVM 单测里 `org.json` 是桩，一调用就崩
- **解析失败一律返回 null，绝不抛异常**——`engine.log` 是给人看的文件，可能被人手工编辑、
  被截断、混入别的行，评测器不能因此崩掉
- **所有比率 0..1，分母为 0 返回 0**，不做 NaN/Infinity

设置 → 运行与诊断新增两个导出入口：评测报告（Markdown，含全局指标 + 当前会话 +
最近关键事件）和原始 `engine.log`。遇到问题直接把文件发出来，不用口述「刚才断了」。

### 五个能力落成纯逻辑模块（code 1398）

每个都是纯 JVM、无 Android 依赖、配单测：

**`ContextFidelity.kt`（123 行）— 压缩保真检查**
`CompactPolicy` 决定「切在哪」，但压缩后模型会不会丢关键约束一直没量化口径。实测最常见的
失忆三类：用户最初的目标被归档进摘要再不见、已确认的路径/模型名/决定被切掉导致模型反复重做、
摘要头没续写导致新旧摘要断成两截。本模块不改压缩行为，只提供事后检查：给定压缩前历史、
切点、压缩后可见历史 + 摘要，判断关键信息是否还在。`CriticalFact` 支持 `exact` 标记——
默认同义改述也算保留，逐字要求才走精确匹配。

**`RecoveryPolicy.kt`（129 行）— 失败分类与恢复策略**
`AgentEngine` 里散着多处重试/降级判断（400 降级剥工具、思考档位降档、streamBroken→continueWriting、
构建连败暂停），规则写在注释里靠模型自觉遵守，没有一张「什么失败该用什么策略、最多试几次」的表。
现在落成 `classify(错误文本) → FailureKind → decide(类别, 已试次数, 能否换模型) → 恢复动作`。
与 `Supervisor` 分工明确：Supervisor 管「模型跑偏」（死磕、没落进度），本模块管「外部失败」
（网络、限流、上下文超限、内容过滤），两者不重叠。硬约束：同一策略超过上限就转
ASK_USER / STOP——呼应「同一失败原因最多换 3 种策略」的纪律，防止无限重试烧光轮次。

**`LeastPrivilege.kt`（97 行）— 最小权限判定**
机枢在端侧有 root、能点屏幕、能装 APK、能读写任意文件。`ApprovalPolicy` 管「要不要问用户」，
本模块管「默认能碰什么」——两条正交的线：默认最小权限，高风险动作才升级到人工审批。
判定分 `ALLOW` / `NEED_APPROVAL` / `DENY`。原则：**宁可误报（多问一次），不可漏报
（静默放行危险路径/命令）**。

**`MemoryRecall.kt`（111 行）— 记忆召回排序**
`MemoryStore.query` 原先只是「子串包含」过滤，命中一堆就按文件顺序返回，没有相关性排序。
结果是「存了但关键时刻召不回」——最相关那条可能排在末尾被 `maxItems` 截断。现在做相关性打分
（key 命中权重 2 倍于 value + 覆盖率）、时间衰减（半衰期默认 30 天）、同 key 冲突消解（只留最新）、
稳定输出（分数相同按 key 字典序，保证可复现）。不改存储格式，只做排序与消解。

**`DecisionTrace.kt`（114 行）— 决策依据留痕**
机枢每天做三类自动决策：这次工具调用要不要弹审批、这一轮要不要压上下文、这条命令要不要拦。
判定本身都已有纯逻辑实现，但**为什么得出这个结论**只活在代码注释里，日志里最多一句
`decision=DENY`，事后看到「高危工具被自动放行」根本分不清是白名单命中还是判定写错。
统一成一行式：`decision kind=APPROVAL subject=sh verdict=ask reason=HIGH_NOT_WHITELISTED`。
刻意全用 `k=v` 且值不含空格——这样 `AgentMetrics` 能直接读回，报表里就能统计「审批弹了多少次、
其中多少次是白名单豁免」。硬约束：`reason` 用稳定的大写下划线 token，不写中文句子——
这是给机器分组统计的字段，中文会让人想改字眼，一改就断掉历史对比。

### ui_dump 默认输出结构化摘要（code 1398）

`A11yService.dumpTree` 输出的是「一行一节点 + 缩进」的线性文本，直接喂模型有两个问题：
噪声大（几十上百行里真正要操作的目标只有几个），且模型分不清哪是可操作目标、哪是纯展示文字，
只能逐行猜。

新增 `core/ScreenDigest.kt`（208 行）把它解析成结构化节点，再按用途重组：

- `UiScreen.actionable` — 可点击/可编辑元素（模型操作的真实目标）
- `UiScreen.digest` — 紧凑摘要，先列「有什么能点」（带中心坐标），再列「屏上有哪些文字」
- `UiScreen.find` — 按标签定位，一次可拿多个候选

这是**纯文本重组，不额外读一次屏幕**，parse 的就是同一份 dump。传 `raw=true` 仍可取回
未结构化的原始树——排查「为什么没读到我以为在的控件」时，缩进层级本身是证据。
解析不出节点（无障碍未连通 / 空屏 / 提示语）时原样返回 dump，不把诊断提示语吞掉。

### 更新公告机制：从 versionName 改成 versionCode 判定（code 1398）

**原来的公告实际是失效的**：判定挂在 `versionName` 上，而它长期固定 1.2.8，用户看过一次之后
`lastSeenVersion` 就永远是 1.2.8，再出新包也不会弹。版本号自增到 1361 次，没有任何面向用户的
更新说明，装完新版根本不知道变了什么。

- 新增 `core/Changelog.kt`（161 行）+ `ui/ChangelogDialog.kt`（208 行）
- 判定改成按 `versionCode`：它每次出包单调自增，「当前 code > 上次看过的 code」天然就是
  「这是新包」的判据
- 内容构建期生成：`app/build.gradle` 每次出包把改动清单写进 `assets/changelog.txt`，
  条目来源按优先级 `docs/changelog-draft.md` → `git log --since=<上次出包时间>` → 都没有则
  不写条目，App 端解析为 null 就不弹空框
- 出包成功才清空草稿：那份条目已编进本包，留着会让下一个包把同一条公告再带上一次（旧闻重复弹）
- 解析格式刻意做成纯文本逐行（`code=` / `date=` / `- 条目`）而不用 JSON——
  `org.json` 在 JVM 单测里是桩，一调用就崩，而这段要能单测
- 新增 `AppMeta`（作者 / 作者主页 / 仓库 / 发布页四个常量）。设置页「关于」加了
  「作者」与「发布页」两行可点跳转——以前 App 里根本没有这些入口，用户想反馈或看更新
  只能自己找地址。原先那行「仓库」去掉，改成指向发布页：包和更新记录都在那儿，
  比只给个源码地址实用

### 选区与复制交互重做（code 1398）

`ui/CopyMenu.kt` +325 行。以前长按一条消息只能「整条复制」，想摘其中一句得粘到别处再删，
所以这次把选区真正接上：长按进入字符级选择、拖手柄选词，点「复制」只复制选中的那部分。

**沉默掉系统的文本工具条**。`SelectionContainer` 选完字会调 `LocalTextToolbar.showMenu()`，
默认实现借系统 `ActionMode` 弹一个 PopupWindow（那个「复制 / 全选」白盒子）。它有三个毛病：
位置由系统按选区矩形算、靠屏幕右边时会被裁掉；每个气泡各持一份 `SelectionManager`，
旧的不收就一直叠着；它自己吃掉返回键后选区还留在屏上，再按一次返回直接退出 App。
现在改成完全静默，工具条由页面层自绘（位置自算 + 可钳制），浮条只留三项
「复制 / 全选 / 引用」，去掉冗余的「选择文字」与「分享」。

**返回键的层级也理顺了**：浮条开着时返回键先收起浮条，而不是直接退出页面。
浮条一关（返回 / 点空白 / 复制完），气泡里的选区框靠
`LocalCopySelectionActive` 这个信号清掉原生高亮，不会留下一个淡蓝块。

**新增「引用」**（`Quote`）：选中的段落一键填进输入框上方的小卡，发送时拼在正文前面。

- 只用一条、不做列表——输入框上方是条窄带，堆两条以上会把输入区顶得很高；
  而且引用在对话里基本是单焦点（用户在针对某一句追问）。再点一次直接替换，
  语义比追加清楚，也不会留下忘记删的旧摘录
- 渲染成 Markdown 引用块，多行摘录**逐行加 `> `**，否则折行后只有第一行属于引用块
- 末尾标「引自你之前的提问 / 引自你自己的回答」，模型能分清这段是谁说的
- 存在 `ComposerState.quote` 而不是页面本地 `remember`：切 tab、被 ROM 回收后重进不该丢

**焦点与键盘的取舍**：键盘开着时选区容器不许抢焦点（保键盘），键盘没开时才让它拿焦点、
换回原生的文字拖动手柄。选择面板是独立窗口，读不到 IME inset，所以另外把键盘高度
记进 `shell.keyboardHeightPx`，让面板自己让位。

顺带修了三个选区 bug：全选只亮一段、点复制变成复制整条、行内代码（青底标识符）
被选中时不显示高亮。

### SelectionBridge：反射读选区与 R8 陷阱（code 1398）

新增 `ui/SelectionBridge.kt`（202 行）：从 `SelectionContainer` 手里读出用户实际选中的那段文字。

Compose 1.8.3 的选区状态在 `SelectionRegistrar` 的 `subselections` 里且与焦点无关；机枢为了
保住键盘是禁焦点的，所以不能靠 `SelectionManager.onCopyRequested`（它要 `hasFocus`），
只能直接读这份状态。反射全部 `runCatching`，失败退回整条复制，绝不崩。

**关键教训**：`subselections` 是 `androidx.collection.LongObjectMap`——开放寻址表，
`keys` 数组里的元素**不**紧凑排在 `[0, _size)`，按 `keys[i]` 遍历会读错或读空。
正确做法是遍历 registrar 的 `selectables` 列表拿 id，再用公开的 `get(id)` 精确取值。

配套在 `proguard-rules.pro` 里显式 keep 了 `SelectionRegistrar*` / `Selection` /
`LongObjectMap` 等 9 个类。**这是 release 独有的坑**：R8 会把只被反射引用的成员裁掉或改名，
androidx 官方 keep 规则不覆盖这些 internal 成员，漏掉的话 release 包静默退回「整条复制」，
而 debug 一切正常——最难查的那类 bug。

### 撤回插话后模型仍能看到那句话（code 1398）

**双轨同步漏了一条**。插话（排队待发的消息）入队时会同时推一份到
`PendingInjectBus`——引擎在自己的循环里 poll 这份总线，这样任务不结束插话也能生效
（只在 `AppState` 的 `finally` 里 drain 的话，长任务期间插话就一直不生效）。

删除待发消息时只动了 UI 那份队列，没动总线。于是用户撤回或取回之后，引擎下一轮照样
poll 到这条并注入历史——模型还能「看见」用户已经撤回了的话。这是用户实测报上来的 bug。

`drainPending` 里本来就有对应的 `removeFirst`，这次把缺的三条路径补齐：撤回、取回、
立即发送；另外清空队列时同步 `PendingInjectBus.clear()`，原先也只清了 UI 侧。

### 视觉：Material 3 Expressive 手感 + 伪玻璃（code 1398）

`ui/Theme.kt` +483 行，新增 `ui/Glass.kt`（68 行）。

- 按钮按压弹性回弹、折叠块展开收起弹性过渡（`spring` + `animateContentSize`）
- 主题页一体式分段控件
- 修复 11 处圆角涟漪外露：思考块、工具块等可点区域的灰方角收进圆角内
  （`clip` 必须在 `clickable` 之前——`background` 只裁背景，涟漪仍按矩形画）
- 玻璃效果用「半透明填充 + 顶部高光 + 提亮描边」，**不做真 blur**：minSdk 26 没有
  `RenderEffect`（API 31+），而 `ChatMessageList` 流式期间每 40ms 重组一次，
  逐帧重采样背景在中端机上直接吃滚动。同理**不加投影**：暗色下 8dp 黑阴影等于没有，
  浅色下反而把卡片糊成一圈脏边，层次靠明度差 + 描边 + 高光建立
- 主题色按分区给 tint（模型/提示词、Shell/Linux、快捷指令、备份/权限、外观各自一色）
- 支持保存自定义主题预设（`Prefs.themeCustomPreset`）

### 依赖与 SDK 升级（code 1398）

- Compose BOM `2023.10.01` → `2025.06.01`：弹性动画、`BringIntoViewResponder`、
  选区 API 都依赖这个版本
- `compileSdk` `34` → `35`（`targetSdk` 仍 34）。此前发布包的 badging 一直显示
  `compileSdkVersion='35'` 而仓库写的是 34，这次把配置对齐了
- 设置页版本号显示成 `v1.2.8(1398)`：API 28+ 用 `longVersionCode`，26~27 回落旧字段，
  用户一眼能确认装的是不是新包

### 终端页切 tab 会自己滚动（code 1398）

`TerminalState` 和列表的 `LazyListState` 原先在 `TerminalScreen` 里 `remember`，
切 tab 时组合销毁、回来就重建——历史清空、位置回顶。而 `LaunchedEffect(lines.size)`
在重新进入组合时必跑一次，把列表 animate 到底部。两个效果叠在一起，表现就是
「终端页切来切去自己会动」。提升到 `AppState` 后历史与位置都随 AppState 存活。

- 新增 `lastScrolledSize` 水位，用来区分「命令真的产生了新行」（该滚到底）与
  「切 tab 回来 effect 重跑」（不该滚）
- `clear` 清空行时必须把水位一并归零，否则新命令的行数从 0 重新涨，永远追不上旧水位，
  就再也不会自动滚到底了——这是个只修一半就会留下的坑

### UI 细节（code 1398）

- 对话页顶栏上下留白收紧：这是全 App 信息密度最高的一页，16dp 的上沿空白把消息区
  整个往下压
- 三点菜单弹窗配色统一：`DropdownMenu` 不指定时走 M3 默认的 `surfaceContainer`
  （偏紫灰），和设置页 / 能力页的白卡 `Card` + 18dp 圆角对不上。现在显式传
  `containerColor = Card, shape = CardShape`
- 设置页与能力页的分区卡内边距对齐（`SettingSection` 的 pad=10dp、展开区 10/8），
  原先两页差 4dp，切页面时卡片像换了尺寸
- 同构集合改成两列方格：技能（名字 + 一句说明）、工具清单（名字 + 风险级 + 说明，
  最长的组有 20 多个工具）。说明压到一行——格子里 160dp 也只放得下一行；
  不可点、无状态的那句原理说明从两行压成单行
- 文件页条目卡片再压一档：垂直 8→6、图标 30→26、行间距 7→6，一屏多看到两三条；
  搜索框与排序按钮收进顶栏小图标（点一下才展开 / 在名称·时间·大小间循环），
  省掉内容区两行常驻空间；根切换胶囊行与首条卡片之间留 6dp 一条缝——
  原先 top=0，两个圆角几乎贴在一起看着像糊成一块
- 附图小卡 104dp → 84dp、圆角 14 → 12dp：104dp 的方块压在气泡上方太抢眼，
  一条图能占掉半屏宽度；双格卡片的说明文字被截到看不全，一并放宽
- 长按直接进入选择文字，**刻意不收键盘**——打字时想复制一段，键盘一收整屏重排，
  用户还得等键盘缩回去再选

### 新增测试（code 1398）

8 个测试类：`AgentMetricsTest` / `ContextFidelityTest` / `RecoveryPolicyTest` /
`LeastPrivilegeTest` / `MemoryRecallTest` / `ScreenDigestTest` / `DecisionTraceTest` /
`ChangelogTest`。全库 35 个测试文件、368 条用例。

两个刻意的设计约束，写在这里是因为它们决定了这些模块长什么样：

- **新模块一律不碰 `org.json`**。JVM 单测里它是 Android 桩，一调用就抛，所以
  `Changelog.parseAuto` 用纯文本逐行格式（`code=` / `date=` / `- 条目`）而不是 JSON，
  `AgentMetrics` 直接按行解析 `engine.log` 而不是读结构化数据
- **解析类模块对脏输入必须宽容**。`engine.log` 和控件树文本都是给人看的产物，
  可能被截断、被手工编辑、混入别的行；解析失败返回 null 或原样返回，绝不抛异常——
  否则评测器和摘要器会在最该出结果的时候崩掉

### 思考档位扩到六档，按端点裁值域（code 1326）

MiniMax 的 M4 / M3.1-Flash 原生支持五档：`low < medium < high < xhigh < max`，省略时默认
`max`。之前机枢最高只到 `high`，等于把 MiniMax 用户锁在官方中位。

但「加两档」不是加两个常量就完事，因为各家的值域根本不一致：

| 端点 | 原生值域 | 关档可行？ |
|---|---|---|
| MiniMax M4 / M3.1-Flash | low/medium/high/xhigh/max | **不可**（强制开思考，`none` 与 `disabled` 都 400） |
| OpenAI 官方 Responses | minimal/low/medium/high | 可（none） |
| 智谱 GLM / 通义 | 无档位，只有开关 | 可（disabled / enable_thinking=false） |
| DeepSeek 官方 | 无思考参数，靠模型名区分 | 不适用 |
| Anthropic 协议 | 本就不支持 | 不适用 |
| 其余 OpenAI 兼容 | low/medium/high，部分支持 xhigh | 可（none） |

所以做法是**按端点裁剪值域**，而不是把档位原样丢出去等 400：能原生支持高档的发高档；
不认档位的只发开关；强制开思考的端点把「关」降级成最低档。真判断不了的（某个中转自己
实现了一套档位）交给 `OpenAiClient` 的 400 降档阶梯兜底，而不是在 `Thinking.kt` 里猜。

- `Thinking.LEVELS` 六档，UI 顺序以此为准，label 也由 `Thinking` 统一提供，避免两处 UI
  各写一份字符串、改档位时漏改一处
- 设置页六档横排放不下，改成两行三列（关/低/中 ‖ 高/超高/最高）
- 超过该端点原生上限的档位标灰，判定同时看地址与模型名——中转地址后面挂的往往才是决定
  方言的那个

### 400 降档自愈：两类情况分开记（code 1326）

- `thinkLevel` 是**本次请求实际生效的档位**，与 `prefs.thinkingLevel` 分开：400 自愈可能
  把它降档（端点只认到 high、我们发了 max），降完之后这一轮按新档位发，但**不改用户设置**
- `thinkUnsupportedProfiles`（端点压根不认思考参数）与 `thinkOffUnsupportedProfiles`
  （不许关闭，MiniMax 强制开思考）**分开记**。两种 400 的补救完全不同：前者以后干脆不发
  思考字段；后者思考照发，只是「关」这一档降成最低档。混在一起拉黑就是「切回低档也没反应」
  的根源
- 被拒过一次后这个档案的关档就不发 `none` 了，否则每次切到「关」都先撞一次 400

### 三条协议的地址归一抽成一份（code 1326）

新增 `core/Endpoints.kt`，抽出来有两个原因：

1. **界面要能预览**。用户填 `https://api.deepseek.com`，实际请求的是
   `…/v1/chat/completions`——这个补全规则以前只藏在 `OpenAiClient` 的四个 private 函数里，
   界面上看不到也说不清，用户填错一级路径就 404。现在编辑页直接显示归一后的完整 URL
2. **只有一份实现**。预览和真正发请求必须是同一套规则，各写一遍的话，界面显示的 URL 和
   实际请求的迟早对不上

`OpenAiClient` 的四个私有函数现在只是转发到这里。同时补了 `typeLabel` / `typeHint`，
说清选错协议会 404/400，免得用户来回试。

### 模型名显示（code 1326）

新增 `core/ModelName.kt`：

- `stripVendor()` 剥掉 `vendor/model` 的前缀，只留模型名。前缀或主体为空（`/foo`、`foo/`）
  时不动——这种写法本身就不规范，擅自改写反而让显示名和真实 id 对不上
- 超长时保留首尾、中间省略，总长不超上限

用在分档选择、chip、会话绑定显示上，避免长模型名把行撑破。

### 团队派遣支持分档模型（code 1326）

- `TeamRepo` 新增 `teamModelStrong` 等分档绑定，存的是绑定串（`档案 id` 或 `档案 id|子模型名`）
- 存绑定串而不是裸档案 id：分档要能选到档案下的某个子模型，引擎侧 `resolveSessionProfile`
  早已支持解析 `id|model`，顺着同一条通路走
- 派遣确认里可单任务手改；留空 = 回退主对话当前模型
- 模型分档行点开弹层选档案或子模型，绑了子模型就把子模型名亮出来，否则同一档案下换了模型
  这里看不出变化

### 新增测试（code 1326）

- `test/core/ThinkingTest.kt`：值域裁剪、400 降档、关档降级
- `test/core/ModelNameTest.kt`：剥前缀的各种边界、省略规则
- `test/core/EndpointsTest.kt`：三条协议的地址归一（根地址 / `/v1` / 完整路径 / 尾斜杠）

### 悬浮胶囊改挂无障碍 OVERLAY（code 1318）

**问题**：普通悬浮窗（`TYPE_APPLICATION_OVERLAY`，2038）实测 `mBaseLayer=111000`，
而状态栏（2000）是 `151000`——胶囊画在状态栏下面，看得见、点不动。

- 胶囊改挂 `TYPE_ACCESSIBILITY_OVERLAY`，借无障碍服务的 `WindowManager` 才能拿到这个类型
- 无障碍连上/断开时立刻让胶囊切宿主重挂（`CapsuleOverlay.onAccessibilityHostChanged()`），
  两步都不轮询。断开时必须退回普通悬浮窗，否则会留下一个已经无法接收触摸、
  却还画在状态栏上的窗口
- 新增 `runtime/CapsuleGeometry.kt`：坐标运算抽成不依赖 View/WindowManager 的纯函数，
  挖孔屏居中还做了判定（居中、宽度小于屏宽 1/3、贴顶）以便胶囊避让
- 新增 `test/runtime/CapsuleGeometryTest.kt`

### daemon 修「虚拟屏镜像主屏」（code 1318）

**这是个致命错误**：原来 `FLAGS` 写的是 `1 | 16 | 64`，注释把 16 说成 `FLAG_OWN_FOCUS`。
但 `android.jar` 里**根本没有 OWN_FOCUS 这个常量**，16 是 `AUTO_MIRROR`——镜像主屏。
表现就是虚拟屏里看到的是主屏的套娃。

- 改成 `OWN_CONTENT_ONLY(8)`
- `PROTO` 从 3 升到 5。**改行为必须同时升版本**：否则 App 升级后 ping 到旧 daemon 仍报 v3
  被判定「版本匹配」直接复用，新 FLAGS 根本没机会生效——实测装了新包第一次开还是套娃
- `VdDaemon.java` 与 `VirtualDisplayControl.kt` 两处 PROTO 必须一致

### VdLiveGate：live 推帧的全局闸门（code 1318）

对话页小窗和虚拟屏页都会读同一块屏的 live 双缓冲。两页靠 tab 互斥，但「点小窗放大跳到
虚拟屏页」的瞬间，旧页 `onDispose` 关推帧与新页 `LaunchedEffect` 开推帧会并发发生。
若各自裸线程发 `setLive`，关命令后到就会把新页刚开的推帧关掉，新页永远停在「等待画面」。

- 所有开关命令串行到单线程 executor
- 引用计数表示「还有几个消费者在看」：`count > 0` → `setLive(6,3)`，`count == 0` → `setLive(0)`
- `acquire` 同步等命令结果（页面要靠它决定走 live 还是命令兜底），`release` 异步提交
- live 不可用（老 daemon / 文件未就绪）时自动退回命令轮询

### 虚拟屏关闭快一个量级（code 1318）

上一版无条件先 `sleep(250)` 再查，而 `am stack remove` 绝大多数情况下是同步生效的——
第一次查就已经空了，那 250ms 纯属白等（最坏 3 轮 ＝ 750ms，全花在固定睡眠上）。

改成「立刻查 → 没清干净才短间隔重试」：常见路径 0 次 sleep，最坏 2×120ms。

### 首字节看门狗 + StreamBroken 事件（code 1318）

服务端假活（连接建立但一个 SSE 事件都不推）时，旧代码会一直挂着等。

- `FIRST_BYTE_TIMEOUT_MS = 120s`：一个事件都没到就 `cancel()`，走
  `IOException` → `Failure` → `StreamBroken`
- 新增 `AgentEvent.StreamBroken`：用专用事件而不是靠 Notice 文本猜「点继续」四个字——
  文本一改入口就失效，事件能直接驱动 UI
- 对话区末尾出现带颜色的「继续 ›」小字，点了走 `engine.resume` 真接上干活，
  不往输入框塞字也不用再点发送
- 收到任意事件（含 `reasoning_content` 思考流）即取消看门狗，长思考/长回答不受影响

### 切会话时归档摘要串台（code 1318）

摘要卡只看 `compactDigest` 是否为空。切会话时不清的话，新建/切换会话会带着上一个会话的
「前 N 条已归档摘要」——新会话明明是空的，欢迎区上方却挂着旧会话的摘要卡。

`SessionState.switchTo` 里清 `compactUpto` / `compactDigest` / `compactArchivedCount` 三件套。
加载会话时 `reload()` 会重新 `setCompact`，所以这里放心清零，不会丢真正属于该会话的摘要。

### 对话页虚拟屏小窗预览（code 1318）

- 对话页可以开一个虚拟屏小窗预览，默认关——没开虚拟屏时不占对话空间
- 开关状态持久化（`Prefs.vdPreviewOnChat`），重进 App 保持用户选择

### 输入框内的参数入口（code 1318）

新增 `ParamText`：只有文字和下拉箭头，没有背景与描边。

与 `SwitchChip` 的区别就在这——chip 是「独立控件」画法（底色 + 边框），适合放在顶栏那种
灰底上；放进白色输入胶囊里再套一层浅灰底，就成了「白块里嵌灰块」，视觉上割裂。
这里靠文字色 + ▾ 表达可点，点击热区仍有 30dp 高。

### 断网提示（code 1318）

`Prefs.isOnline()`：查 `NET_CAPABILITY_INTERNET` 与 `NET_CAPABILITY_VALIDATED`，
断线重试时给用户一句准确提示，而不是笼统的「请求失败」。

### 会话标题改用模型生成（code 1287）

原来用「第一句话截前 18 字」：那只是把提问原样搬过去，`帮我看下这个`、`在吗`、
`这是什么错` 这类开头会得到毫无信息量的标题。

改成回合结束时让模型读完整轮再起名——那时库里已有「用户问 + 助手答 + 做过的事」，
信息量比发送那一刻大得多，模型才可能归纳出「修复构建脚本路径」这种真正的主题。

- 新增 `core/SessionTitle.kt`：
  - `buildTitleSource()` 把会话前段压成素材。**只要 USER 和 ASSISTANT**——SYSTEM 是
    十层内置规则 + 运行环境，每条会话都一样，喂进去只干扰判断；TOOL 结果动辄几千字日志
    是纯噪音，模型会围着日志起名。**跳过引擎注入的看图消息**，否则所有截图会话都会被
    起成「截取的屏幕画面」。总量封顶 2400 字——标题只需知道「这个会话在干嘛」
  - `sanitizeGeneratedTitle()` 把模型输出洗成一行。模型不会老实只回四个字，常见越界
    五种：带「标题：」前缀、整句包引号书名号、先说「好的，这个会话讲的是…」再给标题、
    用 markdown、超长。刻意不做「像不像标题」的语义判断——那是模型的活，规则层只擦干净
- `OpenAiClient.generateSessionTitle()` 复用 `stream()` 而不是另写一次性请求：三种协议
  的请求体、400 自愈、重试、超时都在那边处理好了，再抄一遍等于把坑重踩
- `TITLE_TIMEOUT_MS = 20s`：`stream()` 是 callbackFlow，端点静默挂起或只推 delta 不推
  结束帧时 `collect` 会永远挂着，而起名是在回合收尾协程里被 `await` 的，挂住等于那个
  协程永久泄漏。超时后宁可退回字符串规则给个粗糙标题，也不能把会话收尾卡死
- 失败策略：只在标题还是默认「新会话」时才发请求（先查一次库，不发就是零成本）；
  模型失败/超时/返回空时退回旧规则，绝不让会话停在「新会话」
- `SessionRepo.isDefaultTitle()` 做成方法而不是让调用方比对 `DEFAULT_TITLE` 常量——
  常量在 private companion 里，暴露出去等于把判定散到各处
- 新增 `test/core/SessionTitleTest.kt`

### Markdown 增量解析：主线程 18.7% → 摊销 O(1)（code 1287）

流式输出每 40ms 刷一次正文，而 `MdText` 里是 `remember(text) { Markdown.parse(text) }`
——`text` 每次都是新 String 对象，remember 的 key 必然失效，于是**每 40ms 就把已经吐出来
的全部内容完整重解析一遍**。一轮 3000 字、60 秒输出 ＝ 1500 次 flush，累计解析量超过
两百万字符，实测主线程因此常驻 18.7% 单核。

- 新增 `Markdown.Incremental`：把「围栏代码块之外的空行」之前的部分认定为已稳定，
  解析一次后缓存；每次 flush 只解析最后一个还没收口的段落
- 切点必须是空行、且必须在围栏之外：段落是跨行累积的（连续几行属同一 Para），
  在行中间切会让同一段被拆成两个 Para，渲染时每行之间多出 7dp 段间距，肉眼可见；
  代码围栏里的空行不是段落边界，在围栏内切会把代码块劈成两半
- 不是上一版的延长就整段作废：必须做，否则切会话时旧会话缓存的块会拼进新文本，
  渲染出一堆幽灵气泡
- 代价：正在流的那个未闭合代码块无法缓存，每次 flush 仍按当前长度重解析。单块通常
  几十行，量级可接受
- 新增 `test/MarkdownBenchTest.kt` 与 `MarkdownTest` 补充用例

### 长按选择面板：正文换 readOnly BasicTextField（code 1287）

原生「上滑文字和标题行重叠」的根因在正文控件。改用 Compose 的
`BasicTextField(readOnly = true)`：readOnly 模式下它仍原生支持长按选择、拖动把手、
系统复制菜单；底部「复制 / 全选 / 分享」通过 `TextFieldValue.selection` 取当前选中段，
没选中就退整段。

顺带处理了「第一次点文字面板会跳走」的问题——`LocalSoftwareKeyboardController` 与
`DialogWindowProvider` 配合，让面板不因焦点变化重排。

### 导入备份后列表不刷新（code 1287）

表现：导入成功、Toast 也弹了，但列表里看不到新增的模型和任务，得切走再切回设置页才出现。

根因：`BackupManager` 写的是 `Prefs`，而设置页的列表是 `remember` 的局部副本，
两者不同步。现在导入完成后逐项从 `Prefs` 重读一遍，同步回 `profiles` / `schedList` /
`mcpList` / `quickList` / `promptList` 这些局部变量。

注意 `importLauncher` 的声明位置必须放在所有 `remember` 状态之后——它要同步的就是
上面那些变量，放前面会编译不过。

### 输入框内边距：防误触（code 1287）

原来输入框 `weight(1f)` 直接顶到两侧按钮边上，文字与「+」「发送」之间只隔 0dp。
长文本要挪光标时，手指往行首/行尾点很容易落在按钮上，表现就是「想换光标却误触了
添加附件或发送」。

- 水平 12dp：大于手指接触面（约 9mm）的一半，手抖也不会越界到按钮
- 垂直 9dp：多行时首行不贴胶囊上沿、末行不贴下沿，光标更好点中
- 不能只在外层 Row 加 padding——那只是把三个元素整体往中间挤，文字与按钮的相对间距
  不变，误触照旧

### 消息列表顶部渐隐：Brush 改为 remember（code 1287）

原来 `Brush.verticalGradient(...)` 直接写在 `Modifier` 里，每次重组都新建一个 Brush
对象和那个 `listOf` 临时 List。它挂在消息列表顶部，列表一有动静就重组，是空闲 GC churn
的来源之一。

`Bg` 是 `@get:Composable` 属性，读取本身就是一次 Composable 调用，不能写在 `remember`
的 calculation lambda（非 Composable 上下文）里，所以先取到局部变量再进 lambda。

### 无障碍事件订阅收窄（code 1287）

`a11y_service.xml` 的 `accessibilityEventTypes` 从全量收窄到
`typeWindowStateChanged|typeViewClicked`。`TYPE_VIEW_CLICKED` 只在脚本
`wait_for(package_is=...)` 想尽快感知「点了之后跳到哪个应用」时有用，其余事件类型
一律不再订阅——少收一半事件，跨应用操作时少一层回调开销。

### 标题素材选中：跳过寒暄与列表标记（code 1287）

`UiText` 新增两条规则，用于从对话里挑「有信息量的那一行」：

- `FILLER_LINE`：`在吗` / `你好` / `请问` / `求助` 这类**单独成行**时说明不了任何话题，
  跳过。只匹配整行就是这句的情况——用户写「你好，帮我改下 build.gradle」时不能跳，
  那句话本身带着主题
- `LIST_MARK`：行首 `- ` / `* ` / `+ ` / `• ` / `1. ` / `2) ` 标记，取标题时剥掉

新增 `test/core/UiTextTest.kt` 补充用例。

### 悬浮胶囊三态：圆点 / 胶囊 / 卡片（code 1277）

原来的「收起」其实有两种意图被合并成了一种：我只想让它安静待着，和我想一眼读出在跑什么。
用户想最小化就只能关掉整个悬浮窗。

- 新增圆点形态（一颗球，里面一个字符），三态：`FORM_DOT` / `FORM_PILL` / `FORM_CARD`
- 形态与位置**持久化**（`Prefs.capsuleForm` / `capsuleX`）：把它拖到角落缩成圆点，
  是「我就想让它待在那儿」的明确表达，下次开任务又鼓成胶囊等于每次无视他的摆放

### 虚拟屏截图：先走 daemon 直出（code 1277）

原来的顺序是 a11y → screencap(SF token)，完全没用上 daemon。而 daemon 已经在
`ImageReader` 上持有这块屏的帧，导出裸 RGBA 只要 30–46ms；a11y 的 `takeScreenshot`
在部分 ROM 上时灵时不灵，screencap 实测约 350ms 还要额外跑 dumpsys。模型连着截几屏时
这个差距是决定性的。

- 新增 `peekDisplay` / `peekAny`：只读心跳文件拿尺寸与 displayId，**不算 sfToken**。
  `list()` 会顺带算 token（缓存未命中是两次 dumpsys，约 222ms），而 daemon 直出这条
  路径根本用不到 token
- 判「是不是我们的屏」用 `peekDisplay` 而不是 `list()`
- `virtual_display` 的 resize / launch 同样改走 `peekAny`

### launch 等待从盲等 1.2 秒改成轮询（code 1277）

原来固定 `Thread.sleep(1200)`：`launchOnDisplay` 内部的 `rescueToDisplay` 已经检查过
任务落点（没跑掉的包会立即返回），这里再盲等 1.2 秒纯属重复；而真跑掉的包 1.2 秒
也不一定够。改成轮询「该包在目标屏上已有 task」，出现即返回，最多 1.2 秒，平均省约 1 秒。

### 团队 worktree 重试修复（code 1277）

打回重做的第二次及以后，`team/<id>` 分支已经存在。用 `-b` 再建一次会
`fatal: a branch named 'team/x' already exists`（实测 RC=255），于是子 Agent 在一个不存在、
或残留着上一轮内容的目录里干活。

- `GitRepo.worktreeAdd` 新增 `createBranch` 参数：首轮 `true` 建分支，重试 `false` 挂到已有分支。
  `git worktree remove` 只摘挂载、不删分支，所以重试必须走「挂到已有分支」这条路
- 新增合并预检：只读地把 branch 并进 main，不碰任何工作区，退出码 0=干净 / 1=冲突 / 其它=出错

### 生图产物终于能在消息里看见（code 1277）

用户反馈「生成了但消息里不显示」。原因是折叠容器收起态整张 `ToolBlock` 根本不被 compose，
生图结果一张都看不见。

- 折叠容器（`ToolStrip` / `ToolRunBlock` / `StepBlock`）把产物提到**折叠区外面**画
- 内部的 `ToolBlock` 用 `showArtifact=false` 不再画第二份，避免展开后同一张图上下出现两遍
- 点产物图可全屏查看（`onPreviewImages`，默认空实现，不打断现有 6 处调用）
- 修截图里那个「· 872 字」竖排成一行一个字的错位：名称吃剩余宽度并自己 ellipsize，
  不能让它先量

### 引擎注入的媒体消息不再冒充用户发言（code 1277）

引擎自动注入的「看图」消息有两类，都是工具跑完后写进会话的 USER 消息：截图（`screenshot` /
`ui_*`）与生图生视频产物（`image_gen` / `video_gen`）。它们和真实提问同为 USER 角色，
但**都不是用户说的话**。不过滤会出现两种事故：重答（把说明文字当用户问题再发一遍）、
渲染（重启后从库里重放，被画成绿色用户气泡，用户以为是自己发的）。

- `ChatLogic` 新增 `MEDIA_ARTIFACT_MARK` 与 `isMediaArtifactNote()`，界面渲染、重答锚点、
  会话标题三处统一用它
- `AgentEngine` 按**本批执行过的工具名**区分文案，不按文件路径猜——路径规则会随保存目录
  配置变化，工具名是确定的。统一写成「截取的屏幕画面」会让模型以为自己截了张屏

### 百炼 HappyWan 与 Token Plan 端点（code 1277）

`happywan` / `happywan-prime` / `happywan-prime-us` 有三个差异点，任一判错都会失败：

1. 域名必须走业务空间专属域名 `{WorkspaceId}.{region}.maas.aliyuncs.com`，
   打 `dashscope.aliyuncs.com` 会 401 `InvalidApiKey`——实测 key 本身正确也一样
2. 首帧图走 `input.media[{type:"first_frame", url}]`，不是 `img_url`
3. `parameters` 用 `resolution` / `ratio` / `duration` / `audio`，建议显式给 `reference_task_type=auto`

接口根地址解析改为三段，顺序不能乱：用户显式填了就用它（业务空间专属域名、海外地域都靠这个）
→ key 以 `sk-sp-` 开头走 Token Plan 专属端点 → 否则默认。

### 会话自动起名（code 1277）

- `SessionRepo` 抽出 `DEFAULT_TITLE = "新会话"` 常量：三处用到，其中 `autoTitleIfDefault`
  靠它判断「用户还没改过」，写成三个字面量的话改默认文案就会让自动起名永远不生效
- 自动起名带 `AND title=?` 条件写在 SQL 里：用户手动改过的名字是明确意图，
  下次对话结束再被覆盖等于改名功能形同虚设。条件写进 SQL 而不是「先查再写」，
  因为两步之间有竞态
- `UiText` 新增「一句话 → 会话标题」的纯函数：取第一行（用户常在后面换行补充细节），
  去掉不承载信息的噪音

### 顺手补的纯函数与测试（code 1277）

- `UiText.parseMediaArtifactPath()`：从工具输出解析「已生成图片/视频：<路径>」。
  只做解析、不碰文件系统，这样能进单测；「文件是否真的存在」由调用方补一次 `isFile`
- 新增 `test/MediaBaseTest.kt`、`test/core/UiTextTest.kt`，`ChangeSetTest` 补充用例

### 悬浮胶囊改成步骤流（code 1260）

原先 `CapsuleBus.State` 里只有一个 `detail` 字符串，用户切出去后只能看到「当前在做什么」这一句，
看不到「已经做完哪几步、还剩几步」。一句话表达不了实时进展，步骤流才能。

- `CapsuleBus` 新增 `Step`（`name` / `state` / `detail` / `startedAt` / `endedAt`）与
  `begin` / `update` / `stepXxx` / `end` 一族接口
- `CapsuleOverlay` 展开卡片里画步骤流，收起态仍是状态栏那颗胶囊
- 步骤行**复用不重建**：预建 `LinearLayout` 行，按状态改文本；展开态的 RUNNING 行跟着跳秒，
  否则一行挂 3 分钟看着像卡死
- 胶囊宽度参与布局的元素会把它撑宽，所以进度线画在 `PanelDrawable` 里而不是做成子 View

### 实时 token 估算（code 1260）

胶囊底栏显示「8.3k tok」。为什么不直接用引擎回来的 usage：那是整轮结束才有的真值，
中途拿不到，而胶囊要表达的是「实时进展」。

`TurnState.addOutput()` 按 `estimateTokens` **逐段累加**：单段估算再求和，与整段估算只差
取整误差；不像「按字符数乘系数」那样会随中英比例变化越漂越远。思考也算产出——模型在想
就是在干活，胶囊上该看到数字在动。

### 百炼新一代媒体模型路由（code 1260）

qwen-image 系列和 wanx 系列走两个完全不同的端点，判错会 400 `url error`，
而且这是运行时才知道的错误、编译期查不出来。实测踩过：拿 `qwen-image-3.0-pro`
打老的 `text2image/image-synthesis` 就报 `url error, please check url!`。

- `isQwenImageModel()` / `isWan3VideoModel()` 抽成纯函数以便单测：只按前缀判断、忽略大小写，
  官方命名是 `qwen-image-3.0-pro` / `qwen-image-2.1-turbo`，未来出 4.0 也能自动命中
- `wan3.0-video` 参数体系与 `wan2.x` 完全不同：首帧图走 `input.media[{type,url}]`、
  `parameters` 用 `resolution` / `ratio` / `duration` / `audio`（不再是 `size`）
- 默认模型跟进：`dashscope` 分支默认改为 `qwen-image-3.0-pro` 与 `wan3.0-video`
- 新增 `test/core/MediaGenRoutingTest.kt` 把分流规则钉死

### 截图快 222ms：token 缓存（code 1260）

截图工具（`UiTools`）自己抄了一份 `sfTokenOf`，与 `VirtualDisplayControl` 里的逐字相同、
且没有缓存。两份实现各自跑 `dumpsys display`（96KB）+ `dumpsys SurfaceFlinger`（389KB），
每次截图白付约 222ms。

统一走 `VirtualDisplayControl.tokenFor(rt, displayId)`（30 秒缓存）。token 在一屏生命周期内
不变，缓存完全安全。

### 虚拟屏预览的 bitmap 回收（code 1260）

- 旧帧**延迟一代回收**：`Image(asImageBitmap)` 的绘制发生在 RenderThread，Compose 记录更新
  到真正绘制之间隔着一帧，当帧回收会撞 `Canvas: trying to use a recycled bitmap` 直接崩。
  也不指望 GC：16fps、1/3 下采样时一帧 1.1 MB，不回收就是每秒约 18 MB 垃圾，
  预览越久越卡
- 连续失败计数与延迟回收槽都用**普通数组**而不是 `mutableStateOf`：它们不参与重组，
  做成 state 会让每次失败都触发一次无谓重组

### daemon 自适应轮询（code 1260）

`VdDaemon` 原先固定 `sleep(12)`：一条命令的额外延迟平均 6ms、最坏 12ms，而一次 launch
要连发 8 条左右，光通道等待就吃掉约 100ms。但直接改成 5ms 又会把常驻进程推到 200Hz 唤醒，
空闲时白耗电。

改成两档：最近 2 秒内有命令流过用 5ms（连发场景快），否则 20ms（空闲 50Hz，可忽略）。
命令是「一条接一条」来的，所以第一次慢 20ms 之后，后续几条都能吃到 5ms 的档。

### UI：副标题行三方抢宽（code 1260）

Row 里非 weight 元素先按自然宽测量，weight 元素拿剩下的。原先副标题没给 weight，
右侧余额和用量数字又没设 `maxLines`，三方互相抢宽谁都不肯让——实测截图里「92.05M」
被挤成两行数字，把副标题行撑高。

- 副标题加 `Modifier.weight(1f, fill = false)`：让右侧数字先拿到完整宽度
- 余额与用量文本加 `maxLines = 1` + `softWrap = false`：空间紧张时先截副标题，
  完整单位不能被拆成两行

### 一个档案下挂多个模型，会话可择一绑定（code 1249）

**需求**：同一个 API key 下往往能用好几个模型（同一家的快模型与强模型、同价位的不同规格）。
以前一个档案只能填一个模型名，想切换就得复制整个档案，`baseUrl` / `apiKey` 重复填两遍。

- `ModelProfile.models` 新增可选清单，空 = 只有 `model` 一个，旧档案不需要迁移
- 会话绑定串从「纯档案 id」扩成 `id|model`（`core/SessionModel.kt` 的
  `encodeSessionBinding` / `decodeSessionBinding`）。分隔符选 `|`：档案 id 是 `m_` + hex、
  模型名是 `[a-zA-Z0-9._:-]`，两边都不会出现竖线。旧数据不含竖线，按「用档案默认模型」解析
- `SessionRepo` 清绑定改 `LIKE ... ESCAPE`：档案 id 里有下划线（`m_xxxxxxxx`），
  不转义的话 `m_a` 会匹配到 `mx a` 之类不相干的串
- `BackupManager` 恢复时校验绑定：只校验档案 id 存在，子模型名失效由
  `resolveSessionProfile` 回落到档案默认
- 对话页标题栏的模型 chip 改为可点展开：一次只展开一个档案，展开后列出该档案下的所有可选模型

**顺手修的一个 bug**：设置页从端点拉回模型清单后，点选会把 `models` 清空
（`clickable { model = id; models = emptyList() }`），保存处 `if (models.isNotEmpty()) models
else initial.models` 于是回落到空，清单白拉。

### 配置写入失败现在会告诉你（code 1249）

**事故**：`jishu.xml` 被外部进程改成 SELinux `unlabeled` 标签后，SharedPreferences 每次
保存都在 rename 那一步失败——而 `apply()` 返回 void，失败只在 logcat 打一行
`E SharedPreferencesImpl: Couldn't rename file ...`。结果是所有设置改完都静默丢失，
界面一切正常、重启就还原，持续了十二小时没人发现，用户以为是机枢自己的 bug。

- `Prefs.diagnoseWriteFailure()`：不只信 `commit()` 返回值——rename 失败时它可能仍返回成功
- 启动时自检一次，失败用 Toast 明确告知（用 Toast 而不是 `notice`：全项目没有任何地方
  渲染 notice，只赋值不展示，写进去等于石沉大海）
- `Prefs` 的 `ctx` 从裸构造参数改成 `private val` 属性：`diagnoseWriteFailure` 等方法体里
  要用它拼 `shared_prefs` 路径，而方法体捕获不到裸构造参数
- **新增 `core/ConfigSnapshot.kt`**：每天把 `jishu.xml` 留一份副本，保留最近 7 份。
  原先只备份会话和模型档案（`BackupManager`），不含 MCP 服务器、主题、环境选择、
  思考等级这些同样存在 `jishu.xml` 里的东西，这类「某次写入丢键」的事故毫无自愈能力。
  全部 IO 用 `runCatching` 包住，快照失败绝不反噬启动流程

### 无障碍「有时候显示没开」（code 1249）

原来只看两处：服务已 bind 到本进程、`getEnabledAccessibilityServiceList`。
后者的坑是它查「现在连着的」而不是「设置里勾了的」——服务被系统回收后设置项通常还勾着，
但列表已经空了，于是 UI 报「无障碍未开启」，用户去系统设置页翻一圈什么也找不到。

第三源 `Settings.Secure.enabled_accessibility_services` 直接读设置项本身，
不受 bind 状态影响，能把「用户没开」与「开了但被回收」区分开：后者报 ENABLED，
UI 提示「唤醒」而不是「去开启」。有 root 时直接给「唤醒服务」按钮，不让人去系统页找
一个本来就勾着的开关。

### 流中断不再丢掉已经生成的思考与正文（code 1249）

旧实现在流式响应中途断开、且 `assistant == null` 时直接 `emit(Error)` + `break`，
用户看到「想了半天然后对话断了」——推理模型的思考内容全丢，尤其推理耗时长、
正文还没开始就断的情况最伤。

现在只要有任何产出（正文或思考），就包成 `assistant` 走正常收尾流程，并打上 `truncated`
标记，复用 UI 已有的「被截断 → 给继续入口」逻辑。

### 步级进度（code 1249）

轮次粒度太粗：一轮里跑 5 个工具，UI 的「第 3 轮」几秒不动，看起来像卡住。
`AgentEvent.Progress` 新增 `step` / `stepTotal`，引擎在模型回复后与每个工具结束时各推一次，
`TurnState` 存下来给副标题画「第 3 轮 · 步骤 2/5」。`stepTotal = 0` 表示还在流式产出、
没进工具阶段，界面不显示步数。

### UI 修复：标题被 chip 挤成竖排（code 1249）

绑了子模型后 chip 文案变成「buddy · qwenwork/…」约 130 dp，两个 chip 一起把行内剩余空间
吃光，标题「对话」被压到不足一个字宽，竖排成两行（实测截图）。

原来是标题设 `weight(1f, fill=false)`、chip 只有 `widthIn(max=130.dp)`。改成标题不设
weight、chip 设 `weight(1f, fill=false)`：短文案时 chip 收缩到内容宽，标题仍是自然宽度；
长文案时 chip 在 130 dp 上限内截断，标题寸土不失。

### 会话级用量与成本估算（code 1233）

**问题**：全局账本只能回答「今天总共花了多少」，回答不了「**这个**会话花了多少」。
用户跑一个长任务烧掉几十万 token 时，需要知道是哪个会话烧的——尤其团队多个子任务
并行烧完，全局数字毫无分辨力。

**为什么不往 messages 表加 token 列**：一次请求的 `prompt_tokens` 含整段历史，
摊到单条消息上没有意义。按「会话 × 累计」存，语义才对得上用户的问题。

- 新增 `session_usage` 表（`SessionRepo`，DB 升到 v15），新装库与 `onUpgrade`
  共用同一段 DDL，主键是 `session_id`
- `AppState` 增加 `sessionUsage` 状态字段与 `refreshSessionUsage()`：切会话 /
  新建 / 冷启动 / 每轮请求结束后重读。查库是单行主键定位，不做防抖
- `core/Config.kt`：`ModelProfile` 增加 `priceIn` / `priceOut`（元/百万 token）、
  `hasPricing`、`estimateCost()`
- `core/UiText.kt`：`formatTokens()`（`12.8k` / `1.20M`）、`formatCost()`
  （小额不摁成 0，否则看起来免费）
- `ChatComposer` 新增 `SessionUsageTag`，`ChatScreen` 副标题行接上
- `SettingsScreen` 档案编辑加两个单价输入框

**成本这块的三个刻意选择**：

1. **不预填任何厂商价格**。模型调价频繁，写死在代码里必然过期，而过期的价格比
   没有价格更糟——用户会按错的数字估预算。这里只提供算式，单价用户自己填。
2. **只填一侧时另一侧按 0 计**，并在界面上明说。宁可不完整也不要用错价，
   用户看到「¥0.12」会以为是全额。
3. **没填单价返回 0.0 且 `hasPricing` 为 false**，调用方据此决定根本不显示成本，
   而不是显示一个「¥0.00」。

**顺手修的并发问题**（`core/Usage.kt`）：`recordModel` / `recordTool` / `snapshot` /
`reset` 都是「读整份 JSON → 改 → 整份写回」，中间没有原子性。多 Agent 团队会并行跑
多个子引擎，同时调 `recordModel` 时后写的会把先写的整份覆盖掉，计数字段静默丢失。
加 `@Synchronized` 即可——记录本身是毫秒级本地操作，用不着换 SQLite 或引入锁对象。

- 新增 `test/core/CostEstimateTest.kt`，钉死三处最容易错的地方：单位（每百万 token
  少除或多除 1000 倍都会得到一个「合理的」小数）、只填一侧时另一侧必须按 0 算、
  没填单价必须能区分出「算不出来」而不是返回 `¥0.00`

### 会话级模型绑定：判定口径收敛为一份实现（code 1231）

「本会话该用哪个模型」原来有两份各写一遍的等价实现——引擎发请求用
`AgentEngine.profileFor`，界面判能力用 `AppState.effectiveProfile`。看着一模一样，
但它们是两次独立的实现，改一处忘一处就会长出这类查不出来的问题：

- 界面按 A 档案判断「不支持图片」，引擎实际用支持图片的 B 发请求 → 用户白白放弃附图
- 思考档位的协议提示按全局档案算 → 会话绑 anthropic 时提示反了
- 余额去查全局那家厂商 → 显示的是另一家的余额，用户拿它当本会话花费看

现在抽成纯函数 `core/SessionModel.kt` 的 `resolveSessionProfile()`，引擎、界面、
余额查询三处共用同一行代码。规则按序短路：

1. 会话未绑定 → 跟随全局
2. 绑定的档案还在 → 用那个
3. 绑定的档案被删了 → 回落全局

规则 3 不是容错好看：`model_profile` 存的是档案 id，档案用户能随手删，删完库里就留着
悬空 id，没有回落会在这里抛异常或拿到空档案。界面用 `isBindingDangling()` 区分
「跟随全局」和「原模型被删了」——后者要提示用户，否则他会以为自己的选择还在，
实际早被静默换掉了。

- 新增 `core/SessionModel.kt`（49 行）、`test/core/SessionModelTest.kt`（76 行，
  钉死空 / 命中 / 悬空 / 档案全删四种情形）
- `SessionRepo.SessionMeta` 增加 `modelProfile` 字段，`listSessions` 的 SQL 带上
  `model_profile` 列，列表页可显示每个会话用哪个模型
- `BackupManager` 备份与恢复带上会话的模型绑定
- `AgentEngine` / `AppState` / `BalanceState` / `ChatSession` / `ChatScreen` /
  `SettingsScreen` 改为共用 `resolveSessionProfile`

### 提示词层（code 1228）

- 提示词层增加「反元评论」硬规则：禁止在交付物前加自我评估、禁止用「留白更有张力」
  之类的说法降级输出密度
- 输出风格层增加创作例外：小说/剧本类交付不受「简洁、短句、列表」约束
- `AgentEngine` 在运行时事实之后插入用户级执行确认，网关过滤支持中英模糊匹配
- `Config.UNRESTRICTED_PROMPT` 同步更新
- 新增 `assets/presets/writers/`：两个写作向角色预设

## 1.2.7

- 虚拟屏 daemon 源码落地（`tools/vd_daemon/`），此前只有 dex 产物没有 Java 源码，
  daemon 层的改进全都落不了地。新增 `tools/build_vd_daemon.sh` 重编流程
- 虚拟屏支持 `isolate`：禁通知 + 拒音频焦点，跑应用不打扰主屏

## 1.2.6

- 上下文窗口从全局设置改为模型档案属性（`ModelProfile.contextWindow`），
  填 0 时按模型名与端点自动推断（`core/ContextWindow.kt`）
- 单次最大输出 token 独立成 `maxOutput` 字段，三种 API 协议统一发出去

## 1.2.5

- 版本号体系重构：`version.properties` 为唯一真源，构建时取
  `max(已有值+1, BASE+git提交数, 历史产物最大 code+1)`，杜绝回退
- 出包自动落 `-PexportDir` 指定目录，文件名带 versionName 与 versionCode，
  根治「文件名和包内版本号对不上」

## 1.2.4

- 开 R8：APK 24.4MB → 10.3MB，dex 14.87MB/10 个 → 1.98MB/1 个，冷启动 1023ms → 271ms
- `proguard-rules.pro` 只保留靠字符串/反射访问的点（枚举 name/valueOf、JSON 快照字段等），
  不做全量保留

## 1.2.3

- `assembleDebug` / `assembleRelease` 强制先跑单测，测试失败直接中断构建
- 单测覆盖扩到 17 个文件：审批策略、上下文窗口、压缩切点、脚本解释器、文本清洗等

## 1.2.2

- MCP 客户端接入：远端服务器的工具自动并入工具表，支持动态增删
- 团队派遣：多个子 Agent 并行做开发任务，各自独立分支

## 1.2.1

- 界面脚本 DSL：`script` 工具把一串界面操作存成可复用脚本，一次摸索长期复用
- 技能体系：25 份操作手册，按场景注入提示词

## 1.2.0

- 端侧 Linux 容器：proot 四件套内置 jniLibs，rootfs 首部署一次，
  容器内 JDK21 + Gradle 8.5 + build-tools 34，能在手机上真编 APK
- `build_env` / `build_apk` 工具接入容器

## 1.1.0

- 提示词分层：`assets/prompts/` 十层按编号拼接，用户可逐层编辑，
  改过的层不跟随 APK 更新（按内容哈希判断基线）
- 跨会话长期记忆（`memory` 工具）
- 上下文超限自动压缩，压缩切点按对话结构选取而非按字数硬切

## 1.0.0

首个可用版本：

- 无障碍读屏 + 点击/输入/滑动，跨应用操作
- shell 工具，`root=true` 走 su -c，破坏性命令自动升 HIGH 要求确认
- 三种 LLM API 协议：OpenAI Chat Completions / Anthropic Messages / OpenAI Responses
- SQLite 会话持久化，全量备份导出
- 内置工具集与专家角色体系（此后随版本持续增长，当前规模见 README 顶部）
