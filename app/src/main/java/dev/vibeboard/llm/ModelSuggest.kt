// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import helium314.keyboard.latin.R
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.settings.filePicker

/** What this phone says about itself, for [ModelAdvisor]. */
object DeviceInfo {
    fun read(ctx: Context): DeviceFacts {
        val mi = ActivityManager.MemoryInfo()
        try { (ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(mi) } catch (_: Throwable) {}
        return DeviceFacts(
            totalRamMb = mi.totalMem shr 20,
            availRamMb = if (mi.availMem > 0) mi.availMem shr 20 else -1L,
            cores = Runtime.getRuntime().availableProcessors(),
            is64Bit = Build.SUPPORTED_64_BIT_ABIS.isNotEmpty(),
            sdk = Build.VERSION.SDK_INT,
        )
    }
}

/** the recommendation for this phone (computed when asked for; the free memory is the value at that moment) */
@Composable
fun rememberModelAdvice(): ModelAdvice {
    val ctx = LocalContext.current
    return remember { ModelAdvisor.advise(DeviceInfo.read(ctx)) }
}

@Composable
fun offerLine(f: KnownModelFile): String = stringResource(R.string.vb_advice_file, f.profile.title, mb(f.sizeBytes), f.fileName)

/** The lines under the recommended file: the lighter and the larger option, and every honest note, in plain sentences. */
@Composable
fun adviceLines(a: ModelAdvice, notes: Boolean = true): List<String> = buildList {
    a.primary?.let { add(stringResource(R.string.vb_advice_recommended, offerLine(it))) }
    a.belowMinimum?.let {
        add(stringResource(if (it == BelowMinimumReason.NOT_64_BIT) R.string.vb_advice_none_64 else R.string.vb_advice_none_ram))
    }
    a.lighter?.let { add(stringResource(R.string.vb_advice_lighter, offerLine(it))) }
    if (notes) a.larger?.let { add(stringResource(R.string.vb_advice_larger, offerLine(it))) }
    if (notes) for (n in a.notes) add(stringResource(when (n) {
        AdviceNote.CLASS_NOT_MEASURED -> R.string.vb_advice_not_measured
        AdviceNote.NO_LIGHTER_FILE -> R.string.vb_advice_no_lighter
        AdviceNote.LARGER_UNLIKELY_TO_PAY -> R.string.vb_advice_larger_unlikely
        AdviceNote.LARGER_OPTIONAL -> R.string.vb_advice_larger_optional
        AdviceNote.LITTLE_FREE_MEMORY -> R.string.vb_advice_little_free
        AdviceNote.LITTLE_MEMORY_FOR_FILE -> R.string.vb_advice_little_memory
        AdviceNote.OLD_ANDROID -> R.string.vb_advice_old_android
    }))
}

/**
 * The card that suggests a language model while none is installed: what it improves in three plain sentences, the file recommended for this phone with its size, the button that
 * opens the download page in the browser (an intent; the app has no internet permission) and the button that imports the downloaded file. Shown on the main settings screen (dismissed
 * for good by [MainModelCard]) and on the model screen (dismissible for the visit only). It hides itself as soon as [import] has a model.
 */
@Composable
@OptIn(ExperimentalLayoutApi::class)
fun ModelSuggestCard(import: ModelImport, dismissible: Boolean, fullAdvice: Boolean = false, onDismiss: () -> Unit = {}) {
    val ctx = LocalContext.current
    val picker = filePicker { uri -> import.start(uri) }
    val advice = rememberModelAdvice()
    if (import.installed == null) {
        Column(
            Modifier.fillMaxWidth().padding(12.dp).clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.secondaryContainer).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(stringResource(R.string.vb_model_card_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.vb_model_card_text), style = MaterialTheme.typography.bodyMedium)
            for (l in adviceLines(advice, notes = fullAdvice)) Text(l, style = MaterialTheme.typography.bodyMedium)
            val file = advice.primary
            if (file != null) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { openInBrowser(ctx, file.obtainUrl ?: ModelSources.OWN_RELEASES_URL) }) { Text(stringResource(R.string.vb_model_card_download)) }
                    Button(onClick = { if (!import.busy) picker.launch(pickModelIntent) }) {
                        Text(import.copiedBytes?.let { stringResource(R.string.vb_llm_copying, mb(it)) } ?: stringResource(R.string.vb_model_card_import))
                    }
                }
            } else {
                // below the minimum there is no file to recommend, but a file the user already has can still be imported
                OutlinedButton(onClick = { if (!import.busy) picker.launch(pickModelIntent) }) { Text(stringResource(R.string.vb_model_card_import)) }
            }
            Text(stringResource(R.string.vb_model_import_where), style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { if (!import.busy) picker.launch(pickAnyFileIntent) }) { Text(stringResource(R.string.vb_model_import_all)) }
            advice.stronger?.takeIf { advice.strongerFits }?.let { s ->
                // capable phones (64-bit, 6 GB or more, 8 or more cores): the recommended file first, the stronger option below it with its own buttons
                Text(stringResource(R.string.vb_stronger_title), style = MaterialTheme.typography.titleSmall)
                Text(stringResource(R.string.vb_advice_stronger, offerLine(s)), style = MaterialTheme.typography.bodyMedium)
                Text(stringResource(R.string.vb_stronger_trade), style = MaterialTheme.typography.bodyMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { openInBrowser(ctx, s.obtainUrl ?: ModelSources.OWN_RELEASES_URL) }) { Text(stringResource(R.string.vb_model_card_download)) }
                    OutlinedButton(onClick = { if (!import.busy) picker.launch(pickModelIntent) }) { Text(stringResource(R.string.vb_model_card_import)) }
                }
            }
            if (dismissible) TextButton(onClick = onDismiss) { Text(stringResource(R.string.vb_model_card_later)) }
        }
    }
}

const val PREF_MODEL_CARD_DISMISSED = "vb_model_card_dismissed"

/** The card at the top of the main settings screen: until a model is installed, or the card is dismissed (then it only returns on the model screen). */
@Composable
fun MainModelCard() {
    val ctx = LocalContext.current
    val import = rememberLiveImport()
    var dismissed by remember { mutableStateOf(ctx.prefs().getBoolean(PREF_MODEL_CARD_DISMISSED, false)) }
    androidx.compose.runtime.LaunchedEffect(import.installed) { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { ModelMemo.sync(ctx.prefs(), LlmRuntime.installedModel(ctx)) } }   // a model imported before the settings remembered it
    var left by remember { mutableStateOf(false) }
    ModelMemo.restoreNotice   // read, so that a restore that just ended shows the card
    val notice = if (left) null else ModelMemo.missing(ctx.prefs(), import.installed != null)
    if (notice != null) ModelRestoreCard(notice, import) { ModelMemo.acknowledge(ctx.prefs()); left = true }
    else if (LlmSetup.mainCardShown(import.installed != null, dismissed)) ModelSuggestCard(import, dismissible = true) { ctx.prefs().edit { putBoolean(PREF_MODEL_CARD_DISMISSED, true) }; dismissed = true }
    ModelImportDialogs(import)
}

/**
 * The one screen after a model was imported: what was turned on, each with its own switch (the real setting: flip it to take that one back), where to find it again, and "Undo all".
 * Rows the user had set themselves are listed as left alone.
 */
@Composable
fun ModelTurnedOnDialog(import: ModelImport, results: List<TurnOnResult>) {
    val ctx = LocalContext.current
    val prefs = ctx.prefs()
    AlertDialog(
        onDismissRequest = { import.dismissTurnedOn() },
        title = { Text(stringResource(R.string.vb_model_on_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {   // scrolls: the list of what was turned on is taller than a small screen at a large font
                Text(stringResource(R.string.vb_model_on_text), style = MaterialTheme.typography.bodyMedium)
                for (r in results) {
                    val row = ModelDependents.row(r.entry.key) ?: continue
                    var on by remember { mutableStateOf(prefs.getBoolean(r.entry.key, r.entry.default)) }
                    val wasOn = remember { on }   // at the time of the import: a switch the person flips here does not change what the line says
                    dev.vibeboard.settings.SwitchRow(checked = on, onCheckedChange = { on = it; prefs.edit { putBoolean(r.entry.key, it) } }) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(row.title), style = MaterialTheme.typography.bodyLarge)
                            val state = when (r.state) {
                                TurnOnState.TURNED_ON -> R.string.vb_model_on_state_on
                                TurnOnState.ALREADY -> R.string.vb_model_on_state_already
                                TurnOnState.USER_CHOICE -> if (wasOn) R.string.vb_model_on_state_already else R.string.vb_model_on_state_user   // set by the person: on, or off and left off
                            }
                            Text(stringResource(state) + " " + stringResource(row.where) + if (on && row.dormant(prefs)) " " + stringResource(R.string.vb_model_on_dormant) else "",
                                style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { import.dismissTurnedOn() }) { Text(stringResource(R.string.vb_model_on_keep)) } },
        dismissButton = { TextButton(onClick = { ModelDependents.undo(ctx); import.dismissTurnedOn() }) { Text(stringResource(R.string.vb_model_on_undo)) } },
    )
}

/**
 * The speed check's message for the model screen: null (say nothing) before a few hundred words and when the model answers in time often enough; else the share and the lighter option.
 * See [ModelSpeed] for the threshold.
 */
@Composable
fun speedNotice(installed: InstalledModel?): String? {
    if (installed == null) return null
    val c = ModelSpeed.current(ModelProfiles.activeIdentity)
    if (ModelSpeed.verdict(c.asked, c.inTime) != ModelSpeed.Verdict.SLOW) return null
    val a = rememberModelAdvice()
    val lighter = lighterThanInstalled(installed.sha256, installed.sizeBytes) ?: a.lighter?.takeIf { it.sha256 != installed.sha256 && (ModelProfiles.knownFile(installed.sha256, installed.sizeBytes)?.relativeCost ?: 0.0) > (it.relativeCost ?: 0.0) }
    return stringResource(R.string.vb_speed_slow, c.inTime, c.asked, (ModelSpeed.share(c.asked, c.inTime) * 100).toInt(), (ModelSpeed.MIN_IN_TIME_SHARE * 100).toInt()) + " " +
        if (lighter != null) stringResource(R.string.vb_speed_try_lighter, offerLine(lighter)) else stringResource(R.string.vb_speed_try_switch)
}

/** The speed check's message as a box on the model screen (a notice, not a settings row). */
@Composable
fun SpeedNoticeBox(text: String) {
    Column(
        Modifier.fillMaxWidth().padding(12.dp).clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.tertiaryContainer).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(stringResource(R.string.vb_speed_title), style = MaterialTheme.typography.titleMedium)
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}
