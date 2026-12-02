// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.testing

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The calibration helper behind the speed bounds: never below 1, scales a bound by the factor, and its numbers are printed for the record. */
class LoadScaleTest {
    @Test fun theFactorIsNeverBelowOneAndScalesABound() {
        val s = LoadScale.span()
        val f = LoadScale.factor()
        println("LOAD-SCALE-CALIBRATION median kernel time %.0f ns, factor %.2f".format(LoadScale.lastMedianNs(), f))
        assertTrue(f >= 1.0)
        assertTrue(s.bound(10.0) >= 10.0)
        assertEquals(true, s.bound(10L) >= 10L)
        assertTrue(LoadScale.lastMedianNs() > 0.0)
    }
}
