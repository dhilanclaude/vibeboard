// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.settings.preferences

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.vibeboard.personal.ClipRetention
import helium314.keyboard.latin.R
import helium314.keyboard.latin.utils.Log
import helium314.keyboard.latin.utils.getActivity
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.settings.DropDownField
import helium314.keyboard.settings.SettingsActivity
import helium314.keyboard.settings.dialogs.ThreeButtonAlertDialog

/** vibeboard: the short name of a retention unit (min, hr, d, wk, and the no-limit sign) */
@Composable
fun clipRetentionUnitName(unit: String): String = stringResource(when (unit) {
    ClipRetention.MINUTES -> R.string.vb_clip_retention_unit_minutes
    ClipRetention.HOURS -> R.string.vb_clip_retention_unit_hours
    ClipRetention.DAYS -> R.string.vb_clip_retention_unit_days
    ClipRetention.WEEKS -> R.string.vb_clip_retention_unit_weeks
    else -> R.string.vb_clip_retention_unit_forever
})

/** vibeboard: the row's description: "10 min", "2 hr", ..., or "No limit" */
@Composable
fun clipRetentionDescription(r: ClipRetention.Retention): String =
    if (r.forever) stringResource(R.string.settings_no_limit) else "${r.amount} ${clipRetentionUnitName(r.unit)}"

/**
 * vibeboard: "History retention time" as a number and a unit ([ClipRetention]). A tap opens a dialog with a number box and, right of it, a drop-down of
 * min, hr, d, wk and no limit; with no limit the number is grayed out (and kept for when a unit is picked again). Nothing is applied before OK, so that a
 * number half typed ("1" on the way to "10") never removes clips; [onConfirmed] runs after the new time is stored.
 */
@Composable
fun ClipRetentionPreference(name: String, onConfirmed: () -> Unit) {
    val ctx = LocalContext.current
    val prefs = ctx.prefs()
    val b = (ctx.getActivity() as? SettingsActivity)?.prefChanged?.collectAsState()
    if ((b?.value ?: 0) < 0)
        Log.v("irrelevant", "stupid way to trigger recomposition on preference change")
    val current = ClipRetention.read(prefs)
    var showDialog by rememberSaveable { mutableStateOf(false) }
    Preference(name = name, onClick = { showDialog = true }, description = clipRetentionDescription(current))
    if (!showDialog) return

    val amount = rememberTextFieldState(current.amount.toString())
    var unit by rememberSaveable { mutableStateOf(current.unit) }
    fun typed(): Int? = amount.text.toString().trim().toIntOrNull()
    ThreeButtonAlertDialog(
        onDismissRequest = { showDialog = false },
        onConfirmed = {
            ClipRetention.write(prefs, typed() ?: current.amount, unit)
            onConfirmed()
        },
        checkOk = { ClipRetention.valid(typed(), unit) },
        neutralButtonText = stringResource(R.string.button_default),
        onNeutral = { showDialog = false; ClipRetention.reset(prefs); onConfirmed() },
        title = { Text(name) },
        content = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    state = amount,
                    modifier = Modifier.weight(1f).testTag("vb_clip_retention_amount"),
                    enabled = unit != ClipRetention.FOREVER,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    lineLimits = TextFieldLineLimits.SingleLine,
                    isError = unit != ClipRetention.FOREVER && !ClipRetention.valid(typed(), unit),
                )
                Box(Modifier.width(110.dp).testTag("vb_clip_retention_unit")) {
                    DropDownField(
                        items = ClipRetention.UNITS,
                        selectedItem = unit,
                        onSelected = { unit = it },
                    ) { Text(clipRetentionUnitName(it)) }
                }
            }
        },
    )
}
