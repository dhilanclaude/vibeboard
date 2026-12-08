// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.collect.VbPosture
import helium314.keyboard.latin.R
import kotlinx.coroutines.delay

/**
 * The posture calibration (docs/engine-decoder.md, "Posture"): three short rounds, one per posture (two thumbs, right thumb only, left thumb
 * only), each typing the same public sentence twice in the field below. Only the numbers of each tap (where, when, how long, the touch's
 * size, angle and pressure) and the round's posture are kept, in the collector's encrypted store, and only when the user finishes a round;
 * any round can be redone (it replaces the earlier one). Nothing is recorded outside a round.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun PostureCalibrationDialog(onClose: () -> Unit) {
    val names = listOf(R.string.vb_posture_two, R.string.vb_posture_right, R.string.vb_posture_left)
    val hints = listOf(R.string.vb_posture_hint_two, R.string.vb_posture_hint_right, R.string.vb_posture_hint_left)
    fun kept(p: Int) = VbCollect.data()?.stats?.calibrationCount(p) ?: 0
    fun firstOpen() = (0..2).firstOrNull { kept(it) == 0 } ?: 0
    var round by remember { mutableIntStateOf(firstOpen()) }
    var recording by remember { mutableStateOf(false) }
    var text by remember { mutableStateOf("") }
    var refused by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    val taps by produceState(0, recording) { while (recording) { value = VbPosture.calibrationTaps(); delay(300) }; value = 0 }
    val close = { VbPosture.cancelCalibration(); onClose() }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.vb_posture_round, round + 1, stringResource(names[round]))) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {   // scrolls: at a large font on a small phone the text and the field were taller than the dialog
                if (refresh < 0) Text("")   // read so that a finished round redraws the counts
                val labels = names.map { stringResource(it) }
                Text((0..2).joinToString("  ·  ") { p -> labels[p] + ": " + (kept(p).takeIf { it > 0 }?.let { "$it ✓" } ?: "–") },
                    style = MaterialTheme.typography.bodySmall)
                FlowRow {   // wraps instead of squeezing the three buttons
                    for (p in 0..2) TextButton(onClick = { VbPosture.cancelCalibration(); recording = false; text = ""; round = p }) { Text(stringResource(names[p])) }
                }
                Text(stringResource(hints[round]), Modifier.padding(vertical = 6.dp))
                Text("“" + VbPosture.CALIBRATION_TEXT + "”", style = MaterialTheme.typography.titleMedium)
                if (recording) {
                    OutlinedTextField(value = text, onValueChange = { text = it }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                        label = { Text(stringResource(R.string.vb_posture_progress, taps)) })
                }
                if (refused) Text(stringResource(R.string.vb_posture_refused), style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            if (!recording) TextButton(onClick = { refused = false; text = ""; VbPosture.startCalibration(round); recording = true }) {
                Text(stringResource(if (kept(round) > 0) R.string.vb_posture_redo else R.string.vb_posture_start))
            } else TextButton(onClick = {
                val n = VbPosture.finishCalibration(); recording = false; text = ""; refused = n < 0; refresh++
                if (n > 0) (0..2).firstOrNull { kept(it) == 0 }?.let { round = it }
            }) { Text(stringResource(R.string.vb_posture_done)) }
        },
        dismissButton = {
            Row {
                if (recording) TextButton(onClick = { text = ""; VbPosture.startCalibration(round) }) { Text(stringResource(R.string.vb_posture_redo)) }
                TextButton(onClick = close) { Text(stringResource(R.string.vb_posture_close)) }
            }
        },
    )
}

/** one line for the data screen: the share of taps per detected posture and the calibration rounds kept */
fun postureShares(n: List<Long>): String {
    val all = n.sum()
    return if (all == 0L) "no taps yet" else n.indices.joinToString(", ") { i ->
        String.format(java.util.Locale.ROOT, "%s %.1f %%", if (i == VbPosture.UNKNOWN) "one thumb, side unknown" else VbPosture.NAMES[i], 100.0 * n[i] / all) } + " of $all taps"
}

fun postureSummary(): String {
    val s = VbCollect.data()?.stats ?: return ""
    val shares = postureShares(VbPosture.NAMES.map { s.counterTotal("posture.taps.$it") })
    val sw = s.counterTotal("posture.switches")
    val cal = (0..2).joinToString("/") { s.calibrationCount(it).toString() }
    val now = VbPosture.posterior()
    return "Detected: $shares; $sw changes. Now: " + String.format(java.util.Locale.ROOT, "two %.2f, right %.2f, left %.2f", now[0], now[1], now[2]) +
        ". Calibration taps kept (two/right/left): $cal." + (if (VbPosture.live) " Each posture's own centers decide." else " Shadow only.")
}
