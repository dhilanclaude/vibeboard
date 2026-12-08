// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.security

import helium314.keyboard.compat.ClipboardManagerCompat
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Text the keyboard's own copy action takes from a password or no-learning field is marked sensitive, so it is not kept in the history or shown in previews. */
@RunWith(RobolectricTestRunner::class)
class CopySensitiveTest {
    @Test fun sensitiveFieldGivesASensitiveClip() {
        val clip = ClipboardManagerCompat.newCopiedTextClip("secret", true)
        assertTrue(ClipboardManagerCompat.getClipSensitivity(clip.description) == true)
        assertEquals("secret", clip.getItemAt(0).text.toString())
    }

    @Test fun ordinaryFieldGivesAnOrdinaryClip() {
        val clip = ClipboardManagerCompat.newCopiedTextClip("hello", false)
        assertFalse(ClipboardManagerCompat.getClipSensitivity(clip.description) == true)
        assertEquals("hello", clip.getItemAt(0).text.toString())
    }
}
