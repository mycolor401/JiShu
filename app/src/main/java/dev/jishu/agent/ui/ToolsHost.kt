package dev.jishu.agent.ui

import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import dev.jishu.agent.core.McpServerConfig
import dev.jishu.agent.core.Prefs
import dev.jishu.agent.tools.SkillImporter
import dev.jishu.agent.tools.Skills
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 工具与能力 host 状态（设置改二级页批 3，照 SettingsHostState 先例）。
 *
 * 为什么上提：一级列表与三级页是两个组合，切页即销毁。编辑弹窗状态
 * （editMcp/技能查看新建/记忆管理/团队派发）、技能导入进度与结果、
 * 无障碍自检报告若留在页面 remember 里，进三级页再返回就全部重建；
 * 技能导入的 SAF 回调更是异步的，页面销毁后回调无处落。
 * host 由 AppState 持有、随 App 存活，页面只读 host。
 */
class ToolsHostState(
    private val p: Prefs,
    /** AppState 的 Main scope：导入/删除技能等异步活不随页面销毁。 */
    val scope: CoroutineScope,
) {
    val reportState = mutableStateOf("")
    var report by reportState
    val busyA11yState = mutableStateOf(false)
    var busyA11y by busyA11yState
    // MCP 服务器管理：工具页是唯一入口（添加/编辑/停用都在这，设置页不再留一份）
    val editMcpState = mutableStateOf<McpServerConfig?>(null)
    var editMcp by editMcpState
    // 多 Agent 团队弹窗状态：原先提升到页面级防滚出屏幕被带走，现随 host 跨页存活
    val teamMapPickerState = mutableStateOf<String?>(null)
    var teamMapPicker by teamMapPickerState
    val teamShowDispatchState = mutableStateOf(false)
    var teamShowDispatch by teamShowDispatchState
    val probeState = mutableStateOf("")
    var probe by probeState
    // 技能导入：SAF 选文件是异步的，落盘后要刷新计数；失败原因就地回显在技能页里
    val importingSkillState = mutableStateOf(false)
    var importingSkill by importingSkillState
    val skillMsgState = mutableStateOf("")
    var skillMsg by skillMsgState
    val skillMsgErrState = mutableStateOf(false)
    var skillMsgErr by skillMsgErrState
    val viewSkillNameState = mutableStateOf("")
    var viewSkillName by viewSkillNameState
    val viewSkillOpenState = mutableStateOf(false)
    var viewSkillOpen by viewSkillOpenState
    val newSkillOpenState = mutableStateOf(false)
    var newSkillOpen by newSkillOpenState
    // 技能超过 6 个时默认只铺前 6 格，其余折成一行「另有 N 个」
    val showAllSkillsState = mutableStateOf(false)
    var showAllSkills by showAllSkillsState
    // 记忆宫殿管理弹窗（查看/编辑/删除/导出长期记忆）
    val memoryOpenState = mutableStateOf(false)
    var memoryOpen by memoryOpenState
    // 自动沉淀开关的界面态：直接写 prefs 不触发重组，本地 state 让开关立刻跟手
    val autoMemoryState = mutableStateOf(p.autoMemoryExtract)
    var autoMemory by autoMemoryState
    // 记忆条数徽标：进页面读一次 + memoryVersion 变化（自动沉淀落库）时重读
    val memoryCountState = mutableStateOf(0)
    var memoryCount by memoryCountState
    // 技能列表：首帧由页面同步填（runtime 在 host 构造时还不能保证就绪），之后导入/删除时刷新
    val skillsState = mutableStateOf<List<Pair<String, String>>>(emptyList())
    var skills by skillsState
    var skillsLoaded = false
    // 有 root 才把「一键开启」摆出来，没 root 就老老实实引导去系统设置页
    val rootOkState = mutableStateOf(false)
    var rootOk by rootOkState

    /** 技能导入 SAF 启动口：launcher 常驻 App 根级（ToolsSafHost），页面点按调这里。 */
    var launchSkillPicker: (() -> Unit)? = null

    fun reloadSkills(app: AppState) {
        skills = Skills.list(app.runtime()).map { it.first to it.second }
        skillsLoaded = true
    }
}

/**
 * 技能导入 SAF launcher 常驻 App 根级（照 SettingsSafHost 先例）：
 * 技能三级页销毁（返回一级列表）时导入回调依然有效，结果写 host。
 * MIME 刻意用通配：部分 ROM 没注册 text/markdown，指定类型会把 .md 直接灰掉选不中；
 * 真正的类型判断放在 SkillImporter 里按魔数+扩展名做。
 */
@Composable
fun ToolsSafHost(app: AppState) {
    val ctx = LocalContext.current
    val host = app.toolsHost
    val skillPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) host.scope.launch {
            host.importingSkill = true
            host.skillMsg = ""
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val dn = runCatching {
                        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                            ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
                    }.getOrNull()
                    SkillImporter.import(ctx, uri, dn)
                }
            }
            host.importingSkill = false
            res.onSuccess {
                host.skillMsgErr = false
                host.skillMsg = if (it.overwrote) "已更新技能：${it.name}" else "已导入技能：${it.name}"
                host.reloadSkills(app)
            }.onFailure {
                host.skillMsgErr = true
                host.skillMsg = "导入失败：${it.message ?: it.javaClass.simpleName}"
            }
        }
    }
    host.launchSkillPicker = { skillPicker.launch(arrayOf("*/*")) }
}
