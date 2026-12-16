# 机枢 JiShu

[![Download](https://img.shields.io/github/v/release/mycolor401/JiShu?label=%E4%B8%8B%E8%BD%BD%E6%9C%80%E6%96%B0%E7%89%88&color=2ea44f&style=for-the-badge)](https://github.com/mycolor401/JiShu/releases/latest)
[![License](https://img.shields.io/badge/license-Apache--2.0-blue.svg?style=for-the-badge)](LICENSE)
[![Platform](https://img.shields.io/badge/Android-8.0%2B%20%C2%B7%20arm64--v8a-3ddc84.svg?style=for-the-badge)](https://github.com/mycolor401/JiShu/releases/latest)

**一台 Android 手机上的端侧智能体。** 它不是聊天框，是能真的操作这台手机的系统级代理：
读屏幕、点控件、跑 shell、装 Linux 容器、编 APK、跨应用发消息。

- 语言：Kotlin / Jetpack Compose
- 平台：Android 8.0+（minSdk 26），compileSdk 35 / targetSdk 34，仅 arm64-v8a
- 依赖：无后端。所有推理都走你自己配的模型端点（DeepSeek / OpenAI / Anthropic / 通义 / 智谱 / 火山 / 本地 Ollama……）
- 网络：只在调用模型和下载环境包时联网，无遥测、无上报

## 下载安装

**点上面的绿色徽章，或直接进 [Releases](https://github.com/mycolor401/JiShu/releases/latest) 下载 APK。**

装完有三件事必须做，否则功能残废：

1. **开启无障碍服务**（设置 → 无障碍 → 机枢）——读屏点屏的核心，不开这台手机就只能聊天
2. **授予悬浮窗权限**——审批弹窗要用，不给的话工具调用流程会卡住
3. **填模型端点**（设置 → 模型）——没后端，不填就没法用

root 可选：只有 `sh` 工具在 `root=true` 时需要 su，其余功能不依赖。

```
189 个 Kotlin 文件（主代码 152 / 单测 37）· 48,297 行主代码 · 380 条单测
25 个内置技能 · 23 个专家角色 · 42 个工具 · 10 层可编辑系统提示词
```

---

## 它能做什么

| 能力 | 说明 |
|---|---|
| **看屏幕** | 无障碍服务读控件树（文本/按钮/输入框），自绘界面用截图兜底 |
| **点屏幕** | 按文字、按 id、按坐标点击/滑动/长按，跨应用操作 |
| **跑 shell** | toybox shell，`root=true` 走 `su -c`；破坏性命令自动升风险等级要求人工确认 |
| **虚拟屏** | 起一块独立屏幕跑应用，不抢主屏焦点、不弹通知、不吃音频焦点 |
| **Linux 容器** | 内置 proot + arm64 rootfs，容器里有 JDK21 / Gradle 8.5 / build-tools 34，**能在手机上真编 APK** |
| **MCP** | 接入远端 MCP 服务器，工具自动并入工具表 |
| **技能 / 专家** | 25 份操作手册 + 23 个角色预设，按场景注入提示词 |
| **团队派遣** | 一次派多个子 Agent 并行做开发任务，各自独立分支 |
| **定时任务** | 类似 cron 的本地调度，到点自己跑 |
| **多会话** | SQLite 持久化，上下文超限自动压缩，可回滚 |
| **备份** | 全量会话/配置导出为 JSON |

---

## 架构

```
app/src/main/java/dev/jishu/agent/
├── MainActivity.kt          # 入口，权限编排
├── agent/                   # 认知：提示词组装 / 工具调度 / 主循环
│   ├── AgentEngine.kt       #   一轮对话的完整生命周期
│   └── TeamRunner.kt        #   多 Agent 并行
├── llm/                     # 三种 API 协议：OpenAI / Anthropic / Responses
├── tools/                   # 42 个内置工具，各自实现 Tool 接口 + JSON Schema
├── core/                    # 52 个纯逻辑模块：配置/存储/压缩/策略/评测/环境安装
├── store/                   # SQLite：会话 / 团队 / 备份
├── gui/                     # 虚拟屏、悬浮窗、无障碍注入
├── runtime/                 # 前台服务、定时调度、崩溃兜底
├── mcp/                     # MCP 客户端与管理器
├── script/                  # 界面脚本 DSL（一次摸索，长期复用）
└── ui/                      # 43 个 Compose 文件
```

### 一轮对话发生了什么

```
用户输入
  ↓
AgentEngine 组装 system prompt
  ├─ assets/prompts/ 十层规则（身份→环境→工具选择→任务管理→纪律→流程→输出风格→技能→派遣→用户追加）
  ├─ 运行时事实（当前时间、无障碍状态、设备信息）
  ├─ 记忆（跨会话长期记忆）+ 技能清单 + 专家清单
  ↓
OpenAiClient 流式请求 → 文本 / tool_calls
  ↓
ToolRegistry 派发 → 风险判定 → 需审批则挂起等用户点确认
  ↓
工具结果回灌 → 进入下一轮，直到模型给出最终答复
  ↓
SessionRepo 落库 → 上下文超限则触发压缩
```

### 提示词是资产，不是代码

`app/src/main/assets/prompts/` 下十个 `.md` 文件按编号顺序拼成系统提示词。
首次启动释放到 App 私有目录，用户可在设置里逐层编辑；改过的层不跟随 APK 更新，
没改过的层跟随升级。想改机枢的行为，先改这里，不用碰 Kotlin。

---

## 构建

### 环境要求

- JDK 17
- Android SDK，platforms;android-35 + build-tools;34.0.0 或更新
  （AGP 8.2 对 `compileSdk 35` 会提示「未经官方测试」，实测可用，只是构建日志里多一行警告）
- Gradle 8.5（或直接用仓库自带的 `./gradlew`）

### 出包

```sh
# 1. 指向你的 SDK
echo "sdk.dir=/你的/android/sdk" > local.properties

# 2. debug 包（开箱即用，自动用 ~/.android/debug.keystore 签名）
./gradlew assembleDebug

# 3. release 包（需要自己的签名，见下）
./gradlew assembleRelease
```

产物在 `app/build/outputs/apk/<variant>/`。想同时拷一份到指定目录（手机端自举构建常用）：

```sh
./gradlew assembleRelease -PexportDir=/sdcard/Download
```

不传这个参数就不往项目外写任何东西。

### 更新公告的生成

出包时 Gradle 会生成 `build/generated/changelog/assets/changelog.txt` 并打进 APK，
App 启动后按 `versionCode` 判断「这是不是我还没见过的构建号」，是就弹一次更新公告。
条目来源按优先级：

1. `docs/changelog-draft.md` —— 你在出包前手写的本次改动清单，`- ` 开头的行即条目
2. 没有草稿就取 `git log --since=<上次出包时间>` 的提交标题
3. 两者都没有 → 不写条目，App 端解析为 null，不弹空框

两个要注意的行为：

- **出包成功后会删掉 `docs/changelog-draft.md`**。那份条目已经编进本包，留着会让下一个
  包把同一条公告再带上一次（旧闻重复弹）。所以它是草稿、不是文档，已在 `.gitignore` 里
- 判定用 `versionCode` 而不是 `versionName`。本项目的 `versionName` 长期固定，
  拿它比对会导致「看过一次就再也不弹」

### 签名

仓库**不含任何密钥材料**。release 想签名就自己在项目根建 `keystore.properties`：

```properties
storeFile=keystore/myrelease.jks
storePassword=******
keyAlias=mykey
keyPassword=******
```

`keystore.properties` 和 `*.jks` 都在 `.gitignore` 里。没有这个文件时 release 产出未签名包，
`assembleDebug` 照常可用。

### 在 arm64 手机上自举构建

本仓库在一个 proot 容器里开发，容器内是 arm64 的 JDK21 + Gradle 8.5 + build-tools 34。
要在同类环境里构建，取消 `gradle.properties` 末尾这行的注释：

```properties
android.aapt2FromMavenOverride=/opt/android-sdk/build-tools/34.0.0/aapt2
```

AGP 默认从 Maven 拉 x86_64 的 aapt2，在 arm64 上无法执行，必须覆盖成本地版本。
普通 x86_64 开发机不需要这行，开着反而会因为路径不存在而失败。

### 单测

```sh
./gradlew testDebugUnitTest
```

37 个测试文件、380 条用例，只覆盖纯逻辑（审批策略、上下文窗口计算、压缩切点、压缩保真、
失败恢复策略、最小权限判定、记忆召回排序、屏幕控件树解析、Agent 评测、脚本解释器、
Markdown 分段与增量解析等），不碰 Android 框架，跑得快。

---

## 内置二进制说明

`app/src/main/assets/` 里有三个功能性二进制载荷，共约 16 MB，都是运行时必需：

| 文件 | 大小 | 用途 |
|---|---|---|
| `busybox` | 1.1 MB | 静态 arm64 busybox，提供 chroot/tar/unshare 等 applet，首次启动释放到私有目录 |
| `git-bin.tar.gz` | 1.9 MB | 容器内 git，解压到 rootfs 的 `/opt/jishu-git` |
| `rootfs-tools.bin` | 13 MB | 未压缩 tar，Android platform + arm64 build-tools 工具集 |

`vd_daemon.dex` 由 `tools/vd_daemon/` 下的 Java 源码编译而来，改了源码后跑
`sh tools/build_vd_daemon.sh` 重新生成。

---

## 权限说明

机枢要操作手机，权限确实不小。逐个说清用途：

| 权限 | 做什么 | 不要它行不行 |
|---|---|---|
| `INTERNET` | 调模型 API、下载环境包 | 不行 |
| `BIND_ACCESSIBILITY_SERVICE` | 读控件树、点击、输入、返回 | 不行，这是核心 |
| `SYSTEM_ALERT_WINDOW` | 悬浮窗、审批弹窗 | 审批流程会残废 |
| `MANAGE_EXTERNAL_STORAGE` | 读写 /sdcard 下的文件与项目 | 文件类工具受限 |
| `PACKAGE_USAGE_STATS` | `context_usage` 查前台使用时长 | 可以不给 |
| `READ_CALENDAR` | `context_calendar` 读日程 | 可以不给 |
| `FOREGROUND_SERVICE` | 长任务不被杀 | 长构建会断 |
| `SCHEDULE_EXACT_ALARM` | 定时任务准时触发 | 会漂移 |
| `RECEIVE_BOOT_COMPLETED` | 重启后恢复定时任务 | 可以不给 |

root（可选的 su）只有 `sh` 工具在 `root=true` 时才会用到，不给也能用大部分功能。

---

## 风险须知

- **审批策略**：普通命令 MEDIUM 级可在设置里放行；`root=true`、`rm -rf`、`pm uninstall`、
  `settings put`、`reboot` 等破坏性命令自动升 HIGH，每次都要求人工确认。这个策略在
  `core/ApprovalPolicy.kt`，有单测覆盖。
- **模型会犯错**：模型给出的 shell 命令一定有跑错的时候。重要数据先备份，别在有敏感东西的
  设备上开全自动。
- **内存**：低内存设备上 Gradle 构建容易被 LMK 杀，`gradle.properties` 里已经把
  `parallel` 关掉、堆上限封在 3G+1.5G，别调大。
- **自举编译**：手机上编 APK 大约要几分钟，期间别切前台重应用。

---

## 关于「模式」

机枢的提示词层实现了若干「模式」（操作者授权、无限制等），它们改变的是**模型的回答风格**
——减少自我审查、直接给结果、创作时不降级。这是提示词工程，不是绕过模型自身的安全约束；
模型的底层对齐仍然生效。

---

## 许可证

Apache License 2.0，见 [LICENSE](LICENSE)。

## 参与

见 [CONTRIBUTING.md](CONTRIBUTING.md)。
