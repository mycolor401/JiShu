# 更新日志

版本号规则：`versionName` 手工递增（语义版本），`versionCode` 由构建时
从 `version.properties` 单调自增写入，绝不回退——回退会导致系统以「降级」为由拒装。

## 1.2.8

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
