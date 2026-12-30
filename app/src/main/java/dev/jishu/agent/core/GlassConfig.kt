package dev.jishu.agent.core

/**
 * 栏板玻璃效果的纯逻辑（可 JVM 单测）。
 *
 * 1428 定版：**伪玻璃 = 半透明 tint + 底部渐变带**（用户拍板退回）。
 *
 * 为什么不做真模糊：1421~1427 七版试过 RenderEffect 手工挂层、CompositingStrategy.Offscreen、
 * 双层 GraphicsLayer、官方 Modifier.blur、全局帧脉冲、缩略层放大——日志证明每帧都在画、
 * 尺寸与图层都对，但这台设备上始终看不到模糊。用户决定退回伪玻璃，不再耗在这条路上。
 * 伪玻璃的账：零 GPU 特效、零离屏渲染、无 API 版本要求；底下的内容只是「变淡」不会糊。
 *
 * 设置项：顶栏（三页一块）/ 对话页顶栏（单独）/ 底栏 三个开关 + 不透明度强度。
 */

/**
 * 栏板玻璃设置快照。四个独立项：
 *  - top：总览/能力/设置三页顶栏（一块开关管三页，它们布局同款）
 *  - chat：对话页顶栏单独一个开关（消息区叠层布局与三页不同，用户要求可独立关）
 *  - bottom：底部导航栏面板
 *  - alpha：不透明度（0.5~1.0，越高越实），顶/底共用
 */
data class GlassCfg(
    val top: Boolean = true,
    val chat: Boolean = false,
    val bottom: Boolean = false,
    val alpha: Float = 0.88f,
)

/** 不透明度收敛到 [0.5, 1.0]；NaN/越界一律回落默认 0.88。 */
fun clampGlassAlpha(v: Float): Float =
    if (v.isNaN() || v < 0.5f || v > 1.0f) 0.88f else v

/** 顶栏背景不透明度：开 = 强度值（0.5~1.0），关 = 1（不透明旧视觉）。 */
fun headerBarAlpha(on: Boolean, alpha: Float): Float =
    if (on) clampGlassAlpha(alpha) else 1f

/** 底栏面板不透明度：开 = 强度值，关 = 0（无面板，图标浮在灰底上的旧视觉）。 */
fun bottomBarAlpha(on: Boolean, alpha: Float): Float =
    if (on) clampGlassAlpha(alpha) else 0f