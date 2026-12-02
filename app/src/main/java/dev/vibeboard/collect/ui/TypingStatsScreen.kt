// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import dev.vibeboard.collect.TypingStats
import dev.vibeboard.collect.VbCollect
import helium314.keyboard.latin.R
import helium314.keyboard.settings.SearchSettingsScreen
import helium314.keyboard.settings.preferences.PreferenceCategory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.DateFormatSymbols
import java.text.NumberFormat
import java.util.Locale

/**
 * "Your typing" (Your data and privacy): the numbers the keyboard already keeps about the way you type, read on this device and shown here. Read-only;
 * nothing is stored for it, nothing is counted for it and nothing typed is shown (only totals and key names). The numbers are [TypingStats].
 */
@Composable
fun TypingStatsScreen(onClickBack: () -> Unit) {
    val ctx = LocalContext.current
    remember { VbCollect.init(ctx) } // the settings can be opened before the keyboard has ever been shown
    val owner = LocalLifecycleOwner.current
    // read again every few seconds while the screen is shown (a few milliseconds each, on a background thread), so that a store still loading appears when it is ready
    val result by produceState<TypingStats.Result?>(null, owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                value = withContext(Dispatchers.Default) { VbCollect.data()?.stats?.let { TypingStats.compute(it) } }
                delay(3000L)
            }
        }
    }
    SearchSettingsScreen(onClickBack = onClickBack, title = stringResource(R.string.vb_stats_title), settings = emptyList()) {
        Scaffold(contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)) { innerPadding ->
            Column(Modifier.verticalScroll(rememberScrollState()).then(Modifier.padding(innerPadding))) {
                Text(stringResource(R.string.vb_stats_intro), Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
                val r = result
                if (r == null) {
                    Text(stringResource(R.string.vb_stats_loading), Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
                } else if (r.weeks.isEmpty()) {
                    Text(stringResource(R.string.vb_stats_none), Modifier.padding(16.dp), style = MaterialTheme.typography.bodyLarge)
                } else {
                    TypingStatsBody(r)
                }
            }
        }
    }
}

private fun int(n: Long): String = NumberFormat.getIntegerInstance().format(n)
private fun one(d: Double): String = String.format(Locale.getDefault(), "%.1f", d)

@Composable
private fun weekLabel(week: Int): String {
    val (m, d) = TypingStats.weekStart(week)
    return stringResource(R.string.vb_stats_week_of, DateFormatSymbols.getInstance().shortMonths[m - 1], d)
}

/** one figure: its name, its value ("Not enough typing yet" when [value] is null) and what it is based on */
@Composable
private fun StatRow(title: String, value: String?, basis: String) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(title, style = MaterialTheme.typography.bodyMedium)
        Text(value ?: stringResource(R.string.vb_stats_not_enough), style = MaterialTheme.typography.titleMedium,
            color = if (value == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)
        Text(basis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** a small bar chart, one bar per week, a gap where a week has too little typing; the same values are listed as text under it */
@Composable
private fun WeekChart(title: String, weeks: List<TypingStats.Week>, value: (TypingStats.Week) -> Double?, unit: String) {
    val bar = MaterialTheme.colorScheme.primary
    val axis = MaterialTheme.colorScheme.outline
    val values = weeks.map(value)
    val max = (values.filterNotNull().maxOrNull() ?: 0.0).let { if (it <= 0.0) 1.0 else it }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(title, style = MaterialTheme.typography.bodyMedium)
        Text(unit, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(4.dp))
        // the chart is a picture of the list below it, which a screen reader reads instead
        if (values.any { it != null }) Canvas(Modifier.fillMaxWidth().height(88.dp).clearAndSetSemantics { }) {
            val n = values.size.coerceAtLeast(1)
            val slot = size.width / n
            val barW = slot * 0.6f
            for ((i, v) in values.withIndex()) {
                if (v == null) continue
                val h = (size.height * (v / max)).toFloat().coerceAtLeast(2f)
                drawRect(bar, Offset(i * slot + (slot - barW) / 2f, size.height - h), Size(barW, h))
            }
            drawLine(axis, Offset(0f, size.height), Offset(size.width, size.height), strokeWidth = 2f)
        }
        Spacer(Modifier.height(4.dp))
        for ((i, wk) in weeks.withIndex()) {
            val v = values[i]
            Text(weekLabel(wk.week) + ": " + (if (v == null) stringResource(R.string.vb_stats_not_enough) else one(v)), style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun TypingStatsBody(r: TypingStats.Result) {
    val t = r.total
    PreferenceCategory(stringResource(R.string.vb_stats_cat_accuracy))
    WeekChart(stringResource(R.string.vb_stats_wrong_title), r.weeks, { it.wrongPer1000 }, stringResource(R.string.vb_stats_wrong_unit))
    WeekChart(stringResource(R.string.vb_stats_fixes_title), r.weeks, { it.fixesPer100 }, stringResource(R.string.vb_stats_fixes_unit))
    Text(stringResource(R.string.vb_stats_accuracy_note), Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant)

    PreferenceCategory(stringResource(R.string.vb_stats_cat_volume))
    for (wk in r.weeks)
        StatRow(weekLabel(wk.week), stringResource(R.string.vb_stats_volume_line, int(wk.words), int(wk.taps), int(wk.chars)), stringResource(R.string.vb_stats_volume_basis))

    PreferenceCategory(stringResource(R.string.vb_stats_cat_keys))
    if (r.missed.isEmpty()) {
        StatRow(stringResource(R.string.vb_stats_keys_title), if (r.keysWithEnoughTaps > 0) stringResource(R.string.vb_stats_keys_none) else null,stringResource(R.string.vb_stats_keys_basis, TypingStats.MIN_KEY_TAPS.toInt(), r.keysWithEnoughTaps))
    } else {
        for (k in r.missed)
            StatRow(stringResource(R.string.vb_stats_key_row, TypingStats.keyLabel(k.code)),
                stringResource(R.string.vb_stats_key_value, one(k.per1000), TypingStats.keyLabel(k.neighbor), k.neighborShare.toInt()),
                stringResource(R.string.vb_stats_key_basis, int(k.taps), int(k.misses)))
    }

    PreferenceCategory(stringResource(R.string.vb_stats_cat_habits))
    StatRow(stringResource(R.string.vb_stats_fast_title), t.fastPercent?.let { stringResource(R.string.vb_stats_percent, one(it)) },
        stringResource(R.string.vb_stats_basis_taps, int(t.intervalTaps)))
    StatRow(stringResource(R.string.vb_stats_bs_title), t.backspacesPer100?.let { one(it) }, stringResource(R.string.vb_stats_basis_words, int(t.words)))
    StatRow(stringResource(R.string.vb_stats_ac_title), t.acFiredPer100?.let { one(it) }, stringResource(R.string.vb_stats_basis_words, int(t.words)))
    StatRow(stringResource(R.string.vb_stats_undone_title), t.acUndonePercent?.let { stringResource(R.string.vb_stats_percent, one(it)) },
        stringResource(R.string.vb_stats_basis_fired, int(t.acFired)))
    StatRow(stringResource(R.string.vb_stats_picks_title), t.picksPer100?.let { one(it) }, stringResource(R.string.vb_stats_basis_words, int(t.words)))
    Text(stringResource(R.string.vb_stats_footer), Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
