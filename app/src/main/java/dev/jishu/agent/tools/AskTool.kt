package dev.jishu.agent.tools

import dev.jishu.agent.core.AskBus
import dev.jishu.agent.core.Risk
import dev.jishu.agent.core.ToolRuntime
import dev.jishu.agent.core.ToolSpec
import org.json.JSONObject

/**
 * 让模型在任务中途向用户提问。
 *
 * 适用场景：信息不全（发给谁 / 哪个账号 / 选哪个文件）、有歧义、需要用户在多个方案里选、
 * 执行前需要确认关键参数。比「猜一个再做错」和「整段任务做完再返工」都省事得多。
 */
class AskUserTool : Tool {
    override val spec = ToolSpec(
        "ask_user",
        """向用户提问并等回答（任务暂停，直到用户选择或输入）。
用于：缺关键信息无法继续、多种做法影响大、有风险动作前确认参数。
能从上下文推断的别问；一次最多 3 个。prompt 要具体，给 options 让用户点选。""",
        objectSchema(
            mapOf(
                "prompt" to prop("string", "要问用户的问题，尽量具体"),
                "options" to JSONObject().apply {
                    put("type", "array")
                    put("description", "可选项列表，如 [\"支付宝\",\"微信\",\"现金\"]；为空则只让用户输入")
                    put("items", JSONObject().put("type", "string"))
                },
                "allow_custom" to prop("boolean", "是否允许用户自己输入，默认 true"),
                "timeout_sec" to prop("integer", "等待回答的最长秒数，默认 300"),
            ),
            listOf("prompt"),
        ),
        Risk.LOW,
    )

    override suspend fun run(args: JSONObject, rt: ToolRuntime): String {
        val prompt = args.optString("prompt").trim()
        if (prompt.isEmpty()) throw ToolError("prompt 不能为空")
        val options = ArrayList<String>()
        args.optJSONArray("options")?.let { arr ->
            for (i in 0 until arr.length()) {
                val s = arr.optString(i).trim()
                if (s.isNotEmpty()) options.add(s)
            }
        }
        val answer = AskBus.ask(
            prompt = prompt,
            options = options,
            allowCustom = args.optBoolean("allow_custom", true),
            timeoutSec = args.optInt("timeout_sec", 300),
        )
        return "用户回答：$answer"
    }
}
