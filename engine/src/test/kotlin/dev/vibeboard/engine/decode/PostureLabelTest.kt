// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import kotlin.test.Test
import kotlin.test.assertEquals

class PostureLabelTest {
    @Test fun labels() {
        assertEquals("2 thumbs 87%", PostureLabel.text(doubleArrayOf(0.87, 0.08, 0.05), false))
        assertEquals("2 thumbs 100%", PostureLabel.text(doubleArrayOf(1.0, 0.0, 0.0), true))     // two thumbs never carries the mark
        assertEquals("right 91%", PostureLabel.text(doubleArrayOf(0.05, 0.91, 0.04), false))
        assertEquals("right 91% *", PostureLabel.text(doubleArrayOf(0.05, 0.91, 0.04), true))
        assertEquals("left 75% *", PostureLabel.text(doubleArrayOf(0.10, 0.15, 0.75), true))
        assertEquals("1 thumb (side?) 60%", PostureLabel.text(doubleArrayOf(0.40, 0.30, 0.30), true))   // one thumb likely, neither side past the threshold
        assertEquals("1 thumb (side?) 70%", PostureLabel.text(doubleArrayOf(0.30, 0.35, 0.35), false))
        assertEquals("1 thumb (side?) 80% *", PostureLabel.text(doubleArrayOf(0.20, 0.40, 0.40), true))   // the mixture of both one-thumb models decides
        assertEquals("1 thumb (side?) 80%", PostureLabel.text(doubleArrayOf(0.20, 0.40, 0.40), false))
        assertEquals("", PostureLabel.text(DoubleArray(0), false))
    }
}
