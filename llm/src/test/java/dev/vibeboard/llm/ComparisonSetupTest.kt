// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The comparison model never computes at the live model's priority: its thread setup is fixed at the lowest, whatever preset the person chose for the live model. */
class ComparisonSetupTest {
    @Test fun theComparisonModelComputesAtTheLowestPriorityAndSleepsBetweenWork() {
        val s = ThreadSetup.forComparison()
        assertEquals(ThreadSetup.PRIORITY_LOW, s.priority)
        assertTrue(s.pool); assertFalse(s.affinity); assertTrue(s.waits)
        // every preset of the live model is at least as high
        for (p in ThreadSetup.PRESETS) assertTrue(p.priority >= s.priority || !p.pool, p.toString())
        assertTrue(ThreadSetup.PRESETS.first().priority > s.priority, "the default live preset is above the comparison model")
    }
}
