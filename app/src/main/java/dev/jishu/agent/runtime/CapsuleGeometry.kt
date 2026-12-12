package dev.jishu.agent.runtime

import kotlin.math.abs
import kotlin.math.roundToInt

/** 纯几何计算：不依赖 View/WindowManager，坐标全部为当前显示器像素。 */
internal object CapsuleGeometry {
    data class Hole(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width get() = right - left
        val height get() = bottom - top
        val centerX get() = (left + right) / 2
    }
    data class Screen(val width: Int, val height: Int, val statusBar: Int, val hole: Hole? = null) {
        fun centeredHole(): Hole? = hole?.takeIf {
            width < height && it.width > 0 && it.height > 0 && it.top <= statusBar &&
                abs(it.centerX - width / 2) <= width / 10 && it.width < width / 3
        }
    }
    data class Box(val x: Int, val y: Int, val width: Int, val height: Int, val radius: Float) {
        fun lerp(to: Box, t: Float): Box {
            val p = t.coerceIn(0f, 1f)
            fun mix(a: Int, b: Int) = (a + (b - a) * p).roundToInt()
            return Box(mix(x, to.x), mix(y, to.y), mix(width, to.width).coerceAtLeast(1),
                mix(height, to.height).coerceAtLeast(1), radius + (to.radius - radius) * p)
        }
    }

    fun target(screen: Screen, form: Int, requestedWidth: Int, requestedHeight: Int,
               density: Float, freeX: Int? = null, freeY: Int? = null,
               anchorInBox: Int? = null): Box {
        fun dp(n: Int) = (n * density).roundToInt()
        val sw = screen.width.coerceAtLeast(1)
        val sh = screen.height.coerceAtLeast(1)
        val hole = screen.centeredHole()
        val free = freeX != null && freeY != null
        val minTop = if (!free && (form == 2 || hole == null)) {
            maxOf(screen.statusBar, screen.hole?.bottom ?: 0) + dp(8)
        } else 0
        val w = requestedWidth.coerceIn(1, sw)
        val h = requestedHeight.coerceIn(1, (sh - minTop - if (form == 2) dp(12) else 0).coerceAtLeast(1))
        val x = when {
            free -> freeX!!
            form == 0 && hole != null -> hole.right + dp(6)
            // 胶囊左右翼宽度天然不等（左边有图标+标题，右边只有计时），
            // 所以不能按「盒子中心对齐孔心」摆：那样中间隔离区会偏，文字压到镜头上。
            // anchorInBox 是「隔离区中点」在盒子内的 x，用它对齐孔心才是对的。
            form == 1 && hole != null -> hole.centerX - (anchorInBox ?: (w / 2))
            else -> (sw - w) / 2
        }.coerceIn(0, (sw - w).coerceAtLeast(0))
        val y = when {
            free -> freeY!!
            form == 2 || hole == null -> minTop
            else -> maxOf(screen.statusBar, hole?.bottom ?: 0) / 2 - h / 2
        }.coerceIn(0, (sh - h).coerceAtLeast(0))
        val r = if (form == 2) minOf(dp(26), h / 2).toFloat() else minOf(w, h) / 2f
        return Box(x, y, w, h, r)
    }

    /** 拖回顶部挖孔附近才吸附；不能把任意自由位置拉回去。 */
    fun shouldDock(screen: Screen, box: Box, density: Float): Boolean {
        val hole = screen.centeredHole() ?: return false
        return box.y <= maxOf(screen.statusBar, hole.bottom) + (12 * density).roundToInt() &&
            abs(box.x + box.width / 2 - hole.centerX) <= (64 * density).roundToInt()
    }
}
