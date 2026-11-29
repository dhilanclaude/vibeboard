// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard

import kotlin.test.assertTrue

/**
 * Wall-clock bounds are measurements, not unit tests: on a loaded machine (a merge gate next to other builds) they fail
 * for no fault of the code. They are checked only when the environment variable VB_TIMING_TESTS is set (run them alone on
 * a quiet machine); otherwise the measured numbers are printed and the structural assertions of the test still run.
 */
object TestTiming {
    val enabled: Boolean = System.getenv("VB_TIMING_TESTS") != null

    fun bound(ok: Boolean, message: String) {
        if (enabled) assertTrue(ok, message) else println("VBTIMING (bound not enforced, set VB_TIMING_TESTS=1): ok=$ok $message")
    }
}
