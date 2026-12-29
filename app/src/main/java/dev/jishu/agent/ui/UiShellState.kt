package dev.jishu.agent.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * 界面壳状态（AppState 拆分第 8 块）：展开分区、切页请求、提示条、各类开关。
 *
 * 这批字段的共同点：**它们只影响「界面现在长什么样」，不影响业务判断**。
 * 之前散在 AppState 各处，读它们的 Composable 会被业务状态的变化牵连重组；
 * 集中到一个对象后，改业务状态不再让展开面板失效。
 *
 * 设置页 Linux 分区的 6 个展开开关（envOpen*）拆分第二轮第 5 步已归位到这里，
 * AppState 留同名转发，SettingsScreen/App 的既有读写写法不变。
 */
class UiShellState {

    /** 设置页当前展开的分区 id（空=全收起） */
    var settingsOpen by mutableStateOf("")

    /** 管理中心当前分类（ai / agent / general / device / about）；从子页返回时保留，不用重新找 */
    var settingsTab by mutableStateOf("tools")

    /** 能力页当前展开的分区 id */
    var toolsExpanded by mutableStateOf<String?>(null)

    /** 中枢页「状态与自动化」旧卡片折叠区的展开态（切 tab 回来保持） */
    var hubLegacyOpen by mutableStateOf(false)

    /** 设置页 Linux 环境卡各分区展开态：环境总览 / Linux 环境 / apt 换源 / 构建工具 / 插件 / 工具 */
    var envOpenEnv by mutableStateOf(false)
    var envOpenLinux by mutableStateOf(false)
    var envOpenApt by mutableStateOf(false)
    var envOpenBuild by mutableStateOf(false)
    var envOpenPlugin by mutableStateOf(false)
    var envOpenTool by mutableStateOf(false)

    /**
     * 跨页面跳转意图（取代旧的 tabRequest 数字约定）：App.kt 消费后置回 null。
     * Home 为唯一一级页，其余页面一律压栈；具体栈形见 AppNavigator.apply。
     */
    var navIntent by mutableStateOf<NavIntent?>(null)

    /** 任务审查子页（tab 9）当前查看的团队任务 id */
    var reviewTaskId by mutableStateOf("")

    /** 文档全屏阅读浮层请求（null = 未打开） */
    var docRequest by mutableStateOf<dev.jishu.agent.core.DocRequest?>(null)

    /** 全局提示条文字（会自动消失，不适合承载必须常驻的信息） */
    var notice by mutableStateOf("")

    /** 停止按钮的二次确认 */
    var showStopConfirm by mutableStateOf(false)

    /** 正在撤回上一条提问：DB 删除是异步的，这期间必须挡住发送 */
    var rollingBack by mutableStateOf(false)

    /** 无障碍服务是否已连接（可以真正调用界面工具） */
    var a11yReady by mutableStateOf(false)

    /** 系统设置里是否已勾选本 App 的无障碍服务（与服务是否连上是两件事） */
    var a11yEnabled by mutableStateOf(false)

    /**
     * 已经「跳到底部」过的会话 id。
     *
     * 为什么放到全局：jumpPending 原来用 remember 存在 ChatScreen 里，
     * 切到别的 tab 时组合销毁，切回来又重置成 true，于是每次进对话页都强制
     * scrollToBottom 一次——明明已经停在底部，画面还是会抖一下。
     * 记住「这个会话跳过了」就不会重复跳；换会话时 id 变了仍会正常跳。
     */
    var scrolledSessionId by mutableStateOf(0L)

    /**
     * 需要跳到最底部的会话 id（-1 表示不需要）。
     *
     * 只在「切换会话 / 冷启动」时置位，跳完立刻清零。
     * 这样切 tab 回来时它已经是 -1，列表位置原样保留——
     * 这就是「对话页也能停在原来看的地方」的关键：原来 jumpPending 是
     * ChatScreen 的本地 remember，切 tab 组合销毁后重置为 true，每次都强制跳底。
     */
    var jumpToBottomSessionId by mutableStateOf(-1L)

    /**
     * 切会话时要恢复的阅读位置（列表项索引 / 项内偏移）。
     *
     * 三个字段一组，[restoreScrollSessionId] 等于当前会话 id 时才生效。
     * 为什么带会话 id 而不是一个布尔量：恢复动作发生在消息异步加载完、列表测量完**之后**，
     * 这中间用户可能又切走了；没有 id 校验就会把 A 会话的位置滚到 B 会话上。
     *
     * 索引指的是分组后 LazyColumn 的 item 序号（不是消息条数），见 Prefs.scrollPosOf。
     */
    var restoreScrollSessionId by mutableStateOf(-1L)
    var restoreScrollIndex by mutableStateOf(0)
    var restoreScrollOffset by mutableStateOf(0)

    /** 清掉待恢复位置：新会话、无历史记录、恢复完成后都调它 */
    fun clearRestoreScroll() {
        restoreScrollSessionId = -1L
        restoreScrollIndex = 0
        restoreScrollOffset = 0
    }

    /**
     * 请求把指定会话恢复到某个阅读位置。
     *
     * 顺带把跳底请求撤掉并关掉自动跟随——否则消息一变，跟随逻辑会立刻
     * scrollToBottom，把刚恢复的位置又拽回底部。
     */
    fun requestRestoreScroll(sessionId: Long, index: Int, offset: Int) {
        restoreScrollSessionId = sessionId
        restoreScrollIndex = index.coerceAtLeast(0)
        restoreScrollOffset = offset
        jumpToBottomSessionId = -1L
        followBottom = false
    }

    /**
     * 是否自动跟随最新消息。
     *
     * 原来这是 ChatScreen 里的本地状态，切会话时不会重置：如果切走前你停在底部
     * （follow=true），切到新会话后 messages 一变，effect 仍然执行 scrollToBottom，
     * 把 reload() 刚恢复好的阅读位置又拽回底部。
     * 提到这里之后，切会话可以显式关掉跟随，直到用户自己滚到底部才重新打开。
     */
    var followBottom by mutableStateOf(true)

    /**
     * 软键盘是否弹出。
     *
     * 提升到全局的原因：键盘弹出时要隐藏底部导航（让键盘直接贴在输入框下面），
     * 而导航在 App.kt、键盘检测在 ChatScreen，只有放到这里两边才都能读到。
     */
    var keyboardOpen by mutableStateOf(false)

    /**
     * 软键盘当前占用的高度（px，0 = 未弹出）。
     *
     * 为什么要单独记高度而不是读 WindowInsets.ime：本 App 用 adjustResize，
     * 窗口本身已经被压矮，WindowInsets.ime 恒为 0。选择面板是独立 Dialog 窗口
     * （还设了 ADJUST_NOTHING），更拿不到 IME inset——只能用 ChatScreen 里
     * 「根视图高度 - 可见区域底部」实测出来的这个数，自己把面板抬上去。
     */
    var keyboardHeightPx by mutableStateOf(0)

    /** 配置变更信号：模型切换 / 思考等级变化时递增，让 Compose 重组 */
    var configVersion by mutableStateOf(0)
        private set

    /** 递增配置版本，模型或思考等级改动后调用 */
    fun bumpConfigVersion() {
        configVersion += 1
    }
}
