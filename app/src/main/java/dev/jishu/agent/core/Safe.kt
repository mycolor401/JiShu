package dev.jishu.agent.core

/**
 * 静默失败的可见化包装。
 *
 * 背景：全项目散布上百处 `runCatching { ... }.getOrNull() / getOrDefault(...)`，
 * 失败被无声吞掉——工具失败后模型只看到「空结果」，用户只看到「没有数据」，
 * 事后翻 engine.log 一条线索都没有，只能靠复现碰运气。
 *
 * 约定（不是替换所有 runCatching，只用于「失败可接受、但必须留痕」的退化路径）：
 *  - `safe(tag, fallback) { }`：失败写一条 safe 日志，返回 fallback；
 *  - `safeOrNull(tag) { }`：失败写一条 safe 日志，返回 null；
 *  - 真正需要中断的错误继续用 throw（ToolError 等），不要用这里包。
 *
 * 两条硬约束：
 *  1. 记日志本身永不反噬主流程（内部再包一层 try，单元测试里 Log 是 stub 也不会炸）；
 *  2. 不吞 CancellationException —— 否则会破坏协程取消语义。
 */
object Safe {

    /** 日志写入的内部出口；外部只需用 top-level 的 safe / safeOrNull。 */
    @PublishedApi
    internal fun warn(tag: String, e: Throwable) {
        try {
            EngineLog.log("safe", "$tag FAILED ${e.javaClass.simpleName}: ${e.message}")
        } catch (_: Throwable) {
            // 未初始化 / 单测环境（android.util.Log 为 stub）时忽略，绝不能反噬主流程
        }
    }

    /** 取消异常要原样抛出，不能被当作「可退化失败」吞掉。 */
    @PublishedApi
    internal fun isCancellation(e: Throwable): Boolean =
        e is kotlinx.coroutines.CancellationException || e is InterruptedException
}

/** 失败可退化：记录 tag + 异常，返回 [fallback]。 */
inline fun <T> safe(tag: String, fallback: T, block: () -> T): T =
    try {
        block()
    } catch (e: Throwable) {
        if (Safe.isCancellation(e)) throw e
        Safe.warn(tag, e)
        fallback
    }

/** 失败可退化：记录 tag + 异常，返回 null。 */
inline fun <T> safeOrNull(tag: String, block: () -> T): T? =
    try {
        block()
    } catch (e: Throwable) {
        if (Safe.isCancellation(e)) throw e
        Safe.warn(tag, e)
        null
    }
