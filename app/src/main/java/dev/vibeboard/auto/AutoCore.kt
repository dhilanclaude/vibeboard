// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.auto

/**
 * "Let the keyboard choose" (docs/engine-decoder.md, "Automatic settings"): the pure rules, with no Android in them, so that unit tests can drive them with synthetic evidence.
 *
 * What the rules guarantee, for every automatic setting:
 *  - a value the person set by hand is never touched ([isManual]): a stored preference IS the person's choice; only a setting with no stored value can be automatic;
 *  - the shipped default is where every chooser starts, and what it falls back to;
 *  - a change needs the same candidate to win at two evaluations that are at least [MIN_GAP_WORDS] typed words apart, and after a change the setting rests for
 *    [COOLDOWN_WORDS] words ([decide]); only a safety fallback ([Evidence.urgent]) may act sooner: the model answering too late after a choice ([safetyBreach]), or a crash or ANR
 *    soon after a choice ([recentChange]); both put the standard back at once and the second also pauses all choosing ([CRASH_PAUSE_WORDS]);
 *  - decisions are made and applied only at the start of a field (never in the middle of a word), by the caller;
 *  - everything a chooser remembers is numbers ([ChooserState] is nine small integers).
 */
object AutoRules {
    /** evaluations of one chooser need at least this many typed words between two of them to count as two */
    const val MIN_GAP_WORDS = 500L
    /** after a change the setting is left alone for this many typed words */
    const val COOLDOWN_WORDS = 2000L
    /** a chooser looks at its evidence at most this often (typed words), at field starts */
    const val EVAL_EVERY_WORDS = 50L
    /** bump when a rule or a candidate set changes: a chooser that stored another version starts again from the default */
    /** 2: pooled evidence for the wait and the shadow rate, a dead band, finer answer-time buckets and tests for the thread arms; "keep" also rests  */
    const val RULE_VERSION = 2

    const val LEARNING = 0
    const val DECIDED = 1

    // ---------------------------------------------------------------- the safety fallbacks

    /** asked decisions since a choice of the model wait or of the thread arrangement before its in-time share is judged (a running window of this many to twice as many) */
    const val SAFETY_MIN_ASKED = 200
    /** an automatically chosen model setting whose in-time share falls under this (and not above what it was before the choice) goes back to the standard at once */
    const val SAFETY_SHARE = 0.90
    /** a crash or ANR puts back every choice made in the last this many typed words (about two days of typing) ... */
    const val CRASH_LOOKBACK_WORDS = 5000L
    /** ... and pauses all choosing for this many words (decisions, tournaments and shadow comparisons wait) */
    const val CRASH_PAUSE_WORDS = 10000L

    /**
     * Whether the model answers too late under a choice: at least [SAFETY_MIN_ASKED] asked decisions, an in-time share under [SAFETY_SHARE] and not above the share before the choice
     * ([beforeX1000], 1000 when unknown). The second part keeps a phone whose answers are late whatever is chosen (the choice then made it no worse) from choosing and reverting in a loop.
     */
    @JvmStatic fun safetyBreach(asked: Int, inTime: Int, beforeX1000: Long): Boolean {
        if (asked < SAFETY_MIN_ASKED) return false
        val share = inTime.toDouble() / asked
        return share < SAFETY_SHARE && share * 1000.0 <= beforeX1000
    }

    /** whether [s] holds a choice (a value other than [base]) made within [CRASH_LOOKBACK_WORDS] words before [words] */
    @JvmStatic fun recentChange(s: ChooserState, base: Int, words: Long): Boolean = s.phase == DECIDED && s.value != base && words - s.sinceWords < CRASH_LOOKBACK_WORDS

    /** whether the person set this setting: a stored value is a choice, whatever its value (a switch flipped back to the default is still a choice). The one rule of the upgrade. */
    @JvmStatic fun isManual(stored: Boolean): Boolean = stored

    /** a chooser's persisted state, numbers only; [value] is meaningful when [phase] is [DECIDED] */
    data class ChooserState(
        val phase: Int = LEARNING,
        val value: Int = 0,
        val sinceWords: Long = 0L,
        val pending: Int = NONE,
        val pendingWords: Long = 0L,
        val pendingCount: Int = 0,
        val ruleVersion: Int = RULE_VERSION,
        val changes: Int = 0,
    ) {
        /** the value in effect: the decided one, else [base] (the shipped default) */
        fun effective(base: Int): Int = if (phase == DECIDED) value else base

        /** the state and the number its last decision rested on ([evidence]) as the nine numbers of the stored list; [read] is the exact inverse */
        fun write(out: MutableList<Long>, evidence: Long) {
            out += phase.toLong(); out += value.toLong(); out += sinceWords; out += pending.toLong(); out += pendingWords; out += pendingCount.toLong(); out += ruleVersion.toLong(); out += changes.toLong(); out += evidence
        }

        companion object {
            /** reads nine numbers from [next]; the evidence goes to [evidence] */
            fun read(next: () -> Long, evidence: (Long) -> Unit): ChooserState =
                ChooserState(next().toInt(), next().toInt(), next(), next().toInt(), next(), next().toInt(), next().toInt(), next().toInt()).also { evidence(next()) }
        }
    }

    const val NONE = Int.MIN_VALUE

    /** what one evaluation found: [proposal] the candidate the evidence favors (null: not enough evidence yet); [urgent] a safety fallback that may skip confirmation and rest */
    class Evidence(val proposal: Int?, val urgent: Boolean = false)

    /** why a change happened, a small code for the log and for the plain sentence (4 was never used) */
    object Reason { const val EVIDENCE = 1; const val SAFETY = 2; const val KEEP_STANDARD = 3; const val CRASH = 5 }

    class Outcome(val state: ChooserState, val changedTo: Int?, val reason: Int)

    /**
     * One evaluation at [words] typed words. [base] is the shipped default.
     * Learning, or decided: the candidate must equal the proposal twice in a row, [MIN_GAP_WORDS] apart; a proposal equal to the value in effect clears the pending candidate; a "keep the
     * standard" decision (proposal equal to [base] while learning) is itself a decision (phase [DECIDED] at [base]: the label then says nothing differed) but counts as no change.
     */
    @JvmStatic fun decide(s0: ChooserState, ev: Evidence, base: Int, words: Long): Outcome {
        var s = s0
        if (s.ruleVersion != RULE_VERSION) s = ChooserState()   // another rule set: start again from the default
        val cur = s.effective(base)
        val p = ev.proposal ?: return Outcome(s.copy(pending = NONE, pendingCount = 0), null, 0)
        if (ev.urgent && p != cur) return Outcome(s.copy(phase = DECIDED, value = p, sinceWords = words, pending = NONE, pendingCount = 0, changes = s.changes + 1), p, Reason.SAFETY)
        if (p == cur) {
            val keep = if (s.phase == LEARNING) s.copy(phase = DECIDED, value = base, sinceWords = words, pending = NONE, pendingCount = 0) else s.copy(pending = NONE, pendingCount = 0)
            return Outcome(keep, null, if (s.phase == LEARNING) Reason.KEEP_STANDARD else 0)
        }
        if (s.phase == DECIDED && words - s.sinceWords < COOLDOWN_WORDS) return Outcome(s.copy(pending = NONE, pendingCount = 0), null, 0)   // resting: after a change AND after a decision to keep the standard
        if (s.pending != p) return Outcome(s.copy(pending = p, pendingWords = words, pendingCount = 1), null, 0)
        if (words - s.pendingWords < MIN_GAP_WORDS) return Outcome(s, null, 0)   // the same evaluation window: not a second look
        return Outcome(s.copy(phase = DECIDED, value = p, sinceWords = words, pending = NONE, pendingCount = 0, changes = s.changes + 1), p, Reason.EVIDENCE)
    }

    /** the due moment of the next evaluation: at most every [EVAL_EVERY_WORDS] typed words */
    @JvmStatic fun due(lastEvalWords: Long, words: Long): Boolean = lastEvalWords < 0 || words - lastEvalWords >= EVAL_EVERY_WORDS || words < lastEvalWords

    // ---------------------------------------------------------------- the model wait

    /** the candidates of the model wait in ms: the shipped 80 in the middle; never above 120 (about 2 ms mean extra delay per word) */
    val WAIT_CANDIDATES = intArrayOf(60, 80, 100, 120)
    /**
     * Longer wait: it must buy at least this much in-time share (an absolute fraction, one point) ...
     * Shorter wait: only when the shorter one loses no more than this ([WAIT_DOWN_LOSS], a tenth of a point: on a clean phone a longer wait buys nothing). The two margins are far apart on purpose (a dead band): a gain that sits between them leaves the wait where it is.
     * There is no absolute target (on some phones a share of the answers never arrives whatever the wait): only what a longer wait would buy is looked at.
     */
    const val WAIT_UP_GAIN = 0.01
    const val WAIT_DOWN_LOSS = 0.001
    /**
     * Asked decisions pooled before a look (300 cannot resolve a half point: its noise is larger than the gain). After a look the tally is halved, not cleared ([halve]): the evidence is a running pool of
     * about 1,500 to 2,250 decisions.
     */
    const val WAIT_MIN_ASKED = 1500

    /** upper bounds (ms after the commit) of the lag buckets of an answer; the last bucket is "later than the largest", and "never answered" is kept apart */
    val LAG_BOUNDS = intArrayOf(0, 20, 40, 60, 80, 100, 120)
    /** the bucket of a lag (answer time minus commit time, ms): 0 for "by the commit", up to [LAG_BOUNDS].size for "later than 120 ms" */
    @JvmStatic fun lagBucket(lagMs: Float): Int { for (i in LAG_BOUNDS.indices) if (lagMs <= LAG_BOUNDS[i]) return i; return LAG_BOUNDS.size }

    /** a running tally keeps half of what it holds: old evidence fades, a look is never a fresh start */
    @JvmStatic fun halve(a: IntArray) { for (k in a.indices) a[k] = a[k] / 2 }

    /**
     * The wait the pooled evidence favors, one step at a time from [cur] (the wait in effect). [lag] counts the asked decisions by [lagBucket], [never] those never answered. Up one candidate only if the
     * longer wait buys at least [WAIT_UP_GAIN]; down one only if the shorter one loses at most [WAIT_DOWN_LOSS]; otherwise [cur]. null: fewer than [WAIT_MIN_ASKED] asked decisions.
     */
    @JvmStatic fun proposeWait(lag: IntArray, never: Int, cur: Int = 80): Int? {
        val total = lag.sum() + never
        if (total < WAIT_MIN_ASKED) return null
        fun share(w: Int): Double { var n = 0; for (i in LAG_BOUNDS.indices) if (LAG_BOUNDS[i] <= w) n += lag[i]; return n.toDouble() / total }
        var k = WAIT_CANDIDATES.indices.minByOrNull { Math.abs(WAIT_CANDIDATES[it] - cur) } ?: 1
        if (k + 1 < WAIT_CANDIDATES.size && share(WAIT_CANDIDATES[k + 1]) - share(WAIT_CANDIDATES[k]) >= WAIT_UP_GAIN) return WAIT_CANDIDATES[k + 1]
        if (k > 0 && share(WAIT_CANDIDATES[k]) - share(WAIT_CANDIDATES[k - 1]) <= WAIT_DOWN_LOSS) return WAIT_CANDIDATES[k - 1]
        return WAIT_CANDIDATES[k]
    }

    // ---------------------------------------------------------------- the shadow sampling

    /**
     * The model's shadow scoring is sampled less often (1 in 8) when the share in time is low, and back to 1 in 4 when it is high; between the two thresholds (92 % and 96 %, a dead band: a phone near
     * one boundary must not swap) the rate stays where it is. It only feeds statistics, and a slow phone should not spend on it.
     */
    const val SAMPLE_SLOW_BELOW = 0.92
    const val SAMPLE_FAST_ABOVE = 0.96
    const val SAMPLE_DEFAULT = 4
    const val SAMPLE_SLOW = 8
    @JvmStatic fun proposeSample(inTime: Int, asked: Int, cur: Int = SAMPLE_DEFAULT): Int? {
        if (asked < WAIT_MIN_ASKED) return null
        val share = inTime.toDouble() / asked
        return if (cur == SAMPLE_SLOW) (if (share > SAMPLE_FAST_ABOVE) SAMPLE_DEFAULT else SAMPLE_SLOW) else (if (share < SAMPLE_SLOW_BELOW) SAMPLE_SLOW else SAMPLE_DEFAULT)
    }

    // ---------------------------------------------------------------- the thread arms

    /** one thread arrangement tried: [preset] an index of the model's thread presets, [wait] true: threads sleep between jobs, false: they spin first */
    class Arm(val preset: Int, val wait: Boolean) { val id: Int get() = preset * 2 + (if (wait) 1 else 0) }
    /** the standard arrangement first, then the challengers: the fast cores only and spinning */
    val ARMS = listOf(Arm(0, true), Arm(2, true), Arm(0, false))
    const val ARM_WORDS = 300L
    /** asked decisions per arm and round; two rounds: 400 per arm (a +4 point difference of in-time share is about 1.9 standard errors at that size, so only clear wins pass) */
    const val ARM_MIN_ASKED = 200
    const val ARM_ROUNDS = 2
    /** an arm whose in-time share falls under this over [ARM_MIN_ASKED] asked decisions is abandoned at once */
    const val ARM_SAFETY_SHARE = 0.90

    /**
     * Answer-time buckets (ms from the request), upper bounds, 5 ms steps to 100 ms and then 125, 150, 200; one more bucket for "later" (a never answered decision goes there). The first rule used 10 ms
     * buckets (20-25 % wide near the 90th percentile), which turned "10 % faster" into "one bucket down" and gave identical arms a winner by chance.
     */
    val ANS_BOUNDS = intArrayOf(5, 10, 15, 20, 25, 30, 35, 40, 45, 50, 55, 60, 65, 70, 75, 80, 85, 90, 95, 100, 125, 150, 200)
    @JvmStatic fun ansBucket(ms: Float): Int { for (i in ANS_BOUNDS.indices) if (ms <= ANS_BOUNDS[i]) return i; return ANS_BOUNDS.size }
    /** the 90th percentile of an answer-time histogram, as the upper bound of the bucket holding it (ms; 300 for the open bucket); -1 for an empty one */
    @JvmStatic fun p90(hist: IntArray): Int {
        val n = hist.sum(); if (n == 0) return -1
        var acc = 0
        for (i in hist.indices) { acc += hist[i]; if (acc * 10 >= n * 9) return if (i < ANS_BOUNDS.size) ANS_BOUNDS[i] else 300 }
        return 300
    }
    /** the share of a histogram's answers that came within [ms] (bucket upper bounds) */
    @JvmStatic fun shareWithin(hist: IntArray, ms: Int): Double {
        val n = hist.sum(); if (n == 0) return Double.NaN
        var c = 0; for (i in ANS_BOUNDS.indices) if (ANS_BOUNDS[i] <= ms) c += hist[i]
        return c.toDouble() / n
    }

    /** what one arm collected: words typed, decisions asked and in time, the model's processor time (microseconds, spinning included) and the answer-time histogram */
    class ArmStats(val words: Long, val asked: Int, val inTime: Int, val cpuUs: Long, val hist: IntArray) {
        fun cpuPerWord(): Double = if (words <= 0) Double.NaN else cpuUs.toDouble() / words
        fun share(): Double = if (asked <= 0) Double.NaN else inTime.toDouble() / asked
    }

    /** whether an arm has enough to be judged: [ARM_WORDS] x [ARM_ROUNDS] words and [ARM_MIN_ASKED] x [ARM_ROUNDS] asked decisions */
    @JvmStatic fun armReady(a: ArmStats): Boolean = a.words >= ARM_WORDS * ARM_ROUNDS && a.asked >= ARM_MIN_ASKED * ARM_ROUNDS

    // the tests of a challenger against the standard (all must hold; every difference needs its own z of 2.5, one-sided, and a size)
    const val ARM_Z = 2.5
    /** more answers within the standard's 90th-percentile time: at least this much more (a fraction) */
    const val ARM_MIN_FAST_GAIN = 0.04
    /** fewer answers later than 100 ms or never: at least this much fewer */
    const val ARM_MIN_TAIL_GAIN = 0.02
    /** more answers in time (at the wait in effect): at least this much more */
    const val ARM_MIN_INTIME_GAIN = 0.015
    /** no loss: of the share within the standard's p90 time, and of the share in time (fractions) */
    const val ARM_MAX_FAST_LOSS = 0.02
    const val ARM_MAX_INTIME_LOSS = 0.01
    /** processor time per word may be this factor of the standard's (the build-to-build spread of the processor time per word is large: tighter would mostly measure noise) */
    const val ARM_MAX_CPU = 1.10

    /** the one-sided z of [pa] (of [na]) above [pb] (of [nb]), pooled; 0 when undefined */
    @JvmStatic fun zGain(pa: Double, na: Int, pb: Double, nb: Int): Double {
        if (na <= 0 || nb <= 0 || pa.isNaN() || pb.isNaN()) return 0.0
        val p = (pa * na + pb * nb) / (na + nb)
        val se = Math.sqrt(p * (1 - p) * (1.0 / na + 1.0 / nb))
        return if (se <= 0.0) 0.0 else (pa - pb) / se
    }

    /**
     * The arm id the evidence favors: the standard (index 0) unless a challenger wins clearly on the share within the standard's 90th-percentile time, on the tail (answers later than 100 ms or never) or on
     * the share in time, each by its size and a z of [ARM_Z], without losing on the others and without costing more than [ARM_MAX_CPU] of the processor time per word. The first challenger that
     * passes with the most answers within the standard's p90 time wins. null while any arm lacks evidence. The caller starts a FRESH tournament for the second look (the statistics are cleared after each).
     */
    @JvmStatic fun proposeArm(stats: List<ArmStats>, arms: List<Arm> = ARMS): Int? {
        if (stats.size != arms.size || stats.any { !armReady(it) }) return null
        val base = stats[0]
        val t = p90(base.hist).takeIf { it > 0 } ?: return arms[0].id
        val nb = base.hist.sum(); val fastB = shareWithin(base.hist, t)
        val tailB = 1.0 - shareWithin(base.hist, 100)
        var best = 0; var bestFast = fastB
        for (i in 1 until arms.size) {
            val a = stats[i]; val na = a.hist.sum()
            val fastA = shareWithin(a.hist, t); val tailA = 1.0 - shareWithin(a.hist, 100)
            val fastWin = fastA - fastB >= ARM_MIN_FAST_GAIN && zGain(fastA, na, fastB, nb) >= ARM_Z
            val tailWin = tailB - tailA >= ARM_MIN_TAIL_GAIN && zGain(tailB, nb, tailA, na) >= ARM_Z
            val inWin = a.share() - base.share() >= ARM_MIN_INTIME_GAIN && zGain(a.share(), a.asked, base.share(), base.asked) >= ARM_Z
            val noLoss = fastA >= fastB - ARM_MAX_FAST_LOSS && a.share() >= base.share() - ARM_MAX_INTIME_LOSS
            val cheap = a.cpuPerWord() <= base.cpuPerWord() * ARM_MAX_CPU
            if ((fastWin || tailWin || inWin) && noLoss && cheap && (best == 0 || fastA > bestFast)) { best = i; bestFast = fastA }
        }
        return arms[best].id
    }
}
