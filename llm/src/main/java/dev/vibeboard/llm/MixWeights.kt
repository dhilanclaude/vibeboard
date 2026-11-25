// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

import android.content.SharedPreferences

/**
 * The one place that says which weights the word-decision mixture uses (touch log-likelihood at weight 1 + n-gram weight x the n-gram's score + model weight x the
 * model's whole-word log probability): the catalogue's, those of the loaded model ([ModelProfile.ngramWeight], [ModelProfile.modelWeight]), unless the user switched
 * on "Custom mixture weights" ([LlmPrefs.CUSTOM_MIX]); then the user's two numbers replace them, for whatever model is loaded, and they take precedence over the weights
 * the on-device learner proposes (the learner keeps learning in the background). With the switch off every call returns exactly the profile's value. The swipe weights
 * ([ModelProfile.swipeNgramWeight], [ModelProfile.swipeModelWeight]) are not affected.
 *
 * The setting is read from the preferences by [load] (the keyboard does it before every decision, the settings screen when the user changes something) and held in
 * memory, so the decision path reads no preferences.
 */
object MixWeights {
    const val NGRAM_MIN = 0.0
    const val NGRAM_MAX = 1.0
    const val MODEL_MIN = 0.0
    const val MODEL_MAX = 1.5
    const val MARGIN_MIN = 0.0
    const val MARGIN_MAX = 3.0

    /** the user's numbers; a null one is not set and the loaded model's catalogue value (for the margin: the default in effect) stands for it; [margin]: the replacement margin of the mixture, 0 to 3 */
    class Custom(val ngram: Double?, val model: Double?, val margin: Double? = null)

    @Volatile private var custom: Custom? = null

    /** the user's weights while the switch is on, else null */
    @JvmStatic fun custom(): Custom? = custom
    @JvmStatic fun isCustom(): Boolean = custom != null

    /** n-gram weight of the word decision for the loaded model (or [p]) */
    @JvmStatic @JvmOverloads fun ngram(p: ModelProfile = ModelProfiles.active): Double = custom?.ngram ?: p.ngramWeight
    /** model weight of the word decision for the loaded model (or [p]) */
    @JvmStatic @JvmOverloads fun model(p: ModelProfile = ModelProfiles.active): Double = custom?.model ?: p.modelWeight

    /** the replacement margin of the word decision: the user's while the switch is on and the number is set, else [default] (CascadeRule.MIX_MARGIN) */
    @JvmStatic fun margin(default: Double): Double = custom?.margin ?: default
    @JvmStatic fun marginIsCustom(): Boolean = custom?.margin != null

    @JvmStatic fun setCustom(c: Custom?) { custom = c }

    /** what the preferences say; values outside the ranges (set by other means than the screen) are limited to them */
    @JvmStatic fun read(prefs: SharedPreferences): Custom? {
        if (!prefs.getBoolean(LlmPrefs.CUSTOM_MIX, false)) return null
        return Custom(
            prefs.getString(LlmPrefs.CUSTOM_MIX_NGRAM, null)?.let(::parse)?.coerceIn(NGRAM_MIN, NGRAM_MAX),
            prefs.getString(LlmPrefs.CUSTOM_MIX_MODEL, null)?.let(::parse)?.coerceIn(MODEL_MIN, MODEL_MAX),
            prefs.getString(LlmPrefs.CUSTOM_MIX_MARGIN, null)?.let(::parse)?.coerceIn(MARGIN_MIN, MARGIN_MAX),
        )
    }

    @JvmStatic fun load(prefs: SharedPreferences) { custom = read(prefs) }

    /** a number as typed (a comma counts as the decimal point); null if it is not a finite number */
    @JvmStatic fun parse(text: String): Double? = text.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() }

    @JvmStatic fun ngramInRange(v: Double) = v in NGRAM_MIN..NGRAM_MAX
    @JvmStatic fun modelInRange(v: Double) = v in MODEL_MIN..MODEL_MAX
    @JvmStatic fun marginInRange(v: Double) = v in MARGIN_MIN..MARGIN_MAX

    /** the number as the screen and the preferences write it */
    @JvmStatic fun format(v: Double): String = String.format(java.util.Locale.ROOT, "%.3f", v).trimEnd('0').trimEnd('.').ifEmpty { "0" }

    /** the "ngram,model" pair the export records, three decimals */
    @JvmStatic fun pair(ngram: Double, model: Double): String = String.format(java.util.Locale.ROOT, "%.3f,%.3f", ngram, model)
}
