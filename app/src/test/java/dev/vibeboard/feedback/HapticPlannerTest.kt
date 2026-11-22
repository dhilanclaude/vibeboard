// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.feedback

import android.os.VibrationEffect
import android.os.VibrationEffect.Composition.PRIMITIVE_CLICK as CLICK
import android.os.VibrationEffect.Composition.PRIMITIVE_LOW_TICK as LOW
import android.os.VibrationEffect.Composition.PRIMITIVE_TICK as TICK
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
    private val none3 = BooleanArray(3)
    private val testPhone = Caps(36, true, all, false)

    /** Lokey's Switches.pulses, typed out separately from the port: profile -> (primitive, scale, delay) */
    private val lokeyDown = mapOf(
        "cherry_red" to listOf(Triple(LOW, .48f, 0)),
        "gateron_brown" to listOf(Triple(TICK, .55f, 0), Triple(LOW, .3f, 5)),
        "cherry_brown" to listOf(Triple(TICK, .7f, 0), Triple(LOW, .4f, 4)),
        "cherry_blue" to listOf(Triple(CLICK, .8f, 0), Triple(TICK, .35f, 3)),
        "holy_panda" to listOf(Triple(CLICK, .85f, 0), Triple(LOW, .52f, 4)),
        "kailh_box_jade" to listOf(Triple(CLICK, 1f, 0), Triple(CLICK, .5f, 6)),
        "razer_green" to listOf(Triple(CLICK, .65f, 0), Triple(TICK, .45f, 2)),
        "topre" to listOf(Triple(LOW, .4f, 0), Triple(LOW, .15f, 5)),
    )
    private val lokeyUp = mapOf(
        "cherry_red" to .18f, "gateron_brown" to .18f, "cherry_brown" to .18f, "cherry_blue" to .35f,
        "holy_panda" to .27f, "kailh_box_jade" to .5f, "razer_green" to .35f, "topre" to .12f,
    )

    private fun composed(p: Plan) = assertIs<Plan.Composition>(p).pulses.map { Triple(it.primitive, it.scale, it.delayMs) }

    @Test fun profileList() {
        assertEquals(lokeyDown.keys.toList(), HapticPlanner.profiles.map { it.id })
        assertEquals(
            listOf("Cherry MX Red", "Gateron Brown", "Cherry MX Brown", "Cherry MX Blue", "Holy Panda", "Kailh BOX Jade", "Razer Green", "Topre 45g"),
            HapticPlanner.profiles.map { it.name }
        )
        assertEquals(2, HapticPlanner.profileIndex("cherry_brown"))
        assertEquals(2, HapticPlanner.profileIndex("unknown")) // falls back to the default profile
    }

    @Test fun pixelCompositionsMatchLokeyForAllProfilesAndStrengths() {
        for ((profile, pulses) in lokeyDown) for (strength in listOf(1, 20, 30, 50, 66, 80, 100)) {
            val gain = strength / 50f
            val down = composed(HapticPlanner.effect(profile, true, strength, testPhone))
            assertEquals(pulses.map { (p, s, d) -> Triple(p, minOf(s * gain, 1f), d) }, down, "$profile down @$strength")
            val up = composed(HapticPlanner.effect(profile, false, strength, testPhone))
            assertEquals(listOf(Triple(LOW, minOf(lokeyUp[profile]!! * gain, 1f), 0)), up, "$profile up @$strength")
        }
    }

    @Test fun strengthZeroAndNegativeAreOff() {
        assertEquals(Plan.None, HapticPlanner.effect("topre", true, 0, testPhone))
        assertEquals(Plan.None, HapticPlanner.effect("topre", false, -1, testPhone))
    }

    @Test fun strengthAboveHundredStillCapsGainAtTwo() {
        assertEquals(.96f, composed(HapticPlanner.effect("cherry_red", true, 400, testPhone)).single().second, 1e-6f)
    }

    @Test fun systemTapsPresetsPerProfileAndStrength() {
        val caps = Caps(33, true, none3, true)
        val tick = VibrationEffect.EFFECT_TICK
        val click = VibrationEffect.EFFECT_CLICK
        val heavy = VibrationEffect.EFFECT_HEAVY_CLICK
        // base: red/topre 0, blue/panda/jade 2, others 1; strength <= 20 -1, >= 66 +1; release always tick
        val base = mapOf("cherry_red" to 0, "topre" to 0, "gateron_brown" to 1, "cherry_brown" to 1, "razer_green" to 1,
            "cherry_blue" to 2, "holy_panda" to 2, "kailh_box_jade" to 2)
        val presets = listOf(tick, click, heavy)
        for ((profile, b) in base) {
            assertEquals(Plan.Predefined(presets[(b - 1).coerceIn(0, 2)]), HapticPlanner.effect(profile, true, 20, caps), "$profile @20")
            assertEquals(Plan.Predefined(presets[b]), HapticPlanner.effect(profile, true, 21, caps), "$profile @21")
            assertEquals(Plan.Predefined(presets[b]), HapticPlanner.effect(profile, true, 65, caps), "$profile @65")
            assertEquals(Plan.Predefined(presets[(b + 1).coerceIn(0, 2)]), HapticPlanner.effect(profile, true, 66, caps), "$profile @66")
            assertEquals(Plan.Predefined(tick), HapticPlanner.effect(profile, false, 100, caps), "$profile up")
        }
        // system taps need API 30
        assertIs<Plan.Waveform>(HapticPlanner.effect("cherry_blue", true, 50, Caps(29, true, none3, true)))
    }

    @Test fun predefinedFallbackWithoutAmplitudeControl() {
        for (caps in listOf(Caps(29, false, none3, false), Caps(36, false, none3, false))) {
            assertEquals(Plan.Predefined(VibrationEffect.EFFECT_CLICK), HapticPlanner.effect("cherry_blue", true, 50, caps))
            assertEquals(Plan.Predefined(VibrationEffect.EFFECT_TICK), HapticPlanner.effect("cherry_blue", false, 50, caps))
            for (p in HapticPlanner.profiles.map { it.id } - "cherry_blue")
                assertEquals(Plan.Predefined(VibrationEffect.EFFECT_TICK), HapticPlanner.effect(p, true, 50, caps), p)
        }
    }

    @Test fun primitiveSupportIsCheckedPerProfile() {
        // only LOW_TICK: red, topre and all releases compose; profiles that need TICK or CLICK fall back
        val lowOnly = Caps(31, true, booleanArrayOf(true, false, false), false)
        assertIs<Plan.Composition>(HapticPlanner.effect("cherry_red", true, 50, lowOnly))
        assertIs<Plan.Composition>(HapticPlanner.effect("topre", true, 50, lowOnly))
        assertIs<Plan.Composition>(HapticPlanner.effect("cherry_blue", false, 50, lowOnly))
        assertIs<Plan.Waveform>(HapticPlanner.effect("cherry_brown", true, 50, lowOnly))
        // primitives need API 31 even if reported
        assertIs<Plan.Waveform>(HapticPlanner.effect("cherry_red", true, 50, Caps(30, true, all, false)))
    }

    @Test fun waveformTables() {
        val caps = Caps(28, true, none3, false)
        fun w(profile: String, down: Boolean, strength: Int = 50) =
            assertIs<Plan.Waveform>(HapticPlanner.effect(profile, down, strength, caps)).let { it.timingsMs.toList() to it.amplitudes.toList() }
        val other = listOf(0L, 1, 2, 2, 2, 2) to listOf(0, 0, 45, 115, 55, 0)
        for (p in listOf("cherry_red", "holy_panda", "kailh_box_jade", "razer_green", "topre")) assertEquals(other, w(p, true), p)
        assertEquals(listOf(0L, 1, 2, 1, 2, 2, 2, 2) to listOf(0, 0, 150, 50, 0, 70, 35, 0), w("gateron_brown", true))
        assertEquals(listOf(0L, 1, 2, 1, 2, 2, 2, 2) to listOf(0, 0, 200, 65, 0, 105, 45, 0), w("cherry_brown", true))
        assertEquals(listOf(0L, 1, 2, 1, 1, 2, 2, 2) to listOf(0, 0, 250, 80, 0, 170, 50, 0), w("cherry_blue", true))
        for (p in HapticPlanner.profiles.map { it.id })
            assertEquals(listOf(0L, 1, 2, 2, 2) to listOf(0, 0, 60, 24, 0), w(p, false), "$p up")
        // gain scales the levels, 255 is the ceiling, and the waveform ends at rest
        assertEquals(listOf(0, 0, 120, 39, 0, 63, 27, 0), w("cherry_brown", true, 30).second)
        assertTrue(w("cherry_blue", true, 100).second.all { it in 0..255 })
        assertEquals(255, w("cherry_blue", true, 100).second[2])
        assertEquals(0, w("cherry_blue", true, 100).second.last())
        // amplitude waveforms also run (ignoring amplitude) on API 26-28 without amplitude control
        assertIs<Plan.Waveform>(HapticPlanner.effect("cherry_red", true, 50, Caps(27, false, none3, false)))
    }

    @Test fun oldDevicesUseClassicVibration() {
        assertEquals(Plan.Classic, HapticPlanner.effect("cherry_red", true, 50, Caps(25, true, none3, false)))
        assertEquals(Plan.Classic, HapticPlanner.effect("cherry_red", false, 50, Caps(21, false, none3, false)))
    }

    @Test fun eventsOnADeviceWithDistinctTickEffects() {
        for (e in listOf(HapticEvent.KEY_PRESS, HapticEvent.KEY_LONG_PRESS, HapticEvent.GESTURE_MOVE))
            assertEquals(composed(HapticPlanner.effect("cherry_brown", true, 60, testPhone)), composed(HapticPlanner.plan(e, "cherry_brown", 60, testPhone)), e.name)
        assertEquals(Plan.None, HapticPlanner.plan(HapticEvent.KEY_REPEAT, "cherry_brown", 60, testPhone))
        assertEquals(Plan.None, HapticPlanner.plan(HapticEvent.NO_HAPTICS, "cherry_brown", 60, testPhone))
        assertEquals(composed(HapticPlanner.effect("cherry_brown", false, 60, testPhone)), composed(HapticPlanner.planRelease("cherry_brown", 60, testPhone)))
    }

    @Test fun styleSelection() {
        assertTrue(HapticPlanner.usesVibeboardStyle("vibeboard"))
        assertTrue(HapticPlanner.usesVibeboardStyle(null))
        assertFalse(HapticPlanner.usesVibeboardStyle("classic"))
    }

    @Test fun defaults() {
        assertTrue(Defaults.PREF_VIBRATE_ON)
        assertEquals("vibeboard", Defaults.PREF_VB_HAPTIC_STYLE)
        assertEquals("cherry_brown", Defaults.PREF_VB_HAPTIC_PROFILE)
        assertEquals(60, Defaults.PREF_VB_HAPTIC_STRENGTH)
        assertFalse(Defaults.PREF_VB_HAPTIC_RELEASE)
        assertEquals(-1, Defaults.PREF_VIBRATION_DURATION_SETTINGS) // classic style unchanged
        assertEquals(HapticPlanner.DEFAULT_PROFILE, Defaults.PREF_VB_HAPTIC_PROFILE)
        assertEquals(HapticPlanner.DEFAULT_STRENGTH, Defaults.PREF_VB_HAPTIC_STRENGTH)
    }

    @Test fun defaultKeyDownIsStrongOnADeviceWithDistinctTickEffects() {
        val p = HapticPlanner.profiles.first { it.id == Defaults.PREF_VB_HAPTIC_PROFILE }
        assertEquals("Tactile", p.kind) // a brown rather than a clicky switch
        val c = composed(HapticPlanner.effect(p.id, true, Defaults.PREF_VB_HAPTIC_STRENGTH, testPhone))
        assertEquals(listOf(TICK, LOW), c.map { it.first })
        assertEquals(0.84f, c[0].second, 1e-6f)
        assertEquals(0.48f, c[1].second, 1e-6f)
        assertEquals(4, c[1].third)
        assertTrue(c.any { (prim, scale, _) -> (prim == TICK || prim == CLICK) && scale >= 0.7f })
    }

    @Test fun fullStrengthReachesFullScale() {
        val jade = composed(HapticPlanner.effect("kailh_box_jade", true, 100, testPhone))
        assertEquals(listOf(1f, 1f), jade.map { it.second })
        val peaks = HapticPlanner.profiles.associate { p -> p.id to composed(HapticPlanner.effect(p.id, true, 100, testPhone)).maxOf { it.second } }
        assertEquals(1f, peaks.getValue("kailh_box_jade"))
        assertEquals(1f, peaks.getValue("holy_panda"))
        assertEquals(1f, peaks.getValue("cherry_brown"))
        assertTrue(peaks.values.all { it <= 1f })
    }
}
