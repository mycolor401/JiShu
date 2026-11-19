package dev.jishu.agent.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.jishu.agent.core.ApprovalRequest
import dev.jishu.agent.core.AskBus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 审批与追问领域（AppState 拆分第 7 块）：3 个字段 + 1 个倒计时协程。
 *
 * 这块的搬家难度在于**倒计时 Job 有自己的生命周期**：
 * 收到审批请求时起、用户点按钮或超时时停。所以 Job 跟着字段一起搬进来，
 * 由 [startCountdown] / [stopCountdown] 成对管理，外部只能通过方法操作，
 * 避免出现「Job 在 A 处取消、字段在 B 处重置」的分裂。
 *
 * 超时后的动作（engine.resolveApproval + notice）留在 AppState：
 * 那是业务副作用，不属于状态机。
 */
class ApprovalState(private val scope: CoroutineScope) {

    /** 待审批的请求；非 null 时界面必须弹窗，否则 {@code engine} 会一直挂起 */
    var approval by mutableStateOf<ApprovalRequest?>(null)

    /** 模型中途提问（ask_user 工具）。非 null 时界面必须弹出提问框。 */
    var ask by mutableStateOf<AskBus.Ask?>(null)

    /** 追问框里的自定义回答 */
    var askCustom by mutableStateOf("")

    /** 审批倒计时（秒）。无人应答时归零自动拒绝，避免任务永久挂起。 */
    var approvalRemainSec by mutableStateOf(0)
        private set

    private var approvalTimer: Job? = null

    /**
     * 显示审批并开始倒计时。[onTimeout] 在倒计时归零且请求未被替换时回调，
     * 由调用方决定超时后怎么处理（当前实现是自动拒绝并提示）。
     */
    fun show(req: ApprovalRequest, timeoutSec: Int, onTimeout: (ApprovalRequest) -> Unit) {
        approvalTimer?.cancel()
        val token = req.token
        approval = req
        approvalRemainSec = timeoutSec
        approvalTimer = scope.launch {
            while (approvalRemainSec > 0) {
                delay(1000)
                // 请求已被换掉（用户答了、或被新请求顶替）：这个协程使命结束
                if (approval?.token != token) return@launch
                approvalRemainSec -= 1
            }
            if (approval?.token == token) {
                approval = null
                approvalTimer = null
                approvalRemainSec = 0
                onTimeout(req)
            }
        }
    }

    /** 关闭弹窗并停掉倒计时 */
    fun clear() {
        approvalTimer?.cancel()
        approvalTimer = null
        approval = null
        approvalRemainSec = 0
    }

    /** 取出当前审批并复位（回答审批时调用） */
    fun take(): ApprovalRequest? {
        val a = approval
        approval = null
        approvalRemainSec = 0
        approvalTimer?.cancel()
        approvalTimer = null
        return a
    }

    fun applyAsk(q: AskBus.Ask?) {
        ask = q
        if (q == null) askCustom = ""
    }
}
