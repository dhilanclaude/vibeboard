// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.fixmsg

import kotlin.test.Test
import kotlin.test.assertEquals

/** "Undo all" of the review with a struck-through chip: the changes that still hold are put back, the one the person edited over stays as they left it. */
class FixUndoAllStruckTest {
    private class Fake(var text: String) : FieldEditor {
        override fun read(): FieldSnapshot? = FieldSnapshot(text, 0, 0)
        override fun finishComposing() {}
        override fun beginBatch() {}
        override fun endBatch() {}
        override fun replace(start: Int, end: Int, text: String): Boolean { this.text = this.text.substring(0, start) + text + this.text.substring(end); return true }
        override fun select(start: Int, end: Int): Boolean = true
    }

    private fun prop(text: String, word: String, to: String): Proposal {
        val at = text.indexOf(word)
        return Proposal(FixCandidate.SUB, Proposal.SPELLING, word, to, at, at + word.length, 5.0, "", "")
    }

    @Test fun undoAllPutsBackTheChangesThatStillHoldAndLeavesTheEditedOne() {
        val text = "teh cat and recieve it"
        val ps = listOf(prop(text, "teh", "the"), prop(text, "recieve", "receive"))
        val f = Fake(text)
        FixField.apply(f, f.read()!!, FixField.replacements(ps))
        val applied = FixField.appliedList(text, ps)
        f.text = f.text.replace("receive", "recieved")                                    // the second change was edited over: struck through
        val (out, ids) = FixField.undoAll(f, applied)
        assertEquals(FixField.Outcome.APPLIED, out, "Undo all does nothing at all because one chip is struck through")
        assertEquals(setOf(0), ids)
        assertEquals("teh cat and recieved it", f.text)
    }

    @Test fun undoAllWithNothingLeftThatHoldsChangesNothing() {
        val text = "teh cat"
        val ps = listOf(prop(text, "teh", "the"))
        val f = Fake(text)
        FixField.apply(f, f.read()!!, FixField.replacements(ps))
        val applied = FixField.appliedList(text, ps)
        f.text = "thx cat"
        assertEquals(FixField.Outcome.CHANGED_BEFORE, FixField.undoAll(f, applied).first)
        assertEquals("thx cat", f.text)
    }
}
