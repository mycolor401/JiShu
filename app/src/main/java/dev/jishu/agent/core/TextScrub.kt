package dev.jishu.agent.core

/**
 * 历史正文里「空值占位串」的清洗：旧版流式解析把 JSON 的 null 当字符串拼进了正文/思考，
 * 于是消息里会残留成串的 `nullnull`、`nullnullnull`，或被空白/逗号串起来的裸 null 序列。
 *
 * 判定只认这一种形态，不再按「出现几次 / 占比多少」扫。
 *
 * 为什么改：上一版是「出现 ≥4 次且 20*count >= 长度」就整段清掉，还用 while 削开头。
 * 拿真实内容一测就露馅——
 *   `val x = map["k"] ?: null / require(a != null || b != null)`（105 字，6 次）
 *   `{"code":0,"data":null,"msg":null,"next":null}`
 * 这类正常代码和 JSON 示例全被判成污染整段抹掉，而且启动时还会写回数据库。
 * 更糟的是开头那个 null 被无条件削掉：`null` 开头的合法片段（JSON 值、代码）直接少 4 个字符。
 *
 * 现在的规则：
 *   1. 只匹配连串（`nullnull` / `null, null, null`），正常文本里不会出现；
 *   2. 连串总长必须 ≥8 字符，至少两段，才当成旧版遗留；
 *   3. 连串总长还要占全文 1/3 以上才动手，短消息里的个别连串保留原样。
 */
private val NULL_BURST = Regex("(?:null){2,}|(?:\\bnull\\b\\s*[,、，]?\\s*){3,}")

/**
 * 剥掉旧版流式解析残留的空值占位串。
 *
 * @return 干净文本；不含连串、或连串占比不高时原样返回（绝不为了「看起来干净」误删正常内容）
 */
fun scrubNullPlaceholders(s: String): String {
    if (s.length < 8 || !s.contains("null")) return s
    var burst = 0
    for (m in NULL_BURST.findAll(s)) burst += m.value.length
    if (burst < 8) return s
    return if (burst * 3 >= s.length) NULL_BURST.replace(s, "") else s
}
