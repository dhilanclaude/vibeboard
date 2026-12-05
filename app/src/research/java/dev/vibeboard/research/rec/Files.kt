// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.research.rec

import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import dev.vibeboard.collect.ShareFiles
import java.io.File
import java.io.FileOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * The files of the recorded sessions (research build only): each session is its own compressed JSON file (docs/vibeboard-research-session.md), in the app's no-backup
 * storage (so neither an Android backup nor a device transfer takes it) and never part of the normal export or the share export. They leave the phone only when the person
 * shares one (the share sheet; the app has no internet permission) or saves one to Downloads.
 */
object Files {
    class Entry(val name: String, val bytes: Long)

    private val NAME = Regex("research-session-[0-9]{3,6}(_[0-9]{1,3})?\\.json\\.gz")

    fun dir(ctx: Context) = File(ctx.applicationContext.noBackupFilesDir, "research")

    /** writes [s] as `research-session-NNN.json.gz` (a number already used gets a suffix), through a temporary file; returns the file */
    fun save(ctx: Context, s: RecordedSession): File {
        val d = dir(ctx); d.mkdirs()
        var f = File(d, "research-session-%03d.json.gz".format(s.number)); var k = 2
        while (f.exists()) f = File(d, "research-session-%03d_%d.json.gz".format(s.number, k++))
        val tmp = File(d, f.name + ".tmp")
        GZIPOutputStream(FileOutputStream(tmp), 32 * 1024).bufferedWriter(Charsets.UTF_8).use { s.writeJson(it) }
        if (!tmp.renameTo(f)) { tmp.delete(); throw java.io.IOException("could not write ${f.name}") }
        return f
    }

    fun list(ctx: Context): List<Entry> = (dir(ctx).listFiles() ?: emptyArray()).filter { NAME.matches(it.name) }.sortedByDescending { it.name }.map { Entry(it.name, it.length()) }

    /** the file called [name] (only names this object writes: no path can be given) */
    fun file(ctx: Context, name: String): File? = if (NAME.matches(name)) File(dir(ctx), name).takeIf { it.isFile } else null

    fun delete(ctx: Context, name: String): Boolean = file(ctx, name)?.delete() == true

    /** the uncompressed JSON text of a stored session (the replay tool and tests read it) */
    fun readText(f: File): String = GZIPInputStream(f.inputStream(), 32 * 1024).bufferedReader(Charsets.UTF_8).use { it.readText() }

    fun sizeText(bytes: Long): String = when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> String.format(java.util.Locale.ROOT, "%.1f KB", bytes / 1024.0)
        else -> String.format(java.util.Locale.ROOT, "%.2f MB", bytes / 1048576.0)
    }

    /** the share sheet's intent for the file [name]: it is copied into the share folder of the cache (the file provider's only folder) and handed over as an attachment */
    fun shareIntent(ctx: Context, name: String): Intent? {
        val f = file(ctx, name) ?: return null
        val app = ctx.applicationContext
        val dir = File(app.cacheDir, ShareFiles.DIR); dir.mkdirs()
        dir.listFiles()?.forEach { it.delete() }
        val copy = File(dir, f.name); f.copyTo(copy, overwrite = true)
        val uri = FileProvider.getUriForFile(app, ShareFiles.authority(app), copy)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "application/gzip"
            putExtra(Intent.EXTRA_STREAM, uri); putExtra(Intent.EXTRA_SUBJECT, f.name)
            clipData = ClipData.newRawUri("", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(send, "Share the recorded session").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    /** copies the file into the Downloads folder (Android 10 and later; earlier versions: false, use Share); true when it was saved */
    fun saveToDownloads(ctx: Context, name: String): Boolean {
        val f = file(ctx, name) ?: return false
        if (Build.VERSION.SDK_INT < 29) return false
        return try {
            val cv = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, f.name); put(MediaStore.Downloads.MIME_TYPE, "application/gzip")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            }
            val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv) ?: return false
            ctx.contentResolver.openOutputStream(uri)?.use { out -> f.inputStream().use { it.copyTo(out) } } ?: return false
            true
        } catch (_: Throwable) { false }
    }
}
