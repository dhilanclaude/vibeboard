// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * Files that are replaced whole: written to a temporary file next to the real one, then renamed over it. The process can be killed at any moment (the system
 * does it without a call): the real file is then either the old one or the new one, never a cut-off one. [SecureStore], [BackupTransport] and the correction log's
 * trimming do the same inline; this is for the small plain files that used to be written in place.
 */
object AtomicFiles {
    fun tmpOf(file: File) = File(file.path + ".tmp")

    /** writes [bytes] as the whole content of [file]; throws [IOException] if it cannot (the old file is then untouched) */
    @Synchronized @JvmStatic @JvmOverloads fun write(file: File, bytes: ByteArray, sync: Boolean = false) {
        val tmp = tmpOf(file)
        try {
            file.parentFile?.mkdirs()
            FileOutputStream(tmp).use { it.write(bytes); if (sync) it.fd.sync() }
            if (!tmp.renameTo(file)) throw IOException("could not replace ${file.name}")
        } catch (e: IOException) {
            try { tmp.delete() } catch (_: Exception) {}
            throw e
        }
    }

    /** like [write], with the content read from [input] (not closed) */
    @JvmStatic fun writeFrom(file: File, input: java.io.InputStream) {
        val tmp = tmpOf(file)
        try {
            file.parentFile?.mkdirs()
            FileOutputStream(tmp).use { input.copyTo(it); it.fd.sync() }
            if (!tmp.renameTo(file)) throw IOException("could not replace ${file.name}")
        } catch (e: IOException) {
            try { tmp.delete() } catch (_: Exception) {}
            throw e
        }
    }

    @JvmStatic fun writeText(file: File, text: String) = write(file, text.toByteArray(Charsets.UTF_8))

    /** adds [line] and a newline to the text of [file] (a missing newline at the end, from an older cut-off write, is completed first) */
    @Synchronized @JvmStatic fun appendLine(file: File, line: String) {
        val old = if (file.isFile) file.readText() else ""
        writeText(file, (if (old.isEmpty() || old.endsWith("\n")) old else old + "\n") + line + "\n")
    }

    /**
     * removes every line equal to [line] from [file] (nothing to do when there is no such line). Like [appendLine] this reads and rewrites the file, and both run under the one lock
     * of this object together with [write]: two changes at once (the lock the callers held was a new object each time) used to lose one of them, and shared one temporary file.
     */
    @Synchronized @JvmStatic fun removeLine(file: File, line: String) {
        val lines = if (file.isFile) file.readLines() else return
        if (lines.none { it == line }) return
        writeText(file, lines.filterNot { it == line }.joinToString("\n"))
    }
}
