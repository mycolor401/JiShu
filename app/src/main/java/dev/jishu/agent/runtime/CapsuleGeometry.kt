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

    /**
     * 贴岛胶囊的横向排布（对称翼）。
     *
     * 为什么把这几个数抽出来算：胶囊长度是「图标 + 翼 + 隔离区 + 翼 + 外距」拼出来的，
     * 用户每一轮都在问「为什么这么长/怎么改短」，而这三个值散在 View 代码里没法测。
     * 抽成纯函数之后：
     *  - [wing] 取左右两翼里宽的那个，两翼补齐到等宽 → 隔离区正中 = 胶囊中心；
     *  - [anchor] 就是「隔离区中点距盒子左边多少像素」，直接喂给
     *    [target] 的 anchorInBox，让隔离区中点对准孔心；
     *  - 想收短只能动 [Pill.totalWidth] 的三个输入（iconSize / rightWing / gap / outer），
     *    每改一档都能立刻在单测里看到省了多少。
     */
    data class Pill(val wing: Int, val totalWidth: Int, val anchor: Int)

    fun dockedPill(iconSize: Int, rightWing: Int, gap: Int, outer: Int): Pill {
        val wing = maxOf(iconSize, rightWing)
        return Pill(
            wing = wing,
            totalWidth = outer * 2 + wing * 2 + gap,
            anchor = outer + wing + gap / 2,
        )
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
            // 胶囊按「隔离区中点」对齐孔心：anchorInBox 是那段留空在盒子内的 x。
            // 左右翼现在补成等宽（见 CapsuleOverlay.configurePill），此时 anchorInBox
            // 恰等于 w/2，结果与「盒子中心对孔心」一致；留着这个参数是为了将来翼宽
            // 若再变化（比如再加标题）仍能只改一处。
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
