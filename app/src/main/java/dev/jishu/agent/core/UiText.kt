package dev.jishu.agent.core

import java.util.Locale

/**
 * 界面上「给人看的数字与长文本」格式化。
 *
 * 为什么单独抽出来：这些规则以前散在 ChatScreen 里当 private 函数，
 * 改一位小数/换个单位都会直接影响用户对耗时的判断，但没法写单测。
 * 放到 core 后是纯函数，JVM 单测直接覆盖边界（0、999、1000、十万字等）。
 */

/**
 * 工具耗时：<1s 显示毫秒，否则显示秒（一位小数）。
 * 例：860 → "860ms"，1500 → "1.5s"
 */
fun formatToolMs(ms: Long): String =
    if (ms < 1000) "${ms}ms" else String.format(Locale.US, "%.1fs", ms / 1000.0)

/**
 * 思考耗时：口径与工具耗时略作区分（带空格单位），避免两处数字挤在一起时看错。
 * 例：860 → "860 ms"，1234 → "1.2 s"
 */
fun formatThoughtMs(ms: Long): String =
    if (ms < 1000) "$ms ms" else String.format(Locale.US, "%.1f s", ms / 1000.0)

/**
 * 「已经跑了多久」：秒级，分钟以上用 m:ss。
 * 例：5000 → "5s"，83000 → "1:23"，3725000 → "62:05"
 *
 * 为什么不用 formatToolMs：单个工具几百毫秒要看精度，而整轮可能跑十几分钟，
 * 报成 "743.2s" 反而算不出还剩多久。
 */
fun formatElapsed(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    return if (total < 60) "${total}s" else String.format(Locale.US, "%d:%02d", total / 60, total % 60)
}

/**
 * 字数：只报量级，避免把 123456 字写成一长串挤爆标题行。
 * 例：860 → "860 字"，1234 → "1.2k 字"，123456 → "123.4k 字"
 */
fun formatCharCount(n: Int): String =
    if (n < 1000) "$n 字" else "${n / 1000}.${(n % 1000) / 100}k 字"

/**
 * token 数的短写法，用于副标题行这种宽度极紧的位置。
 * 例：860 → "860"，12_800 → "12.8k"，1_234_567 → "1.23M"
 *
 * 为什么不复用 formatCharCount：那个带「字」后缀且固定一位小数（123456 → "123.4k 字"），
 * 在副标题行里既太长又会被误读成「字数」。这里只给数字 + 量级，由调用方补单位。
 *
 * k 保留一位、M 保留两位：token 到了百万级时，一位小数（1.2M vs 1.23M）差的可能是几十万。
 */
fun formatTokens(n: Long): String {
    val v = n.coerceAtLeast(0)
    return when {
        v < 1_000 -> "$v"
        v < 1_000_000 -> String.format(Locale.US, "%.1fk", v / 1_000.0)
        else -> String.format(Locale.US, "%.2fM", v / 1_000_000.0)
    }
}

/** 金额短写：0.32 → "¥0.32"，12.0 → "¥12"，0.004 → "¥0.004"（小额不舍成 0，否则看起来免费）。 */
fun formatCost(cny: Double): String {
    if (cny <= 0.0) return "¥0"
    return when {
        cny < 0.01 -> String.format(Locale.US, "¥%.3f", cny)
        // 整数金额不带小数点：¥12 比 ¥12.00 短两位，副标题行宽度紧张时这点很实际
        cny < 100 -> if (cny % 1.0 == 0.0) "¥${cny.toLong()}" else String.format(Locale.US, "¥%.2f", cny)
        else -> String.format(Locale.US, "¥%.0f", cny)
    }
}

/** 内联渲染上限：Compose Constraints 用 18 位存尺寸，超长文本会直接崩（详见 ChatScreen 注释）。 */
const val INLINE_TEXT_LIMIT: Int = 4000

/**
 * 内联渲染前的裁剪：超限只留前 limit 字，并在末尾写明省略了多少。
 * 保留提示的原因：用户看到「已省略」才知道展开是残缺的，不会误以为模型只输出了这么点。
 */
fun clipForRender(s: String, limit: Int = INLINE_TEXT_LIMIT): String =
    if (s.length <= limit) s
    else s.substring(0, limit) + "\n\n… 已省略 ${s.length - limit} 字（共 ${s.length} 字）"

/**
 * 从工具输出里解析「已生成图片/视频：<路径>」，返回路径本身。
 *
 * 只做解析、不碰文件系统：这样它是纯函数、能进单测。
 * 「文件是否真的存在」由调用方补一次 isFile —— 历史消息里可能留着早已删掉的路径，
 * 那时不该画出空卡片，但那个判断跟解析无关，混进来就没法测了。
 */
fun parseMediaArtifactPath(text: String): String? {
    val m = Regex("""已生成(?:图片|视频)：(\S+)""").find(text) ?: return null
    return m.groupValues.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }
}

/**
 * 一句话 → 会话标题。
 *
 * 规则按「去掉不承载信息的噪音」排：
 *  1. 取第一行（用户常在后面换行补充细节，第一行才是主旨）
 *  2. 去掉 markdown 包裹符与多余空白
 *  3. 中文按 [limit] 字截断并补省略号——列表里一行大概放得下这么多
 *
 * 不做「智能摘要」：那要么调模型（慢且要钱），要么写一套词法规则（必然起偏）。
 * 用户第一句话本身就是他自己写的最准的标题。
 */
fun sessionTitleFrom(raw: String, limit: Int = 18): String {
    var s = raw.lineSequence().firstOrNull()?.trim().orEmpty()
    if (s.isBlank()) s = raw.trim()
    // 去掉 markdown 记号：**加粗**、`代码`、# 标题、> 引用
    s = s.replace(Regex("[`*#>]+"), "").replace(Regex("\\s+"), " ").trim()
    // 去掉首尾的中英文标点，标题以标点开头很怪
    s = s.trim(' ', '，', '。', '、', '：', ':', ';', '；', '!', '！', '?', '？', '~')
    if (s.isBlank()) return ""
    return if (s.length <= limit) s else s.take(limit) + "…"
}
