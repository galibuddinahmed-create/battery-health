package com.gahmed.batteryhealth

/** User-selectable appearance modes, including true #000000 OLED black. */
enum class ThemeMode(val key: String, val label: String, val shortLabel: String) {
    SYSTEM("system", "System (soft dark)", "Auto"),
    SYSTEM_OLED("system_oled", "System (OLED black)", "Auto OLED"),
    OLED("oled", "OLED black", "OLED"),
    DARK("dark", "Dark", "Dark"),
    LIGHT("light", "Light", "Light");

    companion object {
        fun fromKey(key: String?): ThemeMode = entries.firstOrNull { it.key == key } ?: SYSTEM
    }
}

enum class ResolvedTheme { LIGHT, DARK, OLED }

/** Resolves a ThemeMode against the phone's current night-mode setting. Pure Kotlin, unit tested. */
object ThemeResolver {
    fun resolve(mode: ThemeMode, systemNight: Boolean): ResolvedTheme = when (mode) {
        ThemeMode.SYSTEM -> if (systemNight) ResolvedTheme.DARK else ResolvedTheme.LIGHT
        ThemeMode.SYSTEM_OLED -> if (systemNight) ResolvedTheme.OLED else ResolvedTheme.LIGHT
        ThemeMode.OLED -> ResolvedTheme.OLED
        ThemeMode.DARK -> ResolvedTheme.DARK
        ThemeMode.LIGHT -> ResolvedTheme.LIGHT
    }
}
