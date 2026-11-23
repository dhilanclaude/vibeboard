// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect.ui

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.vibeboard.collect.CorrLog
import dev.vibeboard.collect.CorrLogStore
import dev.vibeboard.collect.CorrRow
import dev.vibeboard.collect.VbCollect
import helium314.keyboard.latin.R
import helium314.keyboard.settings.SearchSettingsScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Debug: the correction log (see [CorrLog]): one row per entry, newest first, two filters, export to a file the user picks, and clear. */
@Composable
fun CorrectionLogScreen(onClickBack: () -> Unit) {
    val ctx = LocalContext.current
    remember { VbCollect.init(ctx) } // the settings can be opened before the keyboard has ever been shown
    var reload by remember { mutableIntStateOf(0) }
    var onlyDisagree by remember { mutableStateOf(false) }
    var onlyWrong by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    val read by produceState<CorrLogStore.Read?>(null, reload) {
        value = withContext(Dispatchers.IO) { try { VbCollect.corrLogStore()?.readAll() } catch (_: Throwable) { null } }
    }
    val rows = remember(read) { read?.entries?.asReversed()?.mapNotNull { CorrRow.parse(it) } ?: emptyList() }
    val shown = remember(rows, onlyDisagree, onlyWrong) { rows.filter { (!onlyDisagree || it.disagree) && (!onlyWrong || it.wrong) } }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/x-ndjson")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        Thread {
            val ok = try {
                val r = VbCollect.corrLogStore()?.readAll()
                r != null && ctx.contentResolver.openOutputStream(uri)?.bufferedWriter()?.use { w ->
                    w.write(CorrLog.exportHeader(r.entries.size, r.untouched, r.unreadable)); w.write("\n")
                    for (e in r.entries) { w.write(e); w.write("\n") }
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
                                else -> stringResource(R.string.vb_corrlog_counts, r.entries.size, r.untouched, shown.size)
                            } + if (cost != null && cost.builds > 0) "\n" + stringResource(R.string.vb_corrlog_cost,
                                String.format(java.util.Locale.ROOT, "%.0f", cost.buildUs), String.format(java.util.Locale.ROOT, "%.0f", cost.appendUs), cost.appends, cost.failures, String.format(java.util.Locale.ROOT, "%.1f", cost.keyMs)) else "",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(stringResource(R.string.vb_corrlog_legend), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
                    }
                    FilterRow(stringResource(R.string.vb_corrlog_filter_disagree), onlyDisagree) { onlyDisagree = it }
                    FilterRow(stringResource(R.string.vb_corrlog_filter_wrong), onlyWrong) { onlyWrong = it }
                    Row(Modifier.padding(horizontal = 8.dp)) {
                        TextButton(onClick = { exportLauncher.launch("vibeboard-corrections.jsonl") }) { Text(stringResource(R.string.vb_corrlog_export)) }
                        TextButton(onClick = { confirmClear = true }) { Text(stringResource(R.string.vb_corrlog_clear)) }
                        TextButton(onClick = { reload++ }) { Text(stringResource(R.string.vb_corrlog_reload)) }
                    }
                    HorizontalDivider()
                }
                items(shown) { row -> EntryRow(row); HorizontalDivider() }
            }
        }
    }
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
private fun FilterRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = checked, onCheckedChange = onChange)
        Text(label, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun EntryRow(r: CorrRow) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        Text(r.headline(), style = MaterialTheme.typography.bodyLarge)
        Text(r.details(), style = MaterialTheme.typography.bodySmall)
    }
}
