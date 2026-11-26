// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ModelNoticePolicyTest {
    private val six = 6L * 3600_000L

    @Test fun theNoticeIsDueOnlyWhileTheModelIsInstalledButNotInUse() {
        assertFalse(ModelNoticePolicy.due(1_000_000, 0, false, six), "the model works: nothing to say")
        assertTrue(ModelNoticePolicy.due(1_000_000, 0, true, six), "never shown before")
    }

    @Test fun itIsNotRepeatedWithinTheInterval() {
        assertFalse(ModelNoticePolicy.due(10_000_000 + six - 1, 10_000_000, true, six))
        assertTrue(ModelNoticePolicy.due(10_000_000 + six, 10_000_000, true, six))
        assertTrue(ModelNoticePolicy.due(5_000_000, 10_000_000, true, six), "the clock went back: show again")
    }
}
