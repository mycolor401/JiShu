package dev.jishu.agent.core

/**
 * 「这个会话到底该用哪个模型」的唯一判定口径。
 *
 * 为什么必须只有一份：这条规则有两个调用方——引擎发请求（[dev.jishu.agent.agent.AgentEngine.profileFor]）
 * 与界面判断能力（[dev.jishu.agent.ui.AppState.effectiveProfile]）。两边各写一遍时看着一模一样，
 * 但它们是两次独立的实现，改一处忘一处就会长出鬼故事：
 *  - 界面按 A 档案判断「不支持图片」，引擎实际用支持图片的 B 发请求 → 用户白白放弃附图
 *  - 思考档位的协议提示按全局档案算 → 会话绑 anthropic 时提示反了
 *  - 余额去查全局那家厂商 → 显示的是另一家的余额，用户拿它当本会话花费看
 *
 * 抽成纯函数后，两边调的是同一行代码，且不依赖 Android 框架与 Prefs，
 * 可以在 JVM 单测里把「空 / 命中 / 悬空」三种情形钉死。
 */

/**
 * 会话绑定串里档案 id 与模型名的分隔符。
 *
 * 选「|」是因为档案 id 是 `m_` + hex、模型名是 `[a-zA-Z0-9._:-]`，两边都不会出现竖线；
 * 旧数据（纯档案 id、不含竖线）按「用档案默认模型」解析，不需要迁移。
 */
private const val BIND_SEP = '|'

/**
 * 把「档案 id + 模型名」编码成会话绑定串。
 *
 * @param model 空 = 用档案自己的默认模型（编码成纯 id，与旧数据同形，不占多余字节）
 */
fun encodeSessionBinding(profileId: String, model: String = ""): String {
    val p = profileId.trim()
    val m = model.trim()
    if (p.isEmpty()) return ""
    return if (m.isEmpty()) p else "$p$BIND_SEP$m"
}

/** 解析会话绑定串。first = 档案 id（空 = 未绑定），second = 指定模型名（空 = 用档案默认）。 */
fun decodeSessionBinding(raw: String): Pair<String, String> {
    val s = raw.trim()
    if (s.isEmpty()) return "" to ""
    val i = s.indexOf(BIND_SEP)
    if (i < 0) return s to ""
    return s.substring(0, i).trim() to s.substring(i + 1).trim()
}

/**
 * 解析本次请求应使用的档案。
 *
 * 三条规则，按序短路：
 *  1. 绑定为空 → 跟随全局（[activeProfile]）
 *  2. 绑定的档案 id 在 [profiles] 里能找到 → 用绑定的那个；若绑定还指定了模型名，
 *     且该名字在档案的 [ModelProfile.models] 里，就把返回档案的 model 换成它
 *  3. 档案找不到（被删/导入的备份缺档案）→ 回落全局
 *
 * 规则 3 的存在不是为了「容错好看」：`model_profile` 存的是档案 id，
 * 档案是用户能随手删的东西，删完库里就留着悬空 id。没有回落就会在这里抛异常或拿到空档案。
 *
 * 为什么返回的是 `copy(model=…)` 而不是单独返回模型名：下游（OpenAiClient 三个协议分支、
 * Thinking.profileKey、余额判断）全从 `prof.model` 读，拷贝一份改字段是改动面最小的接法，
 * 且 `ModelProfile` 是不可变 data class，拷贝无副作用。
 *
 * @param boundId       会话表里 `model_profile` 列的值（可能是 `id` 或 `id|model`），空串表示未绑定
 * @param profiles      当前所有可用档案
 * @param activeProfile 全局默认档案
 */
fun resolveSessionProfile(
    boundId: String,
    profiles: List<ModelProfile>,
    activeProfile: ModelProfile,
): ModelProfile {
    if (boundId.isBlank()) return activeProfile
    val (pid, modelName) = decodeSessionBinding(boundId)
    val prof = profiles.firstOrNull { it.id == pid } ?: return activeProfile
    // 指定的模型名必须是档案清单里真实存在的：手输错了/备份里清单缺项时不能把一个
    // 不存在的模型名发给端点（那会 400），宁可回落到档案默认模型
    if (modelName.isNotBlank() && modelName != prof.model && prof.models.contains(modelName)) {
        return prof.copy(model = modelName)
    }
    return prof
}

/**
 * 会话绑定当前是否「悬空」：绑了档案 id，但那个档案已经不在了。
 *
 * 只看档案 id、不看模型名：模型名失效在 [resolveSessionProfile] 里已经回落到档案默认，
 * 不算悬空——悬空的语义是「你选的那个东西没了」，档案在就只是换了个默认值。
 */
fun isBindingDangling(boundId: String, profiles: List<ModelProfile>): Boolean {
    if (boundId.isBlank()) return false
    val pid = decodeSessionBinding(boundId).first
    return pid.isNotBlank() && profiles.none { it.id == pid }
}
