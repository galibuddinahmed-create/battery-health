package com.gahmed.batteryhealth

import org.junit.Assert.assertEquals
import org.junit.Test

class ThemeModeTest {

    @Test
    fun `system modes follow night mode while explicit modes override it`() {
        assertEquals(ResolvedTheme.LIGHT, ThemeResolver.resolve(ThemeMode.SYSTEM, systemNight = false))
        assertEquals(ResolvedTheme.DARK, ThemeResolver.resolve(ThemeMode.SYSTEM, systemNight = true))

        assertEquals(ResolvedTheme.LIGHT, ThemeResolver.resolve(ThemeMode.SYSTEM_OLED, systemNight = false))
        assertEquals(ResolvedTheme.OLED, ThemeResolver.resolve(ThemeMode.SYSTEM_OLED, systemNight = true))

        assertEquals(ResolvedTheme.OLED, ThemeResolver.resolve(ThemeMode.OLED, systemNight = false))
        assertEquals(ResolvedTheme.OLED, ThemeResolver.resolve(ThemeMode.OLED, systemNight = true))

        assertEquals(ResolvedTheme.DARK, ThemeResolver.resolve(ThemeMode.DARK, systemNight = false))
        assertEquals(ResolvedTheme.DARK, ThemeResolver.resolve(ThemeMode.DARK, systemNight = true))

        assertEquals(ResolvedTheme.LIGHT, ThemeResolver.resolve(ThemeMode.LIGHT, systemNight = false))
        assertEquals(ResolvedTheme.LIGHT, ThemeResolver.resolve(ThemeMode.LIGHT, systemNight = true))
    }

    @Test
    fun `unknown or missing saved key defaults to system`() {
        assertEquals(ThemeMode.SYSTEM, ThemeMode.fromKey(null))
        assertEquals(ThemeMode.SYSTEM, ThemeMode.fromKey("bogus"))
        for (mode in ThemeMode.entries) {
            assertEquals(mode, ThemeMode.fromKey(mode.key))
        }
    }
}
