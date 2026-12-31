package dev.jishu.agent.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.jishu.agent.core.ModelProfile
import dev.jishu.agent.core.Prefs
import dev.jishu.agent.core.decodeSessionBinding
import dev.jishu.agent.core.encodeSessionBinding
import dev.jishu.agent.core.resolveSessionProfile
import dev.jishu.agent.store.SessionRepo
import dev.jishu.agent.store.SessionUsage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 模型档案/用量领域（AppState 拆分第二轮第 6 步，见拆分方案 G 段）。
 *
 * 字段与逻辑原样自 AppState 搬入；AppState 留同名转发，调用点零改动。
 * 跨域依赖走 lambda 延迟求值：session/shell 在 AppState 里声明于本段之后，
 * 构造时还不存在，故当前会话 id、配置变更信号、会话列表刷新都传 lambda，
 * 调用时才取（与 BalanceState 的 profileProvider 同款）。反过来 BalanceState
 * 的 profileProvider 改指本类的 effectiveProfile()，同样只在查余额时求值。
 * sessionModelId/sessionUsage 在此可写（AppState 转发层收紧为 private set，
 * 外部可见性与拆分前一致）；refreshSessionModel 在此为公开，AppState 以
 * private 转发保持原可见性。
 */
class ModelState(
    private val prefs: Prefs,
    private val scope: CoroutineScope,
    private val repo: SessionRepo,
    private val sessionIdProvider: () -> Long,
    private val bumpConfigVersion: () -> Unit,
    private val refreshSessions: () -> Unit,
) {
    /**
     * 只切**本会话**的模型，不动全局默认。
     *
     * 对话页顶栏 chip 走这条：用户在某个会话里换模型，本意是「这个会话换个脑子」，
     * 不是「以后所有会话都换成它」。旧实现顺手改了全局档案，导致切换一个会话
     * 会把所有跟随全局的会话一起换掉——每会话独立模型就名存实亡了。
     *
     * @param id    档案 id；传空串表示解绑，回到「跟随全局」
     * @param model 这个档案下要用的模型名；空 = 用档案自己的默认模型。
     *              编码成 `id|model` 存进绑定列（见 [encodeSessionBinding]），老数据纯 id 照常解析
     */
    fun switchSessionModel(id: String, model: String = "") {
        val target = if (id.isBlank()) "" else encodeSessionBinding(id, model)
        if (sessionIdProvider() > 0) runCatching { repo.setSessionModel(sessionIdProvider(), target) }
        sessionModelId = target
        if (id.isNotBlank()) prefs.touchRecentProfile(id)
        bumpConfigVersion()
        refreshSessions()
    }

    /**
     * 改全局默认档案：影响所有「跟随全局」的会话，以及之后新建的会话。
     *
     * 与 [switchSessionModel] 分开之后，两条语义各自的入口都直白：
     * 对话页 = 只改这个会话；设置页 / 弹窗里的「设为默认」= 改全局。
     */
    fun switchGlobalModel(id: String) {
        if (id.isBlank()) return
        prefs.selectProfile(id)
        prefs.touchRecentProfile(id)
        bumpConfigVersion()
    }

    /**
     * 档案被删后清理所有指向它的会话绑定，并把当前会话的内存态一起纠正。
     *
     * 只改库不纠正 [sessionModelId] 会留下更隐蔽的问题：库里的绑定已经清空，
     * 但当前会话的 chip 仍显示被删掉的模型名，直到重启或切会话才恢复——
     * 这期间用户看到的模型名和实际发请求用的模型不是同一个。
     *
     * @return 受影响的会话数
     */
    fun clearProfileBindings(profileId: String): Int {
        if (profileId.isBlank()) return 0
        // 绑定列现在可能是 `id|model`：LIKE 'id|%' 把带子模型的一并清掉
        val n = runCatching { repo.clearModelBinding(profileId) }.getOrDefault(0)
        if (decodeSessionBinding(sessionModelId).first == profileId) sessionModelId = ""
        bumpConfigVersion()
        refreshSessions()
        return n
    }

    /**
     * 当前会话绑定的模型档案 id（空表示未绑定，跟随全局）。
     *
     * 用状态字段缓存而不是每次读库：顶栏 chip 在每次重组时都要显示它，
     * 在 composable 里同步查 SQLite 会把 IO 带到渲染路径上。
     */
    var sessionModelId by mutableStateOf("")

    fun refreshSessionModel() {
        sessionModelId = runCatching { repo.sessionBindings(sessionIdProvider()).modelProfile }.getOrDefault("")
        refreshSessionUsage()
    }

    /**
     * 本会话累计用量（token / 请求数）。
     *
     * 与全局账本的分工：全局那份回答「今天总共花了多少」，这份回答「**这个**会话花了多少」。
     * 长任务烧几十万 token 时，全局数字分不清是哪个会话烧的，尤其团队子任务并行时更是如此。
     *
     * 缓存成状态字段而不是每次重组查库：副标题行在每次重组都要读它。
     */
    var sessionUsage by mutableStateOf(SessionUsage())

    /**
     * 重读本会话用量。
     *
     * 调用时机：切会话/新建会话/冷启动恢复，以及每轮模型请求结束后。
     * 查库是单行主键定位，代价可忽略；不必为此做防抖。
     */
    fun refreshSessionUsage() {
        val sid = sessionIdProvider()
        sessionUsage = runCatching {
            if (sid > 0) repo.sessionUsage(sid) else SessionUsage()
        }.getOrDefault(SessionUsage())
    }

    /**
     * 本会话的估算成本（元）；档案没填单价时返回 null。
     *
     * 返回 null 而不是 0.0：0 会被显示成「¥0.00」，用户会以为这一轮真的没花钱；
     * null 让界面直接不显示成本，语义才是「算不出来」。
     */
    fun sessionCost(): Double? {
        val prof = effectiveProfile()
        if (!prof.hasPricing) return null
        val u = sessionUsage
        if (u.isEmpty) return null
        return prof.estimateCost(u.promptTokens, u.completionTokens)
    }

    /**
     * 当前会话**实际生效**的模型档案：会话绑定优先，空或档案已失效则回落全局。
     *
     * 与 [dev.jishu.agent.agent.AgentEngine.profileFor] 严格同口径——两处若不一致，
     * 就会重现「界面按 A 判断能力、引擎实际用 B 发请求」这类鬼故事
     * （图片开关误报、思考档位提示反了、余额查的是另一家）。
     */
    fun effectiveProfile(): ModelProfile {
        return resolveSessionProfile(sessionModelId, prefs.profiles, prefs.activeProfile)
    }

    /**
     * 当前会话实际生效的**模型名**（输入框那枚 chip 用）。
     *
     * 只给模型名，不带档案名。原先是 `档案名 · 模型名`（如 `MiniMax · MiniMax-M4`），
     * 但模型名本身通常已经带着厂商信息，前面再挂一个档案名只是把同一件事说两遍，
     * 还把 chip 挤掉一半宽度——`MiniMax · MiniMax-…` 后面真正有用的部分被省略号吃掉了。
     * 「这个模型是哪家的」在点开的模型选择弹窗里一目了然（每行都有档案名与子模型清单），
     * 不必在输入框里重复。
     *
     * 绑定串可能是 `id` 或 `id|model`（见 [encodeSessionBinding]）：先解出档案 id 再查，
     * 绑了子模型时用子模型名，否则用档案的默认模型名；绑定失效则回落全局档案。
     *
     * 显示走 [dev.jishu.agent.core.ModelName.short]：去掉中转前缀、超长中间截断。
     * **发请求用的仍是 `prof.model` 原值**，这里只影响文案。
     */
    fun currentModelName(): String {
        val eff = effectiveProfile()
        // 订阅档案在输入框 chip 上明示走套餐额度（官方 UI 指南：Using ChatGPT plan）
        val suffix = if (eff.isChatGpt) " · ChatGPT套餐" else ""
        if (sessionModelId.isNotBlank()) {
            val (pid, m) = decodeSessionBinding(sessionModelId)
            prefs.profiles.firstOrNull { it.id == pid }?.let { prof ->
                // 绑了清单里的子模型就用它，否则用档案默认模型
                return dev.jishu.agent.core.ModelName.short(
                    if (m.isNotBlank() && m != prof.model) m else prof.model
                ) + suffix
            }
        }
        return dev.jishu.agent.core.ModelName.short(prefs.activeProfile.model) + suffix
    }

    /** 设置思考等级：off / low / medium / high */
    fun setThinkingLevel(level: String) {
        if (level == prefs.thinkingLevel) return
        prefs.thinkingLevel = level
        bumpConfigVersion()
    }

    /** 拉某个端点的模型清单（设置页用：地址与 key 可以是还没保存的输入） */
    suspend fun fetchModels(baseUrl: String, apiKey: String): Result<List<String>> =
        dev.jishu.agent.llm.OpenAiClient(prefs).fetchModels(baseUrl, apiKey)

    fun testConnection(onResult: (String) -> Unit) {
        scope.launch {
            val r = withContext(Dispatchers.IO) { dev.jishu.agent.llm.OpenAiClient(prefs).testConnection() }
            onResult(r)
        }
    }
}
