// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.feedback

import android.os.VibrationEffect
import dev.vibeboard.feedback.HapticPlanner.Caps
import dev.vibeboard.feedback.HapticPlanner.Plan
import helium314.keyboard.event.HapticEvent
import helium314.keyboard.latin.settings.Defaults
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class HapticPlannerTest {
    private val all = booleanArrayOf(true, true, true)
    private val testPhone = Caps(36, true, all, false)
    private val strength = HapticPlanner.DEFAULT_STRENGTH

    private fun plan(caps: Caps, event: HapticEvent = HapticEvent.KEY_PRESS, s: Int = strength) = HapticPlanner.plan(event, s, caps)

    @Test fun defaults() {
        assertTrue(Defaults.PREF_VIBRATE_ON)
        assertEquals("vibeboard", Defaults.PREF_VB_HAPTIC_STYLE)
        assertEquals(30, Defaults.PREF_VB_HAPTIC_STRENGTH)
        assertEquals(-1, Defaults.PREF_VIBRATION_DURATION_SETTINGS) // classic style unchanged
    }

    @Test fun styleSelection() {
        assertTrue(HapticPlanner.usesVibeboardStyle("vibeboard"))
        assertTrue(HapticPlanner.usesVibeboardStyle(null)) // unset or unknown: the default style
        assertTrue(HapticPlanner.usesVibeboardStyle("something"))
        assertFalse(HapticPlanner.usesVibeboardStyle("classic"))
    }

    @Test fun eventsOnPrimitiveDevice() {
        // key down, long press (popup opens) and cursor-swipe steps play the tick
        for (e in listOf(HapticEvent.KEY_PRESS, HapticEvent.KEY_LONG_PRESS, HapticEvent.GESTURE_MOVE)) {
            val p = assertIs<Plan.Composition>(plan(testPhone, e), e.name)
            assertEquals(1, p.pulses.size)
            assertEquals(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, p.pulses[0].primitive)
            assertEquals(0, p.pulses[0].delayMs)
            assertEquals(0.288f, p.pulses[0].scale, 0.0001f) // .48 * (30 / 50)
        }
        // no vibration for every repeat of a held key, nor for popup selection
        assertEquals(Plan.None, plan(testPhone, HapticEvent.KEY_REPEAT))
        assertEquals(Plan.None, plan(testPhone, HapticEvent.NO_HAPTICS))
    }

    @Test fun strengthScalesAndClamps() {
        fun scale(s: Int) = assertIs<Plan.Composition>(plan(testPhone, s = s)).pulses[0].scale
        assertEquals(0.48f, scale(50), 0.0001f)
        assertEquals(0.96f, scale(100), 0.0001f)
        assertEquals(0.96f, scale(200), 0.0001f) // gain is capped at 2
        assertEquals(Plan.None, plan(testPhone, s = 0))
        assertEquals(Plan.None, plan(testPhone, s = -5))
    }

    @Test fun systemTapsWithoutPrimitives() {
        val caps = Caps(33, true, booleanArrayOf(false, false, false), true)
        assertEquals(Plan.Predefined(VibrationEffect.EFFECT_TICK), plan(caps, s = 30))
        assertEquals(Plan.Predefined(VibrationEffect.EFFECT_TICK), plan(caps, s = 65))
        assertEquals(Plan.Predefined(VibrationEffect.EFFECT_CLICK), plan(caps, s = 66))
        // API 30+ with system taps wins over primitives only when primitives are not all there
        assertIs<Plan.Predefined>(plan(Caps(31, true, booleanArrayOf(true, true, false), true)))
    }

    @Test fun primitiveSupportOnlyNeedsLowTick() {
        assertIs<Plan.Composition>(plan(Caps(31, true, booleanArrayOf(true, false, false), false)))
        // LOW_TICK missing and no amplitude control: predefined tick
        assertEquals(Plan.Predefined(VibrationEffect.EFFECT_TICK), plan(Caps(31, false, booleanArrayOf(false, true, true), false)))
        // primitives need API 31 even if reported
        assertIs<Plan.Waveform>(plan(Caps(30, true, all, false)))
    }

    @Test fun waveformFallback() {
        val p = assertIs<Plan.Waveform>(plan(Caps(28, true, BooleanArray(3), false)))
        assertEquals(p.timingsMs.size, p.amplitudes.size)
        assertEquals(listOf(0, 0, 27, 69, 33, 0), p.amplitudes.toList()) // Lokey's levels (0 0 45 115 55 0) * .6
        assertTrue(p.amplitudes.all { it in 0..255 })
        assertEquals(0, p.amplitudes.last()) // ends at rest so the motor brakes
        val loud = assertIs<Plan.Waveform>(plan(Caps(28, true, BooleanArray(3), false), s = 100))
        assertEquals(230, loud.amplitudes[3])
        assertTrue(loud.amplitudes.all { it <= 255 })
        // no amplitude control on API 29+: predefined tick instead
        assertEquals(Plan.Predefined(VibrationEffect.EFFECT_TICK), plan(Caps(29, false, BooleanArray(3), false)))
        // amplitude control missing before API 29: waveform still (the motor just ignores amplitudes)
        assertIs<Plan.Waveform>(plan(Caps(27, false, BooleanArray(3), false)))
    }

    @Test fun oldDevicesUseClassicVibration() {
        assertEquals(Plan.Classic, plan(Caps(25, true, BooleanArray(3), false)))
        assertEquals(Plan.Classic, plan(Caps(21, false, BooleanArray(3), false)))
        // but "nothing to play" stays nothing
        assertEquals(Plan.None, plan(Caps(21, false, BooleanArray(3), false), HapticEvent.KEY_REPEAT))
    }
}
