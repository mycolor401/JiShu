package dev.jishu.agent.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Backup
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Cast
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Compress
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.MonitorHeart
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material.icons.outlined.SpaceDashboard
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.ui.graphics.vector.ImageVector

/**
 * 收藏夹里能放的东西：一个可跳转或可当场执行的内置功能。
 *
 * 目录是代码里的单一真源：管理中心从这里勾选，右侧面板从这里渲染，
 * 两边永远对得上；用户只存 id + 自定义名字，不存快照。
 */
data class FeatureEntry(
    val id: String,
    val title: String,
    val subtitle: String,
    /** 分组名，用于在选择弹窗里归类 */
    val group: String,
    val icon: ImageVector,
    val action: FeatureAction,
)

/** 一个收藏项被点下去之后干什么。 */
sealed interface FeatureAction {
    /** 打开管理中心并展开某个分区（section 为 "fav" 表示收藏夹管理本身） */
    data class OpenSettings(val section: String) : FeatureAction

    /** 打开能力页（工具 · MCP · 团队 · 技能） */
    data object OpenTools : FeatureAction

    /** 打开任务中枢 */
    data object OpenHub : FeatureAction

    /** 打开子页：4 脚本 / 5 角色 / 6 文件 / 7 虚拟屏 / 8 终端 */
    data class OpenSub(val id: Int) : FeatureAction

    /** 当场执行一个动作，不跳页 */
    data class Run(val kind: FeatureRun) : FeatureAction
}

/** 能当场做完的三个动作。 */
enum class FeatureRun {
    /** 把早期对话压成摘要，给上下文腾地方 */
    CompressContext,

    /** 开一个空白会话 */
    NewChat,

    /** 开一个临时会话：不落库、不写记忆 */
    EphemeralChat,
}

/** 内置功能目录。 */
object FeatureCatalog {
    val all: List<FeatureEntry> = listOf(
        FeatureEntry("model", "模型与档案", "切换模型 · API 档案", "对话", Icons.Outlined.Psychology, FeatureAction.OpenSettings("model")),
        FeatureEntry("prompts", "提示词", "内置规则十层 + 我的追加", "对话", Icons.Outlined.Description, FeatureAction.OpenSettings("prompts")),
        FeatureEntry("quick", "快捷指令", "对话页一键填入的常用语", "对话", Icons.Outlined.Bolt, FeatureAction.OpenSettings("quick")),
        FeatureEntry("agent", "智能体与 Shell", "审批级别 · 单步 · root · 网络", "对话", Icons.Outlined.SmartToy, FeatureAction.OpenSettings("agent")),

        FeatureEntry("tools", "工具与能力", "工具 · MCP · 团队 · 技能", "能力", Icons.Outlined.Extension, FeatureAction.OpenTools),
        FeatureEntry("perm", "权限", "无障碍 · 通知 · 存储等授权", "能力", Icons.Outlined.Security, FeatureAction.OpenSettings("perm")),
        FeatureEntry("characters", "角色库", "专家与角色设定", "能力", Icons.Outlined.Person, FeatureAction.OpenSub(5)),
        FeatureEntry("scripts", "脚本", "可复用的运行脚本", "能力", Icons.Outlined.Code, FeatureAction.OpenSub(4)),
        FeatureEntry("files", "文件", "机内文件与目录", "能力", Icons.Outlined.FolderOpen, FeatureAction.OpenSub(6)),
        FeatureEntry("terminal", "终端", "直接敲命令", "能力", Icons.Outlined.Terminal, FeatureAction.OpenSub(8)),
        FeatureEntry("virtual", "虚拟屏", "后台虚拟桌面", "能力", Icons.Outlined.Cast, FeatureAction.OpenSub(7)),

        FeatureEntry("theme", "主题外观", "配色 · 玻璃 · 字号", "外观与提醒", Icons.Outlined.Palette, FeatureAction.OpenSettings("theme")),
        FeatureEntry("notify", "通知与中枢", "后台提醒 · 审批通知", "外观与提醒", Icons.Outlined.Notifications, FeatureAction.OpenSettings("notify")),
        FeatureEntry("voice", "语音", "语音输入与朗读", "外观与提醒", Icons.Outlined.Mic, FeatureAction.OpenSettings("voice")),

        FeatureEntry("auto", "自动化", "定时任务 · 永久授权", "运行", Icons.Outlined.Schedule, FeatureAction.OpenSettings("auto")),
        FeatureEntry("backup", "备份", "导出 / 导入会话与配置", "运行", Icons.Outlined.Backup, FeatureAction.OpenSettings("backup")),
        FeatureEntry("media", "生图与生视频", "文生图 · 文生视频", "运行", Icons.Outlined.Image, FeatureAction.OpenSettings("media")),
        FeatureEntry("diag", "运行与诊断", "评测报告 · 原始日志", "运行", Icons.Outlined.MonitorHeart, FeatureAction.OpenSettings("diag")),
        FeatureEntry("hub", "任务中枢", "审批 · 提问 · 团队任务", "运行", Icons.Outlined.SpaceDashboard, FeatureAction.OpenHub),

        FeatureEntry("compress", "压缩上下文", "把早期对话压成摘要", "马上做", Icons.Outlined.Compress, FeatureAction.Run(FeatureRun.CompressContext)),
        FeatureEntry("newchat", "新对话", "开一个空白会话", "马上做", Icons.Outlined.Edit, FeatureAction.Run(FeatureRun.NewChat)),
        FeatureEntry("ephemeral", "临时对话", "不落库 · 不写记忆", "马上做", Icons.Outlined.Timer, FeatureAction.Run(FeatureRun.EphemeralChat)),
    )

    fun byId(id: String): FeatureEntry? = all.firstOrNull { it.id == id }

    /** 分组顺序按目录里首次出现的顺序，避免每次渲染顺序跳。 */
    val groups: List<String> = all.map { it.group }.distinct()
}
