package dev.jishu.agent.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.jishu.agent.core.GlassCfg
import dev.jishu.agent.core.Prefs

/**
 * 主题领域：模式三档 / 明暗双主色 / 缩放 / 卡片高光 / 栏板玻璃 / 我的主题多槽。
 *
 * 单一数据源是 [themeConfig]；栏板玻璃不再是独立状态，[glassCfg] 只是它的派生视图，
 * 这样预设、我的主题、主题码天然都带栏板玻璃，不会出现「套了主题玻璃没跟上」。
 *
 * 旧数据迁移在构造时一次性完成并回写新键（旧键保留同步，降级回旧版不丢设置）：
 *  - 明暗：旧 theme_dark 布尔 → 浅/深档，不擅自改跟随系统
 *  - 主色：旧单主色同时填明暗两槽，之后各自改互不影响
 *  - 我的主题：旧单槽迁成多槽列表第一项「我的主题」
 */
class ThemeState(private val prefs: Prefs) {

    /** 主题配置：改一下全局实时生效并持久化。 */
    var themeConfig by mutableStateOf(loadInitialConfig())
        private set

    /** 栏板玻璃派生视图（各页顶栏读这个；写入走 [applyGlass]）。 */
    val glassCfg: GlassCfg get() = themeConfig.barGlass

    /** 「我的主题」命名槽列表。 */
    var savedThemes by mutableStateOf(loadInitialSavedThemes())
        private set

    /** 上次套用的预设名（空串=无）；与当前配置比对得出「已修改」提示。 */
    var lastPresetName by mutableStateOf(prefs.themeLastPreset)
        private set

    private fun loadInitialConfig(): ThemeConfig {
        val mode = migrateThemeMode(prefs.themeModeRaw, prefs.themeDark)
        if (prefs.themeModeRaw == null) prefs.themeModeRaw = mode.toStored()
        // 旧单主色迁入双槽：任一槽缺失都用旧值补齐并回写，之后两槽独立
        val legacyAccent = prefs.themeAccentArgb
        val accentLight = prefs.themeAccentLightArgb ?: legacyAccent
        val accentDark = prefs.themeAccentDarkArgb ?: legacyAccent
        if (prefs.themeAccentLightArgb == null) prefs.themeAccentLightArgb = accentLight
        if (prefs.themeAccentDarkArgb == null) prefs.themeAccentDarkArgb = accentDark
        return ThemeConfig(
            mode = mode,
            accentLightArgb = accentLight,
            accentDarkArgb = accentDark,
            radiusScale = prefs.themeRadiusScale,
            fontScale = prefs.themeFontScale,
            lineHeightScale = prefs.themeLineHeightScale,
            codeFontScale = prefs.themeCodeFontScale,
            glassAlpha = prefs.themeGlassAlpha,
            chatFontScale = prefs.themeChatFontScale,
            barGlassTop = prefs.glassTopBar,
            barGlassChat = prefs.glassChatBar,
            barGlassAlpha = prefs.glassBarAlpha,
        ).sanitized()
    }

    private fun loadInitialSavedThemes(): List<NamedTheme> {
        val raw = prefs.themeSavedThemesRaw
        if (raw != null) return decodeSavedThemes(raw)
        // 首次升级：旧单槽迁进来并立刻回写（哪怕为空），之后删空也不会被重新迁回
        val migrated = migrateLegacySavedTheme(prefs.themeCustomPreset)
        prefs.writeThemeSavedThemes(encodeSavedThemes(migrated))
        return migrated
    }

    fun applyThemeConfig(cfg: ThemeConfig) {
        val c = cfg.sanitized()
        themeConfig = c
        // 一次批量写入（滑块拖动每 tick 都走这里）；旧键同步降级兼容：
        // 跟随系统时旧版没有对应档，旧明暗布尔保留上次手动值不动，
        // 旧单主色跟当前模式对应的那槽（跟随系统用浅色槽，旧版默认也是浅色起步）。
        prefs.saveThemeState(
            mode = c.mode.toStored(),
            accentLightArgb = c.accentLightArgb,
            accentDarkArgb = c.accentDarkArgb,
            radiusScale = c.radiusScale,
            fontScale = c.fontScale,
            lineHeightScale = c.lineHeightScale,
            codeFontScale = c.codeFontScale,
            glassAlpha = c.glassAlpha,
            chatFontScale = c.chatFontScale,
            barGlassTop = c.barGlassTop,
            barGlassChat = c.barGlassChat,
            barGlassAlpha = c.barGlassAlpha,
            legacyDark = when (c.mode) {
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
                ThemeMode.SYSTEM -> null
            },
            legacyAccentArgb = if (c.mode == ThemeMode.DARK) c.accentDarkArgb else c.accentLightArgb,
        )
    }

    /** 栏板玻璃单独调整（开关/不透明度滑块）：并入主题配置统一持久化。 */
    fun applyGlass(cfg: GlassCfg) {
        applyThemeConfig(themeConfig.withBarGlass(cfg))
    }

    /** 套用预设并记住来源，之后微调才能显示「基于某预设已修改」。 */
    fun applyPreset(preset: ThemePreset) {
        applyThemeConfig(themeConfig.withPreset(preset))
        lastPresetName = preset.name
        prefs.themeLastPreset = preset.name
    }

    /** 当前配置相对上次预设是否已被微调（没套过预设或已完全一致 → false）。 */
    fun presetModified(): ThemePreset? {
        val preset = themePresets.firstOrNull { it.name == lastPresetName } ?: return null
        return if (themeConfig.matchesPreset(preset)) null else preset
    }

    private fun clearLastPreset() {
        if (lastPresetName.isNotEmpty()) {
            lastPresetName = ""
            prefs.themeLastPreset = ""
        }
    }

    /**
     * 保存当前配置为命名槽。同名已存在时返回 false 且什么都不写，
     * 由界面弹覆盖确认后再以 [overwrite]=true 调用——不在这一层静默覆盖。
     */
    fun saveTheme(name: String, overwrite: Boolean = false): Boolean {
        val clean = normalizeThemeName(name)
        if (clean.isEmpty()) return false
        val exists = savedThemes.any { it.name == clean }
        if (exists && !overwrite) return false
        val slot = NamedTheme(clean, encodeThemeConfig(themeConfig))
        savedThemes = if (exists) {
            savedThemes.map { if (it.name == clean) slot else it }
        } else {
            savedThemes + slot
        }
        prefs.writeThemeSavedThemes(encodeSavedThemes(savedThemes))
        return true
    }

    fun deleteTheme(name: String) {
        savedThemes = savedThemes.filterNot { it.name == name }
        prefs.writeThemeSavedThemes(encodeSavedThemes(savedThemes))
    }

    /** 套用命名槽；旧版码不含栏板玻璃，按保留当前栏板解码。槽损坏返回 false。 */
    fun applySavedTheme(theme: NamedTheme): Boolean {
        val cfg = theme.config(fallbackBarGlass = glassCfg) ?: return false
        applyThemeConfig(cfg)
        clearLastPreset()
        return true
    }

    /** 当前配置的分享主题码。 */
    fun currentThemeCode(): String = encodeThemeConfig(themeConfig)

    /**
     * 导入主题码并套用。失败返回带原因的结果、当前配置原样不动；
     * 成功时旧版码保留当前栏板玻璃（结果里 legacy=true，界面据此说明）。
     */
    fun importThemeCode(code: String): ThemeDecodeResult {
        val result = decodeThemeConfigResult(code, fallbackBarGlass = glassCfg)
        if (result is ThemeDecodeResult.Ok) {
            applyThemeConfig(result.cfg)
            clearLastPreset()
        }
        return result
    }
}
