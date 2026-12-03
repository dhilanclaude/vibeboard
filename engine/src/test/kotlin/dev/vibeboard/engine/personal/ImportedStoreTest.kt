// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.personal

import java.io.ByteArrayInputStream
import java.util.zip.GZIPInputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Import words in the personal store: an imported word is known at once, is private (never in the backup copy or file, never in the numbers), survives "forget the last
 * hour", fading and a restart of the keyboard, and goes when the user removes it. All words here are synthetic.
 */
class ImportedStoreTest {
    private fun words(m: PersonalModel) = ArrayList<String>().also { l -> m.forEachWord { w, _ -> l += w } }.sorted()
    private fun entries(m: PersonalModel, includeImported: Boolean = false) = ArrayList<String>().also { l -> m.forEachEntry(includeImported) { w, _ -> l += w } }.sorted()
    private fun plain(bytes: ByteArray): String = String(GZIPInputStream(ByteArrayInputStream(bytes)).readBytes(), Charsets.ISO_8859_1)
    private fun typedStore(): PersonalModel = PersonalModel().also { m -> repeat(3) { m.observe("hello", null, null, 100); m.observe("world", "hello", null, 100) } }

    @Test fun anImportedWordIsKnownAtOnceAndFlagged() {
        val m = typedStore()
        assertTrue(m.importWord("zorblat", 100))
        assertFalse(m.importWord("zorblat", 100), "a second import makes nothing new")
        assertTrue(m.userF("zorblat") in 100..140)
        assertTrue(m.isImported("zorblat"))
        assertFalse(m.isImported("hello"))
        assertEquals(listOf("zorblat"), m.importedWords())
        assertTrue("zorblat" in words(m), "the decoder's user words see it")
        assertEquals(0, m.continuations(listOf("zorblat"), 5).size)
    }

    @Test fun aTypedWordThatIsImportedAgainIsOnlyVouchedAndStaysTyped() {
        val m = typedStore()
        assertFalse(m.importWord("hello", 100))
        assertFalse(m.isImported("hello"), "what the user typed stays theirs and is backed up as before")
    }

    @Test fun importedWordsAreNotInTheNumbersOrTheCleanUp() {
        val m = typedStore(); m.importWord("zorblat", 100); m.importWord("quixle", 100)
        assertEquals(listOf("hello", "world"), entries(m))
        assertEquals(listOf("hello", "quixle", "world", "zorblat"), entries(m, includeImported = true))
    }

    @Test fun theBackupCopyHasNoImportedWordAndNoPairWithOne() {
        val m = typedStore(); m.importWord("zorblat", 100)
        m.observe("hello", "zorblat", null, 101)            // a typed word after an imported one: a pair that names it
        val transport = m.encode(withBuckets = false, forTransport = true)
        assertFalse(plain(transport).contains("zorblat"), "not in the bytes")
        val back = PersonalModel(); assertTrue(back.mergeOlder(transport))
        assertFalse(back.isImported("zorblat")); assertEquals(-1, back.userF("zorblat")); assertEquals(0.0, back.countOf("zorblat"))
        assertEquals(0.0, back.countOf("hello", "zorblat"), "the pair that names it is left out too")
        assertEquals(m.userF("hello"), back.userF("hello"), "typed words come back")
        assertEquals(m.countOf("world", "hello"), back.countOf("world", "hello"), 1e-3)
        // the local file keeps it, with the flag
        val local = PersonalModel(); assertTrue(local.mergeOlder(m.encode(withBuckets = true)))
        assertTrue(local.isImported("zorblat")); assertTrue(local.userF("zorblat") >= 100)
        assertTrue(plain(m.encode(withBuckets = true)).contains("zorblat"))
    }

    @Test fun aStoreWithOnlyImportedWordsGivesAnEmptyTransport() {
        val m = PersonalModel(); m.importWord("zorblat", 100)
        val back = PersonalModel(); assertTrue(back.mergeOlder(m.encode(withBuckets = false, forTransport = true)))
        assertTrue(back.isEmpty())
    }

    @Test fun forgetTheLastHourAndFadingLeaveImportedWords() {
        val m = PersonalModel(PersonalParams(halfLifeWords = 5.0))
        m.importWord("zorblat", 100)
        for (i in 0 until 400) m.observe("w" + (i % 7), null, null, 100L + i / 50)
        m.compact(500)
        assertTrue(m.isImported("zorblat"), "fading never drops an imported word")
        assertTrue(m.userF("zorblat") >= 100)
        m.forgetSince(0)
        assertTrue(m.isImported("zorblat"), "forget the last hour or day leaves it")
    }

    @Test fun removingImportedWordsLeavesTypedOnes() {
        val m = typedStore(); m.importWord("zorblat", 100); m.importWord("quixle", 100)
        assertEquals(1, m.removeImported(listOf("zorblat", "hello")), "hello was typed: it stays")
        assertEquals(listOf("quixle"), m.importedWords()); assertTrue(m.userF("hello") >= 100)
        assertEquals(1, m.removeImported(m.importedWords()))
        assertTrue(m.importedWords().isEmpty())
        assertEquals(-1, m.userF("zorblat"))
    }

    @Test fun usingAnImportedWordKeepsItImported() {
        val m = typedStore(); m.importWord("zorblat", 100)
        repeat(3) { m.observe("zorblat", "hello", null, 102) }
        assertTrue(m.isImported("zorblat"), "the flag stays: the word is never in a backup")
        assertTrue(m.countOf("zorblat") > 1.0)
    }
}
