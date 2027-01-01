package dev.jishu.agent.ui

import dev.jishu.agent.core.GlassCfg
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeConfigTest {

    @Test
    fun `模式迁移_旧布尔不丢_不擅自改跟随系统`() {
        assertEquals(ThemeMode.DARK, migrateThemeMode(null, legacyDark = true))
        assertEquals(ThemeMode.LIGHT, migrateThemeMode(null, legacyDark = false))
        assertEquals(ThemeMode.SYSTEM, migrateThemeMode("system", legacyDark = true))
        assertEquals(ThemeMode.DARK, migrateThemeMode("dark", legacyDark = false))
        // 存档值损坏时回落旧布尔，而不是崩或乱猜
        assertEquals(ThemeMode.DARK, migrateThemeMode("bogus", legacyDark = true))
    }

    @Test
    fun `跟随系统_实际明暗看系统_固定档不看`() {
        val sys = ThemeConfig(mode = ThemeMode.SYSTEM)
        assertTrue(sys.resolvedDark(systemDark = true))
        assertFalse(sys.resolvedDark(systemDark = false))
        assertFalse(ThemeConfig(mode = ThemeMode.LIGHT).resolvedDark(systemDark = true))
        assertTrue(ThemeConfig(mode = ThemeMode.DARK).resolvedDark(systemDark = false))
    }

    @Test
    fun `明暗双主色_改一份不动另一份`() {
        val cfg = ThemeConfig(accentLightArgb = 0xFF111111.toInt(), accentDarkArgb = 0xFF222222.toInt())
        val changed = cfg.withAccent(dark = true, argb = 0xFF333333.toInt())
        assertEquals(0xFF111111.toInt(), changed.accentLightArgb)
        assertEquals(0xFF333333.toInt(), changed.accentDarkArgb)
        assertEquals(0xFF111111.toInt(), changed.accentArgbFor(dark = false))
        assertEquals(0xFF333333.toInt(), changed.accentArgbFor(dark = true))
    }

    @Test
    fun `主题码v2_往返不丢_含栏板玻璃与双主色`() {
        val cfg = ThemeConfig(
            mode = ThemeMode.SYSTEM,
            accentLightArgb = 0xFF3B82F6.toInt(),
            accentDarkArgb = 0xFF9B9AFB.toInt(),
            radiusScale = 1.15f,
            fontScale = 1.1f,
            lineHeightScale = 1.2f,
            codeFontScale = 0.9f,
            glassAlpha = 0.24f,
            chatFontScale = 1.3f,
            barGlassTop = true,
            barGlassChat = true,
            barGlassAlpha = 0.78f,
        )
        val code = encodeThemeConfig(cfg)
        assertTrue(code.startsWith(THEME_CODE_PREFIX))
        val back = decodeThemeConfigResult(code)
        assertTrue(back is ThemeDecodeResult.Ok)
        back as ThemeDecodeResult.Ok
        assertFalse(back.legacy)
        assertEquals(cfg, back.cfg)
    }

    @Test
    fun `主题码_粘贴带前后杂字也能抠出来`() {
        val code = encodeThemeConfig(ThemeConfig(mode = ThemeMode.DARK))
        val back = decodeThemeConfig("这是我的主题：$code 拿去用")
        assertNotNull(back)
        assertEquals(ThemeMode.DARK, back!!.mode)
    }

    @Test
    fun `旧主题码8段_单主色填双槽_栏板保留当前`() {
        val legacy = "true,${0xFF06B6D4.toInt()},1.15,1.0,1.0,1.0,0.14,1.2"
        val currentBar = GlassCfg(top = false, chat = true, alpha = 0.66f)
        val back = decodeThemeConfigResult(legacy, fallbackBarGlass = currentBar)
        assertTrue(back is ThemeDecodeResult.Ok)
        back as ThemeDecodeResult.Ok
        assertTrue(back.legacy)
        assertEquals(ThemeMode.DARK, back.cfg.mode)
        assertEquals(0xFF06B6D4.toInt(), back.cfg.accentLightArgb)
        assertEquals(0xFF06B6D4.toInt(), back.cfg.accentDarkArgb)
        assertEquals(1.2f, back.cfg.chatFontScale)
        // 旧码没有栏板玻璃：保留当前，不被默认值冲掉
        assertEquals(currentBar, back.cfg.barGlass)
    }

    @Test
    fun `旧主题码7段_缺对话字号补默认`() {
        val legacy = "false,${0xFFF59E0B.toInt()},1.0,1.0,1.0,1.0,0.14"
        val back = decodeThemeConfig(legacy)
        assertNotNull(back)
        assertEquals(ThemeMode.LIGHT, back!!.mode)
        assertEquals(1f, back.chatFontScale)
    }

    @Test
    fun `主题码导入校验_坏码给具体原因`() {
        val empty = decodeThemeConfigResult("  ")
        assertTrue(empty is ThemeDecodeResult.Err)
        assertTrue((empty as ThemeDecodeResult.Err).reason.contains("空"))

        val truncated = decodeThemeConfigResult(THEME_CODE_PREFIX + "1,2,3")
        assertTrue(truncated is ThemeDecodeResult.Err)
        assertTrue((truncated as ThemeDecodeResult.Err).reason.contains("12 段"))

        val badField = decodeThemeConfigResult(
            THEME_CODE_PREFIX + "9,${0xFF00A870.toInt()},${0xFF00A870.toInt()},1,1,1,1,0.14,1,true,false,0.88"
        )
        assertTrue(badField is ThemeDecodeResult.Err)
        assertTrue((badField as ThemeDecodeResult.Err).reason.contains("明暗模式"))

        val nan = decodeThemeConfigResult(
            THEME_CODE_PREFIX + "0,${0xFF00A870.toInt()},${0xFF00A870.toInt()},NaN,1,1,1,0.14,1,true,false,0.88"
        )
        assertTrue(nan is ThemeDecodeResult.Err)

        val garbage = decodeThemeConfigResult("hello world")
        assertTrue(garbage is ThemeDecodeResult.Err)
        assertTrue((garbage as ThemeDecodeResult.Err).reason.contains("认不出"))
    }

    @Test
    fun `主题码_越界数值收敛到滑块范围`() {
        val code = THEME_CODE_PREFIX +
            "0,${0xFF00A870.toInt()},${0xFF00A870.toInt()},99,99,99,99,99,99,true,false,0.1"
        val back = decodeThemeConfig(code)
        assertNotNull(back)
        assertEquals(1.6f, back!!.radiusScale)
        assertEquals(1.3f, back.fontScale)
        assertEquals(0.4f, back.glassAlpha)
        // 栏板不透明度越界回落默认（clampGlassAlpha 口径）
        assertEquals(0.88f, back.barGlassAlpha)
    }

    @Test
    fun `sanitized_NaN回落默认_不毒到字号计算`() {
        val back = ThemeConfig(
            radiusScale = Float.NaN, fontScale = Float.NaN, lineHeightScale = Float.NaN,
            codeFontScale = Float.NaN, glassAlpha = Float.NaN, chatFontScale = Float.NaN,
            barGlassAlpha = Float.NaN,
        ).sanitized()
        assertEquals(ThemeConfig(), back)
        // Infinity 仍收敛到边界，不是回落默认
        assertEquals(1.6f, ThemeConfig(radiusScale = Float.POSITIVE_INFINITY).sanitized().radiusScale)
        assertEquals(0.5f, ThemeConfig(radiusScale = Float.NEGATIVE_INFINITY).sanitized().radiusScale)
    }

    @Test
    fun `主题码_尾随ASCII标点容错`() {
        val cfg = ThemeConfig(mode = ThemeMode.DARK, chatFontScale = 1.3f)
        val code = encodeThemeConfig(cfg)
        for (suffix in listOf(".", ",", ";", "!", "?", ")", "]", "}.", "...", "。")) {
            assertEquals("suffix=$suffix", cfg, decodeThemeConfig(code + suffix))
        }
        // 旧版裸数字串同样容错
        val legacy = "true,${0xFF06B6D4.toInt()},1.15,1.0,1.0,1.0,0.14,1.2"
        assertEquals(1.2f, decodeThemeConfig("$legacy.")!!.chatFontScale)
        assertEquals(1.2f, decodeThemeConfig("$legacy);")!!.chatFontScale)
    }

    @Test
    fun `预设套用_带栏板玻璃_保留阅读参数与另一明暗主色`() {
        val before = ThemeConfig(
            mode = ThemeMode.LIGHT,
            accentLightArgb = 0xFF111111.toInt(),
            accentDarkArgb = 0xFF222222.toInt(),
            fontScale = 1.2f,
            lineHeightScale = 1.3f,
            codeFontScale = 0.9f,
            chatFontScale = 1.4f,
        )
        val yaoshi = themePresets.first { it.name == "曜石" }
        val after = before.withPreset(yaoshi)
        assertEquals(ThemeMode.DARK, after.mode)
        assertEquals(yaoshi.accentArgb, after.accentDarkArgb)
        // 浅色主色与阅读参数不被预设冲掉
        assertEquals(0xFF111111.toInt(), after.accentLightArgb)
        assertEquals(1.2f, after.fontScale)
        assertEquals(1.3f, after.lineHeightScale)
        assertEquals(0.9f, after.codeFontScale)
        assertEquals(1.4f, after.chatFontScale)
        // 栏板玻璃随预设（曜石两处都开、更透），卡片高光也随预设
        assertTrue(after.barGlassTop)
        assertTrue(after.barGlassChat)
        assertEquals(0.78f, after.barGlassAlpha)
        assertEquals(0.24f, after.glassAlpha)
        assertTrue(after.matchesPreset(yaoshi))
    }

    @Test
    fun `预设已修改_微调任一覆盖项即不再匹配`() {
        val p = themePresets.first { it.name == "暗夜" }
        val applied = ThemeConfig(fontScale = 1.2f).withPreset(p)
        assertTrue(applied.matchesPreset(p))
        // 阅读参数微调不算改预设（预设本来就不覆盖）
        assertTrue(applied.copy(lineHeightScale = 1.4f).matchesPreset(p))
        // 覆盖项微调 → 已修改
        assertFalse(applied.copy(radiusScale = 1.1f).matchesPreset(p))
        assertFalse(applied.copy(barGlassChat = true).matchesPreset(p))
        assertFalse(applied.copy(mode = ThemeMode.SYSTEM).matchesPreset(p))
        assertFalse(
            applied.withAccent(dark = true, argb = 0xFF123456.toInt()).matchesPreset(p)
        )
    }

    @Test
    fun `我的主题多槽_往返_名字带逗号空格制表符`() {
        val list = listOf(
            NamedTheme("夜里, 看的", encodeThemeConfig(ThemeConfig(mode = ThemeMode.DARK))),
            NamedTheme("白天\t用", encodeThemeConfig(ThemeConfig(mode = ThemeMode.LIGHT))),
        )
        val back = decodeSavedThemes(encodeSavedThemes(list))
        assertEquals(list, back)
        assertEquals(ThemeMode.DARK, back[0].config()!!.mode)
    }

    @Test
    fun `我的主题多槽_坏行跳过同名留一`() {
        val good = NamedTheme("好的", encodeThemeConfig(ThemeConfig()))
        val raw = "没有制表符的坏行\n" + encodeSavedThemes(listOf(good, good.copy())) + "\n\t空名"
        assertEquals(listOf(good), decodeSavedThemes(raw))
        assertTrue(decodeSavedThemes("").isEmpty())
    }

    @Test
    fun `旧单槽迁移_解得出才迁_名字我的主题`() {
        val legacy = "true,${0xFF00A870.toInt()},1.0,1.0,1.0,1.0,0.14,1.0"
        val migrated = migrateLegacySavedTheme(legacy)
        assertEquals(1, migrated.size)
        assertEquals("我的主题", migrated[0].name)
        assertEquals(legacy, migrated[0].code)
        assertTrue(migrateLegacySavedTheme("").isEmpty())
        assertTrue(migrateLegacySavedTheme("garbage").isEmpty())
    }

    @Test
    fun `自动起名_不与已有槽重名`() {
        assertEquals("我的主题 1", nextAutoThemeName(emptyList()))
        val existing = listOf(NamedTheme("我的主题 1", "x"), NamedTheme("我的主题", "y"))
        assertEquals("我的主题 2", nextAutoThemeName(existing))
    }

    @Test
    fun `自定义主色_合法写法与回填`() {
        assertEquals(0xFF7C4DFF.toInt(), parseHexColor("#7C4DFF"))
        assertEquals(0xFF7C4DFF.toInt(), parseHexColor("7c4dff"))
        assertEquals(0xFF77CCFF.toInt(), parseHexColor("#7CF"))
        assertEquals(0xFF7C4DFF.toInt(), parseHexColor("＃7C4DFF"))
        assertEquals("#7C4DFF", hexOfArgb(0xFF7C4DFF.toInt()))
        assertEquals("#00A870", hexOfArgb(DEFAULT_ACCENT_ARGB))
    }

    @Test
    fun `自定义主色_错误原因具体`() {
        assertTrue(parseHexColorDetailed("").error!!.contains("还没填"))
        assertTrue(parseHexColorDetailed("#12345").error!!.contains("5 位"))
        assertTrue(parseHexColorDetailed("#GGGGGG").error!!.contains("G"))
        assertNull(parseHexColor("#12345"))
        assertNull(parseHexColorDetailed("#7C4DFF").error)
    }
}
