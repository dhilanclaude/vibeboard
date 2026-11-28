// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import kotlin.test.assertTrue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class KeyHintsFollowTest {
    // a key of 100 x 140 px, a hint box of 30 x 40 px (padding included) at its top right, 6 px of slack
    private val w = 100f; private val h = 140f; private val hw = 30f; private val hh = 40f; private val slack = 6f

    @Test fun smallMovesPassUnchanged() {
        val f = KeyLabels.followDelta(-10f, 12f, w, h, hw, hh, slack)
        assertEquals(-10f, f[0]); assertEquals(12f, f[1])
    }

    @Test fun movesOutOfTheKeyAreShortened() {
        var f = KeyLabels.followDelta(40f, -30f, w, h, hw, hh, slack)   // right and up: only the slack is left
        assertEquals(slack, f[0]); assertEquals(-slack, f[1])
        f = KeyLabels.followDelta(-500f, 500f, w, h, hw, hh, slack)     // far left and down: the box stays inside the key
        assertEquals(hw - w, f[0]); assertEquals(h - hh, f[1])
    }

    @Test fun neverMovesMoreThanAskedAndKeepsTheBoxInside() {
        val rnd = java.util.Random(7)
        repeat(500) {
            val dx = (rnd.nextFloat() - 0.5f) * 300; val dy = (rnd.nextFloat() - 0.5f) * 300
            val f = KeyLabels.followDelta(dx, dy, w, h, hw, hh, slack)
            assertFalse(Math.abs(f[0]) > Math.abs(dx) + 1e-3f || Math.abs(f[1]) > Math.abs(dy) + 1e-3f)
            assertFalse(w - hw + f[0] < -1e-3f || w + f[0] > w + slack + 1e-3f || f[1] < -slack - 1e-3f || hh + f[1] > h + 1e-3f)
        }
    }

    @Test fun onByDefault() { KeyLabels.resetForTest(); assertTrue(KeyLabels.hintsFollow) }
}
