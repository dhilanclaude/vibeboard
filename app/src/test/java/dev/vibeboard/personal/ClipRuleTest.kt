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

    // "Keep clips copied in incognito fields" (vb_clip_private_fields)
    @Test fun incognitoAndNoLearningFieldsAreRecordedWithTheSwitchOn() { assertTrue(ClipRule.mayRecord(true, false, false, null, privateFields = true)); assertTrue(ClipRule.mayRecord(false, true, false, null, privateFields = true)); assertTrue(ClipRule.mayRecord(true, true, false, false, privateFields = true)) }
    @Test fun passwordFieldIsNotRecordedWithTheSwitchOn() = assertFalse(ClipRule.mayRecord(true, true, true, null, privateFields = true))
    @Test fun clipMarkedSensitiveIsNotRecordedWithTheSwitchOn() = assertFalse(ClipRule.mayRecord(true, false, false, true, privateFields = true))
    @Test fun theSwitchIsOffByDefault() = assertFalse(ClipRule.DEFAULT_PRIVATE_FIELDS)

    // "Repeat copies in incognito fields move the clip to the top" (vb_clip_move_incognito)
    @Test fun theMoveSwitchIsOffByDefault() = assertFalse(ClipRule.DEFAULT_MOVE_INCOGNITO)
}
