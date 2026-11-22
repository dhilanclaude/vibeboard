// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.strip

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TextFitTest {
    private val normal = 20f
    // a text of n characters is 0.5 * size per character wide, like a proportional font
    private fun width(chars: Int): (Float) -> Float = { size -> chars * 0.5f * size }

    @Test fun fitsAtNormalSize() {
        val r = TextFit.fit(normal, 100, width(10)) // 100 px wide
        assertEquals(normal, r.size)
        assertFalse(r.ellipsize)
        assertEquals(normal, TextFit.fit(normal, 100, width(0)).size)
    }

    @Test fun shrinksUniformlyBetweenMinimumAndNormal() {
        val r = TextFit.fit(normal, 100, width(12)) // 120 px at the normal size
        assertFalse(r.ellipsize)
        assertTrue(r.size < normal && r.size >= normal * TextFit.MIN_SIZE_RATIO, "size ${r.size}")
        assertTrue(width(12)(r.size) <= 100f)
        assertEquals(100f / 6f, r.size, 0.2f) // as large as possible
        // just inside the minimum: 14 characters need exactly 14.28 -> 0.7 * 20 = 14 px
        val edge = TextFit.fit(normal, 100, width(14))
        assertFalse(edge.ellipsize)
        assertEquals(14.28f, edge.size, 0.01f)
    }

    @Test fun ellipsizedAtTheMinimumSize() {
        val r = TextFit.fit(normal, 100, width(15)) // needs 13.3 px, minimum is 14
        assertTrue(r.ellipsize)
        assertEquals(normal * TextFit.MIN_SIZE_RATIO, r.size)
        val long = TextFit.fit(normal, 100, width(200))
        assertTrue(long.ellipsize)
        assertEquals(14f, long.size)
    }

    @Test fun minimumIsSeventyPercent() {
        assertEquals(0.7f, TextFit.MIN_SIZE_RATIO)
    }

    @Test fun nothingToFitIntoMeansNormalSize() {
        assertEquals(normal, TextFit.fit(normal, 0, width(50)).size) // unmeasured slot: leave the text alone
        assertFalse(TextFit.fit(normal, -1, width(50)).ellipsize)
    }

    @Test fun nonLinearMeasurementStillEndsInsideTheSlot() {
        // hinting makes widths jump: every size step adds a pixel
        val jumpy: (Float) -> Float = { size -> 12 * 0.5f * size + size / 4f }
        val r = TextFit.fit(normal, 100, jumpy)
        assertTrue(r.ellipsize || jumpy(r.size) <= 100f)
        assertTrue(r.size >= normal * TextFit.MIN_SIZE_RATIO - 0.001f)
    }
}
