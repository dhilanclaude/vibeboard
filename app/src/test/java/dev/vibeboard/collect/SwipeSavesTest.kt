// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import dev.vibeboard.engine.learn.SwipeAlt
import java.io.File
import java.nio.file.Files
import java.util.Random
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The swipe learners (format 5 of the learner file) are saved like every other store (docs/engine-decoder.md section 126): the same encrypted file written by the one writer (temporary file,
 * fsync, atomic rename), so a kill at any phase of a save leaves the old state or the new one, never a cut-off file; a swipe is one change of the store ([LearnerModel.touched], which
 * [VbLearner.onSwipe] calls and then asks for the save, like a tap's word), so the loss bound of the schedule (2 minutes or 50 changes) holds for them as for the weights of the words.
 * Synthetic numbers only.
 */
class SwipeSavesTest {
    private val dir = Files.createTempDirectory("swipesave").toFile()
    private val file = File(dir, "vibeboard/learner.bin")
    private val cipher = FakeCipher()
    @AfterTest fun cleanUp() { SecureStore.onSavePhase = null; dir.deleteRecursively() }

    private val w0 = doubleArrayOf(1.0, 1.33, 1.33)
    private fun store(m: LearnerModel, f: File = file) = SecureStore(f, cipher, m, { 1_000_000L })
    private fun copyOf(from: File, to: File) { to.deleteRecursively(); from.copyRecursively(to) }

    /** [n] swipes seen by the learner of model 7, each a change of the store the way [VbLearner.onSwipe] makes it */
    private fun swiped(m: LearnerModel, n: Int, seed: Long = 1) {
        val r = Random(seed)
        repeat(n) {
            val alts = List(5) { SwipeAlt(-2.0 * abs(r.nextGaussian()) - 1, -6 + 1.2 * r.nextGaussian(), if (r.nextInt(3) == 0) r.nextDouble() * 2 else 0.0, -6 + 1.2 * r.nextGaussian()) }
            synchronized(m) { m.swipe(7, w0, create = true)?.observe(alts, 0, 0, false); m.touched() }
        }
    }
    private fun events(m: LearnerModel): Long = m.withSwipes { it[7]?.events ?: -1L }

    @Test fun theSwipeLearnersAreInTheLearnerFileAndComeBackWhole() {
        val m = LearnerModel(); swiped(m, 40)
        val s = store(m); assertEquals(SecureStore.State.READY, s.load()); assertTrue(s.save(force = true))
        val back = LearnerModel(); assertEquals(SecureStore.State.READY, store(back).load())
        assertEquals(40L, events(back))
        assertContentEquals(m.encode(), back.encode(), "every number of the swipe learner is in the file")
    }

    @Test fun aSwipeIsAChangeThatMakesTheStoreWriteAgain() {
        val m = LearnerModel(); swiped(m, 5)
        val s = store(m); s.load(); assertTrue(s.save(force = true))
        assertFalse(s.save(force = false, minIntervalMs = 0), "nothing changed: nothing is written")
        swiped(m, 1, seed = 2)
        assertTrue(s.save(force = false, minIntervalMs = 0), "one swipe is a change of the store")
        val back = LearnerModel(); store(back).load(); assertEquals(6L, events(back))
    }

    /** the directory as a kill would leave it at each phase of a save: the old file complete, a temporary file half written or complete */
    @Test fun aKillAtEveryPhaseOfASaveLeavesTheOldSwipeStateWhole() {
        val m = LearnerModel(); swiped(m, 10)
        val s = store(m); s.load(); assertTrue(s.save(force = true))
        val old = file.readBytes()
        swiped(m, 20, seed = 3)
        val snaps = LinkedHashMap<String, File>()
        SecureStore.onSavePhase = { _, phase -> snaps[phase] = File(dir.path + "-" + phase).also { copyOf(dir, it) } }
        assertTrue(s.save(force = true))
        SecureStore.onSavePhase = null
        assertEquals(setOf("tmp_open", "tmp_half", "tmp_full"), snaps.keys)
        for ((phase, snap) in snaps) {
            val f = File(snap, "vibeboard/learner.bin")
            assertContentEquals(old, f.readBytes(), "the real file at $phase")
            val m2 = LearnerModel(); val s2 = store(m2, f)
            assertEquals(SecureStore.State.READY, s2.load(), phase)
            assertEquals(10L, events(m2), "what the old file held, at $phase")
            snap.deleteRecursively()
        }
        val m3 = LearnerModel(); store(m3).load(); assertEquals(30L, events(m3))
    }

    @Test fun aCutOffFileIsNeverReplacedByAnEmptySwipeLearner() {
        val m = LearnerModel(); swiped(m, 10)
        val s = store(m); s.load(); s.save(force = true)
        val whole = file.readBytes()
        file.writeBytes(whole.copyOf(whole.size / 2))
        val m2 = LearnerModel(); val s2 = store(m2)
        assertEquals(SecureStore.State.UNREADABLE, s2.load())
        swiped(m2, 1)
        assertFalse(s2.save(force = true), "nothing is written over a file that cannot be read")
        assertEquals(whole.size / 2, file.readBytes().size)
    }

    @Test fun anOlderCopyOfTheLearnerMergesItsSwipeEvidence() {
        val m = LearnerModel(); swiped(m, 10)
        val older = m.encode()   // the file or a backup of an earlier time; reading format 4 is covered by LearnerMigrationTest
        val into = LearnerModel(); swiped(into, 3, seed = 9)
        assertTrue(into.mergeOlder(older))
        assertEquals(13L, events(into), "the older copy's swipe evidence is added to what is in memory")
    }
}
