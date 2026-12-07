// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit

/**
 * What the settings remember about the language model that was installed: its name, size, SHA-256 and file name. A backup carries the settings but never the model file, so on a
 * new phone (or after a reinstall that restored the settings) the settings can still say which model the person had and ask for it again: [missing]. Only these four facts are
 * stored, never the file. The memory follows the installed model ([remember] on import, [sync] for a model imported before this existed, [forget] on a deliberate delete); [ACK]
 * is set when the person leaves the notice with "Later" or "Continue without a model", and cleared by the next import.
 */
object ModelMemo {
    const val NAME = "vb_model_last_name"
    const val SIZE = "vb_model_last_size"
    const val SHA = "vb_model_last_sha"
    const val FILE = "vb_model_last_file"
    const val ACK = "vb_model_restore_ack"

    /** what the person had: [name] (display name, else file name), [sizeBytes], and the [file] it came from when known */
    data class Notice(val name: String, val sizeBytes: Long, val file: String?)

    /** set at the end of a settings-file restore when it refers to a model that is not installed: the dialog that offers the import reads it */
    var restoreNotice by mutableStateOf<Notice?>(null)

    fun remember(prefs: SharedPreferences, m: InstalledModel, sourceName: String? = null) {
        val file = sourceName?.takeIf { it.isNotBlank() } ?: m.known?.fileName ?: ModelProfiles.knownFile(m.sha256, m.sizeBytes)?.fileName
        prefs.edit {
            putString(NAME, m.displayName ?: file ?: "")
            putLong(SIZE, m.sizeBytes)
            putString(SHA, m.sha256)
            if (file != null) putString(FILE, file) else remove(FILE)
            remove(ACK)
        }
    }

    fun forget(prefs: SharedPreferences) {
        if (prefs.contains(SHA) || prefs.contains(ACK)) prefs.edit { remove(NAME); remove(SIZE); remove(SHA); remove(FILE); remove(ACK) }
    }

    /** the installed model wins over what the settings say (a model imported before this memory existed, or one that differs from a restored one) */
    fun sync(prefs: SharedPreferences, installed: InstalledModel?) {
        if (installed != null && prefs.getString(SHA, null) != installed.sha256) remember(prefs, installed)
    }

    /** true while the settings remember a model, none is installed and the person has not left the notice */
    fun restoredMissing(prefs: SharedPreferences): Boolean = prefs.contains(SHA) && !prefs.getBoolean(ACK, false)

    /** the notice, or null when a model is installed, nothing is remembered, or the person left the notice */
    fun missing(prefs: SharedPreferences, modelInstalled: Boolean): Notice? {
        if (modelInstalled || !restoredMissing(prefs)) return null
        val file = prefs.getString(FILE, null)?.takeIf { it.isNotBlank() }
        val name = prefs.getString(NAME, null)?.takeIf { it.isNotBlank() } ?: file ?: return null
        return Notice(name, prefs.getLong(SIZE, 0L), file)
    }

    fun acknowledge(prefs: SharedPreferences) { if (prefs.contains(SHA)) prefs.edit { putBoolean(ACK, true) } }

    /** at the end of a settings-file restore: the dialog's notice (null when the model is installed, which then also becomes the remembered one) */
    fun afterRestore(prefs: SharedPreferences, installed: InstalledModel?) {
        if (prefs.contains(ACK)) prefs.edit { remove(ACK) }   // an acknowledgment that came inside the file belongs to the phone it was made on
        val n = missing(prefs, installed != null)
        if (installed != null) sync(prefs, installed)
        restoreNotice = n
    }
}
