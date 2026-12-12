package dev.jishu.agent.core

/**
 * 模型名的**显示**简化。
 *
 * 只影响界面文案，**绝不改动真正发给端点的模型 id**——发请求用的永远是
 * [ModelProfile.model] 原值。这里做的两件事都纯属视觉：
 *
 * 1. **去掉厂商/路由前缀**。中转与聚合端点的模型名常带路径前缀
 *    （`workbuddy/deepseek-v4.1-flash`、`qwenwork/flash`），在输入框那枚
 *    宽度上限 140dp 的 chip 里会把整个名字挤没。真正区分「哪个厂商的哪个模型」
 *    的是最后一段，前缀只是路由信息。
 *
 * 2. **超长时中间截断**（`deepseek…1-flash`）而不是尾部省略。
 *    尾部省略会把版本号、规格这些最有辨识度的部分吃掉
 *    （`deepseek-v4.1-flash` 与 `deepseek-v4.1-pro` 截完一模一样），
 *    中间截断两头都留得住。
 *
 * 为什么单独抽成 core 里的纯函数：它要在对话页、模型选择弹窗、设置页三处用，
 * 各写一遍必然出现「同一个模型三处显示不同名字」；而且纯函数能在 JVM 单测里钉死边界。
 */
object ModelName {

    const val ELLIPSIS = "…"

    /**
     * 去掉最后一个 `/` 之前的厂商/路由前缀。
     *
     * 只认 `/`，不认 `:`——Ollama 的 `llama3:8b` 里冒号后面是规格标签，
     * 是模型名的一部分，砍掉会把两个不同模型显示成同一个。
     */
    fun stripVendor(model: String): String {
        val s = model.trim()
        val i = s.lastIndexOf('/')
        if (i < 0) return s
        val head = s.substring(0, i).trim()
        val tail = s.substring(i + 1).trim()
        // 前缀或主体为空（`/foo`、`foo/`）时不动：这种写法本身就不规范，
        // 擅自改写反而会让显示名和真实 id 对不上
        return if (head.isNotEmpty() && tail.isNotEmpty()) tail else s
    }

    /**
     * 超长时保留首尾、中间用省略号，总长度不超过 [max]。
     *
     * @param max 结果的最大字符数（含省略号）。<= 0 返回空串。
     */
    fun middleEllipsis(s: String, max: Int): String {
        if (max <= 0) return ""
        if (s.length <= max) return s
        if (max == 1) return ELLIPSIS
        val keep = max - 1
        val head = (keep + 1) / 2
        val tail = keep - head
        return s.take(head) + ELLIPSIS + s.takeLast(tail)
    }

    /**
     * 显示用的短模型名：先去前缀，再按 [max] 中间截断。
     *
     * @param max 字符上限。输入框 chip 空间很紧，默认给 16；
     *        列表/弹窗里空间宽裕，调用方自己传更大的值。
     */
    fun short(model: String, max: Int = 16): String = middleEllipsis(stripVendor(model), max)
}
