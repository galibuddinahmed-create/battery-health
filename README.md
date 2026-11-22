# Battery Health

An Android app that shows the battery's **charge cycles since new**, as counted by the phone, and keeps a daily
history. It needs Android 14 or newer and has no internet access.

This is **step 1 of 2**: it finds out what your phone reports. Step 2 adds a health % estimated while charging,
and a history chart.

## Install

1. On the phone, sign in to GitHub in the browser (the project is private).
2. Open https://github.com/galibuddinahmed-create/battery-health/releases/latest/download/Battery-Health.apk
3. Open the downloaded file. If Android asks, allow your browser to install apps, then tap **Install**.

Updates install over the old version and keep your history. Uninstalling deletes the history.

## Check your phone

1. Open Battery Health with the phone unplugged. Wait 20 seconds, tap **Copy readings** and paste it to Claude.
2. Plug in the charger, wait 20 seconds with the app open, then copy and paste again.

The copied text holds only the phone's model, software versions and battery figures. Tap
**Show what gets copied** to see it.

## Good to know

- **Not reported** means the phone doesn't share a cycle count with apps. The app never guesses one.
- One cycle is 100% of charge used, so two charges from 50% to 100% make one cycle.
- Xiaomi updates have been known to reset the count. The history flags it if the count falls.
- HyperOS may skip the background reading. Opening the app always saves that day's reading.
