# 机枢 JiShu

一个跑在手机本地的端侧智能体：能真的执行 shell（含 root）、读写文件、读屏点控件、输入文字，也能在机内直接编译 APK。会话、密钥、文件都在本机，除了你自己配的模型 API 和 MCP 服务器，不经过任何第三方。

[![下载最新版](https://img.shields.io/github/v/release/mycolor401/JiShu?label=最新版)](https://github.com/mycolor401/JiShu/releases/latest)

## 下载

到 [Releases](https://github.com/mycolor401/JiShu/releases/latest) 下载 APK 安装（arm64-v8a，Android 8.0+）。已装旧版的可在 App 内「管理中心 → 关于 → 在线更新」直接升级。

## 能做什么

- **真执行**：shell（含 root / 无 root 容器两种模式）、文件读写、改动回滚
- **操作手机**：无障碍读屏、点控件、打字、虚拟屏，控件树读不到的界面有 OCR 兜底
- **机内构建**：内置 Linux 环境（Debian / Ubuntu / Kali 按需下载），JDK + Gradle + Android SDK 齐全，能直接在手机上编译出 APK；Python / Node / Go / Rust / Flutter 工具链一键装
- **多模型**：自配任意 OpenAI / Anthropic 兼容 API，思考等级、上下文压缩、用量与余额统计
- **扩展**：MCP 外部工具、技能（SKILL.md）、角色卡、多 Agent 团队派遣、定时任务与场景自动化
- **后台形态**：灵动岛三样式（圆点 / 胶囊 / 卡片）+ 前台服务通知，任务跑着也能切出去干别的

## 1.3.0 更新（2026-12-30）

- 全 App 控件迁到 COUI（ColorOS 风格组件库），管理中心 23 个功能六组白卡，设置改二级 / 三级 / 四级页面
- 说明文字全显不省略，右侧消耗洞察面板升级
- 治重复思考：工具回合回传思考内容，模型不再每轮重读原话
- 点停止真正掐断上游生成，流式假活看门狗，后台灵动岛生命周期修复
- 构建链升 Gradle 9.6 / AGP 9.5 / Kotlin 2.5，Linux 环境档位化按需下载

完整更新记录见 [Releases](https://github.com/mycolor401/JiShu/releases)。

## 开源致谢

机枢站在这些开源项目之上：

| 项目 | 用途 | 协议 |
| --- | --- | --- |
| [COUI](https://github.com/suqi8/coui) | ColorOS 风格组件库 | Apache-2.0 |
| [Lobe Icons](https://github.com/lobehub/lobe-icons) | 模型厂商品牌图标（出处见 docs/vendor-icons-NOTICE.md） | MIT |
| [Jetpack Compose / Material 3](https://developer.android.com/jetpack/compose) | 声明式 UI 框架 | Apache-2.0 |
| [Kotlin / Coroutines](https://kotlinlang.org) | 语言与协程 | Apache-2.0 |
| [OkHttp](https://square.github.io/okhttp/) | 网络请求 | Apache-2.0 |
| [Vosk](https://alphacephei.com/vosk/) | 离线中文语音识别 | Apache-2.0 |
| [PRoot](https://proot-me.github.io/) | 无 root Linux 容器 | GPL-2.0 |
| [BusyBox](https://busybox.net/) | 容器基础命令集 | GPL-2.0 |
| [Git](https://git-scm.com/) | 版本控制工具 | GPL-2.0 |
| [Apache Commons Compress](https://commons.apache.org/proper/commons-compress/) | 压缩包解压 | Apache-2.0 |
| [XZ for Java](https://tukaani.org/xz/java.html) | .xz 解压 | Public Domain |
| [JNA](https://github.com/java-native-access/jna) | 原生桥接 | LGPL-2.1 / Apache-2.0 |

另使用 Google ML Kit 文字识别（离线 OCR，非开源组件，遵循其服务条款）。

## 作者

[mycolor401](https://github.com/mycolor401)
