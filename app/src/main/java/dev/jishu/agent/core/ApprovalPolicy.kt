package dev.jishu.agent.core

/**
 * 审批判定的纯逻辑（不碰 Android、不碰状态，方便单测）。
 *
 * 判定顺序有意为之：先看风险等级，再看用户的全局自动批准档位，
 * 最后才查白名单 —— 这样「总是允许」只对同风险等级生效，
 * 不会因为一次 LOW 的放行连带放开同名工具的 HIGH 用法。
 */
object ApprovalPolicy {

    /** 审批白名单的 key：工具名 + 风险等级 */
    fun key(toolName: String, risk: Risk): String = "$toolName#${risk.name}"

    /**
     * 是否需要弹审批。
     * @param risk 本次调用的实际风险（effectiveRisk，可能被参数抬高）
     * @param autoApproveLevel 0=全部审批（除只读） 1=自动放行中风险；高风险恒需确认
     * @param alwaysAllow 永久白名单（跨会话）
     * @param sessionAllowed 本次会话内放行（切会话清空）
     */
    fun needApproval(
        toolName: String,
        risk: Risk,
        autoApproveLevel: Int,
        alwaysAllow: Set<String>,
        sessionAllowed: Map<String, Boolean>,
    ): Boolean {
        // 只读工具永不打扰用户
        if (risk == Risk.LOW) return false
        // 中风险可以按档位放行
        if (risk == Risk.MEDIUM && autoApproveLevel >= 1) return false
        // HIGH 永不因档位自动放行：root 执行、删除文件、改系统设置这类操作
        // 即使把档位拉到最高，也必须每次人工点一次「允许」，只有用户显式
        // 「总是允许」写进白名单才豁免。这是旧实现的漏洞所在 —— 档位 2 曾
        // 连 HIGH 一起静默放行，等于把 root 命令交给了模型自决。
        val k = key(toolName, risk)
        if (alwaysAllow.contains(k)) return false
        if (sessionAllowed[k] == true) return false
        return true
    }
}
