// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import android.content.Context
import java.io.File

/**
 * Leftover temporary files: a save that was killed (or threw) between writing NAME.tmp and renaming it leaves the .tmp behind. Old ones are deleted at start,
 * on the collection thread. A recent one may belong to a write in progress in another process, so only files older than [MAX_AGE_MS] go.
 */
object TempSweep {
    const val MAX_AGE_MS = 10 * 60_000L

    /** deletes files ending in ".tmp" directly in [dir] whose last change is older than [maxAgeMs] before [nowMs]; returns how many */
    fun sweep(dir: File, nowMs: Long, maxAgeMs: Long = MAX_AGE_MS): Int {
        var n = 0
        val files = try { dir.listFiles() } catch (_: Throwable) { null } ?: return 0
        for (f in files) {
            if (!f.name.endsWith(".tmp") || !f.isFile) continue
            if (nowMs - f.lastModified() < maxAgeMs) continue
            try { if (f.delete()) n++ } catch (_: Throwable) {}
        }
        return n
    }

    /** the app's store directories: the credential-protected and plain "vibeboard" folders, the backup copies and the no-backup folder */
    fun sweepStores(ctx: Context, nowMs: Long = System.currentTimeMillis()): Int {
        val cred = VbCollect.credentialFilesDir(ctx)
        val dirs = listOf(File(cred, "vibeboard"), File(ctx.filesDir, "vibeboard"), File(cred, "vb_backup"), ctx.noBackupFilesDir)
        var n = 0
        for (d in dirs.distinctBy { it.path }) n += sweep(d, nowMs)
        return n
    }
}
