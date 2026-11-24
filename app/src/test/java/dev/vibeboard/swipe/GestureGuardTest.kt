// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.swipe

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GestureGuardTest {
    private val kw = 108   // key width in px

    @Test fun aLongPressNeverBecomesASwipe() {
        val g = GestureGuard()
        g.down(500, 300, 'g'.code)
        assertFalse(g.moved(510, 305, kw, true))        // a holding finger drifts a little
        assertTrue(g.mayLongPress())
        g.longPressFired()                                 // the popup shows
        assertFalse(g.mayStartSwipe())
        // sliding far over other letters (to pick a popup entry, or anywhere): still a long press, no swipe start, forced or not
        assertFalse(g.moved(800, 300, kw, true))
        assertFalse(g.forceStart('k'.code))
        assertFalse(g.mayStartSwipe())
    }

    @Test fun aSwipeThatHasStartedNeverBecomesALongPress() {
        val g = GestureGuard()
        g.down(500, 300, 'g'.code)
        assertFalse(g.moved(530, 300, kw, true))           // 30 px: not yet
        assertTrue(g.moved(560, 300, kw, true))            // 60 px > half a key: the swipe has started (the caller cancels the timer)
        assertFalse(g.mayLongPress())
        g.longPressFired()                                 // a timer that fires anyway (it cannot: it was cancelled) changes nothing
        assertTrue(g.mayStartSwipe())
        assertFalse(g.forceStart('g'.code))                // still on the first key: HeliBoard's own start decides
        assertTrue(g.forceStart('h'.code))                 // on another letter: the swipe starts however slow the finger is
        assertFalse(g.moved(700, 300, kw, true))           // reported once
    }

    @Test fun aDiagonalMoveCountsByItsLength() {
        val g = GestureGuard()
        g.down(0, 0, 'a'.code)
        assertFalse(g.moved(38, 38, kw, true))             // 53.7 px < 54
        assertTrue(g.moved(39, 39, kw, true))              // 55.2 px
    }

    @Test fun numberKeysAreGuardedLikeLetters() {
        val g = GestureGuard()
        g.down(50, 80, '1'.code)
        assertTrue(g.moved(50, 200, kw, true))
        assertFalse(g.mayLongPress())
        assertTrue(g.forceStart('q'.code))
    }

    @Test fun otherKeysAndOtherModesAreNotGuarded() {
        val g = GestureGuard()
        g.down(540, 650, ' '.code)                         // the space bar's hold-then-slide stays as it is
        g.longPressFired(); assertTrue(g.mayStartSwipe())
        assertFalse(g.moved(800, 650, kw, true)); assertTrue(g.mayLongPress())
        g.down(1000, 500, -7)                              // Backspace (a negative key code): its delete swipe stays
        assertFalse(g.moved(700, 500, kw, true)); assertTrue(g.mayLongPress())
        g.down(500, 300, 'g'.code)                         // gestures not handled (swipe typing off): HeliBoard's behaviour
        assertFalse(g.moved(800, 300, kw, false)); assertTrue(g.mayLongPress())
        g.down(500, 300, 0)                                // no key
        assertFalse(g.moved(800, 300, kw, true))
    }

    @Test fun aNewFingerStartsFresh() {
        val g = GestureGuard()
        g.down(500, 300, 'g'.code); g.longPressFired()
        g.down(500, 300, 'g'.code)
        assertTrue(g.mayStartSwipe()); assertTrue(g.mayLongPress())
    }
}
