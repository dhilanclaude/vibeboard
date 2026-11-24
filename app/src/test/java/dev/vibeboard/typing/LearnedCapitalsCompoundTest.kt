// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

import helium314.keyboard.latin.CapsMode
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Learned capitals inside hyphen compounds: each side is a word. Made-up words only. */
class LearnedCapitalsCompoundTest {
    @BeforeTest fun clean() { LearnedCapitals.model.clear(); LearnedCapitals.isDictionaryWord = { it in setOf("its", "ids", "was") } }
    @AfterTest fun reset() { LearnedCapitals.model.clear(); LearnedCapitals.isDictionaryWord = { true } }

    private fun use(typed: String, chosen: String = typed) = LearnedCapitals.observe(chosen, typed, CapsMode.OFF, true) { false }
    private fun caps(word: String, n: Int) = repeat(n) { use(word) }

    @Test fun `each learned side of a compound comes out in its form`() {
        caps("ZKQ", 3)
        assertEquals("ZKQ-based", LearnedCapitals.compoundFormFor("zkq-based"))
        assertEquals("non-ZKQ", LearnedCapitals.compoundFormFor("non-zkq"))
        assertEquals("ZKQ-to-ZKQ", LearnedCapitals.compoundFormFor("zkq-to-zkq"))
        assertEquals("ZKQ-", LearnedCapitals.compoundFormFor("zkq-"), "a trailing hyphen stays")
        assertEquals("ZKQs-based", LearnedCapitals.compoundFormFor("zkqs-based"), "the acronym plural of a side")
    }

    @Test fun `a side that was not learned in capitals is untouched`() {
        caps("ZKQ", 3)
        assertNull(LearnedCapitals.compoundFormFor("plain-words"))
        assertNull(LearnedCapitals.compoundFormFor("zkq"), "not a compound")
        assertNull(LearnedCapitals.compoundFormFor("x-ray-vuf"))
        caps("ZKQ", 0); LearnedCapitals.model.clear(); caps("ZKQ", 2)
        assertNull(LearnedCapitals.compoundFormFor("zkq-based"), "two uses are not enough")
    }

    @Test fun `a mixed case form keeps its own shape and a word typed both ways is not applied`() {
        caps("zQk", 3)
        assertEquals("zQk-based", LearnedCapitals.compoundFormFor("zqk-based"))
        LearnedCapitals.model.clear(); caps("ZKQ", 3); repeat(2) { use("zkq") }   // typed both ways
        assertNull(LearnedCapitals.compoundFormFor("zkq-based"))
    }

    @Test fun `undoing the form of a compound is a lower case use of its learned sides`() {
        caps("ZKQ", 3)
        assertEquals("ZKQ-based", LearnedCapitals.compoundFormFor("zkq-based"))
        use("zkq-based")   // committed as typed although a form was there: restored
        assertNull(LearnedCapitals.compoundFormFor("zkq-based"), "typed both ways now: offered, not applied")
    }
}
