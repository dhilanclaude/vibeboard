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

/** "Vibeboard data" settings: what is collected (switches), what is stored (counts), export and erase. */
@Composable
fun VibeboardDataScreen(onClickBack: () -> Unit) {
    val ctx = LocalContext.current
    var confirmErase by remember { mutableStateOf(false) }
    var confirmTracePrivate by remember { mutableStateOf(false) }
    var gammaTick by remember { mutableStateOf(0) }             // vibeboard: bumped when the custom context weight changes, so that its rows are read again
    var editingGamma by remember { mutableStateOf(false) }
    remember { VbCollect.init(ctx) } // the settings can be opened before the keyboard has ever been shown
    remember { dev.vibeboard.typing.CapsStore.init(ctx) } // vibeboard: the learned capitals are read in the background
    val swipeFit by pollWhileShown(dev.vibeboard.swipe.SwipeTyping.personalSwipes, 2000L) { dev.vibeboard.swipe.SwipeTyping.personalSwipes }
    val capsCount by pollWhileShown(dev.vibeboard.typing.LearnedCapitals.learnedCount(), 2000L) { dev.vibeboard.typing.LearnedCapitals.learnedCount() }
    remember { dev.vibeboard.personal.VbPersonal.init(ctx) } // vibeboard: the personal store is read in the background
    var confirmPersonalForget by remember { mutableStateOf(false) }
    var showSlips by remember { mutableStateOf(false) }             // vibeboard: the one-time clean-up of learned words that look like slips (docs/engine-decoder.md, "Learning with doubt")
    var confirmCaps by remember { mutableStateOf(false) }          // vibeboard: every irreversible delete asks first
    var confirmRecentHours by remember { mutableStateOf(0) }       // 0: none asked, 1 or 24: the hours to forget
    var askPersonalDelete by remember { mutableStateOf(false) }
    remember { dev.vibeboard.collect.VbLearner.init(ctx) } // vibeboard: the learned decision weights are read in the background
    var confirmLearnerReset by remember { mutableStateOf(false) }
    var showCalibration by remember { mutableStateOf(false) }      // vibeboard: the posture calibration (docs/engine-decoder.md, "Posture")
    var confirmCalibrationDelete by remember { mutableStateOf(false) }
    val postureLine by pollWhileShown(postureSummary(), 2000L) { postureSummary() }
    val learner by pollWhileShown(dev.vibeboard.collect.VbLearner.summary(), 2000L) { dev.vibeboard.collect.VbLearner.summary() }
    // the mode and the switch as stored (this screen may run before the keyboard has read them in this process)
    fun gammaText(): String {
        val p = ctx.prefs()
        dev.vibeboard.collect.VbLearner.learnGamma = p.getBoolean(dev.vibeboard.collect.VbLearner.PREF_LEARN_GAMMA, dev.vibeboard.collect.VbLearner.DEFAULT_LEARN_GAMMA)
        return learnedGammaText(dev.vibeboard.engine.KeyPriors.modeFrom(p))
    }
    val learnedGamma by pollWhileShown(gammaText(), 2000L) { gammaText() }
    val personalCounts by pollWhileShown(dev.vibeboard.personal.VbPersonal.counts(), 2000L) { dev.vibeboard.personal.VbPersonal.counts() }
    val status by pollWhileShown(VbCollect.status(), 2000L) { VbCollect.status() }
    val battery by pollWhileShown(emptyList<String>(), 5000L) { VbCollect.batteryLines() }
    val traceLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val ok = try { ctx.contentResolver.openOutputStream(uri)?.use { it.write(dev.vibeboard.typing.EditorTrace.export().toByteArray()) } != null } catch (_: Throwable) { false }
        Toast.makeText(ctx, if (ok) R.string.vb_data_exported else R.string.vb_data_export_failed, Toast.LENGTH_LONG).show()
    }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/gzip")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        Thread {
            val ok = try {
                dev.vibeboard.collect.SaveHub.flushAll("export") // the user asked for the data: every store that changed is written now (not counted; the one writer, SaveHub)
                val out = ctx.contentResolver.openOutputStream(uri)
                out != null && VbCollect.export(out, mapOf("app_version" to appVersion(ctx), "device" to "${Build.MANUFACTURER} ${Build.MODEL}", "android_sdk" to Build.VERSION.SDK_INT.toString()))
            } catch (_: Throwable) { false }
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                Toast.makeText(ctx, if (ok) R.string.vb_data_exported else R.string.vb_data_export_failed, Toast.LENGTH_LONG).show()
            }
        }.start()
    }
    SearchSettingsScreen(onClickBack = onClickBack, title = stringResource(R.string.vb_data_title), settings = emptyList()) {
        Scaffold(contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)) { innerPadding ->
            Column(Modifier.verticalScroll(rememberScrollState()).then(Modifier.padding(innerPadding))) {
                Text(
                    stringResource(R.string.vb_data_intro),
                    Modifier.padding(16.dp),
                    style = MaterialTheme.typography.bodyMedium,
                )
                SwitchPreference(stringResource(R.string.vb_hit_title), key = dev.vibeboard.engine.HitEngine.PREF, default = dev.vibeboard.engine.HitEngine.DEFAULT,
                    description = stringResource(R.string.vb_hit_summary))
                val spaceEdgeSetting = remember { Setting(ctx, dev.vibeboard.engine.HitEngine.SPACE_PREF, R.string.vb_hit_space_title) { } }
                ListPreference(spaceEdgeSetting,
                    listOf(stringResource(R.string.vb_hit_space_off) to "off", stringResource(R.string.vb_hit_space_cautious) to "cautious", stringResource(R.string.vb_hit_space_bold) to "bold"),
                    dev.vibeboard.engine.HitEngine.SPACE_DEFAULT, description = stringResource(R.string.vb_hit_space_summary)) { VbCollect.refreshConfig(ctx) }
                // "Key targets": off / protected / free (the old on/off switch is migrated by modeFrom, which also gives the value shown)
                val keyTargetsSetting = remember { Setting(ctx, dev.vibeboard.engine.KeyPriors.MODE_PREF, R.string.vb_key_targets_title) { } }
                val keyTargetsNow = remember { dev.vibeboard.engine.KeyPriors.modeFrom(ctx.prefs()).pref }
                ListPreference(keyTargetsSetting,
                    listOf(stringResource(R.string.vb_key_targets_off) to "off", stringResource(R.string.vb_key_targets_protected) to "protected", stringResource(R.string.vb_key_targets_balanced) to "balanced", stringResource(R.string.vb_key_targets_free) to "free"),
                    keyTargetsNow, description = stringResource(R.string.vb_key_targets_summary)) { VbCollect.refreshConfig(ctx) }
                SwitchPreference(stringResource(R.string.vb_show_key_shapes_title), key = dev.vibeboard.engine.KeyViz.PREF_SHAPES, default = dev.vibeboard.engine.KeyViz.DEFAULT_SHAPES,
                    description = stringResource(R.string.vb_show_key_shapes_summary))
                // vibeboard: the glide between key shapes (next to the key targets setting)
                SwitchPreference(stringResource(R.string.vb_shape_glide_title), key = dev.vibeboard.engine.KeyViz.PREF_MOTION, default = dev.vibeboard.engine.KeyViz.DEFAULT_MOTION,
                    description = stringResource(R.string.vb_shape_glide_summary))
                SwitchPreference(stringResource(R.string.vb_key_labels_protected_title), key = dev.vibeboard.engine.KeyPriors.LABELS_PROTECTED_PREF,
                    default = dev.vibeboard.engine.KeyPriors.LABELS_PROTECTED_DEFAULT, description = stringResource(R.string.vb_key_labels_protected_summary))
                SwitchPreference(stringResource(R.string.vb_key_labels_free_title), key = dev.vibeboard.engine.KeyPriors.LABELS_FREE_PREF,
                    default = dev.vibeboard.engine.KeyPriors.LABELS_FREE_DEFAULT, description = stringResource(R.string.vb_key_labels_free_summary))
                SwitchPreference(stringResource(R.string.vb_hints_follow_title), key = dev.vibeboard.engine.KeyLabels.HINTS_FOLLOW_PREF, default = dev.vibeboard.engine.KeyLabels.HINTS_FOLLOW_DEFAULT,
                    description = stringResource(R.string.vb_hints_follow_summary))
                // vibeboard: the button that pauses the key targets' context (the button is only shown with key targets on)
                SwitchPreference(stringResource(R.string.vb_key_targets_pause_title), key = dev.vibeboard.engine.KeyPriors.PAUSE_KEY_PREF, default = dev.vibeboard.engine.KeyPriors.PAUSE_KEY_DEFAULT,
                    description = stringResource(R.string.vb_key_targets_pause_summary))
                SwitchPreference(stringResource(R.string.vb_key_priors_model_title), key = dev.vibeboard.engine.ModelKeyPriors.PREF, default = dev.vibeboard.engine.ModelKeyPriors.DEFAULT,
                    description = stringResource(R.string.vb_key_priors_model_summary))
                SwitchPreference(stringResource(R.string.vb_show_key_targets_title), key = dev.vibeboard.engine.KeyViz.PREF, default = dev.vibeboard.engine.KeyViz.DEFAULT,
                    description = stringResource(R.string.vb_show_key_targets_summary))
                SwitchPreference(stringResource(R.string.vb_show_key_targets_model_title), key = dev.vibeboard.engine.KeyViz.PREF_MODEL, default = dev.vibeboard.engine.KeyViz.DEFAULT_MODEL,
                    description = stringResource(R.string.vb_show_key_targets_model_summary))
                SwitchPreference(stringResource(R.string.vb_collect_touch_title), key = CollectPrefs.TOUCH, default = CollectPrefs.DEF_TOUCH,
                    description = stringResource(R.string.vb_collect_touch_summary))
                SwitchPreference(stringResource(R.string.vb_collect_tuning_title), key = CollectPrefs.TUNING, default = CollectPrefs.DEF_TUNING,
                    description = stringResource(R.string.vb_collect_tuning_summary))
                SwitchPreference(stringResource(R.string.vb_collect_timing_title), key = CollectPrefs.TIMING, default = CollectPrefs.DEF_TIMING,
                    description = stringResource(R.string.vb_collect_timing_summary))
                SwitchPreference(stringResource(R.string.vb_collect_tap_sample_title), key = CollectPrefs.TAP_SAMPLE, default = CollectPrefs.DEF_TAP_SAMPLE,
                    description = stringResource(R.string.vb_collect_tap_sample_summary))
                SwitchPreference(stringResource(R.string.vb_decoder_shadow_title), key = dev.vibeboard.shadow.DecoderShadow.PREF, default = dev.vibeboard.shadow.DecoderShadow.DEFAULT,
                    description = stringResource(R.string.vb_decoder_shadow_summary))
                SwitchPreference(stringResource(R.string.vb_collect_warnings_title), key = CollectPrefs.WARNINGS, default = CollectPrefs.DEF_WARNINGS,
                    description = stringResource(R.string.vb_collect_warnings_summary))
                SwitchPreference(stringResource(R.string.vb_debug_overlay_title), key = CollectPrefs.DEBUG_OVERLAY, default = CollectPrefs.DEF_DEBUG_OVERLAY,
                    description = stringResource(R.string.vb_debug_overlay_summary))
                SwitchPreference(stringResource(R.string.vb_debug_editor_trace_title), key = dev.vibeboard.typing.VbTypingSettings.PREF_DEBUG_EDITOR_TRACE, default = false,
                    description = stringResource(R.string.vb_debug_editor_trace_summary))
                SwitchPreference(stringResource(R.string.vb_debug_trace_private_title), key = dev.vibeboard.typing.VbTypingSettings.PREF_DEBUG_TRACE_PRIVATE, default = false,
                    description = stringResource(R.string.vb_debug_trace_private_summary),
                    allowCheckedChange = { on -> if (on) { confirmTracePrivate = true; false } else true }) // turning it on asks first
                Preference(name = stringResource(R.string.vb_debug_editor_trace_copy), description = stringResource(R.string.vb_debug_editor_trace_copy_summary), onClick = {
                    val cm = ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("editor trace", dev.vibeboard.typing.EditorTrace.export()))
                    Toast.makeText(ctx, R.string.vb_data_exported, Toast.LENGTH_SHORT).show()
                })
                Preference(name = stringResource(R.string.vb_debug_editor_trace_file), description = null, onClick = { traceLauncher.launch("vibeboard-editor-trace.txt") })
                Preference(name = stringResource(R.string.vb_debug_editor_trace_clear), description = stringResource(R.string.vb_debug_editor_trace_clear_summary), onClick = { dev.vibeboard.typing.EditorTrace.clear() })
                // vibeboard: the debug correction log (stores text: default off, its own file, never exported with the data or backed up)
                SwitchPreference(stringResource(R.string.vb_corrlog_title), key = dev.vibeboard.collect.CorrLog.PREF, default = dev.vibeboard.collect.CorrLog.DEFAULT,
                    description = stringResource(R.string.vb_corrlog_summary)) { VbCollect.refreshConfig(ctx) }
                Preference(name = stringResource(R.string.vb_corrlog_view), description = stringResource(R.string.vb_corrlog_view_summary),
                    onClick = { helium314.keyboard.settings.SettingsDestination.navigateTo(helium314.keyboard.settings.SettingsDestination.CorrectionLog) })

                PreferenceCategory(stringResource(R.string.vb_data_stored_header))
                val s = status
                if (s != null) {
                    Text(
                        stringResource(R.string.vb_data_counts, s.taps, s.labelledTaps, s.words, s.tuningEvents, s.timingEvents, s.sample, s.profiles),
                        Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        when (s.state) {
                            SecureStore.State.NOT_LOADED -> stringResource(R.string.vb_data_state_not_loaded)
                            SecureStore.State.READY -> stringResource(R.string.vb_data_state_ready, (s.fileBytes + 512) / 1024)
                            SecureStore.State.LOCKED -> stringResource(R.string.vb_data_state_locked)
                            SecureStore.State.UNREADABLE -> stringResource(R.string.vb_data_state_unreadable)
                        } + if (s.keyLostFile) "\n" + stringResource(R.string.vb_data_key_lost) else "",
                        Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    // the save status: never a silent failure
                    val err = s.saveError
                    Text(
                        when {
                            err != null -> stringResource(R.string.vb_data_save_failed, err)
                            s.lastSavedMs > 0 -> stringResource(R.string.vb_data_saved_at, java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).format(java.util.Date(s.lastSavedMs)))
                            s.state == SecureStore.State.READY -> stringResource(R.string.vb_data_save_pending)
                            else -> ""
                        } + if (s.keyKind == KeyKind.OPEN) "\n" + stringResource(R.string.vb_data_key_open) else "",
                        Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                Preference(
                    name = stringResource(R.string.vb_data_export),
                    description = stringResource(R.string.vb_data_export_summary),
                    onClick = { exportLauncher.launch("vibeboard-data.json.gz") },
                )
                Preference(
                    name = stringResource(R.string.vb_data_erase),
                    description = stringResource(R.string.vb_data_erase_summary),
                    onClick = { confirmErase = true },
                )
                BackupControls() // vibeboard: backup copy switch and passphrase file
                // vibeboard: swipe typing: the number of kept swipes behind the personal fit
                Text(
                    stringResource(R.string.vb_data_swipe_fit, swipeFit),
                    Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.bodyMedium,
                )
                // vibeboard: learned capitals: only the number is shown, never the words
                Text(
                    stringResource(R.string.vb_data_caps_count, capsCount),
                    Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Preference(
                    name = stringResource(R.string.vb_data_caps_forget),
                    description = stringResource(R.string.vb_data_caps_forget_summary),
                    onClick = { confirmCaps = true },
                )
                // vibeboard: the personal language store: the switch, counts only (never a word), the forget buttons
                PreferenceCategory(stringResource(R.string.vb_personal_header))
                SwitchPreference(stringResource(R.string.vb_personal_store), key = dev.vibeboard.personal.PersonalPrefs.PREF, default = dev.vibeboard.personal.PersonalPrefs.DEFAULT,
                    description = stringResource(R.string.vb_personal_store_summary)) { on ->
                    dev.vibeboard.personal.VbPersonal.prefChanged(on)
                    if (!on && dev.vibeboard.personal.VbPersonal.hasData()) askPersonalDelete = true
                }
                Text(
                    stringResource(R.string.vb_personal_counts, personalCounts.words, personalCounts.pairs, personalCounts.triples, personalCounts.starts),
                    Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Preference(name = stringResource(R.string.vb_personal_forget_hour), description = stringResource(R.string.vb_personal_forget_hour_summary),
                    onClick = { confirmRecentHours = 1 })
                Preference(name = stringResource(R.string.vb_personal_forget_day), description = stringResource(R.string.vb_personal_forget_day_summary),
                    onClick = { confirmRecentHours = 24 })
                Preference(name = stringResource(R.string.vb_personal_forget_all), description = stringResource(R.string.vb_personal_forget_all_summary),
                    onClick = { confirmPersonalForget = true })
                // vibeboard: the learned decision weights: the switch (off: they are learned in shadow only), the values next to the defaults, the reset
                PreferenceCategory(stringResource(R.string.vb_learner_header))
                SwitchPreference(stringResource(R.string.vb_learned_weights), key = dev.vibeboard.collect.VbLearner.PREF, default = dev.vibeboard.collect.VbLearner.DEFAULT,
                    description = stringResource(R.string.vb_learned_weights_summary)) { on -> dev.vibeboard.collect.VbLearner.live = on }
                Text(
                    learnerLine(learner),
                    Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Preference(name = stringResource(R.string.vb_learner_reset), description = stringResource(R.string.vb_learner_reset_summary),
                    onClick = { confirmLearnerReset = true })
                // vibeboard: the key shapes (display only; at the end of the screen so that the rows above keep their places)
                PreferenceCategory(stringResource(R.string.vb_shapes_header))
                SwitchPreference(stringResource(R.string.vb_show_key_targets_exact_title), key = dev.vibeboard.engine.KeyViz.PREF_EXACT, default = dev.vibeboard.engine.KeyViz.DEFAULT_EXACT,
                    description = stringResource(R.string.vb_show_key_targets_exact_summary))
                SwitchPreference(stringResource(R.string.vb_offsets_in_url_title), key = dev.vibeboard.engine.KeyPriors.URL_PREF, default = dev.vibeboard.engine.KeyPriors.URL_DEFAULT,
                    description = stringResource(R.string.vb_offsets_in_url_summary))
                // vibeboard: how the phone is held (posture); at the end of the screen so that the rows above keep their places
                PreferenceCategory(stringResource(R.string.vb_posture_header))
                SwitchPreference(stringResource(R.string.vb_posture_touch_title), key = dev.vibeboard.collect.VbPosture.PREF, default = dev.vibeboard.collect.VbPosture.DEFAULT,
                    description = stringResource(R.string.vb_posture_touch_summary)) { on -> dev.vibeboard.collect.VbPosture.live = on }
                Text(postureLine, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.bodyMedium)
                Preference(name = stringResource(R.string.vb_posture_calibrate), description = stringResource(R.string.vb_posture_calibrate_summary),
                    onClick = { showCalibration = true })
                Preference(name = stringResource(R.string.vb_posture_calibration_delete), description = stringResource(R.string.vb_posture_calibration_delete_summary),
                    onClick = { confirmCalibrationDelete = true })
                SwitchPreference(stringResource(R.string.vb_show_posture_title), key = dev.vibeboard.engine.PostureBadge.PREF, default = dev.vibeboard.engine.PostureBadge.DEFAULT,
                    description = stringResource(R.string.vb_show_posture_summary))
                // vibeboard: the decision inspector (debug; at the end of the screen so that the rows above keep their places)
                PreferenceCategory(stringResource(R.string.vb_decision_inspector_header))
                SwitchPreference(stringResource(R.string.vb_decision_inspector_title), key = dev.vibeboard.inspect.DecisionInspector.PREF, default = dev.vibeboard.inspect.DecisionInspector.DEFAULT,
                    description = stringResource(R.string.vb_decision_inspector_summary)) { on -> dev.vibeboard.inspect.DecisionInspector.apply(on) }
                // vibeboard: the one-time clean-up (at the end of the screen so that the rows above keep their places): the list is shown on the phone only
                PreferenceCategory(stringResource(R.string.vb_slips_header))
                Preference(name = stringResource(R.string.vb_slips_title), description = stringResource(R.string.vb_slips_summary), onClick = { showSlips = true })
                // vibeboard: "Only what typing needs" and the battery line (at the end of the screen so that the rows above keep their places)
                PreferenceCategory(stringResource(R.string.vb_quiet_header))
                SwitchPreference(stringResource(R.string.vb_quiet_title), key = dev.vibeboard.collect.Quiet.PREF, default = dev.vibeboard.collect.Quiet.DEFAULT,
                    description = stringResource(R.string.vb_quiet_summary)) { _ -> VbCollect.refreshConfig(ctx) }
                Preference(name = stringResource(R.string.vb_quiet_details_title), description = stringResource(R.string.vb_quiet_details_summary), onClick = {})
                Preference(name = stringResource(R.string.vb_battery_title),
                    description = if (battery.isEmpty()) stringResource(R.string.vb_battery_none) else battery.joinToString("\n") + "\n" + stringResource(R.string.vb_battery_note), onClick = {})
                // vibeboard: the key targets' own context weight (gamma; at the end of the screen so that the rows above keep their places)
                val gTick = gammaTick
                PreferenceCategory(stringResource(R.string.vb_gamma_header))
                androidx.compose.runtime.key(gTick) {
                    SwitchPreference(stringResource(R.string.vb_gamma_title), key = dev.vibeboard.engine.ContextWeight.PREF, default = false,
                        description = stringResource(R.string.vb_gamma_summary)) { on ->
                        // switching on with no number stored: the number is the value in effect now
                        val p = ctx.prefs()
                        if (on && dev.vibeboard.engine.ContextWeight.stored(p) == null) p.edit { putString(dev.vibeboard.engine.ContextWeight.PREF_VALUE, dev.vibeboard.engine.ContextWeight.format(dev.vibeboard.engine.KeyPriors.gammaInEffect())) }
                        dev.vibeboard.engine.ContextWeight.load(p); gammaTick++
                    }
                }
                Preference(name = stringResource(R.string.vb_gamma_value),
                    description = stringResource(R.string.vb_gamma_value_summary, dev.vibeboard.engine.ContextWeight.format(dev.vibeboard.engine.ContextWeight.shown(ctx.prefs())),
                        dev.vibeboard.engine.ContextWeight.format(dev.vibeboard.engine.KeyPriors.GAMMA)),
                    onClick = { editingGamma = true })
                Preference(name = stringResource(R.string.vb_gamma_reset), description = stringResource(R.string.vb_gamma_reset_summary), onClick = {
                    val p = ctx.prefs()
                    p.edit { remove(dev.vibeboard.engine.ContextWeight.PREF); remove(dev.vibeboard.engine.ContextWeight.PREF_VALUE) }
                    dev.vibeboard.engine.ContextWeight.load(p); gammaTick++
                })
                // vibeboard: the learned context weight (its own switch, off by default; docs/engine-decoder.md "Learning the context weight"), and what was learned per mode
                androidx.compose.runtime.key(gTick) {
                    SwitchPreference(stringResource(R.string.vb_learn_gamma_title), key = dev.vibeboard.collect.VbLearner.PREF_LEARN_GAMMA,
                        default = dev.vibeboard.collect.VbLearner.DEFAULT_LEARN_GAMMA, description = stringResource(R.string.vb_learn_gamma_summary)) { on ->
                        dev.vibeboard.collect.VbLearner.learnGamma = on; gammaTick++
                    }
                }
                Preference(name = stringResource(R.string.vb_learned_gamma_title), description = learnedGamma, onClick = { gammaTick++ })
            }
        }
    }
    if (confirmPersonalForget || askPersonalDelete)
        AlertDialog(
            onDismissRequest = { confirmPersonalForget = false; askPersonalDelete = false },
            text = { Text(stringResource(if (askPersonalDelete) R.string.vb_personal_off_ask else R.string.vb_personal_forget_all_confirm)) },
            confirmButton = { TextButton(onClick = { confirmPersonalForget = false; askPersonalDelete = false; dev.vibeboard.personal.VbPersonal.forgetAll() }) { Text(stringResource(R.string.vb_personal_delete)) } },
            dismissButton = { TextButton(onClick = { confirmPersonalForget = false; askPersonalDelete = false }) { Text(stringResource(if (askPersonalDelete) R.string.vb_personal_keep else android.R.string.cancel)) } },
        )
    if (confirmTracePrivate)
        AlertDialog(
            onDismissRequest = { confirmTracePrivate = false },
            text = { Text(stringResource(R.string.vb_debug_trace_private_confirm)) },
            confirmButton = { TextButton(onClick = {
                confirmTracePrivate = false
                ctx.prefs().edit { putBoolean(dev.vibeboard.typing.VbTypingSettings.PREF_DEBUG_TRACE_PRIVATE, true) }
            }) { Text(stringResource(android.R.string.ok)) } },
            dismissButton = { TextButton(onClick = { confirmTracePrivate = false }) { Text(stringResource(android.R.string.cancel)) } },
        )
    if (editingGamma) {
        helium314.keyboard.settings.dialogs.TextInputDialog(
            onDismissRequest = { editingGamma = false },
            onConfirmed = { text ->
                val v = dev.vibeboard.llm.MixWeights.parse(text)
                if (v != null && dev.vibeboard.engine.ContextWeight.inRange(v)) {
                    val p = ctx.prefs()
                    p.edit { putString(dev.vibeboard.engine.ContextWeight.PREF_VALUE, dev.vibeboard.engine.ContextWeight.format(v)) }
                    dev.vibeboard.engine.ContextWeight.load(p); gammaTick++
                }
                editingGamma = false
            },
            title = { Text(stringResource(R.string.vb_gamma_value)) },
            description = { Text(stringResource(R.string.vb_gamma_range, dev.vibeboard.engine.ContextWeight.format(dev.vibeboard.engine.ContextWeight.MIN), dev.vibeboard.engine.ContextWeight.format(dev.vibeboard.engine.ContextWeight.MAX))) },
            initialText = dev.vibeboard.engine.ContextWeight.format(dev.vibeboard.engine.ContextWeight.shown(ctx.prefs())),
            keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal,
            checkTextValid = { t -> dev.vibeboard.llm.MixWeights.parse(t)?.let { dev.vibeboard.engine.ContextWeight.inRange(it) } == true },
        )
    }
    if (showCalibration) PostureCalibrationDialog(onClose = { showCalibration = false })
    if (showSlips) SlipsDialog(onClose = { showSlips = false })
    if (confirmCalibrationDelete)
        AlertDialog(
            onDismissRequest = { confirmCalibrationDelete = false },
            text = { Text(stringResource(R.string.vb_posture_calibration_delete_confirm)) },
            confirmButton = { TextButton(onClick = { confirmCalibrationDelete = false; VbCollect.data()?.stats?.clearCalibration(); VbCollect.saveSoon() }) { Text(stringResource(R.string.vb_personal_delete)) } },
            dismissButton = { TextButton(onClick = { confirmCalibrationDelete = false }) { Text(stringResource(android.R.string.cancel)) } },
        )
    if (confirmLearnerReset)
        AlertDialog(
            onDismissRequest = { confirmLearnerReset = false },
            text = { Text(stringResource(R.string.vb_learner_reset_confirm)) },
            confirmButton = { TextButton(onClick = { confirmLearnerReset = false; dev.vibeboard.collect.VbLearner.reset() }) { Text(stringResource(R.string.vb_personal_delete)) } },
            dismissButton = { TextButton(onClick = { confirmLearnerReset = false }) { Text(stringResource(android.R.string.cancel)) } },
        )
    if (confirmCaps)
        AlertDialog(
            onDismissRequest = { confirmCaps = false },
            text = { Text(stringResource(R.string.vb_data_caps_forget_confirm, capsCount)) },
            confirmButton = { TextButton(onClick = { confirmCaps = false; dev.vibeboard.typing.LearnedCapitals.forget() }) { Text(stringResource(R.string.vb_personal_delete)) } },
            dismissButton = { TextButton(onClick = { confirmCaps = false }) { Text(stringResource(android.R.string.cancel)) } },
        )
    if (confirmRecentHours != 0)
        AlertDialog(
            onDismissRequest = { confirmRecentHours = 0 },
            text = { Text(stringResource(if (confirmRecentHours == 1) R.string.vb_personal_forget_hour_confirm else R.string.vb_personal_forget_day_confirm)) },
            confirmButton = { TextButton(onClick = {
                val hours = confirmRecentHours; confirmRecentHours = 0
                dev.vibeboard.personal.VbPersonal.forgetRecent(hours); Toast.makeText(ctx, R.string.vb_personal_forgotten, Toast.LENGTH_SHORT).show()
            }) { Text(stringResource(R.string.vb_personal_delete)) } },
            dismissButton = { TextButton(onClick = { confirmRecentHours = 0 }) { Text(stringResource(android.R.string.cancel)) } },
        )
    if (confirmErase)
        AlertDialog(
            onDismissRequest = { confirmErase = false },
            text = { Text(stringResource(R.string.vb_data_erase_confirm)) },
            confirmButton = { TextButton(onClick = { confirmErase = false; VbCollect.erase() }) { Text(stringResource(android.R.string.ok)) } },
            dismissButton = { TextButton(onClick = { confirmErase = false }) { Text(stringResource(android.R.string.cancel)) } },
        )
}

/**
 * The learned decision weights next to their defaults, numbers only: per weight the estimate (its range over the two label models and its standard error), the
 * default and whether it is in use, then the evidence behind them (docs/engine-decoder.md, "Learner review").
 */
internal fun learnerLine(s: dev.vibeboard.collect.VbLearner.Summary): String {
    fun f(v: Double) = String.format(java.util.Locale.ROOT, "%.2f", v)
    val d = s.defaults
    val sb = StringBuilder()
    if (s.evidence.isEmpty()) sb.append("Nothing learned yet for this model.")
    else for (e in s.evidence) {
        val label = when (e.name) { "ngram" -> "N-gram"; "user" -> "Your words"; else -> "Model" }
        val used = s.live && !s.custom && Math.abs(e.applied - e.default) > 0.0005
        if (sb.isNotEmpty()) sb.append('\n')
        sb.append(label).append(": learned ").append(f(e.estimate)).append(" (range ").append(f(e.low)).append(" to ").append(f(e.high)).append(", ±").append(f(e.se))
            .append("), default ").append(f(e.default)).append(", ").append(if (used) "in use: ${f(e.applied)}" else "not in use")
    }
    if (d != null) sb.append("\nMargins: not learned, kept at ").append(f(d.kWord)).append(' ').append(f(d.kUnknown)).append(' ').append(f(d.kShort)).append(" (a margin is a protection of typed words, not something the data can tell).")
    sb.append("\nEvidence: ").append(s.learnedEvents.toLong()).append(" words learned (decided by the default weights), ").append(s.skipped).append(" not learned, ")
        .append(s.signals.toLong()).append(" errors you noticed (restored, picked, corrected later); a weight moves only after at least ")
        .append(dev.vibeboard.engine.learn.WordLearner.MIN_EVENTS.toInt()).append(" words and ").append(dev.vibeboard.engine.learn.WordLearner.MIN_SIGNALS.toInt()).append(" noticed errors")
        .append(if (s.ready) " (reached)" else " (not reached)").append(", and only while both label models agree on its side of the default. Would have changed ")
        .append(s.changed).append(" decisions. ")
    if (s.fallbacks > 0) sb.append("Fell back to the defaults ").append(s.fallbacks).append(if (s.fallbacks == 1L) " time. " else " times. ")
    if (s.custom) sb.append("Your own mixture weights decide, the learned ones are not used. ")
    sb.append(if (s.live) "The switch is on." else "The switch is off: learned in shadow only.").append(" The key targets' context weight has its own switch (Key targets: context weight).")
    return sb.toString()
}

/** the learned context weight per mode with its evidence, next to the default and the value in effect (numbers only; docs "Learning the context weight") */
internal fun learnedGammaText(km: dev.vibeboard.engine.decode.TapMode = dev.vibeboard.engine.KeyPriors.mode): String {
    fun f(v: Double) = String.format(java.util.Locale.ROOT, "%.2f", v)
    val sb = StringBuilder()
    for ((name, m) in listOf("Free" to dev.vibeboard.engine.decode.TapMode.FREE, "Balanced" to dev.vibeboard.engine.decode.TapMode.BALANCED, "Protected" to dev.vibeboard.engine.decode.TapMode.PROTECTED)) {
        val s = dev.vibeboard.collect.VbLearner.gammaSummary(m) ?: continue
        if (sb.isNotEmpty()) sb.append('\n')
        sb.append(name).append(": ")
        if (s.taps == 0L) { sb.append("nothing learned yet"); continue }
        sb.append(f(s.estimate)).append(" (95% interval ").append(f(s.lo)).append(" to ").append(f(s.hi)).append(") from ").append(s.taps).append(" taps; ")
        sb.append(when {
            s.inUse -> "in use: ${f(s.applied)} (it moves toward the estimate a little at a time)"
            s.coolingDown -> "the default is back for now: the learned value did worse on recent taps"
            !s.ready -> "not enough evidence yet (at least ${dev.vibeboard.engine.learn.GammaEstimator.MIN_EVIDENCE.toInt()} taps and an interval at most " +
                "${f(dev.vibeboard.engine.learn.GammaEstimator.MAX_WIDTH)} wide)"
            dev.vibeboard.engine.ContextWeight.custom() != null -> "ready, not in use (your custom number decides)"
            !dev.vibeboard.collect.VbLearner.learnGamma -> "ready, not in use (the switch is off)"
            else -> "ready"
        })
        if (s.fallbacks > 0) sb.append("; fell back to the default ").append(s.fallbacks).append(if (s.fallbacks == 1L) " time" else " times")
    }
    sb.append("\nDefault ").append(f(dev.vibeboard.engine.KeyPriors.GAMMA)).append(". ")
    if (km == dev.vibeboard.engine.decode.TapMode.OFF) sb.append("Key targets are off.")
    else sb.append("In effect now (").append(km.name.lowercase().replaceFirstChar { it.uppercase() }).append("): ")
        .append(f(dev.vibeboard.engine.KeyPriors.fieldParams(km).gamma)).append(" (").append(dev.vibeboard.engine.KeyPriors.gammaSource(km)).append(")")
    return sb.toString()
}

/**
 * A value read every [periodMs] while the screen is shown (STARTED), and not at all while the settings activity is stopped behind another app: a screen left in the
 * background used to keep seven timers and their reads (the statistics are summed under a lock) running for as long as the process lived, with the keyboard hidden.
 */
@Composable
private fun <T> pollWhileShown(initial: T, periodMs: Long, read: () -> T): State<T> {
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    return produceState(initial, owner) {
        owner.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            while (true) { value = read(); delay(periodMs) }
        }
    }
}

private fun appVersion(ctx: android.content.Context): String = try {
    val p = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
    "${ctx.packageName} ${p.versionName}"
} catch (_: Throwable) { ctx.packageName }

/**
 * The one-time clean-up (docs/engine-decoder.md, "Learning with doubt"): the learned words that the rule for slips would not have learned, listed on the phone
 * only (never exported, never logged), all checked to be forgotten; the user unchecks what they meant, forgets the checked ones after a confirmation, or keeps
 * all (the words are then vouched for and never listed again).
 */
@Composable
private fun SlipsDialog(onClose: () -> Unit) {
    val loaded by produceState<Pair<Boolean, List<dev.vibeboard.personal.VbPersonal.Doubtful>>?>(null) {
        value = withContext(Dispatchers.IO) { Pair(dev.vibeboard.personal.VbPersonal.cleanupReady(), dev.vibeboard.personal.VbPersonal.doubtfulWords()) }
    }
    var unchecked by remember { mutableStateOf(setOf<String>()) }
    var confirm by remember { mutableStateOf(false) }
    val shown = loaded?.second?.take(SLIPS_SHOWN) ?: emptyList()
    val forget = shown.filter { it.word !in unchecked }.map { it.word }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            text = { Text(stringResource(R.string.vb_slips_confirm, forget.size)) },
            confirmButton = { TextButton(onClick = { dev.vibeboard.personal.VbPersonal.forgetWords(forget); onClose() }) { Text(stringResource(R.string.vb_personal_delete)) } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(android.R.string.cancel)) } },
        )
        return
    }
    AlertDialog(
        onDismissRequest = onClose,
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                val l = loaded
                when {
                    l == null -> Text(stringResource(R.string.vb_slips_loading))
                    !l.first -> Text(stringResource(R.string.vb_slips_not_ready))
                    l.second.isEmpty() -> Text(stringResource(R.string.vb_slips_empty))
                    else -> {
                        Text(stringResource(R.string.vb_slips_intro), style = MaterialTheme.typography.bodyMedium)
                        if (l.second.size > shown.size) Text(stringResource(R.string.vb_slips_more, shown.size, l.second.size), style = MaterialTheme.typography.bodySmall)
                        for (d in shown) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = d.word !in unchecked, onCheckedChange = { unchecked = if (it) unchecked - d.word else unchecked + d.word })
                            Text(d.word)
                        }
                    }
                }
            }
        },
        confirmButton = { if (shown.isNotEmpty()) TextButton(enabled = forget.isNotEmpty(), onClick = { confirm = true }) { Text(stringResource(R.string.vb_slips_forget, forget.size)) } },
        dismissButton = {
            Row {
                if (shown.isNotEmpty()) TextButton(onClick = { dev.vibeboard.personal.VbPersonal.vouchWords(loaded?.second?.map { it.word } ?: emptyList()); onClose() }) { Text(stringResource(R.string.vb_slips_keep)) }
                TextButton(onClick = onClose) { Text(stringResource(android.R.string.cancel)) }
            }
        },
    )
}

private const val SLIPS_SHOWN = 200
