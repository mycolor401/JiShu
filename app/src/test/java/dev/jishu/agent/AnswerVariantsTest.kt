package dev.jishu.agent

import dev.jishu.agent.core.AnswerVariants
import dev.jishu.agent.core.ChatMessage
import dev.jishu.agent.core.Role
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 多版回答位置换算的单测。 */
class AnswerVariantsTest {

    @Test
    fun `只有当前版时是第0版共1版`() {
        assertEquals(0 to 1, AnswerVariants.position(emptyList(), 1000L))
    }

    @Test
    fun `两版_当前是较新的那个`() {
        // 备选一版（时间 1000），当前版是后来重答的（2000）→ 位置 1 / 共 2
        assertEquals(1 to 2, AnswerVariants.position(listOf(1000L), 2000L))
    }

    @Test
    fun `两版_切回旧版后位置是0`() {
        // 切回旧版（1000）之后：备选里留的是新版（2000）
        assertEquals(0 to 2, AnswerVariants.position(listOf(2000L), 1000L))
    }

    @Test
    fun `三版_中间那个`() {
        assertEquals(1 to 3, AnswerVariants.position(listOf(1000L, 3000L), 2000L))
    }

    @Test
    fun `同毫秒也稳定_不越界`() {
        // 极端：备选与当前同毫秒 → 当前位置最大（仍在范围内）
        val (pos, total) = AnswerVariants.position(listOf(1000L), 1000L)
        assertEquals(1, pos)
        assertEquals(2, total)
        assertTrue(pos in 0 until total)
    }

    @Test
    fun `能不能往某方向切`() {
        assertFalse(AnswerVariants.canStep(0, 1, -1))
        assertFalse(AnswerVariants.canStep(0, 1, +1))
        // 两版、当前第 0 版：只能往后
        assertFalse(AnswerVariants.canStep(0, 2, -1))
        assertTrue(AnswerVariants.canStep(0, 2, +1))
        // 两版、当前第 1 版：只能往前
        assertTrue(AnswerVariants.canStep(1, 2, -1))
        assertFalse(AnswerVariants.canStep(1, 2, +1))
    }

    /* ---------------- positionsByOrdinal：按提问主键折算成界面序号 ---------------- */

    private fun user(id: Long, text: String = "提问") =
        ChatMessage(role = Role.USER, content = text, id = id, createdAt = id * 10)

    private fun answer(id: Long, at: Long, text: String = "回答") =
        ChatMessage(role = Role.ASSISTANT, content = text, id = id, createdAt = at)

    @Test
    fun `没有备选版时返回空表`() {
        val msgs = listOf(user(1), answer(2, 1000))
        assertTrue(AnswerVariants.positionsByOrdinal(msgs, emptyMap()).isEmpty())
    }

    @Test
    fun `一轮两版_序号0是1共2`() {
        val msgs = listOf(user(1), answer(2, 2000))
        // 备选版时间 1000（比当前版旧）→ 当前是第 2 版
        val pos = AnswerVariants.positionsByOrdinal(msgs, mapOf(1L to listOf(1000L)))
        assertEquals(mapOf(0 to (1 to 2)), pos)
    }

    @Test
    fun `切回旧版后位置翻到0`() {
        val msgs = listOf(user(1), answer(2, 1000))
        val pos = AnswerVariants.positionsByOrdinal(msgs, mapOf(1L to listOf(2000L)))
        assertEquals(mapOf(0 to (0 to 2)), pos)
    }

    @Test
    fun `两轮提问各自独立算位置`() {
        val msgs = listOf(
            user(1, "第一问"), answer(2, 500),
            user(3, "第二问"), answer(4, 2000),
        )
        val pos = AnswerVariants.positionsByOrdinal(
            msgs,
            mapOf(1L to listOf(1000L), 3L to listOf(1500L)),
        )
        assertEquals(mapOf(0 to (0 to 2), 1 to (1 to 2)), pos)
    }

    @Test
    fun `注入的看图消息不占序号`() {
        // 注入的看图说明是 USER 角色，界面里被丢掉 → 序号不能数它
        val msgs = listOf(
            user(1, "第一问"), answer(2, 500),
            ChatMessage(role = Role.USER, content = "这是刚才截取的屏幕画面", id = 3),
            user(4, "第二问"), answer(5, 2000),
        )
        val pos = AnswerVariants.positionsByOrdinal(msgs, mapOf(4L to listOf(1500L)))
        // 第二问的界面序号是 1（注入那条被跳过），不是 2
        assertEquals(mapOf(1 to (1 to 2)), pos)
    }

    @Test
    fun `一轮多回答时取最后一条有正文的助手消息`() {
        // 中间那条是纯思考（正文为空），答案应是最后一条有正文的
        val msgs = listOf(
            user(1),
            ChatMessage(role = Role.ASSISTANT, content = "", reasoning = "想一想", id = 2, createdAt = 100),
            answer(3, 2000),
        )
        val pos = AnswerVariants.positionsByOrdinal(msgs, mapOf(1L to listOf(1000L)))
        assertEquals(mapOf(0 to (1 to 2)), pos)
    }

    @Test
    fun `备选版挂在不存在的提问上时被忽略`() {
        val msgs = listOf(user(1), answer(2, 2000))
        // 99 号提问早被删了（或属于别的会话），不该凭空冒出一轮
        val pos = AnswerVariants.positionsByOrdinal(msgs, mapOf(99L to listOf(1000L)))
        assertTrue(pos.isEmpty())
    }

    @Test
    fun `提问还没有答案时不产生位置`() {
        // 刚发出去、模型还没答：没有当前版，不能显示 1/2
        val msgs = listOf(user(1))
        assertTrue(AnswerVariants.positionsByOrdinal(msgs, mapOf(1L to listOf(1000L))).isEmpty())
    }
}
