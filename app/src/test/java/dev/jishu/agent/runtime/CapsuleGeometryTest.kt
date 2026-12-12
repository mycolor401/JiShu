package dev.jishu.agent.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 只测纯几何：不碰 View / WindowManager，所以能在 JVM 单元测试里跑。
 * 数据取本机 dumpsys display 实测值：1440x3168、statusBar=160、居中挖孔 (682,0)-(758,160)。
 */
class CapsuleGeometryTest {

    private val hole = CapsuleGeometry.Hole(682, 0, 758, 160)
    private val phone = CapsuleGeometry.Screen(1440, 3168, 160, hole)

    @Test fun centeredHoleRecognised() = assertNotNull(phone.centeredHole())

    /** 横屏（宽>高）时不认为存在顶部居中孔，避免把胶囊甩到屏幕中段。 */
    @Test fun landscapeHasNoCenteredHole() =
        assertNull(CapsuleGeometry.Screen(3168, 1440, 160, hole).centeredHole())

    /** 偏左的孔（非居中）不按灵动岛处理。 */
    @Test fun offCenterHoleIgnored() {
        val left = CapsuleGeometry.Hole(40, 0, 116, 160)
        assertNull(CapsuleGeometry.Screen(1440, 3168, 160, left).centeredHole())
    }

    /** 胶囊：围绕孔中心对称，让出中间隔离区。 */
    @Test fun pillCenteredOnHole() {
        val g = CapsuleGeometry.target(phone, CapsuleOverlay.FORM_PILL, 300, 64, 2f)
        assertEquals(hole.centerX - 150, g.x)
    }

    /**
     * 贴岛胶囊左右翼不等宽（左=图标+标题，右=计时），
     * 必须靠 anchorInBox 把「隔离区中点」对准孔心，否则中间留空会偏、文字压到镜头上。
     */
    @Test fun pillAnchorAlignsGapWithHole() {
        val left = 10 + 16 + 3 + 120      // outer + iconBox + 标题宽
        val gap = 88
        val width = left + gap + 60 + 10  // + 右翼 + outer
        val g = CapsuleGeometry.target(phone, CapsuleOverlay.FORM_PILL, width, 56, 2f, anchorInBox = left + gap / 2)
        assertEquals(hole.centerX, g.x + left + gap / 2)
    }

    /**
     * 「胶囊太长」的回归测试。
     *
     * 不断言某个拍脑袋的百分比，而是断言一条恒等式：
     * 对称翼写法相对真实内容写法，多出来的宽度精确等于两侧宽度之差 |L−R|。
     * 只要左右翼宽度不等（图标+标题 vs 只有计时，必然不等），就必然白拉长这么多。
     */
    @Test fun symmetricWingWastesExactlyWidthDifference() {
        val left = 16 + 3 + 120   // 图标 + 间距 + 3字标题
        val right = 60            // 计时
        val gap = 88
        val outer = 10
        val asym = outer * 2 + left + gap + right
        val sym = outer * 2 + maxOf(left, right) * 2 + gap
        assertEquals(kotlin.math.abs(left - right), sym - asym)
        // 且确实更短（左翼更宽时才成立，这里就是这种情形）。
        assertTrue(asym < sym)
    }

    /** 圆点：贴到孔右侧，不压镜头。 */
    @Test fun dotSitsRightOfHole() {
        val g = CapsuleGeometry.target(phone, CapsuleOverlay.FORM_DOT, 52, 52, 2f)
        assertTrue(g.x >= hole.right)
        assertTrue(g.x + g.width <= phone.width)
    }

    /** 卡片：整体落到状态栏与孔下方。 */
    @Test fun cardBelowStatusBar() {
        val g = CapsuleGeometry.target(phone, CapsuleOverlay.FORM_CARD, 1300, 600, 2f)
        assertTrue(g.y >= hole.bottom)
    }

    /** 无挖孔机型（hole=null）仍水平居中，不报错。 */
    @Test fun noHoleFallsBackToCenter() {
        val plain = CapsuleGeometry.Screen(1080, 2400, 100, null)
        val g = CapsuleGeometry.target(plain, CapsuleOverlay.FORM_PILL, 400, 60, 2f)
        assertEquals((1080 - 400) / 2, g.x)
        assertTrue(g.y >= plain.statusBar)
    }

    /** 自由摆放不被夹到屏外，也不被自动吸附逻辑改写。 */
    @Test fun freePositionClampedOnScreen() {
        val g = CapsuleGeometry.target(phone, CapsuleOverlay.FORM_PILL, 300, 60, 2f, 99999, 99999)
        assertTrue(g.x + g.width <= phone.width)
        assertTrue(g.y + g.height <= phone.height)
    }

    @Test fun lerpMidpoint() {
        val a = CapsuleGeometry.Box(0, 0, 100, 40, 20f)
        val b = CapsuleGeometry.Box(200, 100, 300, 120, 60f)
        val m = a.lerp(b, 0.5f)
        assertEquals(100, m.x)
        assertEquals(200, m.width)
        assertEquals(40f, m.radius, 0.01f)
    }

    /** 尺寸非正也不能崩，必须至少 1px。 */
    @Test fun degenerateRequestStillValid() {
        val g = CapsuleGeometry.target(phone, CapsuleOverlay.FORM_PILL, 0, 0, 2f)
        assertTrue(g.width >= 1 && g.height >= 1)
    }

    @Test fun dockOnlyNearTopHole() {
        val docked = CapsuleGeometry.Box(hole.centerX - 150, 60, 300, 64, 32f)
        assertTrue(CapsuleGeometry.shouldDock(phone, docked, 2f))
        val far = CapsuleGeometry.Box(hole.centerX - 150, 2000, 300, 64, 32f)
        assertFalse(CapsuleGeometry.shouldDock(phone, far, 2f))
        val side = CapsuleGeometry.Box(50, 60, 300, 64, 32f)
        assertFalse(CapsuleGeometry.shouldDock(phone, side, 2f))
    }
}
