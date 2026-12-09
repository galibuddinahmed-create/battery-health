package com.gahmed.batteryhealth

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowInsetsController
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Switch
import android.widget.TextView
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.roundToInt

class MainActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            update()
            handler.postDelayed(this, REFRESH_MS)
        }
    }

    private val dateFormat = DateTimeFormatter.ofPattern("d MMM yyyy")
    private val shortDateFormat = DateTimeFormatter.ofPattern("d MMM")
    private val recent = ArrayDeque<Snapshot>()
    private var saved: List<DayReading> = emptyList()
    private var runs: List<ChargeRun> = emptyList()
    private var verdicts: List<Verdict> = emptyList()
    private var health: Health? = null
    private var wasMeasuring = false
    private var syncingAutoSwitch = false
    private lateinit var prefs: Prefs
    private lateinit var device: Device

    override fun onCreate(savedInstanceState: Bundle?) {
        prefs = Prefs(this)
        val resolved = applySelectedTheme()
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        applySystemBarAppearance(resolved)
        findViewById<View>(R.id.root).padForSystemBars()
        device = BatteryReader.device(this)

        findViewById<Button>(R.id.btnTheme).apply {
            text = prefs.themeMode.shortLabel
            setOnClickListener { askTheme() }
        }
        findViewById<Button>(R.id.btnMeasure).setOnClickListener { measurePressed() }
        findViewById<Button>(R.id.btnCapacity).setOnClickListener { askCapacity() }
        findViewById<Switch>(R.id.swAutoMeasure).setOnCheckedChangeListener { _, checked ->
            if (!syncingAutoSwitch) autoMeasureToggled(checked)
        }
        findViewById<Button>(R.id.btnStandbyNotif).setOnClickListener { openStandbyNotificationSettings() }
        findViewById<Button>(R.id.btnAppSettings).setOnClickListener { openAppSettings() }
        findViewById<Button>(R.id.btnCopy).setOnClickListener { copyReadings() }
        findViewById<Button>(R.id.btnShow).setOnClickListener {
            val report = findViewById<TextView>(R.id.tvReport)
            val show = report.visibility != View.VISIBLE
            report.visibility = if (show) View.VISIBLE else View.GONE
            if (show) report.text = reportText()
        }
    }

    private fun applySelectedTheme(): ResolvedTheme {
        val systemNight = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val resolved = ThemeResolver.resolve(prefs.themeMode, systemNight)
        setTheme(
            when (resolved) {
                ResolvedTheme.LIGHT -> R.style.AppTheme_Light
                ResolvedTheme.DARK -> R.style.AppTheme_Dark
                ResolvedTheme.OLED -> R.style.AppTheme_Oled
            },
        )
        return resolved
    }

    private fun applySystemBarAppearance(resolved: ResolvedTheme) {
        val controller = window.insetsController ?: return
        val light = resolved == ResolvedTheme.LIGHT
        val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
            WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        controller.setSystemBarsAppearance(if (light) mask else 0, mask)
    }

    private fun askTheme() {
        val modes = ThemeMode.entries
        val labels = modes.map { it.label }.toTypedArray()
        val current = modes.indexOf(prefs.themeMode).coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle("Appearance")
            .setSingleChoiceItems(labels, current) { dialog, which ->
                val chosen = modes[which]
                dialog.dismiss()
                if (chosen != prefs.themeMode) {
                    prefs.themeMode = chosen
                    recreate()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    override fun onStart() {
        super.onStart()
        recent.clear()
        MeasureService.saveIfCutOff(this)
        MeasureService.ensureAutoRunning(this)
        History.record(this, BatteryReader.read(this))
        wasMeasuring = MeasureService.isActivelyMeasuring
        reload()
        handler.post(tick)
    }

    override fun onStop() {
        handler.removeCallbacks(tick)
        super.onStop()
    }

    private fun reload() {
        saved = History.readings(this)
        runs = History.runs(this)
        val rated = prefs.ratedMah
        verdicts = if (rated == null) emptyList() else runs.map { CapacityEstimator.judge(it, rated) }
        health = if (rated == null) null else CapacityEstimator.health(verdicts, rated)

        val subtitle = if (rated != null) {
            "${device.model} · ${number(rated)} mAh · Offline"
        } else {
            "${device.model} · Offline"
        }
        setText(R.id.tvDeviceSubtitle, subtitle)
        setText(
            R.id.btnCapacity,
            rated?.let { "Capacity when new: ${number(it)} mAh (change)" } ?: "Set capacity when new",
        )
        showCharges()
        showHistory()
        showCharts()
    }

    private fun update() {
        val measuring = MeasureService.isActivelyMeasuring
        if (wasMeasuring && !measuring) reload()
        wasMeasuring = measuring

        val now = BatteryReader.read(this)
        recent.addLast(now)
        while (recent.size > SAMPLES_KEPT) recent.removeFirst()
        showHealth(now)
        showCycles(now)
        showMeasuring(now, measuring)
        showAutoMeasure()
        showDetails(now)
    }

    private fun showHealth(now: Snapshot) {
        val rated = prefs.ratedMah
        val result = health
        val needed = CapacityEstimator.CHARGES_FOR_RESULT

        val tvHealth = findViewById<TextView>(R.id.tvHealth)
        val tvCapacity = findViewById<TextView>(R.id.tvHealthCapacity)
        val tvBadge = findViewById<TextView>(R.id.tvHealthBadge)
        val gauge = findViewById<HealthGaugeView>(R.id.gaugeHealth)

        val note: String
        when {
            rated == null -> {
                tvHealth.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
                tvHealth.setTextColor(themeColor(R.attr.inkSecondary))
                tvHealth.text = "Not measured yet"
                tvCapacity.visibility = View.GONE
                stylePill(tvBadge, "Setup needed", R.attr.inkSecondary, R.attr.bgSurfaceSubtle)
                gauge.setHealth(null, themeColor(R.attr.inkMuted), isHint = true)
                note = "First set the capacity when new, from your phone’s spec sheet."
            }
            result != null -> {
                val (fgAttr, bgAttr) = healthPalette(result.percent)
                tvHealth.setTextSize(TypedValue.COMPLEX_UNIT_SP, 40f)
                tvHealth.setTextColor(themeColor(fgAttr))
                tvHealth.text = if (result.provisional) "~${result.percent}%" else "${result.percent}%"
                tvCapacity.visibility = View.VISIBLE
                tvCapacity.text = "${number(result.mah)} of ${number(rated)} mAh"
                gauge.setHealth(result.percent, themeColor(fgAttr), isHint = false)

                if (result.provisional) {
                    stylePill(tvBadge, "Provisional · ${result.charges}/$needed", R.attr.statusWarn, R.attr.statusWarnSoft)
                    note = "Provisional estimate from ${result.charges} of $needed measured charges. Measure ${needed - result.charges} more for a steady result."
                } else {
                    val spreadText = result.spreadPercent?.let { " · ±$it%" }.orEmpty()
                    val label = if (result.goodCharges >= 2) "Verified$spreadText" else "Estimated$spreadText"
                    stylePill(tvBadge, label, fgAttr, bgAttr)
                    val used = minOf(result.charges, CapacityEstimator.CHARGES_AVERAGED)
                    val verifiedPart = if (result.goodCharges > 0) " (${result.goodCharges} dual-verified)" else ""
                    note = "Weighted median of your last $used charges$verifiedPart. Wider charges with matching counter and current carry more weight."
                }
            }
            else -> {
                val hint = Readings.counterHintPercent(now, saved, rated)
                tvHealth.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
                tvHealth.setTextColor(themeColor(R.attr.inkSecondary))
                tvHealth.text = "Not measured yet"
                if (hint != null) {
                    tvCapacity.visibility = View.VISIBLE
                    tvCapacity.text = "Counter hints ~$hint% (unchecked)"
                    gauge.setHealth(hint, themeColor(R.attr.inkMuted), isHint = true)
                } else {
                    tvCapacity.visibility = View.GONE
                    gauge.setHealth(null, themeColor(R.attr.inkMuted), isHint = true)
                }
                stylePill(tvBadge, "0/$needed charges", R.attr.inkSecondary, R.attr.bgSurfaceSubtle)
                val hintText = hint
                    ?.let { " The phone’s charge counter hints at roughly $it%, but measuring a full charge checks it." }
                    .orEmpty()
                note = "Measure $needed charges to build a reliable health estimate.$hintText"
            }
        }
        val reported = Readings.healthPercent(now.stateOfHealth)?.let { " Your phone itself reports $it%." }.orEmpty()
        setText(R.id.tvHealthNote, note + reported)
    }

    private fun showCycles(now: Snapshot) {
        val cycles = Readings.cycles(now.cycleRaw)
        val tvCycles = findViewById<TextView>(R.id.tvCycles)
        val tvBadge = findViewById<TextView>(R.id.tvCyclesBadge)
        tvCycles.text = cycles?.let(::number) ?: "Not reported"
        tvCycles.setTextColor(themeColor(if (cycles != null) R.attr.inkPrimary else R.attr.inkMuted))

        val drops = HistoryFormat.drops(saved)
        val validHistory = saved.mapNotNull { r -> Readings.cycles(r.cycleRaw)?.let { r.time to it } }
        when {
            drops.isNotEmpty() -> {
                tvBadge.visibility = View.VISIBLE
                stylePill(tvBadge, "Reset detected", R.attr.statusBad, R.attr.statusBadSoft)
            }
            validHistory.size >= 2 -> {
                val first = validHistory.first()
                val last = validHistory.last()
                val delta = last.second - first.second
                val days = ChronoUnit.DAYS.between(
                    Instant.ofEpochMilli(first.first).atZone(ZoneId.systemDefault()).toLocalDate(),
                    Instant.ofEpochMilli(last.first).atZone(ZoneId.systemDefault()).toLocalDate(),
                ).toInt()
                if (delta >= 0 && days >= 1) {
                    tvBadge.visibility = View.VISIBLE
                    stylePill(tvBadge, "+${number(delta)} in ${days}d", R.attr.inkSecondary, R.attr.bgSurfaceSubtle)
                } else {
                    tvBadge.visibility = View.GONE
                }
            }
            else -> tvBadge.visibility = View.GONE
        }

        setText(
            R.id.tvCyclesNote,
            when {
                cycles != null ->
                    "Counted by the phone itself. One cycle is 100% of charge used, which can be spread across several charges."
                now.cycleRaw == 0 ->
                    "Your phone doesn’t report this. It answered 0, which on a used phone means the count isn’t kept or isn’t shared."
                else -> "Your phone doesn’t report this."
            },
        )
    }

    private fun showMeasuring(now: Snapshot, measuring: Boolean) {
        val btn = findViewById<Button>(R.id.btnMeasure)
        val badge = findViewById<TextView>(R.id.tvMeasureBadge)
        val liveBox = findViewById<LinearLayout>(R.id.boxMeasureLive)
        val pb = findViewById<ProgressBar>(R.id.pbMeasure)
        val tvProgress = findViewById<TextView>(R.id.tvMeasureProgress)
        val tvElapsed = findViewById<TextView>(R.id.tvMeasureElapsed)
        val tvPreview = findViewById<TextView>(R.id.tvMeasurePreview)

        if (measuring) {
            btn.text = "Stop measuring"
            btn.setBackgroundResource(R.drawable.btn_stop)
            btn.setTextColor(Color.WHITE)
        } else {
            btn.text = "Measure this charge"
            btn.setBackgroundResource(R.drawable.btn_primary)
            btn.setTextColor(themeColor(R.attr.brandOn))
        }

        val level = now.levelPercent ?: 0
        val highest = CapacityEstimator.HIGHEST_START
        val live = MeasureService.liveStatus()

        if (measuring && live != null) {
            liveBox.visibility = View.VISIBLE
            pb.max = live.targetSpan
            pb.progress = live.span.coerceIn(0, live.targetSpan)
            if (live.waitingForCharger) {
                stylePill(badge, "Waiting", R.attr.statusWarn, R.attr.statusWarnSoft)
                tvProgress.text = "Waiting for charger…"
                tvElapsed.text = ""
                tvPreview.visibility = View.GONE
            } else {
                val ready = live.span >= live.targetSpan
                val badgeText = when {
                    ready -> "Ready to finish"
                    live.automatic -> "Auto-measuring"
                    else -> "Measuring"
                }
                stylePill(badge, badgeText, R.attr.statusGood, R.attr.statusGoodSoft)
                val from = live.startLevel ?: level
                val to = live.currentLevel ?: level
                tvProgress.text = "$from% → $to%  ·  ${live.span} of ${live.targetSpan} pts"
                val mins = (live.elapsedMs / 60_000L).toInt()
                tvElapsed.text = if (mins < 1) "<1 min" else "$mins min"
                val rated = prefs.ratedMah
                val preview = live.previewMah
                if (preview != null && rated != null) {
                    val pct = (preview * 100.0 / rated).roundToInt().coerceIn(1, 100)
                    tvPreview.visibility = View.VISIBLE
                    tvPreview.text = "Live preview: ~${number(preview)} mAh (~$pct%)"
                } else {
                    tvPreview.visibility = View.GONE
                }
            }
            setText(R.id.tvMeasure, live.statusText)
        } else {
            liveBox.visibility = View.GONE
            val temp = now.temperatureTenths
            val tempNote = when {
                temp != null && temp > 430 -> " Battery is warm (${oneDecimal(temp / 10.0)} °C) — letting it cool gives a cleaner reading."
                temp != null && temp < 120 -> " Battery is cold (${oneDecimal(temp / 10.0)} °C) — warming up gives a cleaner reading."
                else -> ""
            }
            when {
                MeasureService.isInStandby && MeasureService.isSkippingHighLevel -> {
                    stylePill(badge, "Standby · >$highest%", R.attr.inkSecondary, R.attr.bgSurfaceSubtle)
                    setText(
                        R.id.tvMeasure,
                        "Auto-measure is standing by. Plugged in at $level% — automatic recording starts when you plug in at $highest% or lower.",
                    )
                }
                MeasureService.isInStandby -> {
                    stylePill(badge, "Auto-measure on", R.attr.statusGood, R.attr.statusGoodSoft)
                    setText(
                        R.id.tvMeasure,
                        "Standing by with zero wake lock. Your next charge starting at $highest% or lower will be measured automatically — or tap below to start manually.$tempNote",
                    )
                }
                level > highest -> {
                    stylePill(badge, "Above $highest%", R.attr.inkSecondary, R.attr.bgSurfaceSubtle)
                    setText(
                        R.id.tvMeasure,
                        "Battery is at $level%. Measuring needs to start at $highest% or lower — around 20–30% is best.",
                    )
                }
                else -> {
                    stylePill(badge, "Ready", R.attr.statusGood, R.attr.statusGoodSoft)
                    setText(
                        R.id.tvMeasure,
                        "Tap the button, plug in, and let it climb at least ${CapacityEstimator.MIN_SPAN + 1} points (to ${level + CapacityEstimator.MIN_SPAN + 1}% or more). Screen can be off; don’t swipe the app away.$tempNote",
                    )
                }
            }
        }
    }

    private fun showAutoMeasure() {
        val enabled = prefs.autoMeasure
        val sw = findViewById<Switch>(R.id.swAutoMeasure)
        if (sw.isChecked != enabled) {
            syncingAutoSwitch = true
            sw.isChecked = enabled
            syncingAutoSwitch = false
        }
        val hintBox = findViewById<LinearLayout>(R.id.boxAutoHint)
        if (!enabled) {
            hintBox.visibility = View.GONE
            return
        }
        hintBox.visibility = View.VISIBLE
        val hidden = Notifier.isStandbyHidden(this)
        val tvStatus = findViewById<TextView>(R.id.tvAutoNotifStatus)
        val btn = findViewById<Button>(R.id.btnStandbyNotif)
        if (hidden) {
            tvStatus.setTextColor(themeColor(R.attr.statusGood))
            tvStatus.text = "✓ Standby notification is hidden — your shade stays clean while Auto-measure runs."
            btn.setText(R.string.notif_settings)
        } else {
            tvStatus.setTextColor(themeColor(R.attr.inkSecondary))
            tvStatus.text = "Want a clean notification shade? Tap below and switch off “Waiting for charger” — Auto-measure keeps running."
            btn.setText(R.string.hide_standby_notif)
        }
    }

    private fun autoMeasureToggled(enabled: Boolean) {
        if (!enabled) {
            MeasureService.disableAuto(this)
            toast("Auto-measure turned off.")
            update()
            return
        }
        if (prefs.ratedMah == null) {
            syncingAutoSwitch = true
            findViewById<Switch>(R.id.swAutoMeasure).isChecked = false
            syncingAutoSwitch = false
            askCapacity()
            return
        }
        prefs.autoMeasure = true
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_AUTO_NOTIFICATIONS)
        } else {
            startAutoMeasuring()
        }
    }

    private fun startAutoMeasuring() {
        if (!prefs.autoMeasure) return
        if (MeasureService.startAuto(this)) {
            toast("Auto-measure is on. Plug in at ${CapacityEstimator.HIGHEST_START}% or lower to record automatically.")
            handler.postDelayed({ update() }, 300)
        } else {
            prefs.autoMeasure = false
            toast("Couldn’t start Auto-measure. Try toggling it again.")
            update()
        }
    }

    private fun openStandbyNotificationSettings() {
        val channelIntent = Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            putExtra(Settings.EXTRA_CHANNEL_ID, Notifier.CHANNEL_STANDBY)
        }
        val appNotifIntent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
        }
        try {
            startActivity(channelIntent)
        } catch (e: Exception) {
            try {
                startActivity(appNotifIntent)
            } catch (e2: Exception) {
                openAppSettings()
            }
        }
    }

    private fun measurePressed() {
        if (MeasureService.isActivelyMeasuring) {
            MeasureService.stop()
            update()
            return
        }
        if (prefs.ratedMah == null) {
            askCapacity()
            return
        }
        val level = BatteryReader.read(this).levelPercent ?: return
        if (level > CapacityEstimator.HIGHEST_START) {
            toast("Start at ${CapacityEstimator.HIGHEST_START}% or lower. It’s at $level% now.")
            return
        }
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_NOTIFICATIONS)
        } else {
            startMeasuring()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        // Measuring works without the notification, so start whatever the answer was.
        when (requestCode) {
            REQUEST_NOTIFICATIONS -> startMeasuring()
            REQUEST_AUTO_NOTIFICATIONS -> startAutoMeasuring()
        }
    }

    private fun startMeasuring() {
        if (MeasureService.start(this)) {
            toast("Measuring. Plug in the charger if it isn’t already.")
            // The service starts a moment later.
            handler.postDelayed({ update() }, 300)
        } else {
            toast("Couldn’t start measuring. Tap the button again.")
        }
    }

    private fun askCapacity() {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            hint = "mAh, for example 5000"
            setText(prefs.ratedMah?.toString().orEmpty())
        }
        val frame = FrameLayout(this).apply {
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(input)
        }
        AlertDialog.Builder(this)
            .setTitle("Capacity when new (mAh)")
            .setView(frame)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ ->
                val value = input.text.toString().toIntOrNull()
                if (value != null && value in RATED_RANGE) {
                    prefs.ratedMah = value
                    reload()
                    update()
                } else {
                    toast("Enter a number from ${RATED_RANGE.first} to ${RATED_RANGE.last}.")
                }
            }
            .show()
    }

    private fun openAppSettings() {
        try {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        } catch (e: Exception) {
            toast("Open Settings, then Apps, then Battery Health.")
        }
    }

    private fun showCharges() {
        val container = findViewById<LinearLayout>(R.id.listCharges)
        container.removeAllViews()

        if (verdicts.isEmpty()) {
            setText(R.id.tvCharges, "No charges measured yet.")
            return
        }

        val validCount = verdicts.count { it.mah != null }
        val verifiedCount = verdicts.count { it.confidence == Confidence.GOOD }
        val latest = verdicts.last()
        val latestSummary = if (latest.mah != null && latest.percent != null) {
            " · latest ${latest.percent.roundToInt().coerceAtMost(100)}%"
        } else {
            " · latest not used"
        }
        setText(
            R.id.tvCharges,
            "${verdicts.size} recorded · $validCount used ($verifiedCount verified)$latestSummary",
        )

        val recentList = verdicts.takeLast(CHARGES_LISTED).asReversed()
        recentList.forEachIndexed { index, verdict ->
            container.addView(buildChargeCard(verdict, topMargin = if (index == 0) 0 else dp(10)))
        }
    }

    private fun buildChargeCard(verdict: Verdict, topMargin: Int): View {
        val run = verdict.run
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.tile)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { this.topMargin = topMargin }
        }

        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val leftTitle = TextView(this).apply {
            val range = if (run.fromLevel != null && run.toLevel != null) {
                "  ·  ${run.fromLevel}% → ${run.toLevel}%"
            } else {
                ""
            }
            text = "${day(run.start)}$range"
            setTextColor(themeColor(R.attr.inkPrimary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        topRow.addView(leftTitle)

        val mah = verdict.mah
        val pct = verdict.percent
        val rightVal = TextView(this).apply {
            if (mah != null && pct != null) {
                val h = pct.roundToInt().coerceAtMost(100)
                text = "$h%"
                setTextColor(themeColor(healthPalette(h).first))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            } else {
                text = "Not used"
                setTextColor(themeColor(R.attr.inkMuted))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            }
        }
        topRow.addView(rightVal)
        box.addView(topRow)

        val badgeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { this.topMargin = dp(6) }
        }

        val pill = TextView(this).apply {
            setBackgroundResource(R.drawable.pill)
            setPadding(dp(8), dp(2), dp(8), dp(2))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        when {
            verdict.problem != null -> stylePill(pill, "Skipped", R.attr.statusBad, R.attr.statusBadSoft)
            verdict.confidence == Confidence.GOOD -> stylePill(pill, "Verified", R.attr.statusGood, R.attr.statusGoodSoft)
            else -> stylePill(pill, "Low confidence", R.attr.statusWarn, R.attr.statusWarnSoft)
        }
        badgeRow.addView(pill)

        if (mah != null) {
            val mahView = TextView(this).apply {
                text = "${number(mah.roundToInt())} mAh"
                setTextColor(themeColor(R.attr.inkSecondary))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { marginStart = dp(8) }
            }
            badgeRow.addView(mahView)
        }

        Wording.fitSummary(run)?.let { fit ->
            val fitView = TextView(this).apply {
                text = "· $fit"
                setTextColor(themeColor(R.attr.inkMuted))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { marginStart = dp(6) }
            }
            badgeRow.addView(fitView)
        }
        box.addView(badgeRow)

        val notes = mutableListOf<String>()
        if (verdict.problem != null) {
            notes += Wording.problemReason(verdict).replaceFirstChar { it.uppercase() }
        } else if (verdict.confidence == Confidence.LOW) {
            notes += if (verdict.nonLinear) {
                "Battery percentage jumped unevenly during this charge."
            } else {
                "Counter and current methods couldn’t confirm each other."
            }
        }
        if (run.span >= CapacityEstimator.MIN_SPAN) {
            val parts = listOfNotNull(
                run.counterMah?.let { "Counter ${number(it.roundToInt())}" },
                run.currentMah?.let { "Current ${number(it.roundToInt())}" },
                run.counterAtFullMah?.let { "At 100% ${number(it.roundToInt())}" },
            )
            if (parts.isNotEmpty()) notes += parts.joinToString(" · ") + " mAh"
            if (verdict.cellMismatch) notes += "⚠ Possible dual-cell reporting mismatch."
            if (verdict.temperatureOutsideRange) notes += "⚠ Battery was outside 10–45 °C."
        }
        if (notes.isNotEmpty()) {
            val noteView = TextView(this).apply {
                text = notes.joinToString("\n")
                setTextColor(themeColor(R.attr.inkSecondary))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setLineSpacing(0f, 1.2f)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { this.topMargin = dp(6) }
            }
            box.addView(noteView)
        }
        return box
    }

    private fun showCharts() {
        findViewById<HistoryChart>(R.id.chartHealth).show(
            name = "Health per measured charge",
            points = verdicts.mapNotNull { verdict ->
                verdict.percent?.let { ChartPoint(verdict.run.start, it.roundToInt().coerceAtMost(100)) }
            },
            unit = "%",
            emptyText = "Appears after your first measured charge",
            fixedRange = 60..100,
        )
        findViewById<HistoryChart>(R.id.chartCycles).show(
            name = "Charge cycles",
            points = saved.mapNotNull { reading ->
                Readings.cycles(reading.cycleRaw)?.let { ChartPoint(reading.time, it) }
            },
            unit = "",
            emptyText = "No cycle counts saved yet",
            markers = HistoryFormat.drops(saved).map { it.time }.toSet(),
        )
    }

    private fun showDetails(now: Snapshot) {
        val state = when (now.charge) {
            Charge.CHARGING -> "Charging"
            Charge.DISCHARGING -> "On battery"
            Charge.NOT_CHARGING -> "Not charging"
            Charge.FULL -> "Full"
            Charge.UNKNOWN -> "Unknown"
        }
        setText(R.id.tvNowLevel, now.levelPercent?.let { "$it%" } ?: "–")
        setText(R.id.tvNowState, state + (now.pluggedInto?.let { " · $it" } ?: ""))

        val tvTemp = findViewById<TextView>(R.id.tvNowTemp)
        val tvTempSub = findViewById<TextView>(R.id.tvNowTempSub)
        val temp = now.temperatureTenths
        if (temp != null) {
            tvTemp.text = "${oneDecimal(temp / 10.0)} °C"
            val (label, colorAttr) = when {
                temp > 450 -> "Too hot" to R.attr.statusBad
                temp > 400 -> "Warm" to R.attr.statusWarn
                temp < 100 -> "Too cold" to R.attr.statusBad
                else -> "Normal" to R.attr.inkSecondary
            }
            tvTempSub.text = label
            tvTempSub.setTextColor(themeColor(colorAttr))
        } else {
            tvTemp.text = "–"
            tvTempSub.text = "Not reported"
            tvTempSub.setTextColor(themeColor(R.attr.inkSecondary))
        }

        val watts = Readings.watts(now)
        val ma = Readings.milliAmps(now.currentRaw, now.charge)
        if (watts != null) {
            setText(R.id.tvNowPower, "${oneDecimal(watts)} W")
            setText(R.id.tvNowCurrent, ma?.let { "~${number(it.roundToInt())} mA" } ?: "Charging")
        } else if (ma != null) {
            setText(R.id.tvNowPower, "${number(ma.roundToInt())} mA")
            setText(R.id.tvNowCurrent, if (now.charge == Charge.DISCHARGING) "Drawing" else state)
        } else {
            setText(R.id.tvNowPower, "–")
            setText(R.id.tvNowCurrent, "Not reported")
        }

        val mv = Readings.milliVolts(now.voltageRaw)
        setText(R.id.tvNowVoltage, mv?.let { String.format(Locale.getDefault(), "%.2f V", it / 1000.0) } ?: "–")
        setText(R.id.tvNowCondition, now.condition)
    }

    private fun showHistory() {
        val list = findViewById<LinearLayout>(R.id.listHistory)
        val alert = findViewById<TextView>(R.id.tvHistoryAlert)
        list.removeAllViews()

        val first = saved.firstOrNull()
        if (first == null) {
            setText(R.id.tvHistorySummary, "No readings saved yet.")
            alert.visibility = View.GONE
            return
        }

        val days = if (saved.size == 1) "1 day" else "${saved.size} days"
        setText(R.id.tvHistorySummary, "$days saved since ${day(first.time)}.")

        val drops = HistoryFormat.drops(saved)
        if (drops.isNotEmpty()) {
            alert.visibility = View.VISIBLE
            (alert.background?.mutate() as? GradientDrawable)?.setColor(themeColor(R.attr.statusBadSoft))
            alert.text = drops.joinToString("\n") {
                "⚠ Cycle count fell from ${number(it.from)} to ${number(it.to)} on ${day(it.time)} (an update reset it, or a new battery)."
            }
        } else {
            alert.visibility = View.GONE
        }

        val recentDays = saved.takeLast(DAYS_LISTED).asReversed()
        recentDays.forEachIndexed { i, reading ->
            if (i > 0) {
                list.addView(
                    View(this).apply {
                        setBackgroundColor(themeColor(R.attr.bgDivider))
                        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, maxOf(1, dp(1)))
                    },
                )
            }
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(2), dp(9), dp(2), dp(9))
            }
            val left = TextView(this).apply {
                text = shortDay(reading.time)
                setTextColor(themeColor(R.attr.inkSecondary))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val right = TextView(this).apply {
                val cycles = Readings.cycles(reading.cycleRaw)?.let { "${number(it)} cycles" } ?: "not reported"
                text = cycles
                setTextColor(themeColor(R.attr.inkPrimary))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            }
            row.addView(left)
            row.addView(right)
            list.addView(row)
        }
    }

    private fun copyReadings() {
        update()
        val text = reportText()
        systemService<ClipboardManager>().setPrimaryClip(ClipData.newPlainText("Battery readings", text))
        findViewById<TextView>(R.id.tvReport).text = text
        toast("Copied. Now paste it to Claude.")
    }

    private fun reportText(): String {
        val now = recent.lastOrNull() ?: BatteryReader.read(this)
        val chargeLines = runs.takeLast(RUNS_IN_REPORT).flatMap { run ->
            listOfNotNull(HistoryFormat.format(run), HistoryFormat.formatQuality(run))
        }
        return Readings.report(
            device = device,
            snapshot = now,
            recentCurrents = recent.map { it.currentRaw },
            recentCounters = recent.map { it.counterRaw },
            daysSaved = saved.size,
            ratedMah = prefs.ratedMah,
            chargeLines = chargeLines,
        )
    }

    private fun healthPalette(percent: Int): Pair<Int, Int> = when {
        percent >= 85 -> R.attr.statusGood to R.attr.statusGoodSoft
        percent >= 70 -> R.attr.statusWarn to R.attr.statusWarnSoft
        else -> R.attr.statusBad to R.attr.statusBadSoft
    }

    private fun stylePill(view: TextView, text: String, textColorAttr: Int, bgColorAttr: Int) {
        view.text = text
        view.setTextColor(themeColor(textColorAttr))
        (view.background?.mutate() as? GradientDrawable)?.setColor(themeColor(bgColorAttr))
    }

    private fun setText(id: Int, text: String) {
        findViewById<TextView>(id).text = text
    }

    private fun number(value: Int): String = String.format(Locale.getDefault(), "%,d", value)

    private fun oneDecimal(value: Double): String = String.format(Locale.getDefault(), "%.1f", value)

    private fun day(time: Long): String =
        dateFormat.format(Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()))

    private fun shortDay(time: Long): String =
        shortDateFormat.format(Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()))

    private companion object {
        const val REFRESH_MS = 2_000L
        const val SAMPLES_KEPT = 10
        const val DAYS_LISTED = 7
        const val CHARGES_LISTED = 5
        const val RUNS_IN_REPORT = 10
        const val REQUEST_NOTIFICATIONS = 1
        const val REQUEST_AUTO_NOTIFICATIONS = 2
        val RATED_RANGE = 1000..20_000
    }
}
