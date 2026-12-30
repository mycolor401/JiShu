# 经验条目（learnings）

> 每条：**反直觉事实 / 坑 + 证据**。写在这里的都是踩过一次、不希望再踩的。
> 借鉴 ACS 的 `docs/process/learnings.md` 体例。
> 规则：只写「下次会改变做法」的结论；写完要能被验证（带证据或可复现步骤）。

## 渲染与 UI

- **这台设备上 RenderEffect / `Modifier.blur` 不出模糊效果**。
  1421~1427 七版实现（半透明 → `CompositingStrategy.Offscreen` → 双层 `GraphicsLayer` →
  挂 `blurLayer` + 帧循环 → 官方 `Modifier.blur` → 全局帧脉冲 → 缩略层放大）全部无效。
  日志（`engine.log` 的 `[glass]` 标签）证明绘制确实在跑：`record` 与 `strip` 每帧同步递增、
  尺寸正确（1440×2792 → 条 1440×260）、`empty=false`、半径 129px —— **就是不糊**。
  结论：要做「玻璃」，走半透明 + 渐变带（1428 定版 `GlassConfig.kt`），别再回头试模糊。
- **`AlertDialog` 必须显式 `containerColor = Card`**。
  不给时 M3 用 `surfaceContainerHigh`，而本主题只覆盖了 `surface/surfaceVariant`，
  `surfaceTint` 又是透明的，于是走默认偏粉紫的容器色——其它弹窗都写了 Card，只有一处漏了，
  截图里就那一个是粉色。
- **Compose 的 `TextButton` 自带 48dp 最小触控高度**。
  放进 15dp 的副标题行会把整行撑到 48dp，于是「标题被顶高、副标题被压低」，两头都对不齐。
  总览页「刷新」改成纯文字 + `clickable` + padding 后才四页逐像素一致。
- **`JHeader` 的 `actions` 必须留在最后一个参数**。
  调用方（ChatScreen）用尾随 lambda 传它，尾随 lambda 只绑最后一个参数，挪位就编译不过。
- **`graphicsLayer { }` 里的 RenderEffect 只作用于本层 display list**，
  不会被 `drawLayer()` 画进来的子层继承。且一个 `GraphicsLayer` 的 RenderNode 只能挂
  一个父节点，内容区 `drawLayer` 占父后，再在别处画同一层会被硬件渲染器跳过。
  （这是在废掉模糊路线之前搞清楚的真原因。）

## 设备与工具

- **无障碍读不到控件树时，用「截图 / OCR」而不是猜坐标**。
  微信、日历授权弹窗、游戏、Flutter/Unity 这类自绘或对 a11y 隐藏的界面：
  `ui_dump` 只 1 个节点、class 空。此时应 `screenshot`（网格图上的数字就是真实屏幕坐标）
  或 `ui_ocr`（文字 + 像素包围盒），别凭缩放图估算。
- **`ui_action input` 是追加不是替换**：先 `keyevent 123` 再多次 `67` 清空，
  否则会得到「2000009」这类脏值。
- **JiShu 权限页「一键开启」后布局会变**：成功后该行按钮消失、列表上移约 267px，
  必须每次重新 `ui_dump` 取坐标，否则误点下一行。
- **系统权限弹窗遮挡时 `ui_status` 正常但 `ui_dump` 报未连通**：用 `screenshot` 坐标点掉即可。
- **不要自己 `pm install`**：会强制停止应用、终止用户正在跑的会话。
  装机一律由用户手动做，apk 留在 `/sdcard/Download`。
- **`/sdcard` 是 FUSE，构建产物写在那里很慢**。
  `app/build` 原来 415M 就在 /sdcard；1429 起用 `layout.buildDirectory` 重定向到
  `/root/build-cache/app`（容器内，可用 `JISHU_BUILD_DIR` env 覆盖）。
  参考 ACS 的 ADFA-4930 同款结论。

## 构建与出包

- **`build_jishu.sh` 必须 root 跑**：`run_build.sh` 要读 `/data/app/*/dev.jishu.agent*/lib/arm64`
  找 `libproot.so`，非 root 看不到会报「找不到 libproot」。
- **出包前先写 `docs/changelog-draft.md`**：`- ` 开头的行就是公告条目，
  gradle 出包后会把草稿删掉（避免同一条公告在下一个包重复弹）。忘了写 = 新包没有公告。
- **构建日志不能落 `/data/local/tmp`**：App uid 无写权限，重定向失败后脚本继续读旧产物、
  报「完成」——曾因此拿到几小时前的旧包还以为是新编译的（假成功）。日志落 `files/tmp`。
- **`versionCode` 唯一真源是 `version.properties`**，构建时取 max(已有值, 计算值)；
  取不到 git 也绝不回退成时间戳（会让后续包全部降级装不上）。
- **产物在容器内 `/root/build-cache/app/outputs/apk/`**，由 build.gradle 的 `doLast`
  拷到 `/sdcard/Download/JiShu-v{name}({code}).apk`。

## 模型与网络

- **直连 GitHub 的 TLS 握手失败（DNS 被代理接管成 fake-ip）**：
  走 `curl -x http://127.0.0.1:7890 --tlsv1.2 --tls-max 1.2`。
- **GitHub 上传 release 的 body 要用文件**：`--data-binary @rel.json`，
  路径内含中文/引号时直接命令行传会被 shell 转义搞坏。
- **容器内仓库顺序**：`/opt/maven-repo` → 阿里云镜像 → 官方兜底；
  打头不能写 `google()`，`dl.google.com` 在本机频繁解析失败。
  另 `org.gradle.jvmargs` 里强制 `-Djava.net.preferIPv4Stack=true`（proot 没有 IPv6 出口）。
- **容器内 `javap` 位置**：`/usr/lib/jvm/jdk-21.0.13+9/bin/javap`（不在 PATH）。
  查 Compose API 签名时直接拆 AAR 里的 classes.jar 比猜文档可靠。

## 工具与命令

- **toybox grep 不支持 `\|` 交替**：会静默返回空（不报错）。多分支一律 `grep -E`。
- **`grep` 小括号要转义**：`grep -c "(foo)"` 在 toybox 下报「parentheses not balanced」，
  用 `grep -cF "(foo)"`。
- **一段 JS/Kotlin 写完先想想「这里编译得过去吗」**：改完立刻 `:app:testDebugUnitTest`
  比事后找错快。

## 流程

- **不确定时先埋诊断日志拿证据，不要连猜**。
  玻璃那一轮如果第一次就加 `[glass]` 日志，能省掉五版。
- **功能验收以日志触发为准**：开关类功能要看到「开时触发、关时不触发」两侧证据。
- **改完代码：审查 → 单测 → 再谈出包**。用户要求「做了先不出包」时就停在单测绿。
