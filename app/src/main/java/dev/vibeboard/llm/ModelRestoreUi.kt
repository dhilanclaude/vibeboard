// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import helium314.keyboard.latin.R
import helium314.keyboard.settings.filePicker

/** The sentence about the model the settings remember: its name and size, and the file it came from when known. */
@Composable
fun restoreNoticeText(n: ModelMemo.Notice): String {
    val what = if (n.sizeBytes > 0) "${n.name} (${mb(n.sizeBytes)})" else n.name
    return stringResource(R.string.vb_model_restore_text, what) + (n.file?.let { " " + stringResource(R.string.vb_model_restore_file, it) } ?: "")
}

/** The card at the top of the main settings screen after settings were restored without the model they refer to; [onLater] leaves it for good. */
@Composable
fun ModelRestoreCard(n: ModelMemo.Notice, import: ModelImport, onLater: () -> Unit) {
    val picker = filePicker { uri -> import.start(uri) }
    Column(
        Modifier.fillMaxWidth().padding(12.dp).clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.errorContainer).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(stringResource(R.string.vb_model_restore_title), style = MaterialTheme.typography.titleMedium)
        Text(restoreNoticeText(n), style = MaterialTheme.typography.bodyMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = { if (!import.busy) picker.launch(pickModelIntent) }) {
                Text(import.copiedBytes?.let { stringResource(R.string.vb_llm_copying, mb(it)) } ?: stringResource(R.string.vb_model_restore_import))
            }
            TextButton(onClick = onLater) { Text(stringResource(R.string.vb_model_restore_later)) }
        }
    }
}

/** The dialog at the end of a settings-file restore that refers to a model that is not installed ([ModelMemo.restoreNotice]). */
@Composable
fun ModelRestoreDialog() {
    ModelMemo.restoreNotice?.let { n -> RestoreDialogBody(n) }
}

@Composable
private fun RestoreDialogBody(n: ModelMemo.Notice) {
    var started by remember { mutableStateOf(false) }
    val import = rememberLiveImport()
    val picker = filePicker { uri -> started = true; import.start(uri) }
    if (!started) AlertDialog(
        onDismissRequest = { ModelMemo.restoreNotice = null },
        title = { Text(stringResource(R.string.vb_model_restore_title)) },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) { Text(restoreNoticeText(n)) } },   // scrolls: a long notice must not hide the buttons on a small screen with a large font
        confirmButton = { TextButton(onClick = { picker.launch(pickModelIntent) }) { Text(stringResource(R.string.vb_model_restore_import)) } },
        dismissButton = { TextButton(onClick = { ModelMemo.restoreNotice = null }) { Text(stringResource(R.string.vb_model_restore_later)) } },
    )
    ModelImportDialogs(import)   // stays composed after the pick, so the import's own dialogs (failure, "use anyway", what was turned on) still show
}
