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
import helium314.keyboard.settings.preferences.SwitchPreference

internal val pickModelIntent = Intent(Intent.ACTION_OPEN_DOCUMENT)
    .addCategory(Intent.CATEGORY_OPENABLE)
    .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/octet-stream", "*/*"))
    .setType("*/*")

internal fun openInBrowser(ctx: Context, url: String) {
    try {
        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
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
    var swapTick by remember { mutableStateOf(0) }      // bumped when the main and the comparison model swap roles, so that everything is read again
    val runtime = remember(swapTick) { LlmRuntime.get(ctx, ctx.prefs()) }
    val import = rememberLiveImport()
    val cmpImport = rememberComparisonImport()
    var confirmDeleteCmp by remember { mutableStateOf(false) }
    val installed = import.installed
    val copiedBytes = import.copiedBytes
    var confirmDelete by remember { mutableStateOf(false) }
    var benchmark by remember { mutableStateOf<String?>(null) }
    var benchmarkRunning by remember { mutableStateOf(false) }
    var threads by remember { mutableStateOf(runtime.engine.threads()) }
    val prefs = ctx.prefs()
    var mixTick by remember { mutableStateOf(0) }       // bumped when the custom mixture weights change, so that their rows are read again
    var editingMix by remember { mutableStateOf(0) }    // 0 none, 1 the n-gram weight, 2 the model weight

    val picker = filePicker { uri -> import.start(uri) }
    val cmpPicker = filePicker { uri -> cmpImport.start(uri) }

    SearchSettingsScreen(
        onClickBack = onClickBack,
        title = stringResource(R.string.vb_llm_title),
        settings = emptyList(),
    ) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            PreferenceCategory(stringResource(R.string.vb_llm_category_model))
            val inst = installed
            val state = when (runtime.engine.state) {
                LlmEngine.State.Ready -> stringResource(R.string.vb_llm_state_loaded)
                LlmEngine.State.Unavailable -> stringResource(R.string.vb_llm_state_unavailable, runtime.engine.lastError)
                else -> stringResource(R.string.vb_llm_state_idle)
            }
            Preference(
                name = if (inst == null) stringResource(R.string.vb_llm_no_model)
                else inst.known?.title ?: inst.displayName ?: stringResource(R.string.vb_llm_unverified_model),
                onClick = {},
                description = if (inst == null) stringResource(R.string.vb_llm_no_model_summary)
                else "${mb(inst.sizeBytes)}, SHA-256 ${inst.sha256.take(12)}…" +
                    inst.gguf?.let { "\n" + stringResource(R.string.vb_llm_model_header, it.architecture, it.vocabSize) }.orEmpty() +
                    (if (!inst.verified) "\n" + stringResource(R.string.vb_llm_unverified_summary) else "") +
                    // which settings the rule uses for this model: its own (known) or the generic ones
                    "\n" + stringResource(
                        if (inst.profile.known && inst.profile.experimental) R.string.vb_llm_profile_known_experimental else if (inst.profile.known) R.string.vb_llm_profile_known else R.string.vb_llm_profile_generic,
                        "%.2f".format(inst.profile.ngramWeight), "%.2f".format(inst.profile.modelWeight),
                    ) + "\n" + state,
            )
            var retries by remember { mutableStateOf(0) }
            if (inst != null && retries >= 0 && runtime.engine.lastLoadDidNotFinish())
                Preference(
                    name = stringResource(R.string.vb_llm_interrupted),
                    description = stringResource(R.string.vb_llm_interrupted_summary),
                    onClick = { runtime.engine.retryAfterInterruption(); retries++ },
                )
            Preference(
                name = stringResource(R.string.vb_llm_import),
                description = copiedBytes?.let { stringResource(R.string.vb_llm_copying, mb(it)) }
                    ?: stringResource(R.string.vb_llm_import_summary),
                onClick = { if (copiedBytes == null) picker.launch(pickModelIntent) },
            )
            if (inst != null)
                Preference(name = stringResource(R.string.vb_llm_delete), onClick = { confirmDelete = true })

            PreferenceCategory(stringResource(R.string.vb_llm_category_download))
            Text(
                stringResource(R.string.vb_llm_download_explainer),
                Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                style = MaterialTheme.typography.bodyMedium,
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
                name = stringResource(R.string.vb_llm_shadow),
                key = LlmPrefs.SHADOW,
                default = inst != null,
                description = stringResource(R.string.vb_llm_shadow_summary),
            )
            SwitchPreference(
                name = stringResource(R.string.vb_llm_predictions),
                key = LlmPrefs.PREDICTIONS,
                default = true,
                description = stringResource(R.string.vb_llm_predictions_summary),
            )
            SwitchPreference(
                name = stringResource(R.string.vb_llm_rerank),
                key = LlmPrefs.RERANK,
                default = false,
                description = stringResource(R.string.vb_llm_rerank_summary),
            )
            var strategy by remember { mutableStateOf(runtime.engine.strategy()) }
            Preference(
                name = stringResource(R.string.vb_llm_strategy),
                description = stringResource(R.string.vb_llm_strategy_summary, LlmStrategy.name(strategy)),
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
                description = stringResource(R.string.vb_llm_thread_setup_summary, ThreadSetup.PRESET_NAMES[preset]),
                onClick = {
                    val next = (preset + 1) % ThreadSetup.PRESETS.size
                    preset = next
                    prefs.edit { putInt(LlmPrefs.THREAD_PRESET, next) }
                    runtime.engine.setThreadSetup(ThreadSetup.PRESETS[next].withWait(LlmPrefs.wait(prefs)))
                },
            )

            PreferenceCategory(stringResource(R.string.vb_llm_category_benchmark))
            Preference(
                name = stringResource(R.string.vb_llm_benchmark),
                description = if (benchmarkRunning) stringResource(R.string.vb_llm_benchmark_running)
                else stringResource(if (inst == null) R.string.vb_llm_benchmark_needs_model else R.string.vb_llm_benchmark_summary),
                onClick = {
                    if (inst != null && !benchmarkRunning) {
                        benchmarkRunning = true
                        benchmark = null
                        Benchmark.run(runtime.engine) { r ->
                            benchmark = r.format()
                            benchmarkRunning = false
                        }
                    }
                },
            )
            benchmark?.let {
                SelectionContainer {
                    Text(it, Modifier.padding(16.dp), fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                }
            }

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
            PreferenceCategory(stringResource(R.string.vb_llm_category_threads))
            var threadChoice by remember { mutableStateOf(LlmPrefs.threadChoice(prefs)) }
            Preference(
                name = stringResource(R.string.vb_llm_threads),
                description = stringResource(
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
                description = stringResource(R.string.vb_llm_threads_wait_summary),
            ) { runtime.engine.setThreadSetup(runtime.engine.threadSetup().withWait(LlmPrefs.wait(prefs))) }
            // last on the screen: how long an idle model stays in memory (a small model stays by default: it costs memory, no processor time while idle)
            PreferenceCategory(stringResource(R.string.vb_llm_category_memory))
            val modelBytes = installed?.sizeBytes ?: 0L
            var idleChoice by remember { mutableStateOf(LlmPrefs.idleChoice(prefs, modelBytes)) }
            Preference(
                name = stringResource(R.string.vb_llm_idle),
                description = stringResource(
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
            // last on the screen: a second model that scores the same words in the background (dev.vibeboard.shadow.DualModel), so that the two can be compared
            PreferenceCategory(stringResource(R.string.vb_llm_category_compare))
            Text(
                stringResource(R.string.vb_llm_compare_explainer),
                Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                style = MaterialTheme.typography.bodyMedium,
            )
            val cmp = cmpImport.installed
            val cmpLoaded = LlmRuntime.comparisonEngineIfCreated()?.state == LlmEngine.State.Ready
            Preference(
                name = if (cmp == null) stringResource(R.string.vb_llm_cmp_none)
                else cmp.known?.title ?: cmp.displayName ?: stringResource(R.string.vb_llm_unverified_model),
                onClick = {},
                description = if (cmp == null) stringResource(R.string.vb_llm_cmp_none_summary)
                else stringResource(
                    R.string.vb_llm_cmp_status,
                    mb(cmp.sizeBytes),
                    stringResource(if (cmpLoaded) R.string.vb_llm_cmp_loaded else R.string.vb_llm_cmp_not_loaded),
                ) + (if (!cmp.verified) "\n" + stringResource(R.string.vb_llm_unverified_summary) else "") +
                    "\n" + stringResource(
                        if (cmp.profile.known && cmp.profile.experimental) R.string.vb_llm_profile_known_experimental else if (cmp.profile.known) R.string.vb_llm_profile_known else R.string.vb_llm_profile_generic,
                        "%.2f".format(cmp.profile.ngramWeight), "%.2f".format(cmp.profile.modelWeight),
                    ),
            )
            SwitchPreference(
                name = stringResource(R.string.vb_llm_compare),
                key = LlmPrefs.COMPARE,
                default = false,
                description = stringResource(if (cmp == null) R.string.vb_llm_compare_needs_model else R.string.vb_llm_compare_summary),
                allowCheckedChange = { cmp != null },
            ) { on -> LlmRuntime.comparisonSwitched(on) }
            Preference(
                name = stringResource(R.string.vb_llm_cmp_import),
                description = cmpImport.copiedBytes?.let { stringResource(R.string.vb_llm_copying, mb(it)) }
                    ?: stringResource(R.string.vb_llm_cmp_import_summary),
                onClick = { if (cmpImport.copiedBytes == null) cmpPicker.launch(pickModelIntent) },
            )
            if (cmp != null) {
                Preference(name = stringResource(R.string.vb_llm_cmp_remove), onClick = { confirmDeleteCmp = true })
                Preference(
                    name = stringResource(R.string.vb_llm_cmp_swap),
                    description = stringResource(R.string.vb_llm_cmp_swap_summary),
                    onClick = {
                        if (LlmRuntime.swapRoles(ctx)) {
                            import.refresh()
                            cmpImport.refresh()
                            swapTick++
                        }
                    },
                )
            }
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
    ModelImportDialogs(cmpImport)
    if (confirmDeleteCmp)
        ConfirmationDialog(
            onDismissRequest = { confirmDeleteCmp = false },
            onConfirmed = {
                confirmDeleteCmp = false
                cmpImport.deleted()
            },
            title = { Text(stringResource(R.string.vb_llm_cmp_remove)) },
            content = { Text(stringResource(R.string.vb_llm_cmp_remove_message)) },
        )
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
