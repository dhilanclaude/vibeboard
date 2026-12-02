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

/**
 * The language model's developer tools, shown on the Developer screen: the speed benchmark, and the second (comparison) model that scores the
 * same words in the background so that two models can be compared (dev.vibeboard.shadow.DualModel).
 */
@Composable
fun LlmDeveloperSection() {
    val ctx = LocalContext.current
    var swapTick by remember { mutableStateOf(0) }      // bumped when the main and the comparison model swap roles, so that everything is read again
    val runtime = remember(swapTick) { LlmRuntime.get(ctx, ctx.prefs()) }
    val import = rememberLiveImport()
    val cmpImport = rememberComparisonImport()
    var confirmDeleteCmp by remember { mutableStateOf(false) }
    val inst = import.installed
    var benchmark by remember { mutableStateOf<String?>(null) }
    var benchmarkRunning by remember { mutableStateOf(false) }
    val cmpPicker = filePicker { uri -> cmpImport.start(uri) }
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
            enabled = cmp != null,
            allowCheckedChange = { cmp != null },
        ) { on -> LlmRuntime.comparisonSwitched(on) }
        Preference(
            name = stringResource(R.string.vb_llm_cmp_import),
            description = cmpImport.copiedBytes?.let { stringResource(R.string.vb_llm_copying, mb(it)) }
                ?: stringResource(R.string.vb_llm_cmp_import_summary),
            onClick = { if (cmpImport.copiedBytes == null) cmpPicker.launch(pickModelIntent) },
        )
        // always on the screen (the search lists them, "show in settings" lands on them): grayed with the reason while there is no comparison model
        Preference(name = stringResource(R.string.vb_llm_cmp_remove), description = if (cmp == null) stringResource(R.string.vb_llm_compare_needs_model) else null,
            enabled = cmp != null, onClick = { confirmDeleteCmp = true })
        Preference(
            name = stringResource(R.string.vb_llm_cmp_swap),
            description = stringResource(R.string.vb_llm_cmp_swap_summary) + if (cmp == null) "\n" + stringResource(R.string.vb_llm_compare_needs_model) else "",
            enabled = cmp != null,
            onClick = {
                if (LlmRuntime.swapRoles(ctx)) {
                    import.refresh()
                    cmpImport.refresh()
                    swapTick++
                }
            },
        )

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
}
