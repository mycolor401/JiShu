package dev.jishu.agent.gui

import dev.jishu.agent.core.ToolRuntime
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 虚拟屏 live 推帧的全局闸门。
 *
 * 为什么必须有：对话页小窗和虚拟屏页都会读同一块屏的 live 双缓冲。
 * 两页靠 tab 互斥，但「点小窗放大跳到虚拟屏页」的瞬间，旧页 onDispose 关推帧
 * 与新页 LaunchedEffect 开推帧会并发发生。若各自裸线程发 setLive，
 * 关命令后到就会把新页刚开的推帧关掉，新页永远停在「等待画面」。
 *
 * 这里把所有开关命令串行到单线程 executor，并按「谁在看」登记需求：
 * 多个消费者同时在线时取**最高要求**（fps 取大、scale 取小），全走光才 setLive(0)。
 *
 * 【按消费者分档（2026-12-21，用户要求「开销保持、流畅度也保持、清晰度别太差」）】
 * 两个消费者的需求差得远，一刀切没法同时满足：
 *  - 虚拟屏页（[Consumer.PAGE]）是主战场：要看得清要跟手 → 8fps @ scale=2
 *    （720x1584，预览框按高度限到约 764x1680 像素，几乎是 1:1 不放大）；
 *  - 对话页小窗（[Consumer.THUMB]）只有 64x140dp 一条，看清个大概就够 →
 *    4fps @ scale=4（360x792，一帧 1.1MB，比原来 6fps@3 还省）。
 *
 * 实测（本机 1440x3168，后台持续滑动虚屏，top 采样 daemon 进程）：
 *   6fps  scale=3  → ~16% CPU   （改之前的档）
 *   8fps  scale=2  → ~17% CPU   ← 采用：开销基本不变，帧率 +33%、像素 +2.25 倍
 *  10fps  scale=2  → ~26% CPU   （多花 9 个点换 2 帧，不划算）
 *  12fps  scale=2  → ~38% CPU
 *  10fps  scale=4  → ~18% CPU   （糊，不采纳）
 * 也就是 CPU 主要跟着「每帧多少像素」走，不跟着 fps 走 ——
 * 所以要提清晰度、又要开销不涨，最省的位置是 8fps @ scale=2。
 *
 * 静止屏时 daemon 根本不产帧（OWN_CONTENT_ONLY 下 SurfaceFlinger 不合成），
 * 这些开销只在「画面真在变」时发生；页面一关闸门归零、一帧都不写。
 */
object VdLiveGate {

    /** 谁在看这块屏：决定 fps / scale 档位。 */
    enum class Consumer(val id: String, val fps: Int, val scale: Int) {
        /** 虚拟屏页的大预览：720x1584 @ 8fps，清晰度与开销的平衡点。 */
        PAGE("vd-page", fps = 8, scale = 2),

        /** 对话页的悬浮缩略图（64x140dp）：能看个轮廓就够，尽量省。 */
        THUMB("vd-thumb", fps = 4, scale = 4),

        /**
         * 缩略图被用户拉大之后（宽 ≥ [VdChatPreviewWidthHdDp]）升到这一档。
         *
         * 为什么不干脆给缩略图一直用 scale=2：64dp 的小窗（256px 宽）
         * 用 720 宽的帧纯属浪费 —— 一帧 4.5MB、4fps 就是 18MB/s 写盘换来看不见的细节。
         * 反过来窗拉到 200dp（800px）时 scale=4 的 360 宽图会被放大 2.2 倍，
         * 字全糊。所以按窗宽分两档，代价只跟着「用户真的把窗拉大了」走。
         *
         * fps 取 6（不是 8）：缩略图只是瞄一眼，6fps 已经够顺，
         * 而且它和 PAGE 同时在线时会被 maxOf/minOf 收敛成 PAGE 的 8fps@scale=2，不额外加价。
         */
        THUMB_HD("vd-thumb-hd", fps = 6, scale = 2),
    }

    /** owner id → 该消费者要的档位（同一 owner 只留一条） */
    private val active = ConcurrentHashMap<String, Consumer>()
    private val exec = Executors.newSingleThreadExecutor { r ->
        Thread(r, "vd-live-gate").apply { isDaemon = true }
    }

    /** 开始消费 live：登记需求并串行下发开命令，返回是否成功。 */
    fun acquire(rt: ToolRuntime, who: Consumer): Boolean {
        active[who.id] = who
        val ok = try {
            // 必须显式 Callable：裸 lambda 会匹配到 submit(Runnable) 重载，
            // get() 返回 Any! 导致 Boolean 返回类型不匹配。
            exec.submit(java.util.concurrent.Callable { applyLocked(rt) }).get(5, TimeUnit.SECONDS)
        } catch (t: Throwable) {
            false
        }
        if (!ok) {
            /*
             * 失败必须把登记撤回去。
             *
             * 调用方拿到 false 会把 held 置 false，之后不会再调 release ——
             * 登记留在表里就成了永远不会被摘掉的幽灵：以后没人看屏了
             * active 也非空，applyLocked 永远不会走 setLive(0)，daemon 会一直按
             * 帧率往闪存写帧。撤完再重算一次档位（可能还有别的消费者在）。
             */
            active.remove(who.id, who)
            exec.execute { applyLocked(rt) }
        }
        return ok
    }

    /** 结束消费：摘掉登记并串行下发命令；只有全走光才真正关推帧。 */
    fun release(rt: ToolRuntime, who: Consumer) {
        active.remove(who.id)
        exec.execute { applyLocked(rt) }
    }

    /** 关屏/销毁时的兜底：清空登记并关。正常页面退出用 release 即可。 */
    fun forceClose(rt: ToolRuntime) {
        active.clear()
        exec.execute { applyLocked(rt) }
    }

    private fun applyLocked(rt: ToolRuntime): Boolean = runCatching {
        val now = active.values.toList()
        if (now.isEmpty()) {
            VirtualDisplayControl.setLive(rt, 0)
        } else {
            // 多路同时在线取最高要求：fps 取最大、scale 取最小（= 最清晰）
            val fps = now.maxOf { it.fps }
            val scale = now.minOf { it.scale }
            VirtualDisplayControl.setLive(rt, fps, scale)
        }
    }.getOrDefault(false)
}
