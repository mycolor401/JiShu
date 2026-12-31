package dev.jishu.agent.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * 页面标识。Home（对话页）是唯一一级页，其余一律压栈打开：
 * Hub 中枢、Settings 设置、Tools 能力与工具（从设置进入）、Sessions 会话管理、Sub 旧子页 4..8、Review 任务审查（旧 tab 9）。
 */
sealed interface Screen {
    data object Home : Screen
    data object Hub : Screen
    data object Settings : Screen
    data object Tools : Screen
    /** 全屏「会话管理」二级页（取代旧的会话弹窗） */
    data object Sessions : Screen
    data class Sub(val id: Int) : Screen
    data class Review(val taskId: String) : Screen
    /** 管理中心二级页：id 复用旧分区 id（model/agent/prompts/…），搜索/Hub 跳转字符串零改动。 */
    data class SettingsSection(val id: String) : Screen
    /** 工具类二级页：id 复用旧卡片 id（ui/team/mcp/…），入口在管理中心一级。 */
    data class ToolsSection(val id: String) : Screen
    /** 编辑页（三级/四级）：kind=model/quick/schedule/…，targetId 空串=新建。批 2/4 接入内容。 */
    data class Editor(val kind: String, val targetId: String = "") : Screen
}

/** 跨页面跳转意图：取代旧的 shell.tabRequest 数字约定。section 用于指定要展开的分区（如 team / auto）。 */
data class NavIntent(val screen: Screen, val section: String? = null)

/**
 * 页面栈：Home 为底；open 压栈、back 弹栈。
 *
 * 为什么自己写而不用 Navigation-Compose：全 App 只有 6 种页面、不需要路由参数序列化/深链 URI 解析，
 * 栈结构几十行就能看清；外部意图（通知、分享、提问）用 apply 重建一条确定的返回路径，
 * 保证「返回」永远落回 来源页/中枢/对话页，而不是弹到某个无关页面。
 */
class AppNavigator {
    var stack by mutableStateOf(listOf<Screen>(Screen.Home))
        private set

    val current: Screen get() = stack.last()
    val canGoBack: Boolean get() = stack.size > 1

    /**
     * 最近一次导航的方向：+1 推入（进更深的页），-1 返回。
     * 转场动画按它判方向，不再按页面层级猜——同级推入（编辑页→编辑页、
     * 工具分区→工具分区）以前被层级判成「返回」，动画方向反着走，
     * 看起来就像返回没动画/进页在往回退。
     */
    var direction by mutableStateOf(1)
        private set

    /** 压栈打开（与栈顶相同则忽略，避免连点叠出两层一样页面）。 */
    fun open(s: Screen) {
        if (stack.last() != s) {
            direction = 1
            stack = stack + s
        }
    }

    /** 弹栈返回；已在根页返回 false，由调用方决定退出还是问一句。 */
    fun back(): Boolean {
        if (stack.size <= 1) return false
        direction = -1
        stack = stack.dropLast(1)
        return true
    }

    /**
     * 外部/深链意图：重建一条确定的栈。
     * - Home：回到主屏
     * - Hub：Home → Hub
     * - Settings：Home → Settings；带 section 时再压 SettingsSection(section)
     *   （section=tools 是旧中间层口径，兼容落回管理中心一级，工具入口都在那里）
     * - Tools：旧中间层已取消，兼容意图落管理中心一级；带 section 直达 ToolsSection(section)
     * - Sessions：Home → Sessions（会话管理全屏页，返回回主屏）
     * - Review：Home → Hub → Review（返回必然先回中枢）
     * - Sub：在当前栈上压栈（对话页的虚拟屏预览返回仍回对话页；能力页里打开返回回能力页）
     */
    fun apply(intent: NavIntent) {
        val oldSize = stack.size
        stack = when (val s = intent.screen) {
            Screen.Home -> listOf(Screen.Home)
            Screen.Hub -> listOf(Screen.Home, Screen.Hub)
            Screen.Settings -> when (val sec = intent.section) {
                null, "" -> listOf(Screen.Home, Screen.Settings)
                // 旧「工具与能力」中间层已取消：section=tools 落管理中心一级（工具入口已并入）
                "tools" -> listOf(Screen.Home, Screen.Settings)
                else -> listOf(Screen.Home, Screen.Settings, Screen.SettingsSection(sec))
            }
            Screen.Tools -> when (val sec = intent.section) {
                null, "" -> listOf(Screen.Home, Screen.Settings)
                else -> listOf(Screen.Home, Screen.Settings, Screen.ToolsSection(sec))
            }
            // 旧 section=tools 分区页同样落回一级，不再有中间层
            is Screen.SettingsSection ->
                if (s.id == "tools") listOf(Screen.Home, Screen.Settings)
                else listOf(Screen.Home, Screen.Settings, s)
            is Screen.ToolsSection -> listOf(Screen.Home, Screen.Settings, s)
            is Screen.Editor -> if (stack.last() == s) stack else stack + s
            Screen.Sessions -> listOf(Screen.Home, Screen.Sessions)
            is Screen.Review -> listOf(Screen.Home, Screen.Hub, s)
            is Screen.Sub -> if (stack.last() == s) stack else stack + s
        }
        // 栈变浅=返回方向；同深或变深（深链直达/同级跳转）按推入走
        direction = if (stack.size < oldSize) -1 else 1
    }

    companion object {
        /** 旧 tabRequest 数字 → 页面映射（仅单测/排查用，生产路径不再写数字）。 */
        fun legacyScreen(t: Int): Screen? = when (t) {
            0 -> Screen.Home
            1 -> Screen.Hub
            2 -> Screen.Tools
            3 -> Screen.Settings
            4, 5, 6, 7, 8 -> Screen.Sub(t)
            else -> null
        }
    }
}
