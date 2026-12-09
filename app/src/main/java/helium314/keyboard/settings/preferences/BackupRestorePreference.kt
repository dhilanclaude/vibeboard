// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.settings.preferences

import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Looper
import android.widget.Toast
import androidx.compose.foundation.verticalScroll
import androidx.activity.compose.ManagedActivityResultLauncher
import androidx.activity.result.ActivityResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import helium314.keyboard.dictionarypack.DictionaryPackConstants
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.keyboard.emoji.SupportedEmojis
import helium314.keyboard.latin.R
import helium314.keyboard.latin.common.FileUtils
import helium314.keyboard.latin.database.Database
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.DeviceProtectedUtils
import helium314.keyboard.latin.utils.ExecutorUtils
import helium314.keyboard.latin.utils.LayoutUtilsCustom
import helium314.keyboard.latin.utils.Log
import helium314.keyboard.latin.utils.SubtypeSettings
import helium314.keyboard.latin.utils.getActivity
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.latin.utils.protectedPrefs
import helium314.keyboard.settings.Setting
import helium314.keyboard.settings.SettingsActivity
import helium314.keyboard.settings.dialogs.ConfirmationDialog
import helium314.keyboard.settings.dialogs.InfoDialog
import helium314.keyboard.settings.filePicker
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileInputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import androidx.core.content.edit
import helium314.keyboard.latin.checkVersionUpgrade
import helium314.keyboard.latin.transferOldPinnedClips
import helium314.keyboard.latin.utils.IntentUtils

@Composable
fun BackupRestorePreference(setting: Setting) {
    var showDialog by rememberSaveable { mutableStateOf(false) }
    val ctx = LocalContext.current
    var error: String? by rememberSaveable { mutableStateOf(null) }
    var includeModel by rememberSaveable { mutableStateOf(false) } // vibeboard: the optional language model in the backup file
    val backupLauncher = backupLauncher({ includeModel }) { error = it }
    var passphraseFile by remember { mutableStateOf<Uri?>(null) }   // vibeboard: an older passphrase file was picked: its passphrase is asked for now
    val restoreLauncher = restoreLauncher(onPassphraseFile = { passphraseFile = it }) { error = it }
    Preference(name = setting.title, description = setting.description, onClick = { showDialog = true })
    dev.vibeboard.llm.ModelRestoreDialog() // vibeboard: the restored settings name a model that is not installed
    passphraseFile?.let { uri ->
        dev.vibeboard.collect.ui.PassphraseDialog(onCancel = { passphraseFile = null }) { pass ->
            passphraseFile = null
            dev.vibeboard.collect.ui.restorePassphraseFile(ctx, uri, pass)
        }
    }
    if (showDialog) {
        ConfirmationDialog(
            onDismissRequest = { showDialog = false },
            title = { Text(stringResource(R.string.backup_restore_title)) },
            content = { androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())) { Text(stringResource(R.string.vb_backup_restore_message)); dev.vibeboard.llm.BackupModelOption(includeModel) { includeModel = it } } }, // vibeboard: says plainly that the file is not encrypted and holds the vocabulary
            confirmButtonText = stringResource(R.string.button_backup),
            neutralButtonText = stringResource(R.string.button_restore),
            onNeutral = {
                showDialog = false
                // vibeboard: any file: the zip of this backup, or an older passphrase file (recognized by its first bytes after it is picked)
                val intent = IntentUtils.getResolvableTypeIntent(ctx, "*/*")
                    .setAction(Intent.ACTION_OPEN_DOCUMENT)
                restoreLauncher.launch(intent)
            },
            onConfirmed = {
                val currentDate = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Calendar.getInstance().time)
                val intent = IntentUtils.getResolvableTypeIntent(ctx, "application/zip")
                    .setAction(Intent.ACTION_CREATE_DOCUMENT)
                    .putExtra(
                        Intent.EXTRA_TITLE,
                        ctx.getString(R.string.english_ime_name)
                            .replace(" ", "_") + "_backup_$currentDate.zip"
                    )
                backupLauncher.launch(intent)
            }
        )
    }
    if (error != null) {
        InfoDialog(
            if (error!!.startsWith("b"))
                stringResource(R.string.backup_error, error!!.drop(1))
            else stringResource(R.string.restore_error, error!!.drop(1))
        ) { error = null }
    }
}

@Composable
private fun backupLauncher(includeModel: () -> Boolean, onError: (String) -> Unit): ManagedActivityResultLauncher<Intent, ActivityResult> {
    val ctx = LocalContext.current
    return filePicker { uri ->
        // zip all files matching the backup patterns
        // essentially this is the typed words information, and user-added dictionaries
        val filesDir = ctx.filesDir ?: return@filePicker
        val filesPath = filesDir.path + File.separator
        val files = mutableListOf<File>()
        filesDir.walk().forEach { file ->
            val path = file.path.replace(filesPath, "")
            if (file.isFile && isBackupFile(path))
                files.add(file)
        }
        val protectedFilesDir = DeviceProtectedUtils.getFilesDir(ctx)
        val protectedFilesPath = protectedFilesDir.path + File.separator
        val protectedFiles = mutableListOf<File>()
        protectedFilesDir.walk().forEach { file ->
            val path = file.path.replace(protectedFilesPath, "")
            if (file.isFile && isBackupFile(path))
                protectedFiles.add(file)
        }
        val wait = CountDownLatch(1)
        ExecutorUtils.getBackgroundExecutor(ExecutorUtils.KEYBOARD).execute {
            try {
                // vibeboard: the learned data as it is now (plain copies made in memory, whatever the Android-backup switch says), loading stores that are not loaded; a file that silently lacks them is worse than no file
                val modelToAdd = dev.vibeboard.llm.LlmRuntime.installedModel(ctx)
                modelToAdd?.let { dev.vibeboard.llm.ModelMemo.sync(ctx.prefs(), it) } // the settings in the file name the model, whether or not it is in the file
                val learned = dev.vibeboard.collect.BackupZip.entries(ctx) ?: throw Exception(ctx.getString(R.string.vb_backup_not_ready))
                ctx.getActivity()?.contentResolver?.openOutputStream(uri)?.use { os ->
                    // write files to zip
                    val zipStream = ZipOutputStream(os)
                    files.forEach {
                        val fileStream = FileInputStream(it).buffered()
                        zipStream.putNextEntry(ZipEntry(it.path.replace(filesPath, "")))
                        fileStream.copyTo(zipStream, 1024)
                        fileStream.close()
                        zipStream.closeEntry()
                    }
                    protectedFiles.forEach {
                        val fileStream = FileInputStream(it).buffered()
                        zipStream.putNextEntry(ZipEntry(it.path.replace(protectedFilesDir.path, "unprotected")))
                        fileStream.copyTo(zipStream, 1024)
                        fileStream.close()
                        zipStream.closeEntry()
                    }
                    // vibeboard: the learned data (statistics, capitals, words, corrections, weights) as plain copies, the same parts the older passphrase file held
                    learned.forEach { (name, bytes) ->
                        zipStream.putNextEntry(ZipEntry(name))
                        zipStream.write(bytes)
                        zipStream.closeEntry()
                    }
                    // vibeboard: the clipboard history (its database and the clip files) is not written: it is what the person copied, kept only for a short time, and the cloud backup leaves it out too
                    zipStream.putNextEntry(ZipEntry(PREFS_FILE_NAME))
                    settingsToJsonStream(ctx.prefs().all, zipStream)
                    zipStream.closeEntry()
                    zipStream.putNextEntry(ZipEntry(PROTECTED_PREFS_FILE_NAME))
                    settingsToJsonStream(ctx.protectedPrefs().all, zipStream)
                    zipStream.closeEntry()
                    if (includeModel() && modelToAdd != null && modelToAdd.file.isFile) { // vibeboard: last, after the settings it is checked against; a GGUF file does not compress
                        zipStream.setLevel(java.util.zip.Deflater.NO_COMPRESSION)
                        zipStream.putNextEntry(ZipEntry(dev.vibeboard.llm.ModelZip.ENTRY))
                        modelToAdd.file.inputStream().use { it.copyTo(zipStream, 1 shl 16) }
                        zipStream.closeEntry()
                    }
                    zipStream.close()
                }
            } catch (t: Throwable) {
                onError("b" + t.message)
                Log.w("AdvancedScreen", "error during backup", t)
            } finally {
                wait.countDown()
            }
        }
        wait.await()
    }
}

@Composable
private fun restoreLauncher(onPassphraseFile: (Uri) -> Unit, onError: (String) -> Unit): ManagedActivityResultLauncher<Intent, ActivityResult> {
    val ctx = LocalContext.current
    return filePicker { uri ->
        // vibeboard: the one Restore button takes both kinds of file: the zip of this backup, and (quietly) an older passphrase-protected file, which asks for its passphrase only now
        val head = try { ctx.contentResolver.openInputStream(uri)?.use { s -> ByteArray(4).also { var n = 0; while (n < 4) { val r = s.read(it, n, 4 - n); if (r < 0) break; n += r }; if (n < 4) it.fill(0) } } } catch (_: Throwable) { null }
        when (head?.let { dev.vibeboard.collect.BackupFile.kindOf(it) }) {
            dev.vibeboard.collect.BackupFile.Kind.PASSPHRASE -> { onPassphraseFile(uri); return@filePicker }
            dev.vibeboard.collect.BackupFile.Kind.ZIP -> {}
            else -> { onError("r" + ctx.getString(R.string.vb_backup_damaged)); return@filePicker }
        }
        val wait = CountDownLatch(1)
        ExecutorUtils.getBackgroundExecutor(ExecutorUtils.KEYBOARD).execute {
            val restoredDb = ctx.getDatabasePath(Database.NAME + "_restored")
            val oldPrefs = ctx.prefs().all.toMap()
            val oldProtectedPrefs = ctx.protectedPrefs().all.toMap()
            var stagedModel: dev.vibeboard.llm.StagedModel? = null // vibeboard: the model of the file, read after the settings and installed after the folders are back
            val filesDir = ctx.filesDir!!
            val deviceProtectedFilesDir = DeviceProtectedUtils.getFilesDir(ctx)
            val filesDir2 = File(filesDir.absolutePath + "2")
            val deviceProtectedFilesDir2 = File(deviceProtectedFilesDir.absolutePath + "2")
            filesDir.renameTo(filesDir2)
            deviceProtectedFilesDir2.renameTo(deviceProtectedFilesDir2)
            try {
                var anyMatch = false
                ctx.getActivity()?.contentResolver?.openInputStream(uri)?.use { inputStream ->
                    ZipInputStream(inputStream).use { zip ->
                        var entry: ZipEntry? = zip.nextEntry
                        LayoutUtilsCustom.onLayoutFileChanged()
                        Settings.getInstance().stopListener()
                        var entryCount = 0
                        while (entry != null) {
                            checkBackupEntryCount(++entryCount)
                            if (entry.name.startsWith("unprotected${File.separator}")) {
                                val adjustedName = entry.name.substringAfter("unprotected${File.separator}")
                                if (restoreFilePatterns.any { adjustedName.matches(it) }) {
                                    if (!restoreEntryToDir(zip, deviceProtectedFilesDir, adjustedName)) {
                                        Log.w("AdvancedScreen", "skipping unsafe backup entry $adjustedName")
                                    }
                                }
                                anyMatch = true
                            } else if (entry.name.startsWith(dev.vibeboard.collect.BackupZip.ENTRY_DIR)) {
                                if (!dev.vibeboard.collect.BackupZip.restore(ctx, entry.name, zip)) Log.w("AdvancedScreen", "skipping backup entry ${entry.name}")
                                anyMatch = true
                            } else if (restoreFilePatterns.any { entry.name.matches(it) }) {
                                if (!restoreEntryToDir(zip, filesDir, entry.name)) {
                                    Log.w("AdvancedScreen", "skipping unsafe backup entry ${entry.name}")
                                }
                                anyMatch = true
                            } else if (entry.name == dev.vibeboard.llm.ModelZip.ENTRY) {
                                stagedModel = dev.vibeboard.llm.ModelZip.stage(ctx, zip, ctx.prefs().getString(dev.vibeboard.llm.ModelMemo.SHA, null))
                                anyMatch = true
                            } else if (entry.name == Database.NAME) {
                                anyMatch = true
                                FileUtils.copyStreamToNewFile(zip, restoredDb)
                            } else if (entry.name == PREFS_FILE_NAME) {
                                val prefLines = String(readSettingsEntry(zip)).split("\n")
                                val prefs = ctx.prefs()
                                val parsed = parseSettingsLines(prefLines) ?: throw Exception("the settings in the file are damaged") // vibeboard: parse first; the old settings are cleared only when the file's can be read (the catch below puts the old ones back)
                                prefs.edit { clear() }
                                anyMatch = true
                                applySettings(parsed, prefs)
                            } else if (entry.name == PROTECTED_PREFS_FILE_NAME) {
                                val prefLines = String(readSettingsEntry(zip)).split("\n")
                                val protectedPrefs = ctx.protectedPrefs()
                                val parsed = parseSettingsLines(prefLines) ?: throw Exception("the settings in the file are damaged")
                                protectedPrefs.edit { clear() }
                                applySettings(parsed, protectedPrefs)
                                anyMatch = true
                            }
                            zip.closeEntry()
                            entry = zip.nextEntry
                        }
                    }
                }
                if (!anyMatch)
                    throw Exception("nothing to restore in the given file")

                Database.copyFromDb(restoredDb, ctx)
                // vibeboard: what the file does not carry stays: the encrypted learned data and the imported model (restoring replaced the whole files folder before)
                for (keep in RESTORE_KEEP) carryBackFolder(filesDir2, filesDir, keep)
                stagedModel?.let { dev.vibeboard.llm.ModelZip.install(ctx, it) } // a model of the file replaces one that is here, like any import
                filesDir2.deleteRecursively()
                deviceProtectedFilesDir2.deleteRecursively()
                if (Looper.myLooper() == null)
                    Looper.prepare()
                Toast.makeText(ctx, ctx.getString(R.string.backup_restored), Toast.LENGTH_LONG).show()
            } catch (t: Throwable) {
                // vibeboard: only a folder that was really set aside is put back (the device-protected one never is, see above: deleting it here lost the user's dictionaries and blocked words)
                rollBackFolder(filesDir, filesDir2)
                rollBackFolder(deviceProtectedFilesDir, deviceProtectedFilesDir2)
                ctx.prefs().edit {
                    clear()
                    oldPrefs.forEach { (key, value) ->
                        when (value) {
                            is String -> putString(key, value)
                            is Int -> putInt(key, value)
                            is Long -> putLong(key, value)
                            is Float -> putFloat(key, value)
                            is Boolean -> putBoolean(key, value)
                            is Set<*> -> putStringSet(key, value.filterIsInstance<String>().toSet())
                        }
                    }
                }
                ctx.protectedPrefs().edit {
                    clear()
                    oldProtectedPrefs.forEach { (key, value) ->
                        when (value) {
                            is String -> putString(key, value)
                            is Int -> putInt(key, value)
                            is Long -> putLong(key, value)
                            is Float -> putFloat(key, value)
                            is Boolean -> putBoolean(key, value)
                            is Set<*> -> putStringSet(key, value.filterIsInstance<String>().toSet())
                        }
                    }
                }
                onError("r" + t.message)
                Log.w("AdvancedScreen", "error during restore", t)
            } finally {
                dev.vibeboard.llm.ModelZip.cleanup(ctx)
                wait.countDown()
            }
        }
        wait.await()
        try { dev.vibeboard.auto.AutoSettings.reloadAfterRestore(ctx) } catch (_: Throwable) {} // vibeboard: the automatic settings' stored list was replaced: read it again, or the old one in memory overwrites it at the next save
        try { dev.vibeboard.llm.ModelMemo.afterRestore(ctx.prefs(), dev.vibeboard.llm.LlmRuntime.installedModel(ctx)) } catch (_: Throwable) {} // vibeboard: models are not in a backup: say which one it used
        dev.vibeboard.settings.DefaultsMigration.afterRestore(ctx) // vibeboard: a backup of an install made before generations carries no marker: it keeps its old defaults
        checkVersionUpgrade(ctx)
        transferOldPinnedClips(ctx)
        Settings.getInstance().startListener()
        SubtypeSettings.reloadEnabledSubtypes(ctx)
        val newDictBroadcast = Intent(DictionaryPackConstants.NEW_DICTIONARY_INTENT_ACTION)
        ctx.getActivity()?.sendBroadcast(newDictBroadcast)
        LayoutUtilsCustom.onLayoutFileChanged()
        LayoutUtilsCustom.removeMissingLayouts(ctx)
        (ctx.getActivity() as? SettingsActivity)?.prefChanged()
        SupportedEmojis.load(ctx)
        KeyboardSwitcher.getInstance().setThemeNeedsReload()
    }
}

@Suppress("UNCHECKED_CAST") // it is checked... but whatever (except string set, because can't check for that))
internal fun settingsToJsonStream(settings: Map<String?, Any?>, out: OutputStream) {
    val booleans = settings.filter { it.key is String && it.value is Boolean } as Map<String, Boolean>
    val ints = settings.filter { it.key is String && it.value is Int } as Map<String, Int>
    val longs = settings.filter { it.key is String && it.value is Long } as Map<String, Long>
    val floats = settings.filter { it.key is String && it.value is Float } as Map<String, Float>
    val strings = settings.filter { it.key is String && it.value is String } as Map<String, String>
    val stringSets = settings.filter { it.key is String && it.value is Set<*> } as Map<String, Set<String>>
    // now write
    out.write("boolean settings\n".toByteArray())
    out.write(Json.encodeToString(booleans).toByteArray())
    out.write("\nint settings\n".toByteArray())
    out.write(Json.encodeToString(ints).toByteArray())
    out.write("\nlong settings\n".toByteArray())
    out.write(Json.encodeToString(longs).toByteArray())
    out.write("\nfloat settings\n".toByteArray())
    out.write(Json.encodeToString(floats).toByteArray())
    out.write("\nstring settings\n".toByteArray())
    out.write(Json.encodeToString(strings).toByteArray())
    out.write("\nstring set settings\n".toByteArray())
    out.write(Json.encodeToString(stringSets).toByteArray())
}

/** the settings of a backup file, read but not yet applied: key to value (Boolean, Int, Long, Float, String or Set of String), already without the keys that are never restored */
internal class ParsedSettings(val values: Map<String, Any>)

/** Reads the lines of a settings file of a backup without touching any preferences; null if the file is damaged (nothing must then be cleared or changed). A pure function. */
internal fun parseSettingsLines(list: List<String>): ParsedSettings? {
    val out = LinkedHashMap<String, Any>()
    val i = list.iterator()
    try {
        while (i.hasNext()) {
            when (i.next()) {
                "boolean settings" -> Json.decodeFromString<Map<String, Boolean>>(i.next()).filter { restorable(it.key) }.forEach { out[it.key] = it.value }
                "int settings" -> Json.decodeFromString<Map<String, Int>>(i.next()).filter { restorable(it.key) }.forEach { out[it.key] = it.value }
                "long settings" -> Json.decodeFromString<Map<String, Long>>(i.next()).filter { restorable(it.key) }.forEach { out[it.key] = it.value }
                "float settings" -> Json.decodeFromString<Map<String, Float>>(i.next()).filter { restorable(it.key) }.forEach { out[it.key] = it.value }
                "string settings" -> Json.decodeFromString<Map<String, String>>(i.next()).filter { restorable(it.key) }.forEach { out[it.key] = it.value }
                "string set settings" -> Json.decodeFromString<Map<String, Set<String>>>(i.next()).filter { restorable(it.key) }.forEach { out[it.key] = it.value }
            }
        }
        return ParsedSettings(out)
    } catch (e: Exception) {
        return null
    }
}

@Suppress("UNCHECKED_CAST")
internal fun applySettings(parsed: ParsedSettings, prefs: SharedPreferences) {
    val e = prefs.edit()
    for ((k, v) in parsed.values) when (v) {
        is Boolean -> e.putBoolean(k, v)
        is Int -> e.putInt(k, v)
        is Long -> e.putLong(k, v)
        is Float -> e.putFloat(k, v)
        is String -> e.putString(k, v)
        is Set<*> -> e.putStringSet(k, v as Set<String>)
    }
    e.apply()
}

internal fun readJsonLinesToSettings(list: List<String>, prefs: SharedPreferences): Boolean {
    val parsed = parseSettingsLines(list) ?: return false
    applySettings(parsed, prefs)
    return true
}

internal const val MAX_SETTINGS_ENTRY_BYTES = 32 * 1024 * 1024
internal const val MAX_BACKUP_ENTRIES = 100_000

/** Reads a small settings entry of a backup; more than [max] bytes is an error (the restore then rolls back). Model and database entries are not read this way. */
internal fun readSettingsEntry(input: java.io.InputStream, max: Int = MAX_SETTINGS_ENTRY_BYTES): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(8192)
    var total = 0
    while (true) {
        val n = input.read(buf)
        if (n < 0) break
        total += n
        if (total > max) throw Exception("the settings in the file are too large")
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}

internal fun checkBackupEntryCount(count: Int, max: Int = MAX_BACKUP_ENTRIES) {
    if (count > max) throw Exception("the file has too many entries")
}

private fun restoreEntryToDir(zip: ZipInputStream, baseDir: File, entryName: String): Boolean {
    val file = File(baseDir, entryName)
    val canonicalBase = baseDir.canonicalFile
    val canonicalTarget = file.canonicalFile
    if (canonicalTarget.path != canonicalBase.path
        && !canonicalTarget.path.startsWith(canonicalBase.path + File.separator)
    ) return false
    FileUtils.copyStreamToNewFile(zip, file)
    return true
}

/**
 * After a failed restore: [aside] (the folder as it was before the restore began) becomes [dir] again. When nothing was set aside, [dir] stays as it is: it holds the user's own
 * files (the device-protected folder is never set aside, and the first rename can fail), and deleting it would lose them.
 */
internal fun rollBackFolder(dir: File, aside: File) {
    if (!aside.exists()) return
    dir.deleteRecursively()
    aside.renameTo(dir)
}

/**
 * After a restore replaced the files folder: the sub folder [keep] of the old one ([oldDir]) comes back into [newDir]. It wins over a folder of that name that a store made in
 * the meantime (a save during the restore creates it with only its own file: keeping that one and dropping the old one lost every other store's data).
 */
internal fun carryBackFolder(oldDir: File, newDir: File, keep: String) {
    val old = File(oldDir, keep)
    if (!old.exists()) return
    val target = File(newDir, keep)
    if (target.exists()) target.deleteRecursively()
    old.renameTo(target)
}

/** what a settings-file restore brings back from the replaced files folder: the learned data and every imported model slot (llm, the comparison or swapped slot llm2, and the swap marker) */
internal val RESTORE_KEEP = listOf("vibeboard", "llm", "llm2", "llm-swapped")

private const val PREFS_FILE_NAME = "preferences.json"
private const val PROTECTED_PREFS_FILE_NAME = "protected_preferences.json"

private val backupFilePatterns by lazy { listOf(
    "blacklists${File.separator}.*\\.txt".toRegex(),
    "layouts${File.separator}.*${LayoutUtilsCustom.CUSTOM_LAYOUT_PREFIX}+\\..{0,4}".toRegex(), // can't expect a period at the end, as this would break restoring older backups
    "dicts${File.separator}.*${File.separator}.*user\\.dict".toRegex(),
    "UserHistoryDictionary.*${File.separator}UserHistoryDictionary.*\\.(body|header)".toRegex(),
    "custom_background_image.*".toRegex(),
    "custom_font".toRegex(),
    "custom_emoji_font".toRegex(),
) }

/** the clip files of an older backup file: they are still read when such a file is restored, and never written (the clipboard history is not part of a backup file made now) */
internal val oldClipboardFilePattern = "clipboard/.*".toRegex()
private val restoreFilePatterns by lazy { backupFilePatterns + oldClipboardFilePattern }

/** whether the file at [path] (relative to the files folder) goes into the backup file the person makes */
internal fun isBackupFile(path: String): Boolean = backupFilePatterns.any { path.matches(it) }

/**
 * Whether a setting of a backup file may be restored. The hidden test hooks and the debug switches of Vibeboard (vb_test_*, vb_debug_*) are never restored: a
 * settings file from elsewhere must not be able to switch on a hook that logs taps or an editor trace.
 */
fun restorable(key: String): Boolean = !key.startsWith("vb_test_") && !key.startsWith("vb_debug_")
