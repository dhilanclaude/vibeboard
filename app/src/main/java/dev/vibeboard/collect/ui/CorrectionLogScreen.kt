// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect.ui

import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import dev.vibeboard.collect.CorrLog
import dev.vibeboard.collect.CorrLogStore
import dev.vibeboard.collect.CorrReview
import dev.vibeboard.collect.CorrRow
import dev.vibeboard.collect.TaughtOutcome
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.personal.VbPersonal
import dev.vibeboard.typing.CorrStore
import dev.vibeboard.typing.LearnedCorrections
import helium314.keyboard.latin.R
import helium314.keyboard.settings.SearchSettingsScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Debug: the correction log (see [CorrLog]) as a review screen: a summary of who gave the final word over the entries shown, one row per entry (newest
 * first) that explains itself (the words before it, the typed string, what each corrector would have made of it marked right or wrong against the final
 * word, what acted and what the user did), two filters, export to a file the user picks, and clear. A tap on an entry opens what can be taught about it
 * ([CorrTeach]): never make this correction, it should have been another word, keep the word as typed, the final text was right; each can be undone.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CorrectionLogScreen(onClickBack: () -> Unit) {
    val ctx = LocalContext.current
    remember { VbCollect.init(ctx); CorrStore.init(ctx); VbPersonal.init(ctx) } // the settings can be opened before the keyboard has ever been shown
    var reload by remember { mutableIntStateOf(0) }
    var onlyDisagree by remember { mutableStateOf(false) }
    var onlyWrong by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    var openKey by remember { mutableStateOf<String?>(null) }
    val read by produceState<CorrLogStore.Read?>(null, reload) {
        value = withContext(Dispatchers.IO) { try { VbCollect.corrLogStore()?.readAll() } catch (_: Throwable) { null } }
    }
    val items = remember(read) { read?.entries?.let { CorrReview.items(it) } ?: emptyList() }
    val shown = remember(items, onlyDisagree, onlyWrong) { items.filter { (!onlyDisagree || it.row.disagree) && (!onlyWrong || it.row.wrong) } }
    val summary = remember(shown) { CorrReview.summary(shown) }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/x-ndjson")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        Thread {
            val ok = try {
                val r = VbCollect.corrLogStore()?.readAll()
                r != null && ctx.contentResolver.openOutputStream(uri)?.bufferedWriter()?.use { w ->
                    val (lines, taught) = CorrReview.exportLines(r.entries)
                    w.write(CorrLog.exportHeader(lines.size, r.untouched, r.unreadable, taught)); w.write("\n")
                    for (e in lines) { w.write(e); w.write("\n") }
                } != null
            } catch (_: Throwable) { false }
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                Toast.makeText(ctx, if (ok) R.string.vb_data_exported else R.string.vb_data_export_failed, Toast.LENGTH_LONG).show()
            }
        }.start()
    }
    SearchSettingsScreen(onClickBack = onClickBack, title = stringResource(R.string.vb_corrlog_title), settings = emptyList()) {
        Scaffold(contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)) { innerPadding ->
            LazyColumn(Modifier.padding(innerPadding)) {
                item {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                        val r = read
                        val cost = VbCollect.corrLogCost()
                        Text(
                            when {
                                r == null -> stringResource(R.string.vb_corrlog_loading)
                                r.problem == CorrLogStore.Problem.LOCKED -> stringResource(R.string.vb_corrlog_locked)
                                r.problem == CorrLogStore.Problem.UNREADABLE -> stringResource(R.string.vb_corrlog_unreadable)
                                else -> stringResource(R.string.vb_corrlog_counts, items.size, r.untouched, shown.size)
                            } + if (cost != null && cost.builds > 0) "\n" + stringResource(R.string.vb_corrlog_cost,
                                String.format(java.util.Locale.ROOT, "%.0f", cost.buildUs), String.format(java.util.Locale.ROOT, "%.0f", cost.appendUs), cost.appends, cost.failures, String.format(java.util.Locale.ROOT, "%.1f", cost.keyMs)) else "",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        if (r != null && r.problem == CorrLogStore.Problem.NONE) SummaryBlock(summary)
                        Text(stringResource(R.string.vb_corrlog_legend), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
                    }
                    FilterRow(stringResource(R.string.vb_corrlog_filter_disagree), onlyDisagree) { onlyDisagree = it }
                    FilterRow(stringResource(R.string.vb_corrlog_filter_wrong), onlyWrong) { onlyWrong = it }
                    FlowRow(Modifier.padding(horizontal = 8.dp)) {   // wraps on a narrow phone
                        TextButton(onClick = { exportLauncher.launch("vibeboard-corrections.jsonl") }, modifier = helium314.keyboard.settings.jumpModifier(stringResource(R.string.vb_corrlog_export))) { Text(stringResource(R.string.vb_corrlog_export)) }
                        TextButton(onClick = { confirmClear = true }, modifier = helium314.keyboard.settings.jumpModifier(stringResource(R.string.vb_corrlog_clear))) { Text(stringResource(R.string.vb_corrlog_clear)) }
                        TextButton(onClick = { reload++ }) { Text(stringResource(R.string.vb_corrlog_reload)) }
                    }
                    HorizontalDivider()
                }
                items(shown) { item -> EntryRow(item) { openKey = item.row.key }; HorizontalDivider() }
            }
        }
    }
    val open = openKey?.let { k -> items.firstOrNull { it.row.key == k } }
    if (open != null) TeachDialog(open, onDismiss = { openKey = null }, onChanged = { reload++ })
    if (confirmClear)
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            text = { Text(stringResource(R.string.vb_corrlog_clear_confirm)) },
            confirmButton = { TextButton(onClick = {
                confirmClear = false
                VbCollect.corrLogTask { VbCollect.corrLogStore()?.clear(); android.os.Handler(android.os.Looper.getMainLooper()).post { reload++ } }
            }) { Text(stringResource(android.R.string.ok)) } },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text(stringResource(android.R.string.cancel)) } },
        )
}

@Composable
private fun SummaryBlock(s: CorrReview.Summary) {
    Column(Modifier.padding(top = 6.dp)) {
        Text(stringResource(R.string.vb_corrlog_sum_judged, s.entries, s.judged, s.taught), style = MaterialTheme.typography.bodyMedium)
        if (s.judged > 0) {
            Text(stringResource(R.string.vb_corrlog_sum_matched, s.matched[0], s.matched[1], s.matched[2]), style = MaterialTheme.typography.bodyMedium)
            Text(stringResource(R.string.vb_corrlog_sum_alone, s.alone[0], s.alone[1], s.alone[2]), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
internal fun FilterRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    dev.vibeboard.settings.CheckboxRow(checked = checked, onCheckedChange = onChange, modifier = Modifier.padding(horizontal = 8.dp)) {
        Text(label, style = MaterialTheme.typography.bodyMedium)
    }
}

private val RIGHT = Color(0xFF2E7D32)

@Composable
private fun whoName(w: CorrReview.Who) = stringResource(when (w) {
    CorrReview.Who.HELIBOARD -> R.string.vb_corrlog_who_heliboard
    CorrReview.Who.DECODER -> R.string.vb_corrlog_who_decoder
    CorrReview.Who.MODEL -> R.string.vb_corrlog_who_model
})

@Composable
private fun liveName(live: String) = stringResource(when (live) {
    "decoder" -> R.string.vb_corrlog_who_decoder
    "decoder+model" -> R.string.vb_corrlog_who_model
    else -> R.string.vb_corrlog_who_heliboard
})

/** "… previous words [typed] → final": the words before it, the typed string in brackets, the final word (taught or logged) */
@Composable
private fun ContextLine(i: CorrReview.Item) {
    val r = i.row
    val fin = i.finalWord
    val taughtSuffix = stringResource(R.string.vb_corrlog_taught_suffix)
    val dim = MaterialTheme.colorScheme.onSurfaceVariant
    Text(buildAnnotatedString {
        withStyle(SpanStyle(color = dim)) { append("… "); if (r.prev.isNotEmpty()) append(r.prev.joinToString(" ") + " ") }
        withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append("[" + r.typed + "]") }
        append("  →  ")
        withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(fin ?: "?") }
        if (i.mark != null && i.mark.label != TaughtOutcome.NONE) withStyle(SpanStyle(color = dim)) { append(" $taughtSuffix") }
    }, style = MaterialTheme.typography.bodyLarge)
}

/** one labeled chip per corrector: what it would have put in the text, ✓ / ✗ against the final word */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CorrectorChips(i: CorrReview.Item) {
    val r = i.row
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(top = 2.dp)) {
        for (w in CorrReview.Who.values()) {
            val out = CorrReview.outputOf(r, w)
            val word = when {
                w == CorrReview.Who.DECODER && r.decoder == null -> stringResource(R.string.vb_corrlog_as_heliboard)
                w == CorrReview.Who.MODEL && r.decoderModel == null -> stringResource(R.string.vb_corrlog_as_decoder)
                out == null -> "?"
                dev.vibeboard.collect.CorrEntries.norm(out) == dev.vibeboard.collect.CorrEntries.norm(r.typed) -> stringResource(R.string.vb_corrlog_no_change)
                else -> out
            }
            val m = CorrReview.matches(i, w)
            val color = when (m) { true -> RIGHT; false -> MaterialTheme.colorScheme.error; null -> MaterialTheme.colorScheme.onSurfaceVariant }
            val who = whoName(w)
            val verdict = when (m) { true -> stringResource(R.string.vb_corrlog_chip_right); false -> stringResource(R.string.vb_corrlog_chip_wrong); null -> null }
            val spoken = who + ": " + word + (if (verdict != null) ", $verdict" else "")   // the glyph below is read as "check mark" / "multiplication x"
            Surface(shape = RoundedCornerShape(6.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
                Text(who + ": " + word + when (m) { true -> " ✓"; false -> " ✗"; null -> "" },
                    color = color, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp).semantics { contentDescription = spoken })
            }
        }
    }
}

/** what acted and what the user did afterwards, in words; then the learned correction, the split, the time */
@Composable
private fun storyOf(r: CorrRow): String {
    val parts = ArrayList<String>(5)
    val who = if (r.learned?.startsWith("learned automatic") == true) stringResource(R.string.vb_corrlog_learned_auto) else liveName(r.live)
    if (r.committed != null) parts.add(if (r.corrected) stringResource(R.string.vb_corrlog_acted_changed, who, r.committed) else stringResource(R.string.vb_corrlog_acted_left, who))
    parts.add(when (r.how) {
        "kept" -> stringResource(R.string.vb_corrlog_how_kept)
        "restored" -> stringResource(R.string.vb_corrlog_how_restored)
        "picked" -> stringResource(R.string.vb_corrlog_how_picked, r.kept ?: "?")
        "retyped" -> stringResource(R.string.vb_corrlog_how_retyped, r.kept ?: "?")
        "edited" -> stringResource(R.string.vb_corrlog_how_edited)
        "deleted" -> stringResource(R.string.vb_corrlog_how_deleted)
        else -> r.how
    })
    if (r.learned?.startsWith("learned offered") == true) parts.add(stringResource(R.string.vb_corrlog_learned_offered))
    if (r.spaceSplit) parts.add(stringResource(R.string.vb_corrlog_space_split))
    parts.add(r.time.replace('T', ' ').removeSuffix("Z") + " UTC")
    return parts.joinToString(" · ")
}

@Composable
private fun taughtLine(i: CorrReview.Item): String? {
    val m = i.mark ?: return null
    if (m.empty) return null
    val parts = ArrayList<String>(2)
    if (m.wrong) parts.add(stringResource(R.string.vb_corrlog_taught_wrong, i.row.typed, i.row.committed ?: "?"))
    when (m.label) {
        TaughtOutcome.SHOULD -> parts.add(stringResource(R.string.vb_corrlog_taught_should, m.final ?: "?"))
        TaughtOutcome.KEEP -> parts.add(stringResource(R.string.vb_corrlog_taught_keep))
        TaughtOutcome.RIGHT -> parts.add(stringResource(R.string.vb_corrlog_taught_right))
    }
    return stringResource(R.string.vb_corrlog_taught, parts.joinToString(" · "))
}

@Composable
private fun EntryBody(i: CorrReview.Item) {
    ContextLine(i)
    CorrectorChips(i)
    Text(storyOf(i.row), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp))
    taughtLine(i)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
}

@Composable
private fun EntryRow(i: CorrReview.Item, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 6.dp)) { EntryBody(i) }
}

/** What can be taught about one entry ([CorrTeach]); every action runs on the log's background thread and reloads the list. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TeachDialog(i: CorrReview.Item, onDismiss: () -> Unit, onChanged: () -> Unit) {
    val ctx = LocalContext.current
    val r = i.row
    val m = i.mark
    var other by remember(r.key) { mutableStateOf("") }
    var askKeep by remember(r.key) { mutableStateOf(false) }
    val failed = stringResource(R.string.vb_review_failed)
    fun act(block: (CorrLogStore?) -> Any?) {
        VbCollect.corrLogTask {
            val res = block(VbCollect.corrLogStore())
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                if (res == null) Toast.makeText(ctx, failed, Toast.LENGTH_LONG).show()
                onChanged()
            }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.vb_review_done)) } },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                EntryBody(i)
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                // (a) never make this correction
                if (r.corrected) {
                    if (m?.wrong == true && LearnedCorrections.isBlocked(r.typed, r.committed!!))
                        TextButton(onClick = { act { CorrTeach.undoWrong(it, i) } }) { Text(stringResource(R.string.vb_review_wrong_undo, r.typed, r.committed)) }
                    else TextButton(onClick = { act { CorrTeach.wrong(it, i) } }) { Text(stringResource(R.string.vb_review_wrong, r.typed, r.committed!!)) }
                }
                // (b) it should have been …
                Text(stringResource(R.string.vb_review_should), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 4.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (c in CorrReview.choices(i)) OutlinedButton(onClick = { act { CorrTeach.should(it, i, c) } }) { Text(c) }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(value = other, onValueChange = { other = it.take(32) }, singleLine = true, modifier = Modifier.weight(1f),
                        label = { Text(stringResource(R.string.vb_review_should_hint)) })
                    TextButton(onClick = { val w = other; act { CorrTeach.should(it, i, w) } }, enabled = other.isNotBlank()) { Text(stringResource(R.string.vb_review_teach)) }
                }
                // (c) keep as typed, (d) the final text was right
                if (m?.label != TaughtOutcome.KEEP) TextButton(onClick = { askKeep = true }) { Text(stringResource(R.string.vb_review_keep, r.typed)) }
                if (r.kept != null && m?.label != TaughtOutcome.RIGHT) TextButton(onClick = { act { CorrTeach.right(it, i) } }) { Text(stringResource(R.string.vb_review_right)) }
                if (m != null && m.label != TaughtOutcome.NONE) TextButton(onClick = { act { CorrTeach.undoLabel(it, i) } }) { Text(stringResource(R.string.vb_review_undo_label)) }
            }
        },
    )
    if (askKeep)
        AlertDialog(
            onDismissRequest = { askKeep = false },
            text = { Text(stringResource(R.string.vb_review_keep_confirm, r.typed)) },
            confirmButton = { TextButton(onClick = { askKeep = false; act { CorrTeach.keep(it, i, addToWords = true) } }) { Text(stringResource(R.string.vb_review_keep_add)) } },
            dismissButton = { TextButton(onClick = { askKeep = false; act { CorrTeach.keep(it, i, addToWords = false) } }) { Text(stringResource(R.string.vb_review_keep_only)) } },
        )
}
