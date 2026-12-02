// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.feedback

/**
 * The tick of a space bar cursor swipe ("Space bar swipe vibration", vb_space_swipe_vibration: 0 to 100 percent of the strength it had before). The swipe uses the ordinary haptic
 * engine ([VbHaptics], the haptic style, profile and strength settings); this only scales the strength it is played with.
 *
 *  - Vibeboard style: the strength of the style ([strength], 0 to 100) times the percent. VbHaptics builds the effect for that strength: on a phone with amplitude control or haptic
 *    primitives the tick is really softer; on a phone without them the planner's own fallback for a low strength applies (a shorter or fixed-amplitude tick), and 0 percent is silent
 *    on every phone.
 *  - Classic style (the system's tick, no strength): it cannot be scaled; 0 percent is silent, anything above plays the tick as before.
 * Pure functions, so they are unit tested without a device.
 */
object SwipeHaptics {
    /** the strength a swipe tick is played with: [strength] scaled by [percent] (rounded, clamped to 0..100) */
    @JvmStatic fun scaledStrength(strength: Int, percent: Int): Int = Math.round(strength.coerceIn(0, 100) * percent.coerceIn(0, 100) / 100f).coerceIn(0, 100)

    /** whether a swipe tick plays at all: not at 0 percent, and not when the Vibeboard style would play it at strength 0 */
    @JvmStatic fun plays(percent: Int): Boolean = percent > 0

    /** the strength to give the Vibeboard style for a swipe tick, or -1: play nothing */
    @JvmStatic fun strengthOrSilent(strength: Int, percent: Int): Int = if (!plays(percent)) -1 else scaledStrength(strength, percent)
}
