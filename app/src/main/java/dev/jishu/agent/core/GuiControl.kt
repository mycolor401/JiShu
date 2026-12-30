package dev.jishu.agent.core

/**
 * GUI 控制权仲裁的纯逻辑（可 JVM 单测）。
 *
 * 为什么需要：所有「看屏幕/点屏幕」的工具共用同一块物理屏。两个会话并行时，
 * A 刚 ui_dump 拿到坐标、B 一个 tap 把页面翻走，A 再按旧坐标点下去就是误触
 * （我们实测踩过误点的坑）。所以 GUI 工具要互斥，且控制权一换，
 * 旧会话手里的坐标观察全部失效——必须重新观察再操作。
 *
 * 口径（借鉴 Eta 的 GUI 控制权）：
 *  - 只有 GUI 工具进这把锁（ui_dump / ui_find / ui_ocr / screenshot / ui_action / …），
 *    shell、文件、网络等工具的副作用隔离不在锁的范围内；
 *  - 会话换了控制权（另一个会话拿到锁）→ epoch +1 → 旧会话的观察记录作废；
 *  - 同一会话连续操作不换 epoch（否则每次 ui_action 后自己都没法接着干活）。
 */
object GuiControl {

    /** 需要 GUI 控制权的工具（看屏与操作屏的都算）。 */
    val GUI_TOOLS: Set<String> = setOf(
        "ui_dump", "ui_action", "ui_find", "ui_ocr", "screenshot",
        "ui_status", "ui_guide", "vdisplay",
    )

    /** 其中「产出可操作坐标」的观察类工具：执行完要记下 epoch。 */
    val OBSERVE_TOOLS: Set<String> = setOf("ui_dump", "ui_find", "ui_ocr", "screenshot")

    fun isGui(toolName: String): Boolean = toolName in GUI_TOOLS
    fun isObserve(toolName: String): Boolean = toolName in OBSERVE_TOOLS

    /**
     * 取得控制权后的 epoch 计算。
     * 持有者变了才 +1——同会话续跑不刷新 epoch，否则它自己刚拿到的坐标立刻作废。
     * @return 新的 (epoch, holder)
     */
    fun claim(epoch: Long, holder: Long, sessionId: Long): Pair<Long, Long> =
        if (holder == sessionId) epoch to holder else (epoch + 1) to sessionId

    /**
     * 观察是否已过时：本会话记下的 epoch 落后于当前 epoch 说明控制权被别的会话
     * 拿走又还回来了 —— 屏幕已经不是当初那份观察。
     * 没有观察记录（null）不算过时：不能因为「没按推荐顺序用工具」就拦住正常操作。
     */
    fun isStale(observedEpoch: Long?, currentEpoch: Long): Boolean =
        observedEpoch != null && observedEpoch < currentEpoch
}