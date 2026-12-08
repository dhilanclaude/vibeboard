// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.shadow

/**
 * How long a commit waits for the model's answer ([CascadeLive.beforeCommit]), from this device's recent answer times.
 *
 * Every request of the cascade ends in one of two ways, and both are kept (the last [SIZE] of each): answered after T ms (queued -> answer, also when the
 * answer came after the commit), or ended without an answer after d ms (replaced by a newer request, failed): then all we know is T > d.
 *
 * At a commit whose answer is not there yet, the request was queued [ageMs] ago, and the longest wait allowed is [maxMs] (the setting; 40 ms):
 *  - hits = answers that took between age and age + max (they would arrive within the wait);
 *    misses = answers that took longer than age + max, and requests without an answer that had already waited longer than age + max;
 *    answers that took less than age say nothing about a request that is still out; neither do requests that ended without an answer sooner than age + max.
 *  - fewer than [MIN_SAMPLES] requests seen so far: wait up to max (as before this rule).
 *  - fewer than [MIN_INFORMATIVE] hits + misses (this request is slower than nearly every recent one): wait at most [GRACE_MS].
 *  - hits / (hits + misses) below [MIN_HIT_SHARE]: the answer cannot plausibly arrive within the wait: do not wait.
 *  - otherwise wait until the latest hit would have arrived, plus [SLACK_MS], at most max.
 * The wait ends as soon as the answer is there, so a wait costs the time until the answer or the planned wait, whichever is shorter; never more than max.
 */
class AdaptiveWait(private val size: Int = SIZE) {
    /**
     * Answer times and times of requests that ended without an answer, each in a ring of its own: on a slow device every key's request replaces the
     * waiting one after a key interval, and those many short "no answer" times must not push the few real answer times out.
     */
    private class Ring(size: Int) {
        val v = FloatArray(size); var n = 0; var at = 0
        fun put(x: Float) { v[at] = x; at = (at + 1) % v.size; if (n < v.size) n++ }
        fun clear() { n = 0; at = 0 }
    }
    private val answers = Ring(size)
    private val unanswered = Ring(size)

    enum class Kind { NO_HISTORY, GRACE, SKIP, WAIT }
    class Plan(val kind: Kind, val waitMs: Long, val hits: Int, val misses: Int)

    @Synchronized fun answered(ms: Float) = answers.put(ms.coerceAtLeast(0.001f))
    @Synchronized fun noAnswer(ms: Float) = unanswered.put(ms.coerceAtLeast(0.001f))

    @Synchronized fun reset() { answers.clear(); unanswered.clear() }

    @Synchronized fun plan(ageMs: Float, maxMs: Long): Plan {
        if (maxMs <= 0) return Plan(Kind.SKIP, 0, 0, 0)
        if (answers.n + unanswered.n < MIN_SAMPLES) return Plan(Kind.NO_HISTORY, maxMs, 0, 0)
        val end = ageMs + maxMs
        var hits = 0; var misses = 0; var latestHit = 0f
        for (i in 0 until answers.n) {
            val v = answers.v[i]
            if (v > ageMs && v <= end) { hits++; if (v > latestHit) latestHit = v }
            else if (v > end) misses++
        }
        for (i in 0 until unanswered.n) if (unanswered.v[i] > end) misses++
        if (hits + misses < MIN_INFORMATIVE) return Plan(Kind.GRACE, minOf(maxMs, GRACE_MS), hits, misses)
        if (hits < MIN_HIT_SHARE * (hits + misses)) return Plan(Kind.SKIP, 0, hits, misses)
        val w = kotlin.math.ceil(latestHit - ageMs + SLACK_MS).toLong().coerceIn(1L, maxMs)
        return Plan(Kind.WAIT, w, hits, misses)
    }

    /**
     * The plan of the commit wait since the commit always waits for the model ([CascadeLive.beforeCommit]): always the whole budget [maxMs] while the answer is not there, with two exceptions that are not guesses about this word:
     * the budget is 0 (the user turned the wait off), and a device whose answers hardly ever come within the budget: of the last answers still out at this age ([HOPELESS_MIN] or more of them) fewer than a
     * tenth came within it. Only real answer times count: a request that ended without an answer (replaced by the next key's request) says nothing about how long the model takes, and counting it
     * was what made the old rule skip waits that would have been answered (docs/engine-decoder.md section 144). Answers still flow in for requests that were not waited for, so a device that
     * speeds up is waited for again.
     */
    @Synchronized fun planAlways(ageMs: Float, maxMs: Long): Plan {
        if (maxMs <= 0) return Plan(Kind.SKIP, 0, 0, 0)
        if (answers.n + unanswered.n < MIN_SAMPLES) return Plan(Kind.NO_HISTORY, maxMs, 0, 0)
        val end = ageMs + maxMs
        var hits = 0; var late = 0
        for (i in 0 until answers.n) { val v = answers.v[i]; if (v > ageMs) { if (v <= end) hits++ else late++ } }
        if (hits + late >= HOPELESS_MIN && hits * 10 < hits + late) return Plan(Kind.SKIP, 0, hits, late)
        return Plan(Kind.WAIT, maxMs, hits, late)
    }

    companion object {
        const val SIZE = 16
        const val HOPELESS_MIN = 6
        const val MIN_SAMPLES = 4
        const val MIN_INFORMATIVE = 2
        const val MIN_HIT_SHARE = 0.2
        const val GRACE_MS = 10L
        const val SLACK_MS = 4f
    }
}
