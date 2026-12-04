// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

import android.content.Context
import dev.vibeboard.settings.DefaultGenerations
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The slider vb_space_swipe_step: how far a horizontal swipe on the space bar travels per cursor step. HeliBoard's distance was a fixed 10 dp; the default is now 4.5 dp, about 2.2 times
 * as sensitive, as a defaults-generation correction (existing installs that never set the slider follow it; a stored value is kept). Synthetic numbers only.
 */
@RunWith(RobolectricTestRunner::class)
class VbSpaceSwipeStepTest {
    @Test fun theOldDistanceTheNewDefaultAndTheSlider() {
        assertEquals(100, VbTypingSettings.OLD_SPACE_SWIPE_STEP)   // 10 dp, in tenths of a dp
        assertEquals(45, VbTypingSettings.DEFAULT_SPACE_SWIPE_STEP) // 4.5 dp
        assertEquals(2.2, VbTypingSettings.OLD_SPACE_SWIPE_STEP / VbTypingSettings.DEFAULT_SPACE_SWIPE_STEP.toDouble(), 0.03)
        assertEquals(20, VbTypingSettings.SPACE_SWIPE_STEP_MIN)     // 2 dp
        assertEquals(200, VbTypingSettings.SPACE_SWIPE_STEP_MAX)    // 20 dp
        assertEquals(5, VbTypingSettings.SPACE_SWIPE_STEP_STEP)     // 0.5 dp
        assertTrue(VbTypingSettings.DEFAULT_SPACE_SWIPE_STEP in VbTypingSettings.SPACE_SWIPE_STEP_MIN..VbTypingSettings.SPACE_SWIPE_STEP_MAX)
        assertEquals(0, (VbTypingSettings.DEFAULT_SPACE_SWIPE_STEP - VbTypingSettings.SPACE_SWIPE_STEP_MIN) % VbTypingSettings.SPACE_SWIPE_STEP_STEP)
        assertEquals("vb_space_swipe_step", VbTypingSettings.PREF_SPACE_SWIPE_STEP)
    }

    @Test fun theOldDistanceIsWhatHeliBoardHad() {
        // 10 dp at the density: the old default of the slider reproduces the fixed step exactly
        for (density in listOf(1f, 1.5f, 2f, 2.625f, 3f, 3.5f)) assertEquals(Math.round(10f * density), VbSpaceSwipe.stepPxFor(VbTypingSettings.OLD_SPACE_SWIPE_STEP, density))
    }

    @Test fun aGivenSwipeMovesTheCursor2_2TimesAsManyStepsAtTheNewDefault() {
        for (density in listOf(1.5f, 2f, 2.625f, 3f, 3.5f)) {
            val oldStep = VbSpaceSwipe.stepPxFor(VbTypingSettings.OLD_SPACE_SWIPE_STEP, density)
            val newStep = VbSpaceSwipe.stepPxFor(VbTypingSettings.DEFAULT_SPACE_SWIPE_STEP, density)
            for (travel in listOf(600, 900, 1200)) {
                val before = VbSpaceSwipe.cursorSteps(travel, oldStep)
                val after = VbSpaceSwipe.cursorSteps(travel, newStep)
                assertTrue(before >= 5, "density $density travel $travel: $before old steps")
                val ratio = after.toDouble() / before
                assertTrue(abs(ratio - 2.2) < 0.3, "density $density, a swipe of $travel px: $before steps before, $after now, ratio $ratio (about 2.2 within rounding)")
            }
        }
    }

    @Test fun aSmallerStepNeverMovesLessAndTheSliderEndsAreOrdered() {
        for (density in listOf(2f, 3f)) for (travel in listOf(50, 333, 800)) {
            var prev = Int.MAX_VALUE
            for (v in VbTypingSettings.SPACE_SWIPE_STEP_MIN..VbTypingSettings.SPACE_SWIPE_STEP_MAX step VbTypingSettings.SPACE_SWIPE_STEP_STEP) {
                val steps = VbSpaceSwipe.cursorSteps(travel, VbSpaceSwipe.stepPxFor(v, density))
                assertTrue(steps <= prev || prev == Int.MAX_VALUE, "a larger distance must not give more steps")
                prev = steps
            }
        }
        assertEquals(1, VbSpaceSwipe.stepPxFor(0, 1f))   // never a zero step
    }

    @Test fun aStoredValueIsReadAndKeptWithinTheRange() {
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("vb_step", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        assertEquals(45, VbTypingSettings.spaceSwipeStep(prefs))                              // nothing stored: the default
        prefs.edit().putInt(VbTypingSettings.PREF_SPACE_SWIPE_STEP, 100).commit()
        assertEquals(100, VbTypingSettings.spaceSwipeStep(prefs))                             // the old distance, chosen on purpose, is kept
        prefs.edit().putInt(VbTypingSettings.PREF_SPACE_SWIPE_STEP, 1).commit()
        assertEquals(20, VbTypingSettings.spaceSwipeStep(prefs))
        prefs.edit().putInt(VbTypingSettings.PREF_SPACE_SWIPE_STEP, 9999).commit()
        assertEquals(200, VbTypingSettings.spaceSwipeStep(prefs))
        prefs.edit().putString(VbTypingSettings.PREF_SPACE_SWIPE_STEP, "x").commit()
        assertEquals(45, VbTypingSettings.spaceSwipeStep(prefs))                              // a wrong type reads as the default
    }

    @Test fun theNewDefaultIsACorrectionTheInstallsFollow() {
        val gen = DefaultGenerations.GENERATIONS.single { it.id == 7 }
        val row = gen.changes.single()
        assertEquals(VbTypingSettings.PREF_SPACE_SWIPE_STEP, row.key)
        assertEquals(100, row.old); assertEquals(45, row.new)
        assertTrue(row.correction); assertTrue(row.active)
        assertTrue(DefaultGenerations.CURRENT >= 7)
        // an install that saw generation 6 and never set the slider: nothing is frozen at 10 dp, it follows; a stored value stays
        assertFalse(VbTypingSettings.PREF_SPACE_SWIPE_STEP in DefaultGenerations.freezeWrites(emptyMap(), 6))
        assertFalse(VbTypingSettings.PREF_SPACE_SWIPE_STEP in DefaultGenerations.freezeWrites(emptyMap(), 0))
        assertFalse(VbTypingSettings.PREF_SPACE_SWIPE_STEP in DefaultGenerations.freezeWrites(mapOf(VbTypingSettings.PREF_SPACE_SWIPE_STEP to 100), 6))
        assertEquals(45, DefaultGenerations.newTable()[VbTypingSettings.PREF_SPACE_SWIPE_STEP])
    }

    @Test fun theSwipeStartDistanceDefaultIs75AsACorrection() {
        val row = DefaultGenerations.GENERATIONS.single { it.id == 10 }.changes.single()
        assertEquals(VbTypingSettings.PREF_SWIPE_START_DISTANCE, row.key)
        assertEquals(50, row.old); assertEquals(75, row.new); assertTrue(row.correction)
        assertEquals(75, VbTypingSettings.OLD2_SWIPE_START_DISTANCE)
        // installs that never set the slider follow it (nothing frozen at 50 by generation 10); a stored value is kept
        assertFalse(VbTypingSettings.PREF_SWIPE_START_DISTANCE in DefaultGenerations.freezeWrites(emptyMap(), 9, DefaultGenerations.GENERATIONS.filter { it.id <= 13 }))
        assertFalse(VbTypingSettings.PREF_SWIPE_START_DISTANCE in DefaultGenerations.freezeWrites(emptyMap(), 0, DefaultGenerations.GENERATIONS.filter { it.id <= 13 }))
        // generation 14 (100 for fresh installs only, not a correction) freezes an install that never set it at 75
        assertEquals(100, VbTypingSettings.DEFAULT_SWIPE_START_DISTANCE)
        assertEquals(75, DefaultGenerations.freezeWrites(emptyMap(), 13)[VbTypingSettings.PREF_SWIPE_START_DISTANCE])
        assertFalse(VbTypingSettings.PREF_SWIPE_START_DISTANCE in DefaultGenerations.freezeWrites(mapOf(VbTypingSettings.PREF_SWIPE_START_DISTANCE to 80), 13))
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("vb_start", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        assertEquals(100, VbTypingSettings.swipeStartDistancePercent(prefs))
        prefs.edit().putInt(VbTypingSettings.PREF_SWIPE_START_DISTANCE, 50).commit()
        assertEquals(50, VbTypingSettings.swipeStartDistancePercent(prefs))
    }

    @Test fun theOtherNewSettingsDefaultToToday() {
        assertEquals(true, VbTypingSettings.DEFAULT_SPACE_BAR_BACKGROUND)   // the space bar is drawn as before
        assertEquals(false, VbTypingSettings.DEFAULT_LIGHT_UP_PRESSED)      // nothing lights up unless asked
        assertEquals("region", VbTypingSettings.DEFAULT_LIGHT_UP_SHAPE)
        // no DefaultGenerations row: these do not change what an install does today
        val keys = DefaultGenerations.GENERATIONS.flatMap { it.changes }.map { it.key }
        assertFalse("vb_space_bar_background" in keys); assertFalse("vb_light_up_pressed" in keys); assertFalse("vb_light_up_shape" in keys)
    }
}
