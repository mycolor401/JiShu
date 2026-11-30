package dev.jishu.agent.core

import dev.jishu.agent.llm.OpenAiClient
import dev.jishu.agent.llm.StreamEvent
import kotlinx.coroutines.flow.collect
import org.json.JSONObject

/**
 * 第二层：按需专家精判。
 *
 * 第一层规则监督器（[Supervisor]）发现「疑似语义跑偏」信号（死磕 / 无进展）时，才调一次专家模型
 * 做精细判断，避免规则误伤——不是每次工具调用都调，只有规则命中且用户开了专家精判才调。
 *
 * 设计约束（对应「控制 token 成本与隐私面」）：
 *  - 喂给专家的是裁剪过的小上下文（任务目标 + 最近几轮执行摘要 + 跑偏信号），不是完整对话；
 *  - 专家不带工具，只回一个结构化 JSON 判定，不回灌长文本；
 *  - 专家调用失败或输出无法解析时返回 null，调用方按「无法判定」处理，绝不打断主流程。
 */
object ExpertJudge {

    /** 专家判定的三种结论。 */
    enum class Verdict { ON_TRACK, OFF_TRACK, STUCK }

    /** 结构化判定结果。reason/suggestion 已截断，避免注入过长把主模型上下文顶爆。 */
    data class Result(
        val verdict: Verdict,
        val reason: String,
        val suggestion: String,
    )

    /** 专家系统提示：要求只回 JSON，约束输出结构，杜绝闲聊和多余文字。 */
    private const val EXPERT_SYSTEM =
        "你是一个严谨的 AI 智能体行为审查专家。下面会给你一段「主 AI 智能体」的任务目标、" +
            "最近的执行记录，以及一条规则监督器触发的跑偏信号。请你判断主 AI 是否真的跑偏了。" +
            "只输出一个 JSON 对象，不要任何多余文字，格式：\n" +
            "{\"verdict\":\"on_track 或 off_track 或 stuck\",\"reason\":\"一句话说明\",\"suggestion\":\"一句话建议\"}\n" +
            "判定标准：on_track=仍在正轨（可能只是正常重试或探索）；" +
            "off_track=方向偏了，需要纠正；stuck=已卡死，继续也是浪费，应停下交用户。"

    /**
     * 调专家模型精判一次。
     *
     * @param client  复用引擎的 [OpenAiClient]（内部按档案 apiType 分流 openai/anthropic/responses）
     * @param profile 专家档案；传 null 用全局当前 activeProfile
     * @param goal    主 AI 的任务目标（系统提示已裁剪）
     * @param recent  最近几轮执行记录的纯文本摘要（已裁剪）
     * @param signal  规则监督器触发的跑偏信号描述
     * @return 结构化判定；调用失败或输出无法解析返回 null
     */
    suspend fun judge(
        client: OpenAiClient,
        profile: ModelProfile?,
        goal: String,
        recent: String,
        signal: String,
    ): Result? {
        val user = buildString {
            append("【任务目标】\n").append(goal.take(600)).append("\n\n")
            append("【最近执行记录】\n").append(recent.take(1500)).append("\n\n")
            append("【跑偏信号】\n").append(signal.take(300))
        }
        val messages = listOf(
            ChatMessage(Role.SYSTEM, EXPERT_SYSTEM),
            ChatMessage(Role.USER, user),
        )
        // 专家不需要工具，传空表；收集流式 Delta 拼出完整文本
        val sb = StringBuilder()
        var failed: String? = null
        client.stream(messages, emptyList(), profile).collect { ev ->
            when (ev) {
                is StreamEvent.Delta -> sb.append(ev.text)
                is StreamEvent.Failure -> failed = ev.message
                else -> {} // Usage / Finished / Retry / Reasoning 对判定无用，忽略
            }
        }
        if (failed != null) return null
        return parse(sb.toString())
    }

    /** 从专家输出里抠出 JSON 并解析；容错 ```json 包裹、前后杂字、字段缺失。 */
    private fun parse(raw: String): Result? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        // 去掉可能的 markdown 代码块包裹
        val json = text.removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        // 截取第一个 { 到最后一个 }，容忍专家多说了一句话
        val start = json.indexOf('{')
        val end = json.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        val obj = runCatching { JSONObject(json.substring(start, end + 1)) }.getOrNull() ?: return null
        val verdict = when (obj.optString("verdict").trim().lowercase()) {
            "off_track" -> Verdict.OFF_TRACK
            "stuck" -> Verdict.STUCK
            else -> Verdict.ON_TRACK
        }
        return Result(
            verdict = verdict,
            reason = obj.optString("reason").take(200),
            suggestion = obj.optString("suggestion").take(200),
        )
    }
}
