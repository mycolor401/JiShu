package dev.jishu.agent.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppNavTest {
    @Test fun startsAtHomeOnly() {
        val nav = AppNavigator()
        assertEquals(Screen.Home, nav.current)
        assertFalse(nav.canGoBack)
        assertFalse(nav.back())
    }

    @Test fun openPushesAndDedupes() {
        val nav = AppNavigator()
        nav.open(Screen.Hub)
        assertEquals(listOf(Screen.Home, Screen.Hub), nav.stack)
        nav.open(Screen.Hub)
        assertEquals(2, nav.stack.size)
        assertTrue(nav.back())
        assertEquals(Screen.Home, nav.current)
    }

    @Test fun reviewAlwaysSitsAboveHub() {
        val nav = AppNavigator()
        nav.apply(NavIntent(Screen.Tools))
        nav.apply(NavIntent(Screen.Review("t1")))
        assertEquals(listOf(Screen.Home, Screen.Hub, Screen.Review("t1")), nav.stack)
        nav.back()
        assertEquals(Screen.Hub, nav.current)
    }

    @Test fun homeIntentResetsStack() {
        val nav = AppNavigator()
        nav.apply(NavIntent(Screen.Tools))
        nav.apply(NavIntent(Screen.Sub(6)))
        assertEquals(3, nav.stack.size)
        nav.apply(NavIntent(Screen.Home))
        assertEquals(listOf(Screen.Home), nav.stack)
    }

    @Test fun sessionsStackReturnsHome() {
        val nav = AppNavigator()
        nav.apply(NavIntent(Screen.Sessions))
        assertEquals(listOf(Screen.Home, Screen.Sessions), nav.stack)
        assertTrue(nav.back())
        assertEquals(Screen.Home, nav.current)
    }

    @Test fun subIntentPushesOnCurrentStack() {
        val nav = AppNavigator()
        nav.apply(NavIntent(Screen.Sub(7)))
        assertEquals(listOf(Screen.Home, Screen.Sub(7)), nav.stack)
    }

    @Test fun settingsSectionIntentBuildsStack() {
        val nav = AppNavigator()
        nav.apply(NavIntent(Screen.Settings, "auto"))
        assertEquals(
            listOf(Screen.Home, Screen.Settings, Screen.SettingsSection("auto")),
            nav.stack,
        )
        assertTrue(nav.back())
        assertEquals(Screen.Settings, nav.current)
    }

    @Test fun settingsToolsSectionFallsBackToSettingsHome() {
        // 旧「工具与能力」中间层已取消：section=tools 落管理中心一级
        val nav = AppNavigator()
        nav.apply(NavIntent(Screen.Settings, "tools"))
        assertEquals(listOf(Screen.Home, Screen.Settings), nav.stack)
    }

    @Test fun toolsSectionIntentBuildsStack() {
        val nav = AppNavigator()
        nav.apply(NavIntent(Screen.Tools, "team"))
        assertEquals(
            listOf(Screen.Home, Screen.Settings, Screen.ToolsSection("team")),
            nav.stack,
        )
    }

    @Test fun editorPushesAndDedupes() {
        val nav = AppNavigator()
        nav.apply(NavIntent(Screen.Settings, "model"))
        nav.open(Screen.Editor("model", "p1"))
        nav.open(Screen.Editor("model", "p1"))
        assertEquals(4, nav.stack.size)
        assertEquals(Screen.Editor("model", "p1"), nav.current)
    }

    @Test fun legacyMapping() {
        assertEquals(Screen.Home, AppNavigator.legacyScreen(0))
        assertEquals(Screen.Hub, AppNavigator.legacyScreen(1))
        assertEquals(Screen.Tools, AppNavigator.legacyScreen(2))
        assertEquals(Screen.Settings, AppNavigator.legacyScreen(3))
        assertEquals(Screen.Sub(6), AppNavigator.legacyScreen(6))
        assertNull(AppNavigator.legacyScreen(9))
    }
}
