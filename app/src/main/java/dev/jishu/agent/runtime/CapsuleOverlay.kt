package dev.jishu.agent.runtime

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.SystemClock
import android.view.WindowInsets
import android.view.animation.PathInterpolator
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import dev.jishu.agent.MainActivity
import dev.jishu.agent.core.CapsuleBus
import dev.jishu.agent.core.Safe
import dev.jishu.agent.ui.Perms

/**
 * 顶部悬浮胶囊：机枢不在前台时，把「我正在干什么」显示在状态栏胶囊槽里。
 *
 * 形态对齐系统流体云（实测本机手电筒/热点卡片）：
 *  - 收起：状态栏中间一颗黑胶囊，左侧圆底图标 + 短标题 + 计时；宽度随确定性进度伸缩；
 *  - 点开：展开成下方的大卡片，图标 + 大标题 + 副标题 + **步骤流** + 操作按钮。
 *
 * 为什么不是真流体云：ColorOS 的卡片由 pantanal UMS 按 serviceId 下发，
 * serviceId 必须在该系统组件白名单内；SystemUI 绑定卡片服务还要
 * signature|privileged 的 com.oplus.seedlingservice.permission.BASE_SERVICE。
 * 第三方 App 编译期拿不到那套 SDK、运行期也过不了权限。
 * （实测直接写 system.fluid_seeding_notification 映射表同样无效。）
 * 所以这里用 TYPE_APPLICATION_OVERLAY 自绘同形界面，位置、圆角、配色都对齐系统卡片。
 *
 * 只在「有任务在跑 + 应用不在前台 + 用户没关开关」三条同时成立时显示。
 */
object CapsuleOverlay : CapsuleBus.Listener {

    private val main = Handler(Looper.getMainLooper())

    private var wm: WindowManager? = null
    private var root: LinearLayout? = null

    /* ---------- 窗口宿主 / 屏幕几何 ---------- */
    private var baseContext: Context? = null
    /** 当前承载窗口的无障碍服务实例；null 表示退回普通悬浮窗 */
    private var accessibilityHost: dev.jishu.agent.gui.A11yService? = null
    /**
     * 窗口类型。
     *
     * 这不是可随便换的样式选项，而是「能不能点」的前提：实测本机
     * TYPE_APPLICATION_OVERLAY(2038) mBaseLayer=111000，状态栏(2000)=151000，
     * 普通悬浮窗排在状态栏**下面**——画到胶囊槽位置会看着像在、触摸全被状态栏吃掉。
     * TYPE_ACCESSIBILITY_OVERLAY(2032) 是 631000，压在状态栏之上，才真的点在岛上。
     */
    private var windowType = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
    private var screen = CapsuleGeometry.Screen(1, 1, 0)
    private var boxGeometry: CapsuleGeometry.Box? = null
    private var displayManager: DisplayManager? = null
    private var overlayDisplayId = android.view.Display.DEFAULT_DISPLAY

    /* ---------- 形变动画 ---------- */
    private var morph: ValueAnimator? = null
    /** 动画代次：连点时让旧动画的收尾回调失效，不会覆盖新状态 */
    private var morphGeneration = 0L
    private var contentSnapshot: BitmapDrawable? = null
    private var hiding = false
    private var shadeRequested = false
    private var pillGap: View? = null
    private var pillGeometryTitle = ""
    /** 贴岛胶囊里「隔离区中点」距盒子左边的像素；非对称布局靠它对准孔心 */
    private var dockedAnchor = 0

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (displayId != overlayDisplayId) return
            // 隐藏时也要刷新几何：旋转/折叠多半发生在胶囊不在屏上时，
            // 只在可见时刷新，下次 show() 会拿旧 screen 尺寸/挖孔排版。
            main.post {
                val changed = refreshScreen()
                if (changed && root?.parent != null && shouldShow()) relayoutNow()
            }
        }
    }

    // 收起态控件
    private var pillRow: LinearLayout? = null
    private var pillIcon: TextView? = null
    private var pillText: TextView? = null
    private var pillTime: TextView? = null

    /**
     * 贴岛时把左翼补到与右翼（计时）等宽的空白（放在图标之后、隔离区之前）。
     *
     * 右翼是固定字宽的计时，左翼只剩一个 16dp 图标；不等宽的话隔离区会被推偏、
     * 胶囊看着不以挖孔为中心。补成对称翼之后胶囊中心 = 孔心。
     */
    private var pillLeftPad: View? = null

    /** 圆点形态：只有一颗球，里面一个字符 */
    private var dotBox: LinearLayout? = null
    private var dotIcon: TextView? = null
    /**
     * 胶囊/卡片的背景 drawable（圆角面板 + 底部进度线）。
     *
     * 进度线画在这张 drawable 里、不做成子 View：窗口是 WRAP_CONTENT，
     * 任何参与布局的子 View 都会把胶囊撑宽（见 build() 里的注释）。
     */
    private var panelDrawable: PanelDrawable? = null

    // 展开态控件
    private var cardBox: LinearLayout? = null
    private var cardIcon: TextView? = null
    private var cardTitle: TextView? = null
    private var cardDetail: TextView? = null
    private var cardTime: TextView? = null
    private var cardStat: TextView? = null
    private var cardStop: TextView? = null

    /** 步骤流行容器 + 预建的行（复用，不按状态重建） */
    private var stepList: LinearLayout? = null
    private val stepRows = ArrayList<LinearLayout>()
    private var stepMore: TextView? = null

    private var ctx: Context? = null
    private var attached = false
    private var lastState = CapsuleBus.State()
    private var foreground = false

    /**
     * 当前形态：0 圆点 / 1 胶囊 / 2 卡片。
     *
     * 三态而不是原来的两态，是因为「收起」其实有两种意图：
     *  - 圆点：我只想让它安静待在角落，别挡视线，但也别消失
     *  - 胶囊：我要能一眼读出「在跑什么、跑了多久」
     *  - 卡片：我要看步骤明细
     * 原来只有后两种，用户想最小化就只能关掉整个悬浮窗。
     */
    private var form = FORM_PILL

    /** 卡片形态 = 原来说的「展开」。下面几十处判断问的都是「是不是大卡片」，保留这个名字 */
    private val expanded: Boolean get() = form == FORM_CARD

    /** 上一次布局时的形态：形态变了就得整窗重挂，否则触摸区域错位 */
    private var lastForm = -1

    /* ---------- 拖拽 ---------- */
    /** 窗口水平偏移（相对屏幕中线，可为负）。0 就是原来的居中 */
    private var winX = 0
    /** 窗口顶部偏移（px）。[NO_Y] 表示还没拖过，按形态取默认值 */
    private var winY = NO_Y

    /**
     * 用户自己选定的「静止形态」，任务结束时回到它。
     *
     * 与 [form] 分开是因为两者职责不同：form 是「此刻画成什么样」（任务结束会临时改），
     * savedForm 是「用户希望它平时长什么样」（只有点击/持久化会改）。
     * 混成一个字段的话，任务跑完那次回退会把用户的选择一起抹掉。
     */
    private var savedForm = FORM_PILL

    private var prefsRef: dev.jishu.agent.core.Prefs? = null

    /* ---------- 拖拽 / 点击判定 ----------
     * 用一个 OnTouchListener 同时做两件事：长按后拖动窗口、短按切换形态。
     * 为什么不用 setOnClickListener：拖动需要自己吃掉 DOWN/MOVE 序列，
     * 一旦 OnTouch 返回 true，click 就永远不会触发，两套机制不能共存。
     */
    private var downRawX = 0f
    private var downRawY = 0f
    private var downParamX = 0
    private var downParamY = 0
    private var dragging = false
    private var moved = false
    private val longPressDelay = android.view.ViewConfiguration.getLongPressTimeout().toLong()
    private val startDrag = Runnable {
        val v = root ?: return@Runnable
        if (v.parent == null) return@Runnable
        // 先固定当前动画几何再起拖：否则从中间态开始拖，窗口会先跳到动画终点。
        cancelMorph()
        val loc = IntArray(2)
        v.getLocationOnScreen(loc)
        downParamX = loc[0]
        downParamY = loc[1]
        winX = loc[0]
        winY = loc[1]
        dragging = true
        applyPosition()
        runCatching { v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS) }
    }

    /* ---------- 性能优化用的变更检测缓存 ----------
     * 状态回调一秒可能来好几次（Progress / ToolStarted / 工具内部进度），
     * 每次都重算文案、重建背景、跨进程重排版纯属浪费。这几项记住上次的值，
     * 没变就跳过对应的 UI 写入。
     */
    private var shapeApplied = -1
    private var lastTitle = ""
    private var lastDetail = ""
    private var lastTime = ""
    private var lastSteps: List<CapsuleBus.Step> = emptyList()

    /**
     * 秒表是否已经排进消息队列。
     *
     * **必须记这个标志**：旧代码在每次 onState 里都 `removeCallbacks(ticker)` +
     * `postDelayed(ticker, 1000)`——流式输出时状态事件每 40ms 来一次（setCounters），
     * 于是这个 1 秒的定时器永远被重排、永远轮不到执行，右侧时间就「不实时」了
     * （停在最后一次 show() 写下的那个数字）。
     * 改成「已排就不再重排」，只有 ticker 自己跑完才重新排下一次。
     */
    private var tickScheduled = false

    private val ticker = object : Runnable {
        override fun run() {
            tickScheduled = false
            val s = lastState
            if (!s.active) return
            // 每秒只动「时间」这一个 TextView：早先这里调的是 show()，
            // 那会把标题/图标/明细/百分比全重算一遍、重建 GradientDrawable、
            // 还额外走一次跨进程 updateViewLayout，等于主线程每秒一次无谓布局。
            val txt = elapsedText(s.startedAt)
            when (form) {
                FORM_CARD -> {
                    cardTime?.text = "已用 $txt"
                    // 展开态的「进行中」行要跟着跳秒，否则一行 RUNNING 挂 3 分钟看着像卡死。
                    refreshStepTimes()
                }
                FORM_PILL -> {
                    pillTime?.text = txt
                    lastTime = txt
                    // 计时宽度是固定预留的，跳秒不会改几何；这里只在真变了时补一次量。
                    if (morph == null && root?.parent != null && !dragging && !hiding) {
                        val c = ctx
                        if (c != null) {
                            val g = measureTarget(c)
                            if (g != boxGeometry) applyBox(g)
                        }
                    }
                }
                // 圆点形态不显示时间：32dp 里塞秒表会挤成一团，它就是个「还在跑」的信号
                else -> Unit
            }
            scheduleTick()
        }
    }

    /**
     * 排下一次跳秒。
     *
     * 对齐到整秒边界（差 1000 - (已过毫秒 % 1000)）而不是无脑 1000ms：
     * 否则刷新时刻会一点点漂，遇到状态事件密集时还会出现「同一秒跳两次」的抖动。
     */
    private fun scheduleTick() {
        if (tickScheduled) return
        val s = lastState
        if (!s.active) return
        val ms = (System.currentTimeMillis() - s.startedAt).coerceAtLeast(0)
        val delay = (1000 - (ms % 1000)).coerceIn(50, 1000)
        tickScheduled = true
        main.postDelayed(ticker, delay)
    }

    private fun cancelTick() {
        tickScheduled = false
        main.removeCallbacks(ticker)
    }

    /** 进程启动时调一次：注册监听 + 起 WindowManager 引用。重复调用安全。 */
    fun install(c: Context) {
        if (attached) return
        val app = c.applicationContext
        baseContext = app
        displayManager = app.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
        overlayDisplayId = android.view.Display.DEFAULT_DISPLAY
        selectWindowHost()
        displayManager?.registerDisplayListener(displayListener, main)
        // 恢复用户上次的形态与位置：他把它缩成圆点、拖到角落，是明确表达，
        // 下次开任务又鼓成居中胶囊，等于每次都无视他的摆放。
        prefsRef = runCatching { dev.jishu.agent.core.Prefs(c.applicationContext) }.getOrNull()
        prefsRef?.let { p ->
            val f = p.capsuleForm
            if (f in FORM_DOT..FORM_CARD) {
                form = f
                savedForm = f
            }
            if (p.capsuleY != -1) {
                winX = p.capsuleX
                winY = p.capsuleY
            }
        }
        CapsuleBus.addListener(this)
        attached = true
    }

    fun uninstall() {
        CapsuleBus.removeListener(this)
        attached = false
        displayManager?.unregisterDisplayListener(displayListener)
        main.post { hide() }
    }

    override fun onState(s: CapsuleBus.State) {
        main.post {
            val prev = lastState
            lastState = s
            // 任务结束就退回「上次记住的形态」。
            // 不再一律打回胶囊：用户如果特意缩成圆点，说明他要的就是那个安静的形态，
            // 每次任务一结束又鼓成胶囊，等于每次都在无视他的摆放。
            if (!s.active) form = savedForm

            val visible = shouldShow()
            if (!visible) {
                // 隐藏态直接短路：不看内容、不拼串、不碰 View。
                // 应用在前台时胶囊本该完全不可见，但状态事件仍会持续来（每轮进度、每个工具），
                // 早先这里每次都跑一遍完整 show()，等于在前台白干一堆无用的 UI 计算。
                if (root?.parent != null) hide()
                cancelTick()
                return@post
            }

            // 内容没变（例如同一工具的重复 update）就只走一次轻量刷新。
            val unchanged = prev.title == s.title &&
                prev.detail == s.detail &&
                prev.progress == s.progress &&
                prev.steps == s.steps &&
                root?.parent != null &&
                form == lastForm
            if (unchanged) {
                // 计数（token / 工具数）单独变化时不值得整卡重排，
                // 只重算底栏那一行文字就够了。
                if (prev.tokens != s.tokens || prev.tools != s.tools) refreshStat(s)
                // 计时器已在排就不重排（重排会把整秒定时器无限推后，时间就不走了）
                scheduleTick()
                return@post
            }

            show(s)
            scheduleTick()
        }
    }

    override fun onForeground(fg: Boolean) {
        main.post {
            foreground = fg
            if (shouldShow()) show(lastState) else hide()
        }
    }

    private fun shouldShow(): Boolean =
        attached && lastState.active && !foreground && CapsuleBus.enabled && canDraw()

    /**
     * 无障碍 overlay 不走 SYSTEM_ALERT_WINDOW，服务连着就允许画；
     * 否则仍需悬浮窗权限，此时窗口退回状态栏下方（不会假装能点在岛上）。
     */
    private fun canDraw(): Boolean {
        if (dev.jishu.agent.gui.A11yService.instance != null) return true
        val c = ctx ?: return false
        return runCatching { Perms.overlayOn(c) }.getOrDefault(false)
    }

    /* ---------------- 显示 / 隐藏 ---------------- */

    private fun show(s: CapsuleBus.State) {
        // 无障碍服务可能刚连上/刚断开：先对齐窗口宿主，再决定画在哪一层。
        selectWindowHost()
        val c = ctx ?: return
        if (wm == null) return
        if (!canDraw()) return
        // 重新上屏前对齐一次几何，兜住隐藏期间漏掉的旋转/折叠事件；
        // 已在屏上时不刷（状态回调很密，refreshScreen 要读 metrics）。
        if (root?.parent == null) refreshScreen()

        val v = root ?: build(c).also { root = it }

        // 只在「形状」真的变了的时候重建背景/内边距/可见性。
        // applyShape 会 new GradientDrawable + setPadding + 改子容器 visibility，
        // 每次状态回调都做一遍等于每秒几次无谓重绘。
        if (form != shapeApplied) {
            applyShape()
            shapeApplied = form
        }

        // 文案按「变了才写」更新：TextView.setText 内部会比对旧值，
        // 但拼串、iconOf 这类计算没必要每秒跑。
        val title = s.title
        if (title != lastTitle) {
            lastTitle = title
            // 这里就直接给出最终文案（贴岛 3 字 / 常态 5 字封顶），
            // 不能再让 configurePill 事后改一次——同一次刷新里改两回文字就是肉眼看到的「跳一下」。
            pillText?.text = pillTitleOf(title)
            cardTitle?.text = title
            val glyph = iconOf(title)
            cardIcon?.text = glyph
            // 圆点里也放同一个字形：用户缩放形态时看到的是同一件事，只是大小不同
            dotIcon?.text = glyph
            // 收起态胶囊的图标也随工具变（跑命令 ⌘ / 生图 图 / 编译 建 …）：
            // 之前只有卡片和圆点换字形，胶囊永远停在「枢」，等于把最有用的一格浪费了。
            pillIcon?.text = glyph
        }
        val detailText = detailOf(s)
        if (detailText != lastDetail) {
            lastDetail = detailText
            cardDetail?.text = detailText
        }
        val timeText = elapsedText(s.startedAt)
        if (timeText != lastTime) {
            lastTime = timeText
            if (expanded) cardTime?.text = "已用 $timeText" else pillTime?.text = timeText
        }
        // 步骤流：整表比较（data class ==），只有真变了才动 View
        if (s.steps != lastSteps) {
            lastSteps = s.steps
            renderSteps(s.steps)
        }
        refreshStat(s)
        renderProgress(s)

        val shapeSwitched = form != lastForm
        // 贴岛时标题要缩到 3 字，翼宽随文案变，必须在测量前定下来。
        if (form == FORM_PILL && (shapeSwitched || title != pillGeometryTitle)) configurePill(c)

        // 切换起点取屏幕真实几何；快照必须在切 visibility 之前抓，否则抓到的是空面板。
        val startBox = currentBox()
        val snapshot = if (shapeSwitched && v.parent != null) snapshotOf(v) else null
        if (shapeSwitched) cancelMorph()

        presentGeometry(startBox, snapshot, shapeSwitched)
        lastForm = form

        // 先取消上一次 hide() 的动画：否则「隐藏动画跑到一半又要显示」时，
        // hide 的 withEndAction 会把刚显示的视图移除，表现为闪一下就永久消失。
        if (hiding) {
            v.animate().cancel()
            hiding = false
            v.alpha = 1f
        }
        startPulse()
    }

    private fun hide() {
        val v = root ?: return
        if (v.parent == null) return
        cancelMorph()
        main.removeCallbacks(startDrag)
        dragging = false
        hiding = true
        v.animate().cancel()
        v.animate().alpha(0f).setDuration(150)
            .withEndAction {
                // 动画期间可能又进入「需要显示」的状态，此时不能撤视图
                if (shouldShow()) {
                    v.alpha = 1f
                    return@withEndAction
                }
                runCatching { wm?.removeView(v) }
                hiding = false
                boxGeometry = null
                lastForm = -1
                shapeApplied = -1
                v.alpha = 1f
                form = savedForm
            }
            .start()
        stopPulse()
        // 走 cancelTick：它会把 tickScheduled 一起复位，否则隐藏后再显示会误以为
        // 「定时器还排着」而不再重排，时间就永远停住。
        cancelTick()
    }

    /**
     * 窗口参数。
     *
     * 为什么全部改成「显式像素 + TOP|LEFT」：老实现靠
     * CENTER_HORIZONTAL(居中，x 是相对中线的偏移) 与 TOP|START(绝对) 两套坐标系切换，
     * 换 gravity 的那一刻要先把居中位置折算成绝对坐标，折算一错窗口就横跳；
     * 而动画期间每帧都必须给出确定的 x，容不下「这一帧用哪种语义」的分歧。
     * 现在只有一种语义：x/y 就是屏幕左上角像素，与 [CapsuleGeometry.Box] 完全一致。
     *
     * WRAP_CONTENT 也随之消失：窗口尺寸由 measureTarget 精确算出后写死，
     * 这样动画插值的宽度就是真实窗口宽度，不会出现「画得大、点得小」。
     */
    private fun layoutParams(c: Context, g: CapsuleGeometry.Box): WindowManager.LayoutParams =
        WindowManager.LayoutParams(
            g.width.coerceAtLeast(1),
            g.height.coerceAtLeast(1),
            windowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            android.graphics.PixelFormat.TRANSLUCENT,
        ).apply {
            title = "JiShu Capsule"
            // 固定 LEFT：RTL 下 START 会镜像，x 的含义会跟着变，动画就错位。
            gravity = Gravity.TOP or Gravity.LEFT
            x = g.x
            y = g.y
            if (Build.VERSION.SDK_INT >= 30) {
                // 允许画进挖孔区；同时清空 fit insets，否则系统会把窗口挤出状态栏。
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                setFitInsetsTypes(0)
            } else if (Build.VERSION.SDK_INT >= 28) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

    /**
     * 收起态是胶囊，展开态是卡片：同一个容器换圆角与内边距。只在形态变化时调一次。
     *
     * **底色两态统一**（COLOR_PANEL）。
     *
     * 上一版把胶囊调成 65% 不透明、卡片仍留 95% 不透明，结果点开/收起时
     * 背景色明显跳一下——这是用户直接看出来的「展开和缩小颜色不一样」。
     * 同一颗胶囊的两个形态本来就该是同一个材质，只是尺寸不同；
     * 尺寸变化已经够表达「展开了」，不需要再换一次颜色。
     */
    private fun applyShape() {
        val v = root ?: return
        val c = ctx ?: return
        panelDrawable?.let {
            // 贴岛时与系统胶囊一致用纯黑；离开状态栏回到半透明面板色。
            it.setFill(if (isDockedPill()) Color.BLACK else COLOR_PANEL)
            it.setExpanded(expanded)
            // 圆点形态是一个正圆：圆角必须等于半径，否则会看出「圆角方块」的方肩膀
            it.setCorner(if (form == FORM_DOT) dp(c, DOT_DP / 2).toFloat() else dp(c, 26).toFloat())
        }
        // 圆点是纯圆形，四周留白少；胶囊上下 5dp、底部留出进度线空间；卡片统一 18dp
        v.setPadding(
            when (form) {
                FORM_DOT -> dp(c, 0)
                FORM_CARD -> dp(c, 18)
                else -> dp(c, 5)
            },
            when (form) {
                FORM_DOT -> dp(c, 0)
                FORM_CARD -> dp(c, 18)
                else -> dp(c, 5)
            },
            when (form) {
                FORM_DOT -> dp(c, 0)
                FORM_CARD -> dp(c, 18)
                else -> dp(c, 10)
            },
            when (form) {
                FORM_DOT -> dp(c, 0)
                FORM_CARD -> dp(c, 18)
                else -> dp(c, 7)
            },
        )
        pillRow?.visibility = if (form == FORM_PILL) View.VISIBLE else View.GONE
        cardBox?.visibility = if (form == FORM_CARD) View.VISIBLE else View.GONE
        dotBox?.visibility = if (form == FORM_DOT) View.VISIBLE else View.GONE
        /*
         * 胶囊形态不再显示任务标题（用户明确要求：黑胶囊只留「左图标 + 右时间」）。
         *
         * 原来「图标 + 跑命令… + 26m3s」三段挤在状态栏中间，字数一多就撞系统图标，
         * 还得靠 configurePill 里那套「左翼右翼各自量宽、超宽先压标题」兜底。
         * 标题在卡片形态里是完整显示的，胶囊缩到最小时没必要再重复一份截断版。
         * 这里统一 GONE，由 configurePill 按「只有图标 + 计时」重算几何。
         */
        pillText?.visibility = View.GONE
        // 圆点在贴岛态缩到 26dp，字体与内边距必须一起缩，否则字被裁掉。
        if (form == FORM_DOT) {
            val d = dotDiameter(c)
            dotIcon?.layoutParams = LinearLayout.LayoutParams(d, d)
        }
        // 紧凑胶囊的三翼布局、贴岛底色都要在形态落定后再覆写一次 padding。
        if (form == FORM_PILL) configurePill(c)
        v.clipToOutline = true
    }

    /* ---------------- 拖拽 / 形态切换 ---------------- */

    /** 拖动中实时改窗口几何：只 updateViewLayout，绝不重挂（重挂会断输入序列）。 */
    private fun applyPosition() {
        val c = ctx ?: return
        if (root?.parent == null) return
        applyBox(measureTarget(c))
    }

    /**
     * 松手：只有拖回顶部挖孔附近才吸附归位，其余位置一律保留用户的摆放。
     *
     * 不做「任何位置都吸回顶部」——那等于用户每拖一次都被弹回去，
     * 比不能拖更烦。判定阈值在 [CapsuleGeometry.shouldDock] 里，可单测。
     */
    private fun persistPosition() {
        val c = ctx ?: return
        val g = currentBox() ?: return
        if (CapsuleGeometry.shouldDock(screen, g, c.resources.displayMetrics.density)) {
            winX = 0
            winY = NO_Y
            applyShape()
            shapeApplied = form
            presentGeometry(g, root?.let { snapshotOf(it) }, true)
        } else {
            winX = g.x
            winY = g.y
            applyPosition()
        }
        prefsRef?.let {
            it.capsuleX = winX
            it.capsuleY = if (winY == NO_Y) -1 else winY
        }
    }

    /**
     * 短按逐级切换：圆点 → 胶囊 → 卡片 → 圆点。
     *
     * 顺序是「从小到大再回到小」，这样连点三下必然回到起点，
     * 用户不需要记「现在在哪一档、要按几下」。
     */
    private fun cycleForm() {
        form = when (form) {
            FORM_DOT -> FORM_PILL
            FORM_PILL -> FORM_CARD
            else -> FORM_DOT
        }
        savedForm = form
        prefsRef?.capsuleForm = form
        // 卡片要占更多空间，居中才好看；拖过的位置保持不变
        shapeApplied = -1      // 强制下次 show() 重算形态
        show(lastState)
    }

    /* ---------------- 挖孔几何 / 可中断形变 / 状态栏触摸 ---------------- */

    /**
     * 选窗口宿主。
     *
     * 为什么必须换成 A11yService 的 WindowManager：实测 dumpsys window 里
     * 普通 TYPE_APPLICATION_OVERLAY(2038) 的 mBaseLayer=111000，状态栏(2000) 是
     * 151000 —— 普通悬浮窗**排在状态栏下面**，画到胶囊槽位置时看着像在，
     * 触摸却全被状态栏吃掉，表现就是「胶囊点不动」。
     * TYPE_ACCESSIBILITY_OVERLAY(2032) 的 mBaseLayer=631000，压在状态栏之上，
     * 而且无障碍 overlay 的输入不受状态栏遮挡，才真的能在岛上点。
     * 这个类型只能由已连接的无障碍服务上下文取得，普通应用 Context 造不出来，
     * 所以拿不到服务时老老实实退回 2038 并让胶囊待在状态栏下方 ——
     * 宁可少一个位置，也不给用户一个看得见点不动的假胶囊。
     */
    private fun selectWindowHost(): Boolean {
        val app = baseContext ?: return false
        val service = dev.jishu.agent.gui.A11yService.instance
        if (ctx != null && accessibilityHost === service) return false
        val old = root
        cancelMorph()
        old?.animate()?.cancel()
        if (old?.parent != null) runCatching { wm?.removeViewImmediate(old) }
        // 视图的 context 与目标 WindowManager 必须同源：换宿主就整棵树重建，
        // 把一个 A 上下文 inflate 的 View 塞进 B 上下文的 WM 属于越界行为。
        root = null
        // stepRows 指向旧树的行：不清的话 build() 往后追加新行，
        // renderSteps 按下标写进已脱离窗口的旧行，新卡片步骤流永远空白。
        stepRows.clear()
        boxGeometry = null
        lastTitle = ""
        lastDetail = ""
        lastTime = ""
        lastSteps = emptyList()
        lastForm = -1
        shapeApplied = -1
        hiding = false
        accessibilityHost = service
        windowType = if (service != null) WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
            else WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        val display = displayManager?.getDisplay(overlayDisplayId)
        ctx = service ?: if (Build.VERSION.SDK_INT >= 30 && display != null) runCatching {
            app.createDisplayContext(display).createWindowContext(windowType, null)
        }.getOrDefault(app) else app
        wm = ctx!!.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        refreshScreen()
        return true
    }

    /** 无障碍服务连上/断掉时调：只重挂窗口，不碰任务状态与开关。 */
    fun onAccessibilityHostChanged() {
        main.post {
            if (!attached) return@post
            selectWindowHost()
            if (shouldShow()) show(lastState) else hide()
        }
    }

    /**
     * 读当前显示器的真实几何。
     *
     * 坑一：overlay 的 WindowInsets 是**窗口局部坐标**，DisplayCutout 是**显示器坐标**，
     * 直接把两者混算，挖孔避让会偏掉一个状态栏高度。这里统一走
     * WindowMetrics（显示器坐标），只在没有 WindowMetrics 时退回 display 真实尺寸。
     * 坑二：系统给的 cutout 是保守矩形，不等于镜头可见轮廓；按它避让只会多留一点空隙，
     * 按猜测的「39..121」避让才可能压到镜头上。
     */
    private fun refreshScreen(fallback: WindowInsets? = null): Boolean {
        val c = ctx ?: return false
        val metrics = if (Build.VERSION.SDK_INT >= 30) runCatching { wm?.maximumWindowMetrics }.getOrNull() else null
        val dm = android.util.DisplayMetrics()
        if (metrics == null) {
            @Suppress("DEPRECATION")
            displayManager?.getDisplay(overlayDisplayId)?.getRealMetrics(dm)
            if (dm.widthPixels <= 0) dm.setTo(c.resources.displayMetrics)
        }
        val w = metrics?.bounds?.width() ?: dm.widthPixels
        val h = metrics?.bounds?.height() ?: dm.heightPixels
        val insets = if (Build.VERSION.SDK_INT >= 30) metrics?.windowInsets else fallback
        val id = c.resources.getIdentifier("status_bar_height", "dimen", "android")
        val bar = if (Build.VERSION.SDK_INT >= 30) {
            insets?.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars())?.top?.takeIf { it > 0 }
                ?: (if (id > 0) c.resources.getDimensionPixelSize(id) else dp(c, 24))
        } else if (id > 0) c.resources.getDimensionPixelSize(id) else dp(c, 24)
        val hole = if (Build.VERSION.SDK_INT >= 28) insets?.displayCutout?.boundingRects
            ?.filter { it.width() > 0 && it.height() > 0 }?.minByOrNull { it.top }
            ?.let { CapsuleGeometry.Hole(it.left, it.top, it.right, it.bottom) } else null
        val next = CapsuleGeometry.Screen(w.coerceAtLeast(1), h.coerceAtLeast(1), bar, hole)
        if (next == screen) return false
        screen = next
        return true
    }

    /** 贴顶且宿主能压过状态栏，才算「进了岛」；否则按普通悬浮胶囊画。 */
    private fun isDockedPill(): Boolean = form == FORM_PILL && winY == NO_Y &&
        windowType == WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY && screen.centeredHole() != null

    private fun dotDiameter(c: Context): Int =
        dp(c, if (winY == NO_Y && windowType == WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY &&
            screen.centeredHole() != null) 26 else DOT_DP)

    /**
     * 进岛的紧凑胶囊：左翼「图标+短标题」、中间挖孔隔离区、右翼计时。
     *
     * 不能用「整行居中 + 左右留白」糊过去：居中会让文字正好压在镜头保守矩形上，
     * 中间留空才是系统卡片的做法（实测手电筒/热点卡片也是把图标甩到挖孔两侧）。
     * 三翼宽度对称，挖孔区彻底留给系统，文字缩到 3 字保证不溢出翼宽。
     */
    private fun configurePill(c: Context) {
        val icon = pillIcon ?: return
        val title = pillText ?: return
        val time = pillTime ?: return
        val row = pillRow ?: return
        val docked = isDockedPill()
        pillGeometryTitle = lastState.title

        /*
         * 胶囊形态**不显示标题**（用户明确要求：黑胶囊只留「左图标 + 右时间」）。
         *
         * 「第N轮」小字也一起撤掉了（用户选的是「收短」方案 B）：那三个字占了
         * 左翼 23.6dp，是整颗胶囊里最粗的一块可省重量。轮次在展开卡片里仍然写着。
         */
        title.visibility = View.GONE
        title.layoutParams = LinearLayout.LayoutParams(0, 0)

        if (!docked) {
            icon.layoutParams = LinearLayout.LayoutParams(dp(c, 22), dp(c, 22))
            time.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            time.gravity = Gravity.CENTER_VERTICAL
            time.setPadding(dp(c, 6), 0, dp(c, 2), 0)
            pillLeftPad?.visibility = View.GONE
            pillLeftPad?.layoutParams = LinearLayout.LayoutParams(0, 1)
            pillGap?.visibility = View.GONE
            pillGap?.layoutParams = LinearLayout.LayoutParams(0, 1)
            row.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            dockedAnchor = 0
            return
        }

        val hole = screen.centeredHole() ?: return
        val iconSize = dp(c, 16)
        icon.layoutParams = LinearLayout.LayoutParams(iconSize, iconSize)

        // 计时按固定字宽留白：真按当前文字量，「9s → 10s」会让整颗胶囊右移一下。
        val timeW = time.paint.measureText("88m88s").toInt().coerceAtLeast(dp(c, 18)) + dp(c, 2)
        time.layoutParams = LinearLayout.LayoutParams(timeW, LinearLayout.LayoutParams.WRAP_CONTENT)
        time.gravity = Gravity.END or Gravity.CENTER_VERTICAL
        time.setPadding(0, 0, dp(c, 2), 0)

        /*
         * **对称翼**：左右两翼补成等宽，挖孔就落在正中（胶囊中心 = 孔心）。
         *
         * 左翼 = 图标 + 左补白，右翼 = 计时；两边都补到 max(iconSize, timeW)。
         * 现在左翼只有 16dp 图标，右翼是 30dp 上下的计时，所以左补白补的是
         * 那段差额——它不吃长度（长度由「较大的那一翼」决定），只是把图标顶到左缘。
         *
         * 收短的三处改动（方案 B，1407）：
         *  1. 撤掉「第N轮」小字 → 左翼自然宽从 39.6dp 降到 16dp（净省约 11dp）
         *  2. 隔离区余量 6 → 3（系统给的 cutout 保守矩形本就比镜头大一圈）
         *  3. 外距 5 → 4；计时字号 11sp → 10sp
         * 合计 114.2dp → 约 92dp，短了约 19%。
         */
        val gap = hole.width + dp(c, 3)
        val outer = dp(c, 4)
        // 排布算式交给纯函数（CapsuleGeometry.dockedPill）：翼宽、总长、隔离区中点三处
        // 只算一次，单测能直接断言「收短了多少」而不是靠眼看截图。
        val layout = CapsuleGeometry.dockedPill(iconSize, timeW, gap, outer)
        val leftPad = (layout.wing - iconSize).coerceAtLeast(0)
        pillLeftPad?.visibility = if (leftPad > 0) View.VISIBLE else View.GONE
        pillLeftPad?.layoutParams = LinearLayout.LayoutParams(leftPad, 1)
        pillGap?.visibility = View.VISIBLE
        pillGap?.layoutParams = LinearLayout.LayoutParams(gap, 1)
        row.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(c, 22))
        root?.setPadding(outer, dp(c, 4), outer, dp(c, 4))
        // 隔离区中点（相对盒子左边）；与 CapsuleGeometry.target 的 anchorInBox 对齐
        dockedAnchor = layout.anchor
    }

    /** 用一次精确 measure 拿到目标几何，不让 WRAP_CONTENT 窗口参与动画插值。 */
    private fun measureTarget(c: Context): CapsuleGeometry.Box {
        val v = root ?: return CapsuleGeometry.Box(0, 0, 1, 1, 0f)
        // 2038 宿主打不过状态栏，退回栏下可点区域（hole=null 让几何走「无挖孔」分支）。
        val usable = if (windowType == WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
            screen.copy(hole = null) else screen
        val fixedW = when (form) {
            FORM_CARD -> cardWidth(c)
            FORM_DOT -> dotDiameter(c)
            else -> -1
        }
        val maxH = (screen.height - screen.statusBar - dp(c, 24)).coerceAtLeast(dp(c, 24))
        v.measure(
            View.MeasureSpec.makeMeasureSpec(if (fixedW > 0) fixedW else (screen.width * .9f).toInt(),
                if (fixedW > 0) View.MeasureSpec.EXACTLY else View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(maxH, View.MeasureSpec.AT_MOST),
        )
        val width = if (fixedW > 0) fixedW else v.measuredWidth.coerceAtLeast(dp(c, 60))
        val height = if (form == FORM_DOT) width else v.measuredHeight.coerceAtLeast(dp(c, 24))
        return CapsuleGeometry.target(usable, form, width, height, c.resources.displayMetrics.density,
            if (winY == NO_Y) null else winX, if (winY == NO_Y) null else winY,
            if (isDockedPill()) dockedAnchor else null)
    }

    /** 屏幕上的真实几何（动画起点），拿不到就已提交的 boxGeometry 兜底。 */
    private fun currentBox(): CapsuleGeometry.Box? {
        val v = root ?: return boxGeometry
        if (v.parent == null || v.width <= 0 || v.height <= 0) return boxGeometry
        val xy = IntArray(2)
        v.getLocationOnScreen(xy)
        return CapsuleGeometry.Box(xy[0], xy[1], v.width, v.height,
            panelDrawable?.cornerRadius ?: minOf(v.width, v.height) / 2f)
    }

    private fun snapshotOf(v: View): BitmapDrawable? {
        if (v.width <= 0 || v.height <= 0 || v.width.toLong() * v.height > 1_600_000L) return null
        return runCatching {
            val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
            v.draw(Canvas(bmp))
            BitmapDrawable(v.resources, bmp).apply { setBounds(0, 0, v.width, v.height) }
        }.getOrNull()
    }

    private fun contentAlpha(alpha: Float) {
        val v = root ?: return
        for (i in 0 until v.childCount) v.getChildAt(i).alpha = alpha
    }

    private fun cancelMorph() {
        morphGeneration++
        val old = morph
        morph = null
        old?.cancel()
        contentSnapshot?.let { root?.overlay?.remove(it) }
        contentSnapshot = null
        contentAlpha(1f)
    }

    private fun applyBox(g: CapsuleGeometry.Box): Boolean {
        val v = root ?: return false
        val c = ctx ?: return false
        if (v.parent == null) return false
        return runCatching {
            wm?.updateViewLayout(v, layoutParams(c, g))
            panelDrawable?.setCorner(g.radius)
            boxGeometry = g
            true
        }.onFailure { Safe.warn("capsule.morph.layout", it) }.getOrDefault(false)
    }

    /**
     * 形态切换收尾重挂一次。
     *
     * 这段不能省：源码里已记录过只 updateViewLayout 时「停止」按钮点不到的实测结论
     * ——窗口输入尺寸改了但输入区域没跟上。动画期间不反复 remove/add（会闪），
     * 只在终点做一次，且保持终点几何，用户看不到跳帧。
     */
    private fun reattach(g: CapsuleGeometry.Box) {
        val v = root ?: return
        val c = ctx ?: return
        val manager = wm ?: return
        runCatching {
            if (v.parent != null) manager.removeViewImmediate(v)
            manager.addView(v, layoutParams(c, g))
            panelDrawable?.setCorner(g.radius)
            boxGeometry = g
            v.requestApplyInsets()
        }.onFailure { Safe.warn("capsule.input.rebind", it) }
    }

    /**
     * 三态形变：位置、宽高、圆角一起插值，旧画面快照交叉淡出。
     *
     * 为什么不直接 scaleX/scaleY：缩放会把文字一起拉糊，而且窗口尺寸不变
     * 就等于「画得大、点得小」——正是这次要修的触摸错位。
     * 跨进程 updateViewLayout 比改 alpha 贵，这里限流到 ~60fps，静止时零动画开销。
     */
    private fun presentGeometry(from: CapsuleGeometry.Box?, snapshot: BitmapDrawable?, shapeChanged: Boolean) {
        val c = ctx ?: return
        val v = root ?: return
        val target = measureTarget(c)

        if (v.parent == null) {
            cancelMorph()
            reattach(target)
            contentAlpha(1f)
            v.alpha = 0f
            v.animate().alpha(1f).setDuration(180).start()
            return
        }
        if (!shapeChanged && (morph != null || target == boxGeometry)) return
        val start = from ?: target
        cancelMorph()

        val animated = Build.VERSION.SDK_INT >= 26 && ValueAnimator.areAnimatorsEnabled()
        if (!animated || start == target) {
            applyBox(target)
            contentAlpha(1f)
            return
        }

        /*
         * 交叉淡入的规则（上一版闪烁的两个根因都在这）：
         *
         * 根因一：中途就让子内容淡入。窗口还在中间尺寸时，子 View 已经按**新**布局排好，
         *   文字一边淡入一边被重新折行/换字号，看到的就是「文字跳一下」。
         *   现在子内容全程 alpha=0，只有旧画面快照在淡出；到终点几何落定后一次性显示。
         *
         * 根因二：结束时 removeViewImmediate + addView 重挂。remove 与 add 之间必然有
         *   一帧没有窗口 → 肉眼一黑，这就是「闪」。
         *   现在用显式像素几何，窗口尺寸与内容尺寸始终一致，输入区域跟着窗口走，
         *   不需要再靠重挂纠正，终点只做一次 updateViewLayout。
         *   （原始 touch 修复针对的是旧实现里 WRAP_CONTENT 与固定宽打架的情况。）
         */
        if (snapshot != null) {
            contentSnapshot = snapshot
            v.overlay.add(snapshot)
        }
        if (shapeChanged) {
            contentAlpha(0f)
        } else if (snapshot == null) {
            // 同形态微调且没有快照：内容直接跟着窗口走，不必隐藏。
            contentAlpha(1f)
        }
        // 动画期间关掉轮廓裁剪：圆角每帧都在变，裁剪边界抖动会沿边缘产生闪烁。
        v.clipToOutline = false

        val generation = morphGeneration
        morph = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = if (!shapeChanged) 180L else if (form == FORM_CARD) 300L else 250L
            interpolator = PathInterpolator(.2f, 0f, 0f, 1f)
            addUpdateListener { a ->
                if (generation != morphGeneration || v.parent == null) return@addUpdateListener
                val p = a.animatedValue as Float
                // 不再手动 16ms 限流：ValueAnimator 本来就按 vsync 回调，
                // 上一版额外丢帧反而让几何一顿一顿地跳。
                if (!applyBox(start.lerp(target, p))) {
                    cancelMorph()
                    return@addUpdateListener
                }
                contentSnapshot?.alpha = ((1f - p) * 255f).toInt()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (generation != morphGeneration) return
                    morph = null
                    contentSnapshot?.let { v.overlay.remove(it) }
                    contentSnapshot = null
                    v.clipToOutline = true
                    if (!shouldShow()) {
                        hide()
                        return
                    }
                    // 终点按最新内容再量一次（动画期间文案可能变过），只 updateViewLayout。
                    applyBox(measureTarget(c))
                    contentAlpha(1f)
                }
            })
            start()
        }
    }

    /** 显示器/挖孔变了：不做动画，直接落到新几何，避免插值期间窗口跑到屏外。 */
    private fun relayoutNow() {
        val c = ctx ?: return
        cancelMorph()
        main.removeCallbacks(startDrag)
        dragging = false
        applyShape()
        shapeApplied = form
        applyBox(measureTarget(c))
    }

    /** 已挂的 touch region 监听与其 observer：重挂窗口时先摘旧的，只增不减会叠一串重复计算 */
    private var touchRegionObserver: android.view.ViewTreeObserver? = null
    private var touchRegionListener: Any? = null

    /**
     * 把触摸区域收紧到圆角轮廓，并把挖孔矩形挖穿（让手指在镜头处落回系统）。
     *
     * InternalInsetsInfo 不在公开 API 里，所以整段反射 + 失败即弃。
     * 反射不成立也不影响可点性：窗口本身就是胶囊的实际矩形，
     * 区别只有「圆角外那圈透明像素」和「镜头孔」要不要放行。
     */
    private fun installTouchRegion(v: View) {
        runCatching {
            val observer = v.viewTreeObserver
            if (observer === touchRegionObserver && touchRegionListener != null) return@runCatching
            val listenerType = Class.forName("android.view.ViewTreeObserver\$OnComputeInternalInsetsListener")
            val infoType = Class.forName("android.view.ViewTreeObserver\$InternalInsetsInfo")
            val regionField = infoType.getField("touchableRegion")
            val setMode = infoType.getMethod("setTouchableInsets", Int::class.javaPrimitiveType)
            val density = (ctx ?: baseContext ?: return@runCatching).resources.displayMetrics.density
            val listener = java.lang.reflect.Proxy.newProxyInstance(
                listenerType.classLoader, arrayOf(listenerType)
            ) { proxy, method, args ->
                when (method.name) {
                    "onComputeInternalInsets" -> {
                        val info = args?.getOrNull(0) ?: return@newProxyInstance null
                        val width = v.width.coerceAtLeast(1)
                        val height = v.height.coerceAtLeast(1)
                        if (width <= 1 || height <= 1) return@newProxyInstance null
                        setMode.invoke(info, 3) // TOUCHABLE_INSETS_REGION
                        val region = regionField.get(info) as android.graphics.Region
                        val path = android.graphics.Path()
                        val r = panelDrawable?.cornerRadius ?: 0f
                        path.addRoundRect(android.graphics.RectF(0f, 0f, width.toFloat(), height.toFloat()), r, r,
                            android.graphics.Path.Direction.CW)
                        region.setPath(path, android.graphics.Region(0, 0, width, height))
                        val hole = screen.centeredHole()
                        if (hole != null && windowType == WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY) {
                            val loc = IntArray(2)
                            v.getLocationOnScreen(loc)
                            val pad = (4 * density).toInt()
                            region.op(
                                android.graphics.Rect(hole.left - loc[0] - pad, hole.top - loc[1],
                                    hole.right - loc[0] + pad, hole.bottom - loc[1]),
                                android.graphics.Region.Op.DIFFERENCE,
                            )
                        }
                        null
                    }
                    "hashCode" -> System.identityHashCode(proxy)
                    "equals" -> proxy === args?.getOrNull(0)
                    "toString" -> "CapsuleTouchRegion"
                    else -> null
                }
            }
            // 换了 observer（重挂窗口/换宿主）先把旧监听摘掉，再挂新的
            val oldObserver = touchRegionObserver
            val oldListener = touchRegionListener
            if (oldObserver != null && oldListener != null) {
                runCatching {
                    oldObserver.javaClass.getMethod("removeOnComputeInternalInsetsListener", listenerType)
                        .invoke(oldObserver, oldListener)
                }
            }
            observer.javaClass.getMethod("addOnComputeInternalInsetsListener", listenerType).invoke(observer, listener)
            touchRegionObserver = observer
            touchRegionListener = listener
        }.onFailure { Safe.warn("capsule.input.region.fallback", it) }
    }

    /* ---------------- 视图构建 ---------------- */

    private fun build(c: Context): LinearLayout {
        val box = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }
        /*
         * 触摸：长按拖动、短按逐级切换形态（圆点 → 胶囊 → 卡片 → 圆点）。
         *
         * 为什么不用 setOnClickListener：拖动必须自己吃掉 DOWN/MOVE/UP 整串事件，
         * 而 OnTouchListener 一旦返回 true，click 就永远不会触发。两套机制不能共存，
         * 所以「短按=切换」也在这里手动判定（UP 时若没进入拖拽、也没移动超阈值）。
         */
        /*
         * 触摸的三条硬要求：
         *  1) 胶囊要真能点：靠无障碍 overlay 层级（见 [windowType]），不是靠加点击监听；
         *  2) 挖孔那块要放行：由 [installTouchRegion] 把 Region 挖穿，手指落到系统状态栏；
         *  3) 从胶囊向下滑要能拉下通知栏：窗口是 NOT_TOUCH_MODAL，手势不能吞完就当没发生。
         */
        box.isClickable = true
        box.isFocusable = true
        box.contentDescription = "机枢任务悬浮窗：点按切换大小，长按拖动"
        box.setOnClickListener { cycleForm() }
        box.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = installTouchRegion(v)
            override fun onViewDetachedFromWindow(v: View) = Unit
        })
        val touchSlop = android.view.ViewConfiguration.get(c).scaledTouchSlop
        box.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    downRawX = e.rawX
                    downRawY = e.rawY
                    /*
                     * 起点必须用「窗口此刻在屏幕上的真实左上角」，不能用 winX/effectiveY。
                     *
                     * 为什么：没拖过的时候窗口是 CENTER_HORIZONTAL 居中的，此时 x=0 表示
                     * 「居中」；而一旦开始拖就要切到 TOP|START，那里 x=0 表示「贴左边」。
                     * 直接拿 winX(0) 当起点，手指一动窗口就会从屏幕中间瞬移到左边缘——
                     * 这是典型的「拖动第一次会跳一下」。
                     *
                     * getLocationOnScreen 拿到的是当前真实位置，两种 gravity 下都成立，
                     * 所以拖动从第一帧起就是连续的。
                     */
                    val loc = IntArray(2)
                    box.getLocationOnScreen(loc)
                    downParamX = loc[0]
                    downParamY = loc[1]
                    dragging = false
                    moved = false
                    shadeRequested = false
                    main.postDelayed(startDrag, longPressDelay)
                    true
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downRawX
                    val dy = e.rawY - downRawY
                    if (!dragging) {
                        // 超过系统 touchSlop 才算滑动（之前用固定 6dp，和系统阈值不一致）。
                        if (kotlin.math.abs(dx) > touchSlop || kotlin.math.abs(dy) > touchSlop) {
                            moved = true
                            main.removeCallbacks(startDrag)
                        }
                        // 贴岛态向下滑 = 拉通知栏。只在窗内起手才触发，且一次手势只触发一次。
                        if (!shadeRequested && winY == NO_Y && dy > touchSlop * 3 &&
                            dy > kotlin.math.abs(dx) * 1.3f) {
                            shadeRequested = true
                            accessibilityHost?.performGlobalAction(
                                android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS,
                            )
                        }
                    } else {
                        // 拖动：winX/winY 是绝对屏幕坐标，与 downParam 同一套语义。
                        winX = downParamX + dx.toInt()
                        winY = downParamY + dy.toInt()
                        applyPosition()
                    }
                    true
                }
                android.view.MotionEvent.ACTION_UP,
                android.view.MotionEvent.ACTION_CANCEL -> {
                    main.removeCallbacks(startDrag)
                    if (dragging) {
                        persistPosition()
                    } else if (!moved && e.actionMasked == android.view.MotionEvent.ACTION_UP) {
                        cycleForm()
                    }
                    dragging = false
                    true
                }
                // 第二根手指按下即视为「不是点击」，并取消长按，避免多点误触切态/起拖。
                android.view.MotionEvent.ACTION_POINTER_DOWN -> {
                    moved = true
                    main.removeCallbacks(startDrag)
                    true
                }
                else -> false
            }
        }

        /* ---------- 收起态：黑胶囊 ---------- */
        // 高度对齐系统胶囊：图标 22dp + 上下 5dp ≈ 32dp 视觉高度
        pillRow = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        pillIcon = TextView(c).apply {
            setTextColor(COLOR_ACCENT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(COLOR_ACCENT_A20)
            }
            text = "枢"
            layoutParams = LinearLayout.LayoutParams(dp(c, 22), dp(c, 22))
        }
        pillRow!!.addView(pillIcon)

        pillText = TextView(c).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(c, 7), 0, 0, 0)
            /*
             * 半透明背景必须配阴影。
             *
             * 胶囊底色降到 65% 不透明后，底下的东西会透出来：碰到浅色壁纸或
             * 白色界面时，白字会糊成一片。1px、不带半径的柔和黑阴影能把字从背景里
             * 「拎」出来，同时因为半径小，不会在状态栏上看着脏。
             */
            setShadowLayer(2f, 0f, 1f, Color.parseColor("#99000000"))
            text = "工作中"
            /*
             * 这里必须用 WRAP_CONTENT，不能再用 width=0 + weight=1。
             *
             * 之前窗口宽度是固定 dp，靠 weight 让标题吃掉剩余空间、超长自己 ellipsize。
             * 现在窗口是 WRAP_CONTENT：weight 的前提是「父容器有确定的剩余空间」，
             * 窗口不再给约束，weight 会把标题宽度算成 0，胶囊里只剩图标和秒表。
             * 更要紧的是，WRAP_CONTENT 语义下标题必须按自身内容量宽，
             * 否则「删掉两个字胶囊变短」这件事根本不会发生——这正是上一版没生效的根因。
             *
             * 标题长度已经在 shortTitle() 里封顶 5 字，宽度天然可控，
             * 不依赖 ellipsize 兜底（ellipsize 仍保留，防止极端字体缩放/超大字号下溢出）。
             */
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        pillRow!!.addView(pillText)

        /*
         * 左翼补白：把左翼（图标）补到与右翼（计时）等宽，
         * 隔离区才落在正中。放在图标之后、隔离区之前。
         */
        pillLeftPad = View(c).apply {
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(0, 1)
        }
        pillRow!!.addView(pillLeftPad)
        // 贴岛时中间这块宽度 = 挖孔宽度 + 余量，把镜头彻底让出来（左翼|空|右翼）。
        pillGap = View(c).apply {
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(0, 1)
        }
        pillRow!!.addView(pillGap)

        pillTime = TextView(c).apply {
            setTextColor(COLOR_ACCENT)
            // 11sp → 10sp：计时是右翼唯一的宽度来源，字号小一档整颗胶囊就短一档（方案 B）
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            setPadding(dp(c, 6), 0, dp(c, 2), 0)
            text = "0s"
        }
        pillRow!!.addView(pillTime)
        box.addView(pillRow)

        /* ---------- 圆点形态：只剩一颗球 ----------
         * 窗口宽度在 layoutParams 里固定成 DOT_DP，这里只要把内容居中、别撑开就行。
         * 用 LinearLayout + 固定尺寸的子 View，父容器 WRAP 时不会额外留白。
         */
        dotBox = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        dotIcon = TextView(c).apply {
            setTextColor(COLOR_ACCENT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            gravity = Gravity.CENTER
            text = "枢"
            layoutParams = LinearLayout.LayoutParams(dp(c, DOT_DP), dp(c, DOT_DP))
            // 圆点本身是纯色背景（由 box 的 PanelDrawable 画），里面一个字就够，
            // 不再叠一层圆底——两层同心圆在 32dp 上会显脏。
        }
        dotBox!!.addView(dotIcon)
        box.addView(dotBox)

        /*
         * 进度线**不做成子 View**，改成画在胶囊背景 drawable 上。
         *
         * 为什么：窗口现在是 WRAP_CONTENT，任何参与布局的子 View 都会把胶囊撑宽。
         * 上一版我在这里放过一个 pillBar（宽度按 progress 设置），结果是
         * 进度线越长胶囊越宽 —— 又回到了「宽度跟内容脱钩」的老问题上，
         * 而且这次更糟：宽度会随进度周期性抖动。
         *
         * 正确做法是让进度彻底脱离布局：用 [PanelDrawable]，它继承 GradientDrawable，
         * 在 draw() 里先画圆角底、再在底部 2dp 高度内按 progress 画一段色块。
         * 好处：
         *  - 零布局成本，胶囊宽度只由文字决定；
         *  - 宽度天然等于胶囊实际宽度，不需要回头读 root.width 去算（少一个时序问题）；
         *  - 展开态自动隐藏（同一张 drawable，expanded 时不画线）。
         */
        val pd = PanelDrawable(
            cornerPx = dp(c, 26).toFloat(),
            strokePx = dp(c, 1),
            strokeColor = COLOR_CARD_STROKE,
            barHeightPx = dp(c, 2),
            barInsetPx = dp(c, 10),
            barColor = COLOR_ACCENT,
        ).apply {
            setFill(COLOR_PANEL)
            setExpanded(false)
        }
        panelDrawable = pd
        box.background = pd
        /* ---------- 展开态：大卡片 ---------- */
        cardBox = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }

        val headRow = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        cardIcon = TextView(c).apply {
            setTextColor(COLOR_ACCENT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(COLOR_ACCENT_A20)
            }
            text = "枢"
            layoutParams = LinearLayout.LayoutParams(dp(c, 46), dp(c, 46))
        }
        headRow.addView(cardIcon)

        val textCol = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(c, 14)
            }
        }
        cardTitle = TextView(c).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
            // TextView 没有 setFakeBoldText（那是 Paint 的方法），必须走 typeface
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            maxLines = 2
        }
        cardDetail = TextView(c).apply {
            setTextColor(COLOR_TEXT_78)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(0, dp(c, 4), 0, 0)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        textCol.addView(cardTitle)
        textCol.addView(cardDetail)
        headRow.addView(textCol)

        // 对齐系统卡片的「关闭」按钮：灰底胶囊，在右侧
        cardStop = TextView(c).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            gravity = Gravity.CENTER
            text = "停止"
            contentDescription = "停止当前任务"
            minimumHeight = dp(c, 48)
            setPadding(dp(c, 20), dp(c, 10), dp(c, 20), dp(c, 10))
            background = GradientDrawable().apply {
                cornerRadius = dp(c, 22).toFloat()
                setColor(COLOR_WHITE_24)
            }
            setOnClickListener {
                // 停止当前回合：由 AppState 注册的回调执行，so overlay 不依赖 UI 层
                CapsuleBus.requestStop()
                form = savedForm
                show(lastState)
            }
        }
        headRow.addView(cardStop)
        cardBox!!.addView(headRow)

        /* ---------- 步骤流 ----------
         * 预建 MAX_VISIBLE_STEPS 行一次性塞进容器，之后只切 visibility + setText。
         * 为什么不按状态动态 addView/removeView：一整轮可能几十次状态回调，
         * 每次都重建行会让卡片不停重排版（每行是一次 label measure），
         * 而且展开/收起时整窗要重挂，View 树越乱越容易露残留。
         */
        stepList = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(c, 10), 0, 0)
        }
        stepRows.clear()
        for (i in 0 until MAX_VISIBLE_STEPS) {
            val row = buildStepRow(c)
            stepRows.add(row)
            stepList!!.addView(row)
        }
        stepMore = TextView(c).apply {
            setTextColor(COLOR_TEXT_38)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setPadding(dp(c, 18), dp(c, 2), 0, 0)
            visibility = View.GONE
        }
        stepList!!.addView(stepMore)
        cardBox!!.addView(stepList)

        val footRow = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(c, 14), 0, 0)
        }
        cardTime = TextView(c).apply {
            setTextColor(COLOR_TEXT_50)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            text = "已用 0s"
        }
        footRow.addView(cardTime)

        cardStat = TextView(c).apply {
            setTextColor(COLOR_TEXT_50)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(dp(c, 10), 0, 0, 0)
        }
        footRow.addView(cardStat)

        val spacer = View(c).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        }
        footRow.addView(spacer)

        val openApp = TextView(c).apply {
            setTextColor(COLOR_ACCENT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            text = "回到机枢 ›"
            setOnClickListener { openMain() }
        }
        footRow.addView(openApp)
        cardBox!!.addView(footRow)

        box.addView(cardBox)
        return box
    }

    /**
     * 胶囊 / 卡片的背景：圆角面板 + 底部进度线。
     *
     * 圆角、底色、描边都由 [applyShape] 通过 [setExpanded] 与 [setColors] 驱动，
     * 进度由 [setProgress] 驱动。三者都只调 [invalidateSelf]，
     * 不触发 measure/layout —— 这是它能塞进 WRAP_CONTENT 容器的根本原因。
     */
    private class PanelDrawable(
        private val cornerPx: Float,
        private val strokePx: Int,
        private val strokeColor: Int,
        private val barHeightPx: Int,
        private val barInsetPx: Int,
        private val barColor: Int,
    ) : GradientDrawable() {

        private var expanded = false
        private var progress = -1f
        /** 复用画笔与路径：draw 每帧都会被调用，不能每次都 new */
        private val barPaint = android.graphics.Paint().apply {
            isAntiAlias = true
            color = barColor
            style = android.graphics.Paint.Style.FILL
        }
        private val barRect = android.graphics.RectF()
        private val barPath = android.graphics.Path()

        init {
            cornerRadius = cornerPx
            // 初始是收起态：无描边
            setStroke(0, strokeColor)
        }

        fun setExpanded(v: Boolean) {
            if (expanded == v) return
            expanded = v
            // 描边只在卡片态可见：胶囊贴状态栏，一圈边框会显得脏；
            // 卡片面积大，一圈淡边能把轮廓立住
            if (strokePx > 0) setStroke(if (v) strokePx else 0, strokeColor)
            invalidateSelf()
        }

        /**
         * 改圆角。圆点形态必须是正圆（半径 = 边长一半），
         * 沿用胶囊的 26dp 圆角会看出「圆角方块」的方肩膀。
         */
        fun setCorner(px: Float) {
            if (cornerRadius == px) return
            cornerRadius = px
            invalidateSelf()
        }

        fun setFill(color: Int) {
            setColor(color)
            invalidateSelf()
        }

        fun setProgress(p: Float) {
            val n = if (p in 0f..1f) p else -1f
            if (n == progress) return
            progress = n
            invalidateSelf()
        }

        override fun draw(canvas: android.graphics.Canvas) {
            // 先画圆角面板本体（含描边）
            super.draw(canvas)
            val p = progress
            if (expanded || p < 0f) return
            val b = bounds
            if (b.width() <= 0 || b.height() <= 0) return

            /*
             * 进度线必须内缩 + 自带圆角，不能贴底画矩形。
             *
             * 胶囊圆角 26dp、总高约 32dp，底部几乎整段都是圆弧；
             * 一条直角矩形贴在底边，两端会从圆角外沿扎出来，看着像两个方角穿破胶囊。
             * （第一版就是这么画的，clipRect 只裁矩形，裁不掉圆角。）
             *
             * 现在：左右各内缩 barInsetPx，整条线抬到底部圆角之内，
             * 并且用 addRoundRect 给线自己加半圆端头，跟胶囊轮廓同语汇。
             */
            val left = b.left + barInsetPx
            val right = b.right - barInsetPx
            val usable = (right - left).toFloat()
            if (usable <= 0f) return
            val w = usable * p.coerceIn(0f, 1f)
            if (w <= 0f) return

            val h = barHeightPx.coerceAtMost(b.height())
            // 底边往上抬一个 inset：让线落在圆角弧线以内，不压到圆弧最外侧
            val bottom = (b.bottom - barInsetPx).toFloat()
            val top = bottom - h
            if (top < b.top) return

            barRect.set(left.toFloat(), top, left + w, bottom)
            val r = h / 2f
            barPath.reset()
            barPath.addRoundRect(barRect, r, r, android.graphics.Path.Direction.CW)
            canvas.drawPath(barPath, barPaint)
        }
    }

    /** 建一行步骤：[图标][名称][明细]。三列都固定好了，之后只改文字不重排结构。 */
    private fun buildStepRow(c: Context): LinearLayout {
        val row = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(c, 3), 0, dp(c, 3))
            visibility = View.GONE
        }
        val icon = TextView(c).apply {
            setTextColor(COLOR_TEXT_38)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            gravity = Gravity.CENTER
            text = "○"
            layoutParams = LinearLayout.LayoutParams(dp(c, 18), LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        row.addView(icon)
        val name = TextView(c).apply {
            setTextColor(COLOR_TEXT_78)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        row.addView(name)
        val detail = TextView(c).apply {
            setTextColor(COLOR_TEXT_38)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(c, 8), 0, 0, 0)
        }
        row.addView(detail)
        return row
    }

    /* ---------------- 步骤渲染 ---------------- */

    /** 只留最近若干步：卡片放不下更多，用户关心的也是「现在在哪一步」。 */
    private fun visibleSteps(steps: List<CapsuleBus.Step>): List<CapsuleBus.Step> =
        if (steps.size <= MAX_VISIBLE_STEPS) steps else steps.takeLast(MAX_VISIBLE_STEPS)

    private fun renderSteps(steps: List<CapsuleBus.Step>) {
        val shown = visibleSteps(steps)
        val overflow = steps.size - shown.size
        for (i in stepRows.indices) {
            val row = stepRows[i]
            if (i >= shown.size) {
                if (row.visibility != View.GONE) row.visibility = View.GONE
                continue
            }
            val st = shown[i]
            if (row.visibility != View.VISIBLE) row.visibility = View.VISIBLE
            val icon = row.getChildAt(0) as TextView
            val name = row.getChildAt(1) as TextView
            val detail = row.getChildAt(2) as TextView

            val glyph = when (st.state) {
                CapsuleBus.Step.DONE -> "✓"
                CapsuleBus.Step.RUNNING -> "◐"
                CapsuleBus.Step.FAILED -> "✕"
                else -> "○"
            }
            if (icon.text != glyph) icon.text = glyph
            val iconColor = when (st.state) {
                CapsuleBus.Step.DONE -> COLOR_OK
                CapsuleBus.Step.RUNNING -> COLOR_ACCENT
                CapsuleBus.Step.FAILED -> COLOR_FAIL
                else -> COLOR_TEXT_38
            }
            if (icon.currentTextColor != iconColor) icon.setTextColor(iconColor)

            val nameColor = if (st.state == CapsuleBus.Step.RUNNING) Color.WHITE else COLOR_TEXT_78
            if (name.currentTextColor != nameColor) name.setTextColor(nameColor)
            if (name.text != st.name) name.text = st.name

            val det = stepDetailText(st)
            if (detail.text != det) detail.text = det
        }
        if (overflow > 0) {
            stepMore?.visibility = View.VISIBLE
            stepMore?.text = "还有 $overflow 步未显示"
        } else if (stepMore?.visibility != View.GONE) {
            stepMore?.visibility = View.GONE
        }
    }

    /** 步骤行右侧明细：进行中显示「参数 · 12s」，已完成显示耗时，失败沿用原明细。 */
    private fun stepDetailText(st: CapsuleBus.Step): String = when {
        st.state == CapsuleBus.Step.RUNNING -> {
            val sec = ((System.currentTimeMillis() - st.startedAt) / 1000).coerceAtLeast(0)
            if (st.detail.isBlank()) "${sec}s" else "${st.detail} · ${sec}s"
        }
        st.state == CapsuleBus.Step.PENDING -> st.detail
        st.ms > 0 -> {
            val sec = (st.ms / 1000).coerceAtLeast(0)
            val t = if (sec >= 60) "${sec / 60}m${sec % 60}s" else "${sec}s"
            if (st.detail.isBlank()) t else "${st.detail} · $t"
        }
        else -> st.detail
    }

    /** 每秒只刷新还挂在「进行中」的行，其它行不动。 */
    private fun refreshStepTimes() {
        val shown = visibleSteps(lastState.steps)
        for (i in shown.indices) {
            val st = shown[i]
            if (st.state != CapsuleBus.Step.RUNNING) continue
            val row = stepRows.getOrNull(i) ?: continue
            val detail = row.getChildAt(2) as? TextView ?: continue
            val t = stepDetailText(st)
            if (detail.text != t) detail.text = t
        }
    }

    /**
     * 收起态底部的进度细线。
     *
     * 目标宽度 = 「胶囊内容宽度 × progress」。但内容宽度取决于当前文案
     * （「跑命令」比「生视频」宽），而 View 的测量发生在下一帧，
     * 这里读 root.width 拿到的是**上一帧**的宽度。
     *
     * 这个滞后可以接受，而且正是想要的：
     *  - 同一段任务里文案基本不变，宽度稳定，进度线画得准；
     *  - 文案刚变（工具切换）的那一帧，进度线宽度会按旧宽算，下一帧就被纠正，
     *    肉眼看不出来（一帧 8ms）。
     * 真要精确就得等 onLayout 回调，那会把这里变成异步的一坨状态机，
     * 为一条 2dp 的线不值得。
     *
     * 不定进度（progress<0）时把整条线隐藏：浮窗上不放持续动画
     * （理由见文件末尾「为什么不再呼吸」）。
     */
    private fun renderProgress(s: CapsuleBus.State) {
        /*
         * 胶囊形态不再画底部进度线（用户明确要求去掉那条横线）。
         *
         * 原来它是画在 PanelDrawable 上的：32dp 高的黑胶囊底边内缩 10dp 一条 2dp 色条，
         * 在贴岛态几乎贴着系统状态栏的圆弧走，和胶囊自己的圆角搅在一起；
         * 而且「进度」在这颗黑胶囊里没有任何刻度参照，看着像一条装饰线。
         * 进度信息在卡片形态里有步骤流与百分比，足够。
         * 这里统一传 -1（PanelDrawable 约定 -1 表示不画）。
         */
        panelDrawable?.setProgress(-1f)
    }

    /** 底栏统计：「3/5 步 · 8.3k tok」。没数据就不显示，别占位。 */
    private fun refreshStat(s: CapsuleBus.State) {
        val stat = cardStat ?: return
        val parts = ArrayList<String>(3)
        if (s.steps.isNotEmpty()) parts.add("${s.doneSteps}/${s.steps.size} 步")
        if (s.tools > 0) parts.add("${s.tools} 次工具")
        if (s.tokens > 0) {
            parts.add(if (s.tokens >= 1000) "${(s.tokens / 100f).toInt() / 10f}k tok" else "${s.tokens} tok")
        }
        val txt = parts.joinToString(" · ")
        if (stat.text.toString() != txt) stat.text = txt
        val vis = if (txt.isBlank()) View.GONE else View.VISIBLE
        if (stat.visibility != vis) stat.visibility = vis
    }

    private fun openMain() {
        val c = ctx ?: return
        runCatching {
            c.startActivity(
                Intent(c, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            )
        }
        form = savedForm
    }

    /*
     * 关于「为什么不再呼吸」：
     *
     * 1. 最初用 ObjectAnimator 做无限 alpha 呼吸（700ms、REVERSE），好看，但浮窗一挂上
     *    就让 RenderThread 按屏幕刷新率（本机 120Hz）持续重绘——实测待机 RenderThread
     *    占 25.9%、整进程 47~53%，为一个小圆点白烧电。
     * 2. 优化时改成「挂着 1Hz 计时器每秒硬切 alpha（1.0↔0.55）」，CPU 确实降到 6~7%，
     *    但那是**每秒一次的跳变**，观感就是一闪一闪，比原来更差。这是我的失误：
     *    把「降频」当成了「降开销」的唯一解。
     * 3. 现在改为静态圆点：不做任何透明动画。
     *
     * 为什么静态仍然够用：系统流体云的胶囊本身也不做呼吸，靠「计时秒数在跳」和
     * 「进度条在走」表达存活感，这两样已经在跑。少一个动画、多一分流畅。
     *
     * 如果将来还想要呼吸感，正确做法是单开一条 100ms 间隔的 ValueAnimator 把窗口
     * 动画限制在 10fps 而不是 120fps，绝不能在 1Hz 时钟上直接切 alpha。
     */
    private fun startPulse() {
        pillIcon?.alpha = 1f
    }

    private fun stopPulse() {
        pillIcon?.alpha = 1f
    }

    /* ---------------- 文案与尺寸 ---------------- */

    private fun elapsedText(startedAt: Long): String {
        val sec = ((System.currentTimeMillis() - startedAt) / 1000).coerceAtLeast(0)
        return if (sec >= 60) "${sec / 60}m${sec % 60}s" else "${sec}s"
    }

    /**
     * 图标跟着在做的事变，一眼能看出是在跑命令还是生图。
     *
     * 现在收起态的胶囊也吃这个字形（以前只有卡片和圆点换），所以
     * 「读写文件 / 上网 / 记进度」这些高频工具也得有对应字，
     * 否则跑它们时胶囊图标还是「枢」，等于没变。
     */
    private fun iconOf(title: String): String = when {
        title.contains("生图") -> "图"
        title.contains("生视频") -> "影"
        title.contains("命令") -> "⌘"
        title.contains("编译") -> "建"
        title.contains("界面") -> "点"
        title.contains("读写") -> "读"
        title.contains("上网") -> "网"
        title.contains("专家") -> "派"
        title.contains("进度") -> "记"
        else -> "枢"
    }

    /**
     * 收起态用短标题。
     *
     * 胶囊现在是 WRAP_CONTENT，宽度直接等于「图标 + 标题 + 计时 + padding」，
     * 所以标题**每一个字都在实打实地决定胶囊多长**。封顶 5 字是为了不撞状态栏
     * 左右两侧的时间与信号（真机胶囊槽 400px，5 字 + 图标 + 计时约 217px，余量充足）。
     * 展开态显示的是完整标题，不受这个限制影响。
     */
    /** 贴岛时缩到 3 字：左右翼只有孔两侧那么点地方，多一个字就挤到系统图标上。 */
    private fun pillTitleOf(title: String): String {
        val t = shortTitle(title)
        return if (isDockedPill()) t.take(3) else t
    }

    private fun shortTitle(title: String): String {
        // 先剥掉「机枢」品牌前缀（「机枢·生图」和「机枢工作中」两种写法都要吃掉）。
        // 胶囊左侧本来就有一颗写着「枢」的圆底图标，标题里再写一次品牌是纯重复占宽。
        val t = title.removePrefix("机枢·").removePrefix("机枢").trim()
        return when {
            t.contains("生视频") -> "生视频"
            t.contains("生图") -> "生图"
            t.contains("命令") -> "跑命令"
            t.contains("编译") -> "编译"
            t.contains("界面") -> "操作界面"
            t.contains("专家") -> "派专家"
            t.isBlank() -> "工作中"
            // 5 字封顶：WRAP_CONTENT 下这就是胶囊长度的直接决定项
            t.length <= 5 -> t
            else -> t.take(5)
        }
    }

    /** 展开态的副标题：明细 + 百分比，都空时给一句兜底文案。 */
    private fun detailOf(s: CapsuleBus.State): String {
        val pct = if (s.progress in 0f..1f) "${(s.progress * 100).toInt()}%" else ""
        return when {
            s.detail.isNotBlank() && pct.isNotEmpty() -> "${s.detail} · $pct"
            s.detail.isNotBlank() -> s.detail
            pct.isNotEmpty() -> pct
            else -> "正在执行…"
        }
    }

    private fun cardWidth(c: Context): Int = (screen.width * 0.9f).toInt()

    private fun dp(c: Context, v: Int): Int =
        (v * c.resources.displayMetrics.density).toInt()

    /**
     * 收起态胶囊**不再有固定宽度**，也没了「随进度伸缩」的宽度动画。
     *
     * 上一版这两个常量（118/158dp）把窗口宽度钉死，导致「标题删两个字胶囊变短」
     * 根本没发生——宽度跟文字完全无关。现在窗口用 WRAP_CONTENT，宽度由
     * 「图标 + 标题 + 计时 + padding」自然决定；进度改由 pillBar 底部细线表达。
     *
     * 唯一要守的边界是「别宽到撞挖孔区或吃掉状态栏时间」：shortTitle 已把标题
     * 封顶 5 个汉字，5 字 + 图标 22dp + 计时 ≈ 130dp @ 640dpi ≈ 217px，
     * 真机状态栏胶囊槽 400px 宽，留足余量。
     */

    /** 卡片里最多显示几行步骤，超出折成「还有 N 步」。 */
    private const val MAX_VISIBLE_STEPS = 5

    /* ---------------- 形态 ---------------- */

    /** 圆点：只剩一颗小圆球，最小、最不挡视线 */
    internal const val FORM_DOT = 0
    /** 胶囊：图标 + 短标题 + 计时（默认形态） */
    internal const val FORM_PILL = 1
    /** 卡片：完整步骤流 */
    internal const val FORM_CARD = 2

    /** 圆点直径（dp）。32 是与状态栏图标同量级的视觉尺寸 */
    private const val DOT_DP = 32

    /** [winY] 的哨兵：还没被拖过，按形态取默认值 */
    private const val NO_Y = Int.MIN_VALUE

    // 颜色常量化：早先每帧都 Color.parseColor("#F2000000")，解析字符串比用常量贵得多。
    // 注意这里是 object 内部，不能再套 companion object（Kotlin 不允许）。
    //
    // 收起态与展开态**共用同一个底色** COLOR_PANEL。
    //
    // 曾经的坑：为了让常驻的胶囊不突兀，把胶囊调成 65% 不透明，卡片仍留 95%，
    // 结果点开/收起时背景色明显跳一下。同一颗胶囊的两种形态必须是同一个材质，
    // 尺寸变化本身已经表达了「展开了」，不该再叠一次配色变化。
    //
    // 取值 #C42B2F3A ≈ 77% 不透明：比原来的纯黑柔和（浅色壁纸上不像贴了块胶布），
    // 又比 65% 更压得住白字 —— 65% 时浅色背景透上来，白字边缘会发虚。
    // 两者折中在 77%，配合文字阴影，浅色/深色背景下都可读。
    private val COLOR_PANEL = Color.parseColor("#C42B2F3A")
    private val COLOR_CARD_STROKE = Color.parseColor("#1FFFFFFF")
    private val COLOR_ACCENT = Color.parseColor("#FFD84D")
    private val COLOR_ACCENT_A20 = Color.parseColor("#33FFD84D")
    private val COLOR_OK = Color.parseColor("#FF4CD964")
    private val COLOR_FAIL = Color.parseColor("#FFFF6B6B")
    private val COLOR_TEXT_78 = Color.parseColor("#C7FFFFFF")
    private val COLOR_TEXT_50 = Color.parseColor("#80FFFFFF")
    private val COLOR_TEXT_38 = Color.parseColor("#61FFFFFF")
    private val COLOR_WHITE_24 = Color.parseColor("#3DFFFFFF")
}
