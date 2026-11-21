// SPDX-License-Identifier: GPL-3.0-only
/*
 * The effect selection below is ported from Lokey (app/src/main/java/org/lokey/app/Feedback.kt),
 * Copyright (c) 2026 Nicolo' D'Evangelista, MIT License, see NOTICE.
 * Only the "cherry_red" key-down profile is ported; Lokey's other switch profiles and its sounds are not.
 */
package dev.vibeboard.feedback

import android.os.VibrationEffect
import helium314.keyboard.event.HapticEvent

/** Pure decision logic: which vibration to play for which event on a device with which capabilities. */
object HapticPlanner {
    const val STYLE_VIBEBOARD = "vibeboard"
    const val STYLE_CLASSIC = "classic"
    const val DEFAULT_STRENGTH = 30 // Lokey's default "vibration" value (0..100)

    class Pulse(val primitive: Int, val scale: Float, val delayMs: Int = 0)

    sealed interface Plan {
        /** nothing to play for this event */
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

    /** events that get the key-press effect (Lokey plays it on touch down and for "hold" feedback, e.g. long press) */
    private fun plays(event: HapticEvent) = when (event) {
        HapticEvent.KEY_PRESS, HapticEvent.KEY_LONG_PRESS, HapticEvent.GESTURE_MOVE -> true
        // Lokey vibrates on the first press only, not on every repeat while a key is held
        HapticEvent.KEY_REPEAT, HapticEvent.NO_HAPTICS -> false
    }

    fun plan(event: HapticEvent, strength: Int, caps: Caps): Plan {
        if (!plays(event) || strength <= 0) return Plan.None
        val gain = (strength / 50f).coerceIn(0f, 2f)
        if (caps.sdk >= 30 && caps.systemTaps)
            return Plan.Predefined(if (strength >= 66) VibrationEffect.EFFECT_CLICK else VibrationEffect.EFFECT_TICK)
        if (caps.sdk >= 31 && caps.primitives[0])
            return Plan.Composition(listOf(Pulse(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, (0.48f * gain).coerceAtMost(1f))))
        if (!caps.amplitudeControl && caps.sdk >= 29)
            return Plan.Predefined(VibrationEffect.EFFECT_TICK)
        if (caps.sdk < 26) return Plan.Classic // no amplitude waveforms before Oreo
        val levels = intArrayOf(0, 0, 45, 115, 55, 0)
        // returning to zero lets the motor brake instead of ringing after the tap
        return Plan.Waveform(longArrayOf(0, 1, 2, 2, 2, 2), IntArray(levels.size) { Math.round(levels[it] * gain).coerceIn(0, 255) })
    }
}
