// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.fixmsg

import kotlin.test.Test
import kotlin.test.assertEquals

/** The kinds a change of "Fix this message" is counted under (numbers only). Synthetic words. */
class FixKindsTest {
    private val none: (String) -> Boolean = { false }
    private fun kind(group: Int, typed: String, proposed: String, taught: (String) -> Boolean = none) = FixKinds.kindOf(group, typed, proposed, taught)

    @Test fun eachKindIsReachable() {
        assertEquals(FixKinds.SPELLING, kind(Proposal.SPELLING, "recieve", "receive"))
        assertEquals(FixKinds.CAPS, kind(Proposal.SPELLING, "monday", "Monday"))
        assertEquals(FixKinds.PUNCT, kind(Proposal.APOSTROPHE, "dont", "don't"))
        assertEquals(FixKinds.PUNCT, kind(Proposal.SPACE, "a lot", "alot"))
        assertEquals(FixKinds.WORD, kind(Proposal.SPELLING, "there", "their house over"))
        assertEquals(FixKinds.TAUGHT, kind(Proposal.SPELLING, "Zorblax", "Zorbax") { it == "Zorblax" })
        assertEquals(FixKinds.OTHER, kind(Proposal.SPELLING, "same", "same"))
    }

    @Test fun capsComesBeforeTaughtAndTaughtBeforeTheRest() {
        assertEquals(FixKinds.CAPS, kind(Proposal.SPELLING, "zorblax", "Zorblax") { true })
        assertEquals(FixKinds.TAUGHT, kind(Proposal.APOSTROPHE, "dont", "don't") { true })
    }

    @Test fun everyKindHasACounterNameShape() {
        assertEquals(6, FixKinds.ALL.size)
        assertEquals(FixKinds.ALL.size, FixKinds.ALL.toSet().size)
        for (k in FixKinds.ALL) assertEquals(true, Regex("[a-z]+").matches(k), k)
    }

    @Test fun distanceIsTheEditDistance() {
        assertEquals(0, FixKinds.distance("abc", "abc")); assertEquals(1, FixKinds.distance("abc", "abd")); assertEquals(2, FixKinds.distance("recieve", "receive"))
        assertEquals(3, FixKinds.distance("", "abc"))
    }
}
