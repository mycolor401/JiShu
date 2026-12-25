package dev.jishu.agent

import dev.jishu.agent.core.AskBus
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 选项「标题｜说明」两行的解析单测。
 *
 * 这条纯函数是 UI 唯一的选项排版入口：切错了一个字，按钮上要么只剩半个标题、
 * 要么冒出一行没意义的说明。所以把它从 composable 里拆出来单独测。
 */
class AskBusTest {

    @Test
    fun splitsOnFullWidthBar() {
        val (title, desc) = AskBus.splitOption("只修不推｜改完跑单测，包留在本地等你确认")
        assertEquals("只修不推", title)
        assertEquals("改完跑单测，包留在本地等你确认", desc)
    }

    @Test
    fun splitsOnHalfWidthBarToo() {
        // 模型偶尔会写半角 |，不能因此把整串当标题显示
        val (title, desc) = AskBus.splitOption("支付宝|余额充足")
        assertEquals("支付宝", title)
        assertEquals("余额充足", desc)
    }

    @Test
    fun noBarMeansTitleOnly() {
        val (title, desc) = AskBus.splitOption("微信")
        assertEquals("微信", title)
        assertEquals("", desc)
    }

    @Test
    fun trimsBothSides() {
        val (title, desc) = AskBus.splitOption("  标题  ｜  说明  ")
        assertEquals("标题", title)
        assertEquals("说明", desc)
    }

    @Test
    fun emptyTitleFallsBackToWholeString() {
        // 「｜说明」这种写法不能产出空标题的按钮（点了不知道选的是什么）
        val (title, desc) = AskBus.splitOption("｜只有说明")
        assertEquals("｜只有说明", title)
        assertEquals("", desc)
    }

    @Test
    fun emptyDescIsFine() {
        val (title, desc) = AskBus.splitOption("选项 A｜")
        assertEquals("选项 A", title)
        assertEquals("", desc)
    }

    @Test
    fun descMayContainAnotherBar() {
        // 只在第一个竖线处切：说明里出现竖线不该被吃掉
        val (title, desc) = AskBus.splitOption("标题｜说明 | 更多")
        assertEquals("标题", title)
        assertEquals("说明 | 更多", desc)
    }

    @Test
    fun emptyStringIsSafe() {
        val (title, desc) = AskBus.splitOption("")
        assertEquals("", title)
        assertEquals("", desc)
    }

    /**
     * 等待时长夹取必须是唯一口径：AskBus.ask 拿它当真实超时，
     * 卡片倒计时（ApprovalState.applyAsk）也拿它当初始值。
     * 两边不一致就会出现「倒计时还在走，卡片却突然消失」。
     */
    @Test
    fun clampTimeoutSecKeepsValidValue() {
        assertEquals(300, AskBus.clampTimeoutSec(300))
        assertEquals(10, AskBus.clampTimeoutSec(10))
        assertEquals(1800, AskBus.clampTimeoutSec(1800))
    }

    @Test
    fun clampTimeoutSecClampsOutOfRange() {
        // 模型传 3600（或 0 / 负数）时要夹到区间内，不能让它决定等多久
        assertEquals(1800, AskBus.clampTimeoutSec(3600))
        assertEquals(10, AskBus.clampTimeoutSec(0))
        assertEquals(10, AskBus.clampTimeoutSec(-5))
    }
}
