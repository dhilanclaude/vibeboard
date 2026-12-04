// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.auto

/**
 * "Let the keyboard choose" (docs/engine-decoder.md, "Automatic settings"): the pure rules, with no Android in them, so that unit tests can drive them with synthetic evidence.
 *
 * What the rules guarantee, for every automatic setting:
 *  - a value the person set by hand is never touched ([isManual]): a stored preference IS the person's choice; only a setting with no stored value can be automatic;
 *  - the shipped default is where every chooser starts, and what it falls back to;
 *  - a change needs the same candidate to win at [CONFIRMATIONS] evaluations that are at least [MIN_GAP_WORDS] typed words apart, and after a change the setting rests for
 *    [COOLDOWN_WORDS] words ([decide]); only a safety fallback ([Evidence.urgent]) may act sooner;
 *  - decisions are made and applied only at the start of a field (never in the middle of a word), by the caller;
 *  - everything a chooser remembers is numbers ([ChooserState] is nine small integers).
 */
object AutoRules {
    /** evaluations of one chooser need at least this many typed words between two of them to count as two */
    const val MIN_GAP_WORDS = 500L
    /** the same candidate must win this many times in a row */
    const val CONFIRMATIONS = 2
    /** after a change the setting is left alone for this many typed words */
    const val COOLDOWN_WORDS = 2000L
    /** a chooser looks at its evidence at most this often (typed words), at field starts */
    const val EVAL_EVERY_WORDS = 50L
    /** bump when a rule or a candidate set changes: a chooser that stored another version starts again from the default */
    const val RULE_VERSION = 1

    const val LEARNING = 0
    const val DECIDED = 1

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
    }

    const val NONE = Int.MIN_VALUE

    /** what one evaluation found: [proposal] the candidate the evidence favors (null: not enough evidence yet); [urgent] a safety fallback that may skip confirmation and rest */
    class Evidence(val proposal: Int?, val urgent: Boolean = false)

    /** why a change happened, a small code for the log and for the plain sentence */
    object Reason { const val EVIDENCE = 1; const val SAFETY = 2; const val KEEP_STANDARD = 3; const val RESET = 4 }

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
        if (s.phase == DECIDED && s.changes > 0 && words - s.sinceWords < COOLDOWN_WORDS) return Outcome(s.copy(pending = NONE, pendingCount = 0), null, 0)   // resting
        if (s.pending != p) return Outcome(s.copy(pending = p, pendingWords = words, pendingCount = 1), null, 0)
        if (words - s.pendingWords < MIN_GAP_WORDS) return Outcome(s, null, 0)   // the same evaluation window: not a second look
        val n = s.pendingCount + 1
        if (n < CONFIRMATIONS) return Outcome(s.copy(pendingCount = n, pendingWords = words), null, 0)
        return Outcome(s.copy(phase = DECIDED, value = p, sinceWords = words, pending = NONE, pendingCount = 0, changes = s.changes + 1), p, Reason.EVIDENCE)
    }

    /** the due moment of the next evaluation: at most every [EVAL_EVERY_WORDS] typed words */
    @JvmStatic fun due(lastEvalWords: Long, words: Long): Boolean = lastEvalWords < 0 || words - lastEvalWords >= EVAL_EVERY_WORDS || words < lastEvalWords

    // ---------------------------------------------------------------- the model wait

    /** the candidates of the model wait in ms: the shipped 80 in the middle; never above 120 (about 2 ms mean extra delay per word) */
    val WAIT_CANDIDATES = intArrayOf(60, 80, 100, 120)
    /** a wait must put at least this share of the asked decisions in time, else the next candidate is looked at */
    const val WAIT_TARGET = 0.97
    /** a longer wait must buy at least this much more in-time share (an absolute fraction) to be chosen */
    const val WAIT_MIN_GAIN = 0.005
    /** asked decisions in one evidence window */
    const val WAIT_MIN_ASKED = 300

    /** upper bounds (ms after the commit) of the lag buckets of an answer; the last bucket is "later than the largest", and "never answered" is kept apart */
    val LAG_BOUNDS = intArrayOf(0, 20, 40, 60, 80, 100, 120)
    /** the bucket of a lag (answer time minus commit time, ms): 0 for "by the commit", up to [LAG_BOUNDS].size for "later than 120 ms" */
    @JvmStatic fun lagBucket(lagMs: Float): Int { for (i in LAG_BOUNDS.indices) if (lagMs <= LAG_BOUNDS[i]) return i; return LAG_BOUNDS.size }

    /**
     * The smallest candidate wait whose in-time share reaches [WAIT_TARGET], looking at the next candidate only while the share is below the target and the next one buys at least
     * [WAIT_MIN_GAIN]. [lag] counts the asked decisions by [lagBucket] (size [LAG_BOUNDS].size + 1) and [never] those never answered; null: fewer than [WAIT_MIN_ASKED] asked.
     */
    @JvmStatic fun proposeWait(lag: IntArray, never: Int): Int? {
        val total = lag.sum() + never
        if (total < WAIT_MIN_ASKED) return null
        fun share(w: Int): Double { var n = 0; for (i in LAG_BOUNDS.indices) if (LAG_BOUNDS[i] <= w) n += lag[i]; return n.toDouble() / total }
        var best = WAIT_CANDIDATES[0]
        for (i in 0 until WAIT_CANDIDATES.size - 1) {
            if (share(best) >= WAIT_TARGET) break
            val next = WAIT_CANDIDATES[i + 1]
            if (share(next) - share(best) >= WAIT_MIN_GAIN) best = next else break
        }
        return best
    }

    // ---------------------------------------------------------------- the shadow sampling

    /** the in-time share (at the wait in effect) under which the model's shadow scoring is sampled less often: it only feeds statistics, and a slow phone should not spend on it */
    const val SAMPLE_SLOW_SHARE = 0.95
    const val SAMPLE_DEFAULT = 4
    const val SAMPLE_SLOW = 8
    @JvmStatic fun proposeSample(inTime: Int, asked: Int): Int? = if (asked < WAIT_MIN_ASKED) null else if (inTime.toDouble() / asked < SAMPLE_SLOW_SHARE) SAMPLE_SLOW else SAMPLE_DEFAULT

    // ---------------------------------------------------------------- the thread arms

    /** one thread arrangement tried: [preset] an index of the model's thread presets, [wait] true: threads sleep between jobs, false: they spin first */
    class Arm(val preset: Int, val wait: Boolean) { val id: Int get() = preset * 2 + (if (wait) 1 else 0) }
    /** the standard arrangement first, then the challengers: the fast cores only (the owner's trial) and spinning */
    val ARMS = listOf(Arm(0, true), Arm(2, true), Arm(0, false))
    const val ARM_WORDS = 300L
    const val ARM_MIN_ASKED = 100
    const val ARM_ROUNDS = 2
    /** a challenger must cut the 90th percentile of the answer time by this share, ... */
    const val ARM_MIN_P90_GAIN = 0.10
    /** ... without using more processor time per word than this factor of the standard's, ... */
    const val ARM_MAX_CPU = 1.05
    /** ... and without losing in-time share (an absolute fraction) */
    const val ARM_MAX_INTIME_LOSS = 0.005
    /** an arm whose in-time share falls under this over [ARM_MIN_ASKED] asked decisions is abandoned at once */
    const val ARM_SAFETY_SHARE = 0.90

    /** the answer-time buckets (ms from the request), upper bounds; one more bucket for "later" */
    val ANS_BOUNDS = intArrayOf(10, 20, 30, 40, 50, 60, 80, 100, 150, 200)
    @JvmStatic fun ansBucket(ms: Float): Int { for (i in ANS_BOUNDS.indices) if (ms <= ANS_BOUNDS[i]) return i; return ANS_BOUNDS.size }
    /** the 90th percentile of an answer-time histogram, as the upper bound of the bucket holding it (ms; 300 for the open bucket); -1 for an empty one */
    @JvmStatic fun p90(hist: IntArray): Int {
        val n = hist.sum(); if (n == 0) return -1
        var acc = 0
        for (i in hist.indices) { acc += hist[i]; if (acc * 10 >= n * 9) return if (i < ANS_BOUNDS.size) ANS_BOUNDS[i] else 300 }
        return 300
    }

    /** what one arm collected: words typed, decisions asked and in time, the model's processor time (microseconds, spinning included) and the answer-time histogram */
    class ArmStats(val words: Long, val asked: Int, val inTime: Int, val cpuUs: Long, val hist: IntArray) {
        fun cpuPerWord(): Double = if (words <= 0) Double.NaN else cpuUs.toDouble() / words
        fun share(): Double = if (asked <= 0) Double.NaN else inTime.toDouble() / asked
    }

    /** whether an arm has enough to be judged: [ARM_WORDS] x [ARM_ROUNDS] words and [ARM_MIN_ASKED] x [ARM_ROUNDS] asked decisions */
    @JvmStatic fun armReady(a: ArmStats): Boolean = a.words >= ARM_WORDS * ARM_ROUNDS && a.asked >= ARM_MIN_ASKED * ARM_ROUNDS

    /** the arm id the evidence favors: the standard (index 0) unless a challenger meets all of [ARM_MIN_P90_GAIN], [ARM_MAX_CPU], [ARM_MAX_INTIME_LOSS]; the best p90 wins; null while any arm lacks evidence */
    @JvmStatic fun proposeArm(stats: List<ArmStats>, arms: List<Arm> = ARMS): Int? {
        if (stats.size != arms.size || stats.any { !armReady(it) }) return null
        val base = stats[0]; val bp = p90(base.hist).toDouble()
        var best = 0; var bestP = bp
        for (i in 1 until arms.size) {
            val a = stats[i]; val ap = p90(a.hist).toDouble()
            val faster = bp > 0 && ap <= bp * (1.0 - ARM_MIN_P90_GAIN)
            val cheap = a.cpuPerWord() <= base.cpuPerWord() * ARM_MAX_CPU
            val ok = a.share() >= base.share() - ARM_MAX_INTIME_LOSS
            if (faster && cheap && ok && ap < bestP) { best = i; bestP = ap }
        }
        return arms[best].id
    }
}
