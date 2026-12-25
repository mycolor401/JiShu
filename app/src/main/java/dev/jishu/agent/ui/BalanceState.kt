package dev.jishu.agent.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.jishu.agent.core.Prefs
import dev.jishu.agent.llm.BalanceClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * 账户余额领域（AppState 拆分第 1 步）。
 *
 * 为什么先搬它：4 个字段、1 个方法、零跨领域依赖（只依赖 Prefs 和 BalanceClient），
 * 是 86 个状态字段里边界最干净的一块。先拿它验证「接口委托 + 零调用点改动」这套模式，
 * 后面搬 TurnState / EnvState 就是同一套动作重复。
 *
 * 调用点之所以不用改：AppState 用 `by balanceState` 委托了 [BalanceFields]，
 * 所以 `state.balance` / `state.refreshBalance()` 这些写法原样有效，编译器自动转发到这里。
 */
interface BalanceFields {
    var balance: BalanceClient.Balance?
    var balanceLoading: Boolean
    var balanceError: String
    /** 上次成功查询的时间戳。委托要求 setter 可见性不低于接口，故不在此收紧。 */
    var balanceAt: Long
    fun balanceSupported(): Boolean
    fun refreshBalance(force: Boolean = false)
}

class BalanceState(
    private val prefs: Prefs,
    private val scope: CoroutineScope,
    private val now: () -> Long = { System.currentTimeMillis() },
    /**
     * 余额该查哪个档案。默认取全局，AppState 传入「本会话实际生效的档案」。
     *
     * 为什么不用 prefs.activeProfile：会话绑了别家模型（比如全局 DeepSeek、会话里换成
     * 某家 Anthropic 兼容端点）时，余额会去查错厂商——要么查不到，要么更糟：
     * 显示的是另一家的余额，用户拿它当本会话的花费看。
     */
    private val profileProvider: () -> dev.jishu.agent.core.ModelProfile = { prefs.activeProfile },
) : BalanceFields {

    override var balance by mutableStateOf<BalanceClient.Balance?>(null)
    override var balanceLoading by mutableStateOf(false)
    override var balanceError by mutableStateOf("")

    /** 上次成功查询的时间戳；30 秒节流用。 */
    override var balanceAt by mutableStateOf(0L)

    override fun balanceSupported(): Boolean = BalanceClient.supports(profileProvider().baseUrl)

    /**
     * 刷新余额。默认 30 秒内不重复请求，避免进页面就刷、每轮对话又刷把接口打爆。
     * 失败不清空已有数值，只把原因放到 balanceError 里让界面提示。
     */
    override fun refreshBalance(force: Boolean) {
        val prof = profileProvider()
        if (!BalanceClient.supports(prof.baseUrl)) {
            balance = null
            balanceError = ""
            return
        }
        if (prof.apiKey.isBlank()) {
            balance = null
            balanceError = "未填写 API Key"
            return
        }
        if (balanceLoading) return
        if (!force && balance != null && now() - balanceAt < 30_000L) return
        balanceLoading = true
        balanceError = ""
        scope.launch {
            val r = BalanceClient.fetch(prof.baseUrl, prof.apiKey)
            r.onSuccess {
                balance = it
                balanceAt = now()
                balanceError = ""
            }.onFailure {
                balanceError = it.message?.take(80) ?: "查询失败"
            }
            balanceLoading = false
        }
    }
}
