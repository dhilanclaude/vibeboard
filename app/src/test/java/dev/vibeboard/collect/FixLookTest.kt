// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import dev.vibeboard.engine.decode.EditClass
import dev.vibeboard.engine.decode.Hypothesis
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The fix log (schema 41): numbers about a word the user changed by hand or restored, from hand-made decisions. All text is synthetic. */
class FixLookTest {
    private fun h(text: String, score: Double, lit: Boolean = false) = Hypothesis(text, 0.0, 0.0, score, lit, 1)
    // the decoder's full ranking, best first: cat, cut, cst (the typed string), cast
    private val ranked = listOf(h("cat", -9.0), h("cut", -9.5), h("cst", -10.0, lit = true), h("cast", -12.0))
    private fun snap(output: Int, status: Int = 1, uses: Int = 3, fixes: Int = 0) = FixSnap(ranked, output, EditClass.QWERTY, status, uses, fixes, 4)
    private val dict: (String) -> Int = { if (it == "cat") 3 else if (it == "cut") 1 else 0 }
    private fun fixed(how: Int = CorrHow.RETYPED) = TuningOutcome(0, CommitKind.SPACE, false, fixedLater = true)
    private fun cas(asked: Int, inTime: Int) = CascadeLog(asked = asked, inTime = inTime)

    @Test fun aWordTheKeyboardLeftAsTypedAndTheUserFixed() {
        val f = FixLook.fill("cst", "cst", "cat", fixed(), CorrHow.RETYPED, snap(output = 2), cas(1, 1), dict)!!
        assertEquals(FixLook.RETYPED, f.how); assertEquals(0, f.rank); assertEquals(1.0f, f.lead)
        assertEquals(EditClass.NEIGHBOR, f.cls, "s is next to a"); assertEquals(EditClass.SAME, f.corrCls, "the typed string was kept")
        assertEquals(3, f.dict); assertEquals(3, f.len)
        assertEquals(listOf(1, 3, 0), listOf(f.typedStatus, f.typedUses, f.typedFixes)); assertEquals(listOf(1, 1), listOf(f.asked, f.inTime)); assertEquals(4, f.posture)
    }

    @Test fun aCorrectionTheUserTookBack() {
        val f = FixLook.fill("cst", "cat", "cst", TuningOutcome(0, CommitKind.SPACE, true, undone = true), CorrHow.AUTO, snap(output = 0), cas(1, 0), dict)!!
        assertEquals(FixLook.RESTORED, f.how); assertEquals(2, f.rank); assertEquals(-1.0f, f.lead, "the typed string trailed the output")
        assertEquals(EditClass.SAME, f.cls); assertEquals(EditClass.NEIGHBOR, f.corrCls, "what the decoder changed"); assertEquals(0, f.dict)
        assertEquals(listOf(1, 0), listOf(f.asked, f.inTime))
    }

    @Test fun aCorrectionFixedLaterAndAPick() {
        val f = FixLook.fill("cst", "cat", "cut", fixed(), CorrHow.PICKED, snap(output = 0), null, dict)!!
        assertEquals(FixLook.PICKED, f.how); assertEquals(1, f.rank); assertEquals(-0.5f, f.lead)
        assertEquals(EditClass.FAR, f.cls, "s for u: not neighbors"); assertEquals(EditClass.NEIGHBOR, f.corrCls); assertEquals(1, f.dict)
        assertEquals(listOf(-1, -1), listOf(f.asked, f.inTime), "nothing recorded about the model")
    }

    @Test fun aFinalWordThatWasNotACandidate() {
        val f = FixLook.fill("cst", "cst", "cart", fixed(), CorrHow.RETYPED, snap(output = 2), null, dict)!!
        assertEquals(-1, f.rank); assertNull(f.lead); assertEquals(EditClass.SEVERAL, f.cls)
    }

    @Test fun aCandidateTheDecoderHadAsAUserWordCountsForTheUsersStore() {
        val r = listOf(Hypothesis("cat", 0.0, 0.0, -9.0, false, 1, 0.0, true), h("cst", -10.0, lit = true))
        val f = FixLook.fill("cst", "cst", "cat", fixed(), CorrHow.RETYPED, FixSnap(r, 1, EditClass.QWERTY, 0, 0, 0, 0), null, { 1 })!!
        assertEquals(3, f.dict, "in the main dictionary and a user word of the decision")
        assertEquals(1, FixLook.fill("cst", "cst", "cart", fixed(), CorrHow.RETYPED, FixSnap(r, 1, EditClass.QWERTY, 0, 0, 0, 0), null, { 1 })!!.dict, "not a candidate: the dictionaries as they are now")
    }

    @Test fun theLeadIsRoundedToQuarterNats() {
        val r = listOf(h("cat", -9.0), h("cst", -10.1, lit = true))
        val f = FixLook.fill("cst", "cst", "cat", fixed(), CorrHow.RETYPED, FixSnap(r, 1, EditClass.QWERTY, 0, 0, 0, 0), null, dict)!!
        assertEquals(1.0f, f.lead)
        assertEquals(1.25f, FixLook.fill("cst", "cst", "cat", fixed(), CorrHow.RETYPED, FixSnap(listOf(h("cat", -9.0), h("cst", -10.3, lit = true)), 1, EditClass.QWERTY, 0, 0, 0, 0), null, dict)!!.lead)
    }

    @Test fun nothingIsRecordedForAWordThatStoodOrWithoutWhatItNeeds() {
        assertNull(FixLook.fill("cst", "cat", "cat", TuningOutcome(0, CommitKind.SPACE, true), CorrHow.AUTO, snap(0), null, dict), "kept")
        assertNull(FixLook.fill("cst", "cat", "Cat", TuningOutcome(0, CommitKind.SPACE, true), CorrHow.AUTO, snap(0), null, dict), "kept, capital apart")
        assertNull(FixLook.fill("cst", "cat", null, fixed(), CorrHow.EDITED, snap(0), null, dict), "no final word")
        assertNull(FixLook.fill("cst", "cat", "cut", fixed(), CorrHow.RETYPED, null, null, dict), "no decision kept")
        assertNull(FixLook.fill(null, "cat", "cut", fixed(), CorrHow.RETYPED, snap(0), null, dict))
        assertNotNull(FixLook.fill("cst", "cat", "Cut", fixed(), CorrHow.RETYPED, snap(0), null, dict))
    }

    @Test fun capitalizationAloneIsAClassOfItsOwn() {
        val f = FixLook.fill("cat", "cat", "CAT", TuningOutcome(0, CommitKind.SPACE, false, fixedLater = true), CorrHow.RETYPED, snap(0), null, dict)!!
        assertEquals(EditClass.CAPS, f.cls)
        assertEquals(0, f.rank, "ranked by the letters, the case is ignored")
    }

    @Test fun theNeighborsOfALayoutComeFromItsGeometry() {
        val g = dev.vibeboard.engine.decode.KeyboardGeometry.standard()
        val near = FixLook.nearFrom(g)
        assertTrue(near('a'.code, 's'.code)); assertTrue(near('a'.code, 'q'.code)); assertTrue(near('z'.code, 's'.code))
        assertFalse(near('a'.code, 'e'.code)); assertFalse(near('a'.code, 'p'.code)); assertFalse(near('a'.code, 'a'.code))
    }
}
