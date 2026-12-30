package dev.jishu.agent

import dev.jishu.agent.gui.VirtualDisplay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 最近任务里「空壳 task」的识别（VirtualDisplay.parseHeadlessTasks）。
 *
 * 这段判错的后果两头都疼：
 *  - 漏判 → 后台留一张同应用的空白卡片（用户实测 QQ 两张卡）
 *  - 误判 → 把**真身**任务从「最近任务」里删掉，用户切回去发现应用没了
 * 所以拿本机真实 dumpsys 的片段把三种情形都钉住。
 */
class VirtualTasksParseTest {

    private val qqReal =
        """  * Recent #4: Task{68a8f5 #2860 type=standard A=10358:com.tencent.mobileqq}
    userId=0 effectiveUid=u0a358 mCallingUid=u0a181 mCallingPackage=com.android.launcher
    affinity=10358:com.tencent.mobileqq
    intent={act=android.intent.action.MAIN cat=[android.intent.category.LAUNCHER] flg=0x10200000 cmp=com.tencent.mobileqq/.activity.SplashActivity}
    Activities=[ActivityRecord{29b69df u0 com.tencent.mobileqq/.activity.SplashActivity t2860}]
    taskId=2860 rootTaskId=2860
  * Recent #5: Task{527a9e7 #2959 type=standard A=10358:com.tencent.mobileqq}
    userId=0 effectiveUid=u0a358 mCallingUid=0 mCallingPackage=com.android.shell
    affinity=10358:com.tencent.mobileqq
    intent={flg=0x18000000 cmp=com.tencent.mobileqq/.activity.SplashActivity mCallingUid=0}
    Activities=[]
    taskId=2959 rootTaskId=2959
  * Recent #6: Task{ce1fbe0 #2960 type=standard A=10334:com.tencent.mm}
    Activities=[ActivityRecord{1d97a12 u0 com.tencent.mm/.ui.LauncherUI t2960}]
    taskId=2960 rootTaskId=2960
"""

    @Test
    fun `只挑出空壳任务_有 Activity 的真身不动`() {
        assertEquals(listOf(2959), VirtualDisplay.parseHeadlessTasks(qqReal, "com.tencent.mobileqq"))
    }

    @Test
    fun `别的包的空壳不会被算进来`() {
        // 同包判据按行尾 :pkg} 走，微信那条是完整 Activity 列表、也不是空壳
        assertTrue(VirtualDisplay.parseHeadlessTasks(qqReal, "com.tencent.mm").isEmpty())
        assertTrue(VirtualDisplay.parseHeadlessTasks(qqReal, "com.xunmeng.pinduoduo").isEmpty())
    }

    @Test
    fun `包名只匹配整段_前缀相同的包不能误伤`() {
        // 同手机上真有 com.tencent.mm 与 com.tencent.mobileqq：给 mm 找壳时
        // 绝不能把 mobileqq 的块当成 mm 的（`:com.tencent.mm}` 与 `:com.tencent.mobileqq}` 必须分清）
        val mmShellWithReal = """  * Recent #0: Task{aaa #10 type=standard A=10334:com.tencent.mm}
    Activities=[ActivityRecord{1d97a12 u0 com.tencent.mm/.ui.LauncherUI t10}]
    taskId=10 rootTaskId=10
  * Recent #1: Task{bbb #11 type=standard A=10334:com.tencent.mm}
    Activities=[]
    taskId=11 rootTaskId=11
"""
        assertEquals(listOf(11), VirtualDisplay.parseHeadlessTasks(mmShellWithReal, "com.tencent.mm"))
        assertTrue(VirtualDisplay.parseHeadlessTasks(mmShellWithReal, "com.tencent.mobileqq").isEmpty())
    }

    @Test
    fun `只有空壳没有真身时不删_防启动瞬间误杀`() {
        // 应用刚起、Activity 还没挂上时，唯一的 task 也会显示 Activities=[]。
        // 那时删它等于把刚启动的应用从最近任务里抹掉 —— 必须等真身出现才动手。
        val onlyShell = """  * Recent #0: Task{aaa #11 type=standard A=10358:com.tencent.mobileqq}
    Activities=[]
    taskId=11 rootTaskId=11
"""
        assertTrue(VirtualDisplay.parseHeadlessTasks(onlyShell, "com.tencent.mobileqq").isEmpty())
    }

    @Test
    fun `空输入与空包名不崩也不误判`() {
        assertTrue(VirtualDisplay.parseHeadlessTasks("", "com.tencent.mobileqq").isEmpty())
        assertTrue(VirtualDisplay.parseHeadlessTasks(qqReal, "").isEmpty())
    }

    @Test
    fun `没有 Activities 字段的老格式块不算空壳`() {
        // 保守：只有明确写了 Activities=[] 才删，缺字段的情形一律不动
        val noField = """  * Recent #0: Task{aaa #12 type=standard A=10358:com.tencent.mobileqq}
    taskId=12 rootTaskId=12
"""
        assertTrue(VirtualDisplay.parseHeadlessTasks(noField, "com.tencent.mobileqq").isEmpty())
    }
}
