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

    @Test fun aStillFingerAtTheTimeoutGetsItsPopupForGood() {
        val g = GestureGuard()
        g.down(500, 300, 'g'.code, 1000)
        g.moved(503, 301, kw, true, 1040); g.moved(505, 302, kw, true, 1080)       // 5 px drift in 80 ms
        assertTrue(g.restingAt(1100, kw, true))                                    // a 100 ms timeout fires: resting
        g.longPressFired()
        assertFalse(g.mayStartSwipe())
        g.moved(800, 300, kw, true, 1200)                                          // then a fast slide: still a long press
        assertFalse(g.forceStart('k'.code)); assertFalse(g.restingAt(1250, kw, true) && g.mayStartSwipe())
    }

    @Test fun aFingerPastTheSlopAtTheTimeoutIsASwipeStarting() {
        val g = GestureGuard()
        g.down(500, 300, 'g'.code, 1000)
        g.moved(510, 300, kw, true, 1030); g.moved(520, 300, kw, true, 1060); g.moved(525, 300, kw, true, 1095)   // 25 px (0.23 key), slowing down
        assertFalse(g.restingAt(1100, kw, true))
        assertTrue(g.swipeStarted); assertFalse(g.mayLongPress()); assertTrue(g.mayStartSwipe())
        assertTrue(g.forceStart('h'.code))
    }

    @Test fun aFingerStillMovingAtTheTimeoutIsASwipeStartingEvenNearItsStart() {
        val g = GestureGuard()
        g.down(500, 300, 'g'.code, 1000)
        g.moved(500, 300, kw, true, 1050); g.moved(506, 300, kw, true, 1070); g.moved(512, 300, kw, true, 1090)   // 12 px in the last 40 ms = 2.8 keys/s
        assertFalse(g.restingAt(1100, kw, true))
    }

    @Test fun aSlowDriftUnderTheSlopIsResting() {
        val g = GestureGuard()
        g.down(500, 300, 'g'.code, 1000)
        for (k in 1..10) g.moved(500 + k, 300, kw, true, 1000L + 10 * k)           // 10 px in 100 ms = 0.9 keys/s, 0.09 key
        assertTrue(g.restingAt(1100, kw, true))
    }

    @Test fun unguardedKeysAndSwipeTypingOffAlwaysRest() {
        val g = GestureGuard()
        g.down(540, 650, ' '.code, 0); g.moved(600, 650, kw, true, 50)
        assertTrue(g.restingAt(100, kw, true))
        g.down(500, 300, 'g'.code, 0); g.moved(600, 300, kw, false, 50)
        assertTrue(g.restingAt(100, kw, false))
    }

    @Test fun aNewFingerStartsFresh() {
        val g = GestureGuard()
        g.down(500, 300, 'g'.code); g.longPressFired()
        g.down(500, 300, 'g'.code)
        assertTrue(g.mayStartSwipe()); assertTrue(g.mayLongPress())
    }
}
