package dev.jishu.agent.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * 插件套件 + 脚本库的运行期状态（AppState 拆分第 6 块）。
 *
 * 两类放在一起，因为它们共享同一个模式：**都是「有一件后台任务在跑，界面要显示进度」**。
 * 字段少、边界清楚，属于拆分末尾收尾的一块。
 *
 * 注意：脚本的存储（ScriptStore）不在这里，它是 AppState 里的 `val scripts`，
 * 因为 script_* 工具与 UI 共用同一份文件存储，那个对象要跨层级传。这里只管状态。
 */
class PluginState {

    /** 正在安装的 bundle id（null=空闲） */
    var pluginBusy by mutableStateOf<String?>(null)
        private set

    /** 安装结果提示 */
    var pluginMsg by mutableStateOf("")
        private set

    fun beginInstall(bundleId: String) {
        pluginBusy = bundleId
        pluginMsg = ""
    }

    fun finishInstall(msg: String) {
        pluginMsg = msg
        pluginBusy = null
    }

    fun setMsg(msg: String) {
        pluginMsg = msg
    }

    /** 只清忙碌标记（结果消息稍后再单独设） */
    fun setBusyNull() {
        pluginBusy = null
    }
}

/**
 * 脚本库运行期状态。列表版本号、正在跑的脚本、逐步日志。
 */
class ScriptState {

    /** 列表版本号：File 变化不会触发重组，靠它手动刷新 */
    var scriptsVersion by mutableStateOf(0)
        private set

    /** 正在跑的脚本名；非 null 时页面上显示运行中并禁掉别的运行入口 */
    var runningScript by mutableStateOf<String?>(null)

    /**
     * 脚本逐步日志（实时追加），跑完替换成完整报告。
     *
     * 初始值留空，真正的历史日志由 AppState 在 IO 线程补上：
     * 原来构造时就调 restoreScriptLog()，而它是「列目录 + 逐个 readText + JSON 解析」
     * 全量扫一遍 scripts/，跑在 AppState 构造里就是主线程磁盘 IO，
     * 脚本攒到几十个时首帧会明显发顿。日志晚几十毫秒出现毫无影响。
     */
    var scriptLog by mutableStateOf("")
        private set

    /** 列表有变动时调用，让 UI 重新读目录 */
    fun bumpVersion() {
        scriptsVersion += 1
    }

    /** 语义化别名：界面「刷新」按钮直接调它 */
    fun refreshScripts() = bumpVersion()

    fun appendLog(line: String) {
        scriptLog = if (scriptLog.isEmpty()) line else scriptLog + "\n" + line
    }

    fun replaceLog(text: String) {
        scriptLog = text
    }

    fun finishRun() {
        runningScript = null
    }
}
