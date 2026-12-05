// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.fixmsg

import android.view.inputmethod.CorrectionInfo
import android.view.inputmethod.ExtractedText
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnectionWrapper
import dev.vibeboard.engine.fixmsg.FixCandidate
import dev.vibeboard.engine.fixmsg.FixField
import dev.vibeboard.engine.fixmsg.Proposal
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The flash of a fix: every applied change is announced to the text field with InputConnection.commitCorrection(CorrectionInfo(offset, old, new)), the call the keyboard makes for
 * an ordinary autocorrection, once per change, with the offset of the corrected word in the NEW text; a text view draws a fading highlight behind the word for it.
 */
@RunWith(RobolectricTestRunner::class)
class FixFlashTest {
    /** a text field behind an input connection: keeps a text and a selection, applies commitText, records every commitCorrection */
    private class Field(var text: String) : InputConnectionWrapper(null, false) {
        var s = 0; var e = 0
        val corrections = ArrayList<CorrectionInfo>()
        override fun getExtractedText(request: ExtractedTextRequest?, flags: Int): ExtractedText =
            ExtractedText().also { it.text = text; it.startOffset = 0; it.partialStartOffset = -1; it.selectionStart = s; it.selectionEnd = e }
        override fun setSelection(start: Int, end: Int): Boolean { s = start; e = end; return true }
        override fun commitText(t: CharSequence?, newCursorPosition: Int): Boolean { text = text.substring(0, s) + t + text.substring(e); s = s + t!!.length; e = s; return true }
        override fun beginBatchEdit() = true
        override fun endBatchEdit() = true
        override fun finishComposingText() = true
        override fun commitCorrection(info: CorrectionInfo?): Boolean { corrections.add(info!!); return true }
    }

    private fun prop(text: String, word: String, to: String): Proposal { val at = text.indexOf(word); return Proposal(FixCandidate.SUB, Proposal.SPELLING, word, to, at, at + word.length, 5.0, "", "") }

    @Test fun oneCorrectionPerAppliedChangeWithItsPlaceInTheNewText() {
        val text = "dont teh cat recieve it"
        val ps = listOf(prop(text, "dont", "don't"), prop(text, "teh", "the"), prop(text, "recieve", "receive"))
        val field = Field(text)
        val delays = ArrayList<Long>()
        val ed = IcEditor(field) { ms, run -> delays.add(ms); run() }
        assertEquals(FixField.Outcome.APPLIED, FixField.apply(ed, ed.read()!!, FixField.replacements(ps)))
        assertEquals("don't the cat receive it", field.text)
        assertEquals(3, field.corrections.size)                                                          // once per change
        assertEquals(listOf(0, 6, 14), field.corrections.map { it.offset })                              // where each corrected word is in the new text
        assertEquals(listOf("dont", "teh", "recieve"), field.corrections.map { it.oldText.toString() })
        assertEquals(listOf("don't", "the", "receive"), field.corrections.map { it.newText.toString() })
        for (c in field.corrections) assertEquals(c.newText.toString(), field.text.substring(c.offset, c.offset + c.newText.length))
        assertEquals(listOf(0L, IcEditor.FLASH_STEP_MS, 2 * IcEditor.FLASH_STEP_MS), delays)              // one highlight at a time in a text view: the flashes follow each other
    }

    @Test fun undoDoesNotFlash() {
        val text = "dont teh cat"
        val ps = listOf(prop(text, "dont", "don't"), prop(text, "teh", "the"))
        val field = Field(text)
        val ed = IcEditor(field) { _, run -> run() }
        FixField.apply(ed, ed.read()!!, FixField.replacements(ps))
        val before = field.corrections.size
        assertEquals(FixField.Outcome.APPLIED, FixField.undo(IcEditor(field) { _, run -> run() }, FixField.appliedList(text, ps), setOf(0, 1)))
        assertEquals("dont teh cat", field.text)
        assertEquals(before, field.corrections.size)
    }

    @Test fun theStaggerHasALimit() {
        val field = Field("x")
        val delays = ArrayList<Long>()
        val ed = IcEditor(field) { ms, run -> delays.add(ms); run() }
        repeat(20) { ed.correction(it, "a", "b") }
        assertEquals(20, field.corrections.size)
        assertTrue(delays.max() == IcEditor.FLASH_STEP_MS * IcEditor.FLASH_STEPS)
    }
}
