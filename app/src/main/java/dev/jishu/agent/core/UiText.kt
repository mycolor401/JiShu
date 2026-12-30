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
 * 消息时间（收起态）：按「离现在多远」决定精度，越近越短。
 * 例：今天 → "今天 14:05"；今年 → "12月19日 14:05"；去年 → "2025-12-19 14:05"
 *
 * 为什么按天/年分档而不是固定格式：聊天气泡下面挂一长串日期很吵，
 * 今天只关心「几点」，久远的才需要完整年月日。
 *
 * @param tz 默认本机时区；单测显式传 UTC 以免受机器时区影响
 */
fun formatMsgTime(ms: Long, nowMs: Long, tz: java.util.TimeZone = java.util.TimeZone.getDefault()): String {
    if (ms <= 0L) return ""
    val c = java.util.Calendar.getInstance(tz).apply { timeInMillis = ms }
    val n = java.util.Calendar.getInstance(tz).apply { timeInMillis = nowMs }
    val hm = String.format(Locale.US, "%02d:%02d", c.get(java.util.Calendar.HOUR_OF_DAY), c.get(java.util.Calendar.MINUTE))
    val sameYear = c.get(java.util.Calendar.YEAR) == n.get(java.util.Calendar.YEAR)
    val sameDay = sameYear && c.get(java.util.Calendar.DAY_OF_YEAR) == n.get(java.util.Calendar.DAY_OF_YEAR)
    return when {
        sameDay -> "今天 $hm"
        sameYear -> "${c.get(java.util.Calendar.MONTH) + 1}月${c.get(java.util.Calendar.DAY_OF_MONTH)}日 $hm"
        else -> String.format(
            Locale.US, "%04d-%02d-%02d %s",
            c.get(java.util.Calendar.YEAR), c.get(java.util.Calendar.MONTH) + 1,
            c.get(java.util.Calendar.DAY_OF_MONTH), hm,
        )
    }
}

/**
 * 消息时间（展开态）：完整日期 + 秒，后面挂模型名（如果有）。
 * 例："2026-12-19 14:05:31 · deepseek-chat"
 */
fun formatMsgTimeFull(
    ms: Long,
    model: String = "",
    tz: java.util.TimeZone = java.util.TimeZone.getDefault(),
): String {
    if (ms <= 0L) return ""
    val c = java.util.Calendar.getInstance(tz).apply { timeInMillis = ms }
    val full = String.format(
        Locale.US, "%04d-%02d-%02d %02d:%02d:%02d",
        c.get(java.util.Calendar.YEAR), c.get(java.util.Calendar.MONTH) + 1,
        c.get(java.util.Calendar.DAY_OF_MONTH),
        c.get(java.util.Calendar.HOUR_OF_DAY), c.get(java.util.Calendar.MINUTE),
        c.get(java.util.Calendar.SECOND),
    )
    return if (model.isBlank()) full else "$full · $model"
}

/**
 * token 数的短写法，用于副标题行这种宽度极紧的位置。
 * 例：860 → "860"，12_800 → "12.8k"，1_234_567 → "1.23M"，3_917_580_000 → "3.92B"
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
        v < 1_000_000_000 -> String.format(Locale.US, "%.2fM", v / 1_000_000.0)
        // 累计账本已到十亿级（真机 3917.58M），M 不进位数字会越长越难读
        v < 1_000_000_000_000 -> String.format(Locale.US, "%.2fB", v / 1_000_000_000.0)
        else -> String.format(Locale.US, "%.2fT", v / 1_000_000_000_000.0)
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
 * 寒暄 / 填充语：**单独成行时**说明不了任何话题，选行时要跳过。
 *
 * 只匹配「整行就是这句」的情况。用户写「你好，帮我改下 build.gradle」时不能跳——
 * 那句话本身带着主题，跳过就什么都没了。
 */
private val FILLER_LINE = Regex(
    "^(?:在吗|在不在|你好|您好|哈喽|嗨|hi|hello|hey|喂|有人吗|请问|问一下|问下|麻烦问一下|求助|求问)[\\s!！?？.。~～]*$",
    RegexOption.IGNORE_CASE,
)

/** 行首列表标记：`- `、`* `、`+ `、`• `、`1. `、`2) ` */
private val LIST_MARK = Regex("^\\s*(?:[-*+•]|\\d{1,2}[.)])\\s+")

/** markdown 链接 / 图片：`[文字](链接)`、`![文字](链接)` —— 只留文字 */
private val MD_LINK = Regex("!?\\[([^\\]]*)]\\([^)]*\\)")

/** 围栏行：``` 或 ~~~ 开头（可能带语言名） */
private fun isFenceLine(line: String): Boolean {
    val t = line.trimStart()
    return t.startsWith("```") || t.startsWith("~~~")
}

/** 行首寒暄前缀：`你好，帮我改下` 里的 `你好，` 该剥掉，剩下的才是主题 */
private val LEAD_FILLER = Regex(
    "^(?:在吗|在不在|你好|您好|哈喽|嗨|hi|hello|hey|喂|有人吗|请问|问一下|问下|麻烦问一下|求助|求问)[\\s，,。.：:！!~～]+",
    RegexOption.IGNORE_CASE,
)

/**
 * 把切点往前退到 ASCII 单词边界，避免把英文单词劈成两半。
 *
 * [maxBack] 限制最多退几个字符：不加限制时，一个长英文串会把切点一路退到上个空格，
 * 中文场景下反而丢掉更多信息（`你好，帮我改下 build.gradle` 会退成 `你好，帮我改下`）。
 * 退过头就宁可不退，硬切更可读。
 *
 * 只在「切点两侧都是 ASCII 字母数字」时才退——中文没有词边界，
 * 退反而会把句子切得更碎，所以中文字符直接原样切。
 */
private fun backOffAsciiWord(s: String, at: Int, maxBack: Int): Int {
    var i = at
    while (i > 0 && i < s.length && at - i < maxBack) {
        val prev = s[i - 1]
        val cur = s[i]
        val bothAscii = prev.code < 128 && cur.code < 128
        if (bothAscii && prev.isLetterOrDigit() && cur.isLetterOrDigit()) i-- else break
    }
    return i
}

/**
 * 一句话 → 会话标题。
 *
 * 五步，每一步都对应一种实际会出现的脏输入：
 *
 *  1. **选行而不是死取第一行**。用户常写「在吗 / 你好」起手再换行说正事，
 *     死取第一行会让这类会话全叫「在吗」。所以跳过空行、围栏内的代码行、
 *     以及整行只是寒暄的行。整条消息只有代码时，退回拿代码首行当标题。
 *
 *  2. **剥标记**。markdown 链接只留文字（`[标题](url)` → `标题`）、
 *     列表符（`- ` / `1. `）、以及行内的 `` ` `` `*` `#` `>`。
 *
 *  3. **剥行首寒暄前缀**。`你好，帮我改下` 里的 `你好，` 不承载主题，剥掉。
 *
 *  4. **去首尾标点**。标题以标点开头很怪，末尾的问号感叹号也不带。
 *     长度上限在这一步之后再判——先判会把「正好卡线 + 末尾句号」误截。
 *
 *  5. **软截断**。超长时优先在句读处断（`，。、；：!?` 或空格），
 *     断点位置不足上限一半才退回硬切；硬切前把切点退到 ASCII 词边界（最多退 8 字），
 *     免得 `build.gradle` 被劈成 `build.gradl…`。
 *
 * 不做「智能摘要」：那要么调模型（慢且要钱），要么写一套词法规则（必然起偏）。
 * 用户第一句话本身就是他自己写的最准的标题——这里做的只是把它擦干净。
 */
fun sessionTitleFrom(raw: String, limit: Int = 18): String {
    if (raw.isBlank()) return ""

    val lines = raw.replace("\r\n", "\n").replace('\r', '\n').split('\n')

    // ---- 1. 选行 ----
    var picked: String? = null
    var firstCodeLine: String? = null
    var inFence = false
    for (line in lines) {
        if (isFenceLine(line)) { inFence = !inFence; continue }
        val t = line.trim()
        if (inFence) {
            if (firstCodeLine == null && t.isNotEmpty()) firstCodeLine = t
            continue
        }
        if (t.isEmpty()) continue
        if (FILLER_LINE.matches(t)) continue
        picked = t
        break
    }
    var s = picked ?: firstCodeLine ?: return ""

    // ---- 2. 剥标记。链接必须在通用剥除之前：否则 `[` `]` 里的文字结构已经被拆散 ----
    s = MD_LINK.replace(s, "$1")
    s = LIST_MARK.replace(s, "")
    s = s.replace(Regex("[`*#>]+"), "")
    s = s.replace(Regex("\\s+"), " ").trim()

    // ---- 3. 剥行首寒暄前缀 ----
    // 「你好，帮我改下 build.gradle」→「帮我改下 build.gradle」。
    // 只剥开头的问候词，剥完为空（整句就是「你好」）就保留原文，不能返回空标题。
    val trimmedLead = LEAD_FILLER.replace(s, "").trim()
    if (trimmedLead.isNotEmpty()) s = trimmedLead

    // ---- 4. 去首尾标点 ----
    s = s.trim(' ', '，', '。', '、', '：', ':', ';', '；', '!', '！', '?', '？', '~', '～', '·', '-', '—')
    if (s.isBlank()) return ""

    // 注意：上限判断放在去标点之后、截断之前。先判长度会把
    // 「18 字 + 末尾句号」这种正好卡线的句子误截成「18 字 + …」。
    if (s.length <= limit) return s

    // ---- 5. 软截断 ----
    // 断点不能太靠前，否则「帮我编译一下 JiShu 项目」会被砍成「帮我，」。
    // 取一半是权衡：太高（0.6）会让明明有合适断点的句子被硬切，
    // 太低会切出「帮我，」这种只剩标题半个语义的开头。
    val minKeep = limit / 2
    val head = s.substring(0, limit + 1)
    val seps = "，。、；：,.;:!！?？ 　\t"
    val atSep = head.indexOfLast { it in seps }
    // atSep > 0：句首就是分隔符时不能切成空串
    if (atSep > 0 && atSep >= minKeep) return head.substring(0, atSep).trimEnd()

    // 退到 ASCII 单词边界，但最多退 8 个字符——退过头会把中文内容丢掉一大截
    var cutAt = backOffAsciiWord(s, limit, maxBack = 8)
    if (cutAt < minKeep) cutAt = limit
    return s.take(cutAt).trimEnd() + "…"
}
