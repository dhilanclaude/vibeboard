// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.ContactsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.vibeboard.personal.ImportWords
import dev.vibeboard.personal.VbPersonal
import helium314.keyboard.latin.R
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.getActivity
import helium314.keyboard.latin.utils.prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The display names of the contacts, read once for "Import words" (needs the contacts permission, asked for at that moment). Nothing else of a contact is read. */
object ContactNames {
    const val MAX = 5000
    fun read(ctx: Context): List<String> {
        val out = ArrayList<String>()
        try {
            ctx.contentResolver.query(ContactsContract.Contacts.CONTENT_URI, arrayOf(ContactsContract.Contacts.DISPLAY_NAME_PRIMARY), null, null, null)?.use { c ->
                while (c.moveToNext() && out.size < MAX) c.getString(0)?.let { out.add(it) }
            }
        } catch (_: Throwable) {}
        return out
    }
}

/** The text of a file the user picked (the system picker: no storage permission), at most about a megabyte of it; null if it cannot be read. */
private fun readPicked(ctx: Context, uri: Uri): String? = try {
    ctx.contentResolver.openInputStream(uri)?.use { s ->
        val bo = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        while (bo.size() < 1_000_000) { val n = s.read(buf); if (n < 0) break; bo.write(buf, 0, n) }
        String(bo.toByteArray(), Charsets.UTF_8)
    }
} catch (_: Throwable) { null }

private enum class Stage { SOURCES, TYPED, PREVIEW, DONE, LIST }

/**
 * "Import words" (Your data and privacy): a one-time import of the user's own words from the contacts, a text file or a typed list. Every source ends in the same preview
 * (words the keyboard already knows are marked and start unticked; any word can be unticked) before anything is saved, and the imported words can be seen and removed
 * here, one by one or all at once. The words are kept in the personal store, flagged as imported (private: see PersonalModel.importWord). Shown on this device only.
 */
@Composable
fun ImportWordsDialog(onClose: () -> Unit) {
    val ctx = LocalContext.current
    val app = ctx.applicationContext
    val scope = rememberCoroutineScope()
    // saved across a rotation (plain values only): the typed list, the stage and the counts. The preview and the list of imported words hold rows that are not saved, so they come back as the
    // source buttons (the typed text stays); everything else stays as it was.
    var stage by rememberSaveable(stateSaver = Saver<Stage, Stage>(save = { it }, restore = { if (it == Stage.PREVIEW || it == Stage.LIST) Stage.SOURCES else it })) { mutableStateOf(Stage.SOURCES) }
    var text by rememberSaveable { mutableStateOf("") }
    var parsed by remember { mutableStateOf<ImportWords.Parsed?>(null) }
    var rows by remember { mutableStateOf<List<ImportWords.Row>>(emptyList()) }
    var ticked by remember { mutableStateOf(setOf<String>()) }
    var message by rememberSaveable { mutableStateOf<String?>(null) }
    var doneCount by rememberSaveable { mutableStateOf(0) }
    var imported by remember { mutableStateOf<List<String>?>(null) }
    var askedForContacts by rememberSaveable { mutableStateOf(false) }
    var confirmAll by remember { mutableStateOf(false) }   // asks to remove all imported words, shown with the list: not saved with it
    val notReady = stringResource(R.string.vb_import_store_off)
    val denied = stringResource(R.string.vb_import_denied)
    val unreadable = stringResource(R.string.vb_import_file_failed)
    val nothing = stringResource(R.string.vb_import_none)

    fun toPreview(p: ImportWords.Parsed) {
        if (!VbPersonal.importReady()) { message = notReady; stage = Stage.SOURCES; return }
        if (p.words.isEmpty()) { message = nothing; return }
        scope.launch {
            val r = withContext(Dispatchers.IO) { p.words.map { ImportWords.Row(it, VbPersonal.knownForImport(it)) } }
            parsed = p; rows = r; ticked = r.filter { !it.known }.map { it.word }.toSet(); message = null; stage = Stage.PREVIEW
        }
    }
    fun readContacts() {
        scope.launch { toPreview(withContext(Dispatchers.IO) { ImportWords.parseNames(ContactNames.read(app)) }) }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted -> if (granted) readContacts() else message = denied }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val t = withContext(Dispatchers.IO) { readPicked(app, uri) }
            if (t == null) message = unreadable else toPreview(withContext(Dispatchers.Default) { ImportWords.parse(t) })
        }
    }
    fun contacts() {
        message = null
        if (androidx.core.content.ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED) readContacts()
        else { askedForContacts = true; permission.launch(Manifest.permission.READ_CONTACTS) }
    }
    fun openList() {
        imported = null; stage = Stage.LIST; message = null
        scope.launch { imported = withContext(Dispatchers.IO) { VbPersonal.listImported() } }
    }
    fun doImport() {
        val chosen = rows.filter { it.word in ticked }.map { it.word }
        if (chosen.isEmpty()) return
        VbPersonal.importWords(chosen) { n -> if (n < 0) message = notReady else { doneCount = n; stage = Stage.DONE } }
        // the contacts permission was asked for only for this: give it back unless the contacts dictionary uses it
        if (askedForContacts && Build.VERSION.SDK_INT >= 33 && !app.prefs().getBoolean(Settings.PREF_USE_CONTACTS, false))
            try { ctx.getActivity()?.revokeSelfPermissionOnKill(Manifest.permission.READ_CONTACTS) } catch (_: Throwable) {}
    }

    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(if (stage == Stage.LIST) R.string.vb_import_list_title else R.string.vb_import_words_title)) },
        text = {
            // The dialog's text slot does not scroll: on a small phone with a large font the four source buttons were cut off and could not be reached.
            // The stages with a list scroll the list itself (it takes the room that is left); the others scroll as a whole.
            val listStage = stage == Stage.PREVIEW || (stage == Stage.LIST && !imported.isNullOrEmpty())
            val scroll = rememberScrollState()
            Column(if (listStage) Modifier else Modifier.verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                when (stage) {
                    Stage.SOURCES -> {
                        Text(stringResource(R.string.vb_import_intro), style = MaterialTheme.typography.bodySmall)
                        OutlinedButton(onClick = { contacts() }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.vb_import_from_contacts)) }
                        OutlinedButton(onClick = { message = null; picker.launch(arrayOf("text/*", "application/csv", "application/octet-stream")) }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.vb_import_from_file)) }
                        OutlinedButton(onClick = { message = null; stage = Stage.TYPED }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.vb_import_from_typed)) }
                        OutlinedButton(onClick = { openList() }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.vb_import_see)) }
                    }
                    Stage.TYPED -> {
                        OutlinedTextField(value = text, onValueChange = { text = it }, modifier = Modifier.fillMaxWidth().heightIn(min = 140.dp, max = 260.dp),
                            label = { Text(stringResource(R.string.vb_import_typed_hint)) })
                    }
                    Stage.PREVIEW -> {
                        val p = parsed
                        Text(stringResource(R.string.vb_import_preview_summary, rows.size, rows.count { it.known }), style = MaterialTheme.typography.bodySmall)
                        if (p != null && (p.skipped > 0 || p.duplicates > 0)) Text(stringResource(R.string.vb_import_skipped, p.skipped, p.duplicates), style = MaterialTheme.typography.bodySmall)
                        if (p != null && p.cut) Text(stringResource(R.string.vb_import_cut, ImportWords.MAX_WORDS), style = MaterialTheme.typography.bodySmall)
                        Row {
                            TextButton(onClick = { ticked = rows.map { it.word }.toSet() }) { Text(stringResource(R.string.vb_import_all)) }
                            TextButton(onClick = { ticked = emptySet() }) { Text(stringResource(R.string.vb_import_none_button)) }
                        }
                        LazyColumn(Modifier.weight(1f, fill = false).heightIn(max = 300.dp)) {
                            items(rows, key = { it.word }) { r ->
                                dev.vibeboard.settings.CheckboxRow(checked = r.word in ticked, onCheckedChange = { on -> ticked = if (on) ticked + r.word else ticked - r.word }) {
                                    Text(r.word, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                                    if (r.known) Text(stringResource(R.string.vb_import_known), style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                    Stage.DONE -> Text(stringResource(R.string.vb_import_done, doneCount))
                    Stage.LIST -> {
                        val l = imported
                        when {
                            l == null -> Text(stringResource(R.string.vb_learned_list_loading))
                            l.isEmpty() -> Text(stringResource(R.string.vb_import_list_empty))
                            else -> {
                                Text(stringResource(R.string.vb_import_list_count, l.size), style = MaterialTheme.typography.bodySmall)
                                LazyColumn(Modifier.weight(1f, fill = false).heightIn(max = 320.dp)) {
                                    items(l, key = { it }) { w ->
                                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                            Text(w, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                                            TextButton(onClick = { VbPersonal.removeImported(listOf(w)); imported = imported?.filter { it != w } }) { Text(stringResource(R.string.vb_import_remove)) }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                message?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp)) }
            }
        },
        confirmButton = {
            when (stage) {
                Stage.SOURCES, Stage.DONE -> TextButton(onClick = onClose) { Text(stringResource(R.string.vb_import_close)) }
                Stage.TYPED -> TextButton(onClick = { scope.launch { toPreview(withContext(Dispatchers.Default) { ImportWords.parse(text) }) } }, enabled = text.isNotBlank()) { Text(stringResource(R.string.vb_import_preview)) }
                Stage.PREVIEW -> TextButton(onClick = { doImport() }, enabled = ticked.isNotEmpty()) { Text(stringResource(R.string.vb_import_do, ticked.size)) }
                Stage.LIST -> TextButton(onClick = onClose) { Text(stringResource(R.string.vb_import_close)) }
            }
        },
        dismissButton = {
            when (stage) {
                Stage.SOURCES, Stage.DONE -> {}
                Stage.TYPED, Stage.PREVIEW -> TextButton(onClick = { message = null; stage = if (stage == Stage.PREVIEW && text.isBlank()) Stage.SOURCES else if (stage == Stage.PREVIEW) Stage.TYPED else Stage.SOURCES }) { Text(stringResource(R.string.vb_import_back)) }
                Stage.LIST -> Row {
                    if (!imported.isNullOrEmpty()) TextButton(onClick = { confirmAll = true }) { Text(stringResource(R.string.vb_import_remove_all)) }
                    TextButton(onClick = { message = null; stage = Stage.SOURCES }) { Text(stringResource(R.string.vb_import_back)) }
                }
            }
        },
    )
    if (confirmAll) AlertDialog(
        onDismissRequest = { confirmAll = false },
        text = { Text(stringResource(R.string.vb_import_remove_all_confirm, imported?.size ?: 0)) },
        confirmButton = { TextButton(onClick = { VbPersonal.removeAllImported(); imported = emptyList(); confirmAll = false }) { Text(stringResource(R.string.vb_import_remove_all)) } },
        dismissButton = { TextButton(onClick = { confirmAll = false }) { Text(stringResource(android.R.string.cancel)) } },
    )
}
