# Battery Health – notes for Claude

Android app (Kotlin, no AndroidX, no runtime dependencies) showing battery cycle count and, from step 2, an
estimated health %. The owner is a non-coder on a Xiaomi phone with Android 15+: explain manual steps plainly,
Xiaomi-specific.

## Build

No local Java/Android SDK. Edit → commit → push to `main` → GitHub Actions builds, tests and publishes a
signed APK to Releases (`.../releases/latest/download/Battery-Health.apk`). Same signing key and secrets as the
owner's other apps; never regenerate the key.

CI fails if the APK's permissions differ from the list in `build.yml`. Never add INTERNET: the screen promises
there is none.

## How it fits together

- `BatteryReader`: sticky `ACTION_BATTERY_CHANGED` + `BatteryManager` → `Snapshot` (raw values).
- `Readings`: pure validity rules, unit guesses and the Copy readings text.
- `History` / `HistoryFormat`: append-only `filesDir/history.csv`, one `D` line per local day. Other line
  types are skipped, so new ones (such as `M` for measured charges) don't need a migration.
- `DailyJob`: persisted 12-hour job. Opening the app records too.
- `MainActivity`: polls every 2 seconds while visible.

## Platform facts (checked in AOSP source, 2026-11-22)

- `EXTRA_CYCLE_COUNT` is public from API 34, no permission. The HAL sends 0 when the device has no count, so 0
  is never shown as a count.
- `BATTERY_PROPERTY_STATE_OF_HEALTH` (10) needs BATTERY_STATS unless the build enables
  `state_of_health_public`. It is not in the public SDK, even though some articles say Android 16 opened it.
  The app probes it and catches SecurityException. The HAL returns 0 when unsupported.
- Current and counter units and the current's sign vary by maker. Dual-cell fast-charge models may report one
  cell, so check against real readings before trusting a conversion.

## Owner's decisions

- Health comes from an on-phone estimate: no ADB/PC unlock, no bug-report import (offer the latter only if
  the phone reports nothing usable).
- Extra: history chart. No widget, no alerts, no always-on service.

## Step 2 (after the owner pastes readings from the phone, unplugged and charging)

- `MeasureService`: user-started specialUse FGS during one charge, partial wake lock (8 h timeout), sample
  every 10 s, stop on unplug / full / timeout.
- `CapacityEstimator` (pure): between whole-percent transitions, ignore >95%, span ≥40 points. A = counter
  delta, B = integrated current. Skip A if the counter is just level × constant equal to rated. Use A if
  within 10% of B, else the plausible one marked low confidence. Reject gaps >60 s and results outside
  40–115% of rated. Flag ~50%/~200% as a dual-cell mismatch and never rescale silently. Note temperatures
  outside 10–45 °C.
- Headline: median of the last 5 runs, provisional below 3, capped at 100%. The user enters rated mAh
  (Claude looks it up from the model).
- `HistoryChart`: health and cycles as two small charts with reset markers.
