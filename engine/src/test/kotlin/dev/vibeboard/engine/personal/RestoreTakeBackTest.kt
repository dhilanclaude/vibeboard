// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.personal

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A restored word deleted right away: the store takes back what the restore kept (PersonalModel.observeRestored, takeBack; PersonalRecorder.dropRestored). Synthetic text. */
class RestoreTakeBackTest {
    private val hour = 500_000L
    private fun model() = PersonalModel(PersonalParams(halfLifeWords = Double.POSITIVE_INFINITY))

    /** everything a reader of the store can see, for the words and contexts of these tests */
    private fun seen(m: PersonalModel): String {
        val entries = ArrayList<String>()
        m.forEachEntry { w, i -> entries.add("$w u${i.uses} s${i.suspect} f${i.fixes} v${i.vouched} k${i.known} f${i.f}") }
        entries.sort()
        val c = m.counts()
        val keys = listOf(Triple("zorp", null, null), Triple("zorp", "big", null), Triple("zorp", "big", "a"), Triple("big", "a", null), Triple("a", null, null))
        return entries.joinToString("; ") + " | ${c.words} ${c.pairs} ${c.triples} ${c.starts} | " +
            keys.joinToString(" ") { (w, c1, c2) -> "%.3f".format(m.countOf(w, c1, c2)) } +
            " | ${"%.3f".format(m.startCountOf("zorp", Boundary.SENTENCE))} ${"%.3f".format(m.startCountOf("zorp", Boundary.SENTENCE, "a"))} | ${m.bucketHours().sorted()}"
    }

    private fun seed(m: PersonalModel) {
        m.observe("a", null, null, hour); m.observe("big", "a", null, hour); m.observe("a", null, null, hour); m.observe("big", "a", null, hour)
    }

    @Test fun aNewWordRestoredAndTakenBackLeavesNoTrace() {
        val m = model(); seed(m)
        val before = seen(m)
        val (known, undo) = m.observeRestored("zorp", "big", "a", hour + 1)
        assertTrue(known)
        assertTrue(m.userF("zorp") >= 0, "known at once")
        assertEquals(1.0, m.countOf("zorp", "big", "a"), 1e-9)
        assertTrue(m.takeBack(undo))
        assertEquals(before, seen(m))
        assertEquals(-1, m.userF("zorp"))
        assertEquals(listOf(hour), m.bucketHours().toList(), "the hour bucket the restore made is gone")
    }

    @Test fun aWordTheStoreHadKeepsItsEarlierUsesFixesAndPairs() {
        val m = model(); seed(m)
        m.observe("zorp", "big", "a", hour); m.noteFixed("zorp"); m.observe("zorp", null, null, hour, Boundary.SENTENCE, "a")
        val before = seen(m)
        val (_, undo) = m.observeRestored("zorp", "big", "a", hour)
        assertTrue(seen(m) != before)
        assertTrue(m.takeBack(undo))
        assertEquals(before, seen(m), "the use, the pair and triple counts, the fix and the vouching are as before")
    }

    @Test fun aRestoreAfterASentenceBoundaryTakesItsStartCountsBack() {
        val m = model(); seed(m)
        val before = seen(m)
        val (_, undo) = m.observeRestored("zorp", null, null, hour, Boundary.SENTENCE, "a")
        assertEquals(1.0, m.startCountOf("zorp", Boundary.SENTENCE, "a"), 1e-9)
        assertTrue(m.takeBack(undo))
        assertEquals(before, seen(m))
    }

    @Test fun nothingIsTakenBackOnceTheStoreChangedSince() {
        val m = model(); seed(m)
        val (_, undo) = m.observeRestored("zorp", "big", "a", hour)
        m.observe("a", null, null, hour)
        val now = seen(m)
        assertFalse(m.takeBack(undo))
        assertEquals(now, seen(m))
        val (_, undo2) = m.observeRestored("quix", null, null, hour)
        assertTrue(m.takeBack(undo2))
        assertFalse(m.takeBack(undo2), "only once")
    }

    @Test fun theRecorderForgetsTheRestoredWordSoTheNextWordDoesNotFollowIt() {
        val kept = ArrayList<String>()
        val r = PersonalRecorder { w, c1, _, restored -> kept.add((if (c1 == null) w else "$c1>$w") + if (restored) "!" else "") }
        r.onLearn("big", null)
        r.onLearn("zorp", "big", restored = true)
        assertEquals(listOf("big", "big>zorp!"), kept)
        assertFalse(r.dropRestored("other"))
        assertTrue(r.dropRestored("Zorp"))
        assertFalse(r.dropRestored("zorp"), "only once")
        r.onLearn("cat", "big")   // typed in the deleted word's place, after "big"
        r.endOfField()
        assertEquals(listOf("big", "big>zorp!", "big>cat"), kept)
    }
}
