// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect.ui

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import dev.vibeboard.collect.LearnedBackup
import dev.vibeboard.collect.VbCollect
import helium314.keyboard.latin.R
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.settings.preferences.Preference
import helium314.keyboard.settings.preferences.SwitchPreference

private const val MIN_PASSPHRASE = 8

/**
 * The learned-data backup on the Vibeboard data screen: the switch for the Android backup copy and the two buttons of the
 * passphrase file (make, restore). The passphrase lives only in the dialog while it is typed and in the thread that uses it.
 */
@Composable
fun BackupControls() {
    val ctx = LocalContext.current
    var askMake by remember { mutableStateOf(false) }
    var askRestore by remember { mutableStateOf<Uri?>(null) }
    var makePass by remember { mutableStateOf<CharArray?>(null) }

    fun say(r: Int) = Toast.makeText(ctx, r, Toast.LENGTH_LONG).show()
    fun onMain(block: () -> Unit) { android.os.Handler(android.os.Looper.getMainLooper()).post(block) }

    val saveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val pass = makePass; makePass = null
        if (uri == null || pass == null) { pass?.fill(' '); return@rememberLauncherForActivityResult }
        Thread {
            val (bytes, result) = VbCollect.backupFile(pass)
            pass.fill(' ')
            val ok = bytes != null && try { ctx.contentResolver.openOutputStream(uri)?.use { it.write(bytes) } != null } catch (_: Throwable) { false }
            onMain { say(when { ok -> R.string.vb_backup_done; result == VbCollect.BackupResult.NOT_READY -> R.string.vb_backup_not_ready; else -> R.string.vb_backup_failed }) }
        }.start()
    }
    val openLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) askRestore = uri }

    SwitchPreference(stringResource(R.string.vb_backup_title), key = LearnedBackup.PREF, default = LearnedBackup.DEFAULT,
        description = stringResource(R.string.vb_backup_summary))
    Preference(name = stringResource(R.string.vb_backup_file_make), description = stringResource(R.string.vb_backup_file_make_summary), onClick = { askMake = true })
    Preference(name = stringResource(R.string.vb_backup_file_restore), description = stringResource(R.string.vb_backup_file_restore_summary),
        onClick = { openLauncher.launch(arrayOf("*/*")) })

    if (askMake)
        PassphraseDialog(confirm = true, onCancel = { askMake = false }) { pass ->
            askMake = false
            makePass = pass
            saveLauncher.launch("vibeboard-learned.vbbackup")
        }
    askRestore?.let { uri ->
        PassphraseDialog(confirm = false, onCancel = { askRestore = null }) { pass ->
            askRestore = null
            Thread {
                val result = try {
                    val bytes = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    if (bytes == null || bytes.size > 64 * 1024 * 1024) VbCollect.BackupResult.DAMAGED else VbCollect.importBackupFile(bytes, pass)
                } catch (_: Throwable) { VbCollect.BackupResult.FAILED }
                pass.fill(' ')
                onMain {
                    say(when (result) {
                        VbCollect.BackupResult.OK -> R.string.vb_backup_imported
                        VbCollect.BackupResult.NOT_READY -> R.string.vb_backup_not_ready
                        VbCollect.BackupResult.DAMAGED -> R.string.vb_backup_damaged
                        VbCollect.BackupResult.WRONG_PASSPHRASE -> R.string.vb_backup_wrong
                        VbCollect.BackupResult.FAILED -> R.string.vb_backup_failed
                    })
                }
            }.start()
        }
    }
}

@Composable
private fun PassphraseDialog(confirm: Boolean, onCancel: () -> Unit, onOk: (CharArray) -> Unit) {
    var a by remember { mutableStateOf("") }
    var b by remember { mutableStateOf("") }
    val valid = a.length >= MIN_PASSPHRASE && (!confirm || a == b)
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(stringResource(R.string.vb_backup_pass_title)) },
        text = {
            Column {
                if (confirm) Text(stringResource(R.string.vb_backup_pass_hint), style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(a, { a = it }, singleLine = true, visualTransformation = PasswordVisualTransformation(),
                    label = { Text(stringResource(R.string.vb_backup_pass_title)) })
                if (confirm) OutlinedTextField(b, { b = it }, singleLine = true, visualTransformation = PasswordVisualTransformation(),
                    label = { Text(stringResource(R.string.vb_backup_pass_again)) })
            }
        },
        confirmButton = { TextButton(enabled = valid, onClick = { onOk(a.toCharArray()) }) { Text(stringResource(android.R.string.ok)) } },
        dismissButton = { TextButton(onClick = onCancel) { Text(stringResource(android.R.string.cancel)) } },
    )
}

/** The setup wizard's paragraph about learned data, with the switch (off by default) right there. */
@Composable
fun BackupSetupRow(background: Color) {
    val ctx = LocalContext.current
    val prefs = ctx.prefs()
    var on by remember { mutableStateOf(prefs.getBoolean(LearnedBackup.PREF, LearnedBackup.DEFAULT)) }
    Spacer(Modifier.height(4.dp))
    Column(Modifier.fillMaxWidth().background(background).padding(16.dp)) {
        Text(stringResource(R.string.vb_backup_setup_title))
        Text(stringResource(R.string.vb_backup_setup_text), style = MaterialTheme.typography.bodyLarge)
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.vb_backup_title), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            Switch(checked = on, onCheckedChange = { on = it; prefs.edit { putBoolean(LearnedBackup.PREF, it) } })
        }
    }
}
