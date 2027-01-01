// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FloorLmTest {
    private val lex = Lexicon.of("look" to 1000, "lol" to 100, "the" to 10000, "omg" to 50)

    /** scores each word as told, -40 for any other string */
    private class Told(val m: Map<String, Double>) : LanguageModel {
        override val name = "told"
        override fun score(context: List<String>, candidates: List<String>) = DoubleArray(candidates.size) { m[candidates[it]] ?: -40.0 }
    }

    private fun lp(w: String) = lex.lp[lex.indexOf(w)]

    @Test fun aWordBelowItsFloorIsRaisedToIt() {
        val base = Told(mapOf("lol" to -15.0, "look" to -1.0))
        val s = FloorLm(base, lex, null, 1.0).score(emptyList(), listOf("lol", "look", "omg"))
        assertEquals(lp("lol") - 1.0, s[0], 1e-12)     // raised
        assertTrue(s[0] > -15.0)
        assertEquals(-1.0, s[1], 0.0)                   // already above its floor: unchanged
        assertEquals(lp("omg") - 1.0, s[2], 1e-12)      // no score of the base (-40): the floor
    }

    @Test fun aFloorNeverLowersAScoreAndLeavesStringsOutsideTheLexicon() {
        val base = Told(mapOf("look" to -0.5, "zzz" to -30.0))
        val s = FloorLm(base, lex, null, 1.0).score(listOf("the"), listOf("look", "zzz"))
        assertEquals(-0.5, s[0], 0.0)
        assertEquals(-30.0, s[1], 0.0)
    }

    @Test fun theMarginMovesTheFloorAndOnlyLimitsItToTheNamedWords() {
        val base = Told(emptyMap())
        assertEquals(lp("lol") - 2.5, FloorLm(base, lex, null, 2.5).score(emptyList(), listOf("lol"))[0], 1e-12)
        val only = FloorLm(base, lex, setOf("lol"), 0.0).score(emptyList(), listOf("lol", "omg"))
        assertEquals(lp("lol"), only[0], 1e-12)
        assertEquals(-40.0, only[1], 0.0)
    }

    @Test fun theSwipeMarginIsTheDocumentedOne() {
        assertEquals(1.0, FloorLm.SWIPE_MARGIN, 0.0)
    }
}
