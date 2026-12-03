// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.personal

import dev.vibeboard.engine.personal.PersonalModel
import dev.vibeboard.typing.LearnedCapitals
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The list of what the keyboard has learned (Your data and privacy): the search, the counts per kind, and the capitals list that the screen reads. Synthetic words only. */
class LearnedEntriesTest {
    private fun item(k: LearnedKind, t: String) = LearnedItem(k, t, "")

    private val all = listOf(
        item(LearnedKind.WORDS, "garden"), item(LearnedKind.WORDS, "Gardner"), item(LearnedKind.WORDS, "tea"),
        item(LearnedKind.SIGNS, "@gardener"), item(LearnedKind.SIGNS, "/gtest"), item(LearnedKind.ADDRESSES, "https://example.org/garden"),
        item(LearnedKind.CAPITALS, "Zorbland"), item(LearnedKind.CORRECTIONS, "teh → the"),
    )

    @Test fun theSearchMatchesAnyPartOfTheTextWithoutRegardToCase() {
        assertTrue(LearnedEntries.matches(all[1], "gard"))
        assertTrue(LearnedEntries.matches(all[1], " GARD "))
        assertFalse(LearnedEntries.matches(all[2], "gard"))
        assertTrue(LearnedEntries.matches(all[2], ""))
        assertTrue(LearnedEntries.matches(all[2], "  "))
    }

    @Test fun theCountsPerKindFollowTheSearch() {
        val c = LearnedEntries.counts(all, "")
        assertEquals(3, c[LearnedKind.WORDS]); assertEquals(2, c[LearnedKind.SIGNS]); assertEquals(1, c[LearnedKind.ADDRESSES])
        assertEquals(1, c[LearnedKind.CAPITALS]); assertEquals(1, c[LearnedKind.CORRECTIONS])
        val g = LearnedEntries.counts(all, "garden")
        assertEquals(1, g[LearnedKind.WORDS]); assertEquals(1, g[LearnedKind.SIGNS]); assertEquals(1, g[LearnedKind.ADDRESSES]); assertEquals(0, g[LearnedKind.CAPITALS])
        assertEquals(listOf("@gardener"), LearnedEntries.filter(all, LearnedKind.SIGNS, "garden").map { it.text })
    }

    @Test fun everySignOfTheStoreIsListedAsItsOwnKind() {
        // the list reads one class of the store per sign: a sign added to the store without the list would be learned and never shown
        assertEquals(PersonalModel.SIGILS.length, PersonalModel.SIGILS.toSet().size)
        assertEquals(LearnedKind.values().toSet(), setOf(LearnedKind.WORDS, LearnedKind.CAPITALS, LearnedKind.SIGNS, LearnedKind.ADDRESSES, LearnedKind.CORRECTIONS, LearnedKind.HISTORY))
    }

    @Test fun theTypingHistoryIsListedSearchedAndCountedAsItsOwnKind() {
        val all = listOf(item(LearnedKind.WORDS, "garden"), item(LearnedKind.HISTORY, "gardening"), item(LearnedKind.HISTORY, "zorble"))
        assertEquals(2, LearnedEntries.counts(all, "")[LearnedKind.HISTORY])
        assertEquals(1, LearnedEntries.counts(all, "garden")[LearnedKind.HISTORY])
        assertEquals(listOf("gardening"), LearnedEntries.filter(all, LearnedKind.HISTORY, "garden").map { it.text })
    }

    @Test fun hidingDictionaryWordsKeepsOnlyWhatTheDictionaryDoesNotKnow() {
        val dict = setOf("garden", "tea", "don't")
        val list = listOf(
            item(LearnedKind.WORDS, "garden"), item(LearnedKind.WORDS, "Tea"), item(LearnedKind.WORDS, "teh"), item(LearnedKind.WORDS, "Zorbland"),
            item(LearnedKind.WORDS, "don’t"), item(LearnedKind.HISTORY, "gardn"), item(LearnedKind.HISTORY, "garden"),
            item(LearnedKind.SIGNS, "@garden"), item(LearnedKind.CORRECTIONS, "tea → garden"), item(LearnedKind.CAPITALS, "Tea"),
        )
        val left = LearnedEntries.withoutDictionaryWords(list) { it in dict }
        // dictionary words go, case-insensitively and with a curly apostrophe; unknown words stay; kinds that are not words are never judged
        assertEquals(listOf("teh", "Zorbland", "gardn", "@garden", "tea → garden", "Tea"), left.map { it.text })
        assertEquals(list, LearnedEntries.withoutDictionaryWords(list) { false })
        assertEquals(emptyList(), LearnedEntries.withoutDictionaryWords(emptyList()) { true })
        assertEquals(2, LearnedEntries.counts(left, "")[LearnedKind.WORDS])
    }

    @Test fun theCapitalsListHasTheLearnedFormsAndAnEntryCanBeForgotten() {
        val m = LearnedCapitals.CapsModel()
        repeat(4) { m.observe("zorbland", "Zorbland", true) }
        m.observe("cat", "", true)
        assertEquals(listOf("zorbland" to "Zorbland"), m.learnedList())
        assertFalse(m.remove("nothing"))
        assertTrue(m.remove("Zorbland"))
        assertEquals(emptyList(), m.learnedList())
        assertEquals(1, m.size())
    }
}
