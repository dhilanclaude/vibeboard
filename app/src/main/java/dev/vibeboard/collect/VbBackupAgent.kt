// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import android.app.backup.BackupAgent
import android.app.backup.BackupDataInput
import android.app.backup.BackupDataOutput
import android.app.backup.FullBackupDataOutput
import android.content.Context
import android.os.Build
import android.os.ParcelFileDescriptor
import helium314.keyboard.latin.utils.prefs
import java.io.File

/**
 * What an Android backup (Google backup, phone-to-phone transfer) carries. Design: a static XML backup rule cannot follow the switch "Include learned data in Android
 * backup" ([LearnedBackup.PREF], on by default), so the two XML files (`vb_backup_rules.xml` for older Android, `vb_data_extraction_rules.xml` for Android 12 and up, cloud
 * backup and device transfer; a test keeps them equal) name only what is excluded in both positions, and this agent, which Android calls for every backup and transfer, reads
 * the switch at backup time: on, it lets the framework apply the XML rules; off, it hands the framework only the files [select] picks. The learned words in
 * the `.vbt` files of `vb_backup/` need no extra step: [BackupTransport] writes them only while the switch is on and deletes them when it goes off, and the list below drops them too.
 *
 * Never, in either position: the encrypted stores in `vibeboard/` (their keys stay on the phone; the learned data goes as the plain copy in `vb_backup/`, see
 * [BackupTransport]), the imported language model in `llm/` (hundreds of MB: not in the cloud backup, so import it again on the new phone; only a phone-to-phone transfer on Android 12 and up carries it, see [included]), `gesture_data/`, and the clipboard history: its database
 * `heliboard.db` with its journal, `-wal` and `-shm` files, and the clip files in `clipboard/` (the clipboard settings are ordinary preferences and stay).
 *
 * On: everything else (the settings, custom layouts, and the learned data below).
 * Off: the settings, layouts and other non-learned files only. Learned data is the typing history (`UserHistoryDictionary*`), the user dictionary (`user.dict`), the
 * dictionaries made from contacts, apps and the system user dictionary (`contacts*`, `userunigram*`, `apps*`), the blacklisted suggestions (`blacklists/`), and
 * `vb_backup/`.
 */
object BackupPolicy {
    private val never = listOf(
        Regex("(vibeboard|gesture_data)(/.*)?"),
        Regex("clipboard(/.*)?"),
        Regex("heliboard\\.db.*"),   // the clipboard database (helium314.keyboard.latin.database.Database.NAME) and its -journal, -wal and -shm files
    )

    /** the imported models (llm/, llm2/ and the swap marker): never in a cloud backup (25 MB quota), carried only by a phone-to-phone transfer on Android 12 and up */
    private val models = Regex("(llm|llm2)(/.*)?|llm-swapped")

    /** what only the position "on" carries: the learned data */
    private val learned = listOf(
        Regex("vb_backup/.*"),
        Regex("UserHistoryDictionary.*"),
        Regex("dicts/[^/]*/[^/]*user\\.dict"),
        Regex("(contacts|userunigram|apps)\\..*"),   // ExpandableBinaryDictionary folders of the other learned dictionaries (their dictName is NAME.locale)
        Regex("blacklists/.*"),
    )

    /** the position of the switch: [read] failing (storage not readable) means the default */
    fun switchOn(read: () -> Boolean): Boolean = try { read() } catch (_: Throwable) { LearnedBackup.DEFAULT }

    /** whether the file at [relPath] (relative to files/, databases/ or shared_prefs/, with "/" as separator) goes into the backup */
    fun included(relPath: String, includeLearned: Boolean, deviceTransfer: Boolean = false): Boolean {
        if (never.any { it.matches(relPath) }) return false
        if (!deviceTransfer && models.matches(relPath)) return false
        if (!includeLearned && learned.any { it.matches(relPath) }) return false
        return true
    }

    /** the files under [roots] that the backup carries: every file of every root, with the path below its root judged by [included] */
    fun select(roots: List<File>, includeLearned: Boolean, deviceTransfer: Boolean = false): List<File> {
        val out = ArrayList<File>()
        val seen = HashSet<String>()
        for (root in roots) {
            if (!root.isDirectory || !seen.add(root.canonicalPath)) continue
            root.walkTopDown().filter { it.isFile }.forEach { f ->
                if (included(f.relativeTo(root).path.replace(File.separatorChar, '/'), includeLearned, deviceTransfer)) out.add(f)
            }
        }
        return out
    }
}

/**
 * The backup agent of the app: with the switch on it does what the framework does by itself (the files minus the ones [BackupPolicy] never carries, which the
 * XML rules name too); with the switch off it hands the framework only the files [BackupPolicy.select] picks. Full backup only; restores are the framework's.
 */
class VbBackupAgent : BackupAgent() {
    override fun onBackup(oldState: ParcelFileDescriptor?, data: BackupDataOutput?, newState: ParcelFileDescriptor?) {}
    override fun onRestore(data: BackupDataInput?, appVersionCode: Int, newState: ParcelFileDescriptor?) {}

    override fun onFullBackup(data: FullBackupDataOutput) {
        val includeLearned = BackupPolicy.switchOn { prefs().getBoolean(LearnedBackup.PREF, LearnedBackup.DEFAULT) }
        if (includeLearned) { super.onFullBackup(data); return }
        val d2d = Build.VERSION.SDK_INT >= 31 && (data.transportFlags and FLAG_DEVICE_TO_DEVICE_TRANSFER) != 0 // the XML rules of Android 12 and up name the transfer apart from the cloud
        for (f in BackupPolicy.select(roots(), false, d2d)) try { fullBackupFile(f, data) } catch (_: Throwable) {}
    }

    /** files, databases and shared preferences, of the credential-protected and of the device-protected storage */
    private fun roots(): List<File> {
        // the default storage (device protected here: android:defaultToDeviceProtectedStorage), its device-protected twin, and the credential-protected one (no public API for it)
        val dirs = ArrayList<File>()
        filesDir?.let { dirs.add(it) }
        if (Build.VERSION.SDK_INT >= 24) try { createDeviceProtectedStorageContext().filesDir?.let { dirs.add(it) } } catch (_: Throwable) {}
        try { dirs.add(VbCollect.credentialFilesDir(this)) } catch (_: Throwable) {}
        val roots = ArrayList<File>()
        for (files in dirs) {
            roots.add(files)
            roots.add(File(files.parentFile, "databases"))
            roots.add(File(files.parentFile, "shared_prefs"))
        }
        return roots
    }
}

/**
 * The learned data in the one backup file ("Backup and restore", a zip): entries `vb_backup/<part>.vbt`, the plain copies of the learned stores as the Android backup carries them
 * (statistics, capitals, the personal store, learned corrections, learned weights: the same five parts the older passphrase file held). The file always carries them, whatever the
 * switch "Include learned data in Android backup" says: that switch is about Android's own backup, the file is the user's explicit act. The entries are made in memory from the
 * stores as they are now; nothing is left on the phone. A restore puts them back where [BackupTransport] looks; the keyboard merges them into the encrypted stores at its next
 * start (what is on the phone is never overwritten). A file from before this existed has no such entries and restores as before.
 */
object BackupZip {
    const val ENTRY_DIR = "vb_backup/"

    private fun dir(ctx: Context) = File(VbCollect.credentialFilesDir(ctx), "vb_backup")

    /** the zip entries (name, bytes) of [parts]: one `vb_backup/<part>.vbt` copy per part, made with [transport]'s instance id; null when a copy cannot be made */
    fun entriesOf(parts: Map<BackupTransport.Part, ByteArray>, transport: BackupTransport): List<Pair<String, ByteArray>>? =
        parts.map { (part, bytes) -> (ENTRY_DIR + part.fileName) to (transport.encodeCopy(bytes) ?: return null) }

    /**
     * The entries for the file, from every learned store as it is NOW, loading stores that are not loaded (blocking: background thread). Null: the learned data could not be read
     * (phone locked, keyboard never started in this process): the caller must stop and say so instead of making a file that silently lacks it.
     */
    fun entries(ctx: Context): List<Pair<String, ByteArray>>? {
        VbCollect.init(ctx)
        val parts = VbCollect.transportParts() ?: return null
        return entriesOf(parts, LearnedBackup.of(ctx))
    }

    /** restores one entry, named [name] (`vb_backup/<part>.vbt`), from [input]; false: not a name of a part */
    fun restore(ctx: Context, name: String, input: java.io.InputStream): Boolean = restoreInto(dir(ctx), name, input)

    private fun readAtMost(input: java.io.InputStream, max: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var left = max
        while (left > 0) {
            val n = input.read(buf, 0, minOf(buf.size, left))
            if (n < 0) break
            out.write(buf, 0, n); left -= n
        }
        return out.toByteArray()
    }

    fun restoreInto(dir: File, name: String, input: java.io.InputStream): Boolean {
        val file = name.removePrefix(ENTRY_DIR)
        if (BackupTransport.Part.values().none { it.fileName == file }) return false
        val target = File(dir, file)
        // read whole (a copy is at most MAX_COPY_BYTES), blank its instance id so that a zip made on this very phone is merged too (the phone's own automatic copy is still never re-imported), write in one atomic step
        val bytes = readAtMost(input, BackupTransport.MAX_COPY_BYTES + 1)   // not InputStream.readNBytes: it needs Android 13 and the backup restores on every Android version from 5
        if (bytes.size > BackupTransport.MAX_COPY_BYTES) return false
        AtomicFiles.write(target, BackupTransport.asForeignCopy(bytes))   // a kill mid-restore leaves the old file or the new one, never a cut-off one
        return true
    }
}
