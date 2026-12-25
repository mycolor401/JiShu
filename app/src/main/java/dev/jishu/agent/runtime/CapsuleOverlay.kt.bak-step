package dev.jishu.agent.runtime

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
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
 *  - 收起：状态栏中间一颗黑胶囊，左侧圆底图标 + 右侧短文字；
 *  - 点开：展开成下方的大卡片，图标 + 大标题 + 副标题 + 操作按钮。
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

    // 展开态控件
    private var cardBox: LinearLayout? = null
    private var cardIcon: TextView? = null
    private var cardTitle: TextView? = null
    private var cardDetail: TextView? = null
    private var cardTime: TextView? = null
    private var cardStop: TextView? = null

    private var pulseOn = false

    private var ctx: Context? = null
    private var attached = false
    private var lastState = CapsuleBus.State()
    private var foreground = false

    /** 当前是否展开成卡片 */
    private var expanded = false

    /** 上一次布局时是否为展开态：尺寸变了就得整窗重挂，否则触摸区域错位 */
    private var lastExpanded = false

    /* ---------- 性能优化用的变更检测缓存 ----------
     * 状态回调一秒可能来好几次（Progress / ToolStarted / 工具内部进度），
     * 每次都重算文案、重建背景、跨进程重排版纯属浪费。这几项记住上次的值，
     * 没变就跳过对应的 UI 写入。
     */
    private var shapeApplied: Boolean? = null
    private var lastTitle = ""
    private var lastDetail = ""
    private var lastTime = ""

    private val ticker = object : Runnable {
        override fun run() {
            val s = lastState
            if (!s.active) return
            // 每秒只动「时间」这一个 TextView：早先这里调的是 show()，
            // 那会把标题/图标/明细/百分比全重算一遍、重建 GradientDrawable、
            // 还额外走一次跨进程 updateViewLayout，等于主线程每秒一次无谓布局。
            val txt = elapsedText(s.startedAt)
            if (expanded) cardTime?.text = "已用 $txt" else pillTime?.text = txt
            main.postDelayed(this, 1000)
        }
    }

    /** 进程启动时调一次：注册监听 + 起 WindowManager 引用。重复调用安全。 */
    fun install(c: Context) {
        if (attached) return
        ctx = c.applicationContext
        wm = c.applicationContext.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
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
            // 任务结束就回到收起态，避免下一轮还停在上一次展开的卡片上
            if (!s.active) expanded = false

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
                root?.parent != null &&
                expanded == lastExpanded
            if (unchanged) {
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
        // applyShape 会 new GradientDrawable + setPadding + 改两个子容器的 visibility，
        // 每次状态回调都做一遍等于每秒几次无谓重绘。
        if (expanded != shapeApplied) {
            applyShape()
            shapeApplied = expanded
        }

        // 文案按「变了才写」更新：TextView.setText 内部会比对旧值，
        // 但拼串、iconOf 这类计算没必要每秒跑。
        val title = s.title
        if (title != lastTitle) {
            lastTitle = title
            pillText?.text = shortTitle(title)
            cardTitle?.text = title
            cardIcon?.text = iconOf(title)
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

        if (v.parent == null) {
            runCatching { manager.addView(v, layoutParams(c)) }
                .onFailure { Safe.warn("capsule.add", it) }
        } else if (expanded != lastExpanded) {
            // 收起 ↔ 展开是「尺寸变了」的形态切换，必须整窗重挂。
            // 只 updateViewLayout 时实测触摸区域仍停在旧位置：点展开出来的「停止」按钮
            // 会落到外层容器的范围里，表现成「点停止只是折叠了一下」，按钮永远点不到。
            // 重挂一次代价是一次 addView，对这种低频交互完全可接受。
            runCatching { manager.removeView(v) }
            runCatching { manager.addView(v, layoutParams(c)) }
                .onFailure { Safe.warn("capsule.relayout", it) }
        }
        // 同一形态下位置/尺寸没变，就不要每次状态回调都调 updateViewLayout：
        // 那是跨进程调用。只有首次挂载和形态切换时才需要重新排版。
        if (v.parent == null || lastExpanded != expanded) {
            runCatching { manager.updateViewLayout(v, layoutParams(c)) }
                .onFailure { Safe.warn("capsule.layout", it) }
        }
        lastExpanded = expanded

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
                expanded = false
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
     */
    private fun layoutParams(c: Context): WindowManager.LayoutParams =
        WindowManager.LayoutParams(
            if (expanded) cardWidth(c) else WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            android.graphics.PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = if (expanded) dp(c, 40) else dp(c, 12)
        }

    /** 收起态是胶囊，展开态是卡片：同一个容器换圆角与配色。只在形态变化时调一次。 */
    private fun applyShape() {
        val v = root ?: return
        val c = ctx ?: return
        // 背景对象复用：同一形态下反复 new GradientDrawable 会触发无谓重绘
        val bg = v.background as? GradientDrawable ?: GradientDrawable()
        bg.cornerRadius = dp(c, 26).toFloat()
        bg.setColor(if (expanded) COLOR_CARD else COLOR_PILL)
        bg.setStroke(if (expanded) dp(c, 1) else 0, COLOR_CARD_STROKE)
        v.background = bg
        v.setPadding(
            if (expanded) dp(c, 18) else dp(c, 5),
            if (expanded) dp(c, 18) else dp(c, 5),
            if (expanded) dp(c, 18) else dp(c, 14),
            if (expanded) dp(c, 18) else dp(c, 5),
        )
        pillRow?.visibility = if (expanded) View.GONE else View.VISIBLE
        cardBox?.visibility = if (expanded) View.VISIBLE else View.GONE
    }

    /* ---------------- 视图构建 ---------------- */

    private fun build(c: Context): LinearLayout {
        val box = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            // 收起态点击 → 展开成卡片（对齐系统流体云：先点开看详情，再决定操作）
            setOnClickListener {
                expanded = !expanded
                show(lastState)
            }
        }

        /* ---------- 收起态：黑胶囊 ---------- */
        // 高度对齐系统胶囊：图标 26dp + 上下 5dp ≈ 36dp 视觉高度
        pillRow = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        pillIcon = TextView(c).apply {
            setTextColor(Color.parseColor("#FFD84D"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#33FFD84D"))
            }
            text = "枢"
            layoutParams = LinearLayout.LayoutParams(dp(c, 26), dp(c, 26))
        }
        pillRow!!.addView(pillIcon)

        pillText = TextView(c).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(c, 8), 0, 0, 0)
            text = "机枢工作中"
        }
        pillRow!!.addView(pillText)

        pillTime = TextView(c).apply {
            setTextColor(Color.parseColor("#FFD84D"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(dp(c, 8), 0, dp(c, 2), 0)
            text = "0s"
        }
        pillRow!!.addView(pillTime)
        box.addView(pillRow)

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
            setTextColor(Color.parseColor("#FFD84D"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#33FFD84D"))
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
            setTextColor(Color.parseColor("#B3FFFFFF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(0, dp(c, 4), 0, 0)
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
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
                setColor(Color.parseColor("#3DFFFFFF"))
            }
            setOnClickListener {
                // 停止当前回合：由 AppState 注册的回调执行，so overlay 不依赖 UI 层
                CapsuleBus.requestStop()
                expanded = false
                show(lastState)
            }
        }
        headRow.addView(cardStop)
        cardBox!!.addView(headRow)

        val footRow = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(c, 14), 0, 0)
        }
        cardTime = TextView(c).apply {
            setTextColor(Color.parseColor("#80FFFFFF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            text = "已用 0s"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        footRow.addView(cardTime)

        val openApp = TextView(c).apply {
            setTextColor(Color.parseColor("#FFD84D"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            text = "回到机枢 ›"
            setOnClickListener { openMain() }
        }
        footRow.addView(openApp)
        cardBox!!.addView(footRow)

        box.addView(cardBox)
        return box
    }

    private fun openMain() {
        val c = ctx ?: return
        runCatching {
            c.startActivity(
                Intent(c, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            )
        }
        expanded = false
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
     * 胶囊在状态栏里可用宽度很有限（实测整条约 800px，左边还有时间、右边有信号），
     * 放完整标题一定被 ellipsize 截断，观感比短标题更差。
     */
    private fun shortTitle(title: String): String = when {
        title.contains("生视频") -> "机枢·生视频"
        title.contains("生图") -> "机枢·生图"
        title.contains("命令") -> "机枢·跑命令"
        title.contains("编译") -> "机枢·编译"
        title.contains("界面") -> "机枢·操作界面"
        title.contains("专家") -> "机枢·派专家"
        title.isBlank() -> "机枢工作中"
        title.length <= 12 -> title
        else -> title.take(12)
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

    // 颜色常量化：早先每帧都 Color.parseColor("#F2000000")，解析字符串比用常量贵得多。
    // 注意这里是 object 内部，不能再套 companion object（Kotlin 不允许）。
    private val COLOR_PILL = Color.parseColor("#F2000000")
    private val COLOR_CARD = Color.parseColor("#F21B1F2A")
    private val COLOR_CARD_STROKE = Color.parseColor("#1FFFFFFF")
}
