// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

import kotlin.test.Test
import kotlin.test.assertEquals

/** The rule of "Tap in a word goes to its end" without the editor (TapWordEnd.target). */
class TapWordEndRuleTest {
    private val long = 10_000L

    @Test fun inTheMiddleOfAWordTheEnd() {
        // "hello world", old cursor at 11, tap at 2 (2 before, 3 after)
        assertEquals(5, TapWordEnd.target(11, 11, 2, 2, 2, 3, long, long))
    }

    @Test fun theCursorWasAtTheEndOfThatWord() {
        assertEquals(-1, TapWordEnd.target(5, 5, 2, 2, 2, 3, long, long))
    }

    @Test fun atTheStartOrEndOrOutsideAWord() {
        assertEquals(-1, TapWordEnd.target(11, 11, 0, 0, 0, 5, long, long))
        assertEquals(-1, TapWordEnd.target(11, 11, 5, 5, 5, 0, long, long))
        assertEquals(-1, TapWordEnd.target(11, 11, 6, 6, 0, 0, long, long))
    }

    @Test fun selectionsAreLeftAlone() {
        assertEquals(-1, TapWordEnd.target(11, 11, 2, 4, 2, 3, long, long))
        assertEquals(-1, TapWordEnd.target(0, 11, 2, 2, 2, 3, long, long))
    }

    @Test fun oneStepAndNoMoveAreLeftAlone() {
        assertEquals(-1, TapWordEnd.target(3, 3, 2, 2, 2, 3, long, long))
        assertEquals(-1, TapWordEnd.target(1, 1, 2, 2, 2, 3, long, long))
        assertEquals(-1, TapWordEnd.target(2, 2, 2, 2, 2, 3, long, long))
        assertEquals(5, TapWordEnd.target(0, 0, 2, 2, 2, 3, long, long))
    }

    @Test fun tooSoonAfterTheKeyboardOrAnotherMove() {
        assertEquals(-1, TapWordEnd.target(11, 11, 2, 2, 2, 3, TapWordEnd.AFTER_KEYBOARD_MS - 1, long))
        assertEquals(5, TapWordEnd.target(11, 11, 2, 2, 2, 3, TapWordEnd.AFTER_KEYBOARD_MS, long))
        assertEquals(-1, TapWordEnd.target(11, 11, 2, 2, 2, 3, long, TapWordEnd.DRAG_MS - 1))
        assertEquals(5, TapWordEnd.target(11, 11, 2, 2, 2, 3, long, TapWordEnd.DRAG_MS))
    }

    @Test fun anUnknownCursorIsLeftAlone() {
        assertEquals(-1, TapWordEnd.target(-1, -1, 2, 2, 2, 3, long, long))
    }

    @Test fun theTapThatBringsTheKeyboardUpGoesToTheEndOfItsWord() {
        assertEquals(5, TapWordEnd.atStart(2, 2, 3), "he|llo")
        assertEquals(-1, TapWordEnd.atStart(0, 0, 5), "the start of a word")
        assertEquals(-1, TapWordEnd.atStart(5, 5, 0), "the end of a word")
        assertEquals(-1, TapWordEnd.atStart(5, 0, 0), "outside a word")
        assertEquals(-1, TapWordEnd.atStart(-1, 2, 3), "no cursor known")
    }
}
