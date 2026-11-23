// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

import dev.vibeboard.typing.CorrectionModel.Companion.MID
import dev.vibeboard.typing.CorrectionModel.Companion.START
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What the tracker reports as the fate of each committed word, from the hooks alone (no keyboard): a fake editor text and clock. */
class CorrectionTrackerTest {
    private val out = ArrayList<CorrectionTracker.Outcome>()
    private var clock = 0L
    private val t = CorrectionTracker({ out.add(it) }, { clock })
    private var field = StringBuilder()

    private fun before(n: Int): CharSequence = field.toString().takeLast(n)

    /** types [typed] at the end, commits it as [chosen] and adds a space */
    private fun commit(typed: String, chosen: String = typed, pick: Boolean = false, pending: String? = null, pos: Int = MID) {
        field.append(typed) // composing text is in the field when the commit hook runs
        t.onCommit(typed, chosen, pick, pending, pos, ::before)
        field.setLength(field.length - typed.length); field.append(chosen).append(' ')
        clock += 1000
    }

    /** Backspace over the space: the last word is re-opened */
    private fun reopenLast(): String {
        field.setLength(field.length - 1)
        val w = field.toString().substringAfterLast(' ')
        t.onResume(w, field.toString().dropLast(w.length))
        field.setLength(field.length - w.length)
        return w
    }

    private fun one(): CorrectionTracker.Outcome { t.endField(); return out.single() }

    @Test fun typedAndLeftCountsAgainst() {
        commit("wont")
        val o = one()
        assertEquals("wont", o.outcome); assertTrue(!o.create); assertNull(o.undoOf)
    }

    @Test fun pickingAnotherWordInsteadOfTheTypedStringIsACorrection() {
        commit("so"); commit("wont", "won't", pick = true)
        t.endField()
        val o = out.last()
        assertEquals("won't", o.outcome); assertTrue(o.create)
    }

    @Test fun aCompletionPickSaysNothing() {
        commit("hel", "hello", pick = true)
        t.endField(); assertTrue(out.isEmpty())
    }

    @Test fun reopeningAndPickingIsACorrection() {
        commit("so"); commit("wont")
        reopenLast()
        commit("wont", "won't", pick = true)
        t.endField()
        assertEquals(listOf("so", "won't"), out.map { it.outcome })
        assertTrue(out[1].create)
    }

    @Test fun reopeningAndRetypingIsACorrectionAndKeepsThePosition() {
        commit("wont", pos = START); commit("go")
        // Backspace over "go " and "wont ": the cursor goes back through go (deleted) into wont
        reopenLast() // go
        t.onResume("wont", "") // Backspace went on through go into wont
        field.setLength(0)
        commit("won't")       // retyped in place (all letters deleted, typed anew)
        t.endField()
        val o = out.single { it.typed == "wont" }
        assertEquals("won't", o.outcome); assertTrue(o.create); assertEquals(START, o.pos)
        assertTrue(out.none { it.typed == "go" }, "the deleted word says nothing")
    }

    @Test fun retypedWithoutAReopeningCountsOnlyIfTheOldWordIsGone() {
        commit("so"); commit("teh")
        field.setLength(field.length - 4) // "teh " deleted by Backspace without the keyboard re-opening it
        field.append("the")
        t.onCommit("the", "the", false, null, MID, ::before) { "" }
        t.endField()
        assertEquals("the", out.single { it.typed == "teh" }.outcome)
        assertTrue(out.none { it.typed == "the" }, "no occurrence of its own")
        // a word typed in front of the last one (the cursor moved before it) is a new word, not a retype
        out.clear(); field.setLength(0)
        commit("so"); commit("teh")
        t.onCommit("the", "the", false, null, MID, { n -> "so the".takeLast(n) }) { " teh " }
        t.endField()
        assertEquals(listOf("so", "teh", "the"), out.map { it.outcome })
    }

    @Test fun theSameWordReopenedTwiceStaysOpen() {
        commit("form", pos = START)
        reopenLast()
        t.onResume("form", "") // the keyboard resumes the same word once more
        commit("from")
        t.endField()
        assertEquals("from", out.single().outcome); assertTrue(out.single().create)
    }

    @Test fun editingInPlaceAndTappingAwayIsACorrection() {
        commit("so"); commit("teh"); commit("cat")
        // tap into teh: the editor's text before it is "so "
        t.onResume("teh", "so ")
        t.onFinishComposing("the")
        t.endField()
        assertEquals("the", out.single { it.typed == "teh" }.outcome)
    }

    @Test fun aRephraseIsNoCorrection() {
        commit("good"); reopenLast(); commit("great")
        t.endField(); assertTrue(out.isEmpty())
    }

    @Test fun backspaceRevertOfAnAutomaticCorrectionIsAnUndo() {
        commit("wont", "won't")
        t.onRevert("wont", "won't")
        val o = one()
        assertEquals("wont", o.outcome); assertEquals("won't", o.undoOf)
    }

    @Test fun reopeningAnAutomaticCorrectionAndTappingTheTypedStringIsAnUndo() {
        commit("so"); commit("wont", "won't")
        reopenLast()
        commit("won't", "wont", pick = true)
        t.endField()
        assertEquals("won't", out.last().undoOf); assertEquals("wont", out.last().outcome)
    }

    @Test fun tappingTheTypedStringBeforeSpaceInsteadOfThePendingCorrectionIsAnUndo() {
        commit("wont", "wont", pick = true, pending = "won't")
        assertEquals("won't", one().undoOf)
    }

    @Test fun anAutomaticCorrectionThatStaysIsKept() {
        commit("wont", "won't")
        val o = one()
        assertEquals("won't", o.outcome); assertTrue(!o.create)
    }

    @Test fun aWordReopenedAfterTheWindowIsNotOurs() {
        commit("so"); commit("wont")
        clock += CorrectionTracker.WINDOW_MS + 1
        reopenLast()
        commit("wont", "won't", pick = true)
        t.endField()
        assertEquals(listOf("so", "wont"), out.map { it.outcome }, "both finished as typed when they expired; the late change is not learned")
    }

    @Test fun anotherWordWithTheSameTextElsewhereIsNotConfused() {
        commit("wont"); commit("and"); commit("wont")
        reopenLast()   // the second one
        commit("wont", "won't", pick = true)
        t.endField()
        assertEquals(listOf("wont", "and", "won't"), out.map { it.outcome })
    }
}
