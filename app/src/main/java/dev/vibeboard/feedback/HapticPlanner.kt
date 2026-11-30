// SPDX-License-Identifier: GPL-3.0-only
/*
 * The effect tables and selection below are ported from Lokey (app/src/main/java/org/lokey/app/Switches.kt and
 * Feedback.kt), Copyright (c) 2026 Nicolo' D'Evangelista, MIT License, see NOTICE. The sounds are not ported.
 */
package dev.vibeboard.feedback

import android.os.VibrationEffect
import android.os.VibrationEffect.Composition.PRIMITIVE_CLICK
import android.os.VibrationEffect.Composition.PRIMITIVE_LOW_TICK
import android.os.VibrationEffect.Composition.PRIMITIVE_TICK
import helium314.keyboard.event.HapticEvent

/** Pure decision logic: which vibration to play for which profile, phase and event on a device with which capabilities. */
object HapticPlanner {
    const val STYLE_VIBEBOARD = "vibeboard"
    const val STYLE_CLASSIC = "classic"
    const val DEFAULT_PROFILE = "cherry_brown"
    const val DEFAULT_STRENGTH = 60

    class Profile(val id: String, val name: String, val kind: String)

    /** Lokey's switch profiles, in its order */
    val profiles = listOf(
        Profile("cherry_red", "Cherry MX Red", "Linear"),
        Profile("gateron_brown", "Gateron Brown", "Tactile"),
        Profile("cherry_brown", "Cherry MX Brown", "Tactile"),
        Profile("cherry_blue", "Cherry MX Blue", "Clicky"),
        Profile("holy_panda", "Holy Panda", "Strong tactile"),
        Profile("kailh_box_jade", "Kailh BOX Jade", "Click bar"),
        Profile("razer_green", "Razer Green", "Clicky"),
        Profile("topre", "Topre 45g", "Soft dome"),
    )

    fun profileIndex(id: String?) = profiles.indexOfFirst { it.id == id }.let { if (it < 0) profiles.indexOfFirst { p -> p.id == DEFAULT_PROFILE } else it }

    class Pulse(val primitive: Int, val scale: Float, val delayMs: Int = 0)

    sealed interface Plan {
        /** nothing to play */
        data object None : Plan
        /** this device cannot play the effects, use HeliBoard's own vibration */
        data object Classic : Plan
        data class Predefined(val effect: Int) : Plan
        class Composition(val pulses: List<Pulse>) : Plan
        class Waveform(val timingsMs: LongArray, val amplitudes: IntArray) : Plan
    }

    /**
     * What the device can do. [primitives] is (LOW_TICK, TICK, CLICK) support, [systemTaps] means Lokey's
     * `usesSystemTaps`: API 30+, not all three primitives, but TICK, CLICK and HEAVY_CLICK predefined effects.
     */
    class Caps(val sdk: Int, val amplitudeControl: Boolean, val primitives: BooleanArray, val systemTaps: Boolean)

    fun usesVibeboardStyle(style: String?) = style != STYLE_CLASSIC

    /** Lokey's Switches.pulses(profile, down) */
    fun pulses(profile: String, down: Boolean): List<Pulse> {
        if (!down) return listOf(Pulse(PRIMITIVE_LOW_TICK, when (profile) {
            "cherry_blue", "razer_green" -> .35f; "kailh_box_jade" -> .5f; "holy_panda" -> .27f; "topre" -> .12f; else -> .18f
        }))
        return when (profile) {
            "gateron_brown" -> listOf(Pulse(PRIMITIVE_TICK, .55f), Pulse(PRIMITIVE_LOW_TICK, .3f, 5))
            "cherry_brown" -> listOf(Pulse(PRIMITIVE_TICK, .7f), Pulse(PRIMITIVE_LOW_TICK, .4f, 4))
            "cherry_blue" -> listOf(Pulse(PRIMITIVE_CLICK, .8f), Pulse(PRIMITIVE_TICK, .35f, 3))
            "holy_panda" -> listOf(Pulse(PRIMITIVE_CLICK, .85f), Pulse(PRIMITIVE_LOW_TICK, .52f, 4))
            "kailh_box_jade" -> listOf(Pulse(PRIMITIVE_CLICK, 1f), Pulse(PRIMITIVE_CLICK, .5f, 6))
            "razer_green" -> listOf(Pulse(PRIMITIVE_CLICK, .65f), Pulse(PRIMITIVE_TICK, .45f, 2))
            "topre" -> listOf(Pulse(PRIMITIVE_LOW_TICK, .4f), Pulse(PRIMITIVE_LOW_TICK, .15f, 5))
            else -> listOf(Pulse(PRIMITIVE_LOW_TICK, .48f))
        }
    }

    /** events that get the key-down effect (Lokey plays it on touch down and for "hold" feedback, e.g. long press) */
    private fun playsOnPress(event: HapticEvent) = when (event) {
        HapticEvent.KEY_PRESS, HapticEvent.KEY_LONG_PRESS, HapticEvent.GESTURE_MOVE -> true
        // Lokey vibrates on the first press only, not on every repeat while a key is held
        HapticEvent.KEY_REPEAT, HapticEvent.NO_HAPTICS -> false
    }

    fun plan(event: HapticEvent, profile: String, strength: Int, caps: Caps): Plan =
        if (playsOnPress(event)) effect(profile, true, strength, caps) else Plan.None

    fun planRelease(profile: String, strength: Int, caps: Caps): Plan = effect(profile, false, strength, caps)

    // ---- the table as text (the acceptance step and a unit test read it; no vibration is played)

    private fun describe(p: Plan): String = when (p) {
        is Plan.None -> "none"
        is Plan.Classic -> "classic"
        is Plan.Predefined -> "effect" + p.effect
        is Plan.Composition -> "comp:" + p.pulses.joinToString("+") { "p" + it.primitive + "@" + String.format(java.util.Locale.ROOT, "%.2f", it.scale) + "d" + it.delayMs }
        is Plan.Waveform -> "wave:" + p.timingsMs.joinToString(",") + "/" + p.amplitudes.joinToString(",")
    }

    /** the device classes of the table: name and [Caps] (modern primitives, system taps, no primitives with and without amplitude control, before Oreo) */
    val TABLE_CAPS = listOf(
        "s34_prims" to Caps(34, true, booleanArrayOf(true, true, true), false),
        "s31_system" to Caps(31, true, booleanArrayOf(false, false, false), true),
        "s29_noamp" to Caps(29, false, booleanArrayOf(false, false, false), false),
        "s28_amp" to Caps(28, true, booleanArrayOf(false, false, false), false),
        "s24_classic" to Caps(24, false, booleanArrayOf(false, false, false), false),
    )
    val TABLE_STRENGTHS = listOf(0, 20, 40, 60, 66, 100)

    /**
     * The decision function's whole table as text lines: one per (device class, profile, phase) with the plan for each strength, then one per event for the default profile and
     * strength on the modern device. Pure, plays nothing. The test hook logs it for the acceptance run on a build ([dev.vibeboard.engine.TestHook]); a unit test pins its checksum.
     */
    fun tableLines(): List<String> {
        val out = ArrayList<String>()
        for ((cn, caps) in TABLE_CAPS) for (p in profiles) for (down in listOf(true, false))
            out.add("$cn ${p.id} ${if (down) "down" else "up"} " + TABLE_STRENGTHS.joinToString(" ") { s -> "$s=" + describe(effect(p.id, down, s, caps)) })
        val modern = TABLE_CAPS[0].second
        for (e in HapticEvent.values()) out.add("event ${e.name} " + describe(plan(e, DEFAULT_PROFILE, DEFAULT_STRENGTH, modern)))
        return out
    }

    /** a short checksum of [tableLines] (SHA-256, first 16 hex digits) */
    fun tableSha(): String = java.security.MessageDigest.getInstance("SHA-256").digest(tableLines().joinToString("\n").toByteArray()).joinToString("") { "%02x".format(it) }.take(16)

    /** Lokey's Feedback.effect(profile, down, strength), with the "strength 0 = off" check of Feedback.tap */
    fun effect(profile: String, down: Boolean, strength: Int, caps: Caps): Plan {
        if (strength <= 0) return Plan.None
        val gain = (strength / 50f).coerceIn(0f, 2f)
        if (caps.sdk >= 30 && caps.systemTaps) {
            val base = when {
                !down -> 0
                profile == "cherry_red" || profile == "topre" -> 0
                profile == "cherry_blue" || profile == "holy_panda" || profile == "kailh_box_jade" -> 2
                else -> 1
            }
            val adjustment = if (!down) 0 else if (strength <= 20) -1 else if (strength >= 66) 1 else 0
            return Plan.Predefined(when ((base + adjustment).coerceIn(0, 2)) {
                0 -> VibrationEffect.EFFECT_TICK
                1 -> VibrationEffect.EFFECT_CLICK
                else -> VibrationEffect.EFFECT_HEAVY_CLICK
            })
        }
        val pulses = pulses(profile, down)
        val supported = pulses.all {
            caps.primitives[when (it.primitive) { PRIMITIVE_LOW_TICK -> 0; PRIMITIVE_TICK -> 1; else -> 2 }]
        }
        if (caps.sdk >= 31 && supported)
            return Plan.Composition(pulses.map { Pulse(it.primitive, (it.scale * gain).coerceAtMost(1f), it.delayMs) })
        if (!caps.amplitudeControl && caps.sdk >= 29)
            return Plan.Predefined(if (down && profile == "cherry_blue") VibrationEffect.EFFECT_CLICK else VibrationEffect.EFFECT_TICK)
        if (caps.sdk < 26) return Plan.Classic // no amplitude waveforms before Oreo
        val times: LongArray
        val levels: IntArray
        if (!down) {
            times = longArrayOf(0, 1, 2, 2, 2); levels = intArrayOf(0, 0, 60, 24, 0)
        } else if (profile.endsWith("brown")) {
            times = longArrayOf(0, 1, 2, 1, 2, 2, 2, 2)
            levels = if (profile == "gateron_brown") intArrayOf(0, 0, 150, 50, 0, 70, 35, 0)
                else intArrayOf(0, 0, 200, 65, 0, 105, 45, 0)
        } else if (profile == "cherry_blue") {
            times = longArrayOf(0, 1, 2, 1, 1, 2, 2, 2); levels = intArrayOf(0, 0, 250, 80, 0, 170, 50, 0)
        } else {
            times = longArrayOf(0, 1, 2, 2, 2, 2); levels = intArrayOf(0, 0, 45, 115, 55, 0)
        }
        // returning to zero lets the motor brake instead of ringing after each tap
        return Plan.Waveform(times, IntArray(levels.size) { Math.round(levels[it] * gain).coerceIn(0, 255) })
    }
}
