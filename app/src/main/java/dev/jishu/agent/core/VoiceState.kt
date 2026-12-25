package dev.jishu.agent.core

/**
 * 语音输入状态机（纯逻辑，可 JVM 单测）。
 *
 * 把「引擎选择」和「录音/转写流转」从 Compose 里剥出来：
 * UI 只负责申请权限、起 MediaRecorder / RecognizerIntent，并把结果作为事件喂进来。
 */
enum class VoicePhase { IDLE, LISTENING, TRANSCRIBING, DONE, ERROR }

enum class VoiceEngine { SYSTEM, API, NONE }

data class VoiceState(
    val phase: VoicePhase = VoicePhase.IDLE,
    val engine: VoiceEngine = VoiceEngine.NONE,
    val text: String = "",
    val error: String = "",
)

sealed class VoiceEvent {
    data class Start(val engine: VoiceEngine) : VoiceEvent()
    object PermissionDenied : VoiceEvent()
    object StopRecording : VoiceEvent()
    data class Success(val text: String) : VoiceEvent()
    data class Failure(val error: String) : VoiceEvent()
    object Cancel : VoiceEvent()
    object Reset : VoiceEvent()
}

object VoiceMachine {
    const val MSG_PERMISSION_DENIED = "需要麦克风权限才能语音输入：请到「设置 → 权限」开启「麦克风」"
    const val MSG_NO_ENGINE = "没有可用的语音识别：请到「设置 → 语音」配置 API 转写（或安装一个系统语音识别引擎）"

    /**
     * 按偏好与可用性选引擎。
     * auto：配了 ASR 档案（有 baseUrl + Key）走 API；否则系统识别可用走系统；都不可用返回 NONE。
     */
    fun chooseEngine(pref: String, hasAsrProfile: Boolean, systemAvailable: Boolean): VoiceEngine =
        when (pref) {
            "api" -> if (hasAsrProfile) VoiceEngine.API else VoiceEngine.NONE
            "system" -> if (systemAvailable) VoiceEngine.SYSTEM else VoiceEngine.NONE
            else -> when {
                hasAsrProfile -> VoiceEngine.API
                systemAvailable -> VoiceEngine.SYSTEM
                else -> VoiceEngine.NONE
            }
        }

    fun next(state: VoiceState, event: VoiceEvent): VoiceState = when (event) {
        is VoiceEvent.Start -> {
            if (event.engine == VoiceEngine.NONE) {
                VoiceState(phase = VoicePhase.ERROR, engine = VoiceEngine.NONE, error = MSG_NO_ENGINE)
            } else {
                VoiceState(phase = VoicePhase.LISTENING, engine = event.engine)
            }
        }
        VoiceEvent.PermissionDenied ->
            VoiceState(phase = VoicePhase.ERROR, engine = VoiceEngine.NONE, error = MSG_PERMISSION_DENIED)
        VoiceEvent.StopRecording ->
            if (state.phase == VoicePhase.LISTENING) state.copy(phase = VoicePhase.TRANSCRIBING) else state
        is VoiceEvent.Success ->
            if (state.phase == VoicePhase.TRANSCRIBING || state.phase == VoicePhase.LISTENING) {
                VoiceState(phase = VoicePhase.DONE, engine = state.engine, text = event.text.trim())
            } else state
        is VoiceEvent.Failure ->
            if (state.phase == VoicePhase.IDLE) state
            else VoiceState(phase = VoicePhase.ERROR, engine = state.engine, error = event.error)
        VoiceEvent.Cancel -> VoiceState()
        VoiceEvent.Reset -> VoiceState()
    }
}
