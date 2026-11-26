// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import android.content.SharedPreferences
import dev.vibeboard.llm.MixWeights

/**
 * "Custom context weight" (key targets; off by default): the user's own number for the context weight of the key decision (gamma in
 * `log p(x | key) + gamma ln P(key | context)`, [dev.vibeboard.engine.decode.TapField]). While the switch [PREF] is on it replaces the default (and the
 * learned value, if "Learn the context weight from my typing" is on; the learner keeps learning) in the modes Protected and Free: [KeyPriors.fieldParams]. With the
 * switch off [custom] is null and every decision is exactly the one without this setting. Range 0 to 2.
 *
 * Read from the preferences by [load] (the keyboard at the start of a field, the settings screen when something changes) and held in memory.
 */
object ContextWeight {
    const val PREF = "vb_custom_gamma"
    const val PREF_VALUE = "vb_custom_gamma_value"
    const val MIN = 0.0
    const val MAX = 2.0

    @Volatile private var custom: Double? = null

    /** the user's gamma while the switch is on and a number is stored, else null */
    @JvmStatic fun custom(): Double? = custom
    @JvmStatic fun setCustom(v: Double?) { custom = v?.coerceIn(MIN, MAX) }

    @JvmStatic fun inRange(v: Double) = v in MIN..MAX

    /** the stored number (limited to the range), whatever the switch says */
    @JvmStatic fun stored(p: SharedPreferences): Double? = p.getString(PREF_VALUE, null)?.let(MixWeights::parse)?.coerceIn(MIN, MAX)

    /** what the preferences say: the number while the switch is on, else null */
    @JvmStatic fun read(p: SharedPreferences): Double? = if (p.getBoolean(PREF, false)) stored(p) else null

    @JvmStatic fun load(p: SharedPreferences) { custom = read(p) }

    /** the number the settings row shows and the dialog starts with: the stored one, else the value in effect */
    @JvmStatic fun shown(p: SharedPreferences): Double = stored(p) ?: KeyPriors.gammaInEffect()

    @JvmStatic fun format(v: Double): String = MixWeights.format(v)
}
