// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.personal

import dev.vibeboard.engine.decode.Lexicon
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * How fast a string the user fixes by hand loses the store's protection (docs/engine-decoder.md, "What the user fixes by hand"): the numbers of the rule as it
 * stands, and the store's numbers-only view of an entry that the fix log records. All text is synthetic.
 */
class FixProtectionTest {
    private val lex = Lexicon.of("when" to 50000L, "the" to 200000L)
    private val hour = 500_000L

    private fun keep(m: PersonalModel, w: String, times: Int) { repeat(times) { m.observe(w, null, null, hour, suspect = false) } }
    private fun known(m: PersonalModel, w: String) = m.userF(w) >= 1
    private fun fixesToLose(uses: Int): Int {
        val m = PersonalModel(); keep(m, "zorp", uses)
        var f = 0
        while (known(m, "zorp") && f < 15) { m.noteFixed("zorp"); f++ }
        return f
    }

    @Test fun oneFixNeverRemovesTheProtectionOfAStringKeptTwiceOrMore() {
        for (n in 2..8) { val m = PersonalModel(); keep(m, "zorp", n); assertTrue(known(m, "zorp")); m.noteFixed("zorp"); assertTrue(known(m, "zorp"), "kept $n times, fixed once") }
    }

    @Test fun fixesNeededToLoseTheProtection() {
        assertEquals(listOf(2, 2, 3, 3, 4, 4, 5), (2..8).map { fixesToLose(it) }, "kept 2..8 times: more than half as many fixes as kept uses")
    }

    @Test fun aFixedStringKeptAgainIsKnownAgain() {
        val m = PersonalModel(); keep(m, "zorp", 2); m.noteFixed("zorp"); m.noteFixed("zorp")
        assertTrue(!known(m, "zorp"))
        keep(m, "zorp", 2)   // kept 4 times against 2 fixes
        assertTrue(known(m, "zorp"))
    }

    @Test fun theEntryAsNumbers() {
        val m = PersonalModel()
        assertNull(m.entryOf("zorp"), "no entry")
        keep(m, "zorp", 1); assertEquals(listOf(1, 0, 0), m.entryOf("zorp")!!.toList(), "kept once: counted, not known")
        keep(m, "zorp", 1); assertEquals(listOf(2, 0, 1), m.entryOf("zorp")!!.toList(), "kept twice: known")
        m.noteFixed("zorp"); m.noteFixed("zorp"); assertEquals(listOf(2, 2, 2), m.entryOf("zorp")!!.toList(), "fixed twice after two keeps: doubted")
        m.markKnown("zorp"); assertEquals(3, m.entryOf("zorp")!![2], "vouched")
    }
}
