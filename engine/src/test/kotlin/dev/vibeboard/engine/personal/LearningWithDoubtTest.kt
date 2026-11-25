// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.personal

import dev.vibeboard.engine.decode.Lexicon
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.util.zip.GZIPInputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Learning with doubt (docs/engine-decoder.md): what the store does with strings that look like slips. All text here is synthetic. */
class LearningWithDoubtTest {
    private val lex = Lexicon.of("when" to 50000L, "then" to 40000L, "the" to 200000L, "there" to 30000L, "and" to 150000L, "rarely" to 3L, "tomorrow" to 20000L)
    private val hour = 500_000L

    private fun keep(m: PersonalModel, w: String, times: Int) { repeat(times) { m.observe(w, null, null, hour, suspect = SlipEvidence.suspect(lex, w)) } }
    private fun known(m: PersonalModel, w: String) = m.userF(w) >= 1

    @Test fun slipEvidenceTellsFragmentsAndTyposFromNamesAndWords() {
        assertEquals(SlipEvidence.FRAGMENT, SlipEvidence.kind(lex, "whe"))
        assertEquals(SlipEvidence.FRAGMENT, SlipEvidence.kind(lex, "tomorro"))
        assertEquals(SlipEvidence.NEIGHBOUR, SlipEvidence.kind(lex, "wnen"))
        assertEquals(SlipEvidence.NEIGHBOUR, SlipEvidence.kind(lex, "theer"))
        assertEquals(SlipEvidence.NONE, SlipEvidence.kind(lex, "when"), "a word the lexicon knows")
        assertEquals(SlipEvidence.NONE, SlipEvidence.kind(lex, "zorblat"), "a made-up name")
        assertEquals(SlipEvidence.NONE, SlipEvidence.kind(lex, "rar"), "the beginning of a rare word only")
        assertEquals(SlipEvidence.NONE, SlipEvidence.kind(lex, "w1n"), "not letters")
    }

    @Test fun aFragmentLeftTwiceOrThriceIsNotKnownButAMadeUpNameUsedTwiceIs() {
        val m = PersonalModel()
        keep(m, "whe", 3); keep(m, "zorblat", 2)
        assertFalse(known(m, "whe"), "three slip-like uses are 1.5 uses")
        assertTrue(m.doubts("whe"))
        assertTrue(known(m, "zorblat"))
        keep(m, "whe", 1)
        assertTrue(known(m, "whe"), "four slip-like uses: the user does mean it")
        assertFalse(m.doubts("whe"))
    }

    @Test fun theDelayForAGenuineWordNextToACommonWordIsTwoMoreUses() {
        val m = PersonalModel()
        assertEquals(SlipEvidence.NEIGHBOUR, SlipEvidence.kind(lex, "thenn"))
        var at = 0
        for (k in 1..6) { m.observe("thenn", null, null, hour, suspect = true); if (at == 0 && known(m, "thenn")) at = k }
        assertEquals(4, at)
        val n = PersonalModel(); n.observe("thenn", null, null, hour, suspect = false); n.observe("thenn", null, null, hour, suspect = true)
        assertFalse(known(n, "thenn"), "one ordinary and one slip-like use are 1.5 uses: not yet")
    }

    @Test fun aWordTheUserFixesMoreOftenThanKeepsStopsBeingKnownUnlessVouchedFor() {
        val m = PersonalModel()
        keep(m, "zorblat", 2)
        assertTrue(known(m, "zorblat"))
        m.noteFixed("zorblat")
        assertTrue(known(m, "zorblat"), "fixed once after two keeps")
        assertTrue(m.noteFixed("zorblat"), "fixed twice: not known any more")
        assertFalse(known(m, "zorblat"))
        assertTrue(m.doubts("zorblat"))
        keep(m, "zorblat", 2)
        assertTrue(known(m, "zorblat"), "kept again: fixes are no longer more than half the keeps")
        // the user vouches (restore, add to my words, keep in the clean-up): never doubted again
        m.markKnown("zorblat")
        repeat(8) { m.noteFixed("zorblat") }
        assertTrue(known(m, "zorblat"))
        assertFalse(m.doubts("zorblat"))
    }

    @Test fun restoringAWordMakesItKnownAtOnce() {
        val m = PersonalModel()
        keep(m, "whe", 1)
        assertFalse(known(m, "whe"))
        assertTrue(m.markKnown("whe"))
        assertTrue(known(m, "whe"))
    }

    private fun version(bytes: ByteArray): Int = DataInputStream(GZIPInputStream(ByteArrayInputStream(bytes))).use { it.readInt(); it.readByte().toInt() }

    @Test fun theEvidenceSurvivesTheFileAndAStoreWithoutItIsWrittenAsBefore() {
        val plain = PersonalModel(); keep(plain, "zorblat", 3)
        assertTrue(version(plain.encode(true)) <= 2, "no evidence: readable by older builds")
        val m = PersonalModel(); keep(m, "whe", 3); keep(m, "zorblat", 2); m.noteFixed("zorblat"); m.noteFixed("zorblat")
        val bytes = m.encode(true)
        assertEquals(3, version(bytes))
        val back = PersonalModel(); assertTrue(back.mergeOlder(bytes))
        assertFalse(known(back, "whe")); assertTrue(back.doubts("whe")); assertTrue(back.doubts("zorblat"))
        keep(back, "whe", 1)
        assertTrue(known(back, "whe"))
        var entries = 0; back.forEachEntry { _, i -> entries++; assertTrue(i.uses >= 2) }
        assertEquals(2, entries)
    }

    @Test fun anOldStoreIsReadAsBefore() {
        val old = PersonalModel(); keep(old, "xyzzy", 2)
        val bytes = old.encode(false)
        val back = PersonalModel(); assertTrue(back.mergeOlder(bytes))
        assertTrue(known(back, "xyzzy"))
    }
}
