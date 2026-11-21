// SPDX-License-Identifier: GPL-3.0-only
/* Effect handling ported from Lokey (MIT, Copyright (c) 2026 Nicolo' D'Evangelista), see HapticPlanner and NOTICE. */
package dev.vibeboard.feedback

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import helium314.keyboard.event.HapticEvent
import helium314.keyboard.latin.utils.Log

/**
 * Plays the Lokey-style key haptics. Effects are built once per (profile, phase, strength), so a key press only does
 * an array lookup and one vibrate call.
 */
object VbHaptics {
    private const val TAG = "VbHaptics"
    private const val STRENGTHS = 101
    private var vibrator: Vibrator? = null
    private var caps = HapticPlanner.Caps(0, false, BooleanArray(3), false)
    private val none = Any()
    private var effects = arrayOfNulls<Any>(HapticPlanner.profiles.size * 2 * STRENGTHS) // VibrationEffect or [none]
    private var main: Handler? = null

    @JvmStatic
    fun init(context: Context) {
        try {
            val v = context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            vibrator = v
            effects.fill(null)
            if (v == null) return
            val sdk = Build.VERSION.SDK_INT
            val primitives = if (sdk >= 31)
                v.arePrimitivesSupported(
                    VibrationEffect.Composition.PRIMITIVE_LOW_TICK, VibrationEffect.Composition.PRIMITIVE_TICK,
                    VibrationEffect.Composition.PRIMITIVE_CLICK
                ) else BooleanArray(3)
            val systemTaps = sdk >= 30 && !primitives.all { it } && v.areEffectsSupported(
                VibrationEffect.EFFECT_TICK, VibrationEffect.EFFECT_CLICK, VibrationEffect.EFFECT_HEAVY_CLICK
            ).all { it == Vibrator.VIBRATION_EFFECT_SUPPORT_YES }
            caps = HapticPlanner.Caps(sdk, v.hasAmplitudeControl(), primitives, systemTaps)
        } catch (t: Throwable) {
            Log.w(TAG, "could not query vibrator", t)
            vibrator = null
        }
    }

    /**
     * Plays the key-down effect for [event] if [style] is the Vibeboard style.
     * @return true if the event is handled (including "nothing to play"), false if HeliBoard's own handling should run
     */
    @JvmStatic
    fun perform(style: String?, profile: String?, strength: Int, event: HapticEvent): Boolean {
        if (!HapticPlanner.usesVibeboardStyle(style)) return false
        if (event == HapticEvent.KEY_REPEAT || event == HapticEvent.NO_HAPTICS) return true
        return play(profile, true, strength)
    }

    /** Plays the key-release effect (Lokey's return haptics); nothing for the classic style. */
    @JvmStatic
    fun performRelease(style: String?, profile: String?, strength: Int) {
        if (HapticPlanner.usesVibeboardStyle(style)) play(profile, false, strength)
    }

    /** the effect of a key press, then its release 65 ms later, like Lokey's preview (without sound) */
    @JvmStatic
    fun preview(profile: String?, strength: Int) {
        play(profile, true, strength)
        try {
            val h = main ?: Handler(Looper.getMainLooper()).also { main = it }
            h.postDelayed({ play(profile, false, strength) }, 65)
        } catch (t: Throwable) {
            Log.w(TAG, "preview failed", t)
        }
    }

    /** @return true unless this device needs HeliBoard's own vibration instead */
    private fun play(profile: String?, down: Boolean, strength: Int): Boolean {
        try {
            val v = vibrator ?: return true
            val s = strength.coerceIn(0, STRENGTHS - 1)
            val index = ((HapticPlanner.profileIndex(profile) * 2 + if (down) 1 else 0) * STRENGTHS) + s
            var cached = effects[index]
            if (cached == null) {
                val id = HapticPlanner.profiles[HapticPlanner.profileIndex(profile)].id
                val plan = HapticPlanner.effect(id, down, s, caps)
                if (plan === HapticPlanner.Plan.Classic) return false
                cached = create(plan) ?: none
                effects[index] = cached
            }
            if (cached === none) return true
            val effect = cached as VibrationEffect
            if (Build.VERSION.SDK_INT >= 33)
                v.vibrate(effect, VibrationAttributes.Builder().setUsage(VibrationAttributes.USAGE_TOUCH).build())
            else v.vibrate(effect)
        } catch (t: Throwable) {
            Log.w(TAG, "vibration failed", t)
        }
        return true
    }

    private fun create(plan: HapticPlanner.Plan): VibrationEffect? = when (plan) {
        is HapticPlanner.Plan.Predefined -> VibrationEffect.createPredefined(plan.effect)
        is HapticPlanner.Plan.Composition -> {
            val c = VibrationEffect.startComposition()
            plan.pulses.forEach { c.addPrimitive(it.primitive, it.scale, it.delayMs) }
            c.compose()
        }
        is HapticPlanner.Plan.Waveform -> VibrationEffect.createWaveform(plan.timingsMs, plan.amplitudes, -1)
        else -> null
    }
}
