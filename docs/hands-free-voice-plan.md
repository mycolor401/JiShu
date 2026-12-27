# 机枢「免提语音操控」可行性与工作量评估

> 目标：说话指挥机枢做事（看屏幕、点按、打字、跑命令），跑完念给你听，接着说下一句。
> 对标：OpenAI Skydive（macOS）／开源平替 openSkydive、spacejump（Android）。

## 1. 结论先行

| 问题 | 结论 |
|---|---|
| 能不能做 | **能**，而且大部分积木机枢已有（离线 ASR、TTS、无障碍、插话通道、前台服务） |
| 能不能做到 Skydive 那样 | **不能全等**。Skydive 是 45fps 屏幕流 + WebRTC 实时模型，亚秒级、可中途打断纠正；机枢是「轮次制 Agent」，每轮 3~15 秒 |
| 能做到什么 | **半免提对话式操控**：说一句 → 自动发送 → 跑完朗读结果 → 自动回到聆听；跑的过程中还能说话插话/喊停 |
| 缺什么 | 5 处「胶水」：①端点自动收句 ②识别完自动发送 ③跑完播报后自动再听 ④打断词 ⑤免提状态与入口 |
| 估算改动 | 约 **550 行新增/改动**，8~9 个文件，纯逻辑有单测；3 个开发块，预计 **编译 3~5 次**，半天量级 |

## 2. 现状盘点（代码位置已核）

### 2.1 已有的

| 能力 | 位置 | 关键细节 |
|---|---|---|
| 离线中文 ASR（Vosk 小模型 0.22） | `ui/voice/OfflineAsr.kt` (217 行) | 模型随包 65MB（assets/vosk-model-cn），首次解压到 filesDir；`OfflineSession.run(shouldStop, isCancelled, onPartial)`，16kHz AudioRecord |
| 端点配置 | `assets/vosk-model-cn/conf/model.conf` | 已有 endpoint 规则（0.5s / 1.0s / 2.0s 三档静音），但代码里**没有利用它自动收句**——现在是等用户点「完成」 |
| 语音控制器 | `ui/voice/VoiceInput.kt` (571 行) | `VoiceController`：IDLE/PREPARING/LISTENING/TRANSCRIBING/DONE/ERROR；引擎 auto/offline/system/api；`onResult(text)` 回调 |
| 语音状态机（纯逻辑） | `core/VoiceState.kt` (93 行) | 已有单测 `VoiceStateTest.kt`，可扩 |
| 识别结果去向 | `ui/ChatScreen.kt:221` | `rememberVoiceInput(state) { text -> 只追加进输入框，不发送 }` |
| TTS 朗读 | `core/Tts.kt` (188 行) | `speak(text, onDone)`，分段、可 stop，**有 onDone 回调**（回环的关键） |
| 自动朗读开关 | `core/Prefs.kt:551` `voiceAutoSpeak`；`ui/AppState.kt:4176` | 整轮结束且 ok 时朗读最终回复 |
| Agent 主流程 | `ui/AppState.kt` `send()` :3549、`launchTurn()` :4043、`stop()` :3965 | 有 `turn.busy`、`job`、二次确认弹窗 `showStopConfirm` |
| 插话通道 | `core/PendingInjectBus.kt`；`AppState.kt:2215` | 按会话队列，引擎在**轮次边界** poll，天然适合「跑的时候还能说话」 |
| 界面操作工具 | `tools/UiTools.kt`、`UiOcrTool.kt` | ui_dump / ui_action / ui_find / ui_ocr / screenshot（已实机验证可用） |
| 前台服务 | `runtime/RunnerService.kt` | `foregroundServiceType="specialUse"` + wakelock + 通知 + CapsuleBus 进度推送 |
| 通知/朗读/无障碍 | manifest 已声明 RECORD_AUDIO、FOREGROUND_SERVICE、POST_NOTIFICATIONS | 权限齐全（缺 1 条见 2.2） |

### 2.2 缺的（要写的全部）

1. **端点自动收句**：`OfflineSession.run` 里 `recognizer.acceptWaveForm()` 返回 true 就是一句说完，现在只把文本攒起来、不结束会话。需要：静音/端点判定 + 自动收句。
2. **自动发送**：`onResult` 只填输入框 → 免提模式要直接 `state.send(text)`；忙时改走 `PendingInjectBus.push(sid, text)`（已有）。
3. **回环**：`tts.speak(...)` 的 `onDone` 在 `AppState.kt:4176` 只用于清 `speakingText` → 免提模式要在播报结束后自动重新开录。
4. **打断词 / 停**：「停、停下、取消、别做了」直接调 `state.stop()`；现有 `stop()` 不受确认弹窗影响（弹窗只在 UI 层）。
5. **免提入口与状态**：设置开关（`Prefs` 新增 `voiceHandsFree` / 静音阈值 / 免提唤醒词）；`VoiceBar` 增加「免提聆听中 / 播报中 / 等你插话」状态；输入区加免提开关按钮。
6. **前台服务麦克风类型**（可选，v2）：Android 14+ 后台持续录音需要 `FOREGROUND_SERVICE_MICROPHONE` 权限 + `foregroundServiceType="microphone"`，当前 manifest 没有。**v1 不做**：免提仅在对话页前台时生效，息屏/切后台自动停。

## 3. 架构：免提模式状态机

```
        ┌───────────── 免提开 ─────────────┐
        ▼                                 │
   LISTENING ──静音收句──▶ DISPATCH ──▶ RUNNING ──一轮结束──▶ SPEAKING ──TTS onDone──┐
        │                    │                │                                       │
        │                    │                └─(识别到「停/取消」)──▶ state.stop()      │
        │                    │                └─(其他话)──▶ PendingInjectBus.push ─────┤
        └──(无有效文本，丢弃)─┘                                                        │
        ◀─────────────────────────────────────────────────────────────────────────────┘
```

关键设计取舍：

- **半双工，不做全双工**。播报期间不录音（等 `onDone` 再开）。全双工（边播报边听）需要声学回声消除 `AcousticEchoCanceler`，OPPO/Android 上支持不稳定，且 manifest 缺 `MODIFY_AUDIO_SETTINGS`；硬上容易出现「它把自己念的话当指令发给模型」。
- **收句判定的两层**：优先用 Vosk 端点（`acceptWaveForm` 返回 true）+ 一段 700~1000ms 静音确认；退化时用 PCM 能量 RMS 阈值（纯函数，可单测）。做成可调参数（`Prefs`），避免写死。
- **误识别保护**：识别文本 < 2 字或全空白 → 丢弃不发送；状态条先显示识别结果 600ms 再发（用户能看见它听成了什么，喊「停」也能抢在前面）。
- **不自动发长句**：> 60 字的识别结果视为「不是在指挥」还是照发？——倾向照发（用户确实可能说长指令），但显示在状态条上。
- **打断词不走确认弹窗**：语音说「停」就是明确意图，直接 `state.stop()`，省掉 `showStopConfirm` 那一次点击。

## 4. 改动清单（按文件）

| 文件 | 改动 | 估算 |
|---|---|---|
| `core/VoiceState.kt` | 新增 `VoicePhase.HANDS_FREE_WAIT / SPEAKING`；新增事件 `Endpoint`、`Utterance(text)`；或单开 `HandsFreeMachine`（推荐，别把现有状态机搅浑） | +70 行 |
| `core/HandsFreeLogic.kt`（新） | 纯逻辑：静音检测（RMS/端点计数）、打断词匹配、最短字数过滤、状态流转 | +90 行 |
| `app/src/test/.../HandsFreeLogicTest.kt`（新） | 覆盖：静音阈值、打断词、过短丢弃、状态流转 | +120 行 |
| `ui/voice/OfflineAsr.kt` | `run()` 增加 `autoEndpoint` 参数：`acceptWaveForm` true 后计静音，超时即返回；`onPartial` 不变 | +30 行 / 改 10 行 |
| `ui/voice/VoiceInput.kt` | 免提开关 `startHandsFree()` / `stopHandsFree()`；收句后回调 `onResult` 不再写输入框而是走 `onUtterance`；打断词分支 | +120 行 |
| `ui/ChatScreen.kt` | 接线：`onUtterance` → `state.send` / `PendingInjectBus`；免提开关按钮；VoiceBar 新状态文案 | +35 行 |
| `ui/AppState.kt` | `launchTurn` 结束处（:4176 旁）在免提模式下走「播报 → onDone → 回听」；暴露 `handsFreeReply` 回调或状态位 | +35 行 |
| `core/Prefs.kt` | `voiceHandsFree`（默认关）、`voiceHandsFreeSilenceMs`（默认 800）、`voiceHandsFreeWords`（默认「停,停下,取消,别做了」） | +18 行 |
| `ui/SettingsScreen.kt` | 语音分区加 3 行设置 | +40 行 |
| 合计 | 9 个文件 | **≈ 560 行（含 120 行单测）** |

**构建次数**：纯逻辑单测阶段 1 次（不触发包）；UI 接线 1~2 次；实机调参 1~2 次。每次 `compileDebugKotlin` 约 1 分钟、`testDebugUnitTest` 约 1 分钟。

**分块建议**：
- **块 1（核心逻辑 + 单测，可独立验收）**：`HandsFreeLogic` + 端点收句改造 + 单测。这一块纯函数，不碰 UI，跑完单测即可确认正确性。
- **块 2（接线 + 状态条 + 入口）**：VoiceController / ChatScreen / AppState / Prefs / Settings。
- **块 3（实机调参）**：静音阈值、识别准确率、播报后回听时机、打断词命中率。

## 5. 风险与限制（提前说清）

| 风险 | 影响 | 应对 |
|---|---|---|
| **离线小模型准确率** | vosk-small-cn 0.22 对口语、长句、专有名词错误率不低；识别错→自动发出去就是错操作 | 状态条 600ms 预显示 + 最短 2 字 + 打断词；追求准确率可切 API 转写（更准但慢 3~8s、要联网花钱） |
| **回声自听** | 播报时麦克风会听到自己 → 把自己的话当指令 | 半双工（onDone 才回听）；不做 barge-in |
| **不是实时流** | Skydive 是亚秒级持续看屏+听，机枢是轮次制，每轮 3~15 秒 | 产品定位就说清是「免提对话式」，不要承诺「实时」 |
| **屏幕理解靠按需拉** | 机枢用 ui_dump/截图，不是连续视频流；「屏幕上这个按钮是啥」要多一轮工具往返 | 已有 ui_dump/ui_ocr 可接受；连续流不做 |
| **后台/息屏** | Android 14+ 持续录音要 microphone FGS 类型，v1 不做 | 免提仅前台对话页生效，切后台自动停并提示 |
| **误触/噪音** | 环境噪音被当指令 | 最短字数 + 静音阈值可调 + 状态条可见 + 一键关 |
| **静音阈值调不好** | 太短：一句话没说完就收句；太长：每次都要干等 | 做成设置项，实机调参（块 3） |

## 6. 验收标准（建议）

1. 打开免提开关，说「打开微信」→ 状态条显示识别文本 → 自动发送 → 无障碍完成打开 → TTS 播报结果 → 自动回到聆听（无需再点麦克风）。
2. 机枢在跑的过程中说「停」→ 立刻停止（无确认弹窗），状态条回到聆听。
3. 机枢在跑的过程中说一句别的 → 走插话通道，下一轮次边界生效。
4. 播报期间不产生任何识别（无自听）。
5. 关掉免提开关后，原有「点麦克风→说→填输入框」流程一像素不变。
6. `HandsFreeLogicTest` 全绿；不新增任何第三方依赖。

## 7. 如果还要更接近 Skydive

那就要上「实时流式」：手机端持续采集屏幕（MediaProjection 或高频 screenshot）+ 音频 → 推给实时多模态模型（WebRTC / WebSocket）→ 模型直接回指令。这条路要：
- 一个新原生/推流模块（或外部 CLI，如 skyphone 那样 Rust 单二进制）
- 一个实时多模态端点（OpenAI Realtime / Gemini Live 等），机枢现有的是「请求-响应」式端点，不兼容
- 隐私面：屏幕内容+音频全程上传

工作量不是 560 行量级，是另一个项目（≥ 2000 行 + 外部服务依赖），且本机不一定稳。建议先做上面的半免提版，跑顺了再评估。
