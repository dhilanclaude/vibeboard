// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import helium314.keyboard.settings.preferences.carryBackFolder
import helium314.keyboard.settings.preferences.rollBackFolder
import java.io.File
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Bug hunt 2026-12-07: file helpers that lost the user's data (concurrent list edits, erase leaving files, a failed restore deleting a folder). */
class BughuntDataTest {
    private val dir = createTempDirectory("vbhunt").toFile()
    @AfterTest fun tearDown() { dir.deleteRecursively() }

    @Test fun concurrentAddsAndRemovesToAWordListLoseNothing() {
        val f = File(dir, "blacklists/en.txt")
        val n = 40
        val go = CountDownLatch(1)
        val threads = (0 until n).map { i -> thread { go.await(); AtomicFiles.appendLine(f, "w$i") } }
        go.countDown()
        threads.forEach { it.join() }
        assertEquals((0 until n).map { "w$it" }.toSet(), f.readLines().toSet())
        assertEquals(n, f.readLines().size)
        val go2 = CountDownLatch(1)
        val rm = (0 until n step 2).map { i -> thread { go2.await(); AtomicFiles.removeLine(f, "w$i") } }
        val add = (n until n + 10).map { i -> thread { go2.await(); AtomicFiles.appendLine(f, "w$i") } }
        go2.countDown()
        (rm + add).forEach { it.join() }
        val expected = ((0 until n).filter { it % 2 == 1 } + (n until n + 10)).map { "w$it" }.toSet()
        assertEquals(expected, f.readLines().toSet())
    }

    @Test fun removeLineOfAWordThatIsNotThereTouchesNothing() {
        val f = File(dir, "x.txt")
        AtomicFiles.removeLine(f, "a")
        assertFalse(f.exists())
        AtomicFiles.appendLine(f, "a")
        val before = f.lastModified()
        AtomicFiles.removeLine(f, "b")
        assertEquals("a\n", f.readText())
        assertEquals(before, f.lastModified())
    }

    @Test fun aFailedRestoreKeepsAFolderThatWasNeverSetAside() {
        val protectedDir = File(dir, "protected").apply { mkdirs() }
        File(protectedDir, "UserHistoryDictionary.en.body").writeText("words")
        rollBackFolder(protectedDir, File(dir, "protected2"))   // nothing was set aside
        assertEquals("words", File(protectedDir, "UserHistoryDictionary.en.body").readText())
    }

    @Test fun aFailedRestorePutsTheSetAsideFolderBack() {
        val files = File(dir, "files").apply { mkdirs() }
        val aside = File(dir, "files2").apply { mkdirs() }
        File(files, "half-restored").writeText("x")
        File(aside, "mine").writeText("keep")
        rollBackFolder(files, aside)
        assertEquals("keep", File(files, "mine").readText())
        assertFalse(File(files, "half-restored").exists())
        assertFalse(aside.exists())
    }

    @Test fun afterARestoreTheOldStoreFolderComesBackEvenWhenAStoreMadeANewOne() {
        val old = File(dir, "files2").apply { mkdirs() }
        val now = File(dir, "files").apply { mkdirs() }
        File(old, "vibeboard").mkdirs(); File(old, "vibeboard/collect.bin").writeText("old"); File(old, "vibeboard/learner.bin").writeText("old2")
        File(now, "vibeboard").mkdirs(); File(now, "vibeboard/words.bin").writeText("saved during the restore")
        carryBackFolder(old, now, "vibeboard")
        assertEquals("old", File(now, "vibeboard/collect.bin").readText())
        assertEquals("old2", File(now, "vibeboard/learner.bin").readText())
        assertTrue(File(now, "vibeboard").isDirectory)
        carryBackFolder(old, now, "llm")   // nothing to bring back
        assertFalse(File(now, "llm").exists())
    }
}
