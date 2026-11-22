// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PhoneLexiconTest {
    private fun f(l: List<Pair<String, Int>>, w: String) = l.firstOrNull { it.first == w }?.second

    @Test fun anEntryThatExistsOnlyInCapitalsKeepsAShareOfItsFrequency() {
        val l = PhoneLexicon.merge(listOf("IFK" to 87, "NASA" to 90, "Paris" to 120, "iPhone" to 100, "the" to 222))
        assertEquals(87 - PhoneLexicon.ACRONYM_PENALTY, f(l, "ifk"))
        assertEquals(90 - PhoneLexicon.ACRONYM_PENALTY, f(l, "nasa"))
        assertEquals(120, f(l, "paris"), "a capitalised name is not an acronym")
        assertEquals(100, f(l, "iphone"), "mixed case is not an acronym")
        assertEquals(222, f(l, "the"))
        // with the rule off, as before
        assertEquals(87, f(PhoneLexicon.merge(listOf("IFK" to 87), acronymRule = false, chat = false), "ifk"))
    }

    @Test fun aLowerCaseFormAndAnAcronymFormOfOneWordTakeTheHigherFrequency() {
        val l = PhoneLexicon.merge(listOf("PM" to 110, "pm" to 115, "OK" to 150, "ok" to 40))
        assertEquals(115, f(l, "pm")); assertEquals(150, f(l, "ok"))
    }

    @Test fun chatAbbreviationsAreWordsWithTheirOwnFrequencyUnlessTheDictionaryHasMore() {
        val l = PhoneLexicon.merge(listOf("BTW" to 100, "the" to 222, "tho" to 131))
        for ((w, _) in PhoneLexicon.CHAT_WORDS) assertTrue(f(l, w) != null, w)
        assertEquals(115, f(l, "btw")); assertEquals(125, f(l, "idk")); assertEquals(135, f(l, "tho"), "the listed frequency, the dictionary's 131 is lower")
        assertEquals(null, f(PhoneLexicon.merge(listOf("the" to 222), chat = false), "idk"))
        // a second merge of an earlier result (the cache) changes nothing
        val again = PhoneLexicon.merge(l)
        assertEquals(l.toSet(), again.toSet())
    }

    @Test fun contractionsWithoutTheApostropheAreReplacedAsBefore() {
        val l = PhoneLexicon.merge(listOf("dont" to 90, "don't" to 100, "im" to 80, "its" to 150))
        assertNull(f(l, "dont")); assertEquals(100, f(l, "don't")); assertEquals(80, f(l, "i'm")); assertEquals(150, f(l, "its"))
    }
}
