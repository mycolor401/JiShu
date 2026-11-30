package dev.jishu.agent.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * 版本控制领域（AppState 拆分第 4 块）。
 *
 * 4 个字段全部描述「当前工作区的 git 状态」。原来是散在 AppState 里的裸
 * `var x by mutableStateOf`，没有任何方法与之绑定，是最好搬的一块。
 *
 * [showRollback] 严格说是 UI 弹窗开关，但它的语义就是 git 回滚面板，
 * 放这里比放 UiShellState 更贴近使用方（GitTool 与回滚按钮都读它）。
 */
class GitState {
    /** 当前分支名，git 工具与顶栏 chip 都读它 */
    var currentBranch by mutableStateOf("main")

    /** 工作区是否有未提交改动（决定「撤回」按钮是否可用） */
    var gitDirty by mutableStateOf(false)

    /** git 命令执行中：防连点重复执行 */
    var gitBusy by mutableStateOf(false)

    /** 回滚确认面板是否展开 */
    var showRollback by mutableStateOf(false)
}
