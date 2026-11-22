# Battery Health

An Android app that shows the battery's **health %** (estimated while charging), its **charge cycles since new**
(counted by the phone) and how both change over time. It needs Android 14 or newer and has no internet access.

## Install or update

1. On the phone, sign in to GitHub in the browser (the project is private).
2. Open https://github.com/galibuddinahmed-create/battery-health/releases/latest/download/Battery-Health.apk
3. Open the downloaded file and tap **Install** or **Update**.

Updates keep your history. Uninstalling deletes it.

## Set up once

On Xiaomi: in the app tap **App settings**, then **Battery saver**, then **No restrictions**. Otherwise HyperOS
may pause measuring when the screen is off.

The capacity when new is filled in for the POCO F6 Pro / Redmi K70 (5,000 mAh). Other phones: tap
**Set capacity when new** and type the figure from the spec sheet.

## Measure your health

1. Let the battery run down to **54% or lower**. 20–30% is best.
2. Open the app, tap **Measure this charge**, then plug in. Allow the notification the first time.
3. Let it climb **at least 41 points** (for example 25% to 70%, or on to full). The screen can be off, but don't
   swipe the app away.
4. Unplug. The notification goes away within about 20 seconds and the result is in the app.

One charge gives a provisional figure. After **3** it's your result: the middle value of your last 5 charges.

## Good to know

- Health is an estimate and can be a few points out. The phone's battery percentage isn't perfectly even, and
  5,000 mAh is the typical capacity when new (some units start a little lower).
- Measuring isn't always on. It only runs when you press the button.
- One cycle is 100% of charge used, so two charges from 50% to 100% make one cycle.
- Xiaomi updates have been known to reset the cycle count. The chart marks it if the count falls.
- HyperOS may skip the daily background reading. Opening the app always saves that day's reading.
- If something looks wrong, tap **Copy readings** and paste it to Claude.
