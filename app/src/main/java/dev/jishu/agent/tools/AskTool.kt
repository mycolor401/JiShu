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
        """向用户提问并等回答（任务暂停，直到用户选择或输入）。两种用法：
① 缺信息：给 options 让用户点选，如发给谁、选哪个文件、哪个账号；
② 需求模糊时出方案：用户这句话有多种合理解读、做法差别大、做完不好改时，先给 2~4 个互斥方案让用户选，不要把猜的那条直接做下去。

选项写成 `标题｜一句话说明`（说明讲清做成什么样 + 代价），例：
["只修不推｜改完跑单测，包留在本地等你确认", "修完就推｜顺带推送 GitHub release", "先看方案｜我只列改动点，不动代码"]
在 prompt 里说明你推荐哪个及理由。用户选完直接干，别再问「确定吗」。

能从上下文推断的别问；有明确惯例的别问；选项没实质差别的别问。""",
        objectSchema(
            mapOf(
                "prompt" to prop("string", "要问用户的问题，尽量具体；出方案时写上你推荐哪个"),
                "options" to JSONObject().apply {
                    put("type", "array")
                    put("description", "可选项列表。写成 `标题｜一句话说明`（说明可省），如 [\"支付宝｜余额充足\",\"微信\",\"现金\"]；为空则只让用户输入")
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
            // 带上是哪个会话在问：提问卡片画在对话流里，靠它决定该在哪个会话显示
            sessionId = rt.sessionId,
        )
        return "用户回答：$answer"
    }
}
