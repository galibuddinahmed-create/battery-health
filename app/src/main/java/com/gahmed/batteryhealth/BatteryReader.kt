package com.gahmed.batteryhealth

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import kotlin.math.roundToInt

object BatteryReader {

    /** BatteryManager.BATTERY_PROPERTY_STATE_OF_HEALTH, which isn't in the public SDK. */
    private const val PROPERTY_STATE_OF_HEALTH = 10

    fun read(context: Context): Snapshot {
        // With no receiver this just returns the latest battery broadcast, which Android keeps.
        val intent: Intent? = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val manager = context.systemService<BatteryManager>()

        fun extra(name: String): Int? =
            intent?.takeIf { it.hasExtra(name) }?.getIntExtra(name, Int.MIN_VALUE)?.takeIf { it != Int.MIN_VALUE }

        val level = extra(BatteryManager.EXTRA_LEVEL)
        val scale = extra(BatteryManager.EXTRA_SCALE) ?: 100

        return Snapshot(
            time = System.currentTimeMillis(),
            levelPercent = if (level != null && level >= 0 && scale > 0) (level * 100.0 / scale).roundToInt() else null,
            charge = when (extra(BatteryManager.EXTRA_STATUS)) {
                BatteryManager.BATTERY_STATUS_CHARGING -> Charge.CHARGING
                BatteryManager.BATTERY_STATUS_DISCHARGING -> Charge.DISCHARGING
                BatteryManager.BATTERY_STATUS_NOT_CHARGING -> Charge.NOT_CHARGING
                BatteryManager.BATTERY_STATUS_FULL -> Charge.FULL
                else -> Charge.UNKNOWN
            },
            pluggedInto = when (extra(BatteryManager.EXTRA_PLUGGED)) {
                BatteryManager.BATTERY_PLUGGED_AC -> "charger"
                BatteryManager.BATTERY_PLUGGED_USB -> "USB"
                BatteryManager.BATTERY_PLUGGED_WIRELESS -> "wireless"
                BatteryManager.BATTERY_PLUGGED_DOCK -> "dock"
                else -> null
            },
            condition = when (extra(BatteryManager.EXTRA_HEALTH)) {
                BatteryManager.BATTERY_HEALTH_GOOD -> "Good"
                BatteryManager.BATTERY_HEALTH_OVERHEAT -> "Too hot"
                BatteryManager.BATTERY_HEALTH_DEAD -> "Dead"
                BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE -> "Voltage too high"
                BatteryManager.BATTERY_HEALTH_UNSPECIFIED_FAILURE -> "Fault"
                BatteryManager.BATTERY_HEALTH_COLD -> "Too cold"
                else -> "Unknown"
            },
            voltageRaw = extra(BatteryManager.EXTRA_VOLTAGE),
            temperatureTenths = extra(BatteryManager.EXTRA_TEMPERATURE),
            technology = intent?.getStringExtra(BatteryManager.EXTRA_TECHNOLOGY),
            cycleRaw = extra(BatteryManager.EXTRA_CYCLE_COUNT),
            counterRaw = intProperty(manager, BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER),
            currentRaw = intProperty(manager, BatteryManager.BATTERY_PROPERTY_CURRENT_NOW),
            currentAverageRaw = intProperty(manager, BatteryManager.BATTERY_PROPERTY_CURRENT_AVERAGE),
            energyRaw = longProperty(manager, BatteryManager.BATTERY_PROPERTY_ENERGY_COUNTER),
            stateOfHealth = stateOfHealth(manager),
            extras = numericExtras(intent),
        )
    }

    fun device(context: Context) = Device(
        maker = Build.MANUFACTURER,
        model = Build.MODEL,
        codename = Build.DEVICE,
        chip = "${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL}",
        android = "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
        systemVersion = Build.VERSION.INCREMENTAL,
        appVersion = context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "?",
    )

    // Phone makers' battery code can throw, so each value is read on its own.
    private fun intProperty(manager: BatteryManager, id: Int): Int? = try {
        manager.getIntProperty(id).takeIf { it != Int.MIN_VALUE }
    } catch (e: RuntimeException) {
        null
    }

    private fun longProperty(manager: BatteryManager, id: Int): Long? = try {
        manager.getLongProperty(id).takeIf { it != Long.MIN_VALUE }
    } catch (e: RuntimeException) {
        null
    }

    private fun stateOfHealth(manager: BatteryManager): Answer = try {
        val value = manager.getIntProperty(PROPERTY_STATE_OF_HEALTH)
        if (value == Int.MIN_VALUE) Answer.Missing else Answer.Value(value)
    } catch (e: SecurityException) {
        Answer.Blocked
    } catch (e: RuntimeException) {
        Answer.Missing
    }

    /** Numbers and yes/no values only. Text could hold a serial number, so it is left out. */
    @Suppress("DEPRECATION")
    private fun numericExtras(intent: Intent?): Map<String, String> {
        val bundle = intent?.extras ?: return emptyMap()
        return bundle.keySet().mapNotNull { key ->
            val value = bundle.get(key)
            if ((value is Number || value is Boolean) && !key.contains("serial", ignoreCase = true)) {
                key to value.toString()
            } else {
                null
            }
        }.toMap()
    }
}
