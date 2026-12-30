package dev.jishu.agent.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 成本估算与用量格式化的回归测试。
 *
 * 为什么这组要钉死：算错的成本不会崩、不会报错，只会给出一个看着很像真的数字，
 * 用户按它做预算判断就被骗了。三处最容易错的地方：
 *  1) 单位：单价是「每百万 token」，少除或多除 1000 倍都会得到一个「合理的」小数
 *  2) 只填一侧单价时，另一侧必须按 0 算，不能悄悄复用另一侧的价格
 *  3) 没填单价必须能区分出「算不出来」，而不是返回 0.0（那会显示成 ¥0.00）
 */
class CostEstimateTest {

    private fun prof(inP: Double, outP: Double) =
        ModelProfile(id = "m_t", name = "测试", priceIn = inP, priceOut = outP)

    @Test
    fun `没填单价时不可算成本`() {
        val p = prof(0.0, 0.0)
        assertFalse(p.hasPricing)
        // 0.0 是「算不出来」，调用方据此决定不显示成本
        assertEquals(0.0, p.estimateCost(1_000_000, 1_000_000), 1e-9)
    }

    @Test
    fun `单价按每百万 token 折算`() {
        // 输入 2 元/百万、输出 8 元/百万：各用满 100 万就是 2 + 8 = 10 元
        val p = prof(2.0, 8.0)
        assertEquals(10.0, p.estimateCost(1_000_000, 1_000_000), 1e-9)
        // 十万输入 + 一万输出：2*0.1 + 8*0.01 = 0.2 + 0.08 = 0.28
        assertEquals(0.28, p.estimateCost(100_000, 10_000), 1e-9)
        // 零 token 不该算出非零成本
        assertEquals(0.0, p.estimateCost(0, 0), 1e-9)
    }

    @Test
    fun `只填一侧时另一侧按 0 计`() {
        // 只填输入价：输出侧不能被算成免费以外的任何东西，也不能复用输入价
        val onlyIn = prof(3.0, 0.0)
        assertTrue(onlyIn.hasPricing)
        assertEquals(3.0, onlyIn.estimateCost(1_000_000, 1_000_000), 1e-9)

        val onlyOut = prof(0.0, 5.0)
        assertEquals(5.0, onlyOut.estimateCost(1_000_000, 1_000_000), 1e-9)
    }

    @Test
    fun `大数不溢出`() {
        // 长任务跑到上亿 token 时用 Long 参与运算，不能退化成 Int 溢出成负数
        val p = prof(1.0, 1.0)
        val cost = p.estimateCost(300_000_000L, 300_000_000L)
        assertEquals(600.0, cost, 1e-6)
        assertTrue("成本不能为负", cost > 0)
    }

    @Test
    fun `旧档案缺单价字段时按 0 处理`() {
        // 老版本存的 JSON 没有 priceIn/priceOut，解析层 optDouble 缺省取 0，
        // 再过 sanitizePrice 仍是 0 = 不估算成本。
        // 这里不构造 JSONObject：org.json 在 JVM 单测里是未 mock 的 Android 桩，
        // 一调用就抛 RuntimeException。校验规则单独抽成 sanitizePrice 就是为了能这样直接测。
        assertEquals(0.0, sanitizePrice(0.0), 1e-9)
        // 缺字段绝不能兜成某个默认单价——那等于替用户编造花费
        assertFalse(prof(sanitizePrice(0.0), sanitizePrice(0.0)).hasPricing)
    }

    @Test
    fun `负数单价被收敛为 0`() {
        // 用户手滑填 -5，或导入的备份里带脏值：都要收敛成「不估算」，不能算出负花费
        assertEquals(0.0, sanitizePrice(-5.0), 1e-9)
        assertEquals(0.0, sanitizePrice(-0.001), 1e-9)
    }

    @Test
    fun `NaN 与 Infinity 单价被收敛为 0`() {
        // Double 解析出 NaN/Infinity 时，若直接参与乘法会污染整份成本显示（显示成 ¥NaN）
        assertEquals(0.0, sanitizePrice(Double.NaN), 1e-9)
        assertEquals(0.0, sanitizePrice(Double.POSITIVE_INFINITY), 1e-9)
        assertEquals(0.0, sanitizePrice(Double.NEGATIVE_INFINITY), 1e-9)
    }

    @Test
    fun `合法单价原样保留`() {
        assertEquals(1.5, sanitizePrice(1.5), 1e-9)
        assertEquals(0.0, sanitizePrice(0.0), 1e-9)   // 0 合法，表示不估算
        assertEquals(128.0, sanitizePrice(128.0), 1e-9)
    }
}

/** token / 金额的短写法：副标题行宽度极紧，写长了会把副标题本身挤掉。 */
class UsageFormatTest {

    @Test
    fun `token 短写`() {
        assertEquals("0", formatTokens(0))
        assertEquals("860", formatTokens(860))
        assertEquals("1.0k", formatTokens(1_000))
        assertEquals("12.8k", formatTokens(12_800))
        assertEquals("999.9k", formatTokens(999_900))
        assertEquals("1.00M", formatTokens(1_000_000))
        assertEquals("1.23M", formatTokens(1_234_567))
        assertEquals("3.92B", formatTokens(3_917_580_000))
        assertEquals("1.50T", formatTokens(1_500_000_000_000))
    }

    @Test
    fun `token 负数不产生负号`() {
        // 统计字段理论上不会为负，但一旦为负（并发/脏数据），
        // 显示 "-1.2k" 会让用户以为用量被倒扣了
        assertEquals("0", formatTokens(-5))
    }

    @Test
    fun `金额短写`() {
        assertEquals("¥0", formatCost(0.0))
        // 小额不能舍成 ¥0：看起来像免费，实际花了钱
        assertEquals("¥0.004", formatCost(0.004))
        assertEquals("¥0.32", formatCost(0.32))
        assertEquals("¥12", formatCost(12.0))
        assertEquals("¥100", formatCost(100.0))
    }

    @Test
    fun `金额负数显示为零`() {
        assertEquals("¥0", formatCost(-1.0))
    }
}
