// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.strip

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NeverEmptyTest {
    private fun w(suggestions: Boolean = true, nextWord: Boolean = true, app: Boolean = false, composing: Boolean = false, selection: Boolean = false, cursor: Boolean = true,
                  batch: Boolean = false, slow: Boolean = false, spaces: Boolean = true) =
        NeverEmpty.wanted(suggestions, nextWord, app, composing, selection, cursor, batch, slow, spaces)

    @Test fun anOrdinaryFieldWithSuggestionsOnIsFilled() = assertTrue(w())

    @Test fun whereSuggestionsAreOffOrTheAppSuppliesItsOwnTheStripStays() {
        assertFalse(w(suggestions = false))
        assertFalse(w(nextWord = false))
        assertFalse(w(app = true))
    }

    @Test fun nothingIsAskedWhileAWordIsComposedOrTextSelectedOrTheCursorIsUnknownOrABatchIsRunning() {
        assertFalse(w(composing = true))
        assertFalse(w(selection = true))
        assertFalse(w(cursor = false))
        assertFalse(w(batch = true))
        assertFalse(w(slow = true))
        assertFalse(w(spaces = false))
    }

    @Test fun heldBackspaceRefreshesTheStripAtMostOnceInTheInterval() {
        assertFalse(NeverEmpty.heldRefreshDue(1000, 700))
        assertTrue(NeverEmpty.heldRefreshDue(1000, 600))
        assertTrue(NeverEmpty.heldRefreshDue(1000, 0))
    }

    @Test fun theSameFillIsNotAskedTwiceForTheSameStripAndCursor() {
        assertTrue(NeverEmpty.duplicate(true, 5, 5, 1100, 1000))
        assertFalse(NeverEmpty.duplicate(true, 5, 5, 1400, 1000), "late enough: a new request")
        assertFalse(NeverEmpty.duplicate(true, 6, 5, 1100, 1000), "the cursor moved")
        assertFalse(NeverEmpty.duplicate(false, 5, 5, 1100, 1000), "another strip")
    }
}
