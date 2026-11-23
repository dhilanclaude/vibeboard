// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import helium314.keyboard.latin.R
import helium314.keyboard.settings.dialogs.ThreeButtonAlertDialog
import helium314.keyboard.settings.preferences.Preference
import java.util.Locale

/**
 * "Learned corrections" on the Text correction screen: the number of pairs; a tap opens the list (typed -> corrected, its state and counts) with
 * "Forget" for each pair and "Forget all". The pairs are shown only here, on the device.
 */
@Composable
fun LearnedCorrectionsList(title: String) {
    val ctx = LocalContext.current
    remember { CorrStore.init(ctx) } // read in the background if the keyboard has not done it yet
    var show by remember { mutableStateOf(false) }
    var version by remember { mutableIntStateOf(0) }
    val count = remember(version, show) { LearnedCorrections.pairCount() }
    val auto = remember(version, show) { LearnedCorrections.automaticCount() }
    Preference(
        name = title,
        description = stringResource(R.string.vb_learned_corrections_list_summary, count, auto),
        onClick = { show = true },
    )
    if (!show) return
    val pairs = remember(version) { LearnedCorrections.pairs() }
    ThreeButtonAlertDialog(
        onDismissRequest = { show = false },
        onConfirmed = { show = false },
        title = { Text(title) },
        scrollContent = true,
        cancelButtonText = stringResource(android.R.string.ok),
        confirmButtonText = null,
        neutralButtonText = if (pairs.isEmpty()) null else stringResource(R.string.vb_learned_corrections_forget_all),
        onNeutral = { LearnedCorrections.forgetAll(); version++ },
        content = {
            Column {
                if (pairs.isEmpty()) Text(stringResource(R.string.vb_learned_corrections_none))
                for (p in pairs) {
                    val state = when (LearnedCorrections.statusOf(p)) {
                        3 -> R.string.vb_learned_corrections_auto
                        2 -> R.string.vb_learned_corrections_auto_start
                        1 -> R.string.vb_learned_corrections_offered
                        else -> R.string.vb_learned_corrections_inactive
                    }
                    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("${p.typed} → ${p.word}", style = MaterialTheme.typography.bodyLarge)
                            Text(stringResource(state) + " · " + stringResource(R.string.vb_learned_corrections_counts,
                                fmt(p.correctedTotal), fmt(p.leftTotal)), style = MaterialTheme.typography.bodySmall)
                        }
                        TextButton(onClick = { LearnedCorrections.forget(p); version++ }) { Text(stringResource(R.string.vb_learned_corrections_forget)) }
                    }
                }
            }
        },
    )
}

private fun fmt(v: Double) = if (v >= 10) String.format(Locale.ROOT, "%.0f", v) else String.format(Locale.ROOT, "%.1f", v)
