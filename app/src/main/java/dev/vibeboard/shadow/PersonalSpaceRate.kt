// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.shadow

import dev.vibeboard.collect.StatsStore
import dev.vibeboard.engine.decode.DecodeResult
import dev.vibeboard.engine.decode.Hypothesis
import dev.vibeboard.engine.decode.LiveParams
import dev.vibeboard.engine.learn.MissedSpaceRate
import dev.vibeboard.engine.learn.MissedSpaceRate.Evidence
import kotlin.math.abs

/**
 * The personal missed-space rate (setting vb_personal_space_rate, off by default; docs/engine-decoder.md, section "Personal missed-space rate"): the decoder's prior that
 * a Space between two words was never tapped, learned from this typist's counters instead of the constant 0.001 ([MissedSpaceRate]).
 *
 * Switch off: the decoder keeps the constant, and every decision is also checked in shadow (plain score arithmetic, no second decode, [shadow]): the numbers-only counters
 * `spacemiss.shadow.gain` (a split that lost would have won with the personal rate), `.lost` (a split that was made would not have been) and `.lost_undone` (of those, the
 * user then restored the typed string: an error the personal rate would have avoided). Switch on: the decoder uses the rate.
 * The evidence counters are the existing `spacemiss.hand_glued`, `spacefix.split`, `spacefix.decoder_split`, `spacefix.restored` and the words counters, plus one new:
 * `spacemiss.strip_split`, +1 when a split of the typed string is picked from the strip.
 */
object PersonalSpaceRate {
    const val PREF = "vb_personal_space_rate"
    const val DEFAULT = false
    @Volatile @JvmStatic var enabled = DEFAULT

    const val C_STRIP = "spacemiss.strip_split"
    const val C_SHADOW_GAIN = "spacemiss.shadow.gain"
    const val C_SHADOW_LOST = "spacemiss.shadow.lost"
    const val C_SHADOW_LOST_UNDONE = "spacemiss.shadow.lost_undone"

    private val WORD_COUNTERS = listOf("exact", "sub1", "several", "missed_double", "missed_other", "extra_repeat", "extra_adjacent", "extra_other",
        "transposition_same", "transposition_cross").map { "words.$it" }
    private val NAMES: Set<String> = (WORD_COUNTERS + listOf("spacemiss.hand_glued", C_STRIP, "spacefix.split", "spacefix.decoder_split", "spacefix.restored")).toSet()

    /** a week number (year * 100 + ISO week) as a count of weeks, for ages */
    private fun weekIndex(week: Int) = week / 100 * 52 + week % 100

    /** the decayed evidence of [stats] at the ISO week [nowWeek] (numbers only) */
    fun evidence(stats: StatsStore, nowWeek: Int): Evidence {
        val e = Evidence()
        val now = weekIndex(nowWeek)
        for ((k, n) in stats.countersOf(NAMES)) {
            val age = if (k.week == StatsStore.OLDER_WEEK) MissedSpaceRate.OLDER_AGE_WEEKS else maxOf(0, now - weekIndex(k.week))
            val v = n * MissedSpaceRate.decay(age)
            when (k.name) {
                "spacemiss.hand_glued" -> e.hand += v
                C_STRIP -> e.strip += v
                "spacefix.split", "spacefix.decoder_split" -> e.auto += v
                "spacefix.restored" -> e.undone += v
                else -> e.boundaries += v
            }
        }
        return e
    }

    /** the personal rate of [stats] now (a pure function of its counters) */
    fun rateOf(stats: StatsStore, nowMs: Long): Double =
        try { MissedSpaceRate.rate(evidence(stats, dev.vibeboard.collect.IsoWeek.of(nowMs / 86_400_000L))) } catch (_: Throwable) { MissedSpaceRate.PRIOR }

    /** the prior the decoder uses with [touch]'s model: the personal rate with the switch on, the constant otherwise */
    @JvmStatic fun priorFor(touch: ShadowTouchModel): Double = if (enabled) touch.spaceMiss else MissedSpaceRate.PRIOR

    /** the decoder's price of an omitted space and its run pass for [touch]'s typist: the personal rate (switch on) or the constant, and [LiveParams.applyRunPass] with the eager split of [p] */
    @JvmStatic fun apply(p: dev.vibeboard.engine.decode.DecoderParams, touch: ShadowTouchModel) {
        val rate = priorFor(touch)
        p.pOmitSpace = rate
        LiveParams.applyRunPass(p, rate, enabled, p.splitCommonMargin != null)
    }

    /** a split of the typed word [typed] was picked from the strip as [picked] (the same letters with Space inside): evidence for */
    @JvmStatic fun onPick(typed: String?, picked: String?) {
        try {
            if (typed.isNullOrEmpty() || picked == null || !picked.contains(' ') || typed.contains(' ')) return
            if (picked.replace(" ", "").equals(typed, ignoreCase = true)) dev.vibeboard.collect.VbCollect.countOnly(C_STRIP)
        } catch (_: Throwable) {}
    }

    /** the typed string of the latest shadow-lost split (memory only), so that a restore of it can be counted */
    @Volatile private var lostTyped: String? = null

    /** the user restored [typed] over a split (SpaceRepair.onRestore) */
    @JvmStatic fun onRestore(typed: String) {
        try {
            if (lostTyped != null && lostTyped == typed.lowercase()) { lostTyped = null; dev.vibeboard.collect.VbCollect.countOnly(C_SHADOW_LOST_UNDONE) }
        } catch (_: Throwable) {}
    }

    /** the shadow check of one live decision (switch off): what the personal [rate] would have changed, counted */
    fun shadow(typed: String, r: DecodeResult, output: String, rate: Double, ngram: Boolean) {
        try {
            if (abs(rate - MissedSpaceRate.PRIOR) < 1e-9) return
            val lit = r.ranked.firstOrNull { it.isLiteral } ?: return
            val needMargin = if (ngram) (if (r.literalUnknown) LiveParams.UNKNOWN_MARGIN_NGRAM else LiveParams.MARGIN_NGRAM) else LiveParams.MARGIN
            fun reading(h: Hypothesis) = MissedSpaceRate.Reading(h.score, h.bounds.count { it == Hypothesis.BOUNDARY_OMIT },
                if (h.commonSplit) LiveParams.EAGER_SPLIT_MARGIN else needMargin)
            val chosen = if (output.contains(' ')) r.ranked.firstOrNull { !it.isLiteral && it.text == output }?.let { reading(it) } else null
            val others = r.ranked.filter { !it.isLiteral && it.words >= 2 && !it.blocked && it.text != output }.map { reading(it) }
            val bestOther = r.ranked.filter { !it.isLiteral && it.words == 1 && !it.blocked }.maxOfOrNull { it.score } ?: Double.NEGATIVE_INFINITY
            when (MissedSpaceRate.verdict(lit.score, chosen, others, bestOther, rate, LiveParams.ALPHA)) {
                MissedSpaceRate.Verdict.GAIN -> dev.vibeboard.collect.VbCollect.countOnly(C_SHADOW_GAIN)
                MissedSpaceRate.Verdict.LOST -> { lostTyped = typed.lowercase(); dev.vibeboard.collect.VbCollect.countOnly(C_SHADOW_LOST) }
                MissedSpaceRate.Verdict.NONE -> {}
            }
        } catch (_: Throwable) {}
    }
}
