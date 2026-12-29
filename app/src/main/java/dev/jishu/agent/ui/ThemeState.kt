package dev.jishu.agent.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.jishu.agent.core.Prefs

/**
 * 主题/玻璃领域（AppState 拆分第二轮第 1 步，见拆分方案 C 段）。
 *
 * 字段与逻辑原样自 AppState 搬入，只依赖 prefs；AppState 留同名转发，
 * 调用点（state.themeConfig / state.applyGlass 等）零改动。
 */
class ThemeState(private val prefs: Prefs) {
    /** 主题配置（模块六·自由配色）：明暗/主色/圆角/字号，改一下全局实时生效并持久化 */
    var themeConfig by mutableStateOf(
        ThemeConfig(
            prefs.themeDark, prefs.themeAccentArgb, prefs.themeRadiusScale, prefs.themeFontScale,
            prefs.themeLineHeightScale, prefs.themeCodeFontScale, prefs.themeGlassAlpha,
            prefs.themeChatFontScale,
        )
    )
        private set

    fun applyThemeConfig(cfg: ThemeConfig) {
        themeConfig = cfg
        prefs.themeDark = cfg.dark
        prefs.themeAccentArgb = cfg.accentArgb
        prefs.themeRadiusScale = cfg.radiusScale
        prefs.themeFontScale = cfg.fontScale
        prefs.themeLineHeightScale = cfg.lineHeightScale
        prefs.themeCodeFontScale = cfg.codeFontScale
        prefs.themeGlassAlpha = cfg.glassAlpha
        prefs.themeChatFontScale = cfg.chatFontScale
    }

    /**
     * 栏板玻璃设置（镜像 prefs，Compose 可观察）。
     * prefs 本身不触发重组，照 themeConfig 同款模式：state 镜像 + apply 写回。
     */
    var glassCfg by mutableStateOf(
        dev.jishu.agent.core.GlassCfg(
            top = prefs.glassTopBar,
            chat = prefs.glassChatBar,
            bottom = prefs.glassBottomBar,
            alpha = prefs.glassBarAlpha,
        )
    )
        private set

    fun applyGlass(cfg: dev.jishu.agent.core.GlassCfg) {
        val c = cfg.copy(alpha = dev.jishu.agent.core.clampGlassAlpha(cfg.alpha))
        glassCfg = c
        prefs.glassTopBar = c.top
        prefs.glassChatBar = c.chat
        prefs.glassBottomBar = c.bottom
        prefs.glassBarAlpha = c.alpha
    }

    /** 用户保存的自定义主题（序列化字符串，空串=未保存） */
    var customThemePreset by mutableStateOf(prefs.themeCustomPreset)
        private set

    fun saveCustomThemePreset() {
        val encoded = encodeThemeConfig(themeConfig)
        customThemePreset = encoded
        prefs.themeCustomPreset = encoded
    }
}
