// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.learn

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow

/**
 * The personal missed-space rate (docs/engine-decoder.md, section "Personal missed-space rate"): how often this typist leaves out the Space between two words
 * (no tap at all, not a wrong letter), learned from evidence the keyboard already sees, as a replacement for the decoder's constant prior
 * ([PRIOR], DecoderParams.pOmitSpace, the same for everyone).
 *
 * Evidence, all of it counts of events (never text): a hand fix that puts a Space into a run-together word ([Evidence.hand]), a split picked from the strip
 * ([Evidence.strip]), and the automatic splits the keyboard made ([Evidence.auto]) of which the user restored some ([Evidence.undone], evidence against).
 * The exposure is the number of words typed ([Evidence.boundaries]: one word boundary each).
 *
 * The estimate is a shrunk ratio: (PRIOR * [PRIOR_BOUNDARIES] + evidence) / ([PRIOR_BOUNDARIES] + boundaries), so that with few observations it stays at the
 * prior, kept inside [[MIN], [MAX]]. Evidence and exposure are weighted by their age with a half-life of [HALF_LIFE_WEEKS] weeks ([decay]).
 * An automatic split the user kept is weak evidence for (it was the keyboard's own guess: [W_AUTO], well below a hand fix, so that the estimate does not feed on itself);
 * a restored one counts [W_UNDONE] against, and the evidence never goes below zero. Hand fixes and strip picks see only the misses the user noticed: the estimate is a lower
 * bound of the true rate for a typist who leaves some glued words alone, which is the safe side.
 */
object MissedSpaceRate {
    /** the constant prior of every install before this learner: one missed space per 1,000 word boundaries */
    const val PRIOR = 0.001
    /** weight of the prior in boundaries: 3 events at the prior rate; the estimate has moved halfway to the data after this many boundaries */
    const val PRIOR_BOUNDARIES = 3000.0
    /** a typist who never drops a space is read at least this price (1.4 nats cheaper than the prior); a floor because a missed space nobody noticed leaves no trace */
    const val MIN = 0.0004
    /**
     * the highest rate used: one boundary in fifty. The replay on public typists who drop 3 % and 5 % of their spaces (runs/vibeboard/missedrate-replay-2026-12-14.md) did best with a
     * prior of about 0.013 to 0.022, BELOW their true rate: a higher prior splits more correct compound words than it repairs run-together ones.
     */
    const val MAX = 0.02
    /** the age at which evidence and exposure weigh half: counters are weekly, older than the kept weeks they are one bucket (see [OLDER_AGE_WEEKS]) */
    const val HALF_LIFE_WEEKS = 26.0
    /** the age assumed for the counters of the weeks older than the kept ones (they were summed into one bucket) */
    const val OLDER_AGE_WEEKS = 39
    const val W_HAND = 1.0
    const val W_STRIP = 1.0
    const val W_AUTO = 0.25
    const val W_UNDONE = 2.0

    /** decayed sums; [boundaries] is the exposure (words typed) */
    class Evidence(var hand: Double = 0.0, var strip: Double = 0.0, var auto: Double = 0.0, var undone: Double = 0.0, var boundaries: Double = 0.0) {
        /** the net events for a missed space (never negative) */
        val net: Double get() = max(0.0, W_HAND * hand + W_STRIP * strip + W_AUTO * auto - W_UNDONE * undone)
        fun add(o: Evidence, w: Double = 1.0) { hand += w * o.hand; strip += w * o.strip; auto += w * o.auto; undone += w * o.undone; boundaries += w * o.boundaries }
    }

    /** the weight of counts that are [ageWeeks] old */
    fun decay(ageWeeks: Int): Double = 0.5.pow(max(0, ageWeeks) / HALF_LIFE_WEEKS)

    /** the personal rate for [e] (see the class comment) */
    fun rate(e: Evidence): Double =
        ((PRIOR * PRIOR_BOUNDARIES + e.net) / (PRIOR_BOUNDARIES + max(0.0, e.boundaries))).coerceIn(MIN, MAX)

    /**
     * The decoder's score change (nats, as the decoder adds it: the prior is part of the touch term, so it is multiplied by [alpha]) that a reading with [omitted] never-tapped
     * spaces gets when the prior is [rate] instead of [PRIOR]: positive when the rate is higher.
     */
    fun deltaNats(omitted: Int, rate: Double, alpha: Double): Double = alpha * omitted * ln(rate / PRIOR)

    /** what the personal rate would have changed in one decision (shadow, switch off) */
    enum class Verdict { NONE, GAIN, LOST }

    /** one reading for [verdict]: its score, the number of never-tapped spaces, the margin over the literal it needed */
    class Reading(val score: Double, val omitted: Int, val needed: Double)

    /**
     * What the personal [rate] would have changed in a decision where the typed string scored [literalScore]. [chosen]: the reading the decision committed when it was a
     * reading of several words (null: the literal or a one-word reading was committed); [others]: the readings of several words that were not committed, and
     * [bestOther]: the best score among the one-word readings that were not committed (a split must also beat that to win).
     * GAIN: a split that lost would win; LOST: a split that was made would not have been. Plain score arithmetic: the cascade's mixture is not replayed.
     */
    fun verdict(literalScore: Double, chosen: Reading?, others: List<Reading>, bestOther: Double, rate: Double, alpha: Double): Verdict {
        if (abs(rate - PRIOR) < 1e-9) return Verdict.NONE
        if (chosen != null) {
            if (chosen.omitted == 0) return Verdict.NONE
            return if (chosen.score + deltaNats(chosen.omitted, rate, alpha) - literalScore < chosen.needed) Verdict.LOST else Verdict.NONE
        }
        for (h in others) {
            if (h.omitted == 0 || h.score - literalScore >= h.needed) continue
            val s = h.score + deltaNats(h.omitted, rate, alpha)
            if (s - literalScore >= h.needed && s >= bestOther) return Verdict.GAIN
        }
        return Verdict.NONE
    }
}
