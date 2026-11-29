// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.personal

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Nothing is kept in the clipboard history from private fields. */
class ClipRuleTest {
    @Test fun ordinaryFieldIsRecorded() = assertTrue(ClipRule.mayRecord(incognito = false, noLearning = false, password = false, sensitiveClip = null))
    @Test fun notSensitiveClipIsRecorded() = assertTrue(ClipRule.mayRecord(false, false, false, false))
    @Test fun incognitoFieldIsNotRecorded() = assertFalse(ClipRule.mayRecord(true, false, false, null))
    @Test fun noPersonalizedLearningFieldIsNotRecorded() = assertFalse(ClipRule.mayRecord(false, true, false, null))
    @Test fun passwordFieldIsNotRecorded() = assertFalse(ClipRule.mayRecord(false, false, true, null))
    @Test fun clipMarkedSensitiveIsNotRecorded() = assertFalse(ClipRule.mayRecord(false, false, false, true))
    @Test fun noSettingsYetRecordsLikeBefore() = assertTrue(ClipRule.mayRecord(null, null))
}
