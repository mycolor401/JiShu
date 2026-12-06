# 更新日志

版本号规则：`versionName` 手工递增（语义版本），`versionCode` 由构建时
从 `version.properties` 单调自增写入，绝不回退——回退会导致系统以「降级」为由拒装。

## 1.2.8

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
- 44 个工具、23 个专家角色
