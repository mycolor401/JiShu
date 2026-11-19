# tools/legacy —— 历史一次性产物归档

这里的东西**不是构建依赖**，只是留档，随时可删。搬到这里的理由：原来散在工程根目录，
和真正的构建文件（build.gradle / settings.gradle / gradle.properties）混在一起，
每次改代码都要在一堆 `patch_*.py`、`*.bak-0523` 里翻。

## 内容

### 一次性补丁脚本（6 个 .py，均已无任何引用）
| 文件 | 当时的用途 |
|---|---|
| fixbuildenv.py | 修构建环境 |
| fixlocal.py | 修 local.properties 里的 SDK 路径 |
| fixplugins.py | 修 gradle 插件声明 |
| measure_tools.py | 量工具数量 |
| patch_chat.py | 按字符串打补丁改 ChatScreen |
| patch_settings.py | 按字符串打补丁改 SettingsScreen |

**教训**：这些 `patch_*.py` 是用「字符串替换」批量改 Kotlin 源码的，一旦源码结构变了就会
静默改错位置或改不动。以后改代码用 edit 工具按完整函数体替换，不要再写这类脚本。

### 备份文件（3 个 .bak-0523）
- `build.gradle.bak-0523`
- `settings.gradle.bak-0523`
- `gradle.properties.bak-0523`

2026-05-23 手工改构建配置前的备份。**现在 git 已经可用（容器内 git 2.47.3），
备份应该交给 git，不要再手工拷 .bak**：

```sh
sh /data/user/0/dev.jishu.agent/files/gitj.sh status      # 看改了什么
sh /data/user/0/dev.jishu.agent/files/gitj.sh diff <文件>  # 看具体差异
sh /data/user/0/dev.jishu.agent/files/gitj.sh log --oneline -5
```

### build-release.log
一次历史 release 构建的日志，仅留档。

## 想恢复回根目录

```sh
cd /sdcard/projects/JiShu && mv tools/legacy/*.py tools/legacy/*.bak-0523 . && mv tools/legacy/build-release.log .
```
