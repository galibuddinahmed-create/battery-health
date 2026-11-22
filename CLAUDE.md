# Battery Health – notes for Claude

Android app (Kotlin, no AndroidX, no runtime dependencies) showing battery cycle count and an estimated
health %. The owner is a non-coder on a POCO F6 Pro: explain manual steps plainly, Xiaomi-specific.

## Build

No local Java/Android SDK. Work on a branch → push → `Emulator smoke test` and `Build APK` run → when both are
green, fast-forward `main` and push → CI publishes the signed APK
(`.../releases/latest/download/Battery-Health.apk`). Same signing key and secrets as the owner's other apps;
never regenerate the key.

CI fails if the APK's permissions differ from the list in `build.yml`. Never add INTERNET: the screen promises
there is none.

## How it fits together

- `BatteryReader`: sticky `ACTION_BATTERY_CHANGED` + `BatteryManager` → `Snapshot` (raw values).
- `Readings`: pure validity rules, unit guesses for display and the Copy readings text.
- `MeasureService`: user-started specialUse FGS for one charge. Waits up to 1 h for the charger, then holds a
  wake lock and samples every 10 s and at each level change. Ends on unplug (20 s grace), full, 45 min without
  a rise once it has 40 points, 8 h, or Stop.
- `CapacityEstimator` (pure): `measure` turns samples into a `ChargeRun` between level changes up to 95%.
  `judge` applies the rules: ≥40 points, no gap >60 s, A = counter, B = current, A preferred, GOOD only if
  they agree within 10%, 40–115% of rated, made-up counter skipped, cell mismatch flagged and never
  rescaled. Units are decided per charge.
- Only raw runs are saved and are judged on display, so changing rules or rated mAh re-judges old charges.
- `History` / `HistoryFormat`: append-only `filesDir/history.csv`. `D` = daily reading, `M` = measured charge.
  Don't change the field count of either: add a new line type instead.
- `DailyJob`: persisted 12-hour job. Opening the app records too.
- `HistoryChart`: one series per chart, never two y-axes. Colours were validated against both card colours.

## The owner's phone (readings of 2026-11-22)

- POCO F6 Pro 23113RKC6G (`vermeer`), SM8550, Android 16, HyperOS OS3.0.306.0.WNKMIXM.
- Cycle count 1080. State of health blocked.
- Charge counter in **mAh** (2087 at 58%, so about 3598 full, about 72% of 5000 typical). Current in **µA,
  negative while charging**. The counter's rise over a few seconds roughly matched the current, so both
  seem to be on the same scale (no cell factor seen). Not yet confirmed over a whole charge.
- Not seen yet: an unplugged reading, and a real measured charge.

## Platform facts (checked in AOSP source, 2026-11-22)

- `EXTRA_CYCLE_COUNT` is public from API 34, no permission. The HAL sends 0 when the device has no count, so 0
  is never shown as a count.
- `BATTERY_PROPERTY_STATE_OF_HEALTH` (10) needs BATTERY_STATS unless the build enables
  `state_of_health_public`. It is not in the public SDK, even though some articles say Android 16 opened it.
  The app probes it and catches SecurityException. The HAL returns 0 when unsupported.

## Owner's decisions

- Health comes from an on-phone estimate: no ADB/PC unlock, no bug-report import.
- Extra: history chart. No widget, no alerts, no always-on service.
