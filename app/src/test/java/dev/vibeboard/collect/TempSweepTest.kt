// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import dev.vibeboard.shadow.LexiconCache
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TempSweepTest {
    private val dir = createTempDirectory("vbsweep").toFile()
    @AfterTest fun tearDown() { dir.deleteRecursively() }

    private fun make(name: String, ageMs: Long, now: Long): File = File(dir, name).also { it.writeText("x"); it.setLastModified(now - ageMs) }

    @Test fun sweepDeletesOnlyOldTempFiles() {
        val now = 10_000_000_000L
        val old = make("a.bin.tmp", 11 * 60_000L, now)
        val fresh = make("b.bin.tmp", 60_000L, now)
        val real = make("c.bin", 99 * 60_000L, now)
        val other = make("d.tmp.keep", 99 * 60_000L, now)
        File(dir, "e.tmp").mkdirs()
        assertEquals(1, TempSweep.sweep(dir, now))
        assertFalse(old.exists()); assertTrue(fresh.exists()); assertTrue(real.exists()); assertTrue(other.exists()); assertTrue(File(dir, "e.tmp").isDirectory)
    }

    @Test fun sweepOfMissingDirectoryIsZero() {
        assertEquals(0, TempSweep.sweep(File(dir, "nope"), 1L))
    }

    @Test fun backupRestoreKeepsTheOldFileWhenTheInputFails() {
        val name = BackupZip.ENTRY_DIR + BackupTransport.Part.values().first().fileName
        assertTrue(BackupZip.restoreInto(dir, name, ByteArrayInputStream("old".toByteArray())))
        val target = File(dir, BackupTransport.Part.values().first().fileName)
        val broken = object : InputStream() {
            var n = 0
            override fun read(): Int = if (n++ < 3) 'n'.code else throw IOException("cut")
        }
        assertFailsWith<IOException> { BackupZip.restoreInto(dir, name, broken) }
        assertEquals("old", target.readText())
        assertFalse(AtomicFiles.tmpOf(target).exists())
        assertTrue(BackupZip.restoreInto(dir, name, ByteArrayInputStream("new".toByteArray())))
        assertEquals("new", target.readText())
    }

    @Test fun lexiconCacheLeavesNoTempFileWhenTheWriteThrows() {
        val f = File(dir, "lex.bin")
        // writeUTF refuses a string over 65535 bytes
        assertFailsWith<IOException> { LexiconCache.write(f, "k", listOf("a".repeat(70_000) to 1)) }
        assertFalse(File(f.path + ".tmp").exists())
        assertFalse(f.exists())
        LexiconCache.write(f, "k", listOf("ab" to 1))
        assertEquals(listOf("ab" to 1), LexiconCache.read(f, "k"))
        assertFalse(File(f.path + ".tmp").exists())
    }
}
