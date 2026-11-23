// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.shadow

import dev.vibeboard.collect.CascadeLog
import dev.vibeboard.collect.Timing
import dev.vibeboard.engine.decode.CascadeRule
import dev.vibeboard.engine.decode.DecodeResult
import dev.vibeboard.glue.LlmGlue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The cascade in the live path: the on-device model as a second opinion where the decoder is unsure (rule: [CascadeRule]; defined and measured offline, see docs/engine-decoder.md section 16).
 *
 * Nothing here runs the model on the thread that types or computes suggestions, and nothing here stalls typing for longer than the wait budget:
 *  1. [evaluate] (called by [LiveDecoder.decide] on every suggestion computation of the composing word, handler thread) decides whether the decoder is unsure. If it is, and the model is
 *     loaded with a warm context ([LlmGlue.cascadeReady]), it looks for a [Ticket] of this exact typed word and candidate set: a finished one gives the model's decision; otherwise a ticket is
 *     made and noted as wanting a request ([pending]); the decoder's own decision stands for now.
 *  2. [submitPending] (main thread, right after the suggestions were shown; the typed word must not change within [DEBOUNCE_MS], see InputLogic) reads the text before the word from the
 *     connection's cache and queues the request on the model's one worker through the glue, which puts it in front of the shadow scoring that is still queued. The answer arrives on the
 *     worker, finishes the ticket and asks for the suggestions to be computed again ([refresh]), which now uses the model's decision.
 *  3. [beforeCommit] (main thread, the user pressed Space or a mark) uses a finished ticket at once, otherwise waits at most the budget (default 40 ms) for it, then lets the decoder's own
 *     decision stand; the late answer is dropped (the shadow's late look has the model's scores for the log).
 */
object CascadeLive {
    // codes of CascadeLog.status
    const val NOT_NEEDED = 0
    const val USED_READY = 1
    const val USED_WAITED = 2
    const val TIMED_OUT = 3
    const val UNAVAILABLE = 4
    // codes of CascadeLog.change
    const val SAME = 0
    const val OTHER = 1
    const val LITERAL = 2

    /** the request is queued this long after the last suggestion computation of the word (a word still being typed makes a new one each key) */
    const val DEBOUNCE_MS = 60L
    /** tests set 0: the request is queued at once, not after a delay on the main looper */
    @Volatile @JvmField var debounceMs = DEBOUNCE_MS

    /** a word with fewer letters is not asked about */
    const val MIN_LETTERS = 3

    class Settings(val threshold: Double, val waitMs: Long)

    class Ticket(val key: String, val typed: String, val strings: List<String>) {
        @Volatile var lm: DoubleArray? = null
        @Volatile var finished = false
        @Volatile var submitted = false
        @Volatile var modelMs = 0.0
        @Volatile var waitedMs = -1f
        @Volatile var timedOut = false
        /** a decision (a suggestion computation) used this ticket's scores */
        @Volatile var used = false
        @Volatile var change = -1
        internal val latch = CountDownLatch(1)
    }

    class Eval(val status: Int, val output: String?, val ticket: Ticket?)

    private val lock = Any()
    private val tickets = LinkedHashMap<String, Ticket>()
    /** the ticket of the word being typed that waits for its request to be queued (set on the handler thread, taken on the main thread) */
    @Volatile private var pending: Ticket? = null
    /** the ticket of the word being typed (the newest one) */
    @Volatile private var current: Ticket? = null

    /** set by InputLogic: asks for the suggestions of the composing word to be computed again (any thread) */
    @Volatile @JvmField var refresh: Runnable? = null
    /** the settings of the latest suggestion computation, for the shadow (which logs what the cascade would do whatever the switch says) */
    @Volatile @JvmField var thresholdNow: Double = CascadeRule.DEFAULT_THRESHOLD

    /** whether the decoder's latest decision for [typed] noted a ticket that has no request yet (main thread) */
    fun wantsRequest(typed: String): Boolean = pending?.let { it.typed == typed && !it.submitted } == true

    /** the decoder's margins of the decision the rule looks at: the live decoder's own ([LiveDecoder.MARGIN] / [LiveDecoder.MARGIN_NGRAM]; for a typed string outside the lexicon [unknownMarginFor]) */
    fun marginFor(ngram: Boolean) = if (ngram) LiveDecoder.MARGIN_NGRAM else LiveDecoder.MARGIN
    fun unknownMarginFor(ngram: Boolean) = if (ngram) LiveDecoder.UNKNOWN_MARGIN_NGRAM else LiveDecoder.MARGIN

    /**
     * The cascade's say for [typed] after the decoder decided ([r]): status NOT_NEEDED (the decoder is sure), UNAVAILABLE (unsure, no model or cold context or no answer), USED_READY /
     * USED_WAITED (output = the model's decision, a lower-case string), or -1 while the answer is still on its way (the decoder's decision stands).
     */
    fun evaluate(typed: String, r: DecodeResult, ngram: Boolean, s: Settings): Eval {
        thresholdNow = s.threshold
        if (typed.count { it.isLetter() } < MIN_LETTERS || !CascadeRule.unsure(r, marginFor(ngram), LiveDecoder.APOSTROPHE_MARGIN, s.threshold, unknownMarginFor(ngram))) { pending = null; return Eval(NOT_NEEDED, null, null) }
        if (!LlmGlue.cascadeReady()) return Eval(UNAVAILABLE, null, null)
        val set = CascadeRule.candidateSet(r)
        val strings = set.map { it.text }
        val key = typed + "\u0001" + strings.joinToString("\u0001")
        var t: Ticket? = null
        var created = false
        synchronized(lock) {
            t = tickets[key]
            if (t == null) {
                t = Ticket(key, typed, strings)
                tickets[key] = t!!
                created = true
                while (tickets.size > MAX_TICKETS) { val k = tickets.keys.first(); tickets.remove(k) }
            }
        }
        val ticket = t!!
        current = ticket
        if (!ticket.finished) {
            if (!ticket.submitted) pending = ticket
            return Eval(-1, null, ticket)
        }
        val lm = ticket.lm ?: return Eval(UNAVAILABLE, null, ticket)
        val out = CascadeRule.decide(set, r.literal, lm) ?: return Eval(UNAVAILABLE, null, ticket)
        ticket.used = true
        ticket.change = when { out == r.output -> SAME; out == r.literal -> LITERAL; else -> OTHER }
        return Eval(if (ticket.waitedMs >= 0f) USED_WAITED else USED_READY, out, ticket)
    }

    /**
     * Main thread, after the suggestions of the composing word [typed] were shown: queues the request of the word's ticket if it has none yet. [readContext] reads the text before the
     * composing word as the model should read it (null: cannot). Never blocks; the model runs on its own worker.
     */
    fun submitPending(typed: String, readContext: () -> String?) {
        val t = pending ?: return
        if (t.typed != typed || t.submitted) { return }
        pending = null
        submit(t, readContext())
    }

    private fun submit(t: Ticket, context: String?) {
        if (t.submitted) return
        t.submitted = true
        if (context == null) { finish(t, null, 0.0); return }
        Timing.record("cascade_call", 0f, t.strings.size)
        LlmGlue.submitCascade(context, t.strings) { scores, ms -> finish(t, scores, ms) }
    }

    private fun finish(t: Ticket, scores: DoubleArray?, ms: Double) {
        if (t.finished) return
        t.lm = scores; t.modelMs = ms
        t.finished = true
        t.latch.countDown()
        if (scores != null) Timing.record("cascade_model", ms.toFloat(), t.strings.size)
        if (!t.timedOut && current === t) try { refresh?.run() } catch (_: Throwable) {}
    }

    /**
     * Main thread, a space or mark commits the composing word [typed]. A finished answer is used at once; one that is still on its way is waited for, at most [waitMs] (the only place
     * where typing can wait for the model); then the decoder's own decision stands. Returns whether the suggestions must be computed again (an answer is there that no decision used yet).
     */
    fun beforeCommit(typed: String, waitMs: Long, readContext: () -> String?): Boolean {
        val t = current ?: return false
        if (t.typed != typed) return false
        if (!t.submitted) { pending = null; submit(t, readContext()) }
        if (t.finished) return t.lm != null && !t.used
        val t0 = System.nanoTime()
        val ok = try { t.latch.await(waitMs, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) { false }
        val w = (System.nanoTime() - t0) / 1e6f
        t.waitedMs = w
        if (!ok) { t.timedOut = true; return false }
        return t.lm != null
    }

    /**
     * What to log for the word [typed] just committed (live decisions): the cascade's final status and the model's change; records the timing stages that count how often the model was
     * not needed, ready, waited for, timed out, or unavailable (numbers only). [lastStatus]/[lastTicket]: what the latest decision said ([evaluate]).
     */
    fun finalLog(lastStatus: Int, ticket: Ticket?, change: Int): CascadeLog {
        var status = lastStatus
        var wait: Float? = null
        if (status == -1 || (ticket != null && !ticket.used && status in listOf(USED_READY, USED_WAITED))) status = TIMED_OUT
        if (ticket != null) {
            if (ticket.waitedMs >= 0f) wait = ticket.waitedMs
            if (status == USED_READY && ticket.waitedMs >= 0f) status = USED_WAITED
        }
        when (status) {
            NOT_NEEDED -> Timing.record("cascade_not_needed", 0f, 1)
            USED_READY -> Timing.record("cascade_ready", 0f, 1)
            USED_WAITED -> Timing.record("cascade_waited", wait ?: 0f, 1)
            TIMED_OUT -> Timing.record("cascade_timeout", wait ?: 0f, 1)
            else -> Timing.record("cascade_unavailable", 0f, 1)
        }
        val used = status == USED_READY || status == USED_WAITED
        return CascadeLog(status = status, change = if (used) change else -1, waitMs = if (status == USED_WAITED || status == TIMED_OUT) wait else null)
    }

    fun reset() { synchronized(lock) { tickets.clear() }; pending = null; current = null }

    private const val MAX_TICKETS = 6
}
