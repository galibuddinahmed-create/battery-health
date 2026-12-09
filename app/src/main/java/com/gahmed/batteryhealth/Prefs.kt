package com.gahmed.batteryhealth

import android.content.Context
import android.os.Build

class Prefs(context: Context) {

    private val store = context.getSharedPreferences("battery_health", Context.MODE_PRIVATE)

    /** The capacity when new, in mAh, or null until it is known. */
    var ratedMah: Int?
        get() = store.getInt(RATED, 0).takeIf { it > 0 } ?: KNOWN_CAPACITIES[Build.DEVICE]
        set(value) = store.edit().putInt(RATED, value ?: 0).apply()

    /** When the charge being measured started, or 0. Still set at launch means it was cut off. */
    var measuringSince: Long
        get() = store.getLong(MEASURING_SINCE, 0)
        set(value) {
            // commit, as the process can be killed at any moment while measuring.
            store.edit().putLong(MEASURING_SINCE, value).commit()
        }

    var themeMode: ThemeMode
        get() = ThemeMode.fromKey(store.getString(THEME_MODE, null))
        set(value) = store.edit().putString(THEME_MODE, value.key).apply()

    var autoMeasure: Boolean
        get() = store.getBoolean(AUTO_MEASURE, false)
        set(value) {
            store.edit().putBoolean(AUTO_MEASURE, value).commit()
        }

    private companion object {
        const val RATED = "rated_mah"
        const val MEASURING_SINCE = "measuring_since"
        const val THEME_MODE = "theme_mode"
        const val AUTO_MEASURE = "auto_measure"

        /** Typical capacities from the makers' spec sheets. vermeer = POCO F6 Pro / Redmi K70. */
        val KNOWN_CAPACITIES = mapOf("vermeer" to 5000)
    }
}
