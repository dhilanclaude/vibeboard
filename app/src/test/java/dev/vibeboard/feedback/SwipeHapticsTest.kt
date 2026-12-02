// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.feedback

import dev.vibeboard.settings.DefaultGenerations
import dev.vibeboard.typing.VbTypingSettings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** "Space bar swipe vibration" (vb_space_swipe_vibration): 0 plays nothing, the other values scale the strength the ordinary haptic engine plays; a softer default as a correction. */
class SwipeHapticsTest {
    @Test fun zeroIsNoVibrationAtAnyStrength() {
        for (strength in listOf(0, 1, 40, 70, 100)) {
            assertFalse(SwipeHaptics.plays(0), "strength $strength")
            assertEquals(-1, SwipeHaptics.strengthOrSilent(strength, 0))
        }
        assertEquals(-1, SwipeHaptics.strengthOrSilent(80, -5), "a negative value is off too")
    }

    @Test fun theStrengthIsScaledByThePercent() {
        assertEquals(70, SwipeHaptics.scaledStrength(70, 100), "100 percent: exactly today's strength")
        assertEquals(28, SwipeHaptics.scaledStrength(70, 40))
        assertEquals(35, SwipeHaptics.scaledStrength(70, 50))
        assertEquals(0, SwipeHaptics.scaledStrength(70, 0))
        assertEquals(40, SwipeHaptics.scaledStrength(100, 40))
        assertEquals(100, SwipeHaptics.scaledStrength(250, 100), "clamped")
        assertEquals(100, SwipeHaptics.scaledStrength(100, 300), "clamped")
        // monotonic in the percent
        var prev = -1
        for (p in 0..100 step 5) { val s = SwipeHaptics.scaledStrength(77, p); assertTrue(s >= prev); prev = s }
        assertEquals(28, SwipeHaptics.strengthOrSilent(70, 40))
    }

    @Test fun theSliderAndItsSofterDefaultAsACorrection() {
        assertEquals(0, VbTypingSettings.SPACE_SWIPE_VIBRATION_MIN); assertEquals(100, VbTypingSettings.SPACE_SWIPE_VIBRATION_MAX)
        assertEquals(100, VbTypingSettings.OLD_SPACE_SWIPE_VIBRATION); assertEquals(40, VbTypingSettings.DEFAULT_SPACE_SWIPE_VIBRATION)
        val row = DefaultGenerations.GENERATIONS.flatMap { it.changes }.single { it.key == VbTypingSettings.PREF_SPACE_SWIPE_VIBRATION }
        assertTrue(row.correction); assertEquals(100, row.old); assertEquals(40, row.new)
        assertFalse(VbTypingSettings.PREF_SPACE_SWIPE_VIBRATION in DefaultGenerations.freezeWrites(emptyMap(), 0), "installs that never set it follow the softer default")
        assertFalse(VbTypingSettings.PREF_SPACE_SWIPE_VIBRATION in DefaultGenerations.freezeWrites(mapOf(VbTypingSettings.PREF_SPACE_SWIPE_VIBRATION to 100), 5))
    }
}
