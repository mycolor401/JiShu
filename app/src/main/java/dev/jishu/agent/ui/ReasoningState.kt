package dev.jishu.agent.ui

import dev.jishu.agent.core.ModelProfile
import dev.jishu.agent.core.Prefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * 推理翻译领域（AppState 拆分第二轮第 2 步，见拆分方案 S 段）。
 *
 * 逻辑原样自 AppState 搬入；本会话生效档案走 profileProvider lambda 延迟求值
 * （与 BalanceState 同款），AppState 留同名转发，调用点零改动。
 */
class ReasoningState(
    private val prefs: Prefs,
    private val scope: CoroutineScope,
    private val profileProvider: () -> ModelProfile,
) {
    /* ---------------- 思考内容的中文翻译 ---------------- */

    /** 原文 hash → 译文。译一次后缓存，重复展开不重复计费。 */
    val reasoningZh = androidx.compose.runtime.mutableStateMapOf<String, String>()

    /** 正在翻译中的原文 hash */
    val reasoningTranslating = androidx.compose.runtime.mutableStateMapOf<String, Boolean>()

    private fun zhKey(raw: String) = raw.hashCode().toString()

    fun reasoningZhOf(raw: String): String? = reasoningZh[zhKey(raw)]

    fun isTranslating(raw: String): Boolean = reasoningTranslating[zhKey(raw)] == true

    /**
     * 把一段英文思考译成中文。
     *
     * 只靠提示词不够：思考语言由模型自身决定，reasoning_content 不受
     * 「用中文回答」完全控制。所以给一个显式入口，用户想看时再翻——
     * 不自动翻，那会让每轮多一次计费请求。
     */
    fun translateReasoning(raw: String) {
        val key = zhKey(raw)
        if (raw.isBlank() || reasoningZh.containsKey(key) || reasoningTranslating[key] == true) return
        reasoningTranslating[key] = true
        scope.launch {
            val out = runCatching {
                val sb = StringBuilder()
                val client = dev.jishu.agent.llm.OpenAiClient(prefs)
                // 跟随本会话的模型：翻译是会话内的辅助请求，用别的厂商去翻自己的思考
                // 既可能没有对应端点，也可能因为人设差异翻得跑偏
                client.stream(
                    listOf(
                        dev.jishu.agent.core.ChatMessage(
                            dev.jishu.agent.core.Role.SYSTEM,
                            "你是翻译器。把用户给的这段模型思考内容译成简体中文，" +
                                "保留代码、命令、路径、标识符原样，只输出译文，不要任何解释。"
                        ),
                        dev.jishu.agent.core.ChatMessage(dev.jishu.agent.core.Role.USER, raw),
                    ),
                    emptyList(),
                    profileProvider(),
                    // 翻译是辅助调用：不切备用，免得思考原文静默发给备用厂商
                    allowFailover = false,
                ).collect { ev ->
                    if (ev is dev.jishu.agent.llm.StreamEvent.Delta) sb.append(ev.text)
                }
                sb.toString().trim()
            }.getOrElse { "翻译失败：${it.message ?: it.javaClass.simpleName}" }
            reasoningZh[key] = out
            reasoningTranslating.remove(key)
        }
    }
}
