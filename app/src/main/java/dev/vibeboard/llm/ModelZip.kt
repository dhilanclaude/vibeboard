// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

import android.content.Context
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import helium314.keyboard.latin.R
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream

/**
 * The language model inside the user's own backup file (an option when the file is made, off by default). The model is the LAST entry of the zip, after the settings, so that
 * the settings it is checked against are already restored when it is read. On restore it goes through the same import as a picked file ([ModelStore.stage]: the GGUF magic and
 * header guards, the SHA-256) and is installed only when its SHA-256 is the one the restored settings remember ([ModelMemo.SHA]). That hash only tells that the file is intact (the file's own hash equals it); it never makes the model verified: [InstalledModel.verified] comes from the built-in list of known models alone, so a model the list does not know installs as unverified, a label like for a picked file. A damaged, cut-off or different model is
 * dropped, the rest of the file restores, and the missing-model notice says so.
 */
object ModelZip {
    const val ENTRY = "vb_model/model.gguf"

    /** a zip entry must not close the zip when the import is done with it */
    private class NonClosing(s: InputStream) : FilterInputStream(s) { override fun close() {} }

    private fun tmpDir(ctx: Context) = File(ctx.applicationContext.noBackupFilesDir, "restore-model")

    /** the staged model read from [zip] (positioned at [ENTRY]), or null when it is damaged, not a GGUF file, does not fit, or is not the model the settings name ([expectedSha]) */
    fun stage(ctx: Context, zip: InputStream, expectedSha: String?): StagedModel? {
        val store = ModelStore(tmpDir(ctx))
        val r = try { store.stage({ NonClosing(zip) }, null, null) } catch (_: Throwable) { return null }
        val staged = when (r) { is ImportResult.Verified -> r.staged; is ImportResult.Unknown -> r.staged; else -> return null }
        if (expectedSha == null || !staged.sha256.equals(expectedSha, true)) { store.discard(staged); return null }
        return staged
    }

    /** installs [staged] as the model of this phone (replacing one that is there, like any import) and tells the runtime */
    fun install(ctx: Context, staged: StagedModel): InstalledModel? {
        val app = ctx.applicationContext
        val m = try { LlmRuntime.storeFor(app).install(staged) } catch (_: Throwable) { null }
        LlmRuntime.modelChanged(app)
        return m
    }

    fun cleanup(ctx: Context) { try { tmpDir(ctx).deleteRecursively() } catch (_: Throwable) {} }
}

/** "Include the language model (adds about N MB)" in the backup dialog; nothing when no model is installed. */
@Composable
fun BackupModelOption(checked: Boolean, onChange: (Boolean) -> Unit) {
    val ctx = LocalContext.current
    val m = remember { LlmRuntime.installedModel(ctx) } ?: return
    Row(Modifier.padding(top = 12.dp).toggleable(value = checked, role = Role.Checkbox, onValueChange = onChange), verticalAlignment = Alignment.CenterVertically) {   // the whole line toggles, not only the box
        Checkbox(checked = checked, onCheckedChange = null)
        Text(stringResource(R.string.vb_backup_with_model, mb(m.sizeBytes)))
    }
}
