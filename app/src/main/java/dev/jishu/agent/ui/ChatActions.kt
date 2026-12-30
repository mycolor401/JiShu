package dev.jishu.agent.ui

import androidx.compose.runtime.staticCompositionLocalOf

/**
 * 对话消息的操作下沉：朗读 + 全屏阅读。
 *
 * 消息列表组件层级很深（MessageList → TurnBlock → StepBlock → MessageRow → MsgIcons），
 * 用 CompositionLocal 下发避免逐层加参数；未提供时（预览/其它调用点）图标不显示。
 */
data class ChatActions(
    val onSpeak: (String) -> Unit,
    val speakingText: String,
    val onOpenDoc: (String, Int) -> Unit,
)

val LocalChatActions = staticCompositionLocalOf<ChatActions?> { null }
