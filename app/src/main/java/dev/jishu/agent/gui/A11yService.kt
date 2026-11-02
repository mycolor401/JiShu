package dev.jishu.agent.gui

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 机枢的「手」：读控件树 + 真手势注入。
 *
 * 这是本 App 的核心差异化能力 —— TaiXu 全库只有 4 个文件碰 AccessibilityService，
 * 动作动词也只有 tap/swipe/input/screenshot 几种；这里做成完整的可编排原语。
 */
class A11yService : AccessibilityService() {

    override fun onServiceConnected() {
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            currentPackage = event.packageName?.toString() ?: currentPackage
        }
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    // ---------------- 原语实现 ----------------

    fun dumpTree(maxNodes: Int): String {
        val root = rootInActiveWindow ?: return "（无法读取当前窗口：无障碍服务可能未连通）"
        val sb = StringBuilder()
        sb.append("package=").append(currentPackage.ifBlank { root.packageName?.toString() ?: "?" }).append('\n')
        var count = 0
        walk(root, 0, maxNodes, sb) { count++ }
        if (count >= maxNodes) sb.append("…（已达 $maxNodes 节点上限，可提高 max_nodes 或缩小范围）\n")
        return sb.toString()
    }

    private fun walk(n: AccessibilityNodeInfo, depth: Int, max: Int, sb: StringBuilder, inc: () -> Unit) {
        if (sb.length > 24000) return
        val line = describe(n, depth)
        if (line != null) {
            sb.append(line).append('\n')
            inc()
        }
        if (sb.length > 24000) return
        for (i in 0 until n.childCount) {
            val c = runCatching { n.getChild(i) }.getOrNull() ?: continue
            walk(c, depth + 1, max, sb, inc)
            if (sb.length > 24000) return
        }
    }

    private fun describe(n: AccessibilityNodeInfo, depth: Int): String? {
        val text = n.text?.toString()?.trim().orEmpty()
        val desc = n.contentDescription?.toString()?.trim().orEmpty()
        val hint = runCatching { n.hintText?.toString()?.trim().orEmpty() }.getOrDefault("")
        val id = n.viewIdResourceName?.substringAfterLast('/').orEmpty()
        val cls = n.className?.toString()?.substringAfterLast('.').orEmpty()
        val clickable = n.isClickable
        val editable = n.isEditable
        val scrollable = n.isScrollable
        val checkable = n.isCheckable

        val interesting = text.isNotEmpty() || desc.isNotEmpty() || hint.isNotEmpty() ||
                clickable || editable || scrollable || checkable
        if (!interesting) return null

        val b = Rect().also { n.getBoundsInScreen(it) }
        val cx = (b.left + b.right) / 2
        val cy = (b.top + b.bottom) / 2
        val sb = StringBuilder()
        sb.append("  ".repeat(minOf(depth, 12)))
        if (cls.isNotEmpty()) sb.append(cls)
        if (id.isNotEmpty()) sb.append('#').append(id)
        if (text.isNotEmpty()) sb.append(" text=\"").append(text.take(80)).append('"')
        if (desc.isNotEmpty()) sb.append(" desc=\"").append(desc.take(80)).append('"')
        if (hint.isNotEmpty()) sb.append(" hint=\"").append(hint.take(40)).append('"')
        val flags = buildList {
            if (clickable) add("click")
            if (editable) add("edit")
            if (scrollable) add("scroll")
            if (checkable) add(if (n.isChecked) "checked" else "checkable")
            if (!n.isEnabled) add("disabled")
        }
        if (flags.isNotEmpty()) sb.append(" [").append(flags.joinToString(",")).append(']')
        sb.append(" @(").append(cx).append(',').append(cy).append(')')
        return sb.toString()
    }

    /**
     * 按文本 / 资源 id / 描述定向查找控件，返回单行描述（含中心坐标）。
     * 比 ui_dump 拉全树省很多 token：模型知道要找什么时直接找，命中即返回。
     */
    fun findNodes(textNeedle: String, idNeedle: String, descNeedle: String, limit: Int = 10): List<String> {
        val root = rootInActiveWindow ?: return emptyList()
        val out = ArrayList<String>()
        fun walk(n: AccessibilityNodeInfo, depth: Int) {
            if (out.size >= limit || depth > 40) return
            val t = runCatching { n.text?.toString()?.trim().orEmpty() }.getOrDefault("")
            val d = runCatching { n.contentDescription?.toString()?.trim().orEmpty() }.getOrDefault("")
            val i = runCatching { n.viewIdResourceName.orEmpty() }.getOrDefault("")
            val hit = (textNeedle.isNotBlank() && t.contains(textNeedle, ignoreCase = true)) ||
                    (idNeedle.isNotBlank() && i.contains(idNeedle, ignoreCase = true)) ||
                    (descNeedle.isNotBlank() && d.contains(descNeedle, ignoreCase = true))
            if (hit) runCatching { out.add(flat(n)) }
            for (k in 0 until n.childCount) {
                val c = runCatching { n.getChild(k) }.getOrNull() ?: continue
                walk(c, depth + 1)
            }
        }
        runCatching { walk(root, 0) }
        return out
    }

    /** 单行描述：类型#id text="" desc="" [click,edit] @(cx,cy) */
    private fun flat(n: AccessibilityNodeInfo): String {
        val cls = n.className?.toString()?.substringAfterLast('.').orEmpty()
        val id = n.viewIdResourceName?.substringAfterLast('/').orEmpty()
        val text = n.text?.toString()?.trim().orEmpty()
        val desc = n.contentDescription?.toString()?.trim().orEmpty()
        val b = Rect().also { n.getBoundsInScreen(it) }
        val sb = StringBuilder()
        if (cls.isNotEmpty()) sb.append(cls)
        if (id.isNotEmpty()) sb.append('#').append(id)
        if (text.isNotEmpty()) sb.append(" text=\"").append(text.take(120)).append('"')
        if (desc.isNotEmpty()) sb.append(" desc=\"").append(desc.take(120)).append('"')
        val flags = buildList {
            if (n.isClickable) add("click")
            if (n.isEditable) add("edit")
            if (n.isScrollable) add("scroll")
            if (n.isCheckable) add(if (n.isChecked) "checked" else "checkable")
            if (!n.isEnabled) add("disabled")
        }
        if (flags.isNotEmpty()) sb.append(" [").append(flags.joinToString(",")).append(']')
        sb.append(" @(").append((b.left + b.right) / 2).append(',').append((b.top + b.bottom) / 2).append(')')
        return sb.toString()
    }

    /** 当前窗口包名（用于判断"还在不在目标应用里"）。 */
    fun currentWindowPackage(): String {
        val root = rootInActiveWindow ?: return currentPackage
        return root.packageName?.toString() ?: currentPackage
    }

    private fun findFirst(predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        val root = rootInActiveWindow ?: return null
        return search(root, predicate, 0)
    }

    private fun search(n: AccessibilityNodeInfo, p: (AccessibilityNodeInfo) -> Boolean, depth: Int): AccessibilityNodeInfo? {
        if (depth > 40) return null
        if (p(n)) return n
        for (i in 0 until n.childCount) {
            val c = runCatching { n.getChild(i) }.getOrNull() ?: continue
            search(c, p, depth + 1)?.let { return it }
        }
        return null
    }

    fun clickByText(needle: String): String {
        val n = findFirst { node ->
            node.isClickable && (
                node.text?.toString()?.contains(needle, ignoreCase = true) == true ||
                node.contentDescription?.toString()?.contains(needle, ignoreCase = true) == true
            )
        } ?: findFirst { node ->
            node.text?.toString()?.contains(needle, ignoreCase = true) == true ||
            node.contentDescription?.toString()?.contains(needle, ignoreCase = true) == true
        } ?: return "未找到包含「$needle」的控件"
        return clickNodeLabelled(n, needle)
    }

    fun clickById(idNeedle: String): String {
        val n = findFirst { it.viewIdResourceName?.contains(idNeedle, ignoreCase = true) == true }
            ?: return "未找到 id 含「$idNeedle」的控件"
        return clickNodeLabelled(n, idNeedle.substringAfterLast('/'))
    }

    fun clickByDesc(descNeedle: String): String {
        val n = findFirst { it.contentDescription?.toString()?.contains(descNeedle, ignoreCase = true) == true }
            ?: return "未找到 desc 含「$descNeedle」的控件"
        return clickNodeLabelled(n, descNeedle)
    }

    /**
     * 点击并按「用户能看懂」的方式回填标签。
     * 命中的往往是列表项里的 TextView（本身不可点），真正被点的是它的父容器，
     * 父容器没有 text，直接沿用 performClickSmart 的文案会退化成「已点击：控件」。
     */
    private fun clickNodeLabelled(n: AccessibilityNodeInfo, fallback: String): String {
        val label = n.text?.toString()?.trim()?.take(40)?.takeIf { it.isNotEmpty() }
            ?: n.contentDescription?.toString()?.trim()?.take(40)?.takeIf { it.isNotEmpty() }
            ?: fallback
        val r = performClickSmart(n)
        return if (r.startsWith("已点击")) "已点击「$label」" else "点击「$label」未成功：$r"
    }

    private fun performClickSmart(n: AccessibilityNodeInfo): String {
        var cur: AccessibilityNodeInfo? = n
        var hop = 0
        while (cur != null && hop < 5) {
            if (cur.isClickable && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                val label = cur.text?.toString() ?: cur.contentDescription?.toString()
                    ?: cur.viewIdResourceName?.substringAfterLast('/') ?: "控件"
                return "已点击：$label"
            }
            cur = cur.parent
            hop++
        }
        // 回退：按坐标手势点击
        val b = Rect().also { n.getBoundsInScreen(it) }
        if (b.isEmpty) return "控件不可点击且无有效坐标"
        val r = tap((b.left + b.right) / 2f, (b.top + b.bottom) / 2f)
        return "已按坐标点击 (${(b.left + b.right) / 2},${(b.top + b.bottom) / 2})；$r"
    }

    fun inputText(text: String): String {
        val focused = findFirst { it.isEditable && it.isFocused }
            ?: findFirst { it.isEditable }
            ?: return "当前界面没有可编辑输入框"
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return if (focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
            "已输入 ${text.length} 个字符"
        } else {
            // 回退：聚焦后逐字粘贴不可行，直接报错让 Agent 换策略
            "ACTION_SET_TEXT 被拒绝（该输入框可能不支持直接设置文本）"
        }
    }

    fun tap(x: Float, y: Float): String {
        val path = Path().apply { moveTo(x, y) }
        return dispatchGesture(
            GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0, 60))
                .build(),
            null, null
        ).let { if (it) "已点击 ($x,$y)" else "手势注入失败（未授予手势权限？）" }
    }

    fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long = 300): String {
        val path = Path().apply { moveTo(x1, y1); lineTo(x2, y2) }
        return dispatchGesture(
            GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs.coerceIn(60, 3000)))
                .build(),
            null, null
        ).let { if (it) "已滑动 ($x1,$y1)→($x2,$y2)" else "手势注入失败" }
    }

    fun global(action: String): String = when (action.lowercase()) {
        "back" -> performGlobalAction(GLOBAL_ACTION_BACK).let { if (it) "已返回" else "返回失败" }
        "home" -> performGlobalAction(GLOBAL_ACTION_HOME).let { if (it) "已回桌面" else "失败" }
        "recents" -> performGlobalAction(GLOBAL_ACTION_RECENTS).let { if (it) "已打开最近任务" else "失败" }
        "notifications" -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS).let { if (it) "已下拉通知栏" else "失败" }
        "lock" -> performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN).let { if (it) "已锁屏" else "失败" }
        else -> "未知全局动作：$action"
    }

    /** 真正的长按：单个笔画持续 800ms */
    fun longPress(x: Float, y: Float, ms: Long = 800): String {
        val path = Path().apply { moveTo(x, y) }
        return dispatchGesture(
            GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0, ms.coerceIn(300, 5000)))
                .build(),
            null, null
        ).let { if (it) "已长按 ($x,$y) ${ms}ms" else "手势注入失败" }
    }

    /** 启动应用：优先用 launch intent，退化为 monkey（monkey 在部分 ROM 被禁，故优先前者） */
    fun launchApp(pkg: String): String {
        val pm = packageManager
        val intent = pm.getLaunchIntentForPackage(pkg)
            ?: return "无法启动 $pkg：未找到启动入口（包名是否正确？应用是否已安装？）"
        intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            startActivity(intent)
            "已启动 $pkg"
        } catch (e: Exception) {
            "启动失败：${e.message}"
        }
    }

    /**
     * 截屏：优先用无障碍截图（API 30+，无需 root）。
     * 失败返回 false，由调用方回退到 screencap。
     */
    @android.annotation.TargetApi(Build.VERSION_CODES.R)
    fun captureScreen(file: File, timeoutMs: Long = 4000L): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        val latch = CountDownLatch(1)
        val ok = java.util.concurrent.atomic.AtomicBoolean(false)
        val started = runCatching {
            takeScreenshot(
                android.view.Display.DEFAULT_DISPLAY,
                mainExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(result: ScreenshotResult) {
                        try {
                            val hw = result.hardwareBuffer
                            val bmp = Bitmap.wrapHardwareBuffer(hw, result.colorSpace)
                            if (bmp != null) {
                                val soft = bmp.copy(Bitmap.Config.ARGB_8888, false)
                                bmp.recycle()
                                file.parentFile?.mkdirs()
                                FileOutputStream(file).use { soft.compress(Bitmap.CompressFormat.PNG, 100, it) }
                                soft.recycle()
                                ok.set(file.length() > 0L)
                            }
                            hw.close()
                        } catch (t: Throwable) {
                            ok.set(false)
                        } finally {
                            latch.countDown()
                        }
                    }

                    override fun onFailure(errorCode: Int) {
                        latch.countDown()
                    }
                },
            )
        }.isSuccess
        if (!started) return false
        latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        return ok.get()
    }

    fun currentPkg(): String = currentPackage

    /** 三态：设置里没启用 / 启用但服务还没连上 / 真能用。 */
    enum class State { OFF, ENABLED, CONNECTED }

    companion object {
        @Volatile
        var instance: A11yService? = null
            private set

        @Volatile
        var currentPackage: String = ""

        /**
         * 服务实例是否已经连上（最严格的一档）。
         *
         * 供 systemPrompt 与权限引导判断当前能否操作界面：服务没连上时，
         * 界面类工具调用必然失败，提示语要引导用户去开启。
         */
        fun ready(): Boolean = instance != null

        fun state(ctx: Context): State {
            if (instance != null) return State.CONNECTED
            val am = ctx.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
                ?: return State.OFF
            val enabled = am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                .any { it.resolveInfo?.serviceInfo?.packageName == ctx.packageName }
            return if (enabled) State.ENABLED else State.OFF
        }

        fun ready(ctx: Context): Boolean = state(ctx) == State.CONNECTED
    }
}
