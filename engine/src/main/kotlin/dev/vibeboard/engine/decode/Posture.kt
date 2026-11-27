// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** How the phone is held while typing: two thumbs, the right thumb only, the left thumb only. */
enum class Posture { TWO, RIGHT, LEFT;
    companion object {
        const val N = 3
        fun of(i: Int): Posture = entries.getOrElse(i) { TWO }
    }
}

/**
 * The generic starting values of the posture detector (round numbers from the thumb-typing literature, not any person's data); every one
 * that the phone can measure is replaced by the user's own value once [PostureLearned] holds enough taps.
 */
class PostureParams(
    /** the share of typing in each posture that a switch goes to (learned: the long-run average of the posterior) */
    val base: DoubleArray = doubleArrayOf(0.8, 0.1, 0.1),
    /** chance of a change of posture before a tap inside a word, before the first tap of a word, after a pause of [pauseMs] */
    val epsIn: Double = 0.002, val epsWord: Double = 0.03, val epsPause: Double = 0.3, val pauseMs: Long = 3000,
    /** one thumb: ln(interval ms) ~ N(a1 + b1 * log2(1 + distance in key pitches), s1^2) (a movement law of the Fitts kind) */
    val a1: Double = ln(120.0), val b1: Double = 0.25, val s1: Double = 0.35,
    /** two thumbs, a pair of taps on different halves: ln(interval ms) ~ N(a2, s2^2), whatever the distance (the other thumb was waiting) */
    val a2: Double = ln(120.0), val s2: Double = 0.5,
    /** share of cross-half pairs whose touches overlap in time with two thumbs, and with one (only a sensor glitch can) */
    val rho: Double = 0.05, val rho1: Double = 0.003,
    /** the most one pair of taps can move the log odds (nats) */
    val cap: Double = 4.0,
    /** weight, cap and minimum learned taps per half of the touch-ellipse angle evidence */
    val orientW: Double = 0.5, val orientCap: Double = 2.0, val orientMin: Double = 100.0,
    /** a swipe gesture: ln of how much likelier one thumb is than two */
    val swipeLr: Double = ln(3.0),
    /** pairs further apart in time than this are no timing evidence */
    val maxIntervalMs: Long = 1000,
)

/**
 * What the detector learns from the phone's own taps: sums only (no taps, no order, no text). Layout of [v] (see [SIZE]): 0-5 the one-thumb
 * movement law from same-half pairs (w, x, y, xx, xy, yy; x = log2(1 + distance), y = ln interval), 6-8 the two-thumb cross-half law (w, y, yy,
 * weighted by the posterior of two thumbs), 9-10 rollover (weighted cross-half pairs, of which overlapping), 11-34 the touch-ellipse angle
 * per half (12 bins over -pi/2..pi/2, left then right, weighted by the posterior of two thumbs), 35-37 the summed posterior per posture.
 */
class PostureLearned(val v: DoubleArray = DoubleArray(SIZE)) {
    init { require(v.size == SIZE) }
    fun hist(half: Int, bin: Int) = v[HIST + half * BINS + bin] + 1.0
    fun histSum(half: Int): Double { var s = 0.0; for (b in 0 until BINS) s += hist(half, b); return s }
    fun copy() = PostureLearned(v.clone())

    /** the parameters in effect: [p0] with every value the sums can support replaced by the measured one */
    fun params(p0: PostureParams = PostureParams()): PostureParams {
        var a1 = p0.a1; var b1 = p0.b1; var s1 = p0.s1; var a2 = p0.a2; var s2 = p0.s2; var rho = p0.rho; var base = p0.base
        val w = v[0]
        if (w >= MIN_PAIRS) {
            val mx = v[1] / w; val my = v[2] / w; val vx = v[3] / w - mx * mx
            if (vx > 0.05) {
                val b = ((v[4] / w - mx * my) / vx).coerceIn(0.05, 0.6); val a = my - b * mx
                val r = v[5] / w - 2 * a * my - 2 * b * (v[4] / w) + a * a + 2 * a * b * mx + b * b * v[3] / w
                a1 = a; b1 = b; s1 = sqrt(max(r, 1e-4)).coerceIn(0.2, 0.6)
            }
        }
        if (v[6] >= MIN_PAIRS) { val m = v[7] / v[6]; a2 = m; s2 = sqrt(max(v[8] / v[6] - m * m, 1e-4)).coerceIn(0.25, 0.8) }
        if (v[9] >= MIN_PAIRS) rho = (v[10] / v[9]).coerceIn(0.01, 0.3)
        val ps = v[POST] + v[POST + 1] + v[POST + 2]
        if (ps >= 500) {
            val b = DoubleArray(3) { max(0.02, v[POST + it] / ps) }; val z = b.sum(); for (i in 0..2) b[i] /= z; base = b
        }
        return PostureParams(base, p0.epsIn, p0.epsWord, p0.epsPause, p0.pauseMs, a1, b1, s1, a2, s2, rho, p0.rho1, p0.cap, p0.orientW, p0.orientCap,
            p0.orientMin, p0.swipeLr, p0.maxIntervalMs)
    }

    companion object {
        const val BINS = 12
        const val HIST = 11
        const val POST = HIST + 2 * BINS
        const val SIZE = POST + 3
        const val MIN_PAIRS = 200.0
        fun bin(theta: Double): Int = ((theta + PI / 2) / PI * BINS).toInt().coerceIn(0, BINS - 1)
    }
}

/**
 * The posture detector: a posterior over [Posture] from the recent taps, causal and cheap (a few multiplications per tap). A hidden Markov
 * filter with a sticky prior (a change is likely only between words or after a pause) and per-tap evidence:
 * - the time between two taps on different halves against the distance between them: one thumb must travel (its movement law, learned from
 *   same-half pairs, which one thumb makes in every posture), two thumbs make such pairs fast whatever the distance;
 * - two touches down at once (rollover) on different halves: impossible for one thumb;
 * - which thumb (it never changes the probability of one thumb, only splits it between right and left): the touch's angle, size and pressure against the
 *   calibration rounds of each thumb ([SideModel]) when the person has made them; else only the angle of a tap on the right half against the angles
 *   learned for the two halves under two thumbs (the left half's angles say nothing reliable about the right thumb);
 * - a swipe gesture (one-handed typing is more often swiped).
 * Timing and rollover tell one thumb from two; the shape of the touch tells the right thumb from the left. Not thread-safe:
 * one caller (the collector's thread).
 */
class PostureDetector(val learned: PostureLearned = PostureLearned(), private val p0: PostureParams = PostureParams(), private val learn: Boolean = true) {
    var params: PostureParams = learned.params(p0); private set
    private val post = params.base.clone()
    private var n = 0

    /** the current posterior (a copy) */
    fun posterior(): DoubleArray = post.clone()
    fun mostLikely(): Posture { var b = 0; for (i in 1 until 3) if (post[i] > post[b]) b = i; return Posture.of(b) }

    fun reset() { val b = params.base; for (i in 0..2) post[i] = b[i] }
    fun refresh() { params = learned.params(p0) }

    private fun predict(eps: Double) { val b = params.base; for (i in 0..2) post[i] = (1 - eps) * post[i] + eps * b[i] }
    private fun update(ll: DoubleArray) {
        val m = max(ll[0], max(ll[1], ll[2])); var z = 0.0
        for (i in 0..2) { post[i] *= exp(ll[i] - m); z += post[i] }
        for (i in 0..2) post[i] /= z
    }

    /** the log-likelihood ratio (two thumbs over one) of a cross-half pair: interval [gapMs], [dist] key pitches apart, overlapping or not */
    fun pairEvidence(gapMs: Long, dist: Double, rollover: Boolean): Double {
        val p = params
        val d = if (rollover) ln(p.rho) - ln(p.rho1) else {
            val y = ln(max(gapMs, 10L).toDouble()); val x = log2p1(dist)
            val l1 = -0.5 * sq((y - p.a1 - p.b1 * x) / p.s1) - ln(p.s1)
            val l2 = -0.5 * sq((y - p.a2) / p.s2) - ln(p.s2)
            (l2 + ln(1 - p.rho)) - (l1 + ln(1 - p.rho1))
        }
        return d.coerceIn(-p.cap, p.cap)
    }

    /**
     * One tap. [half] 0 left / 1 right; [gapMs] since the previous touch's down (negative: none); [cross] the previous touch was on the other
     * half; [dist] key pitches from the previous touch; [theta] the touch ellipse's angle (rad), [thetaValid] false when the device gives none;
     * [minor] (key pitches) and [pressure] of the touch, <= 0 when not reported (they only feed the calibrated side model, [side]).
     * Returns the posterior after the tap (a copy).
     */
    fun tap(half: Int, theta: Double, thetaValid: Boolean, wordStart: Boolean, gapMs: Long, cross: Boolean, dist: Double, rollover: Boolean,
            minor: Double = 0.0, pressure: Double = 0.0): DoubleArray {
        val p = params
        predict(if (gapMs < 0 || gapMs >= p.pauseMs) p.epsPause else if (wordStart) p.epsWord else p.epsIn)
        val ll = DoubleArray(3)
        val timed = gapMs in 1..p.maxIntervalMs
        if (timed && cross) ll[0] = pairEvidence(gapMs, dist, rollover)
        update(ll)
        sideEvidence(half, theta, thetaValid, minor, pressure)?.let { splitOneThumb(it) }
        if (learn) {
            val v = learned.v; val pt = post[0]
            if (timed) {
                val y = ln(max(gapMs, 10L).toDouble()); val x = log2p1(dist)
                if (!cross) { v[0] += 1.0; v[1] += x; v[2] += y; v[3] += x * x; v[4] += x * y; v[5] += y * y }
                else {
                    if (!rollover) { v[6] += pt; v[7] += pt * y; v[8] += pt * y * y }
                    v[9] += pt; if (rollover) v[10] += pt
                }
            }
            if (thetaValid) v[PostureLearned.HIST + half * PostureLearned.BINS + PostureLearned.bin(theta)] += pt
            for (i in 0..2) v[PostureLearned.POST + i] += post[i]
            if (++n % 200 == 0) refresh()
        }
        return post.clone()
    }

    /** the calibrated side model (the person's own right-thumb and left-thumb rounds), or null: then the proxy learned from two-thumb typing ([sideEvidence]) */
    @Volatile var side: SideModel? = null

    /**
     * The log odds (right thumb : left thumb, weighted and capped) one tap gives, or null for none. With a calibrated [side] model: its angle, minor
     * axis and pressure terms. Without: only a tap on the RIGHT half, whose angle is compared with the two-thumb angles learned for the two halves (a
     * left thumb reaching across leaves an angle unlike the right half's; calibration rounds showed this to be reliable, while the same comparison
     * for a tap on the left half is not: a right thumb's reach spreads its angle, so that evidence is not used).
     */
    private fun sideEvidence(half: Int, theta: Double, thetaValid: Boolean, minor: Double, pressure: Double): Double? {
        val p = params
        side?.let { return (p.orientW * it.logOdds(half, theta, thetaValid, minor, pressure)).coerceIn(-p.orientCap, p.orientCap) }
        if (half != 1 || !thetaValid || learned.histSum(0) < p.orientMin || learned.histSum(1) < p.orientMin) return null
        val b = PostureLearned.bin(theta)
        val own = ln(learned.hist(1, b) / learned.histSum(1)); val oth = ln(learned.hist(0, b) / learned.histSum(0))
        return -(p.orientW * (oth - own)).coerceIn(-p.orientCap, p.orientCap)
    }

    /** moves weight between the right and the left thumb by the odds [logOdds] (right : left) and leaves the probability of one thumb as it is */
    private fun splitOneThumb(logOdds: Double) {
        val s = post[1] + post[2]
        val r = post[1] * exp(logOdds / 2); val l = post[2] * exp(-logOdds / 2)
        if (r + l > 0.0) { post[1] = s * r / (r + l); post[2] = s * l / (r + l) }
    }

    /** A swipe gesture (a word typed by sliding): evidence for one thumb; the next taps start a new word. */
    fun swipe(): DoubleArray {
        predict(params.epsWord)
        update(doubleArrayOf(0.0, params.swipeLr, params.swipeLr))
        return post.clone()
    }

    companion object {
        /** the posterior a decision may act on: the most probable posture when it has at least this much */
        const val DECIDE_MIN = 0.6
        /**
         * One thumb is likely but neither side reaches [DECIDE_MIN] (right and left are told apart only by the angles of the far half's touches,
         * which say little for some grips): the decision then uses the mixture of both one-thumb models ([PostureCentres.mixUnknown]).
         */
        fun oneSideUnknown(post: DoubleArray): Boolean = deciding(post) == Posture.TWO && post[1] + post[2] >= ONE_MIN
        /** the share of the right thumb among the one-thumb postures (0.5 when neither has any weight) */
        fun rightShare(post: DoubleArray): Double { val one = post[1] + post[2]; return if (one <= 1e-9) 0.5 else post[1] / one }
        /** the one-thumb probability the side-unknown centers need */
        const val ONE_MIN = 0.75
        /** how far the side-unknown centers move from the two-thumb ones toward the right/left mixture (0: two thumbs, 1: the full mixture) */
        const val UNKNOWN_SHRINK = 0.75
        private fun sq(x: Double) = x * x
        private fun log2p1(d: Double) = ln(1 + max(0.0, d)) / ln(2.0)
        /** the posture a decision uses for a posterior: one-thumb postures only when they are at least [DECIDE_MIN], else two thumbs (today's model) */
        fun deciding(post: DoubleArray): Posture {
            var b = 0; for (i in 1 until 3) if (post[i] > post[b]) b = i
            return if (b != 0 && post[b] >= DECIDE_MIN) Posture.of(b) else Posture.TWO
        }
    }
}

/**
 * Per-posture landing centers from soft per-posture sums, shrunk toward the pooled centers: the posture's mean difference from the pooled
 * center, per group (same row, same half) with [groupPrior] taps of zero, then per key toward its group's difference with [keyPrior] taps.
 * A posture with few taps is today's model; it can only move as far as its own taps show.
 */
object PostureCentres {
    const val KEY_PRIOR = 8.0
    const val GROUP_PRIOR = 20.0

    /** one coordinate of the side-unknown centers: the two-thumb value moved [shrink] of the way to the mix of the right-thumb and left-thumb values weighted [wRight] / 1 - [wRight] */
    fun mixUnknown(two: Double, right: Double, left: Double, wRight: Double, shrink: Double): Double = two + shrink * (wRight * right + (1 - wRight) * left - two)

    /**
     * [codes] the keys; [pooled] their pooled offsets (px, x then y per key, 2*n), [group] their group, [n], [sx], [sy] the posture's soft
     * sums per key (taps, and the sums of the landing minus the printed center, px). Returns the posture's offsets (px, 2*n), each moved at most
     * [limit] (px) per key in total like the pooled ones.
     */
    fun derive(pooled: DoubleArray, group: IntArray, n: DoubleArray, sx: DoubleArray, sy: DoubleArray, limit: DoubleArray): DoubleArray {
        val k = group.size
        val dx = DoubleArray(k) { sx[it] - n[it] * pooled[2 * it] }; val dy = DoubleArray(k) { sy[it] - n[it] * pooled[2 * it + 1] }
        val gN = HashMap<Int, Double>(); val gX = HashMap<Int, Double>(); val gY = HashMap<Int, Double>()
        for (i in 0 until k) { gN.merge(group[i], n[i], Double::plus); gX.merge(group[i], dx[i], Double::plus); gY.merge(group[i], dy[i], Double::plus) }
        val out = DoubleArray(2 * k)
        for (i in 0 until k) {
            val g = group[i]; val gn = gN[g] ?: 0.0
            val gdx = (gX[g] ?: 0.0) / (gn + GROUP_PRIOR); val gdy = (gY[g] ?: 0.0) / (gn + GROUP_PRIOR)
            var ox = pooled[2 * i] + (dx[i] + KEY_PRIOR * gdx) / (n[i] + KEY_PRIOR)
            var oy = pooled[2 * i + 1] + (dy[i] + KEY_PRIOR * gdy) / (n[i] + KEY_PRIOR)
            val len = sqrt(ox * ox + oy * oy)
            if (len > limit[i] && len > 0) { ox *= limit[i] / len; oy *= limit[i] / len }
            out[2 * i] = ox; out[2 * i + 1] = oy
        }
        return out
    }
}
