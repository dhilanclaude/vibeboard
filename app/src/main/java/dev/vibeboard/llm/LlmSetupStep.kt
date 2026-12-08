// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import helium314.keyboard.latin.R
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.settings.filePicker

/**
 * The language model step of the setup wizard, second of four (after enabling the keyboard, before switching to it): what the language model is for, the file recommended for this phone, a button that opens the pinned
 * download link in the browser (the app has no network permission), a button that imports the downloaded file through [ModelImport] (copy with progress, size and SHA-256 check;
 * it ends in the "Language model added" screen), the result, and "Continue" (after an import) or "Continue without a model" with a line on what is missed. [header] is the step indicator;
 * [onDone] returns to the wizard, which then decides the next step.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LlmSetupStep(header: @Composable () -> Unit = {}, onDone: () -> Unit) {
    val ctx = LocalContext.current
    val store = remember { LlmRuntime.storeFor(ctx) }
    val import = rememberModelImport(store)
    val picker = filePicker { uri -> import.start(uri) }
    val advice = rememberModelAdvice()
    val model = advice.primary
    val bg = Color(ContextCompat.getColor(ctx, R.color.setup_step_background))
    val busy = import.copiedBytes
    val imported = import.justImported ?: import.installed
    val failure = import.failure
    // back on the step: the trip to the download page is over (it is set again by the next tap on a download button)
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(owner) {
        val o = androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) LlmSetup.endBrowserTrip(ctx.prefs()) }
        owner.lifecycle.addObserver(o)
        onDispose { owner.lifecycle.removeObserver(o) }
    }
    fun browse(url: String) { LlmSetup.markBrowserTrip(ctx.prefs()); openInBrowser(ctx, url) }

    @Composable fun Action(text: String, enabled: Boolean = true, modifier: Modifier = Modifier, onClick: () -> Unit) {
        Spacer(Modifier.height(4.dp))
        Row(
            modifier.fillMaxWidth().clickable(enabled = enabled) { onClick() }.background(bg).padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) { Text(text, Modifier.weight(1f)) }
    }

    // the result and "Continue" sit below the import buttons, out of sight on a small screen: when a result appears (import done, or failed), scroll them into view
    val continueRequester = remember { BringIntoViewRequester() }
    val hasResult = failure != null || imported != null
    LaunchedEffect(hasResult) {
        if (hasResult) { androidx.compose.runtime.withFrameNanos { }; continueRequester.bringIntoView() }
    }

    Column(Modifier.verticalScroll(rememberScrollState())) {
        header()
        ModelMemo.missing(ctx.prefs(), imported != null)?.let { n -> Column(Modifier.fillMaxWidth().background(bg).padding(16.dp)) { Text(stringResource(R.string.vb_model_restore_title)); Text(restoreNoticeText(n), style = MaterialTheme.typography.bodyLarge) }; Spacer(Modifier.height(4.dp)) }
        Column(Modifier.fillMaxWidth().background(bg).padding(16.dp)) {
            Text(stringResource(R.string.vb_llm_setup_title))
            Text(stringResource(R.string.vb_model_card_text), style = MaterialTheme.typography.bodyLarge)
            Spacer(Modifier.height(8.dp))
            for (l in adviceLines(advice, notes = false)) Text(l, style = MaterialTheme.typography.bodyLarge)
        }
        if (model != null) Action(stringResource(R.string.vb_model_card_download)) { browse(model.obtainUrl ?: ModelSources.OWN_RELEASES_URL) }
        advice.stronger?.takeIf { advice.strongerFits }?.let { s ->
            Spacer(Modifier.height(8.dp))
            Column(Modifier.fillMaxWidth().background(bg).padding(16.dp)) {
                Text(stringResource(R.string.vb_stronger_title))
                Text(stringResource(R.string.vb_advice_stronger, offerLine(s)), style = MaterialTheme.typography.bodyLarge)
                Text(stringResource(R.string.vb_stronger_trade), style = MaterialTheme.typography.bodyLarge)
            }
            Action(stringResource(R.string.vb_model_card_download)) { browse(s.obtainUrl ?: ModelSources.OWN_RELEASES_URL) }
            Action(stringResource(R.string.vb_model_card_import), enabled = busy == null) { picker.launch(pickModelIntent) }
        }
        Action(
            if (busy != null) stringResource(R.string.vb_llm_copying, mb(busy)) else stringResource(R.string.vb_llm_setup_import),
            enabled = busy == null,
        ) { picker.launch(pickModelIntent) }
        Text(stringResource(R.string.vb_model_import_where), Modifier.padding(horizontal = 16.dp, vertical = 6.dp), style = MaterialTheme.typography.bodyMedium)
        Action(stringResource(R.string.vb_model_import_all), enabled = busy == null) { picker.launch(pickAnyFileIntent) }
        val result = when {
            failure != null -> stringResource(R.string.vb_llm_setup_failed, failure)
            imported?.verified == true -> stringResource(R.string.vb_llm_setup_ok, imported.displayName ?: imported.known?.title ?: "")
            imported != null -> stringResource(R.string.vb_llm_setup_ok_unverified)
            else -> null
        }
        if (result != null) {
            Spacer(Modifier.height(4.dp))
            Text(result, Modifier.fillMaxWidth().background(bg).padding(16.dp), style = MaterialTheme.typography.bodyLarge)
        }
        if (imported == null) Text(stringResource(R.string.vb_llm_setup_skip_note), Modifier.padding(horizontal = 16.dp, vertical = 6.dp), style = MaterialTheme.typography.bodyMedium)
        Action(stringResource(if (imported != null) R.string.vb_llm_setup_done else R.string.vb_llm_setup_skip), enabled = busy == null, modifier = Modifier.bringIntoViewRequester(continueRequester)) {
            LlmSetup.markSeen(ctx.prefs(), modelInstalled = imported != null)
            onDone()
        }
    }
    ModelImportDialogs(import)
}
