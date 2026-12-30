package dev.jishu.agent.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import android.net.Uri
import dev.jishu.agent.core.Attachment

/**
 * 输入区领域（AppState 拆分第 5 块）：6 个字段，描述「用户正在准备发什么」。
 *
 * 为什么这些字段本来就在 AppState：它们必须活过页面销毁——
 * 切 tab、回桌面被 ROM 回收后重进，选好的图片和打了一半的字不能丢。
 * 提到 AppState 是对的，但现在再往下提一层，让输入区变化不再牵连
 * messages / notice / turn 等其它状态的重组失效范围。
 *
 * 分享（shareText / shareUris / shareTicket）放在这里而不是另起 ShareState：
 * 分享的唯一去向就是输入框，拆开反而要跨两个对象维护「先写内容再递增信号」的顺序。
 */
class ComposerState {

    /** 对话页输入框文字 */
    var chatInput by mutableStateOf("")

    /**
     * 待引用的摘录（长按浮条点「引用」填入）。
     *
     * 放在这里而不是页面本地 remember：切 tab、被 ROM 回收后重进都不该丢——
     * 用户引用一段长文本再打几个字，中间切走了还要重新选一遍，很烦。
     * 发送时由 ChatScreen 拼到消息正文前面并清空。
     */
    var quote by mutableStateOf<Quote?>(null)

    /** 待发附件（图片/文件） */
    var pendingAtts by mutableStateOf<List<Attachment>>(emptyList())

    /**
     * 发送模式（忙时的语义）：插话 / 排队 / 中断并发送。
     *
     * 存在这里而不是页面本地 remember：切 tab、被回收重进都该记得用户选过的模式。
     * 长按发送键可切换（借鉴 dsh-Go 的三态区分）。
     */
    var sendMode by mutableStateOf(dev.jishu.agent.core.SendMode.INTERJECT)

    /**
     * 外部投递的草稿：设置页「用这段话开新对话」这类入口写它，
     * 对话页 LaunchedEffect 读走后清空。
     *
     * 用一次性事件而不是直接写 chatInput：直接写会被用户当前打了一半的内容互相覆盖，
     * 而「投递草稿」在语义上应该是覆盖式的、并且要能被明确消费掉。
     */
    var draftRequest by mutableStateOf("")

    /** 分享进来的文字（只放输入框，绝不自动发送） */
    var shareText by mutableStateOf("")
        private set

    /** 分享进来的文件 */
    var shareUris by mutableStateOf<List<Uri>>(emptyList())
        private set

    /** 一次性信号：递增让对话页知道有新分享，避免重组时重复消费 */
    var shareTicket by mutableStateOf(0)
        private set

    /** 接收一次分享：写入内容并递增信号 */
    fun acceptShare(text: String, uris: List<Uri>) {
        shareText = text
        shareUris = uris
        shareTicket += 1
    }

    /** 对话页消费完分享后调用，避免再次触发 */
    fun consumeShare() {
        shareText = ""
        shareUris = emptyList()
    }

    /** 发送后清空输入区 */
    fun clearAfterSend() {
        chatInput = ""
        pendingAtts = emptyList()
    }
}
