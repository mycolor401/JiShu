package dev.jishu.agent.runtime

import android.content.Context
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

    // 收起态控件
    private var pillRow: LinearLayout? = null
    private var pillIcon: TextView? = null
    private var pillText: TextView? = null
    private var pillTime: TextView? = null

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
        dragging = true
        runCatching { root?.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS) }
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

    private val ticker = object : Runnable {
        override fun run() {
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
                FORM_PILL -> pillTime?.text = txt
                // 圆点形态不显示时间：32dp 里塞秒表会挤成一团，它就是个「还在跑」的信号
                else -> Unit
            }
            main.postDelayed(this, 1000)
        }
    }

    /** 进程启动时调一次：注册监听 + 起 WindowManager 引用。重复调用安全。 */
    fun install(c: Context) {
        if (attached) return
        ctx = c.applicationContext
        wm = c.applicationContext.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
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
        main.post { hide() }
        attached = false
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
                main.removeCallbacks(ticker)
                return@post
            }

            // 内容没变（例如同一工具的重复 update）就只走一次轻量刷新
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
                // 仍要保证计时器活着，但不必重建任何文案
                main.removeCallbacks(ticker)
                main.postDelayed(ticker, 1000)
                return@post
            }

            show(s)
            main.removeCallbacks(ticker)
            main.postDelayed(ticker, 1000)
        }
    }

    override fun onForeground(fg: Boolean) {
        main.post {
            foreground = fg
            if (shouldShow()) show(lastState) else hide()
        }
    }

    private fun shouldShow(): Boolean =
        lastState.active && !foreground && CapsuleBus.enabled && canDraw()

    private fun canDraw(): Boolean {
        val c = ctx ?: return false
        return runCatching { Perms.overlayOn(c) }.getOrDefault(false)
    }

    /* ---------------- 显示 / 隐藏 ---------------- */

    private fun show(s: CapsuleBus.State) {
        val c = ctx ?: return
        val manager = wm ?: return
        if (!canDraw()) return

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
            pillText?.text = shortTitle(title)
            cardTitle?.text = title
            val glyph = iconOf(title)
            cardIcon?.text = glyph
            // 圆点里也放同一个字形：用户缩放形态时看到的是同一件事，只是大小不同
            dotIcon?.text = glyph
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

        if (v.parent == null) {
            runCatching { manager.addView(v, layoutParams(c)) }
                .onFailure { Safe.warn("capsule.add", it) }
        } else if (shapeSwitched) {
            // 收起 ↔ 展开是「尺寸变了」的形态切换，必须整窗重挂。
            // 只 updateViewLayout 时实测触摸区域仍停在旧位置：点展开出来的「停止」按钮
            // 会落到外层容器的范围里，表现成「点停止只是折叠了一下」，按钮永远点不到。
            // 重挂一次代价是一次 addView，对这种低频交互完全可接受。
            runCatching { manager.removeView(v) }
            runCatching { manager.addView(v, layoutParams(c)) }
                .onFailure { Safe.warn("capsule.relayout", it) }
        }
        // 同形态不必再动窗口：收起态是 WRAP_CONTENT，文案变了 View 自己会重新量，
        // WindowManager 会跟着子 View 的测量结果调整窗口（wrap 内容时这就是它的职责）。
        // 上一版这里靠 targetWidth 比较来 updateViewLayout，宽度与文字脱钩的 bug 就出在那。
        lastForm = form

        // 先取消上一次 hide() 的动画：否则「隐藏动画跑到一半又要显示」时，
        // hide 的 withEndAction 会把刚显示的视图移除，表现为闪一下就永久消失。
        v.animate().cancel()
        if (v.alpha < 1f) {
            v.alpha = 0f
            v.animate().alpha(1f).setDuration(180).start()
        }
        startPulse()
    }

    private fun hide() {
        val v = root ?: return
        if (v.parent == null) return
        v.animate().cancel()
        v.animate().alpha(0f).setDuration(150)
            .withEndAction {
                // 动画期间可能又进入「需要显示」的状态，此时不能撤视图
                if (lastState.active && !foreground) {
                    v.alpha = 1f
                    return@withEndAction
                }
                runCatching { wm?.removeView(v) }
                v.alpha = 1f
                form = savedForm
            }
            .start()
        stopPulse()
        main.removeCallbacks(ticker)
    }

    /**
     * 窗口参数。
     *
     * y 的取值靠实测：本机 statusBarHeight=160px、胶囊槽 seedlingHeight=120px，
     * 挖孔区约 y=39..121，所以 y=12dp(≈32px) 正好压在状态栏胶囊位上。
     * FLAG_LAYOUT_IN_SCREEN 不能省：没有它窗口原点在状态栏下沿，y 给 0 也压不上去。
     * 展开态改为居中偏上的大卡片，所以此时 y 下移到状态栏下方。
     *
     * 宽度：**收起态用 WRAP_CONTENT**，让窗口真正包住内容。
     *
     * 这里纠正上一版的一个设计错误。上一版为了「宽度随进度伸缩」，把收起态宽度
     * 写成固定 dp（118~158），结果与文字内容彻底脱钩：标题从「机枢工作中」改成
     * 「工作中」少了两个字，窗口宽度一个像素都没变——因为在 progress<0 时它恒等于
     * 最小值。用户看到的就是「删了字还是那么长」。
     *
     * 正确做法是让 View 自己量：LinearLayout 的 WRAP_CONTENT 会把
     * 「图标 + 间距 + 标题 + 间距 + 秒表 + padding」加起来，标题短了窗口就短。
     * 而「随进度伸缩」这个动效需求，改由胶囊内部底部一根细进度线表达（见 pillBar），
     * 那才是进度该待的地方——进度条在胶囊里，胶囊本身跟着字走。
     *
     * WRAP_CONTENT 会不会导致换文案时宽度跳动？会，而且这正是想要的：
     * 跳动的量就是文案差的量（「跑命令」→「生视频」两三个字），幅度很小；
     * 相比之下固定宽度让短文案留一大片空白，比跳一下更难看。
     */
    /**
     * 窗口参数。
     *
     * 位置策略：
     *  - 没拖过（winY == NO_Y）：保持原来的「水平居中 + 顶部固定偏移」，各形态默认值不同
     *  - 拖过：切到 Gravity.TOP|START，用绝对坐标 winX/winY，让用户能把它放到任意位置
     *
     * 为什么拖过之后要换 gravity：CENTER_HORIZONTAL 下 x 是「相对屏幕中线的偏移」，
     * 换算和夹取都得先知道 view 宽度；换成 TOP|START 后 x 就是左边距，拖动逻辑直接、
     * 夹到屏幕内也简单。代价是首次拖拽要先把当前居中位置折算成绝对坐标（见 beginDrag）。
     */
    private fun layoutParams(c: Context): WindowManager.LayoutParams {
        val dragged = winY != NO_Y
        val w = when (form) {
            FORM_DOT -> dp(c, DOT_DP)
            FORM_CARD -> cardWidth(c)
            else -> WindowManager.LayoutParams.WRAP_CONTENT
        }
        return WindowManager.LayoutParams(
            w,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            android.graphics.PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = if (dragged) Gravity.TOP or Gravity.START else Gravity.TOP or Gravity.CENTER_HORIZONTAL
            /*
             * 拖过之后必须重新夹一次 x。
             *
             * 场景：用户把胶囊拖到屏幕右边缘（圆点形态，宽 32dp），然后短按切成卡片——
             * 卡片宽是屏幕的 90%。若沿用原来的 winX，窗口左侧不动、右侧直接伸到屏幕外，
             * 用户看到的是一张被裁掉大半、还找不到「停止」按钮的卡片。
             * 宽度未知（WRAP_CONTENT = -2）时无从夹取，跳过。
             */
            x = if (dragged && w > 0) {
                winX.coerceIn(0, (c.resources.displayMetrics.widthPixels - w).coerceAtLeast(0))
            } else if (dragged) winX else 0
            y = effectiveY(c)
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
            it.setFill(COLOR_PANEL)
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
    }

    /* ---------------- 拖拽 / 形态切换 ---------------- */

    /** 当前形态下的默认 y（没被拖动过时使用）。卡片要下移到状态栏下方。 */
    private fun effectiveY(c: Context): Int =
        if (winY != NO_Y) winY else if (form == FORM_CARD) dp(c, 40) else dp(c, 12)

    /** 拖动中实时改窗口位置。只改 x/y，不重挂 view。 */
    private fun applyPosition() {
        val v = root ?: return
        val manager = wm ?: return
        val c = ctx ?: return
        runCatching { manager.updateViewLayout(v, layoutParams(c)) }
            .onFailure { Safe.warn("capsule.drag", it) }
    }

    /** 拖动结束：落盘位置，下次进来还在原地。 */
    private fun persistPosition() {
        val c = ctx ?: return
        val v = root ?: return
        // 夹在屏幕内：拖到边缘之外再回来时，至少还能看见一角
        val dm = c.resources.displayMetrics
        winX = winX.coerceIn(0, (dm.widthPixels - v.width).coerceAtLeast(0))
        winY = winY.coerceIn(0, (dm.heightPixels - v.height).coerceAtLeast(0))
        applyPosition()
        prefsRef?.let {
            it.capsuleX = winX
            it.capsuleY = winY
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
                    main.postDelayed(startDrag, longPressDelay)
                    true
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downRawX
                    val dy = e.rawY - downRawY
                    if (!dragging) {
                        // 移动超过系统阈值就取消长按：这是滑动不是长按拖拽
                        if (kotlin.math.abs(dx) > dp(c, 6) || kotlin.math.abs(dy) > dp(c, 6)) {
                            moved = true
                            main.removeCallbacks(startDrag)
                        }
                    } else {
                        // 长按成立后才启用绝对定位；首帧就把 winY 置成具体值，
                        // layoutParams 里据此切到 TOP|START，坐标与 downParam 同一套。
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

        pillTime = TextView(c).apply {
            setTextColor(COLOR_ACCENT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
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
        // 进度交给 PanelDrawable 自己画：它知道自己的 bounds，不需要外部算宽度，
        // 也没有「读 root.width 拿到上一帧值」的时序问题。
        // 展开态它自己会跳过不画（卡片里已有步骤流和百分比，再画一根条是重复信息）。
        // 圆点也不画：32dp 的圆里横贯一条进度线会把它切成两半，看着像坏图。
        panelDrawable?.setProgress(if (form == FORM_DOT) -1f else s.progress)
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

    /** 收起态图标跟着在做的事变，一眼能看出是在跑命令还是生图。 */
    private fun iconOf(title: String): String = when {
        title.contains("生图") -> "图"
        title.contains("生视频") -> "影"
        title.contains("命令") -> "⌘"
        title.contains("编译") -> "建"
        title.contains("界面") -> "点"
        title.contains("专家") -> "派"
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

    private fun cardWidth(c: Context): Int =
        (c.resources.displayMetrics.widthPixels * 0.9f).toInt()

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
    private const val FORM_DOT = 0
    /** 胶囊：图标 + 短标题 + 计时（默认形态） */
    private const val FORM_PILL = 1
    /** 卡片：完整步骤流 */
    private const val FORM_CARD = 2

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
