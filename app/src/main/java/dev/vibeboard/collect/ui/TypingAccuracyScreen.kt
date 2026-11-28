// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect.ui

import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Checkbox
import androidx.compose.ui.Alignment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.State
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.runtime.remember
import androidx.core.content.edit
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import helium314.keyboard.latin.utils.prefs
import dev.vibeboard.collect.CollectPrefs
import dev.vibeboard.collect.KeyKind
import dev.vibeboard.collect.SecureStore
import dev.vibeboard.collect.VbCollect
import helium314.keyboard.latin.R
import helium314.keyboard.settings.SearchSettingsScreen
import helium314.keyboard.settings.Setting
import helium314.keyboard.settings.preferences.ListPreference
import helium314.keyboard.settings.preferences.Preference
import helium314.keyboard.settings.preferences.PreferenceCategory
import helium314.keyboard.settings.preferences.SwitchPreference
import kotlinx.coroutines.delay
import dev.vibeboard.engine.KeyPriors
import dev.vibeboard.settings.KeyTargetsRow
import helium314.keyboard.settings.dialogs.ListPickerDialog
import androidx.compose.material3.Switch
import androidx.compose.runtime.collectAsState
import helium314.keyboard.latin.utils.getActivity
import helium314.keyboard.settings.SettingsActivity

/**
 * "Typing accuracy": how Vibeboard reads where the thumbs land: the key targets (off, Protected or Free) and what goes with them, the key
 * regions and space bar edge learned from the user's taps, and the key centers per posture.
 */
@Composable
fun TypingAccuracyScreen(onClickBack: () -> Unit) {
    val ctx = LocalContext.current
    remember { VbCollect.init(ctx) } // the settings can be opened before the keyboard has ever been shown
    var showCalibration by remember { mutableStateOf(false) }      // the posture calibration (docs/engine-decoder.md, "Posture")
    var confirmCalibrationDelete by remember { mutableStateOf(false) }
    val postureLine by pollWhileShown(postureSummary(), 2000L) { postureSummary() }
    SearchSettingsScreen(onClickBack = onClickBack, title = stringResource(R.string.vb_typing_accuracy_title), settings = emptyList()) {
        Scaffold(contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)) { innerPadding ->
            Column(Modifier.verticalScroll(rememberScrollState()).then(Modifier.padding(innerPadding))) {
                Text(stringResource(R.string.vb_typing_accuracy_intro), Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
                PreferenceCategory(stringResource(R.string.vb_cat_key_targets))
                // "Key targets": a master switch and a "Protected" switch that is grayed while the master is off; one stored mode (off / protected / free), see KeyTargetsRow
                val prefs = ctx.prefs()
                @Suppress("UNUSED_VARIABLE") val changes = (ctx.getActivity() as? SettingsActivity)?.prefChanged?.collectAsState()?.value // composed again when a preference changed
                val keyOn = KeyTargetsRow.master(prefs)
                val keyChoice = KeyTargetsRow.choice(prefs)
                Preference(name = stringResource(R.string.vb_key_targets_title), description = stringResource(R.string.vb_key_targets_master_summary),
                    onClick = { KeyTargetsRow.setMaster(prefs, !keyOn); VbCollect.refreshConfig(ctx) }) {
                    Switch(checked = keyOn, onCheckedChange = { KeyTargetsRow.setMaster(prefs, it); VbCollect.refreshConfig(ctx) })
                }
                var pickRule by remember { mutableStateOf(false) }
                val ruleNames = KeyTargetsRow.choices().map { c -> stringResource(when (c) { "protected" -> R.string.vb_key_targets_protected; "free" -> R.string.vb_key_targets_free; "balanced" -> R.string.vb_key_targets_balanced; else -> R.string.vb_key_targets_other }, c) to c }
                Preference(name = stringResource(R.string.vb_key_targets_rule_row), description = ruleNames.firstOrNull { it.second == keyChoice }?.first, enabled = keyOn,
                    onClick = { pickRule = true })
                if (pickRule)
                    ListPickerDialog(
                        onDismissRequest = { pickRule = false }, items = ruleNames, selectedItem = ruleNames.firstOrNull { it.second == keyChoice },
                        onItemSelected = { KeyTargetsRow.setChoice(prefs, it.second); VbCollect.refreshConfig(ctx) },
                        title = { Text(stringResource(R.string.vb_key_targets_rule_row)) }, getItemName = { it.first }, description = stringResource(R.string.vb_key_targets_rule_summary),
                    )
                Text(stringResource(R.string.vb_key_targets_summary), Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.bodyMedium)
                // "Move key labels": one row for the active mode (Protected or Free); each mode keeps its own stored switch (vb_key_labels_protected / vb_key_labels_free)
                if (keyOn && keyChoice == "protected")
                    SwitchPreference(stringResource(R.string.vb_key_labels_title), key = KeyPriors.LABELS_PROTECTED_PREF,
                        default = KeyPriors.LABELS_PROTECTED_DEFAULT, description = stringResource(R.string.vb_key_labels_protected_summary))
                else if (keyOn)
                    SwitchPreference(stringResource(R.string.vb_key_labels_title), key = KeyPriors.LABELS_FREE_PREF,
                        default = KeyPriors.LABELS_FREE_DEFAULT, description = stringResource(R.string.vb_key_labels_free_summary))
                SwitchPreference(stringResource(R.string.vb_hints_follow_title), key = dev.vibeboard.engine.KeyLabels.HINTS_FOLLOW_PREF, default = dev.vibeboard.engine.KeyLabels.HINTS_FOLLOW_DEFAULT,
                    description = stringResource(R.string.vb_hints_follow_summary))
                SwitchPreference(stringResource(R.string.vb_key_priors_model_title), key = dev.vibeboard.engine.ModelKeyPriors.PREF, default = dev.vibeboard.engine.ModelKeyPriors.DEFAULT,
                    description = stringResource(R.string.vb_key_priors_model_summary))
                PreferenceCategory(stringResource(R.string.vb_cat_touch_learning))
                SwitchPreference(stringResource(R.string.vb_hit_title), key = dev.vibeboard.engine.HitEngine.PREF, default = dev.vibeboard.engine.HitEngine.DEFAULT,
                    description = stringResource(R.string.vb_hit_summary))
                val spaceEdgeSetting = remember { Setting(ctx, dev.vibeboard.engine.HitEngine.SPACE_PREF, R.string.vb_hit_space_title) { } }
                ListPreference(spaceEdgeSetting,
                    listOf(stringResource(R.string.vb_hit_space_off) to "off", stringResource(R.string.vb_hit_space_cautious) to "cautious", stringResource(R.string.vb_hit_space_bold) to "bold"),
                    dev.vibeboard.engine.HitEngine.SPACE_DEFAULT, description = stringResource(R.string.vb_hit_space_summary)) { VbCollect.refreshConfig(ctx) }
                SwitchPreference(stringResource(R.string.vb_offsets_in_url_title), key = dev.vibeboard.engine.KeyPriors.URL_PREF, default = dev.vibeboard.engine.KeyPriors.URL_DEFAULT,
                    description = stringResource(R.string.vb_offsets_in_url_summary))
                PreferenceCategory(stringResource(R.string.vb_posture_header))
                SwitchPreference(stringResource(R.string.vb_posture_touch_title), key = dev.vibeboard.collect.VbPosture.PREF, default = dev.vibeboard.collect.VbPosture.DEFAULT,
                    description = stringResource(R.string.vb_posture_touch_summary)) { on -> dev.vibeboard.collect.VbPosture.live = on }
                Text(postureLine, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.bodyMedium)
                Preference(name = stringResource(R.string.vb_posture_calibrate), description = stringResource(R.string.vb_posture_calibrate_summary),
                    onClick = { showCalibration = true })
                Preference(name = stringResource(R.string.vb_posture_calibration_delete), description = stringResource(R.string.vb_posture_calibration_delete_summary),
                    onClick = { confirmCalibrationDelete = true })
            }
        }
    }
    if (showCalibration) PostureCalibrationDialog(onClose = { showCalibration = false })
    if (confirmCalibrationDelete)
        AlertDialog(
            onDismissRequest = { confirmCalibrationDelete = false },
            text = { Text(stringResource(R.string.vb_posture_calibration_delete_confirm)) },
            confirmButton = { TextButton(onClick = { confirmCalibrationDelete = false; VbCollect.data()?.stats?.clearCalibration(); VbCollect.saveSoon() }) { Text(stringResource(R.string.vb_personal_delete)) } },
            dismissButton = { TextButton(onClick = { confirmCalibrationDelete = false }) { Text(stringResource(android.R.string.cancel)) } },
        )
}
