package dev.jishu.agent

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.graphics.Color
import dev.jishu.agent.core.CrashGuard
import dev.jishu.agent.ui.AppState
import dev.jishu.agent.ui.JiShuApp
import dev.jishu.agent.ui.JiShuTheme
import dev.jishu.agent.ui.jiShuColors

class MainActivity : ComponentActivity() {

    private companion object {
        const val REQ_NOTIFICATION = 1001
    }


    private lateinit var state: AppState

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 越早越好：AppState 构造里就会读库、起协程，晚装就漏掉那一段的崩溃
        CrashGuard.install(applicationContext)
        state = AppState(applicationContext)
        setContent {
            val cfg = state.themeConfig
            // 明暗三档在这里落定：跟随系统读系统深色；主色取当前明暗对应的那一槽。
            // uiMode 已声明进 manifest 的 configChanges：系统切深色只走
            // onConfigurationChanged 不重建 Activity，LocalConfiguration 更新后
            // isSystemInDarkTheme 重组刷新明暗，导航栈/AppState/输入原样保留
            // （重建会把 remember 的导航与未发送输入一起丢掉）。本应用没有
            // values-night 等夜间资源、状态栏色走 SideEffect 按主题底色同步，
            // 所以自行处理 uiMode 不会漏掉资源重载。
            val dark = cfg.resolvedDark(androidx.compose.foundation.isSystemInDarkTheme())
            JiShuTheme(
                colors = jiShuColors(dark, Color(cfg.accentArgbFor(dark)), cfg.radiusScale, cfg.glassAlpha),
                fontScale = cfg.fontScale,
            ) {
                JiShuApp(state)
            }
        }
        // 覆盖安装会摘掉无障碍服务，有 root 就顺手补回来（失败静默）
        state.healA11yOnStart()

        // 悬浮胶囊：机枢不在前台时用自绘胶囊告诉用户「它还在干活」。
        // 这里只注册监听，真正弹不弹由 CapsuleBus 按「有任务 + 不在前台 + 开关打开」判断。
        dev.jishu.agent.core.CapsuleBus.enabled = state.prefs.capsuleEnabled
        // 浮窗「停止」按钮接回真实停止逻辑：胶囊在 WindowManager 上、
        // 不持有 AppState（进程里 AppState 会重建，持有会成悬空引用），用注册回调解耦
        dev.jishu.agent.core.CapsuleBus.onStopRequest { state.stop() }
        dev.jishu.agent.runtime.CapsuleOverlay.install(applicationContext)

        // 可能是从别的 App「分享」进来的（首次启动即由分享触发）
        consumeShareIntent(intent)
        // 通知渠道（需要你 / 任务完成）与通知点击深链
        dev.jishu.agent.core.AgentNotifier.ensureChannels(applicationContext)
        consumeOpenIntent(intent)

        // 调试自检（仅 Debug 构建；files/selftest.json 存在时才跑）
        SelfTest.maybeRun(state, intent?.getStringExtra("selftest"))

        // 通知权限：定时任务结果与保活提醒都靠它（Android 13+ 需要用户点一次）
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            !askedNotification
        ) {
            // 只自动问一次：Android 13 之后二次请求不再弹窗，问也没用，改成被拒时给提示
            askedNotification = true
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIFICATION)
        }
    }

    /** am start 时若实例已在运行会走这里，自检需要它才能重复触发。 */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        consumeShareIntent(intent)
        consumeOpenIntent(intent)
        SelfTest.maybeRun(state, intent.getStringExtra("selftest"))
    }

    /**
     * 接住外部 App 分享过来的文本 / 图片 / 选中文字。
     *
     * 只做一件事：把它送进对话页的输入框。不自动发送，也不自动调模型——
     * 用户按分享往往还带着意图，替他把东西发出去反而添乱。
     */
    private fun consumeShareIntent(intent: Intent?) {
        intent ?: return
        val uris = ArrayList<Uri>()
        var text = ""

        when (intent.action) {
            Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE -> {
                text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty()
                @Suppress("DEPRECATION")
                if (intent.action == Intent.ACTION_SEND) {
                    (intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri)?.let { uris.add(it) }
                } else {
                    intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)?.let { uris.addAll(it) }
                }
            }
            Intent.ACTION_PROCESS_TEXT -> {
                text = intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString().orEmpty()
            }
            else -> return
        }

        // 两种取法都可能为空，剪贴数据兜底（有的 App 只塞 ClipData）
        if (uris.isEmpty()) {
            val clip = intent.clipData
            if (clip != null) for (i in 0 until clip.itemCount) clip.getItemAt(i).uri?.let { uris.add(it) }
        }
        if (text.isBlank() && uris.isEmpty()) return

        // 消费掉，避免旋屏/重建时再投递一次
        intent.removeExtra(Intent.EXTRA_TEXT)
        intent.removeExtra(Intent.EXTRA_STREAM)
        intent.removeExtra(Intent.EXTRA_PROCESS_TEXT)

        state.acceptShare(text.trim(), uris)
    }

    /**
     * 接住通知点击的深链参数：sessionId → 打开对应会话；teamId → 团队看板。
     *
     * 消费后立刻清掉 extra，避免 Activity 重建（旋屏/回调）时重复跳转。
     */
    private fun consumeOpenIntent(intent: Intent?) {
        intent ?: return
        val sid = intent.getLongExtra(dev.jishu.agent.core.AgentNotifier.EXTRA_OPEN_SESSION, 0L)
        val team = intent.getStringExtra(dev.jishu.agent.core.AgentNotifier.EXTRA_OPEN_TEAM).orEmpty()
        if (sid <= 0L && team.isBlank()) return
        intent.removeExtra(dev.jishu.agent.core.AgentNotifier.EXTRA_OPEN_SESSION)
        intent.removeExtra(dev.jishu.agent.core.AgentNotifier.EXTRA_OPEN_TEAM)
        state.openFromNotification(sid, team)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_NOTIFICATION) return
        val granted = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            // 不提示的话用户只会发现「定时任务跑了但没通知」，找不到原因
            state.shell.notice = "通知权限未开启：定时任务与长任务的提醒不会显示。可到系统设置→应用→机枢→通知里手动开启。"
        }
    }

    private var askedNotification = false

    override fun onResume() {
        super.onResume()
        state.refreshA11y()
        // 回到机枢时收起胶囊：用户在界面上已经能看到进度条，再叠一层浮窗是噪音
        dev.jishu.agent.core.CapsuleBus.setForeground(true)
    }

    override fun onPause() {
        // 只按 Activity 的 pause 判断会误判（下拉通知栏、弹权限框都会 pause），
        // 所以这里等到「真的没有可见 Activity」再交给 isChangingConfigurations 兜底。
        if (!isChangingConfigurations) {
            dev.jishu.agent.core.CapsuleBus.setForeground(false)
        }
        super.onPause()
    }

    override fun onDestroy() {
        state.dispose()
        super.onDestroy()
    }
}
