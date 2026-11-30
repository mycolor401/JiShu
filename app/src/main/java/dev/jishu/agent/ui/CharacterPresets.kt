package dev.jishu.agent.ui

/**
 * 内置预设与专家库的合并关系（迁移表）。
 *
 * 早期版本在代码里硬写了 6 个专业角色（工程研发/UI设计/产品/测试/安全/项目管理），
 * 后来 assets/experts/ 里有了 23 个正文更完整的专家预设，两边内容重复：
 * 同一个专业在角色库里出现两次，人设、技能声明还不一致，用户不知道该用哪个。
 *
 * 现在正文只保留一处 —— assets/experts 下的 md。这里只留旧 id 到新专家 id 的映射，
 * 用于把老用户库里的重复条目迁走（把启用/委派开关搬过去再删旧条目），
 * 不再保存任何角色正文。
 *
 * 没有对应专家的旧预设（如「软件安全」）不出现在映射里 —— 删掉它等于凭空减少能力，
 * 保留原样由用户自己决定。
 */
val LEGACY_PRESET_ALIASES: Map<String, String> = mapOf(
    "preset_engineering" to "expert_jishu-android-dev",
    "preset_design" to "expert_ui-designer",
    "preset_product" to "expert_product-manager",
    "preset_testing" to "expert_code-reviewer",
    "preset_pm" to "expert_dev-team",
    // 安卓专家改名：旧文件名带着「AiMini」这个前身项目的印记，正文里描述的
    // 技术栈（Hilt/Room/KSP/多 flavor）也与本项目实际代码全不符。
    // 换成 jishu-android-dev 后，老用户库里的 expert_aimini-android-dev 条目
    // 靠这条映射把启用/委派开关搬走再删除，否则角色库里会同时出现两张「安卓专家」。
    "expert_aimini-android-dev" to "expert_jishu-android-dev",
)

/** 旧预设 id 集合（含没有对应专家的那些），用于统计「库里还剩几条旧预设」。 */
val LEGACY_PRESET_IDS: Set<String> = LEGACY_PRESET_ALIASES.keys + setOf("preset_security")
