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
 * 不含分页的开合状态（envOpen*）：那 6 个开关语义上属于设置页的 Linux 分区，
 * 但它们的写点只在 SettingsScreen 内部，留作后续单独处理更安全。
 */
class UiShellState {

    /** 设置页当前展开的分区 id（空=全收起） */
    var settingsOpen by mutableStateOf("")

    /** 能力页当前展开的分区 id */
    var toolsExpanded by mutableStateOf<String?>(null)

    /** 切页请求：-1 表示无请求。分享进来时要跳到对话页。 */
    var tabRequest by mutableStateOf(-1)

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

    /** 配置变更信号：模型切换 / 思考等级变化时递增，让 Compose 重组 */
    var configVersion by mutableStateOf(0)
        private set

    /** 递增配置版本，模型或思考等级改动后调用 */
    fun bumpConfigVersion() {
        configVersion += 1
    }
}
