package dev.jishu.agent.core

/**
 * 备用档案故障转移的纯判定逻辑（可单测，不碰网络/JSON）。
 *
 * 规则收窄到「还没吐出任何内容、且失败属于端点不可用」：
 * - 建连失败（DNS/连接拒绝/超时等 IOException 重试耗尽）、429 限流、5xx 服务端错误 → 切备用；
 * - 400/401/403 是配置或请求本身的问题，换档案大概率同样失败，还会掩盖真因 → 不切；
 * - 已经吐出正文/思考后再失败 → 不切（Usage 计数不阻断，见 OpenAiClient）。
 *   切过去重发会让上层收到两份内容、
 *   工具调用可能重复执行，代价比报错大得多；中途断流走既有 StreamBroken 恢复。
 *
 * 只切一层：备用档案自己的备用不再跟随。链式转移的终点和费用都不可预测，
 * 一层足够覆盖「主端点挂了」这个真实场景；防环也因此天然成立。
 */
object Failover {

    /** 这次失败值不值得切备用档案。 */
    fun eligible(httpCode: Int, connectFailure: Boolean, emittedContent: Boolean): Boolean =
        !emittedContent && (connectFailure || httpCode == 429 || httpCode in 500..599)

    /**
     * 解析 [prof] 的备用档案：没填、指向自己、指向已删除的档案都返回 null（不转移）。
     * 悬空 id 静默失效而不是报错——删档案时 Prefs.deleteProfile 已顺手清引用，
     * 这里再兜一层导入备份等绕过删除路径的情况。
     */
    fun resolve(profiles: List<ModelProfile>, prof: ModelProfile): ModelProfile? {
        val id = prof.fallbackProfileId
        if (id.isBlank() || id == prof.id) return null
        return profiles.firstOrNull { it.id == id }
    }
}
