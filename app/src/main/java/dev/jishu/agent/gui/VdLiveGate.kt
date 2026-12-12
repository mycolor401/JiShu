package dev.jishu.agent.gui

import dev.jishu.agent.core.ToolRuntime
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * 虚拟屏 live 推帧的全局闸门。
 *
 * 为什么必须有：对话页小窗和虚拟屏页都会读同一块屏的 live 双缓冲。
 * 两页靠 tab 互斥，但「点小窗放大跳到虚拟屏页」的瞬间，旧页 onDispose 关推帧
 * 与新页 LaunchedEffect 开推帧会并发发生。若各自裸线程发 setLive，
 * 关命令后到就会把新页刚开的推帧关掉，新页永远停在「等待画面」。
 *
 * 这里把所有开关命令串行到单线程 executor，并用引用计数表示「还有几个消费者在看」：
 *  count > 0 → setLive(6,3)，count == 0 → setLive(0)。
 *  acquire 同步等命令结果（页面要靠它决定走 live 还是命令兜底），release 异步提交即可。
 */
object VdLiveGate {
    private const val FPS = 6
    private const val SCALE = 3

    private val consumers = AtomicInteger(0)
    private val exec = Executors.newSingleThreadExecutor { r ->
        Thread(r, "vd-live-gate").apply { isDaemon = true }
    }
    @Volatile private var fps = FPS
    @Volatile private var scale = SCALE

    /** 开始消费 live：引用计数+1，串行下发开命令，返回是否成功。 */
    fun acquire(rt: ToolRuntime, frames: Int = FPS, sample: Int = SCALE): Boolean {
        fps = frames
        scale = sample
        consumers.incrementAndGet()
        return try {
            // 必须显式 Callable：裸 lambda 会匹配到 submit(Runnable) 重载，
            // get() 返回 Any! 导致 Boolean 返回类型不匹配。
            exec.submit(java.util.concurrent.Callable { applyLocked(rt) }).get(5, TimeUnit.SECONDS)
        } catch (t: Throwable) {
            false
        }
    }

    /** 结束消费：引用计数-1，串行下发命令；只有归零才真正关推帧。 */
    fun release(rt: ToolRuntime) {
        consumers.updateAndGet { if (it > 0) it - 1 else 0 }
        exec.execute { applyLocked(rt) }
    }

    /** 关屏/销毁时的兜底：清空计数并关。正常页面退出用 release 即可。 */
    fun forceClose(rt: ToolRuntime) {
        consumers.set(0)
        exec.execute { applyLocked(rt) }
    }

    private fun applyLocked(rt: ToolRuntime): Boolean = runCatching {
        if (consumers.get() > 0) {
            VirtualDisplayControl.setLive(rt, fps, scale)
        } else {
            VirtualDisplayControl.setLive(rt, 0)
        }
    }.getOrDefault(false)
}
