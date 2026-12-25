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
        // 悬浮胶囊要借这个服务的 WindowManager 才能拿到 TYPE_ACCESSIBILITY_OVERLAY：
        // 普通悬浮窗在状态栏下面，画上去看得见、点不动。连上后立刻让胶囊切宿主重挂，
        // 断掉时同理退回普通悬浮窗（在 onDestroy 里），两步都不轮询。
        runCatching { dev.jishu.agent.runtime.CapsuleOverlay.onAccessibilityHostChanged() }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return
        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ->
                currentPackage = event.packageName?.toString() ?: currentPackage
            // TYPE_VIEW_CLICKED 只在脚本 wait_for(package_is=...) 想尽快感知
            // 「点了之后跳到哪个应用」时有用；其余事件类型一律不再订阅。
            AccessibilityEvent.TYPE_VIEW_CLICKED ->
                event.packageName?.toString()?.let { if (it != currentPackage) currentPackage = it }
        }
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        if (instance === this) instance = null
        // 服务没了，无障碍 overlay 的 token 也就失效：让胶囊退回普通悬浮窗，
        // 否则会留下一个已经无法接收触摸、却还画在状态栏上的窗口。
        runCatching { dev.jishu.agent.runtime.CapsuleOverlay.onAccessibilityHostChanged() }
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

    /** 某块屏上的窗口根节点；displayId=0 走 active window，其它屏从 getWindowsOnAllDisplays 里找。 */
    fun rootOnDisplay(displayId: Int): AccessibilityNodeInfo? {
        if (displayId == android.view.Display.DEFAULT_DISPLAY) {
            return rootInActiveWindow
        }
        val perDisplay = runCatching { getWindowsOnAllDisplays() }.getOrNull() ?: return null
        for (i in 0 until perDisplay.size()) {
            if (perDisplay.keyAt(i) != displayId) continue
            val list = perDisplay.valueAt(i) ?: continue
            // 取最后一个有 root 的窗口：虚拟屏上通常是单任务，最后一个是最新打开的那个
            for (j in list.indices.reversed()) {
                val r = runCatching { list[j].root }.getOrNull()
                if (r != null) return r
            }
        }
        return null
    }

    private fun findFirst(predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        val root = rootInActiveWindow ?: return null
        return search(root, predicate, 0)
    }

    /** 在指定屏上查找；主屏等价于 findFirst。 */
    private fun findFirstOn(displayId: Int, predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (displayId == android.view.Display.DEFAULT_DISPLAY) return findFirst(predicate)
        val root = rootOnDisplay(displayId) ?: return null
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

    fun clickByText(needle: String): String = clickByTextOn(android.view.Display.DEFAULT_DISPLAY, needle)

    fun clickById(idNeedle: String): String = clickByIdOn(android.view.Display.DEFAULT_DISPLAY, idNeedle)

    fun clickByDesc(descNeedle: String): String = clickByDescOn(android.view.Display.DEFAULT_DISPLAY, descNeedle)

    /** 在指定屏上按文本点击（虚拟屏同样可用：PUBLIC VD 的节点是有效的）。 */
    fun clickByTextOn(displayId: Int, needle: String): String {
        val n = findFirstOn(displayId) { node ->
            node.isClickable && (
                node.text?.toString()?.contains(needle, ignoreCase = true) == true ||
                node.contentDescription?.toString()?.contains(needle, ignoreCase = true) == true
            )
        } ?: findFirstOn(displayId) { node ->
            node.text?.toString()?.contains(needle, ignoreCase = true) == true ||
            node.contentDescription?.toString()?.contains(needle, ignoreCase = true) == true
        } ?: return "未找到包含「$needle」的控件"
        return clickNodeLabelled(n, needle)
    }

    fun clickByIdOn(displayId: Int, idNeedle: String): String {
        val n = findFirstOn(displayId) { it.viewIdResourceName?.contains(idNeedle, ignoreCase = true) == true }
            ?: return "未找到 id 含「$idNeedle」的控件"
        return clickNodeLabelled(n, idNeedle.substringAfterLast('/'))
    }

    fun clickByDescOn(displayId: Int, descNeedle: String): String {
        val n = findFirstOn(displayId) { it.contentDescription?.toString()?.contains(descNeedle, ignoreCase = true) == true }
            ?: return "未找到 desc 含「$descNeedle」的控件"
        return clickNodeLabelled(n, descNeedle)
    }

    /** 在指定屏的输入框里写入文本。 */
    fun inputTextOn(displayId: Int, text: String): String {
        val focused = findFirstOn(displayId) { it.isEditable && it.isFocused }
            ?: findFirstOn(displayId) { it.isEditable }
            ?: return "当前界面没有可编辑输入框"
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return if (focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
            "已输入 ${text.length} 个字符"
        } else {
            "ACTION_SET_TEXT 被拒绝（该输入框可能不支持直接设置文本）"
        }
    }

    /** 在指定屏上按条件查控件。 */
    fun findNodesOn(displayId: Int, textNeedle: String, idNeedle: String, descNeedle: String, limit: Int = 10): List<String> {
        val root = rootOnDisplay(displayId) ?: return emptyList()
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

    /**
     * 启动应用：只用 launch intent。
     * 这里不走 monkey 兜底——实测 `monkey -p X -c LAUNCHER 1` 注入的事件会让 WindowManager
     * 认为用户旋转了屏幕，系统随之把 accelerometer_rotation 写成 1（自动旋转被打开）。
     */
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
    fun captureScreen(
        file: File,
        displayId: Int = android.view.Display.DEFAULT_DISPLAY,
        timeoutMs: Long = 4000L,
    ): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        val latch = CountDownLatch(1)
        val ok = java.util.concurrent.atomic.AtomicBoolean(false)
        val started = runCatching {
            takeScreenshot(
                displayId,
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

    /**
     * 按 displayId 读控件树（虚拟屏支持）。
     *
     * 主屏直接走 rootInActiveWindow；其它屏从 getWindows() 里按 window.displayId 匹配。
     * 依赖 a11y_service.xml 的 flagRetrieveInteractiveWindows。
     */
    fun dumpTreeOnDisplay(displayId: Int, maxNodes: Int): String {
        if (displayId == android.view.Display.DEFAULT_DISPLAY) return dumpTree(maxNodes)
        val wins = allWindows()
        val win = wins.firstOrNull { it.displayId == displayId }
            ?: return "（displayId=$displayId 上当前没有窗口，所以读不到控件树。" +
                    "getWindowsOnAllDisplays 共 ${wins.size} 个窗口，" +
                    "所属屏幕依次为 ${wins.joinToString(",") { it.displayId.toString() }}。\n" +
                    "最常见的原因很简单：这块屏上还没启动任何应用（空屏没有窗口）。" +
                    "先用 vdisplay launch package=… 或 ui_action open_app 在 display_id=$displayId 上起一个应用。" +
                    "实测同一块屏起了应用之后就能读到完整控件树，所以这**不是**无障碍没监听该屏。）"
        val root = runCatching { win.root }.getOrNull()
            ?: return "（displayId=$displayId 的窗口存在但 root=null：该窗口可能不可交互或内容尚未就绪，稍等再试。）"
        val sb = StringBuilder()
        sb.append("package=").append(root.packageName?.toString() ?: "?").append(" displayId=").append(displayId).append('\n')
        var count = 0
        walk(root, 0, maxNodes, sb) { count++ }
        if (count >= maxNodes) sb.append("…（已达 $maxNodes 节点上限）\n")
        return sb.toString()
    }

    /** 所有屏幕上的窗口；取不到（系统只为 display 0 注册 observer）时退回当前屏。 */
    private fun allWindows(): List<android.view.accessibility.AccessibilityWindowInfo> {
        val perDisplay = runCatching { getWindowsOnAllDisplays() }
            .onFailure { lastWindowsError = "${it.javaClass.simpleName}: ${it.message}" }
            .getOrNull()
        if (perDisplay != null && perDisplay.size() > 0) {
            val out = ArrayList<android.view.accessibility.AccessibilityWindowInfo>()
            for (i in 0 until perDisplay.size()) {
                val list = perDisplay.valueAt(i) ?: continue
                out.addAll(list)
            }
            if (out.isNotEmpty()) return out
        }
        return runCatching { windows }.getOrNull().orEmpty()
    }

    /** 列出当前无障碍能看到的窗口及其所属屏幕，用于诊断虚拟屏是否被监听。 */
    fun listWindows(): String {
        val sb = StringBuilder()
        val perDisplay = runCatching { getWindowsOnAllDisplays() }
            .onFailure { sb.append("getWindowsOnAllDisplays 失败：${it.javaClass.simpleName}: ${it.message}\n") }
            .getOrNull()
        if (perDisplay != null) {
            val ids = (0 until perDisplay.size()).map { perDisplay.keyAt(it) }
            sb.append("getWindowsOnAllDisplays 返回 ${ids.size} 个屏幕：")
                .append(ids.sorted().joinToString(",")).append('\n')
            for (idx in 0 until perDisplay.size()) {
                val d = perDisplay.keyAt(idx)
                val list = perDisplay.valueAt(idx) ?: continue
                sb.append("displayId=").append(d).append(" 窗口数=").append(list.size).append('\n')
                list.forEachIndexed { i, w ->
                    val pkg = runCatching { w.root?.packageName?.toString() }.getOrNull() ?: "?"
                    sb.append("  ").append(i + 1).append(". type=").append(w.type)
                        .append(" pkg=").append(pkg)
                        .append('\n')
                }
            }
        }
        val flat = runCatching { windows }.getOrNull().orEmpty()
        sb.append("windows 属性: ${flat.size} 个，displayId=")
            .append(flat.joinToString(",") { it.displayId.toString() })
        if (lastWindowsError.isNotBlank()) sb.append("\n最近一次 allWindows 失败：").append(lastWindowsError)
        return sb.toString().trimEnd()
    }

    private var lastWindowsError: String = ""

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

        /**
         * 三源判定服务状态。
         *
         * 原先只看两处：[instance]（服务已 bind 到本进程）与
         * getEnabledAccessibilityServiceList（系统**此刻**已 bind 的服务）。
         * 后者的坑：它查的是「现在连着的」，不是「设置里勾了的」。
         * 服务被系统回收后设置项通常还勾着，但这个列表已经空了，
         * 于是 UI 报「无障碍未开启」——用户去系统设置页翻一圈什么也找不到，这就是「有时候显示没开」。
         *
         * 第三源 Settings.Secure.enabled_accessibility_services 直接读设置项本身，
         * 不受 bind 状态影响，能把「用户没开」与「开了但被回收」区分开：
         * 后者报 ENABLED，UI 据此提示「唤醒」而不是「去开启」。
         */
        fun state(ctx: Context): State {
            if (instance != null) return State.CONNECTED
            val am = ctx.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
            val bound = am?.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                ?.any { it.resolveInfo?.serviceInfo?.packageName == ctx.packageName } == true
            if (bound) return State.ENABLED
            val enabled = runCatching {
                android.provider.Settings.Secure.getString(
                    ctx.contentResolver,
                    android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                )
            }.getOrNull()?.contains(ctx.packageName) == true
            return if (enabled) State.ENABLED else State.OFF
        }

        fun ready(ctx: Context): Boolean = state(ctx) == State.CONNECTED
    }
}
