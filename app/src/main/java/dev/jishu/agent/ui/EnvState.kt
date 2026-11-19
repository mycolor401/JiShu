package dev.jishu.agent.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Linux 环境领域（AppState 拆分第 3 块）。
 *
 * 覆盖三类状态，共同点是「都描述这台手机里的 proot 环境」：
 * 1. 环境总览：自检文本、检测中标记；
 * 2. 可选工具一键装：每个工具的安装状态；
 * 3. 在线搭构建工具 + apt 换源：长任务进度与结果。
 *
 * 字段里 4 个是 `private set`（envStatus / envBusy / envToolState / buildEnvStep），
 * 迁移时改成普通可写属性——它们本来只被 AppState 内部写，搬到独立类后外部写会
 * 破坏状态机，所以由类自己持有并对外只读：见各属性的 [private set] 说明。
 *
 * 环境面板的 6 个展开开关（envOpen*）不在这里：它们是纯 UI 壳状态，
 * 放 [UiShellState] 更合适，混进来会让这个类开始依赖 Compose 布局语义。
 */
class EnvState(
    private val scope: CoroutineScope,
    private val probe: suspend () -> String,
) {

    /** 环境自检文本（root shell 跑一次，展示 proot/rootfs/版本/体积） */
    var envStatus by mutableStateOf("")
        private set

    /** 环境自检进行中：防连点重复跑 root shell */
    var envBusy by mutableStateOf(false)
        private set

    /** 每个工具的运行时状态文本：未检测 / …检测中 / …安装中 / ✅已装 / ❌失败 / ⬜未装 */
    var envToolState by mutableStateOf<Map<String, String>>(emptyMap())
        private set

    /** 在线搭建构建工具进行中 */
    var buildEnvBusy by mutableStateOf(false)
        private set

    /** 在线搭建构建工具的结果提示 */
    var buildEnvMsg by mutableStateOf<String?>(null)

    /** 实时步骤（轮询 guest 命令写的进度文件），如「第 2/6 步：apt 安装 JDK21」 */
    var buildEnvStep by mutableStateOf("")
        private set

    /** apt 换源进行中 */
    var aptBusy by mutableStateOf(false)
        private set

    /** apt 换源结果 */
    var aptResult by mutableStateOf<String?>(null)
        private set

    fun envToolStatus(id: String): String = envToolState[id] ?: "未检测"

    /* ---------------- 由 AppState 驱动的写入口 ---------------- */

    /**
     * 跑一次环境自检。[probe] 返回要展示的文本，实现在 AppState 里
     * （它需要 runtime() 与 nativeLibraryDir，属于 Android 侧能力）。
     *
     * 拼在这里而不是搬过去：这个类只负责状态机（防重入、异常兜底），
     * 具体怎么探测属于业务，留在 AppState 才不会把它变成半个 Service。
     */
    fun refreshEnvStatus() {
        if (envBusy) return
        envBusy = true
        scope.launch {
            val txt = runCatching { probe() }.getOrElse { "环境自检失败：${it.message}" }
            envStatus = txt
            envBusy = false
        }
    }

    fun applyEnvStatus(text: String) {
        envStatus = text
    }

    fun markEnvTool(id: String, state: String) {
        envToolState = envToolState + (id to state)
    }

    fun applyEnvToolState(map: Map<String, String>) {
        envToolState = map
    }

    fun beginBuildEnv() {
        buildEnvBusy = true
        buildEnvMsg = null
        buildEnvStep = ""
    }

    fun updateBuildEnvStep(step: String) {
        buildEnvStep = step
    }

    fun finishBuildEnv(msg: String?) {
        buildEnvMsg = msg
        buildEnvBusy = false
    }

    fun beginApt() {
        if (aptBusy) return
        aptBusy = true
        aptResult = null
    }

    fun finishApt(result: String) {
        aptResult = result
        aptBusy = false
    }
}
