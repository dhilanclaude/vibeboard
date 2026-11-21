// SPDX-License-Identifier: GPL-3.0-only
/* Effect handling ported from Lokey (MIT, Copyright (c) 2026 Nicolo' D'Evangelista), see HapticPlanner and NOTICE. */
package dev.vibeboard.feedback

import android.content.Context
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import helium314.keyboard.event.HapticEvent
import helium314.keyboard.latin.utils.Log

/** Plays the Lokey-style key haptics. Effects are built once per strength, so a key press only does a map lookup and one vibrate call. */
object VbHaptics {
    private const val TAG = "VbHaptics"
    private var vibrator: Vibrator? = null
    private var caps = HapticPlanner.Caps(0, false, BooleanArray(3), false)
    private val effects = HashMap<Int, Any>() // strength -> VibrationEffect, or [none]; all playing events share one effect
    private val none = Any()

    @JvmStatic
    fun init(context: Context) {
        try {
            val v = context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            vibrator = v
            effects.clear()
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
     * Plays the effect for [event] if [style] is the Vibeboard style.
     * @return true if the event is handled (including "nothing to play"), false if HeliBoard's own handling should run
     */
    @JvmStatic
    fun perform(style: String?, strength: Int, event: HapticEvent): Boolean {
        if (!HapticPlanner.usesVibeboardStyle(style)) return false
        try {
            val v = vibrator ?: return true
            val plan = HapticPlanner.plan(event, strength, caps)
            if (plan === HapticPlanner.Plan.Classic) return false
            if (plan === HapticPlanner.Plan.None) return true
            val key = strength
            val cached = effects[key] ?: (create(plan) ?: none).also { effects[key] = it }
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

    /** plays the key-press effect, for the strength slider in settings */
    @JvmStatic
    fun preview(strength: Int) = perform(HapticPlanner.STYLE_VIBEBOARD, strength, HapticEvent.KEY_PRESS)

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
