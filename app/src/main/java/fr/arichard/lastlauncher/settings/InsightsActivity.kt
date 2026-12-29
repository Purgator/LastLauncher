package fr.arichard.lastlauncher.settings

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import fr.arichard.lastlauncher.LauncherApp
import fr.arichard.lastlauncher.R
import fr.arichard.lastlauncher.databinding.ActivityInsightsBinding
import fr.arichard.lastlauncher.predict.Backtester
import fr.arichard.lastlauncher.predict.Calibration
import fr.arichard.lastlauncher.predict.PredictionEngine
import fr.arichard.lastlauncher.ui.StatusLine

/**
 * "How it works": a terminal-style live report of the prediction engine — what data
 * it keeps, which signals it weighs, and the current ranking with the reasons behind
 * it. Everything shown is computed on-device from the local database.
 */
class InsightsActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        LandscapeMode.apply(this)
        val binding = ActivityInsightsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        title = getString(R.string.pref_insights)

        binding.insightsText.text = getString(R.string.insights_loading)
        PredictionEngine.snapshot(this) { snap ->
            val base = render(snap)
            var alarmBlock = ""
            var backtestBlock = "\n\n§ " + getString(R.string.insights_backtest_title) +
                "\n  " + getString(R.string.insights_backtest_running)
            fun refresh() {
                if (!isDestroyed) binding.insightsText.text = base + alarmBlock + backtestBlock
            }
            refresh()
            // The alarm block reads system sources (binder/provider) — off-thread.
            val executor = java.util.concurrent.Executors.newSingleThreadExecutor()
            executor.execute {
                val alarm = renderAlarmSources()
                runOnUiThread { alarmBlock = alarm; refresh() }
                executor.shutdown()
            }
            // The backtest replays the whole log off-thread; appended when done.
            PredictionEngine.backtest(this) { report ->
                backtestBlock = renderBacktest(report)
                refresh()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        LandscapeMode.apply(this)
    }

    /** The walk-forward replay's scoreboard (roadmap Tier 0.1). */
    private fun renderBacktest(report: Backtester.Report?): String {
        val sb = StringBuilder()
        sb.append("\n\n§ ").append(getString(R.string.insights_backtest_title)).append("\n")
        if (report == null) {
            sb.append("  ")
                .append(getString(R.string.insights_backtest_none, Backtester.MIN_ROWS))
                .append("\n")
            return sb.toString()
        }
        sb.append("  ")
            .append(getString(R.string.insights_backtest_evaluated, report.evaluated, report.warmup))
            .append("\n")
        fun line(label: String, m: Backtester.Metrics) {
            sb.append(
                "  %-16s top1 %3.0f%% · trio %3.0f%% · top12 %3.0f%%\n".format(
                    java.util.Locale.US, label, m.hit1 * 100, m.hit3 * 100, m.hit12 * 100
                )
            )
        }
        line(getString(R.string.insights_backtest_engine), report.engine)
        line(getString(R.string.insights_backtest_mfu), report.mfu)
        line(getString(R.string.insights_backtest_lru), report.lru)
        sb.append("  ").append(getString(R.string.insights_backtest_excluded)).append("\n")
        return sb.toString()
    }

    /**
     * Raw next-alarm data from both system sources, as the launcher sees them.
     * Diagnostic block: the status-line alarm has repeatedly shown a wrong hour on
     * the owner's device, and this is the only way to see which source lies.
     */
    private fun renderAlarmSources(): String {
        val sb = StringBuilder()
        sb.append("\n\n§ ").append(getString(R.string.insights_alarm_title)).append("\n")
        val tz = java.util.TimeZone.getDefault()
        sb.append(
            "  timezone: %s (UTC%+d min)\n".format(
                java.util.Locale.US, tz.id, tz.getOffset(System.currentTimeMillis()) / 60000
            )
        )
        val info = getSystemService(android.app.AlarmManager::class.java)?.nextAlarmClock
        if (info == null) {
            sb.append("  AlarmClockInfo: null\n")
        } else {
            val fmt = java.text.SimpleDateFormat(
                "EEE yyyy-MM-dd HH:mm:ss zzz", java.util.Locale.US
            )
            sb.append("  AlarmClockInfo.triggerTime: ").append(info.triggerTime).append("\n")
            sb.append("    local: ").append(fmt.format(java.util.Date(info.triggerTime))).append("\n")
            sb.append("    owner: ")
                .append(info.showIntent?.creatorPackage ?: "?").append("\n")
        }
        val formatted = try {
            @Suppress("DEPRECATION")
            android.provider.Settings.System.getString(
                contentResolver, android.provider.Settings.System.NEXT_ALARM_FORMATTED
            )
        } catch (e: Exception) {
            null
        }
        sb.append("  NEXT_ALARM_FORMATTED: ")
            .append(formatted?.let { "\"$it\"" } ?: "null").append("\n")
        val parsed = StatusLine.parseTimeOfDay(formatted)
        sb.append("    parsed: ").append(
            parsed?.let { "%02d:%02d".format(java.util.Locale.US, it / 60, it % 60) } ?: "null"
        ).append("\n")
        if (info != null) {
            val cal = java.util.Calendar.getInstance().apply { timeInMillis = info.triggerTime }
            val trigger =
                cal.get(java.util.Calendar.HOUR_OF_DAY) * 60 + cal.get(java.util.Calendar.MINUTE)
            val display = StatusLine.reconcileAlarmMinutes(parsed, trigger)
            sb.append("  status line shows: ").append(
                "%02d:%02d".format(java.util.Locale.US, display / 60, display % 60)
            ).append("\n")
        }
        return sb.toString()
    }

    private fun render(s: PredictionEngine.Snapshot): String {
        val repo = (application as LauncherApp).repo
        fun label(pkg: String) = repo.byPackage(pkg)?.label ?: pkg
        val sb = StringBuilder()

        sb.append("§ ").append(getString(R.string.insights_how_title)).append("\n\n")
        sb.append(getString(R.string.insights_how_body)).append("\n\n")

        sb.append("§ ").append(getString(R.string.insights_weights_title)).append("\n")
        for ((key, value) in PredictionEngine.weights()) {
            val name = when (key) {
                "hour" -> getString(R.string.insights_w_hour)
                "daytype" -> getString(R.string.insights_w_daytype)
                "transition" -> getString(R.string.insights_w_transition)
                "trigger" -> getString(R.string.insights_w_trigger)
                "notification" -> getString(R.string.insights_w_notification)
                "miss" -> getString(R.string.insights_w_miss)
                else -> getString(R.string.insights_w_boost)
            }
            sb.append("  %-11s %s\n".format(java.util.Locale.US, "×$value", name))
        }
        sb.append("\n")

        sb.append("§ ").append(getString(R.string.insights_data_title)).append("\n")
        sb.append("  ").append(getString(R.string.insights_rows, s.totalRows)).append("\n")
        sb.append("  ").append(getString(R.string.insights_days, s.daysCovered)).append("\n")
        sb.append("  ").append(
            getString(R.string.insights_db, StatusLine.formatBytes(s.dbBytes))
        ).append("\n")
        sb.append("  ").append(getString(R.string.insights_today, s.launchesToday)).append("\n")
        sb.append("  ").append(getString(R.string.insights_misses, s.totalMisses)).append("\n")
        sb.append("  ").append(getString(R.string.insights_state_rows, s.stateRows)).append("\n")
        // Scan cost: proves the refresh stays flat whatever the log's size.
        sb.append("  ").append(
            getString(R.string.insights_scan, s.scanRows, s.scanMillis, s.loadMillis, s.freePages)
        ).append("\n\n")

        // Live hit-rate calibration (roadmap Tier 0.2) — observability only.
        sb.append("§ ").append(getString(R.string.insights_calibration_title)).append("\n")
        val cal = Calibration.parse(Prefs(this).calibration)
        if (cal.globalN == 0) {
            sb.append("  ").append(getString(R.string.insights_no_data)).append("\n\n")
        } else {
            sb.append("  ").append(
                getString(
                    R.string.insights_calibration_global,
                    (cal.globalEma * 100).toInt(), cal.globalN
                )
            ).append("\n")
            if (cal.binN.any { it > 0 }) {
                sb.append("  ").append(getString(R.string.insights_calibration_bins)).append("\n")
                for (i in 0 until Calibration.BIN_COUNT) {
                    if (cal.binN[i] > 0) {
                        sb.append(
                            "    %-7s %3d%%  n=%d\n".format(
                                java.util.Locale.US, Calibration.binLabel(i),
                                (cal.binEma[i] * 100).toInt(), cal.binN[i]
                            )
                        )
                    }
                }
            }
            sb.append("\n")
        }

        sb.append("§ ").append(getString(R.string.insights_context_title)).append("\n")
        sb.append("  ").append(
            getString(
                R.string.insights_context_now, s.hour,
                getString(if (s.weekend) R.string.insights_weekend else R.string.insights_weekday)
            )
        ).append("\n")
        s.prevApp?.let {
            sb.append("  ").append(getString(R.string.insights_prev_app, label(it))).append("\n")
        }
        s.activeTrigger?.let {
            sb.append("  ").append(getString(R.string.insights_trigger, it)).append("\n")
        }
        s.ambient?.let {
            sb.append("  ").append(getString(R.string.insights_ambient, it)).append("\n")
        }
        for ((pkg, minutes) in s.satiated) {
            sb.append("  ").append(
                getString(R.string.insights_satiated, minutes / 60, minutes % 60, label(pkg))
            ).append("\n")
        }
        if (s.notifying.isNotEmpty()) {
            sb.append("  ").append(
                getString(R.string.insights_notifying, s.notifying.size)
            ).append("\n")
        }
        sb.append("\n")

        // Corrections: which apps are paying for having been shown and passed over.
        sb.append("§ ").append(getString(R.string.insights_penalties_title)).append("\n")
        sb.append("  ").append(getString(R.string.insights_penalties_how)).append("\n")
        if (s.penalties.isEmpty()) {
            sb.append("  ").append(getString(R.string.insights_penalties_none)).append("\n")
        }
        for ((pkg, points, count) in s.penalties.take(PENALTY_LINES)) {
            sb.append(
                "  %-22s %7.2f  ×%d\n".format(java.util.Locale.US, label(pkg).take(22), -points, count)
            )
        }
        if (s.penalties.size > PENALTY_LINES) {
            sb.append("  ").append(
                getString(R.string.insights_penalties_more, s.penalties.size - PENALTY_LINES)
            ).append("\n")
        }
        sb.append("\n")

        val penaltyOf = s.penalties.associate { it.first to it.second }
        sb.append("§ ").append(getString(R.string.insights_ranking_title)).append("\n")
        if (s.topScores.isEmpty()) {
            sb.append("  ").append(getString(R.string.insights_no_data)).append("\n")
        }
        for ((i, entry) in s.topScores.withIndex()) {
            val (pkg, score) = entry
            val marks = buildString {
                if (i < 3) append(" ◈")
                if (pkg in s.boosted) append(" ↑boost")
                s.notifying[pkg]?.let { append(" ✉$it") }
                s.concentration[pkg]?.let { append(" ⌚×%.1f".format(java.util.Locale.US, it)) }
                penaltyOf[pkg]?.let { append(" ⊖%.1f".format(java.util.Locale.US, it)) }
            }
            sb.append(
                "  %2d. %-22s %6.2f%s\n"
                    .format(java.util.Locale.US, i + 1, label(pkg).take(22), score, marks)
            )
        }
        if (s.concentration.isNotEmpty()) {
            sb.append("  ").append(getString(R.string.insights_pages_note)).append("\n")
        }
        sb.append("\n").append(getString(R.string.insights_footer))
        return sb.toString()
    }

    private companion object {
        /** Penalised apps listed in full; the rest is a count. */
        const val PENALTY_LINES = 8
    }
}
