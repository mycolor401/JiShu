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
 * 解析本次请求应使用的档案。
 *
 * 三条规则，按序短路：
 *  1. [boundId] 为空 → 跟随全局（[activeProfile]）
 *  2. [boundId] 在 [profiles] 里能找到 → 用绑定的那个
 *  3. 找不到（档案被删/导入的备份缺档案）→ 回落全局
 *
 * 规则 3 的存在不是为了「容错好看」：`model_profile` 存的是档案 id，
 * 档案是用户能随手删的东西，删完库里就留着悬空 id。没有回落就会在这里抛异常或拿到空档案。
 *
 * @param boundId       会话表里 `model_profile` 列的值，空串表示未绑定
 * @param profiles      当前所有可用档案
 * @param activeProfile 全局默认档案
 * @return 实际生效的档案；[profiles] 与 [activeProfile] 都给不出时返回 [activeProfile] 原值
 */
fun resolveSessionProfile(
    boundId: String,
    profiles: List<ModelProfile>,
    activeProfile: ModelProfile,
): ModelProfile {
    if (boundId.isBlank()) return activeProfile
    return profiles.firstOrNull { it.id == boundId } ?: activeProfile
}

/**
 * 会话绑定当前是否「悬空」：绑了 id，但那个档案已经不在了。
 *
 * 界面需要区分「跟随全局」与「原模型被删了」：两者的生效档案都是全局，
 * 但后者要提示用户一句，否则他会以为自己的选择还在，实际早被静默换掉了。
 */
fun isBindingDangling(boundId: String, profiles: List<ModelProfile>): Boolean =
    boundId.isNotBlank() && profiles.none { it.id == boundId }
