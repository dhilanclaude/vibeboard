// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The correction log's file: encrypted frames, the cap, a cut-off frame, a locked or lost key, clearing; and what an append costs. */
class CorrLogStoreTest {
    private val dir = Files.createTempDirectory("corrlog").toFile()
    private val file = File(dir, "vibeboard/corrlog.bin")
    /** one fake Keystore for the whole test: a new one would not know the key (as after a reinstall) */
    private val cipher = FakeCipher()
    @AfterTest fun cleanUp() { dir.deleteRecursively() }

    private fun line(i: Int) = """{"v":1,"typed":"wierd$i","kept":"weird$i"}"""

    @Test fun entriesComeBackInOrderAndTheFileHoldsNoPlainText() {
        val s = CorrLogStore(file, cipher)
        for (i in 0 until 10) assertTrue(s.append(line(i).toByteArray()))
        assertEquals((0 until 10).map(::line), s.readAll().entries)
        val raw = file.readBytes().toString(Charsets.ISO_8859_1)
        assertFalse("wierd" in raw || "weird" in raw || "typed" in raw)
        // a new instance (process restart) reads the same file and keeps appending to it
        val s2 = CorrLogStore(file, cipher)
        assertEquals(10, s2.size())
        assertTrue(s2.append(line(10).toByteArray()))
        assertEquals((0..10).map(::line), s2.readAll().entries)
    }

    @Test fun theOldestEntriesAreDroppedAtTheCap() {
        val s = CorrLogStore(file, cipher, maxEntries = 100)
        for (i in 0 until 350) s.append(line(i).toByteArray())
        val e = s.readAll().entries
        assertTrue(e.size in 90..100, "${e.size}")
        assertEquals(line(349), e.last())
        assertEquals((350 - e.size until 350).map(::line), e)
        val b = CorrLogStore(File(dir, "b/corrlog.bin"), cipher, maxBytes = 8_000)
        for (i in 0 until 500) b.append(line(i).toByteArray())
        assertTrue(File(dir, "b/corrlog.bin").length() <= 8_000)
        assertEquals(line(499), b.readAll().entries.last())
    }

    @Test fun aFrameCutShortByACrashIsDroppedAndAppendingGoesOn() {
        val s = CorrLogStore(file, cipher)
        for (i in 0 until 3) s.append(line(i).toByteArray())
        RandomAccessFile(file, "rw").use { it.setLength(it.length() - 5) }
        val s2 = CorrLogStore(file, cipher)
        assertTrue(s2.append(line(3).toByteArray()))
        assertEquals(listOf(line(0), line(1), line(3)), s2.readAll().entries)
    }

    @Test fun aLockedKeyWritesNothingAndKeepsTheFileALostKeyStartsANewFile() {
        val cipher = FakeCipher()
        val s = CorrLogStore(file, cipher)
        s.append(line(0).toByteArray())
        val size = file.length()
        cipher.mode = FakeCipher.DecryptMode.LOCKED
        val locked = CorrLogStore(file, cipher)
        assertFalse(locked.append(line(1).toByteArray()))
        assertEquals(CorrLogStore.Problem.LOCKED, locked.readAll().problem)
        assertEquals(size, file.length())
        cipher.mode = FakeCipher.DecryptMode.KEY_LOST
        val lost = CorrLogStore(file, cipher)
        assertTrue(lost.append(line(2).toByteArray()))
        cipher.mode = FakeCipher.DecryptMode.NORMAL
        assertEquals(listOf(line(2)), CorrLogStore(file, cipher).readAll().entries)
    }

    @Test fun clearDeletesTheEntriesTheCountersAndTheKeys() {
        val cipher = FakeCipher()
        val s = CorrLogStore(file, cipher)
        s.append(line(0).toByteArray()); s.countUntouched(); s.flushCounts()
        assertTrue(cipher.keys.isNotEmpty())
        s.clear()
        assertFalse(file.exists()); assertTrue(dir.walkTopDown().none { it.isFile })
        assertTrue(cipher.keys.isEmpty())
        assertEquals(0, s.readAll().entries.size); assertEquals(0L, s.readAll().untouched)
    }

    @Test fun anAppendIsCheap() {
        val s = CorrLogStore(file, cipher)
        val entry = """{"v":1,"t":"2026-11-23T14:05Z","app":57,"typed":"wierd","prev":["it","is"],"heliboard":{"out":"weird","typed_valid":false,"typed_user_only":false},"decoder":{"out":"weird","decided":true,"lm":"ngram","cands":[{"w":"weird","touch":-1.5,"lm":6.25,"model":4.0},{"w":"wired","touch":-2.0,"lm":3.5,"model":1.25},{"w":"wield","touch":-3.25,"lm":2.0,"model":null}]},"model":{"asked":true,"answered":true,"out":"weird","live_status":-1},"decoder_model":"weird","live":"heliboard","committed":"weird","kept":"weird","how":"kept","why":["heliboard","decoder","model","live"]}""".toByteArray()
        repeat(200) { s.append(entry) } // warm-up
        val n = 2000
        val scale = dev.vibeboard.testing.LoadScale.span()
        val t0 = System.nanoTime()
        repeat(n) { s.append(entry) }
        val us = (System.nanoTime() - t0) / 1e3 / n
        println("correction log: ${entry.size} byte entry, ${"%.1f".format(us)} us per append on this JVM, file ${file.length() / (n + 200)} bytes per entry")
        assertTrue(us < scale.bound(2000.0), "$us us")
    }
}
