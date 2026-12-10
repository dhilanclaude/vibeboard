// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The recorder of a password field's typed words: letters and apostrophes between separators; a separator or the field's end commits; anything else is no word. */
class PasswordWordsTest {
    private val got = ArrayList<String>()
    private val r = PasswordWords({ it == ','.code || it == '.'.code || it == '-'.code }, { got += it })
    private fun type(s: String) = s.forEach { r.typed(it.code) }

    @Test fun aRunEndsAtASeparatorOrTheFieldEnd() {
        type("marigold goldfinch.sparrow"); assertEquals(listOf("marigold", "goldfinch"), got)
        r.fieldEnded(); assertEquals(listOf("marigold", "goldfinch", "sparrow"), got)
        assertFalse(r.active())
    }

    @Test fun apostrophesAreWordLettersAndSurroundingOnesAreCut() {
        type("don't "); type("'quoted' "); assertEquals(listOf("don't", "quoted"), got)
    }

    @Test fun aRunWithADigitOrASymbolIsDropped() {
        type("tr0ub4dor "); type("ab#cd "); type("pass-word "); type("ok "); assertEquals(listOf("pass", "word", "ok"), got)
        type("x9 "); type("9x "); assertEquals(3, got.size)
    }

    @Test fun oneLetterAndVeryLongRunsAreNoWords() {
        type("a "); assertTrue(got.isEmpty())
        type("q".repeat(PasswordWords.MAX_RUN + 1) + " "); assertTrue(got.isEmpty())
        type("q".repeat(PasswordWords.MAX_RUN) + " "); assertEquals(1, got.size)
    }

    @Test fun backspaceRemovesTheLastLetterAndResetDropsTheRun() {
        type("worlds"); r.backspace(); r.fieldEnded(); assertEquals(listOf("world"), got)
        type("hidden"); r.reset(); r.fieldEnded(); type(" "); assertEquals(listOf("world"), got)
        type("a1"); r.backspace(); type(" "); assertEquals(listOf("world"), got, "a dropped run stays dropped until a separator")
    }

    @Test fun nothingIsHeldAfterACommit() {
        type("alpha "); assertFalse(r.active()); type("be"); assertTrue(r.active()); r.fieldEnded(); assertFalse(r.active())
    }
}
