// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.auto

import kotlin.math.sqrt

/**
 * "Let the keyboard choose", phase B: the evidence rules of the typing-based settings (pure, no Android). Each rule turns counts from the person's own typing into a proposal for
 * [AutoRules.decide], which adds the confirmations, the rest after a change and the safety rules. A rule never proposes a change on thin evidence: it returns null.
 *
 * What counts as right is the word the person finally kept. A word kept as committed counts as right for whatever committed it; that leans toward the setting in effect, so
 * every rule here is conservative against changing it.
 */
object AutoRulesB {
    /** the lower end of the 95 % Wilson interval of [k] successes in [n] trials (0 for n = 0) */
    @JvmStatic fun wilsonLower(k: Long, n: Long, z: Double = 1.96): Double {
        if (n <= 0) return 0.0
        val p = k.toDouble() / n; val z2 = z * z
        return (p + z2 / (2 * n) - z * sqrt(p * (1 - p) / n + z2 / (4.0 * n * n))) / (1 + z2 / n)
    }

    /** the upper end of the 95 % Wilson interval of [k] successes in [n] trials (1 for n = 0) */
    @JvmStatic fun wilsonUpper(k: Long, n: Long, z: Double = 1.96): Double {
        if (n <= 0) return 1.0
        val p = k.toDouble() / n; val z2 = z * z
        return (p + z2 / (2 * n) + z * sqrt(p * (1 - p) / n + z2 / (4.0 * n * n))) / (1 + z2 / n)
    }

    /**
     * "Keep what is in effect" is a decision only when the other state is clearly NOT better: the upper end of the interval of its share of wins is below one half. Enough labels without a clear win
     * either way is no decision: the chooser keeps counting (a dozen labels at two thirds, or 53 of 80, say nothing).
     */
    const val KEEP_UPPER = 0.5

    // ---- learned decision weights (vb_learned_weights, off by default)

    /** words where the learned weights and the standard ones would decide differently and the final word matched one of them: fewer than this, no proposal */
    const val LEARNED_MIN = 100L
    /** the learned weights must match the final word at least this share of those words, with the lower end of the interval above [LEARNED_LOWER] */
    const val LEARNED_SHARE = 0.6
    const val LEARNED_LOWER = 0.5

    /**
     * 1 (use the learned weights): [learned] of [learned] + [standard] differing words ended as the learned weights would have decided, clearly more than half; 0 (keep the standard): enough
     * words and the learned weights clearly NOT better (upper bound under one half); null: too few words, or no clear answer yet. The count is taken while the standard weights act, so a kept word leans toward the standard: a clear win against that lean is a real one.
     */
    @JvmStatic fun proposeLearned(learned: Long, standard: Long): Int? {
        val n = learned + standard
        if (n < LEARNED_MIN) return null
        if (learned.toDouble() / n >= LEARNED_SHARE && wilsonLower(learned, n) >= LEARNED_LOWER) return 1
        return if (wilsonUpper(learned, n) < KEEP_UPPER) 0 else null
    }

    // ---- function-key targets (vb_function_key_targets, off by default)

    /** presses where the two settings differ and a label exists: the labels are rare (an accidental press needs a follow-up key near the touch to be recognized), so the bar is the number of labeled presses AND a high lower bound */
    const val FN_MIN = 40L
    const val FN_LOWER = 0.6

    /**
     * The state (1 on, 0 off) the labeled presses favor. [cur]: presses where the setting in effect took the touch to the key the person meant (an intended function-key press kept as the function
     * key; a letter taken from a function key and kept); [alt]: the other way round (an accidental function-key press the other setting would have given to the neighbor; a taken letter that was deleted at
     * once and the function key pressed). The other state is proposed only on a clear win; null: too few labeled presses (the usual case).
     */
    @JvmStatic fun proposeFn(curOn: Boolean, cur: Long, alt: Long): Int? {
        val n = cur + alt
        if (n < FN_MIN) return null
        val inEffect = if (curOn) 1 else 0
        if (wilsonLower(alt, n) >= FN_LOWER) return 1 - inEffect
        return if (wilsonUpper(alt, n) < KEEP_UPPER) inEffect else null
    }

    // ---- a duel between the two states of a setting (phase C: the same rule for the comma and period model, the run-together split, the space repairs and the number row)

    /**
     * The state (1 on, 0 off) the labeled cases favor. [cur]: cases where the setting in effect matched what the person finally kept and the other state did not; [alt]: the other way round.
     * The other state is proposed only when it wins clearly (the lower end of the Wilson interval of its share at least [lower]) over at least [min] cases; the state in effect is kept as a decision only when
     * the other state is clearly worse (upper end under [KEEP_UPPER]); otherwise null (keep counting).
     */
    @JvmStatic fun proposeDuel(curOn: Boolean, cur: Long, alt: Long, min: Long, lower: Double): Int? {
        val n = cur + alt
        if (n < min) return null
        val inEffect = if (curOn) 1 else 0
        if (wilsonLower(alt, n) >= lower) return 1 - inEffect
        return if (wilsonUpper(alt, n) < KEEP_UPPER) inEffect else null
    }

    // ---- the spelling channel (vb_spelling_channel, off by default)

    /** words where the two settings of the channel decide differently and the final word matches one of them: fewer than this, no proposal */
    const val SPELL_MIN = 80L
    /** the setting not in effect must match the final word with the lower end of the interval at least this high to be proposed */
    const val SPELL_LOWER = 0.55

    /**
     * The state (1 on, 0 off) the evidence favors. [cur]: words where the setting in effect decided like the final word and the other one did not; [alt]: the other way round. The channel is
     * proposed in the other state only if that one wins clearly ([SPELL_LOWER]); otherwise the state in effect stays; null: too few words.
     */
    @JvmStatic fun proposeSpell(curOn: Boolean, cur: Long, alt: Long): Int? {
        val n = cur + alt
        if (n < SPELL_MIN) return null
        val inEffect = if (curOn) 1 else 0
        if (wilsonLower(alt, n) >= SPELL_LOWER) return 1 - inEffect
        return if (wilsonUpper(alt, n) < KEEP_UPPER) inEffect else null
    }
}
