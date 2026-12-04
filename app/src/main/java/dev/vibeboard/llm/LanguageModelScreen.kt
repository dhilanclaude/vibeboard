// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.edit
import helium314.keyboard.latin.R
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.settings.SearchSettingsScreen
import helium314.keyboard.settings.dialogs.ConfirmationDialog
import helium314.keyboard.settings.dialogs.TextInputDialog
import helium314.keyboard.settings.filePicker
import helium314.keyboard.settings.preferences.Preference
import helium314.keyboard.settings.preferences.PreferenceCategory
import helium314.keyboard.settings.preferences.SliderPreference
import helium314.keyboard.settings.preferences.SwitchPreference

/** the folder a browser puts a download in: the system picker starts there (Android 8 and later; an older picker ignores it) */
internal val downloadsUri: Uri = android.provider.DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Download")

/**
 * What a model file can be. The system does not know .gguf, so it calls a downloaded one "application/octet-stream" (a few downloaders say "binary/octet-stream" or
 * invent a "gguf" type); the picker lists only those, not the APK, the photos and the documents. A file with another type is reached by "Show all files" ([pickAnyFileIntent]).
 */
internal val MODEL_FILE_TYPES = arrayOf("application/octet-stream", "binary/octet-stream", "application/x-binary", "application/x-download", "application/gguf", "application/x-gguf")

private fun filePickerIntent(filter: Boolean): Intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
    .addCategory(Intent.CATEGORY_OPENABLE)
    .setType("*/*")
    .also {
        if (filter) it.putExtra(Intent.EXTRA_MIME_TYPES, MODEL_FILE_TYPES)
        if (android.os.Build.VERSION.SDK_INT >= 26) it.putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI, downloadsUri)
    }

internal val pickModelIntent = filePickerIntent(true)

/** the same picker without a type filter, for a file the filtered one does not list */
internal val pickAnyFileIntent = filePickerIntent(false)

/**
 * The intent that opens [url] in the browser. From an activity it carries NO new-task flag: the browser then opens on top of the app's own task, and Back (or leaving the browser)
 * returns to the screen the person came from (the wizard step with the import button), not to whatever app was below the app's task (the Files app of an install from a
 * download). A context that is not an activity cannot start an activity in the current task, so only that one asks for a new task.
 */
internal fun browserIntent(ctx: Context, url: String): Intent =
    Intent(Intent.ACTION_VIEW, Uri.parse(url)).also { if (findActivity(ctx) == null) it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }

private fun findActivity(ctx: Context): android.app.Activity? {
    var c: Context? = ctx
    while (c is android.content.ContextWrapper) { if (c is android.app.Activity) return c; c = c.baseContext }
    return null
}

internal fun openInBrowser(ctx: Context, url: String) {
    try {
        val intent = browserIntent(ctx, url)
        (findActivity(ctx) ?: ctx).startActivity(intent)
    } catch (_: ActivityNotFoundException) {
    }
}

/** the numbers the custom-weights rows show: what was stored (limited to the ranges), else the loaded model's catalog value */
internal fun shownMixNgram(prefs: android.content.SharedPreferences, catalogue: ModelProfile): Double =
    prefs.getString(LlmPrefs.CUSTOM_MIX_NGRAM, null)?.let(MixWeights::parse)?.coerceIn(MixWeights.NGRAM_MIN, MixWeights.NGRAM_MAX) ?: catalogue.ngramWeight
internal fun shownMixModel(prefs: android.content.SharedPreferences, catalogue: ModelProfile): Double =
    prefs.getString(LlmPrefs.CUSTOM_MIX_MODEL, null)?.let(MixWeights::parse)?.coerceIn(MixWeights.MODEL_MIN, MixWeights.MODEL_MAX) ?: catalogue.modelWeight

/** the replacement margin the custom-weights row shows: what was stored (limited to its range), else the default in effect */
internal fun shownMixMargin(prefs: android.content.SharedPreferences): Double =
    prefs.getString(LlmPrefs.CUSTOM_MIX_MARGIN, null)?.let(MixWeights::parse)?.coerceIn(MixWeights.MARGIN_MIN, MixWeights.MARGIN_MAX) ?: dev.vibeboard.engine.decode.CascadeRule.MIX_MARGIN

@Composable
fun LanguageModelScreen(onClickBack: () -> Unit) {
    val ctx = LocalContext.current
    val runtime = remember { LlmRuntime.get(ctx, ctx.prefs()) }
    val import = rememberLiveImport()
    val installed = import.installed
    val copiedBytes = import.copiedBytes
    var confirmDelete by remember { mutableStateOf(false) }
    var threads by remember { mutableStateOf(runtime.engine.threads()) }
    val prefs = ctx.prefs()
    var mixTick by remember { mutableStateOf(0) }       // bumped when the custom mixture weights change, so that their rows are read again
    var editingMix by remember { mutableStateOf(0) }    // 0 none, 1 the n-gram weight, 2 the model weight

    val picker = filePicker { uri -> import.start(uri) }

    SearchSettingsScreen(
        onClickBack = onClickBack,
        title = stringResource(R.string.vb_llm_title),
        settings = emptyList(),
    ) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            // the card that suggests a model while none is installed (here it returns at every visit; the main screen's card is dismissed for good)
            var cardHidden by remember { mutableStateOf(false) }
            if (!cardHidden) ModelSuggestCard(import, dismissible = true, fullAdvice = true) { cardHidden = true }
            // the speed check: says nothing unless the model answers in time less often than ModelSpeed.MIN_IN_TIME_SHARE after a few hundred words
            speedNotice(installed)?.let { SpeedNoticeBox(it) }
            PreferenceCategory(stringResource(R.string.vb_llm_category_model))
            val inst = installed
            val state = when (runtime.engine.state) {
                LlmEngine.State.Ready -> stringResource(R.string.vb_llm_state_loaded)
                LlmEngine.State.Unavailable -> stringResource(R.string.vb_llm_state_unavailable, runtime.engine.lastError)
                else -> stringResource(R.string.vb_llm_state_idle)
            }
            // what the load guard says (docs/engine-decoder.md, "Audit fixes"): the wait after a load that did not finish, and the file against the memory free now
            val notices = buildString {
                if (inst != null) {
                    val wait = runtime.engine.loadWaitMs()
                    if (wait > 0L && !runtime.engine.lastLoadDidNotFinish()) append("\n" + stringResource(R.string.vb_llm_waiting_summary, ((wait + 59_999L) / 60_000L).toInt()))
                    when (LlmRuntime.memoryVerdict(ctx, inst.sizeBytes)) {
                        dev.vibeboard.llm.ModelMemory.Verdict.REFUSE -> append("\n" + stringResource(R.string.vb_llm_memory_refuse_summary, mb(inst.sizeBytes)))
                        dev.vibeboard.llm.ModelMemory.Verdict.WARN -> append("\n" + stringResource(R.string.vb_llm_memory_warn_summary, mb(inst.sizeBytes)))
                        else -> {}
                    }
                }
            }
            Preference(
                name = if (inst == null) stringResource(R.string.vb_llm_no_model)
                else inst.known?.title ?: inst.displayName ?: stringResource(R.string.vb_llm_unverified_model),
                onClick = {},
                description = if (inst == null) stringResource(R.string.vb_llm_no_model_summary)
                else "${mb(inst.sizeBytes)}, SHA-256 ${inst.sha256.take(12)}…" +
                    inst.gguf?.let { "\n" + stringResource(R.string.vb_llm_model_header, it.architecture, it.vocabSize) }.orEmpty() +
                    (if (!inst.verified) "\n" + stringResource(R.string.vb_llm_unverified_summary) else "\n" + stringResource(R.string.vb_llm_verified_summary)) +
                    // which settings the rule uses for this model: its own (known) or the generic ones
                    "\n" + stringResource(
                        if (inst.profile.known && inst.profile.experimental) R.string.vb_llm_profile_known_experimental else if (inst.profile.known) R.string.vb_llm_profile_known else R.string.vb_llm_profile_generic,
                        "%.2f".format(inst.profile.ngramWeight), "%.2f".format(inst.profile.modelWeight),
                    ) + "\n" + state + notices,
            )
            var retries by remember { mutableStateOf(0) }
            // always on the screen (the search lists it, "show in settings" lands on it): grayed with the reason while there is nothing to retry
            val interrupted = inst != null && retries >= 0 && runtime.engine.lastLoadDidNotFinish()
            Preference(
                name = stringResource(R.string.vb_llm_interrupted),
                description = stringResource(R.string.vb_llm_interrupted_summary) + if (interrupted) "" else "\n" + stringResource(R.string.vb_needs_interrupted_load),
                enabled = interrupted,
                onClick = { runtime.engine.retryAfterInterruption(); retries++ },
            )
            Preference(
                name = stringResource(R.string.vb_llm_import),
                description = copiedBytes?.let { stringResource(R.string.vb_llm_copying, mb(it)) }
                    ?: stringResource(R.string.vb_llm_import_summary),
                onClick = { if (copiedBytes == null) picker.launch(pickModelIntent) },
            )
            Preference(
                name = stringResource(R.string.vb_model_import_all),
                onClick = { if (copiedBytes == null) picker.launch(pickAnyFileIntent) },
            )
            Preference(name = stringResource(R.string.vb_llm_delete), description = if (inst == null) stringResource(R.string.vb_needs_model) else null,
                enabled = inst != null, onClick = { confirmDelete = true }) // (always on the screen, grayed with the reason while there is no model)

            PreferenceCategory(stringResource(R.string.vb_llm_category_download))
            Text(
                stringResource(R.string.vb_llm_download_explainer),
                Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                style = MaterialTheme.typography.bodyMedium,
            )
            // the files the project recommends (the catalog's published entries), first
            val adv = rememberModelAdvice()
            for (o in ModelAdvisor.offers().sortedBy { if (it.sha256 == adv.primary?.sha256) 0 else if (it.strongerOption) 1 else 2 }) Preference(
                name = o.profile.title,
                description = offerLine(o) + "\n" + o.obtainUrl + if (o.strongerOption) "\n" + stringResource(R.string.vb_stronger_trade) + (if (adv.strongerFits) "" else "\n" + stringResource(R.string.vb_stronger_weak)) else "",
                onClick = { openInBrowser(ctx, o.obtainUrl!!) },
            )
            for (m in ModelCatalog.all)
                Preference(
                    name = m.title,
                    description = m.note + "\n" + m.downloadUrl,
                    onClick = { openInBrowser(ctx, m.downloadUrl) },
                )
            Preference(
                name = ModelCatalog.LICENSE_NAME,
                description = ModelCatalog.LICENSE_SUMMARY,
                onClick = { openInBrowser(ctx, ModelCatalog.LICENSE_URL) },
            )

            PreferenceCategory(stringResource(R.string.vb_llm_category_switches))
            SwitchPreference(
                name = stringResource(R.string.vb_llm_predictions),
                key = LlmPrefs.PREDICTIONS,
                default = true,
                description = stringResource(R.string.vb_llm_predictions_summary),
            )
            PreferenceCategory(stringResource(R.string.vb_llm_category_advanced))
            var strategy by remember { mutableStateOf(runtime.engine.strategy()) }
            Preference(
                name = stringResource(R.string.vb_llm_strategy),
                description = (dev.vibeboard.auto.AutoText.strategyLine(ctx, prefs, strategy)?.text(ctx)?.plus("\n") ?: "") + stringResource(R.string.vb_llm_strategy_summary, LlmStrategy.name(strategy)),
                onClick = {
                    val next = (strategy + 1) % LlmStrategy.COUNT
                    strategy = next
                    prefs.edit { putInt(LlmPrefs.STRATEGY, next) }
                    runtime.engine.setStrategy(next)
                },
            )

            var preset by remember { mutableStateOf(ThreadSetup.presetIndex(runtime.engine.threadSetup())) }
            Preference(
                name = stringResource(R.string.vb_llm_thread_setup),
                description = (dev.vibeboard.auto.AutoText.line(ctx, prefs, dev.vibeboard.auto.AutoSettings.K_PRESET)?.text(ctx)?.plus("\n") ?: "") + stringResource(R.string.vb_llm_thread_setup_summary, ThreadSetup.PRESET_NAMES[preset]),
                onClick = {
                    val next = (preset + 1) % ThreadSetup.PRESETS.size
                    preset = next
                    prefs.edit { putInt(LlmPrefs.THREAD_PRESET, next) }
                    runtime.engine.setThreadSetup(ThreadSetup.PRESETS[next].withWait(LlmPrefs.wait(prefs)))
                },
            )

            dev.vibeboard.auto.AutoBackRow(dev.vibeboard.auto.AutoSettings.K_PRESET)   // "Back to automatic" while the preset is the person's own
            var threadChoice by remember { mutableStateOf(LlmPrefs.threadChoice(prefs)) }
            Preference(
                name = stringResource(R.string.vb_llm_threads),
                description = (dev.vibeboard.auto.AutoText.threadsLine(ctx, prefs, runtime.engine.threads())?.text(ctx)?.plus("\n") ?: "") + stringResource(
                    R.string.vb_llm_threads_summary,
                    if (threadChoice == 0) stringResource(R.string.vb_llm_threads_auto, runtime.engine.threads()) else threadChoice.toString(),
                ),
                onClick = {
                    val next = LlmPrefs.nextThreadChoice(threadChoice)
                    threadChoice = next
                    prefs.edit { putInt(LlmPrefs.THREADS, next) }
                    runtime.engine.setThreads(LlmPrefs.threads(prefs))
                    threads = runtime.engine.threads()
                },
            )
            SwitchPreference(
                name = stringResource(R.string.vb_llm_threads_wait),
                key = LlmPrefs.WAIT,
                default = true,
                shown = LlmPrefs.wait(prefs),   // the thumb shows what is in effect (the automatic arrangement when nothing is stored)
                description = (dev.vibeboard.auto.AutoText.line(ctx, prefs, dev.vibeboard.auto.AutoSettings.K_SPIN)?.text(ctx)?.plus("\n") ?: "") + stringResource(R.string.vb_llm_threads_wait_summary),
            ) { runtime.engine.setThreadSetup(runtime.engine.threadSetup().withWait(LlmPrefs.wait(prefs))) }
            dev.vibeboard.auto.AutoBackRow(dev.vibeboard.auto.AutoSettings.K_SPIN)
            // how long the commit at Space waits for the model's answer (docs/engine-decoder.md section 144): always on the screen, grayed with the reason while there is no model
            SliderPreference(
                name = stringResource(R.string.vb_llm_wait),
                key = dev.vibeboard.typing.VbTypingSettings.PREF_LLM_WAIT_MS, default = dev.vibeboard.typing.VbTypingSettings.DEFAULT_LLM_WAIT_MS, shown = dev.vibeboard.typing.VbTypingSettings.llmWaitMs(prefs),   // the slider shows what is in effect (the automatic value when nothing is stored)
                range = dev.vibeboard.typing.VbTypingSettings.LLM_WAIT_MS_MIN.toFloat()..dev.vibeboard.typing.VbTypingSettings.LLM_WAIT_MS_MAX.toFloat(),
                stepSize = dev.vibeboard.typing.VbTypingSettings.LLM_WAIT_MS_STEP,
                enabled = installed != null,
                description = { v -> (dev.vibeboard.auto.AutoText.line(ctx, prefs, dev.vibeboard.auto.AutoSettings.K_WAIT)?.text(ctx)?.plus("\n") ?: "") + (if (v == 0) stringResource(R.string.vb_llm_wait_off) else stringResource(R.string.vb_llm_wait_value, v)) + (if (installed == null) "\n" + stringResource(R.string.vb_needs_model) else "") },
            )
            dev.vibeboard.auto.AutoBackRow(dev.vibeboard.auto.AutoSettings.K_WAIT)
            // last on the screen: how long an idle model stays in memory (a small model stays by default: it costs memory, no processor time while idle)
            PreferenceCategory(stringResource(R.string.vb_llm_category_memory))
            val modelBytes = installed?.sizeBytes ?: 0L
            var idleChoice by remember { mutableStateOf(LlmPrefs.idleChoice(prefs, modelBytes)) }
            Preference(
                name = stringResource(R.string.vb_llm_idle),
                description = (dev.vibeboard.auto.AutoText.idleLine(ctx, prefs, idleChoice)?.text(ctx)?.plus("\n") ?: "") + stringResource(
                    R.string.vb_llm_idle_summary,
                    stringResource(when (idleChoice) { "1h" -> R.string.vb_llm_idle_1h; "never" -> R.string.vb_llm_idle_never; else -> R.string.vb_llm_idle_10m }),
                ),
                onClick = {
                    val next = LlmPrefs.nextIdleChoice(idleChoice)
                    idleChoice = next
                    prefs.edit { putString(LlmPrefs.IDLE_UNLOAD, next) }
                    runtime.engine.setIdleUnload(LlmPrefs.idleUnloadMs(prefs, modelBytes))
                    LlmRuntime.idleSettingChanged(ctx, prefs)   // the comparison model follows the same setting (by its own size)
                },
            )
            // advanced, last on the screen: the user's own mixture weights (dev.vibeboard.llm.MixWeights); nothing is stored until something is changed here
            val tick = mixTick
            val catalogue = ModelProfiles.active
            PreferenceCategory(stringResource(R.string.vb_llm_category_mix))
            key(tick) {
                SwitchPreference(
                    name = stringResource(R.string.vb_llm_custom_mix),
                    key = LlmPrefs.CUSTOM_MIX,
                    default = false,
                    description = stringResource(R.string.vb_llm_custom_mix_summary),
                ) { MixWeights.load(prefs); mixTick++ }
            }
            Preference(
                name = stringResource(R.string.vb_llm_mix_ngram),
                description = stringResource(R.string.vb_llm_mix_ngram_summary, MixWeights.format(shownMixNgram(prefs, catalogue)), MixWeights.format(catalogue.ngramWeight)),
                onClick = { editingMix = 1 },
            )
            Preference(
                name = stringResource(R.string.vb_llm_mix_model),
                description = stringResource(R.string.vb_llm_mix_model_summary, MixWeights.format(shownMixModel(prefs, catalogue)), MixWeights.format(catalogue.modelWeight)),
                onClick = { editingMix = 2 },
            )
            Preference(
                name = stringResource(R.string.vb_llm_mix_margin),
                description = stringResource(R.string.vb_llm_mix_margin_summary, MixWeights.format(shownMixMargin(prefs)), MixWeights.format(dev.vibeboard.engine.decode.CascadeRule.MIX_MARGIN)),
                onClick = { editingMix = 3 },
            )
            Preference(
                name = stringResource(R.string.vb_llm_mix_reset),
                description = stringResource(R.string.vb_llm_mix_reset_summary),
                onClick = {
                    prefs.edit { remove(LlmPrefs.CUSTOM_MIX); remove(LlmPrefs.CUSTOM_MIX_NGRAM); remove(LlmPrefs.CUSTOM_MIX_MODEL); remove(LlmPrefs.CUSTOM_MIX_MARGIN) }
                    MixWeights.load(prefs)
                    mixTick++
                },
            )
            // advanced, last on the screen: the two thread settings of the model (docs/engine-decoder.md, section 71)
        }
    }

    if (editingMix != 0) {
        val which = editingMix
        val catalogue = ModelProfiles.active
        val lo = when (which) { 1 -> MixWeights.NGRAM_MIN; 2 -> MixWeights.MODEL_MIN; else -> MixWeights.MARGIN_MIN }
        val hi = when (which) { 1 -> MixWeights.NGRAM_MAX; 2 -> MixWeights.MODEL_MAX; else -> MixWeights.MARGIN_MAX }
        TextInputDialog(
            onDismissRequest = { editingMix = 0 },
            onConfirmed = { text ->
                val v = MixWeights.parse(text)
                if (v != null && v in lo..hi) {
                    // both numbers are stored together, so that the other one stays what the screen showed
                    val n = if (which == 1) v else shownMixNgram(prefs, catalogue)
                    val m = if (which == 2) v else shownMixModel(prefs, catalogue)
                    val g = if (which == 3) v else shownMixMargin(prefs)
                    prefs.edit { putString(LlmPrefs.CUSTOM_MIX_NGRAM, MixWeights.format(n)); putString(LlmPrefs.CUSTOM_MIX_MODEL, MixWeights.format(m)); putString(LlmPrefs.CUSTOM_MIX_MARGIN, MixWeights.format(g)) }
                    MixWeights.load(prefs)
                    mixTick++
                }
                editingMix = 0
            },
            title = { Text(stringResource(when (which) { 1 -> R.string.vb_llm_mix_ngram; 2 -> R.string.vb_llm_mix_model; else -> R.string.vb_llm_mix_margin })) },
            description = { Text(stringResource(R.string.vb_llm_mix_range, MixWeights.format(lo), MixWeights.format(hi))) },
            initialText = MixWeights.format(when (which) { 1 -> shownMixNgram(prefs, catalogue); 2 -> shownMixModel(prefs, catalogue); else -> shownMixMargin(prefs) }),
            keyboardType = KeyboardType.Decimal,
            checkTextValid = { t -> MixWeights.parse(t)?.let { it in lo..hi } == true },
        )
    }

    ModelImportDialogs(import)
    if (confirmDelete)
        ConfirmationDialog(
            onDismissRequest = { confirmDelete = false },
            onConfirmed = {
                confirmDelete = false
                import.deleted()
            },
            title = { Text(stringResource(R.string.vb_llm_delete)) },
            content = { Text(stringResource(R.string.vb_llm_delete_message)) },
        )
}
