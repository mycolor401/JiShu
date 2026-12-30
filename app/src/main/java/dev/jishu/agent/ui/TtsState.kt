package dev.jishu.agent.ui

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * TTS 朗读领域（AppState 拆分第二轮第 2 步，见拆分方案 L 段）。
 *
 * 逻辑原样自 AppState 搬入；朗读不可用时的提示走 onNotice 回调注入
 * （原先直写 shell.notice），AppState 留同名转发，调用点零改动。
 */
class TtsState(ctx: Context, private val onNotice: (String) -> Unit) {
    /** 系统 TTS（朗读）。初始化失败静默降级，speak 返回 false。 */
    private val tts = dev.jishu.agent.core.Tts(ctx)

    /** 正在朗读的文本（空串 = 没在读）。消息图标条据此切换喇叭/停止图标。 */
    // setter 不收紧：AppState 转发层与回合逻辑需要回写（原 private set 只挡外部文件，
    // 搬出后 AppState 成了外部；外部调用点仍只读，靠约定不写）
    var speakingText by mutableStateOf("")

    /** 点消息喇叭：同一段再点停止；换一段先停旧的（Tts 内部 QUEUE_FLUSH 也会停）。 */
    fun toggleSpeak(text: String) {
        val plain = text.trim()
        if (plain.isEmpty()) return
        if (speakingText == plain) {
            stopSpeaking()
            return
        }
        stopSpeaking()
        val started = tts.speak(plain) {
            if (speakingText == plain) speakingText = ""
        }
        if (started) {
            speakingText = plain
        } else {
            onNotice("朗读不可用：系统语音引擎未初始化或没有中文语音包")
        }
    }

    /** 自动朗读直达引擎（回合结束时用，不走 toggle 语义）。 */
    fun speak(text: String, onDone: () -> Unit): Boolean = tts.speak(text, onDone)

    fun shutdown() = tts.shutdown()

    fun stopSpeaking() {
        tts.stop()
        if (speakingText.isNotEmpty()) speakingText = ""
    }
}
