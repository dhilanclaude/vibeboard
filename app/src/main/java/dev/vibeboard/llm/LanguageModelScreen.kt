// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.edit
import helium314.keyboard.latin.R
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.settings.SearchSettingsScreen
import helium314.keyboard.settings.dialogs.ConfirmationDialog
import helium314.keyboard.settings.dialogs.InfoDialog
import helium314.keyboard.settings.filePicker
import helium314.keyboard.settings.preferences.Preference
import helium314.keyboard.settings.preferences.PreferenceCategory
import helium314.keyboard.settings.preferences.SwitchPreference
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val pickModelIntent = Intent(Intent.ACTION_OPEN_DOCUMENT)
    .addCategory(Intent.CATEGORY_OPENABLE)
    .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/octet-stream", "*/*"))
    .setType("*/*")

private fun openInBrowser(ctx: Context, url: String) {
    try {
        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: ActivityNotFoundException) {
    }
}

private fun mb(bytes: Long) = "%.0f MB".format(bytes / 1048576.0)

@Composable
fun LanguageModelScreen(onClickBack: () -> Unit) {
    val ctx = LocalContext.current
    val runtime = remember { LlmRuntime.get(ctx, ctx.prefs()) }
    val scope = rememberCoroutineScope()
    var installed by remember { mutableStateOf(runtime.store.installed()) }
    var copiedBytes by remember { mutableStateOf<Long?>(null) }
    var staged by remember { mutableStateOf<StagedModel?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    var benchmark by remember { mutableStateOf<String?>(null) }
    var benchmarkRunning by remember { mutableStateOf(false) }
    var threads by remember { mutableStateOf(runtime.engine.threads()) }
    val prefs = ctx.prefs()

    fun finishInstall(s: StagedModel) {
        installed = runtime.store.install(s)
        if (installed == null) message = ctx.getString(R.string.vb_llm_import_failed)
        LlmRuntime.modelChanged(ctx)
    }

    val picker = filePicker { uri ->
        scope.launch {
            copiedBytes = 0
            val result = withContext(Dispatchers.IO) {
                val cr = ctx.contentResolver
                var name: String? = null
                var size: Long? = null
                try {
                    cr.query(uri, null, null, null, null)?.use { c ->
                        if (c.moveToFirst()) {
                            c.getColumnIndex(OpenableColumns.DISPLAY_NAME).let { if (it >= 0) name = c.getString(it) }
                            c.getColumnIndex(OpenableColumns.SIZE).let { if (it >= 0 && !c.isNull(it)) size = c.getLong(it) }
                        }
                    }
                } catch (_: Exception) {
                }
                runtime.store.stage({ cr.openInputStream(uri) ?: throw IOException("cannot open") }, name, size, { copiedBytes = it })
            }
            copiedBytes = null
            when (result) {
                is ImportResult.Verified -> finishInstall(result.staged)
                is ImportResult.Unknown -> staged = result.staged
                is ImportResult.Corrupt -> message = result.reason
                is ImportResult.NotAModel -> message = result.reason
                is ImportResult.Failed -> message = ctx.getString(R.string.vb_llm_import_failed) + " (" + result.reason + ")"
            }
        }
    }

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
                else inst.known?.title ?: stringResource(R.string.vb_llm_unverified_model),
                onClick = {},
                description = if (inst == null) stringResource(R.string.vb_llm_no_model_summary)
                else "${mb(inst.sizeBytes)}, SHA-256 ${inst.sha256.take(12)}…" +
                    (if (inst.known == null) "\n" + stringResource(R.string.vb_llm_unverified_summary) else "") + "\n" + state,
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
                name = stringResource(R.string.vb_llm_rerank),
                key = LlmPrefs.RERANK,
                default = false,
                description = stringResource(R.string.vb_llm_rerank_summary),
            )
            Preference(
                name = stringResource(R.string.vb_llm_threads),
                description = stringResource(R.string.vb_llm_threads_summary, threads),
                onClick = {
                    val next = if (threads >= 6) 2 else threads + 1
                    threads = next
                    prefs.edit { putInt(LlmPrefs.THREADS, next) }
                    runtime.engine.setThreads(next)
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
        }
    }

    staged?.let { s ->
        ConfirmationDialog(
            onDismissRequest = { runtime.store.discard(s); staged = null },
            onConfirmed = { staged = null; finishInstall(s) },
            title = { Text(stringResource(R.string.vb_llm_unknown_title)) },
            content = { Text(stringResource(R.string.vb_llm_unknown_message, mb(s.sizeBytes), s.sha256)) },
            confirmButtonText = stringResource(R.string.vb_llm_use_anyway),
        )
    }
    if (confirmDelete)
        ConfirmationDialog(
            onDismissRequest = { confirmDelete = false },
            onConfirmed = {
                confirmDelete = false
                runtime.store.delete()
                installed = null
                LlmRuntime.modelChanged(ctx)
            },
            title = { Text(stringResource(R.string.vb_llm_delete)) },
            content = { Text(stringResource(R.string.vb_llm_delete_message)) },
        )
    message?.let { InfoDialog(it) { message = null } }
}
