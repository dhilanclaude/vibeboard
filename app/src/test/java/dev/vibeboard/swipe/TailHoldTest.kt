// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.swipe

import helium314.keyboard.latin.common.InputPointers
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The input held while a swipe waits for the decoder's lexicon (TailHold): nothing is run while the hold is on, everything is replayed in the order it came right after
 * the swipe's result, a replayed swipe that waits in its turn holds the rest again, and a new field drops what was held.
 */
@RunWith(RobolectricTestRunner::class)
class TailHoldTest {
    private val log = ArrayList<String>()

    @AfterTest fun clean() { TailHold.clear() }

    @Test fun withoutAHoldNothingIsKept() {
        assertFalse(TailHold.active)
        assertFalse(TailHold.defer { log += "a" })
        assertEquals(emptyList(), log)
        assertEquals(0, TailHold.pending())
    }

    @Test fun heldEventsRunInTheOrderTheyCameAfterTheRelease() {
        TailHold.beginForTest()
        assertTrue(TailHold.defer { log += "key" })
        assertTrue(TailHold.defer { log += "swipe-start" })
        assertTrue(TailHold.defer { log += "swipe-end" })
        assertTrue(TailHold.defer { log += "pick" })
        assertEquals(emptyList(), log, "nothing runs while the swipe waits")
        assertEquals(4, TailHold.pending())
        log += "result"
        TailHold.release()
        assertEquals(listOf("result", "key", "swipe-start", "swipe-end", "pick"), log)
        assertFalse(TailHold.active)
        assertEquals(0, TailHold.pending())
    }

    @Test fun aReplayedSwipeThatWaitsHoldsTheRestAgain() {
        TailHold.beginForTest()
        TailHold.defer { log += "k1" }
        TailHold.defer { log += "swipe2"; TailHold.beginForTest() } // the second swipe ends and waits for the lexicon in its turn
        TailHold.defer { log += "k2" }
        TailHold.defer { log += "k3" }
        TailHold.release()
        assertEquals(listOf("k1", "swipe2"), log)
        assertTrue(TailHold.active)
        assertEquals(2, TailHold.pending())
        assertTrue(TailHold.defer { log += "k4" }, "a key that comes meanwhile goes behind the held ones")
        TailHold.release() // the second swipe's result
        assertEquals(listOf("k1", "swipe2", "k2", "k3", "k4"), log)
    }

    @Test fun anEventThatFailsDoesNotDropTheOnesBehindIt() {
        TailHold.beginForTest()
        TailHold.defer { log += "a" }
        TailHold.defer { throw IllegalStateException("boom") }
        TailHold.defer { log += "c" }
        TailHold.release()
        assertEquals(listOf("a", "c"), log)
    }

    @Test fun aNewFieldDropsWhatWasHeld() {
        TailHold.beginForTest()
        TailHold.defer { log += "old" }
        TailHold.clear()
        assertFalse(TailHold.active)
        TailHold.release()
        assertEquals(emptyList(), log)
    }

    @Test fun theHeldPointsAreACopy() {
        val p = InputPointers(8)
        p.addPointer(10, 20, 0, 0); p.addPointer(30, 40, 0, 8)
        val c = TailHold.copyOf(p)!!
        assertNotSame(p, c)
        p.reset(); p.addPointer(99, 99, 0, 0) // the keyboard reuses its arrays for the next swipe
        assertEquals(2, c.pointerSize)
        assertEquals(10, c.xCoordinates[0]); assertEquals(40, c.yCoordinates[1])
        assertNull(TailHold.copyOf(null))
    }
}
