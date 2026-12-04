// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.settings

import helium314.keyboard.settings.preferences.restorable
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A settings backup file may restore every setting except the hidden test hooks and the debug switches. */
class RestorableTest {
    @Test fun testHooksAndDebugSwitchesAreNotRestored() {
        assertFalse(restorable("vb_test_hook"))
        assertFalse(restorable("vb_test_offsets"))
        assertFalse(restorable("vb_test_hook_since"))
        assertFalse(restorable("vb_debug_editor_trace"))
        assertFalse(restorable("vb_debug_trace_private"))
    }

    @Test fun everyOtherSettingIs() {
        assertTrue(restorable("vb_key_targets_mode"))
        assertTrue(restorable("vb_personal_store"))
        assertTrue(restorable("pref_auto_correction"))
        assertTrue(restorable("vb_testing_is_not_a_hook"))
    }
}
